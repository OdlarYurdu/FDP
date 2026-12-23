import { build } from 'esbuild';
import { copyFile, mkdir } from 'node:fs/promises';

const out = '../app/src/main/assets/word';
await mkdir(out, { recursive: true });
await build({
  entryPoints: ['src/word.js'], bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outfile: `${out}/word.js`,
  define: { 'process.env.NODE_ENV': '"production"' },
  logLevel: 'info',
  // For collaboration and PDF files, neither of which is used here.
  external: [],
});
await copyFile('node_modules/superdoc/dist/style.css', `${out}/superdoc.css`);
await copyFile('src/word.css', `${out}/word.css`);
await copyFile('src/index.html', `${out}/index.html`);
