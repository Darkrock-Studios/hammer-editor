const MESSAGE_NODES = ['doc', 'text', 'paragraph', 'hardbreak', 'html'];
const BIO_NODES = MESSAGE_NODES.concat([
	'blockquote', 'bullet_list', 'ordered_list', 'list_item', 'code_block', 'hr',
]);
const ABOUT_NODES = BIO_NODES.concat([
	'heading', 'table', 'table_header_row', 'table_row', 'table_header', 'table_cell',
]);

const FORMATS = {
	message: { nodes: MESSAGE_NODES },
	bio: { nodes: BIO_NODES },
	about: { nodes: ABOUT_NODES },
};

const UNWRAP = ['blockquote', 'bullet_list', 'ordered_list', 'list_item', 'table',
	'table_header_row', 'table_row', 'footnote_definition'];
const TO_PARAGRAPH = ['heading', 'code_block', 'table_header', 'table_cell'];
const NEAR_LIMIT_MARGIN = 100;

function fixFor(format, typeName, attrs) {
	const spec = FORMATS[format];
	if (!spec) throw new Error('Unknown markdown format: ' + format);
	const allowed = spec.nodes.includes(typeName);
	if (typeName === 'list_item' && allowed) {
		const isTask = attrs != null && attrs.checked != null;
		return isTask ? 'untask' : 'keep';
	}
	if (allowed) return 'keep';
	if (typeName === 'list_item') return 'unwrap';
	if (TO_PARAGRAPH.includes(typeName)) return 'paragraph';
	if (UNWRAP.includes(typeName)) return 'unwrap';
	if (typeName === 'hr') return 'drop';
	return 'text';
}

function charCountState(length, max) {
	return {
		label: `${length}/${max}`,
		nearLimit: length >= max - NEAR_LIMIT_MARGIN && length < max,
		atLimit: length >= max,
		over: length > max,
	};
}

if (typeof module !== 'undefined' && module.exports) {
	module.exports = { FORMATS, fixFor, charCountState };
}
if (typeof window !== 'undefined') {
	window.MarkdownFormatLogic = { FORMATS, fixFor, charCountState };
}
