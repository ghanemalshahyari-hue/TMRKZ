import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import postcss from 'postcss';
import { describe, expect, it } from 'vitest';
import { oldBrowserColors, plain, resolve, themeVars } from './oldBrowserColors';

const vars = {
  light: new Map([['--paper', '#fffcf6'], ['--accent', '#8b5a2b'], ['--panel', 'var(--paper)']]),
  dark: new Map([['--paper', '#22201d'], ['--accent', '#c9a063'], ['--panel', 'var(--paper)']]),
};
const run = (css: string) => postcss([oldBrowserColors(() => vars)]).process(css, { from: undefined }).css;

describe('colours for a browser without color-mix() (ADR-136)', () => {
  it('works a mix out as the browser would', () => {
    expect(resolve('color-mix(in srgb, #000 50%, #fff)', new Map())).toEqual([127.5, 127.5, 127.5, 1]);
    expect(resolve('color-mix(in srgb, var(--panel) 92%, transparent)', vars.light)).toEqual([255, 252, 246, 0.92]);
    expect(resolve('color-mix(in srgb, var(--unknown, #fff) 40%, transparent)', vars.light)?.[3]).toBeCloseTo(0.4);
    expect(resolve('color-mix(in srgb, var(--unknown) 40%, transparent)', vars.light)).toBeNull();
  });
  it('writes the plain colour first, per theme, and the mix after it for newer browsers', () => {
    const css = run('.card { background: color-mix(in srgb, var(--panel) 92%, transparent); color: red }');
    expect(css).toMatch(/:root \{\s*--mix-\w+: rgba\(255, 252, 246, 0\.92\)/);
    expect(css).toMatch(/:root\[data-theme='dark'\] \{\s*--mix-\w+: rgba\(34, 32, 29, 0\.92\)/);
    expect(css).toMatch(/\.card \{ background: var\(--mix-\w+\); color: red \}/);
    expect(css.indexOf('@supports')).toBeGreaterThan(css.indexOf('.card {'));
    expect(css).toMatch(/@supports \(color: color-mix\(in srgb, red, red\)\) \{\s*\.card \{ background: color-mix\(in srgb, var\(--panel\) 92%, transparent\)/);
  });
  it('keeps the stronger colour where only the page knows it, and a longhand after a mixed shorthand', () => {
    expect(plain('1px solid color-mix(in srgb, var(--c) 40%, transparent)', vars, () => '')).toBe('1px solid var(--c)');
    const css = run('.x { border: 1px solid color-mix(in srgb, #000 50%, #fff); border-top: 0 }');
    expect(css.slice(css.indexOf('@supports'))).toContain('border-top: 0');
  });
  it('leaves no colour of the application to a browser that cannot mix it', () => {
    const files: string[] = [];
    const walk = (dir: string) => readdirSync(dir).forEach((f) => (statSync(join(dir, f)).isDirectory() ? walk(join(dir, f)) : f.endsWith('.css') && files.push(join(dir, f))));
    walk('src');
    const sheets = files.map((f) => postcss.parse(readFileSync(f, 'utf8'), { from: f }));
    const theme = themeVars(sheets);
    let left = 0;
    for (const f of files) {
      const out = postcss([oldBrowserColors(() => theme)]).process(readFileSync(f, 'utf8'), { from: f }).root;
      out.walkDecls((d) => {
        if (!d.value.includes('color-mix(')) return;
        let p = d.parent as { type: string; name?: string; parent?: unknown } | undefined;
        while (p && !(p.type === 'atrule' && (p.name === 'supports' || /keyframes$/.test(p.name ?? '')))) p = p.parent as typeof p;
        if (!p) left++;
      });
    }
    expect(left).toBe(0);
  });
});
