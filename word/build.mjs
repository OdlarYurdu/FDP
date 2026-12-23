import { build } from 'esbuild';
import { copyFile, mkdir, readdir, readFile } from 'node:fs/promises';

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
  // Equations: SuperDoc guesses their size and leaves the drawing to MathML, which older web views do not have.
  ['function estimateMathDimensions(textContent, ommlJson) {', `function estimateMathDimensions(textContent, ommlJson, defaultSize) {
    if (window.fdpMath) return window.fdpMath.measure(ommlJson, defaultSize, textContent);`],
  ['function mathInlineNodeToRun({ node, positions, sdtMetadata }) {', 'function mathInlineNodeToRun({ node, positions, sdtMetadata, defaultSize }) {'],
  ['const { width, height } = estimateMathDimensions(textContent, node.attrs?.originalXml ?? null);\n\tconst run$1 = {',
    'const { width, height, mathSize } = estimateMathDimensions(textContent, node.attrs?.originalXml ?? null, defaultSize);\n\tconst run$1 = {\n\t\tmathSize,'],
  ['const { width, height } = estimateMathDimensions(textContent, node.attrs?.originalXml ?? null);\n\tconst pos = positions.get(node);\n\tconst mathRun = {',
    'const { width, height, mathSize } = estimateMathDimensions(textContent, node.attrs?.originalXml ?? null, context.defaultSize);\n\tconst pos = positions.get(node);\n\tconst mathRun = {\n\t\tmathSize,'],
  ['const mathEl = convertOmmlToMathml(run.ommlJson, context.doc);\n\tif (mathEl) wrapper',
    'const mathEl = window.fdpMath ? null : convertOmmlToMathml(run.ommlJson, context.doc);\n\tif (window.fdpMath) window.fdpMath.draw(wrapper, run);\n\telse if (mathEl) wrapper'],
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

// ---- The formula editor -----------------------------------------------------------------------

const formula = '../app/src/main/assets/formula';
await mkdir(`${formula}/fonts`, { recursive: true });
const letters = 'node_modules/@mathjax/mathjax-stix2-font/mjs/svg/dynamic';
const fonts = {
  name: 'fonts',
  setup: (b) => {
    b.onResolve({ filter: /^fonts-of-mathjax$/ }, () => ({ path: 'all', namespace: 'fonts' }));
    b.onLoad({ filter: /.*/, namespace: 'fonts' }, async () => ({
      contents: (await readdir(letters)).filter((f) => f.endsWith('.js')).sort().map((f) => `import '@mathjax/mathjax-stix2-font/mjs/svg/dynamic/${f}';`).join('\n'),
      resolveDir: process.cwd(),
    }));
  },
};
await build({
  entryPoints: ['src/math.js', 'src/formula.js'], bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outdir: formula, logLevel: 'info', plugins: [fonts],
});
for (const f of ['mathlive-fonts.css', 'mathlive-static.css']) await copyFile(`node_modules/mathlive/${f}`, `${formula}/${f}`);
for (const f of await readdir('node_modules/mathlive/fonts')) await copyFile(`node_modules/mathlive/fonts/${f}`, `${formula}/fonts/${f}`);
await copyFile('src/formula.css', `${formula}/formula.css`);
await copyFile('src/formula.html', `${formula}/index.html`);
