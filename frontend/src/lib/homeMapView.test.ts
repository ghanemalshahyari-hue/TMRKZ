import { describe, expect, it } from 'vitest';
import { ALL_SITES, isNarrowed, siteKinds, visibleSites, type SiteKind } from './homeMapView';

const sites = [{ id: 'a' }, { id: 'b' }, { id: 'c' }, { id: 'd' }];
// a: permanent; b: permanent and temporary; c: nothing; d: temporary
const kinds = siteKinds([
  { siteId: 'a', kind: 'PERMANENT' },
  { siteId: 'b', kind: 'PERMANENT' },
  { siteId: 'b', kind: 'TEMPORARY' },
  { siteId: 'd', kind: 'TEMPORARY' },
]);
const review = new Set(['a', 'c']);
const attention = new Set(['d']);
const ids = (f: Parameters<typeof visibleSites>[1]) => visibleSites(sites, f, kinds, review, attention).map((s) => s.id);

describe('the home map tools', () => {
  it('a temporary stationing at a site counts before a permanent one', () => {
    expect(kinds.get('a')).toBe('PERMANENT');
    expect(kinds.get('b')).toBe('TEMPORARY');
    expect(kinds.get('c')).toBeUndefined();
  });

  it('«عرض حسب» chooses all sites, stationed sites or sites with a request under review', () => {
    expect(ids(ALL_SITES)).toEqual(['a', 'b', 'c', 'd']);
    expect(ids({ ...ALL_SITES, view: 'units' })).toEqual(['a', 'b', 'd']);
    expect(ids({ ...ALL_SITES, view: 'state' })).toEqual(['a', 'c']);
  });

  it('«الفلاتر» narrow by the stationing there and by what needs attention', () => {
    expect(ids({ ...ALL_SITES, kinds: new Set<SiteKind>(['TEMPORARY']) })).toEqual(['b', 'd']);
    expect(ids({ ...ALL_SITES, kinds: new Set<SiteKind>(['NONE']) })).toEqual(['c']);
    expect(ids({ ...ALL_SITES, attentionOnly: true })).toEqual(['d']);
    expect(isNarrowed(ALL_SITES)).toBe(false);
    expect(isNarrowed({ ...ALL_SITES, attentionOnly: true })).toBe(true);
    expect(isNarrowed({ ...ALL_SITES, kinds: new Set<SiteKind>(['PERMANENT', 'TEMPORARY']) })).toBe(true);
  });
});
