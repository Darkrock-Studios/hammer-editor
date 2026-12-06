// Mounts the vendored Milkdown editor over a textarea; the textarea stays the form field.
const markdownEditors = new WeakMap();

function markdownEditorLabels() {
	return (window.Messages && window.Messages.markdownEditor) || {};
}

function updateMarkdownCounter(textarea) {
	const counter = document.getElementById(textarea.dataset.counter || '');
	if (!counter) return null;
	const max = parseInt(textarea.dataset.maxLength, 10);
	const state = window.MarkdownFormatLogic.charCountState(textarea.value.trim().length, max);
	counter.textContent = state.label;
	counter.classList.toggle('near-limit', state.nearLimit);
	counter.classList.toggle('at-limit', state.atLimit);
	counter.classList.toggle('over-limit', state.over);
	return state;
}

function mountMarkdownEditor(textarea) {
	const existing = markdownEditors.get(textarea);
	if (existing) return existing;
	if (!window.HammerMarkdownEditor) return Promise.resolve(null);
	// The editor copies the value once, so typing in the textarea while it loads would be lost.
	const wasReadOnly = textarea.readOnly;
	textarea.readOnly = true;

	const host = document.createElement('div');
	host.className = 'markdown-editor';
	textarea.insertAdjacentElement('afterend', host);

	const pending = window.HammerMarkdownEditor.mount(host, {
		format: textarea.dataset.markdownEditor,
		value: textarea.value,
		placeholder: textarea.placeholder,
		labelledBy: textarea.dataset.labelledBy || undefined,
		labels: markdownEditorLabels(),
		onChange: (markdown) => {
			textarea.value = markdown;
			textarea.dispatchEvent(new Event('input', { bubbles: true }));
		},
	}).then((handle) => {
		textarea.style.display = 'none';
		return handle;
	}).catch((e) => {
		console.error('Markdown editor failed to mount', e);
		host.remove();
		textarea.readOnly = wasReadOnly;
		markdownEditors.delete(textarea);
		return null;
	});
	markdownEditors.set(textarea, pending);
	return pending;
}

function focusMarkdownEditor(textarea) {
	const editable = textarea.parentElement.querySelector('.markdown-editor .ProseMirror');
	(editable || textarea).focus();
}

document.addEventListener('DOMContentLoaded', function () {
	document.querySelectorAll('textarea[data-markdown-editor][data-auto-mount]').forEach((textarea) => {
		updateMarkdownCounter(textarea);
		textarea.addEventListener('input', () => updateMarkdownCounter(textarea));
		mountMarkdownEditor(textarea);
	});
});
