const { test } = require('node:test');
const assert = require('node:assert/strict');
const logic = require('../main/resources/assets/js/markdown-format-logic.js');

test('fixFor maps disallowed headings and code blocks to paragraphs', () => {
	assert.equal(logic.fixFor('bio', 'heading'), 'paragraph');
	assert.equal(logic.fixFor('about', 'heading'), 'keep');
	assert.equal(logic.fixFor('bio', 'code_block'), 'keep');
	assert.equal(logic.fixFor('message', 'code_block'), 'paragraph');
});

test('fixFor unwraps disallowed containers', () => {
	assert.equal(logic.fixFor('message', 'bullet_list'), 'unwrap');
	assert.equal(logic.fixFor('bio', 'table'), 'unwrap');
	assert.equal(logic.fixFor('bio', 'table_cell'), 'paragraph');
	assert.equal(logic.fixFor('bio', 'blockquote'), 'keep');
	assert.equal(logic.fixFor('message', 'blockquote'), 'unwrap');
});

test('fixFor handles task items', () => {
	assert.equal(logic.fixFor('bio', 'list_item', { checked: true }), 'untask');
	assert.equal(logic.fixFor('bio', 'list_item', { checked: false }), 'untask');
	assert.equal(logic.fixFor('bio', 'list_item', { checked: null }), 'keep');
	assert.equal(logic.fixFor('bio', 'list_item'), 'keep');
	assert.equal(logic.fixFor('message', 'list_item', { checked: false }), 'unwrap');
});

test('fixFor turns never-allowed and unknown nodes into text', () => {
	assert.equal(logic.fixFor('about', 'image'), 'text');
	assert.equal(logic.fixFor('about', 'footnote_reference'), 'text');
	assert.equal(logic.fixFor('about', 'math_inline'), 'text');
	assert.equal(logic.fixFor('about', 'math_block'), 'text');
	assert.equal(logic.fixFor('about', 'mystery'), 'text');
	assert.equal(logic.fixFor('about', 'footnote_definition'), 'unwrap');
});

test('fixFor drops disallowed rules and keeps html and structural nodes', () => {
	assert.equal(logic.fixFor('message', 'hr'), 'drop');
	assert.equal(logic.fixFor('bio', 'hr'), 'keep');
	assert.equal(logic.fixFor('about', 'html'), 'keep');
	for (const format of Object.keys(logic.FORMATS)) {
		assert.equal(logic.fixFor(format, 'doc'), 'keep');
		assert.equal(logic.fixFor(format, 'text'), 'keep');
	}
});

test('fixFor rejects an unknown format', () => {
	assert.throws(() => logic.fixFor('nope', 'paragraph'));
});

test('charCountState flags near, at, and over the limit', () => {
	assert.deepEqual(logic.charCountState(924, 1024), { label: '924/1024', nearLimit: true, atLimit: false, over: false });
	assert.deepEqual(logic.charCountState(923, 1024), { label: '923/1024', nearLimit: false, atLimit: false, over: false });
	assert.deepEqual(logic.charCountState(1024, 1024), { label: '1024/1024', nearLimit: false, atLimit: true, over: false });
	assert.deepEqual(logic.charCountState(1025, 1024), { label: '1025/1024', nearLimit: false, atLimit: true, over: true });
});
