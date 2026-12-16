import { describe, expect, it } from 'vitest';
import type { OverviewItem } from '../api/client';
import { waitingGroups, waitingHref, waitingType } from './waiting';

const item = (x: Partial<OverviewItem>): OverviewItem => ({ id: 'a', number: 'RS-1', type: 'RESTATIONING', state: 'UNDER_REVIEW', ...x });

describe('what waits for a person', () => {
  it('puts each request in one group', () => {
    const g = waitingGroups([
      item({ id: 'd', myTurn: true, currentStageKind: 'UNIT_OPERATIONS' }),
      item({ id: 'r', myTurn: true, currentStageKind: 'REQUESTER' }),
      item({ id: 'x', myTurn: false, activatable: true }),
      item({ id: 'f', myTurn: false, fyiPending: true }),
      item({ id: 'n', myTurn: false }),
      item({ id: 's', type: 'ACCESS', myTurn: true }),
    ]);
    expect(g.decide.map((i) => i.id)).toEqual(['d', 's']);
    expect(g.returned.map((i) => i.id)).toEqual(['r']);
    expect(g.activate.map((i) => i.id)).toEqual(['x']);
    expect(g.fyi.map((i) => i.id)).toEqual(['f']);
  });
  it('opens each where it is decided', () => {
    expect(waitingHref(item({ id: 'd' }))).toBe('#restationing/d');
    expect(waitingHref(item({ type: 'ACCESS' }))).toBe('#accessInbox');
    expect(waitingHref(item({ type: 'ACCESS', mine: true }))).toBe('#requestAccess');
  });
  it('never shows a code as the type', () => {
    expect(waitingType(item({ type: 'RESTATIONING' }))).toBe('طلب إعادة تمركز');
    expect(waitingType(item({ type: 'SITE_REGISTRATION' }))).toBe('طلب اعتماد موقع');
    expect(waitingType(item({ type: 'SOMETHING_NEW' }))).toBe('طلب');
  });
});
