import { build } from 'esbuild';
import { copyFile, mkdir, readdir, readFile, writeFile } from 'node:fs/promises';

const out = '../app/src/main/assets/word';
await mkdir(out, { recursive: true });

/** Corrections to SuperDoc. Each must apply exactly once, so that none gets lost with a new version. */
const patches = [
  // Drawings of Windows, see redraw.js. What this cannot draw SuperDoc may.
  ['const conversionResult = convertMetafileToSvg(mediaData, extension$1, size);', 'const conversionResult = window.fdpDrawing?.(path) ?? convertMetafileToSvg(mediaData, extension$1, size);'],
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
  // SuperDoc leaves out equations that stand alone in the cell of a table.
  ['if (childNode.type === "image" && context.converters?.imageNodeToBlock) {', `if (childNode.type === "mathBlock") {
			handleMathBlockNode(childNode, { blocks, nextBlockId: context.nextBlockId, positions: context.positions, converterContext: cellConverterContext });
			continue;
		}
		if (childNode.type === "image" && context.converters?.imageNodeToBlock) {`],
  // An equation that stands alone lost its paragraph when the file was saved, and with it the room around it. In the cell
  // of a table the file even became one that Word calls damaged.
  ['justification: {\n\t\t\t\tdefault: "centerGroup",\n\t\t\t\trendered: false\n\t\t\t},', 'justification: {\n\t\t\t\tdefault: "centerGroup",\n\t\t\t\trendered: false\n\t\t\t},\n\t\t\twrapperParagraph: {\n\t\t\t\tdefault: null,\n\t\t\t\trendered: false\n\t\t\t},'],
  ['mathBlock: translatePassthroughNode,', `mathBlock: (params) => {
			const math = translatePassthroughNode(params);
			if (!math) return null;
			const { wrapperParagraph, paragraphProperties } = params.node.attrs;
			// The end of a section belongs to the last piece of a paragraph, which has it in wrapperParagraph.
			return wrapDocumentPartInParagraph(math, wrapperParagraph ?? { paragraphProperties: { ...paragraphProperties, sectPr: undefined } });
		},`],
  // Whether a piece of the page has to be drawn again was decided without a look at the equations in it, and by their
  // letters alone, which are the same in x² and x₂. A changed equation stayed on the page as it was.
  ['if (run.kind === "lineBreak") return "linebreak";\n\t\t\tif (run.kind === "tab") return [', 'if (run.kind === "lineBreak") return "linebreak";\n\t\t\tif (run.kind === "math") return window.fdpMemo.equation(run);\n\t\t\tif (run.kind === "tab") return ['],
  ['if ("text" in run && typeof run.text === "string") hash$3 = hashString(hash$3, run.text);', 'if (run.kind === "math") hash$3 = hashString(hash$3, window.fdpMemo.equation(run));\n\t\t\t\t\t\t\tif ("text" in run && typeof run.text === "string") hash$3 = hashString(hash$3, run.text);'],
  ['if (runA.textContent !== runB.textContent) return false;', 'if (window.fdpMemo.equation(runA) !== window.fdpMemo.equation(runB)) return false;'],
  ['if (run.kind === "math") parts.push(`math:${run.textContent}`);', 'if (run.kind === "math") parts.push(window.fdpMemo.equation(run));'],
  // See names.js.
  ['compression = "DEFLATE" }) {\n\t\tlet zip;', 'compression = "DEFLATE" }) {\n\t\tupdatedDocs = window.fdpNameAll(updatedDocs);\n\t\tlet zip;'],
  ['let { name } = node;\n\t\tconst { elements, attributes } = node;', 'let { name } = node;\n\t\tconst { attributes } = node;\n\t\tconst elements = window.fdpOrder(name, node.elements);'],
  // Folders are no part of such a file. Some programs do not open it with them.
  ['const exportType = isHeadless ? "nodebuffer" : "blob";', 'for (const path of Object.keys(zip.files)) if (path.endsWith("/")) delete zip.files[path];\n\t\tconst exportType = isHeadless ? "nodebuffer" : "blob";'],
  // Room below the paragraph before a table has nothing to do with the paragraph after it.
  ['columnWidth: getCurrentColumnWidth(),\n\t\t\t\tensurePage: paginator.ensurePage,\n\t\t\t\tadvanceColumn: paginator.advanceColumn,\n\t\t\t\tcolumnX\n\t\t\t});\n\t\t\tcontinue;',
    `columnWidth: getCurrentColumnWidth(),
				ensurePage: paginator.ensurePage,
				advanceColumn: paginator.advanceColumn,
				columnX
			});
			if (!block.anchor?.isAnchored && states.length) states[states.length - 1].trailingSpacing = 0;
			continue;`],
  // Spaces alone between the signs of an equation are lost when a file is read. A sign that is never seen keeps them.
  ['"$1[[sdspace]]$2[[sdspace]]$3");', '"$1[[sdspace]]$2[[sdspace]]$3").replace(/(<m:t(?:\\s[^>]*)?>)(\\s+)(<\\/m:t>)/g, "$1\\u2061$2$3");'],
  // A Word file need not list its links and pictures when it has none. SuperDoc could open such a file but not save it.
  ['fieldsHighlightColor, preserveSdtWrappers = false) {\n\t\tthis.exportWarnings = [];', `fieldsHighlightColor, preserveSdtWrappers = false) {
		this.exportWarnings = [];
		const links = this.convertedXml["word/_rels/document.xml.rels"] ??= { elements: [{ type: "element", name: "Relationships", attributes: { xmlns: "http://schemas.openxmlformats.org/package/2006/relationships" }, elements: [] }] };
		for (const e of links.elements) e.elements ??= [];`],
  ['const styles = this.converter.schemaToXml(this.converter.convertedXml["word/styles.xml"].elements[0]);', 'const stylesPart = this.converter.convertedXml["word/styles.xml"]?.elements?.[0];\n\t\t\tconst styles = stylesPart ? this.converter.schemaToXml(stylesPart) : null;'],
  ['"word/styles.xml": String(styles),\n\t\t\t\t...updatedHeadersFooters,', '...styles ? { "word/styles.xml": String(styles) } : {},\n\t\t\t\t...updatedHeadersFooters,'],
  // Phone keyboards compose every word. The page has to show the letters as they come, not when the word is finished.
  ['if (!this.#pendingDocChange) return;\n\t\tif (this.#isComposing) return;', 'if (!this.#pendingDocChange) return;'],
  // Letters in a new style get a run of their own. While the keyboard still composes the word this would take the text
  // away from under it, and the first letter would come twice. So this waits for the end of the word, as SuperDoc
  // itself does when it wraps new text in runs.
  ['const calculateInlineRunPropertiesPlugin = (editor) => new Plugin({ appendTransaction(transactions, _oldState, newState) {\n\tconst tr = newState.tr;\n\tif (!transactions.some((t) => t.docChanged)) return null;',
    `const calculateInlineRunPropertiesPlugin = (editor, waiting = { ranges: [], view: null, looks: window.fdpLooks() }) => new Plugin({
	view(view) {
		waiting.view = view;
		editor.fdpLooks = waiting.looks;
		editor.fdpShown = (state) => waiting.looks.shown(state);
		const now = () => { if (waiting.view && !view.composing && (waiting.ranges.length || waiting.looks.waits())) view.dispatch(view.state.tr.setMeta('runsWaited', true)); };
		waiting.now = now;
		const end = () => queueMicrotask(now);
		view.dom.addEventListener('compositionend', end);
		view.dom.addEventListener('fdpfinish', now);
		return { destroy() { view.dom.removeEventListener('compositionend', end); view.dom.removeEventListener('fdpfinish', now); waiting.view = null; } };
	},
	appendTransaction(transactions, _oldState, newState) {
	const tr = newState.tr;
	const looks = waiting.looks(transactions, _oldState, newState, !!waiting.view?.composing);
	if (looks) {
		// A plugin does not hear of its own change, but the letters need their run, or the file has them without the look.
		waiting.ranges = collectChangedRangesThroughTransactions(transactions, newState.doc.content.size, { extraRanges: waiting.ranges });
		if (waiting.ranges.length) queueMicrotask(waiting.now);
		return looks;
	}
	const composed = (t) => !t.docChanged || t.getMeta('composition') !== undefined || t.getMeta('appendedTransaction')?.getMeta('composition') !== undefined;
	if (waiting.view?.composing && transactions.every(composed)) {
		waiting.ranges = collectChangedRangesThroughTransactions(transactions, newState.doc.content.size, { extraRanges: waiting.ranges });
		return null;
	}
	if (!waiting.ranges.length && !transactions.some((t) => t.docChanged)) return null;`],
  ['const changedRanges = collectChangedRangesThroughTransactions(transactions, newState.doc.content.size);\n\tconst runPositions',
    'const changedRanges = collectChangedRangesThroughTransactions(transactions, newState.doc.content.size, { extraRanges: waiting.ranges });\n\twaiting.ranges = [];\n\tconst runPositions'],
  // Speed, for phones. Only pages on the screen and near it are kept, not always seven, because each letter typed renews them all.
  ['let start$1 = anchor - Math.floor(baseWindow / 2) - overscan;\n\t\tstart$1 = Math.max(0, Math.min(start$1, Math.max(0, N - baseWindow)));\n\t\tconst end$1 = Math.min(N - 1, start$1 + baseWindow - 1 + overscan * 2);\n\t\tstart$1 = Math.max(0, Math.min(start$1, end$1 - baseWindow + 1));',
    `const screen = window.innerHeight / zoom;
		let start$1 = anchor;
		while (start$1 > 0 && this.topOfIndex(start$1) > scrollY - screen * 0.75) start$1 -= 1;
		let end$1 = anchor;
		while (end$1 < N - 1 && this.topOfIndex(end$1 + 1) < scrollY + screen * 2.25) end$1 += 1;`],
  ['const baseWindow = this.virtualWindow;\n\t\tconst overscan = this.virtualOverscan;\n', ''],
  // Every use of editor.commands made a function for each of some hundred commands. Now only for the one that is asked for.
  ['const entries = Object.entries(this.rawCommands).map(([name, command]) => {\n\t\t\tconst method = (...args) => {', `const raw = this.rawCommands;
		const made = {};
		const known = (name) => Object.prototype.hasOwnProperty.call(raw, name);
		const make = (name) => {
			const command = raw[name];
			return (...args) => {`],
  ['return fn;\n\t\t\t};\n\t\t\treturn [name, method];\n\t\t});\n\t\treturn Object.fromEntries(entries);\n\t}\n\tget chain() {', `return fn;
			};
		};
		const get = (_, name) => (known(name) ? (made[name] ??= make(name)) : undefined);
		return new Proxy({}, {
			get,
			has: (_, name) => known(name),
			ownKeys: () => Reflect.ownKeys(raw),
			getOwnPropertyDescriptor: (_, name) => (known(name) ? { value: get(_, name), enumerable: true, configurable: true, writable: true } : undefined),
		});
	}
	get chain() {`],
  // The state of the buttons follows when the fingers rest for a moment, not between a letter and its picture.
  ['let refreshQueued = false;\n\tconst handleChange = () => {\n\t\tif (destroyed || refreshQueued) return;\n\t\trefreshQueued = true;\n\t\tqueueMicrotask(() => {\n\t\t\trefreshQueued = false;\n\t\t\tif (destroyed) return;\n\t\t\trefreshControllerState();\n\t\t});\n\t};',
    `let timer = 0;
	let since = 0;
	const catchUp = () => {
		if (!timer) return;
		clearTimeout(timer);
		timer = 0;
		if (!destroyed) refreshControllerState();
	};
	const handleChange = () => {
		if (destroyed) return;
		if (timer) clearTimeout(timer);
		else since = performance.now();
		timer = setTimeout(catchUp, Math.max(0, Math.min(100, since + 500 - performance.now())));
	};`],
  ['getSnapshot() {\n\t\t\treturn snapshot;\n\t\t},\n\t\tsubscribe(listener) {', 'getSnapshot() {\n\t\t\tcatchUp();\n\t\t\treturn snapshot;\n\t\t},\n\t\tsubscribe(listener) {'],
  ['execute(id, payload) {\n\t\t\tif (isToolbarCommandExecutionDisabled(id, options.superdoc, snapshot', 'execute(id, payload) {\n\t\t\tcatchUp();\n\t\t\tif (isToolbarCommandExecutionDisabled(id, options.superdoc, snapshot'],
  // Measured the page for marks that this way of showing it does not have.
  ['const bounds = editorElem.value.getBoundingClientRect();\n\tconst breakNodes = editorElem.value.querySelectorAll(".pagination-break-wrapper");',
    'const breakNodes = editorElem.value.querySelectorAll(".pagination-break-wrapper");\n\tif (!breakNodes.length) return;\n\tconst bounds = editorElem.value.getBoundingClientRect();'],
  // A list of all lines on the screen, for tests of SuperDoc only.
  ['const lineElements = Array.from(pageEl.querySelectorAll(".superdoc-line"));\n\t\t\tconst lines = [];', 'const lineElements = [];\n\t\t\tconst lines = [];'],
  // Walks through the whole document for things that most documents do not have, see memo.js.
  ['if (!state?.doc) return trackedChanges;\n\tconst allInlineNodes', 'if (!state?.doc || !window.fdpMemo.tracked(state.doc)) return trackedChanges;\n\tconst allInlineNodes'],
  ['const doc$2 = state?.doc;\n\tif (!doc$2) return [];\n\tconst out = [];\n\ttry {\n\t\tdoc$2.descendants((node, pos) => {\n\t\t\tif (node.type?.name !== "table")',
    'const doc$2 = state?.doc;\n\tif (!doc$2 || !window.fdpMemo.tracked(doc$2)) return [];\n\tconst out = [];\n\ttry {\n\t\tdoc$2.descendants((node, pos) => {\n\t\t\tif (node.type?.name !== "table")'],
  ['const decorations = [];\n\tdoc$1.descendants((node, pos) => {\n\t\tconst { marks = [] } = node;\n\t\tif (marks.find((mark) => mark.type.name === "aiMark")) {',
    'const decorations = [];\n\tif (window.fdpMemo.marked(doc$1)) doc$1.descendants((node, pos) => {\n\t\tconst { marks = [] } = node;\n\t\tif (marks.find((mark) => mark.type.name === "aiMark")) {'],
  ['const blockEndType = doc$1.type.schema?.nodes?.["permEndBlock"];\n\tdoc$1.descendants(', 'const blockEndType = doc$1.type.schema?.nodes?.["permEndBlock"];\n\tif (window.fdpMemo.permits(doc$1)) doc$1.descendants('],
  ['const sdtNodes = [];\n\tdoc$1.descendants((node, pos) => {\n\t\tif (node.type.name === "structuredContent" || node.type.name === "structuredContentBlock") sdtNodes.push({\n\t\t\ttype: node.type.name,',
    'const sdtNodes = [];\n\tif (window.fdpMemo.controls(doc$1)) doc$1.descendants((node, pos) => {\n\t\tif (node.type.name === "structuredContent" || node.type.name === "structuredContentBlock") sdtNodes.push({\n\t\t\ttype: node.type.name,'],
  ['const permEndTypeSet = new Set(permEndTypes);\n\tdoc$1.descendants(', 'const permEndTypeSet = new Set(permEndTypes);\n\tif (window.fdpMemo.permits(doc$1)) doc$1.descendants('],
  ['const positions = {};\n\tdoc$1.descendants((node, pos) => {\n\t\tconst marks = node.marks || [];\n\t\tfor (const mark of marks) {\n\t\t\tconst descriptor = describeThreadMark(mark, options);',
    'const positions = {};\n\tif (window.fdpMemo.threads(doc$1)) doc$1.descendants((node, pos) => {\n\t\tconst marks = node.marks || [];\n\t\tfor (const mark of marks) {\n\t\t\tconst descriptor = describeThreadMark(mark, options);'],
  ['const doc$2 = state?.doc;\n\tif (!doc$2) return [];\n\tconst out = [];\n\ttry {\n\t\tdoc$2.descendants((node, pos) => {\n\t\t\tif (node.isText) return false;\n\t\t\tconst change = ',
    'const doc$2 = state?.doc;\n\tif (!doc$2 || !window.fdpMemo.reformatted(doc$2)) return [];\n\tconst out = [];\n\ttry {\n\t\tdoc$2.descendants((node, pos) => {\n\t\t\tif (node.isText) return false;\n\t\t\tconst change = '],
  ['let counter = numStartFor(0);\n\ttry {\n\t\teditorState.doc?.descendants?.(', 'let counter = numStartFor(0);\n\ttry {\n\t\tif (editorState.doc && window.fdpMemo.notes(editorState.doc)) editorState.doc.descendants('],
  ['const decorations = [];\n\t\tstate.doc.descendants((node, pos) => {\n\t\t\tif (!shouldAddLeadingCaret(node)) return true;', 'const decorations = [];\n\t\tif (window.fdpMemo.fields(state.doc)) state.doc.descendants((node, pos) => {\n\t\t\tif (!shouldAddLeadingCaret(node)) return true;'],
  // How a piece of the page looks, in words, is needed only on the pages that are drawn.
  ['const version$1 = fragmentSignature(fragment, computeBlockVersion(fragment.blockId, blockMap, blockVersionCache, fontSignature));',
    'const version$1 = () => fragmentSignature(fragment, computeBlockVersion(fragment.blockId, blockMap, blockVersionCache, fontSignature));'],
  ['item.version = visualVersion;\n\tif (evidenceVersion) {\n\t\titem.evidenceVersion = evidenceVersion;\n\t\titem.paintCacheVersion = `${visualVersion}|source:${evidenceVersion}`;\n\t} else item.paintCacheVersion = visualVersion;',
    `let text;
	const version = () => (text ??= typeof visualVersion === 'function' ? visualVersion() : visualVersion);
	if (evidenceVersion) item.evidenceVersion = evidenceVersion;
	Object.defineProperties(item, {
		version: { get: version, enumerable: true, configurable: true },
		paintCacheVersion: { get: () => (evidenceVersion ? version() + '|source:' + evidenceVersion : version()), enumerable: true, configurable: true },
	});`],
  // Written, but read by nobody.
  ['if (blocks.length > 0) resolved.blockVersions = Object.fromEntries(blocks.map((block) => [block.id, computeBlockVersion(block.id, blockMap, blockVersionCache, fontSignature)]));', ''],
  ['getJSON() {\n\t\tconst json = this.state.doc.toJSON();', 'getJSON() {\n\t\tconst json = window.fdpMemo.json(this.fdpShown?.(this.state) ?? this.state.doc);'],
  ['const doc$1 = this.state.doc;\n\t\tconst tr = new Transform(doc$1);\n\t\tprepareCommentsForExport(', 'const doc$1 = this.fdpShown?.(this.state) ?? this.state.doc;\n\t\tconst tr = new Transform(doc$1);\n\t\tprepareCommentsForExport('],
  ['const maybeJsonDoc = editor.state.doc.toJSON?.();', 'const maybeJsonDoc = window.fdpMemo.json(editor.state.doc);'],
  ['let counter = 0;\n\treturn (kind) => `${prefix}${counter++}-${kind}`;',
    'let counter = 0;\n\tconst next = (kind) => `${prefix}${counter++}-${kind}`;\n\tnext.count = () => counter;\n\tnext.skip = (n) => { counter += n; };\n\treturn next;'],
  ['const tableBlock = tableNodeToBlock(node, {\n\t\tnextBlockId,\n\t\tpositions,\n\t\tstoryKey: context.storyKey,\n\t\ttrackedChangesConfig,\n\t\tbookmarks,\n\t\thyperlinkConfig,\n\t\tthemeColors: void 0,\n\t\tconverterContext,\n\t\tconverters: converters$1,\n\t\tenableComments\n\t});',
    'const convert = () => tableNodeToBlock(node, {\n\t\tnextBlockId,\n\t\tpositions,\n\t\tstoryKey: context.storyKey,\n\t\ttrackedChangesConfig,\n\t\tbookmarks,\n\t\thyperlinkConfig,\n\t\tthemeColors: void 0,\n\t\tconverterContext,\n\t\tconverters: converters$1,\n\t\tenableComments\n\t});\n\tconst tableBlock = context.flowBlockCache && !context.blockIdPrefix ? window.fdpMemo.table(node, context, convert) : convert();'],
  ['clear() {\n\t\tthis.#previous.clear();\n\t\tthis.#next.clear();', 'clear() {\n\t\twindow.fdpMemo.forgetTables();\n\t\tthis.#previous.clear();\n\t\tthis.#next.clear();'],
  // On Android a word counted as finished after five seconds without a letter. The keyboard knew nothing of it and
  // wrote the whole word once more with the next letter.
  ['var timeoutComposition = android ? 5e3 : -1;', 'var timeoutComposition = -1;'],
  // A word written over selected text of more than one look: the text goes first, or the first letter comes twice.
  ['editHandlers.compositionstart = editHandlers.compositionupdate = (view) => {\n\tif (!view.composing) {\n\t\tview.domObserver.flush();',
    'editHandlers.compositionstart = editHandlers.compositionupdate = (view) => {\n\tif (!view.composing) {\n\t\tview.domObserver.flush();\n\t\tconst cleared = window.fdpClear(view.state);\n\t\tif (cleared) view.dispatch(cleared.setMeta("fdpCompose", true));'],
  // Taking back a new picture failed, and with it the way to everything before. The picture that is gone was still to get a name.
  ['let foundImages = [];\n\t\t\tif (!trs.some((tr) => tr.docChanged)) return null;', 'let foundImages = [];\n\t\t\tif (!trs.some((tr) => tr.docChanged) || trs.some((tr) => tr.getMeta("history$"))) return null;'],
  // The delete key behind a picture or a new line took the letter before it.
  ['var DELETABLE_INLINE_ATOMS$1 = new Set(["noBreakHyphen", "tab"]);', 'var DELETABLE_INLINE_ATOMS$1 = new Set(["noBreakHyphen", "tab", "image", "lineBreak", "hardBreak"]);'],
  ['var DELETABLE_INLINE_ATOMS = new Set(["noBreakHyphen"]);', 'var DELETABLE_INLINE_ATOMS = new Set(["noBreakHyphen", "tab", "image", "lineBreak", "hardBreak"]);'],
  // One item leaves its list alone, not with all others.
  ['if (firstListNode) if (!hasNonListParagraphs) mode = "remove";', 'if (firstListNode) if (!hasNonListParagraphs) {\n\t\tmode = "remove";\n\t\tparagraphsInSelection = originalParagraphsInSelection;\n\t}'],
  // At the first level of a list nothing happened. Now what was moved to the right goes back.
  ['if (!targets.length) return encounteredNegativeLevel ? true : false;', 'if (!targets.length) return false;'],
  // A style for a paragraph took bold words, colours and raised letters with it. See styles.js.
  ['clearFormattingMarks(pos + 1, pos + paragraphNode.nodeSize - 1);', 'window.fdpRestyle(tr, pos, paragraphNode, FORMATTING_MARK_NAMES);'],
  ['clearFormattingMarks(pos + 1, pos + node.nodeSize - 1);', 'window.fdpRestyle(tr, pos, node, FORMATTING_MARK_NAMES);'],
  // Bold that is turned off where the style is bold is a mark of its own, and the button stayed lit.
  ['const isActiveFromMark = formatting.some((mark) => mark.name === "bold");', 'const isActiveFromMark = formatting.some((mark) => mark.name === "bold") && !hasNegatedFormattingMark(formatting, "bold");'],
  // A look chosen for the next letters put a hidden picture at the caret for the first of them. Keyboards count it as a
  // letter, see looks.js, where the look is kept instead.
  ['if (state.selection instanceof TextSelection && (state.storedMarks || !$pos.textOffset', 'if (state.selection instanceof TextSelection && (!android && state.storedMarks || !$pos.textOffset'],
  ['\t\tview.input.composing = true;\n\t}\n\tscheduleComposeEnd(view, timeoutComposition);', '\t\tview.input.composing = true;\n\t\tif (android && view.state.storedMarks) view.dispatch(view.state.tr.setStoredMarks(null));\n\t}\n\tscheduleComposeEnd(view, timeoutComposition);'],
  ['const toggleMarkCascade = (markName, options = {}) => (', 'window.fdpStyled = (state, editor, name) => isRunPropertyEnabled(getSelectionFormattingState(state, editor)?.styleRunProperties?.[name]);\nconst toggleMarkCascade = (markName, options = {}) => ('],
  // Undo lost text. Letters without a run get one when their word is finished. As a step of its own, and as a change that undo
  // itself brings about, that moved the text without the history knowing: what was taken back next were other letters.
  // So the run is put around the letters, belongs to the word, and the history always hears of it.
  ['tr.replaceWith(from$1, to, runNode));\n\tnormalizeSelectionIntoRun', `{
		tr.step(new ReplaceAroundStep$1(from$1, to, from$1, to, new Slice(Fragment$1.from(runNode.type.create(runNode.attrs)), 0, 0), 1, true));
		for (const mark of runNode.firstChild.marks) tr.addMark(from$1 + 1, to + 1, mark);
	});
	normalizeSelectionIntoRun`],
  ['pendingRanges = [];\n\t\tif (tr) view.dispatch(tr);', 'pendingRanges = [];\n\t\tif (tr) view.dispatch(tr.setMeta("fdpWrap", true));'],
  ['let newGroup = history$1.prevTime == 0 || !appended && history$1', 'let newGroup = history$1.prevTime == 0 || !appended && !tr.getMeta("fdpWrap") && history$1'],
  ['return new HistoryState(history$1.done.addTransform(tr, void 0, options, mustPreserveItems(state)), history$1.undone, rangesFor(tr.mapping.maps)', 'return new HistoryState(history$1.done.addTransform(tr, void 0, options, mustPreserveItems(state)), history$1.undone.addMaps(tr.mapping.maps), rangesFor(tr.mapping.maps)'],
  ['else return new HistoryState(history$1.done, history$1.undone.addTransform(', 'else return new HistoryState(history$1.done.addMaps(tr.mapping.maps), history$1.undone.addTransform('],
  // The Enter key of Android was left to the browser, which put a space or a line break instead of a new paragraph.
  // Keyboards send it as a key, as the letter "\n", or together with the word that it finishes.
  // The event fdpfinish ends a word at once. Otherwise that comes a moment later and puts the caret back.
  ['handlers$1.beforeinput = (view, _event) => {', `handlers$1.fdpfinish = (view) => {
	view.domObserver.forceFlush();
	clearTimeout(view.input.composingTimeout);
	endComposition(view);
};
function fdpEnter(view) {
	const enter = keyEvent(13, "Enter");
	enter.shiftKey = view.input.shiftKey;
	view.someProp("handleKeyDown", (f) => f(view, enter));
}
handlers$1.beforeinput = (view, _event) => {
	const key = _event.inputType == "insertParagraph" || _event.inputType == "insertLineBreak";
	const lines = key ? ["", ""] : /^insert(Composition)?Text$/.test(_event.inputType) ? (_event.data || "").split("\\n") : [];
	if (chrome && android && lines.length > 1) {
		view.input.fdpEnter = !_event.cancelable && !lines[lines.length - 1];
		if (_event.cancelable) {
			_event.preventDefault();
			if (view.composing) endComposition(view);
			else view.domObserver.forceFlush();
			lines.forEach((text, i) => {
				if (i) fdpEnter(view);
				if (text) view.dispatch(view.state.tr.insertText(text).scrollIntoView());
			});
			return;
		}
	}`],
  ['editHandlers.compositionend = (view, event) => {', `editHandlers.compositionend = (view, event) => {
	if (view.input.fdpEnter) {
		view.input.fdpEnter = false;
		setTimeout(() => {
			view.domObserver.forceFlush();
			endComposition(view);
			fdpEnter(view);
		});
	}`],
  // A look chosen for the next letters stayed chosen after a tap somewhere else in the document.
  ['nextSelection.empty && editor.state.storedMarks) tr.setStoredMarks(', 'nextSelection.empty && editor.state.storedMarks && nextSelection.eq(editor.state.selection)) tr.setStoredMarks('],
  // Parts of a file with nothing in them, and rows within controls, see names.js.
  ['return JSON.parse(import_lib.xml2json(newXml, null, 2));', 'return window.fdpWhole(JSON.parse(import_lib.xml2json(newXml, null, 2)));'],
  // A word that a keyboard is still writing was made a tracked change after each letter, which put the next one elsewhere.
  ['const protectsExistingTrackedReviewState = transactionTouchesTrackedReviewState(prevState, transactionToApply);', 'const protectsExistingTrackedReviewState = !isCompositionTransaction(transactionToApply) && !this.view?.composing && transactionTouchesTrackedReviewState(prevState, transactionToApply);'],
  // A paragraph taken out of a list that its style puts it into was back in it after saving.
  ['const paragraphProperties = carbonCopy(attrs.paragraphProperties || {});\n\tif (params?.isFinalDoc', 'const paragraphProperties = carbonCopy(attrs.paragraphProperties || {});\n\tif (paragraphProperties.numberingProperties === null) paragraphProperties.numberingProperties = { numId: 0, ilvl: 0 };\n\tif (params?.isFinalDoc'],
  // What could not be read was shown as an empty document, and saved as one.
  ['const documentData = converter.getSchema(editor);', 'const documentData = converter.getSchema(editor);\n\tif (!documentData) window.fdpUnread(converter.fdpError);'],
  ['result = createDocumentJson(this.convertedXml, this, editor);\n\t\t} catch (error) {', 'result = createDocumentJson(this.convertedXml, this, editor);\n\t\t} catch (error) {\n\t\t\tthis.fdpError = error;'],
  // Links are printed as they look on the page, without their address behind them.
  ['.superdoc-link::after {\n    content: " (" attr(href) ")";', '.superdoc-link::after {\n    content: none;'],
  // What follows was lost, or made the file unreadable, when a document was saved.
  // Embedded tables, equations of old versions and other objects: only the parts that are XML are known here, so a missing
  // one of another kind is no mistake.
  ['if (!(resolveOpcTargetPath(target, "word") in convertedXml)) if (!isImageType(type)) {', 'if (!(resolveOpcTargetPath(target, "word") in convertedXml) && (isImageType(type) || /\\.(xml|rels)$/i.test(target))) if (!isImageType(type)) {'],
  // Endnotes were read but never written.
  ['footnoteReference: translator$33,', 'footnoteReference: translator$33,\n\t\tendnoteReference: translator$37,'],
  // A rectangle of older versions with text in it was taken for a line.
  ['if (node.elements?.find((el) => el.name === "v:rect")) return {', 'if (node.elements?.find((el) => el.name === "v:rect" && !el.elements?.some((c) => c.name === "v:textbox"))) return {'],
  // A text box with a table or a control in it became plain lines.
  ['txbxContent.elements = liveParagraphs;', 'if (!window.fdpSameBox(txbxContent, liveParagraphs)) txbxContent.elements = liveParagraphs;'],
  // WordArt became a picture. For other pictures the first of these two gives nothing, and the second is asked.
  ['image: [translator$12, translator$31],', 'image: [translator$31, translator$12],'],
  // Pictures in tables got smaller every time.
  ['if (tableCell) {\n\t\tconst maxWidthEmu', 'if (false) {\n\t\tconst maxWidthEmu'],
  // Narrow cells of a table were left out.
  ['if (cell.attrs?.__placeholder) return true;\n\tconst widths = cell.attrs?.colwidth;', 'if (cell.attrs?.__placeholder) return true;\n\treturn false;\n\tconst widths = cell.attrs?.colwidth;'],
  // With a picture in a comment a document could not be saved at all.
  [': comment.commentJSON ? [comment.commentJSON] : []).map((node) => translator.decode({\n\t\teditor,\n\t\tnode\n\t}))', ': comment.commentJSON ? [comment.commentJSON] : []).map((node) => translator.decode({\n\t\teditor,\n\t\tnode,\n\t\trelationships: [],\n\t\tmedia: {},\n\t\tfilename: "comments.xml",\n\t\tcurrentPartPath: "word/comments.xml"\n\t}))'],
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
  entryPoints: ['src/redraw.js'], bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outfile: `${out}/drawings.js`, logLevel: 'info',
});
const editor = await build({
  entryPoints: ['src/word.js'], write: false, bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outfile: `${out}/word.js`,
  define: { 'process.env.NODE_ENV': '"production"' },
  logLevel: 'info',
  plugins: [correct],
});
// Nothing is written unless every correction found its place.
if (applied.some((n) => n !== 1)) throw new Error(`Corrections applied ${applied} times instead of once each`);
await writeFile(`${out}/word.js`, editor.outputFiles[0].contents);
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

// ---- Presentations ----------------------------------------------------------------------------

const slides = '../app/src/main/assets/slides';
await mkdir(slides, { recursive: true });
/** Corrections to the renderer. Each must apply exactly once here too. */
const drawn = [
  // Charts as lines and letters, not as pictures, and finished at once: they are printed.
  ['import { CanvasRenderer as ym } from "echarts/renderers";', 'import { SVGRenderer as ym } from "echarts/renderers";'],
  ['const a = ur.init(e);\n    a.setOption(t)', 'const a = ur.init(e, null, { renderer: "svg" });\n    a.setOption({ ...t, animation: false })'],
  ['Ax(l, e.size), s && (n.style.boxSizing', 'window.fdpChart.tidy(l, e.size), Ax(l, e.size), s && (n.style.boxSizing'],
  ['position: ux(i.position),', 'position: ux(i.position), asked: i.position,'],
  ['y = fy(t), x = ky(e, t) ?? y', 'y = window.fdpChart.soft(fy(t)), x = ky(e, t) ?? y'],
  // Films are never shown, only their first picture. They would fill the memory for nothing.
  ['r = Object.entries(a.files).filter(([, m]) => !m.dir);', 'r = Object.entries(a.files).filter(([name, m]) => !m.dir && !window.fdpFilm(name));'],
  // An equation has a picture beside it for programs that cannot write it. An old web view is one.
  ['function _s(e) {\n  var i;', 'function _s(e) {\n  var i;\n  if (!window.fdpMath()) return;'],
  // Signs of Wingdings/Symbol in bullets and runs.
  ['q.textContent = Be + " ";', 'G.bulletChar && (Be = window.fdpSign(Be, G.bulletFont)), q.textContent = Be + " ";'],
  ['for (const [q, te] of R.runs.entries()) {', 'for (let [q, te] of R.runs.entries()) {\n      te = window.fdpRun(te);'],
  // Other fonts have these signs wider, and they would touch the text.
  ['const Oe = G.bulletSizePt ?? de * (G.bulletSizePct ?? 1);', 'const Oe = (G.bulletSizePt ?? de * (G.bulletSizePct ?? 1)) * (G.bulletChar && Be !== G.bulletChar && !/[•▪]/.test(Be) ? 0.8 : 1);'],
  // Numbers of lists.
  ['let Be = "";', 'let Be = "";\n    const mine = W && G.bulletNone !== !0 && !G.bulletChar && G.bulletAutoNum ? `${G.bulletAutoNum}:${G.bulletAutoNumStartAt ?? 1}` : "";\n    if (W) for (const k of [...p.keys()]) (k > T || k === T && p.get(k).mine !== mine) && p.delete(k);'],
  ['const q = `${T}:${G.bulletAutoNum}`, te = G.bulletAutoNumStartAt ?? p.get(q) ?? 1;\n        Be = Ef(G.bulletAutoNum, te), p.set(q, te + 1);', 'const te = p.get(T)?.next ?? G.bulletAutoNumStartAt ?? 1;\n        Be = window.fdpNumber(G.bulletAutoNum, te) ?? Ef(G.bulletAutoNum, te), p.set(T, { mine, next: te + 1 });'],
  // Border of a picture follows its form.
  ['const v = m.mode === "orthographic-top-bevel" ? u : void 0;', 'const v = u;\n    u && m.mode !== "orthographic-top-bevel" && (n.style.overflow = "visible", n.style.border = "", n.style.boxSizing = "");'],
  ['u.style.overflow = (l == null ? void 0 : l.mode) === "orthographic-top-bevel" ? "visible" : "hidden";', 'u.style.overflow = (l == null ? void 0 : l.mode) === "orthographic-top-bevel" || d ? "visible" : "hidden";'],
  // Tables grow, lines of cells have the usual height, turned cells.
  ['a.style.width = `${e.size.w}px`, a.style.height = `${e.size.h}px`, a.style.overflow = "hidden";\n  const r = [];', 'a.style.width = `${e.size.w}px`, a.style.height = `${e.size.h}px`;\n  const r = [];'],
  ['defaultLineHeight: "1",\n          trimOuterParagraphSpacing', 'defaultLineHeight: "1.18",\n          trimOuterParagraphSpacing'],
  ['const b = _d(e) ? document.createElement("div") : g, $ = _d(e);', 'const turn = k.properties?.attr("vert"), up = turn === "vert270", down = turn === "vert" || turn === "eaVert";\n        const b = _d(e) || up || down ? document.createElement("div") : g, $ = _d(e);\n        (up || down) && Object.assign(b.style, { writingMode: "vertical-rl", display: "inline-block", maxHeight: `${Math.max(h.height - 8, 20)}px`, transform: up ? "rotate(180deg)" : "" });'],
  // No shrinking of text that PowerPoint lets run over.
  ['(Ue === "none" || Ue === void 0 && Sd(_)), _t', 'Ue === "none", _t'],
  ['Xt < 1 ? (I.style.transform ||', 'Xt < 1 && !oe && Xt < 0.8 ? (I.style.overflowX = I.style.overflowY = "visible", I.style.whiteSpace = nt) : Xt < 1 ? (I.style.transform ||'],
  // Columns.
  ['Ee === "t" ? I.style.justifyContent = "flex-start"', 'const many = (ae ? ae.numAttr("numCol") : void 0) ?? (fe ? fe.numAttr("numCol") : void 0);\n        many > 1 && !be && (I.dataset.columns = "1", I.style.display = "block", I.style.columnCount = String(many), I.style.columnGap = `${Z((ae ? ae.numAttr("spcCol") : void 0) ?? 0)}px`, I.style.columnFill = "auto");\n        ((ae ? ae.attr("anchorCtr") : void 0) ?? (fe ? fe.attr("anchorCtr") : void 0)) === "1" && !be && (I.dataset.middle = "1");\n        Ee === "t" ? I.style.justifyContent = "flex-start"'],
  // Text in a shape turned over both ways.
  ['I.style.transformOrigin = "center center"), e.flipH || e.flipV) {', 'I.style.transformOrigin = "center center"), !!e.flipH !== !!e.flipV) {'],
  // Inner shadow.
  ['u.setAttribute("in", "innerBlur"), u.setAttribute("in2", "SourceAlpha"), u.setAttribute("operator", "in")', 'u.setAttribute("in", "SourceAlpha"), u.setAttribute("in2", "innerBlur"), u.setAttribute("operator", "out")'],
  // Washed out pictures.
  ['a = (e.numAttr("contrast") ?? 0) / 1e5;\n  if (i === 0', 'a = (e.numAttr("contrast") ?? 0) / 1e5;\n  i === 0.7 && a === -0.7 && (i = 0.5);\n  if (i === 0'],
  ['function p1(e, t, n) {\n  const i =', 'function p1(e, t, n) {\n  let i ='],
  ['const p = (c.numAttr("contrast") ?? 0) / 1e5, h = (c.numAttr("bright") ?? 0) / 1e5;', 'const p = (c.numAttr("contrast") ?? 0) / 1e5, washed = (c.numAttr("bright") ?? 0) / 1e5, h = washed === 0.7 && p === -0.7 ? 0.5 : washed;'],
  // A colour made transparent.
  ['const b = r.child("biLevel");\n  if', 'const gone = r.child("clrChange");\n  gone.exists() && Te(gone.child("clrTo"), t).alpha === 0 && window.fdpClear(k, Te(gone.child("clrFrom"), t).color);\n  const b = r.child("biLevel");\n  if'],
  // Labels of bars that make up 100 %.
  ['return te === 0 || te === null ? "" : Vt(te, f ? "0%" : Le.formatCode ?? Be);', 'const own = f ? ee.values[Re.dataIndex] : te;\n          return own === 0 || own == null ? "" : Vt(own, Le.formatCode ?? Be);'],
  // Percents of strict files.
  ['const i = Number(n);\n    return Number.isNaN(i) ? void 0 : i;\n  }\n  /**\n   * Find the first child', 'const i = n.endsWith("%") ? Number(n.slice(0, -1)) * 1e3 : Number(n);\n    return Number.isNaN(i) ? void 0 : i;\n  }\n  /**\n   * Find the first child'],
  // Words along an arch: whole, in their font.
  ['k.textContent = i, f.appendChild(k), c.appendChild(f), c;', 'k.textContent = i, f.appendChild(k), c.appendChild(f), window.fdpArch(p, f, k), c;'],
  // Outer borders of a table style are for its edge only.
  ['    ["right", "borderRight"]\n  ];\n  s.child("insideH")', `    ["right", "borderRight"]
  ].filter(([side]) => {
    const part = t.element?.parentElement?.localName ?? "", row = /Row|H$/.test(part), col = /Col|V$/.test(part);
    if (/Cell$/.test(part) || i === void 0 || a === void 0) return !0;
    return side === "top" ? row || i === 0 : side === "bottom" ? row || i + l >= r : side === "left" ? col || a === 0 : col || a + d >= o;
  });
  s.child("insideH")`],
  ['o.length > 0 && f.setAttribute("font-family", si(o))', 'f.setAttribute("font-family", si(o.length ? o : [t.theme.minorFont.latin || "Calibri"]))'],
  // The picture as a sign of a list: a dot in its place.
  ['t.child("buNone").exists() && (e.bulletNone', 't.child("buBlip").exists() && (e.bulletChar = "\\u2022", e.bulletFont = void 0, e.bulletAutoNum = void 0, e.bulletNone = !1), t.child("buNone").exists() && (e.bulletNone'],
  // Text in a pie: the standard itself mixes up two sides.
  ['r = Mu(a, t, n, i), o = a.textRectangle, l =', 'r = Mu(a, t, n, i), o = a.name === "pie" ? { ...a.textRectangle, top: a.textRectangle.right, right: a.textRectangle.top } : a.textRectangle, l ='],
  // A series without a colour takes that of its number.
  ['      colorHex: $,\n      dataPointColors: M,', '      colorHex: $ ?? ((k0) => { const all = hc(t); return all.length && e.localName !== "stockChart" && (k0 > 0 || e.children("ser").length > 1) ? Ry(all[k0 % all.length], k0 % (2 * all.length) < all.length ? 1 : 0.6) : void 0; })(i.child("idx").numAttr("val") ?? n.length),\n      dataPointColors: M,'],
  // For changing the text, see slidesedit.js.
  ['function Ws(e) {\n  if (!e.exists()) return;', 'window.fdpParse = (xml) => Ws(new Ut(xml));\nfunction Ws(e) {\n  if (!e.exists()) return;'],
  ['  return {\n    bodyProperties: t.exists() ? t : void 0,\n    listStyle: n.exists() ? n : void 0,\n    paragraphs: i\n  };', '  const body = {\n    bodyProperties: t.exists() ? t : void 0,\n    listStyle: n.exists() ? n : void 0,\n    paragraphs: i,\n    xml: e.element\n  };\n  window.fdpBodies.set(e.element, body);\n  return body;'],
  ['  if (!i.style.whiteSpace) {\n    const E = ((y = r.bodyProperties)', '  i.fdpBody = e.xml;\n  if (!i.style.whiteSpace) {\n    const E = ((y = r.bodyProperties)'],
  // Links to other slides.
  ['const Q = document.createElement("span"), he = H.hlinkSlideIndex;', 'const Q = document.createElement("a"), he = H.hlinkSlideIndex;\n        Q.href = `#slide${he + 1}`;'],
  // Plain tables.
  ['a.push(J("wholeTbl", { textColor: "tx1" }));\n    const r = Ce("tx1", \'alpha val="40000"\');\n    a.push(J("band1H", { fill: r })), a.push(J("band1V", { fill: r }));', 'a.push(J("wholeTbl", { textColor: "tx1" }));'],
  ['i.push(J("wholeTbl", { borders: a }));\n    const r = Ce("tx1", \'alpha val="20000"\');\n    return i.push(J("band1H", { fill: r })), i.push(J("band1V", { fill: r })), ln(', 'i.push(J("wholeTbl", { borders: a }));\n    return ln('],
];
const redraw = {
  name: 'redraw',
  setup: (b) => b.onLoad({ filter: /aiden0z-pptx-renderer\.es\.js$/ }, async ({ path }) => {
    let contents = await readFile(path, 'utf8');
    for (const [from, to] of drawn) {
      if (contents.split(from).length !== 2) throw new Error(`Found ${contents.split(from).length - 1} times: ${from}`);
      contents = contents.replace(from, () => to);
    }
    return { contents, loader: 'js' };
  }),
};
await build({
  entryPoints: ['src/slides.js'], bundle: true, minify: true, format: 'iife', legalComments: 'none',
  target: 'chrome87', platform: 'browser', outfile: `${slides}/slides.js`, logLevel: 'info',
  define: { 'process.env.NODE_ENV': '"production"' }, plugins: [redraw],
});
await copyFile('src/slides.css', `${slides}/slides.css`);
await copyFile('src/slides.html', `${slides}/index.html`);
