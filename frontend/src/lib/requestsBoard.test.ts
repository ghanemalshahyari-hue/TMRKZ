import { describe, expect, it } from 'vitest';
import type { RequestListItem, RestationingListItem } from '../api/types';
import { NO_SEARCH, applySearch, figures, firstTab, fold, fromFacility, fromStationing, inTab, ordered, pendingSearch, quickRange, unitReach, unitsWithRequests } from './requestsBoard';

const rs = (o: Partial<RestationingListItem>): RestationingListItem => ({
  id: 'a', number: 'RS-2026-0001', state: 'UNDER_REVIEW', kind: 'PERMANENT', purpose: 'RESTATIONING', requestingUnit: { id: 'u2', name: 'وحدة الإمداد', code: 'U2' } as never,
  requester: { id: 'p', name: 'مقدم' } as never, units: 1, updatedAt: '2026-12-10T10:00:00Z', mine: false, ...o,
});
const fac = (o: Partial<RequestListItem>): RequestListItem => ({
  id: 'f', number: 'REQ-1', type: { code: 'B', name: 'حجز قاعة', kind: 'X' as never }, status: 'SUBMITTED', subject: 'اجتماع', ownerOrg: { id: 'u3', name: 'وحدة النقل' } as never,
  resources: [], period: { start: '2026-12-10T00:00:00Z', end: null } as never, revision: 1, view: 'FULL' as never, updatedAt: '2026-12-11T10:00:00Z', createdByMe: false, ...o,
});
const MAY = { edit: true, create: true };
const UNITS = [{ id: 'u1', name: 'القيادة', parentId: null }, { id: 'u2', name: 'وحدة الإمداد', parentId: 'u1' }, { id: 'u3', name: 'وحدة النقل', parentId: 'u2' }, { id: 'u9', name: 'بلا طلبات', parentId: 'u1' }];

describe('requests board', () => {
  it('puts each request in one tab with one button', () => {
    const of = (o: Partial<RestationingListItem>) => { const b = fromStationing(rs(o)); return [b.tab, b.action]; };
    expect(of({ myTurn: true })).toEqual(['needs', 'decide']);
    expect(of({ state: 'RETURNED_FOR_CHANGES', myTurn: true, mine: true })).toEqual(['needs', 'edit']);
    expect(of({ state: 'RETURNED_FOR_CHANGES' })).toEqual(['running', 'open']);
    expect(of({ state: 'PAUSED_HIERARCHY_CHANGED', mine: true })).toEqual(['needs', 'open']);
    expect(of({})).toEqual(['running', 'open']);
    expect(of({ state: 'DRAFT', mine: true })).toEqual(['draft', 'edit']);
    expect(of({ state: 'REJECTED', mine: true })).toEqual(['done', 'open']);
    expect(of({ state: 'ACTIVATED_PERMANENT' })).toEqual(['done', 'open']);
    expect(of({ state: 'ACTIVE_TEMPORARY' })).toEqual(['running', 'open']);
  });

  it('a rejected request waits for nobody and says who refused it', () => {
    const b = fromStationing(rs({ state: 'REJECTED', currentStage: 'اعتماد القسم', rejected: { by: 'أ', stage: 'اعتماد الإدارة', reason: 'سبب', at: '' } }));
    expect(b.rejected).toEqual({ by: 'أ', stage: 'اعتماد الإدارة', reason: 'سبب' });
    expect(b.state.label).toBe('مرفوض');
  });

  it('says with whom a request is, and its stage', () => {
    const b = fromStationing(rs({ currentStage: 'اعتماد القسم', currentStageUnit: 'القسم', waitingAt: ['القسم'], stageNo: 2, stageCount: 4 }));
    expect(b.waiting).toBe('عند: اعتماد القسم — القسم');
    expect(b.stage).toEqual({ no: 2, count: 4 });
    expect(b.typeLabel).toBe('طلب إعادة تمركز (دائم)');
  });

  it('gathers facility requests with the same rules', () => {
    expect(fromFacility(fac({}), new Set(['f']), MAY).action).toBe('decide');
    expect(fromFacility(fac({ status: 'RETURNED', createdByMe: true }), new Set(), MAY).tab).toBe('needs');
    expect(fromFacility(fac({ status: 'APPROVED' }), new Set(), MAY).tab).toBe('running');
    expect(fromFacility(fac({ status: 'REJECTED', createdByMe: true }), new Set(), MAY)).toMatchObject({ tab: 'done', resend: true });
    expect(fromFacility(fac({ status: 'DRAFT', createdByMe: true }), new Set(), MAY)).toMatchObject({ tab: 'draft', action: 'edit' });
  });

  it('folds Arabic and finds every word in any order', () => {
    expect(fold('  إعادةُ  الـتمركز ١٢ ')).toBe('اعاده التمركز 12');
    const items = [fromStationing(rs({})), fromFacility(fac({}), new Set(), MAY)];
    const ids = (q: string) => applySearch(items, { ...NO_SEARCH, q }, UNITS).map((i) => i.id);
    expect(ids('الامداد اعاده')).toEqual(['a']);
    expect(ids('٠٠٠١')).toEqual(['a']);
    expect(ids('قاعه')).toEqual(['f']);
    expect(ids('الامداد قاعه')).toEqual([]);
  });

  it('searches by type, unit with those under it, and whole Dubai days', () => {
    const items = [fromStationing(rs({ updatedAt: '2026-12-10T21:00:00Z' })), fromFacility(fac({}), new Set(), MAY)];
    const ids = (s: object) => applySearch(items, { ...NO_SEARCH, ...s }, UNITS).map((i) => i.id);
    expect(ids({ type: 'FACILITY' })).toEqual(['f']);
    expect(ids({ units: ['u2'] })).toEqual(['a', 'f']);
    expect(ids({ units: ['u2'], sub: false })).toEqual(['a']);
    expect(ids({ to: '2026-12-10' })).toEqual([]);
    expect(ids({ from: '2026-12-11', to: '2026-12-11' })).toEqual(['a', 'f']);
    expect([...unitReach(['u1'], true, UNITS)].sort()).toEqual(['u1', 'u2', 'u3', 'u9']);
  });

  it('lists only units with requests, under their ancestors', () => {
    const u = unitsWithRequests([fromStationing(rs({})), fromFacility(fac({}), new Set(), MAY)], UNITS);
    expect(u.map((x) => [x.id, x.count]).sort()).toEqual([['u1', 0], ['u2', 1], ['u3', 1]]);
  });

  it('knows what is not applied yet, and the quick ranges', () => {
    expect(pendingSearch({ ...NO_SEARCH, q: 'ا' }, NO_SEARCH)).toBe(true);
    expect(pendingSearch({ ...NO_SEARCH, q: '  ' }, NO_SEARCH)).toBe(false);
    expect(pendingSearch({ ...NO_SEARCH, sub: false }, NO_SEARCH)).toBe(false);
    expect(quickRange('week', '2026-12-27')).toEqual(['2026-12-21', '2026-12-27']);
    expect(quickRange('month', '2026-02-10')).toEqual(['2026-02-01', '2026-02-28']);
  });

  it('opens on what needs the person, the longest waiting first', () => {
    const items = [fromStationing(rs({ id: 'new', since: '2026-12-20T00:00:00Z' })), fromStationing(rs({ id: 'old', since: '2026-12-01T00:00:00Z', currentStageKind: 'FINAL' }))];
    expect(firstTab(items)).toBe('running');
    expect(firstTab([...items, fromStationing(rs({ myTurn: true }))])).toBe('needs');
    expect(ordered(inTab(items, 'running'), 'running').map((i) => i.id)).toEqual(['old', 'new']);
    expect(figures(items).find((f) => f.key === 'final')!.n).toBe(1);
  });
});
