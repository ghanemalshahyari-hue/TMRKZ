import { describe, expect, it } from 'vitest';
import { applyLibrary, drawn, libraryLayers, LIB, type LibraryMap } from './library';
import { GROUP, OVERLAY_ANCHOR, buildOfflineStyle } from './offlineStyle';

const map = (o: Partial<LibraryMap>): LibraryMap => ({
  id: 'a', name: 'خريطة', kind: 'TILES', role: 'BASE', isDefault: false, shownFirst: false, labels: false, opacity: 1, colour: '#8b5a2b', minZoom: null, maxZoom: null,
  attribution: null, bounds: null, parts: [{ url: '/api/v1/map/library/a/files/0123456789abcdef.pmtiles', type: 'TILES', showFrom: 0, scale: null, layers: [], streets: false }], ...o,
});

describe('maps of the library on a map page', () => {
  it('shows the default until the person chooses, and never a map that is gone', () => {
    const all = [map({}), map({ id: 'b', isDefault: true }), map({ id: 'c', role: 'OVERLAY', shownFirst: true }), map({ id: 'd', role: 'OVERLAY' })];
    expect(drawn(all, { over: {} }).base?.id).toBe('b');
    expect(drawn(all, { base: null, over: {} }).base).toBeNull();
    expect(drawn(all, { base: 'a', over: {} }).base?.id).toBe('a');
    expect(drawn(all, { base: 'gone', over: {} }).base?.id).toBe('b');
    expect(drawn(all, { over: { c: false, d: true } }).over.map((m) => m.id)).toEqual(['d']);
  });

  it('draws the coarse scale below the fine one and writes the credit as text', () => {
    const part = map({}).parts[0];
    const w = libraryLayers([map({ attribution: '<b onclick="x">جهة</b>', parts: [part, { ...part, url: part.url.replace('0123', '9999'), showFrom: 9 }] })], 'http://x/');
    expect(w.layers.map((l) => l.minzoom)).toEqual([0, 9]);
    const s = JSON.stringify(w.sources);
    expect(s).not.toContain('<b');
    expect(s).toContain('pmtiles://http://x/api/v1/map/library/');
  });

  it('puts the maps under what the page draws and hides the place names only while asked to', () => {
    const style = buildOfflineStyle({ basemapUrl: 'http://x/a.pmtiles', fontUrl: 'http://x/f.ttf' });
    const page = { id: 'page-sites', type: 'circle', source: 'p' } as never;
    style.layers.splice(style.layers.findIndex((l) => l.id === OVERLAY_ANCHOR), 0, page);
    const fake = {
      getStyle: () => ({ ...style, layers: [...style.layers], sources: { ...style.sources } }),
      getSource: (id: string) => style.sources[id],
      addSource: (id: string, s: never) => (style.sources[id] = s),
      removeSource: (id: string) => delete style.sources[id],
      removeLayer: (id: string) => style.layers.splice(style.layers.findIndex((l) => l.id === id), 1),
      addLayer: (l: never, before: string) => style.layers.splice(style.layers.findIndex((x) => x.id === before), 0, l),
      setLayoutProperty: (id: string, k: string, v: string) => {
        const l = style.layers.find((x) => x.id === id)!;
        l.layout = { ...l.layout, [k]: v } as never;
      },
    } as never;
    const ids = () => style.layers.map((l) => l.id);
    const names = () => style.layers.filter((l) => (l.metadata as Record<string, unknown>)?.[GROUP] === 'labels' && l.id !== OVERLAY_ANCHOR).map((l) => l.layout?.visibility);
    applyLibrary(fake, map({}), [map({ id: 'o', kind: 'FEATURES', role: 'OVERLAY', parts: [{ ...map({}).parts[0], type: 'FEATURES' }] })], 'http://x/');
    const lib = ids().filter((i) => i.startsWith(LIB));
    expect(lib.length).toBeGreaterThan(3);
    expect(ids().indexOf(lib[lib.length - 1])).toBe(ids().indexOf('page-sites') - 1);
    expect(lib[0]).toContain('lib:a:');
    expect(new Set(names())).toEqual(new Set(['none']));
    applyLibrary(fake, null, [], 'http://x/');
    expect(ids().some((i) => i.startsWith(LIB))).toBe(false);
    expect(Object.keys(style.sources).some((i) => i.startsWith(LIB))).toBe(false);
    expect(new Set(names())).toEqual(new Set(['visible']));
  });
});
