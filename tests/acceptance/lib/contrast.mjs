/** In the page: text whose contrast on what is behind it is under WCAG AA. */
export function audit() {
  const parse = (c) => {
    const m = c.match(/rgba?\(([^)]+)\)/);
    if (!m) return null;
    const p = m[1].split(/[ ,/]+/).filter(Boolean).map(Number);
    return { r: p[0], g: p[1], b: p[2], a: p.length > 3 ? p[3] : 1 };
  };
  const over = (top, under) => ({ r: top.r * top.a + under.r * (1 - top.a), g: top.g * top.a + under.g * (1 - top.a), b: top.b * top.a + under.b * (1 - top.a), a: 1 });
  const lum = (c) => {
    const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; };
    return 0.2126 * f(c.r) + 0.7152 * f(c.g) + 0.0722 * f(c.b);
  };
  const behind = (el) => {
    const stack = [];
    for (let e = el; e; e = e.parentElement) {
      const s = getComputedStyle(e);
      // a gradient is measured by its most opaque colour, so text over one is not left out
      const stops = s.backgroundImage === 'none' ? [] : (s.backgroundImage.match(/rgba?\([^)]+\)/g) ?? []).map(parse).sort((x, y) => y.a - x.a);
      const c = stops.length && stops[0].a > 0.5 ? stops[0] : parse(s.backgroundColor);
      if (c && c.a > 0) {
        stack.push(c);
        if (c.a >= 0.999) break;
      }
    }
    let base = { r: 255, g: 255, b: 255, a: 1 };
    for (let i = stack.length - 1; i >= 0; i--) base = over(stack[i], base);
    return { base };
  };
  const found = new Map();
  let measured = 0;
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  for (let n = walker.nextNode(); n; n = walker.nextNode()) {
    const text = n.textContent.trim();
    const el = n.parentElement;
    if (!text || !el || el.closest('.maplibregl-map, .leaflet-container, svg, option, script, style, [aria-hidden="true"], .fs-handle-label')) continue; // the label sits below its handle, on the card
    const box = el.getBoundingClientRect();
    if (box.width < 2 || box.height < 2) continue;
    const s = getComputedStyle(el);
    if (s.visibility === 'hidden' || s.display === 'none' || el.closest('[hidden]') || el.closest(':disabled')) continue;
    const { base } = behind(el);
    const c = parse(s.color);
    if (!c) continue;
    const fg = over(c, base);
    const hi = Math.max(lum(fg), lum(base));
    const lo = Math.min(lum(fg), lum(base));
    const ratio = (hi + 0.05) / (lo + 0.05);
    const size = parseFloat(s.fontSize);
    const need = size >= 24 || (size >= 18.66 && Number(s.fontWeight) >= 700) ? 3 : 4.5;
    measured++;
    if (ratio < need) {
      const key = (el.className && typeof el.className === 'string' ? el.tagName.toLowerCase() + '.' + el.className.trim().split(/\s+/).join('.') : el.tagName.toLowerCase()) + ' ' + s.color + ' on ' + `rgb(${Math.round(base.r)},${Math.round(base.g)},${Math.round(base.b)})`;
      if (!found.has(key)) found.set(key, `${ratio.toFixed(2)} «${text.slice(0, 24)}» ${key}`);
    }
  }
  const brightPanels = document.documentElement.dataset.theme === 'dark'
    ? [...document.querySelectorAll('main *')].filter((e) => {
        const c = parse(getComputedStyle(e).backgroundColor);
        const b = e.getBoundingClientRect();
        return c && c.a > 0.9 && lum(c) > 0.6 && b.width > 120 && b.height > 40 && !e.closest('.maplibregl-map, .leaflet-container');
      }).slice(0, 6).map((e) => e.tagName.toLowerCase() + '.' + String(e.className).slice(0, 50))
    : [];
  return { measured, low: [...found.values()], brightPanels };
}
