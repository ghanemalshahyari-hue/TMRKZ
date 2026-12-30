import { describe, expect, it } from 'vitest';
import { branchOnly, grantSpec, startReach, unready } from './accessGrants';

const home = { id: 'h', name: 'وحدة الشخص' };
const units = [{ id: 'm', name: 'الوحدة الرئيسية' }, home, { id: 'u2', name: 'وحدة أخرى' }];
const sites = [{ id: 's1', name: 'موقع' }];

describe('the final approval of a permission request, permission by permission', () => {
  it('starts from what was advised or asked, at the person’s unit when none was named', () => {
    expect(startReach('FYI_RECEIVER', null, home, units, sites, 'm')).toEqual({ mode: 'ONE', units: [home], sites: [] });
    expect(startReach('FYI_RECEIVER', { mode: 'UNIT_TREE', ids: [] }, home, units, sites, 'm').mode).toBe('BRANCH');
    expect(startReach('FYI_RECEIVER', { mode: 'UNITS', ids: ['u2'] }, home, units, sites, 'm').units).toEqual([units[2]]);
    expect(startReach('FYI_RECEIVER', { mode: 'SITES', ids: ['s1'] }, home, units, sites, 'm')).toEqual({ mode: 'ONE', units: [], sites });
    expect(startReach('CHAIN_APPROVER', { mode: 'SITES', ids: ['s1'] }, home, units, sites, 'm').units).toEqual([home]);
  });
  it('a chain approver of a main unit covers what lies below it', () => {
    expect(startReach('CHAIN_APPROVER', null, units[0], units, sites, 'm').mode).toBe('BRANCH');
    expect(branchOnly('CHAIN_APPROVER', { units: [home] }, 'm')).toBe(false);
    expect(branchOnly('FYI_RECEIVER', { units: [units[0]] }, 'm')).toBe(false);
  });
  it('with nothing asked, a chain approver has the units below, the others their own unit alone', () => {
    expect(startReach('CHAIN_APPROVER', null, home, units, sites, 'm').mode).toBe('BRANCH');
    expect(startReach('STATIONING_REQUESTER', null, home, units, sites, 'm').mode).toBe('ONE');
  });
  it('sends each permission with its own level and units', () => {
    expect(grantSpec('X', { mode: 'BRANCH', units: [home], sites: [] })).toEqual({
      role: 'X', scope: { mode: 'CUSTOM', targets: [{ kind: 'ORGANIZATION', id: 'h', includeDescendants: true }] },
    });
    expect(grantSpec('X', { mode: 'ONE', units: [], sites }).scope.targets).toEqual([{ kind: 'SITE', id: 's1', includeDescendants: false }]);
  });
  it('says what still holds the approval', () => {
    expect(unready([])).toContain('صلاحية واحدة');
    expect(unready([{ code: 'X', name: 'مقدم الطلب', reach: { mode: 'ONE', units: [], sites: [] } }])).toContain('«مقدم الطلب»');
    expect(unready([{ code: 'X', name: 'مقدم الطلب', reach: { mode: 'ONE', units: [home], sites: [] } }])).toBeNull();
  });
});
