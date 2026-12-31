import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

type Answer = 'up' | 'away' | 'none';
let answers: Answer[];
let mod: typeof import('./serverAway');

beforeEach(async () => {
  vi.useFakeTimers();
  vi.resetModules();
  vi.stubGlobal('document', { querySelector: () => ({ getAttribute: () => '/assets/index-old.js' }) });
  vi.stubGlobal('fetch', async (url: string) => {
    if (url === '/index.html') return { ok: true, text: async () => '<script type="module" crossorigin src="/assets/index-old.js"></script>' };
    const a = answers.length > 1 ? answers.shift()! : answers[0];
    if (a === 'none') throw new TypeError('no network');
    return { ok: a === 'up' };
  });
  mod = await import('./serverAway');
});
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });

describe('the waiting page over an open screen (ADR-161)', () => {
  it('covers the screen while the backend is away and goes when it answers', async () => {
    answers = ['away', 'away', 'away', 'up'];
    mod.serverGone(502);
    await vi.advanceTimersByTimeAsync(2000);
    expect(mod.waitingState().down).toBe(true);
    await vi.advanceTimersByTimeAsync(7000);
    expect(mod.waitingState()).toEqual({ down: false, newVersion: false });
  });
  it('is not shown for the backend’s own refusal, one short gap, or a computer without a network', async () => {
    for (const a of [['up'], ['away', 'up'], ['none']] as Answer[][]) {
      answers = a;
      mod.serverGone(503);
      await vi.advanceTimersByTimeAsync(5000);
      expect(mod.waitingState().down).toBe(false);
    }
    answers = ['away'];
    mod.serverGone(409);
    await vi.advanceTimersByTimeAsync(5000);
    expect(mod.waitingState().down).toBe(false);
  });
  it('does not cover «مركز التحديث» while it follows its update', async () => {
    answers = ['away'];
    mod.followingUpdate(true);
    mod.serverGone(502);
    await vi.advanceTimersByTimeAsync(5000);
    expect(mod.waitingState().down).toBe(false);
  });
  it('reads the script a published page names', () => {
    expect(mod.scriptOf('<script type="module" crossorigin src="/assets/index-ab.js"></script>')).toBe('/assets/index-ab.js');
    expect(mod.scriptOf('<html></html>')).toBeNull();
  });
});
