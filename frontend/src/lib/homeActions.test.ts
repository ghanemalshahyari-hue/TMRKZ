import { afterEach, describe, expect, it } from 'vitest';
import type { Permission } from '../api/types';
import { homeActions } from './homeActions';
import { setGrantFacts } from './navigation';

const holds = (...p: Permission[]) => (x: Permission) => p.includes(x);
const hrefs = (can: (p: Permission) => boolean, summary = false) => homeActions(can, summary).map((a) => a.href);

describe('what «الرئيسية» offers', () => {
  afterEach(() => setGrantFacts([]));
  it('an access manager: approvals and people, no sites and no audit', () => {
    expect(homeActions(holds('MANAGE_ACCESS', 'REVIEW'), false).map((a) => a.id)).toEqual(['approvals', 'people', 'access']);
  });
  it('a system administrator without REVIEW gets no approvals page, and starts a request from the editor', () => {
    const rights: Permission[] = ['CONFIGURE', 'MANAGE_ACCESS', 'MANAGE_FACILITIES', 'CREATE_RESTATIONING'];
    setGrantFacts([{ roleCode: 'SYSTEM_ADMIN', permissions: rights }]);
    const h = hrefs(holds(...rights));
    expect(h).not.toContain('#review');
    expect(h).not.toContain('#audit');
    expect(h).not.toContain('#newRequest');
    expect(h).toContain('#restationing/new?purpose=RESTATIONING');
    expect(h).toContain('#settings');
  });
  it('who follows the posture only is sent to the map, never to the sites page', () => {
    expect(hrefs(holds('VIEW_OPERATIONAL_POSTURE'))).toEqual(['#posture', '#requestAccess']);
  });
  it('who receives requests «للعلم» finds them', () => {
    expect(homeActions(holds('VIEW_SUMMARY'), true).map((a) => a.id)).toContain('fyi');
  });
});
