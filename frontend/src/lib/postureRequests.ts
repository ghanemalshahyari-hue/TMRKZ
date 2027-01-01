import type { PosturePending, PostureSiteDetail } from '../api/client';

/**
 * The requests of one site, as its detail names them, added to what the page knows: a unit's request is found by its number, and one
 * already opened keeps its proposal. A request of these units that the site no longer names has ended and goes.
 */
export function mergeSiteRequests(known: PosturePending[], d: Pick<PostureSiteDetail, 'site' | 'units' | 'pending'>): PosturePending[] {
  const open = new Map(d.pending.map((p) => [p.requestNumber, p]));
  const here = new Set(d.units.map((u) => u.id));
  const named = new Set(d.pending.map((p) => p.requestId));
  const kept = known.filter((p) => !here.has(p.unitId) || named.has(p.requestId));
  const has = new Set(kept.map((p) => p.requestId + ':' + p.unitId));
  const added = d.units.flatMap((u): PosturePending[] => {
    const r = u.request ? open.get(u.request.number) : undefined;
    return !r || has.has(r.requestId + ':' + u.id) ? [] : [{
      requestId: r.requestId, requestNumber: r.requestNumber, purpose: r.purpose, state: r.state, currentStage: r.currentStage,
      unitId: u.id, unitCode: u.code, unitName: u.name, currentSiteId: d.site.id, proposedSite: null, proposedPrimary: null, proposedSub: null,
    }];
  });
  return added.length || kept.length !== known.length ? [...kept, ...added] : known;
}
