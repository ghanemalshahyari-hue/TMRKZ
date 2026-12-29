import { beforeEach, describe, expect, it, vi } from 'vitest';

const create = vi.fn();
const edit = vi.fn();
vi.mock('../api/client', async (original) => ({ ...(await original<object>()), api: { createRestationing: create, editRestationing: edit } }));
const store = new Map<string, string>();
// Object.keys of a real Storage lists its keys, as here
const storage = new Proxy({} as Storage, {
  get: (_t, k) => ({ getItem: (x: string) => store.get(x) ?? null, setItem: (x: string, v: string) => void store.set(x, v), removeItem: (x: string) => void store.delete(x) })[k as 'getItem'],
  ownKeys: () => [...store.keys()],
  getOwnPropertyDescriptor: () => ({ enumerable: true, configurable: true }),
});
vi.stubGlobal('localStorage', storage);
const { keepCopy, readCopies, recoverUnfinished, saveStateText } = await import('./autosave');
const { ApiError } = await import('../api/client');
const copy = (id: string | null, at = Date.now()) => ({ kind: 'stationing' as const, id, version: 3, requester: 'u', purpose: 'RESTATIONING', content: {} as never, at });
const refused = (status: number) => new ApiError(status, { code: 'X', message: 'م' } as never);

describe('what an interrupted session left (ADR-141)', () => {
  beforeEach(() => {
    store.clear();
    create.mockReset().mockResolvedValue({});
    edit.mockReset().mockResolvedValue({});
  });
  it('belongs to one person, two forms do not replace each other, and a week-old one is removed', () => {
    keepCopy('a', '1', copy(null, Date.now() - 1000));
    keepCopy('a', '2', copy('r'));
    keepCopy('b', '3', copy(null));
    keepCopy('a', '4', copy(null, Date.now() - 8 * 86_400_000));
    expect(readCopies('a').map((c) => c.slot)).toEqual(['1', '2']);
    expect(store.size).toBe(3);
  });
  it('becomes a draft in the system and leaves the device', async () => {
    keepCopy('a', '1', copy(null));
    keepCopy('a', '2', copy('r'));
    expect(await recoverUnfinished('a')).toBe(2);
    expect(edit).toHaveBeenCalledWith('r', {}, { version: 3, auto: true });
    expect(store.size).toBe(0);
  });
  it('a draft changed meanwhile is not written over: a new one is made', async () => {
    keepCopy('a', '1', copy('r'));
    edit.mockRejectedValue(refused(409));
    expect(await recoverUnfinished('a')).toBe(1);
    expect(create).toHaveBeenCalledTimes(1);
  });
  it('stays on the device while the network is away, and is not offered for ever once refused', async () => {
    keepCopy('a', '1', copy(null));
    create.mockRejectedValue(refused(0));
    expect(await recoverUnfinished('a')).toBe(0);
    expect(store.size).toBe(1);
    create.mockRejectedValue(refused(403));
    await recoverUnfinished('a');
    expect(store.size).toBe(0);
  });
  it('says where the draft is', () => {
    expect(saveStateText({ kind: 'saved', at: Date.parse('2026-12-28T08:05:00Z') })).toContain('آخر حفظ 12:05');
    expect(saveStateText({ kind: 'offline' })).toContain('محفوظ على هذا الجهاز');
  });
});
