import { describe, expect, it } from 'vitest';
import type { PosturePending, PostureSiteDetail } from '../api/client';
import { mergeSiteRequests } from './postureRequests';

const site = { id: 's1', code: '', name: 'موقع', lat: null, lng: null, geometry: null };
const unit = (id: string, number?: string) => ({ id, code: null, name: id, state: 'DEPLOYMENT_COMPLETE', request: number ? { purpose: 'DEPLOYMENT_AREAS', state: 'UNDER_REVIEW', number } : null });
const req = (requestId: string, requestNumber: string) => ({ requestId, requestNumber, purpose: 'DEPLOYMENT_AREAS', state: 'UNDER_REVIEW', currentStage: 'اعتماد القسم', scopeUnitCount: 1 });
const detail = (units: PostureSiteDetail['units'], pending: PostureSiteDetail['pending']) => ({ site, units, pending });

describe('the requests of a site in «الموقف العملياتي»', () => {
  it('a unit’s row leads to its own request, so the proposal can be opened', () => {
    const got = mergeSiteRequests([], detail([unit('a', 'ت-1'), unit('b')], [req('r1', 'ت-1')]));
    expect(got).toHaveLength(1);
    expect(got[0]).toMatchObject({ requestId: 'r1', requestNumber: 'ت-1', unitId: 'a', currentStage: 'اعتماد القسم' });
  });

  it('a request the person may not open stays out', () => {
    expect(mergeSiteRequests([], detail([unit('a', 'ت-1')], []))).toEqual([]);
  });

  it('a proposal already read is kept, and one that has ended goes', () => {
    const read = { ...mergeSiteRequests([], detail([unit('a', 'ت-1')], [req('r1', 'ت-1')]))[0], proposedPrimary: { type: 'Polygon', coordinates: [] } } as unknown as PosturePending;
    const known = [read];
    expect(mergeSiteRequests(known, detail([unit('a', 'ت-1')], [req('r1', 'ت-1')]))).toBe(known);
    expect(mergeSiteRequests(known, detail([unit('a')], []))).toEqual([]);
  });
});
