/**
 * The sizes of panels that stand side by side (ADR-156): the main one (a map, a list) takes what is left, the others have the width the
 * person gave them. A width is kept by its distance from the main column (-1 before it, 1 after it), so it survives a column that
 * is hidden for a while. A negative width is a panel folded away, with the width it returns to.
 */
export type Sizes = Record<string, number>;
export const MIN_SIDE = 160;
export const MIN_MAIN = 240;
/** Dragged narrower than this, a panel folds away. */
export const FOLD_AT = 90;

/** The width of each column: the main one is null (it takes the rest). `held`: columns whose width the page decides now. */
export function columns(base: number[], main: number, sizes: Sizes, held: Record<string, boolean> = {}): (number | null)[] {
  const room = base.reduce((n, w) => n + w, 0) - MIN_MAIN;
  const chosen = (i: number) => !held[i - main] && sizes[i - main] != null;
  const want = base.map((w, i) => (i === main ? 0 : chosen(i) ? (sizes[i - main] < 0 ? 0 : Math.max(MIN_SIDE, sizes[i - main])) : w));
  // a smaller window: what the person widened gives way first, never the main column
  let over = want.reduce((n, w) => n + w, 0) - room;
  for (let i = 0; i < want.length && over > 0; i++) {
    if (i === main || !chosen(i) || !want[i]) continue;
    const less = Math.min(over, want[i] - MIN_SIDE);
    want[i] -= less;
    over -= less;
  }
  return want.map((w, i) => (i === main ? null : Math.round(w)));
}

/** A dragged width: folded when very narrow, otherwise within its limits. `was` is the width it returns to. */
export function dragged(px: number, was: number, most: number, min = MIN_SIDE, fold = FOLD_AT): number {
  if (px < fold) return -Math.max(min, Math.abs(was));
  return Math.round(Math.max(min, Math.min(px, Math.max(min, most))));
}

/** The column a separator (between columns i and i+1) sizes: the one that is not the main column. */
export const sized = (separator: number, main: number) => (separator < main ? separator : separator + 1);

export function loadSizes(id: string): Sizes {
  try {
    const v = JSON.parse(localStorage.getItem('tmrkz-split-' + id) ?? '{}') as Record<string, unknown>;
    return Object.fromEntries(Object.entries(v ?? {}).filter((e): e is [string, number] => typeof e[1] === 'number' && Number.isFinite(e[1]) && e[1] !== 0));
  } catch {
    return {};
  }
}

export function saveSizes(id: string, s: Sizes) {
  try {
    if (Object.keys(s).length) localStorage.setItem('tmrkz-split-' + id, JSON.stringify(s));
    else localStorage.removeItem('tmrkz-split-' + id);
  } catch {
    /* not kept: the page still works */
  }
}

/** The page is drawn at 90 % (html{zoom:.9}); the pointer moves in window pixels. */
export const pageZoom = () => parseFloat(getComputedStyle(document.documentElement).getPropertyValue('zoom')) || 1;
