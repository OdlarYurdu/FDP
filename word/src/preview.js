// While a document is being written as a PDF, its page is already shown. See Preview.kt.

/** The page is as wide as the paper, and the phone makes it smaller until it fits. */
export const fit = (width) => { document.querySelector('meta[name=viewport]').content = `width=${Math.ceil(width)}`; };

/** Letters turn white in the dark, and only on the screen: what is printed stays as it is. */
export const darken = () => document.documentElement.classList.add('dark');

/** The sheet at the upper edge of the screen, and how much of it is above that edge. */
export function place(sheets) {
  const all = [...document.querySelectorAll(sheets)];
  const top = window.visualViewport?.offsetTop ?? 0;
  const at = all.findIndex((s) => s.getBoundingClientRect().bottom > top + 1);
  if (at < 0) return null;
  const box = all[at].getBoundingClientRect();
  return { page: at, part: Math.min(0.99, Math.max(0, (top - box.top) / box.height)) };
}
