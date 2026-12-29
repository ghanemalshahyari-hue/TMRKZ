import { afterEach, describe, expect, it } from 'vitest';
import type { Permission } from '../api/types';
import { accessTabs, tabOfHash } from './accessTabs';
import { moreNav, primaryNav, setGrantFacts } from './navigation';

const holds = (...p: Permission[]) => (x: Permission) => p.includes(x);

describe('«طلبات الصلاحيات», one page (ADR-141)', () => {
  afterEach(() => setGrantFacts(null));
  it('shows each person only the parts they have', () => {
    expect(accessTabs(holds())).toEqual(['mine']);
    expect(accessTabs(holds('REVIEW', 'APPROVE'))).toEqual(['waiting', 'following', 'mine']);
    expect(accessTabs(holds('REVIEW', 'MANAGE_ACCESS'))).toEqual(['waiting', 'following', 'mine', 'all']);
    setGrantFacts([{ roleCode: 'SYSTEM_ADMIN', permissions: ['REVIEW', 'MANAGE_ACCESS'] }]);
    expect(accessTabs(holds('REVIEW', 'MANAGE_ACCESS'))).toEqual(['waiting', 'following', 'all']);
  });
  it('the older addresses open their part', () => {
    expect(tabOfHash('#accessInbox')).toBe('waiting');
    expect(tabOfHash('#requestAccess')).toBe('mine');
    expect(tabOfHash('#allRequests')).toBe('all');
    expect(tabOfHash('#accessInbox?tab=following')).toBe('following');
  });
  it('is listed once in the menus, under one name', () => {
    const can = holds('REVIEW', 'MANAGE_ACCESS', 'VIEW');
    const all = [...primaryNav(can, false), ...moreNav(can, false)].filter((l) => ['accessInbox', 'requestAccess', 'allRequests'].includes(l.view));
    expect(all.map((l) => l.label)).toEqual(['طلبات الصلاحيات']);
  });
  it('«التوثيق والتشغيل» is for the system administrator and the developer only', () => {
    const can = holds('VIEW', 'CONFIGURE');
    expect(moreNav(can, false).map((l) => l.view)).not.toContain('docs');
    setGrantFacts([{ roleCode: 'DEVELOPER', permissions: ['VIEW'] }]);
    expect(moreNav(can, false).map((l) => l.view)).toContain('docs');
    setGrantFacts([{ roleCode: 'SYSTEM_ADMIN', permissions: ['CONFIGURE'] }]);
    expect(moreNav(can, false).map((l) => l.view)).toContain('docs');
  });
});
