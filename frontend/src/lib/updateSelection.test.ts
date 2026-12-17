import { describe, expect, it } from 'vitest';
import type { UpdateChange } from '../api/client';
import { leftOut, wholeRelease } from './updateSelection';

const c = (path: string, over: Partial<UpdateChange> = {}): UpdateChange => ({
  path, class: 'app', change: 'MODIFIED', sha256: 'a', size: 1, installedSha256: 'b', blocked: false, reason: null, flags: [], ...over,
});
const changes = [
  c('backend/New.java', { change: 'ADDED' }),
  c('backend/Identity.java', { flags: ['LOCALLY_MODIFIED'] }),
  c('backend/Gone.java', { change: 'DELETED', flags: ['LOCALLY_MODIFIED'] }),
  c('docker-compose.yml', { class: 'config', flags: ['CONFIG', 'NEEDS_RESTART'] }),
  c('docs/old.md', { change: 'DELETED', flags: ['MASS_DELETION'] }),
  c('.env', { change: 'BLOCKED', blocked: true }),
  c('frontend/torn.ts'),
];
const copy = { 'backend/New.java': 'ok', 'backend/Identity.java': 'ok', 'docker-compose.yml': 'ok', 'frontend/torn.ts': 'changed' } as const;

describe('what an update applies (ADR-137)', () => {
  it('is the whole release, files changed on this machine included', () => {
    expect([...wholeRelease(changes, copy)]).toEqual(['backend/New.java', 'backend/Identity.java', 'backend/Gone.java']);
  });
  it('says which of its files are left out, never the ones left to the administrator', () => {
    expect(leftOut(changes, new Set(['backend/New.java', 'backend/Gone.java'])).map((x) => x.path)).toEqual(['backend/Identity.java', 'frontend/torn.ts']);
    expect(leftOut(changes.slice(0, 5), wholeRelease(changes, copy))).toEqual([]);
  });
});
