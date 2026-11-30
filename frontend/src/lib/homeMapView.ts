/**
 * The home map's own tools (owner, 30 Nov 2026: «fix those screen issues»): «عرض حسب» chooses which sites the map shows, «الفلاتر»
 * narrows them by the stationing there and by what needs attention. «طبقات» (the background) lives in the page.
 */
export type HomeMapView = 'sites' | 'units' | 'state';
export type SiteKind = 'PERMANENT' | 'TEMPORARY' | 'NONE';
export const SITE_KINDS: readonly SiteKind[] = ['PERMANENT', 'TEMPORARY', 'NONE'];
export const KIND_LABEL: Record<SiteKind, string> = { PERMANENT: 'تمركز دائم', TEMPORARY: 'تمركز مؤقت', NONE: 'دون تمركز' };
export const VIEW_LABEL: Record<HomeMapView, string> = {
  sites: 'عرض حسب: المواقع',
  units: 'عرض حسب: التمركز',
  state: 'عرض حسب: حالة الطلب',
};

/** What is stationed at each site now: a temporary stationing there counts before a permanent one. */
export function siteKinds(current: readonly { siteId: string; kind: string }[]): Map<string, SiteKind> {
  const out = new Map<string, SiteKind>();
  for (const c of current) {
    const k: SiteKind = c.kind === 'TEMPORARY' ? 'TEMPORARY' : 'PERMANENT';
    if (k === 'TEMPORARY' || !out.has(c.siteId)) out.set(c.siteId, k);
  }
  return out;
}

export type HomeMapFilter = { view: HomeMapView; kinds: ReadonlySet<SiteKind>; attentionOnly: boolean };
export const ALL_SITES: HomeMapFilter = { view: 'sites', kinds: new Set(SITE_KINDS), attentionOnly: false };

/** The sites the map shows: «المواقع» every one; «التمركز» those with a unit stationed now; «حالة الطلب» those with a request under review. */
export function visibleSites<T extends { id: string }>(sites: readonly T[], f: HomeMapFilter, kindOf: ReadonlyMap<string, SiteKind>,
  inReview: ReadonlySet<string>, attention: ReadonlySet<string>): T[] {
  return sites.filter((s) => {
    const kind = kindOf.get(s.id) ?? 'NONE';
    if (f.view === 'units' && kind === 'NONE') return false;
    if (f.view === 'state' && !inReview.has(s.id)) return false;
    if (!f.kinds.has(kind)) return false;
    if (f.attentionOnly && !attention.has(s.id)) return false;
    return true;
  });
}

/** Whether the person narrowed the map (the page then says how many sites it shows, with «إظهار الكل»). */
export function isNarrowed(f: HomeMapFilter): boolean {
  return f.view !== 'sites' || f.attentionOnly || SITE_KINDS.some((k) => !f.kinds.has(k));
}
