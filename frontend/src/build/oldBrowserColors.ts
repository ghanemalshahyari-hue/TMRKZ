/**
 * color-mix() for the browsers that lack it (owner, 17 Dec 2026; ADR-136). The VM's users browse with Edge 105; color-mix() came
 * with 111. A browser that does not know it treats `background: color-mix(in srgb, var(--paper) 92%, transparent)` as no background at
 * all, because of the var(): the cards over the map turned transparent. At build time every mix is worked out for the light and
 * the dark theme and written first as a plain colour; the original follows inside @supports, so newer browsers read what they
 * always read. A mix of a colour known only on the page (a variable set per element) falls back to its stronger colour.
 */
import type { AtRule, Declaration, Plugin, Root, Rule } from 'postcss';

type Rgba = [number, number, number, number];
export type ThemeVars = { light: Map<string, string>; dark: Map<string, string> };
const SUPPORTS = '(color: color-mix(in srgb, red, red))';

/** The text between the brackets that open at `open`, and where they close. */
function inside(text: string, open: number): [string, number] {
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === '(') depth++;
    if (text[i] === ')' && --depth === 0) return [text.slice(open + 1, i), i];
  }
  throw new Error('unbalanced brackets: ' + text);
}

/** Split at the commas outside brackets. */
function parts(text: string): string[] {
  const out: string[] = [];
  let depth = 0;
  let at = 0;
  for (let i = 0; i < text.length; i++) {
    if (text[i] === '(') depth++;
    else if (text[i] === ')') depth--;
    else if (text[i] === ',' && depth === 0) (out.push(text.slice(at, i).trim()), (at = i + 1));
  }
  return [...out, text.slice(at).trim()];
}

function parse(color: string): Rgba | null {
  const c = color.trim().toLowerCase();
  if (c === 'transparent') return [0, 0, 0, 0];
  if (c === 'white') return [255, 255, 255, 1];
  if (c === 'black') return [0, 0, 0, 1];
  const hex = /^#([0-9a-f]{3,8})$/.exec(c)?.[1];
  if (hex && [3, 4, 6, 8].includes(hex.length)) {
    const full = hex.length < 6 ? [...hex].map((x) => x + x).join('') : hex;
    const n = (i: number) => parseInt(full.slice(i, i + 2), 16);
    return [n(0), n(2), n(4), full.length === 8 ? n(6) / 255 : 1];
  }
  const rgb = /^rgba?\(([^()]+)\)$/.exec(c)?.[1].split(/[\s,/]+/).filter(Boolean);
  if (rgb && rgb.length >= 3) {
    const v = rgb.map((x) => (x.endsWith('%') ? parseFloat(x) / 100 : parseFloat(x)));
    if (v.every(Number.isFinite)) return [v[0], v[1], v[2], v[3] ?? 1];
  }
  return null;
}

/** A colour as written, worked out in one theme; null when it depends on something only the page knows. */
export function resolve(value: string, vars: Map<string, string>, depth = 0): Rgba | null {
  const v = value.trim();
  if (depth > 12) return null;
  if (v.startsWith('var(')) {
    const [body, end] = inside(v, 3);
    if (end !== v.length - 1) return null;
    const [name, ...rest] = parts(body);
    const known = vars.get(name);
    return known !== undefined ? resolve(known, vars, depth + 1) : rest.length ? resolve(rest.join(', '), vars, depth + 1) : null;
  }
  if (v.startsWith('color-mix(')) {
    const m = mix(v);
    const a = m && resolve(m.a, vars, depth + 1);
    const b = m && resolve(m.b, vars, depth + 1);
    return m && a && b ? blend(a, b, m.share) : null;
  }
  return parse(v);
}

/** The two colours of `color-mix(in srgb, A p%, B)` and A's share. */
function mix(text: string): { a: string; b: string; share: number } | null {
  const [space, first, second] = parts(inside(text, text.indexOf('('))[0]);
  const a = /^(.*?)\s+([\d.]+)%$/.exec(first ?? '');
  const b = /^(.*?)\s+([\d.]+)%$/.exec(second ?? '');
  if (space !== 'in srgb' || !first || !second || (a && b)) return null;
  return { a: a ? a[1] : first, b: b ? b[1] : second, share: a ? Number(a[2]) / 100 : b ? 1 - Number(b[2]) / 100 : 0.5 };
}

function blend(a: Rgba, b: Rgba, share: number): Rgba {
  const alpha = a[3] * share + b[3] * (1 - share);
  const one = (i: 0 | 1 | 2) => (alpha === 0 ? 0 : (a[i] * a[3] * share + b[i] * b[3] * (1 - share)) / alpha);
  return [one(0), one(1), one(2), alpha];
}

const write = ([r, g, b, a]: Rgba) => {
  const n = [r, g, b].map(Math.round);
  return a >= 0.9995 ? `rgb(${n.join(', ')})` : `rgba(${n.join(', ')}, ${Number(a.toFixed(3))})`;
};

/** A plain value for an old browser: one variable per mix, defined for each theme by `define`. */
export function plain(value: string, vars: ThemeVars, define: (light: string, dark: string) => string): string {
  let out = '';
  let at = 0;
  for (let i = value.indexOf('color-mix('); i >= 0; i = value.indexOf('color-mix(', at)) {
    const [, end] = inside(value, i + 'color-mix'.length);
    const text = value.slice(i, end + 1);
    const light = resolve(text, vars.light);
    const dark = resolve(text, vars.dark);
    const m = mix(text);
    if (!m) throw new Error('a color-mix() this build cannot read: ' + text);
    out += value.slice(at, i) + (light && dark ? define(write(light), write(dark)) : m.share >= 0.35 ? m.a : m.b);
    at = end + 1;
  }
  return out + value.slice(at);
}

/** The theme variables of the stylesheets: `:root`, and what each theme sets over it. A name given two values elsewhere is left out. */
export function themeVars(sheets: Root[]): ThemeVars {
  const base = new Map<string, string>();
  const light = new Map<string, string>();
  const dark = new Map<string, string>();
  for (const sheet of sheets) {
    sheet.walkDecls(/^--/, (d) => {
      const rule = d.parent as Rule;
      if (rule.type !== 'rule' || (rule.parent?.type !== 'root')) return;
      for (const s of rule.selectors) {
        const to = s === ':root' ? base : /^:root\[data-theme=['"]?light['"]?\]$/.test(s) ? light : /^:root\[data-theme=['"]?dark['"]?\]$/.test(s) ? dark : null;
        to?.set(d.prop, d.value);
      }
    });
  }
  return { light: new Map([...base, ...light]), dark: new Map([...base, ...dark]) };
}

export function oldBrowserColors(vars: () => ThemeVars): Plugin {
  return {
    postcssPlugin: 'tmrkz-old-browser-colors',
    OnceExit(root, { AtRule: NewAtRule, Rule: NewRule, Declaration: NewDecl }) {
      const defined = new Map<string, string>();
      const lines = { light: [] as string[][], dark: [] as string[][] };
      const define = (l: string, d: string) => {
        if (l === d) return l;
        const key = l + '|' + d;
        let name = defined.get(key);
        if (!name) {
          name = '--mix-' + [...key].reduce((h, c) => (Math.imul(h, 31) + c.charCodeAt(0)) >>> 0, 7).toString(36);
          defined.set(key, name);
          lines.light.push([name, l]);
          lines.dark.push([name, d]);
        }
        return `var(${name})`;
      };
      const rules = new Set<Rule>();
      root.walkDecls((d) => {
        const rule = d.parent as Rule;
        if (!d.value.includes('color-mix(') || rule.type !== 'rule') return;
        for (let p: unknown = rule.parent; p; p = (p as AtRule).parent) {
          const at = p as AtRule;
          // a step of an animation cannot hold @supports: an old browser skips that step's colour
          if (at.type === 'atrule' && (/keyframes$/.test(at.name) || (at.name === 'supports' && at.params.includes('color-mix')))) return;
        }
        rules.add(rule);
      });
      for (const rule of rules) {
        const again = new NewRule({ selector: rule.selector });
        const decls = rule.nodes.filter((n): n is Declaration => n.type === 'decl');
        const mixed = decls.filter((d) => d.value.includes('color-mix('));
        decls.forEach((d, i) => {
          const mine = mixed.includes(d);
          const later = decls.slice(i + 1).some((x) => x.prop === d.prop && !(d.important && !x.important));
          // a longhand written after a mixed shorthand is repeated with it, or the shorthand would undo it
          const follows = decls.slice(0, i).some((x) => mixed.includes(x) && d.prop.startsWith(x.prop + '-'));
          if ((mine && !later) || follows) again.append(d.clone());
        });
        for (const d of mixed) d.value = plain(d.value, vars(), define);
        if (again.nodes.length) rule.after(new NewAtRule({ name: 'supports', params: SUPPORTS, nodes: [again] }));
      }
      for (const theme of ['dark', 'light'] as const) {
        if (!lines[theme].length) continue;
        const nodes = lines[theme].map(([prop, value]) => new NewDecl({ prop, value }));
        root.prepend(new NewRule({ selector: theme === 'light' ? ':root' : ":root[data-theme='dark']", nodes }));
      }
    },
  };
}
