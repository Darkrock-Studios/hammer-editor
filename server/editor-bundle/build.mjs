// Regenerate the vendored editor files with: cd server/editor-bundle && npm ci && npm run build
import { build } from 'esbuild';
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

const here = dirname(fileURLToPath(import.meta.url));
const assets = resolve(here, '../src/main/resources/assets');
const jsOut = join(assets, 'js/vendor/hammer-markdown-editor.js');
const cssOut = join(assets, 'css/vendor/hammer-markdown-editor.css');
const noticesOut = join(assets, 'js/vendor/THIRD-PARTY-NOTICES.txt');

const common = {
	absWorkingDir: here,
	bundle: true,
	minify: true,
	legalComments: 'eof',
	metafile: true,
	logLevel: 'warning',
};

const js = await build({
	...common,
	entryPoints: ['src/index.js'],
	outfile: jsOut,
	format: 'iife',
	target: 'es2020',
	banner: { js: '/*! Hammer markdown editor. Third-party licenses: THIRD-PARTY-NOTICES.txt */' },
	define: {
		'process.env.NODE_ENV': '"production"',
		__VUE_OPTIONS_API__: 'true',
		__VUE_PROD_DEVTOOLS__: 'false',
		__VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false',
	},
});

const css = await build({
	...common,
	entryPoints: ['src/editor.css'],
	outfile: cssOut,
});

function bundledPackages(...results) {
	const dirs = new Set();
	for (const result of results) {
		for (const output of Object.values(result.metafile.outputs)) {
			for (const [input, { bytesInOutput }] of Object.entries(output.inputs)) {
				const match = /^(.*node_modules\/(?:@[^/]+\/)?[^/]+)\//.exec(input);
				if (match && bytesInOutput > 0) dirs.add(resolve(here, match[1]));
			}
		}
	}
	return [...dirs];
}

function licenseText(dir) {
	const file = readdirSync(dir).find((name) => /^licen[cs]e(\.(md|txt))?$/i.test(name));
	return file ? readFileSync(join(dir, file), 'utf8').trim() : null;
}

const packages = bundledPackages(js, css)
	.map((dir) => ({ dir, pkg: JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')) }))
	.sort((a, b) => a.pkg.name.localeCompare(b.pkg.name));

const notices = packages.map(({ dir, pkg }) => {
	const text = licenseText(dir);
	const header = `${pkg.name} ${pkg.version} (${pkg.license})`;
	return text ? `${header}\n\n${text}` : header;
});
writeFileSync(
	noticesOut,
	'Third-party software bundled in hammer-markdown-editor.js and hammer-markdown-editor.css.\n\n'
		+ notices.join('\n\n' + '-'.repeat(72) + '\n\n') + '\n',
);

for (const file of [jsOut, cssOut]) {
	const bytes = readFileSync(file);
	const kb = (n) => (n / 1024).toFixed(1) + ' KB';
	console.log(`${file}: ${kb(bytes.length)} minified, ${kb(gzipSync(bytes).length)} gzip`);
}
const missing = packages.filter(({ dir }) => !licenseText(dir)).map(({ pkg }) => pkg.name);
console.log(`${noticesOut}: ${packages.length} packages` + (missing.length ? `, no license file: ${missing.join(', ')}` : ''));
