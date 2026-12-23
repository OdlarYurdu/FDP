import { build } from 'esbuild';
import { copyFile, mkdir, readFile } from 'node:fs/promises';

const out = '../app/src/main/assets/word';
await mkdir(out, { recursive: true });

/** Corrections to SuperDoc. Each must apply exactly once, so that none gets lost with a new version. */
const patches = [
  // In lines with tabs every run is placed by itself. Raised and lowered letters need a line around them to be raised from.
  ['if (shouldWrapPositionedTextRun(elem)) appendToLineGeo(wrapPositionedTextRun(elem, xPos, runContext.doc), segmentRun, xPos, segment.width);',
    `if (hasVerticalPositioning(segmentRun)) {
      const strut = wrapPositionedTextRun(elem, xPos, runContext.doc);
      strut.style.fontFamily = elem.style.fontFamily;
      strut.style.fontSize = resolveBaseFontSizeForVerticalText(segmentRun.fontSize, segmentRun) + 'px';
      appendToLineGeo(strut, segmentRun, xPos, segment.width);
    } else if (shouldWrapPositionedTextRun(elem)) appendToLineGeo(wrapPositionedTextRun(elem, xPos, runContext.doc), segmentRun, xPos, segment.width);`],
  // Links are printed as they look on the page, without their address behind them.
  ['.superdoc-link::after {\n    content: " (" attr(href) ")";', '.superdoc-link::after {\n    content: none;'],
];
const applied = patches.map(() => 0);
const correct = {
  name: 'correct',
  setup: (b) => b.onLoad({ filter: /superdoc[\\/]dist[\\/].*\.js$/ }, async ({ path }) => {
    let contents = await readFile(path, 'utf8');
    patches.forEach(([from, to], i) => {
      const parts = contents.split(from);
      applied[i] += parts.length - 1;
      contents = parts.join(to);
    });
    return { contents, loader: 'js' };
  }),
};

await build({
  entryPoints: ['src/word.js'], bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outfile: `${out}/word.js`,
  define: { 'process.env.NODE_ENV': '"production"' },
  logLevel: 'info',
  // For collaboration and PDF files, neither of which is used here.
  external: [],
  plugins: [correct],
});
if (applied.some((n) => n !== 1)) throw new Error(`Corrections applied ${applied} times instead of once each`);
await copyFile('node_modules/superdoc/dist/style.css', `${out}/superdoc.css`);
await copyFile('src/word.css', `${out}/word.css`);
await copyFile('src/index.html', `${out}/index.html`);
