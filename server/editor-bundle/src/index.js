import { CrepeBuilder } from '@milkdown/crepe/builder';
import { cursor } from '@milkdown/crepe/feature/cursor';
import { linkTooltip } from '@milkdown/crepe/feature/link-tooltip';
import { listItem } from '@milkdown/crepe/feature/list-item';
import { placeholder } from '@milkdown/crepe/feature/placeholder';
import { table } from '@milkdown/crepe/feature/table';
import { topBar } from '@milkdown/crepe/feature/top-bar';
import { commandsCtx, editorViewCtx, editorViewOptionsCtx, serializerCtx } from '@milkdown/kit/core';
import { indentPlugin } from '@milkdown/kit/plugin/indent';
import { listItemKeymap, paragraphSchema, remarkPreserveEmptyLinePlugin } from '@milkdown/kit/preset/commonmark';
import {
	addColAfterCommand,
	addRowAfterCommand,
	insertTableInputRule,
	remarkGFMPlugin,
	selectColCommand,
	setAlignCommand,
} from '@milkdown/kit/preset/gfm';
import { customInputRulesKey } from '@milkdown/kit/prose';
import { Fragment } from '@milkdown/kit/prose/model';
import { Plugin, PluginKey, TextSelection } from '@milkdown/kit/prose/state';
import { TableMap, deleteColumn, deleteRow, isInTable, selectedRect } from '@milkdown/kit/prose/tables';
import { StepMap } from '@milkdown/kit/prose/transform';
import { $prose } from '@milkdown/kit/utils';

// The format table lives in assets/js/markdown-format-logic.js, which the page loads before this bundle.
function fixFor(format, typeName, attrs) {
	return window.MarkdownFormatLogic.fixFor(format, typeName, attrs);
}

const FORMATTING = ['formatting', ['bold', 'italic', 'strikethrough', 'code']];
const LIST = ['list', ['bullet-list', 'ordered-list']];
const BLOCK = ['block', ['quote', 'code-block', 'hr']];

const TABLE_EDIT = ['table-edit', [
	'table-add-row', 'table-add-col',
	'table-align-left', 'table-align-center', 'table-align-right',
	'table-delete-row', 'table-delete-col',
]];

const TOP_BAR_LAYOUT = {
	message: [FORMATTING, ['insert', ['link']]],
	bio: [FORMATTING, LIST, ['insert', ['link']], BLOCK],
	about: [['heading', ['heading-selector']], FORMATTING, LIST, ['insert', ['link', 'table']], BLOCK, TABLE_EDIT],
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
	'table-add-row': 'tableAddRow',
	'table-add-col': 'tableAddColumn',
	'table-align-left': 'tableAlignLeft',
	'table-align-center': 'tableAlignCenter',
	'table-align-right': 'tableAlignRight',
	'table-delete-row': 'tableDeleteRow',
	'table-delete-col': 'tableDeleteColumn',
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

const icon = (paths) =>
	`<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24"><path fill-rule="evenodd" d="${paths}"/></svg>`;
const ROW_OUTLINE = 'M3 3h18v7H3zM4.5 4.5v4h15v-4z';
const COL_OUTLINE = 'M3 3h7v18H3zM4.5 4.5v15h4v-15z';

function alignIcon(shortLeft) {
	const bars = [0, 1, 2, 3].map((i) => {
		const long = i % 2 === 0;
		const x = long ? 4 : shortLeft;
		return `M${x} ${5 + i * 4.25}h${long ? 16 : 10}v1.5H${x}z`;
	});
	return icon(bars.join(''));
}

function alignmentOf(table) {
	const header = table.rect.table.nodeAt(table.rect.map.map[table.rect.left]);
	// A plain --- column parses as null and displays left-aligned.
	return header ? header.attrs.alignment || 'left' : null;
}

function tableAt(state) {
	return isInTable(state) ? { rect: selectedRect(state) } : null;
}

function placeCursor(view, tableStart, row, col) {
	const { doc } = view.state;
	const table = doc.resolve(tableStart).parent;
	const cell = tableStart + TableMap.get(table).positionAt(row, col, table);
	view.dispatch(view.state.tr.setSelection(TextSelection.near(doc.resolve(cell + 1))));
}

function alignColumn(alignment) {
	return {
		icon: alignIcon(alignment === 'left' ? 4 : alignment === 'center' ? 7 : 10),
		enabled: () => true,
		pressed: (table) => alignmentOf(table) === alignment,
		run: (commands, { rect }, view) => {
			const saved = view.state.selection;
			commands.call(selectColCommand.key, { index: rect.left, pos: rect.tableStart });
			commands.call(setAlignCommand.key, alignment);
			view.dispatch(view.state.tr.setSelection(saved.map(view.state.doc, StepMap.empty)));
		},
	};
}

// Deletes cover every row or column the selection spans. A table must keep its header row, one body row and
// one column.
const TABLE_ACTIONS = {
	'table-add-row': {
		icon: icon(ROW_OUTLINE + 'M11.25 13h1.5v2.75h2.75v1.5h-2.75V20h-1.5v-2.75H8.5v-1.5h2.75z'),
		enabled: () => true,
		run: (commands) => commands.call(addRowAfterCommand.key),
	},
	'table-add-col': {
		icon: icon(COL_OUTLINE + 'M15.75 8.5h1.5v2.75H20v1.5h-2.75v2.75h-1.5v-2.75H13v-1.5h2.75z'),
		enabled: () => true,
		run: (commands) => commands.call(addColAfterCommand.key),
	},
	'table-align-left': alignColumn('left'),
	'table-align-center': alignColumn('center'),
	'table-align-right': alignColumn('right'),
	'table-delete-row': {
		icon: icon(ROW_OUTLINE
			+ 'M8.5 14.06 9.56 13 12 15.44 14.44 13l1.06 1.06-2.44 2.44 2.44 2.44L14.44 20 12 17.56 9.56 20 8.5 18.94l2.44-2.44z'),
		enabled: ({ rect }) => rect.top > 0 && rect.map.height - (rect.bottom - rect.top) > 1,
		run: (commands, { rect }, view) => {
			deleteRow(view.state, view.dispatch);
			const rows = rect.map.height - (rect.bottom - rect.top);
			placeCursor(view, rect.tableStart, Math.min(rect.top, rows - 1), rect.left);
		},
	},
	'table-delete-col': {
		icon: icon(COL_OUTLINE
			+ 'M13 9.56 14.06 8.5l2.44 2.44 2.44-2.44L20 9.56 17.56 12 20 14.44l-1.06 1.06-2.44-2.44-2.44 2.44L13 14.44 15.44 12z'),
		enabled: ({ rect }) => rect.map.width - (rect.right - rect.left) > 0,
		run: (commands, { rect }, view) => {
			deleteColumn(view.state, view.dispatch);
			const cols = rect.map.width - (rect.right - rect.left);
			placeCursor(view, rect.tableStart, rect.top, Math.min(rect.left, cols - 1));
		},
	},
};

function tableItem(key) {
	const action = TABLE_ACTIONS[key];
	return {
		icon: action.icon,
		active: (ctx) => {
			const table = action.pressed && tableAt(ctx.get(editorViewCtx).state);
			return Boolean(table) && action.pressed(table);
		},
		onRun: (ctx) => {
			const view = ctx.get(editorViewCtx);
			const table = tableAt(view.state);
			if (table && action.enabled(table)) action.run(ctx.get(commandsCtx), table, view);
		},
	};
}

// Crepe has no per-item enabled state, so the table actions disable themselves here. They stay in place outside
// a table: showing them on entry would shift the content under a click and turn it into a drag selection.
function syncTableBar(host, addedKeys, labels, state) {
	const table = tableAt(state);
	const buttons = host.querySelectorAll('.milkdown-top-bar .top-bar-item');
	buttons.forEach((button, i) => {
		const key = addedKeys[i];
		const action = TABLE_ACTIONS[key];
		if (!action) return;
		button.dataset.tableAction = key;
		button.disabled = !table;
		if (!table) return;
		button.setAttribute('aria-disabled', String(!action.enabled(table)));
		if (action.pressed) button.setAttribute('aria-pressed', String(action.pressed(table)));
	});
	labelTableHandles(host, labels);
}

// Crepe's add-row and add-column handles show only a "+" icon.
function labelTableHandles(host, labels) {
	const handles = [
		['x-line-drag-handle', labels.tableAddRowHandle],
		['y-line-drag-handle', labels.tableAddColumnHandle],
	];
	for (const [role, label] of handles) {
		if (!label) continue;
		host.querySelectorAll(`[data-role="${role}"] .add-button:not([aria-label])`).forEach((button) => {
			button.setAttribute('aria-label', label);
			button.setAttribute('title', label);
		});
	}
}

const TABLE_BAR_SHORTCUTS = 'Alt+F10 Escape';

function isTableBarShortcut(event) {
	const modifiers = event.ctrlKey || event.metaKey || event.shiftKey;
	if (event.key === 'F10') return event.altKey && !modifiers;
	return event.key === 'Escape' && !event.altKey && !modifiers;
}

// Leaving a table by Shift-Tab lands on its first cell, so Alt+F10 or Escape reaches the table actions without
// moving the cursor, and Escape goes back. Escape is there because GNOME takes Alt+F10.
function tableBarPlugin(host, addedKeys, labels) {
	return $prose(() => new Plugin({
		props: {
			handleKeyDown(view, event) {
				if (!isTableBarShortcut(event) || !isInTable(view.state)) return false;
				const button = host.querySelector('.milkdown-top-bar [data-table-action]:not(:disabled)');
				if (!button) return false;
				button.focus();
				return true;
			},
		},
		view: (editorView) => {
			const onKeyDown = (event) => {
				if (event.key !== 'Escape' || !event.target.closest('.milkdown-top-bar [data-table-action]')) return;
				event.preventDefault();
				editorView.focus();
			};
			host.addEventListener('keydown', onKeyDown);
			return {
				update: (view) => syncTableBar(host, addedKeys, labels, view.state),
				destroy: () => host.removeEventListener('keydown', onKeyDown),
			};
		},
	}));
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
				const item = TABLE_ACTIONS[key] ? tableItem(key) : defaults.get(key);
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

// A top-bar action run from the keyboard moves the selection while the editor is blurred, and tabbing back
// in would otherwise restore the browser's stale caret over it. A click places its own caret.
function restoreSelectionFromTopBar(view) {
	let pointing = false;
	view.dom.addEventListener('pointerdown', () => { pointing = true; }, true);
	for (const type of ['pointerup', 'pointercancel']) {
		view.dom.ownerDocument.addEventListener(type, () => { pointing = false; }, true);
	}
	view.dom.addEventListener('focus', (event) => {
		const from = event.relatedTarget;
		if (!pointing && from instanceof Element && from.closest('.milkdown-top-bar')) view.focus();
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

	const baseAttributes = { 'role': 'textbox', 'aria-multiline': 'true' };
	if (options.labelledBy) baseAttributes['aria-labelledby'] = options.labelledBy;
	// Static: an attribute that changes with the selection makes ProseMirror redraw under a click.
	const attributes = format === 'about' ? { ...baseAttributes, 'aria-keyshortcuts': TABLE_BAR_SHORTCUTS } : baseAttributes;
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
	if (format === 'about') crepe.editor.use(tableBarPlugin(host, addedKeys, labels));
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
		restoreSelectionFromTopBar(view);
		if (format === 'about') syncTableBar(host, addedKeys, labels, view.state);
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
