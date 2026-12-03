import { CrepeBuilder } from '@milkdown/crepe/builder';
import { cursor } from '@milkdown/crepe/feature/cursor';
import { linkTooltip } from '@milkdown/crepe/feature/link-tooltip';
import { listItem } from '@milkdown/crepe/feature/list-item';
import { placeholder } from '@milkdown/crepe/feature/placeholder';
import { table } from '@milkdown/crepe/feature/table';
import { topBar } from '@milkdown/crepe/feature/top-bar';
import { editorViewCtx, editorViewOptionsCtx, serializerCtx } from '@milkdown/kit/core';
import { indentPlugin } from '@milkdown/kit/plugin/indent';
import { listItemKeymap, paragraphSchema, remarkPreserveEmptyLinePlugin } from '@milkdown/kit/preset/commonmark';
import { insertTableInputRule, remarkGFMPlugin } from '@milkdown/kit/preset/gfm';
import { customInputRulesKey } from '@milkdown/kit/prose';
import { Fragment } from '@milkdown/kit/prose/model';
import { Plugin, PluginKey, TextSelection } from '@milkdown/kit/prose/state';
import { $prose } from '@milkdown/kit/utils';

// The format table lives in assets/js/markdown-format-logic.js, which the page loads before this bundle.
function fixFor(format, typeName, attrs) {
	return window.MarkdownFormatLogic.fixFor(format, typeName, attrs);
}

const FORMATTING = ['formatting', ['bold', 'italic', 'strikethrough', 'code']];
const LIST = ['list', ['bullet-list', 'ordered-list']];
const BLOCK = ['block', ['quote', 'code-block', 'hr']];

const TOP_BAR_LAYOUT = {
	message: [FORMATTING, ['insert', ['link']]],
	bio: [FORMATTING, LIST, ['insert', ['link']], BLOCK],
	about: [['heading', ['heading-selector']], FORMATTING, LIST, ['insert', ['link', 'table']], BLOCK],
};

const LABEL_KEYS = {
	'bold': 'bold',
	'italic': 'italic',
	'strikethrough': 'strikethrough',
	'code': 'code',
	'link': 'link',
	'bullet-list': 'bulletList',
	'ordered-list': 'orderedList',
	'quote': 'quote',
	'code-block': 'codeBlock',
	'hr': 'hr',
	'table': 'table',
};

const FORMAT_LIMIT_KEY = new PluginKey('HAMMER_FORMAT_LIMIT');
const USER_CHANGE_KEY = new PluginKey('HAMMER_USER_CHANGE');

function paragraphOf(schema, inline) {
	return schema.nodes.paragraph.create(null, inline);
}

function textOf(node) {
	return node.textContent || node.attrs.alt || node.attrs.label || '';
}

function inlineFrom(nodes, schema) {
	const out = [];
	for (const child of nodes) {
		if (!child.isText || !child.text.includes('\n')) {
			out.push(child);
			continue;
		}
		child.text.split('\n').forEach((part, i) => {
			if (i > 0) out.push(schema.nodes.hardbreak.create());
			if (part) out.push(schema.text(part, child.marks));
		});
	}
	return out;
}

function convertChildren(node, format, schema) {
	const out = [];
	node.content.forEach((child) => out.push(...convert(child, format, schema)));
	return out;
}

function convert(node, format, schema) {
	const fix = fixFor(format, node.type.name, node.attrs);
	switch (fix) {
		case 'keep':
		case 'untask': {
			if (node.isLeaf && fix === 'keep') return [node];
			const content = Fragment.from(convertChildren(node, format, schema));
			if (fix === 'keep' && content.eq(node.content)) return [node];
			const attrs = fix === 'untask' ? { ...node.attrs, checked: null } : node.attrs;
			const made = node.type.createAndFill(attrs, content, node.marks);
			return made ? [made] : content.content;
		}
		case 'unwrap':
			return convertChildren(node, format, schema);
		case 'paragraph':
			if (!node.inlineContent) return convertChildren(node, format, schema);
			return [paragraphOf(schema, inlineFrom(convertChildren(node, format, schema), schema))];
		case 'text': {
			const text = textOf(node);
			if (!text) return [];
			const textNode = schema.text(text, node.isInline ? node.marks : undefined);
			return node.isInline ? [textNode] : [paragraphOf(schema, textNode)];
		}
		default:
			return [];
	}
}

function collectFixes(doc, format) {
	const fixes = [];
	doc.descendants((node, pos) => {
		const fix = fixFor(format, node.type.name, node.attrs);
		if (fix === 'keep') return true;
		fixes.push({ pos, fix });
		return fix === 'untask';
	});
	return fixes;
}

function applyFixes(tr, fixes, format) {
	const schema = tr.doc.type.schema;
	for (let i = fixes.length - 1; i >= 0; i--) {
		const { pos, fix } = fixes[i];
		const node = tr.doc.nodeAt(pos);
		if (fix === 'untask') {
			tr.setNodeMarkup(pos, null, { ...node.attrs, checked: null });
			continue;
		}
		const $pos = tr.doc.resolve(pos);
		const parent = $pos.parent;
		const index = $pos.index();
		let replacement = Fragment.from(convert(node, format, schema));
		if (!parent.canReplace(index, index + 1, replacement)) {
			const text = textOf(node);
			replacement = Fragment.from(paragraphOf(schema, text ? schema.text(text) : null));
			if (!parent.canReplace(index, index + 1, replacement)) continue;
		}
		tr.replaceWith(pos, pos + node.nodeSize, replacement);
	}
}

// An input rule that builds a node the field doesn't allow (typing "- " in a Message) is undone,
// leaving the typed characters, instead of being flattened, which would swallow them.
function revertInputRule(tr, oldState, rule) {
	const oldDoc = oldState.doc;
	let start = oldDoc.content.findDiffStart(tr.doc.content);
	if (start != null) {
		const end = oldDoc.content.findDiffEnd(tr.doc.content);
		const overlap = start - Math.min(end.a, end.b);
		if (overlap > 0) {
			end.a += overlap;
			end.b += overlap;
		}
		// Widen to whole top-level blocks so the restored slice is closed and exact.
		const $start = oldDoc.resolve(start);
		const $oldEnd = oldDoc.resolve(end.a);
		const $newEnd = tr.doc.resolve(end.b);
		start = $start.depth > 0 ? $start.before(1) : start;
		const oldEnd = $oldEnd.depth > 0 ? $oldEnd.after(1) : end.a;
		const newEnd = $newEnd.depth > 0 ? $newEnd.after(1) : end.b;
		tr.replaceWith(start, newEnd, oldDoc.slice(start, oldEnd).content);
	}
	let caret = rule.to;
	if (rule.text === '\n') {
		tr.split(rule.from);
		caret = rule.from + 2;
	} else if (rule.text) {
		tr.insertText(rule.text, rule.from, rule.to);
		caret = rule.from + rule.text.length;
	}
	tr.setSelection(TextSelection.near(tr.doc.resolve(caret)));
}

function formatLimitPlugin(format, load) {
	return $prose(() => new Plugin({
		key: FORMAT_LIMIT_KEY,
		appendTransaction(transactions, oldState, state) {
			const loading = transactions.some((t) => t.getMeta(FORMAT_LIMIT_KEY));
			if (!loading && !transactions.some((t) => t.docChanged)) return null;
			const fixes = collectFixes(state.doc, format);
			if (fixes.length === 0) return null;

			const tr = state.tr;
			try {
				const rule = transactions[0].getMeta(customInputRulesKey);
				if (rule && rule.transform === transactions[0]) {
					revertInputRule(tr, oldState, rule);
				} else {
					applyFixes(tr, fixes, format);
				}
			} catch (e) {
				console.error('Markdown editor: could not limit formatting', e);
				return null;
			}
			// Normalizing an untracked change (loading, Milkdown's own heading ids) stays untracked, so undo
			// can't bring back what it removed.
			if (transactions.every((t) => t.getMeta('addToHistory') === false)) {
				tr.setMeta('addToHistory', false);
				if (tr.docChanged) load.reshaped = true;
			}
			return tr.docChanged ? tr : null;
		},
	}));
}

// Reports every doc change whose batch was started by a tracked transaction, synchronously. Loading,
// its normalization and Milkdown's trailing paragraph all hang off untracked root transactions. A count,
// so Milkdown's heading ids, dispatched untracked from a view update, can't hide an unreported change.
function userChangePlugin(onChange) {
	return $prose((ctx) => new Plugin({
		key: USER_CHANGE_KEY,
		state: {
			init: () => 0,
			apply(tr, count) {
				const root = tr.getMeta('appendedTransaction');
				const userChange = tr.docChanged && (root || tr).getMeta('addToHistory') !== false;
				return userChange ? count + 1 : count;
			},
		},
		view: (editorView) => {
			let reported = USER_CHANGE_KEY.getState(editorView.state);
			return {
				update(view) {
					const count = USER_CHANGE_KEY.getState(view.state);
					if (count === reported) return;
					reported = count;
					onChange(ctx.get(serializerCtx)(view.state.doc));
				},
			};
		},
	}));
}

// The table code builds a rows x widest-row grid, so a huge span or a lopsided pasted table hangs the tab.
// Markdown tables can't hold spans, and nothing that large fits the About's length limit.
const MAX_PASTED_TABLE_CELLS = 5000;

function limitPastedTables(html) {
	if (!/<t[dhr]\b/i.test(html)) return html;
	const { body } = new DOMParser().parseFromString(html, 'text/html');
	body.querySelectorAll('td, th').forEach((cell) => {
		cell.removeAttribute('colspan');
		cell.removeAttribute('rowspan');
	});
	body.querySelectorAll('table').forEach((table) => {
		let widest = 0;
		for (const row of table.rows) widest = Math.max(widest, row.cells.length);
		if (table.rows.length * widest <= MAX_PASTED_TABLE_CELLS) return;
		const text = body.ownerDocument.createElement('p');
		text.textContent = table.textContent;
		table.replaceWith(text);
	});
	return body.innerHTML;
}

// An empty paragraph (Enter twice) is left out of the markdown instead of adding blank lines.
function skipEmptyParagraphs(ctx) {
	ctx.update(paragraphSchema.key, (prev) => (innerCtx) => {
		const spec = prev(innerCtx);
		const { match, runner } = spec.toMarkdown;
		return {
			...spec,
			toMarkdown: { match, runner: (state, node) => (node.content.size === 0 ? undefined : runner(state, node)) },
		};
	});
}

function buildTopBar(format, addedKeys) {
	return (builder) => {
		const defaults = new Map();
		for (const group of builder.build()) {
			for (const item of group.items) defaults.set(item.key, item);
		}
		builder.clear();
		for (const [groupKey, itemKeys] of TOP_BAR_LAYOUT[format]) {
			const group = builder.addGroup(groupKey, groupKey);
			for (const key of itemKeys) {
				const item = defaults.get(key);
				if (!item) continue;
				group.addItem(key, item);
				if (!item.selector) addedKeys.push(key);
			}
		}
	};
}

function labelTopBar(host, addedKeys, labels) {
	const buttons = host.querySelectorAll('.milkdown-top-bar .top-bar-item');
	buttons.forEach((button, i) => {
		const label = labels[LABEL_KEYS[addedKeys[i]]];
		if (!label) return;
		button.setAttribute('aria-label', label);
		button.setAttribute('title', label);
	});
}

// Crepe's top-bar buttons act on pointerdown only; a keyboard activation arrives as a click with detail 0.
function enableKeyboardTopBar(host) {
	const bar = host.querySelector('.milkdown-top-bar');
	if (!bar) return;
	bar.addEventListener('click', (event) => {
		if (event.detail !== 0) return;
		const button = event.target.closest('button');
		if (!button || !bar.contains(button)) return;
		const Pointer = typeof PointerEvent === 'function' ? PointerEvent : MouseEvent;
		button.dispatchEvent(new Pointer('pointerdown', { bubbles: true, cancelable: true }));
		if (button.classList.contains('top-bar-heading-option')) {
			const selector = bar.querySelector('.top-bar-heading-button');
			if (selector) selector.focus();
		}
	});
}

async function mount(host, options) {
	const logic = window.MarkdownFormatLogic;
	if (!logic) throw new Error('markdown-format-logic.js must load before the markdown editor');
	const format = options.format;
	if (!logic.FORMATS[format]) throw new Error('Unknown markdown format: ' + format);
	const labels = options.labels || {};

	const crepe = new CrepeBuilder({ root: host, defaultValue: options.value || '' });
	const addedKeys = [];
	const load = { reshaped: false };

	crepe.addFeature(topBar, {
		headingOptions: [
			{ label: labels.paragraph || 'Paragraph', level: null },
			{ label: labels.heading1 || 'Heading 1', level: 1 },
			{ label: labels.heading2 || 'Heading 2', level: 2 },
			{ label: labels.heading3 || 'Heading 3', level: 3 },
		],
		buildTopBar: buildTopBar(format, addedKeys),
	});
	crepe.addFeature(linkTooltip, { inputPlaceholder: labels.linkPlaceholder ?? '' });
	crepe.addFeature(placeholder, { text: options.placeholder || '', mode: 'doc' });
	crepe.addFeature(cursor);
	if (format !== 'message') crepe.addFeature(listItem);
	if (format === 'about') crepe.addFeature(table);

	const attributes = { 'role': 'textbox', 'aria-multiline': 'true' };
	if (options.labelledBy) attributes['aria-labelledby'] = options.labelledBy;
	crepe.editor
		.config((ctx) => ctx.update(editorViewOptionsCtx, (prev) => ({ ...prev, attributes, transformPastedHTML: limitPastedTables })))
		.config(skipEmptyParagraphs)
		.config((ctx) => {
			// Tab must leave the editor, so list items nest with the Mod-] / Mod-[ alternatives only.
			ctx.update(listItemKeymap.key, (prev) => ({
				...prev,
				SinkListItem: { ...prev.SinkListItem, shortcuts: 'Mod-]' },
				LiftListItem: { ...prev.LiftListItem, shortcuts: 'Mod-[' },
			}));
			// Padding table rows to the widest cell inflates the About past its length limit.
			ctx.set(remarkGFMPlugin.options.key, { tablePipeAlign: false });
		})
		.use(formatLimitPlugin(format, load));
	if (options.onChange) crepe.editor.use(userChangePlugin(options.onChange));
	// Tab must leave the editor; Crepe's indent plugin would insert spaces instead.
	await crepe.editor.remove(indentPlugin);
	// Without this, empty paragraphs save as a literal <br />, which these fields display as text.
	await crepe.editor.remove(remarkPreserveEmptyLinePlugin);
	// The |3x3| shortcut builds a table of any typed size; the top bar's table button stays.
	await crepe.editor.remove(insertTableInputRule);

	await crepe.create();

	labelTopBar(host, addedKeys, labels);
	enableKeyboardTopBar(host);
	crepe.editor.action((ctx) => {
		const view = ctx.get(editorViewCtx);
		view.dispatch(view.state.tr.setMeta(FORMAT_LIMIT_KEY, true).setMeta('addToHistory', false));
		// Saved content the field doesn't allow was reshaped while loading, so the form gets the reshaped
		// markdown; anything else keeps the saved text as written.
		if (options.onChange && load.reshaped) options.onChange(ctx.get(serializerCtx)(view.state.doc));
	});

	return {
		getMarkdown: () => crepe.getMarkdown(),
		destroy: async () => {
			await crepe.destroy();
		},
	};
}

window.HammerMarkdownEditor = { mount };
