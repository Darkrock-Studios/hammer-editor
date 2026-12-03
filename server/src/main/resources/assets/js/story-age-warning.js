// The mature content warning's two buttons.
(function () {
	// STOP goes back where the reader came from; with no page behind this one (a new tab, a typed
	// address) the link's own target, the site's home page, is taken instead. Without script it is a link.
	const stop = document.getElementById('age-warning-stop');
	if (stop) {
		stop.addEventListener('click', function (event) {
			if (window.history.length > 1) {
				event.preventDefault();
				window.history.back();
			}
		});
	}

	// I'M 18 OR OVER posts the form. The server's redirect back to the story carries no fragment, so
	// it keeps the one on the form's action: put the address's own fragment there.
	const form = document.getElementById('age-warning-accept');
	if (form && window.location.hash) {
		form.setAttribute('action', form.getAttribute('action') + window.location.hash);
	}
})();
