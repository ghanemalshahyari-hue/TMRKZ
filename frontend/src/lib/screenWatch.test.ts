import { describe, expect, it } from 'vitest';
import { EMPTY_AFTER_MS, ScreenLog, WATCH_START, buildName, describeError, detailsText, expectedFailure, isWatchedUrl, nextWatchState, shortPath, visiblePart } from './screenWatch';

const run = (ticks: { content: boolean | null; screen?: string; at: number }[]) =>
  ticks.reduce((s, t) => nextWatchState(s, { content: t.content, screen: t.screen ?? '#home', now: t.at }), WATCH_START);

describe('the empty-screen rule', () => {
  it('opens after 8 s of an empty content area, not before', () => {
    expect(run([{ content: false, at: 0 }, { content: false, at: EMPTY_AFTER_MS - 1 }]).open).toBe(false);
    expect(run([{ content: false, at: 0 }, { content: false, at: EMPTY_AFTER_MS }]).open).toBe(true);
  });

  it('never opens on a screen that shows content, and closes as soon as content appears', () => {
    expect(run([{ content: true, at: 0 }, { content: true, at: 60_000 }]).open).toBe(false);
    const s = run([{ content: false, at: 0 }, { content: false, at: 9000 }, { content: true, at: 9500 }]);
    expect(s.open).toBe(false);
    expect(s.emptySince).toBeNull();
  });

  it('never opens without a workspace (the sign-in page has no main#main)', () => {
    expect(run([{ content: null, at: 0 }, { content: null, at: 60_000 }]).open).toBe(false);
  });

  it('gives each screen its own 8 s', () => {
    const s = run([{ content: false, at: 0 }, { content: false, screen: '#posture', at: 7000 }, { content: false, screen: '#posture', at: 12_000 }]);
    expect(s.open).toBe(false);
    expect(run([{ content: false, at: 0 }, { content: false, screen: '#posture', at: 7000 }, { content: false, screen: '#posture', at: 15_000 }]).open).toBe(true);
  });

  it('stays closed once closed on that screen, and watches again on the next one', () => {
    const open = run([{ content: false, at: 0 }, { content: false, at: 9000 }]);
    const closed = nextWatchState({ ...open, dismissed: true, open: false }, { content: false, screen: '#home', now: 20_000 });
    expect(closed.open).toBe(false);
    const other = nextWatchState(closed, { content: false, screen: '#org', now: 21_000 });
    expect(nextWatchState(other, { content: false, screen: '#org', now: 30_000 }).open).toBe(true);
  });
});

describe('the log', () => {
  it('keeps the newest entries, merges a repeating failure and tracks waiting calls', () => {
    const log = new ScreenLog();
    for (let i = 0; i < 60; i++) log.add('api', `500 /api/v1/x${i}`, i);
    expect(log.recent(10).map((e) => e.text)[9]).toBe('500 /api/v1/x59');
    log.add('api', '500 /api/v1/x59', 100);
    log.add('api', '500 /api/v1/x59', 200);
    expect(log.recent(2).map((e) => e.text)).toEqual(['500 /api/v1/x58', '500 /api/v1/x59']);
    const a = log.begin('/api/v1/me', 5);
    log.begin('/api/v1/sites', 1);
    expect(log.waiting().map((p) => p.path)).toEqual(['/api/v1/sites', '/api/v1/me']);
    log.end(a);
    expect(log.waiting()).toHaveLength(1);
  });

  it('says what was thrown in one line', () => {
    expect(describeError(new TypeError('x is undefined'))).toBe('TypeError: x is undefined');
    expect(describeError({ name: 'GPUInitializationError', message: 'WebGL2 is required' })).toBe('GPUInitializationError: WebGL2 is required');
    expect(describeError('plain')).toBe('plain');
    expect(describeError(undefined)).toBe('undefined');
    expect(describeError({ a: 1 })).toBe('{"a":1}');
    expect(describeError('x'.repeat(400)).length).toBeLessThanOrEqual(301);
  });

  it('shows this site by its path and another by its address; page drawings are not watched', () => {
    expect(shortPath('https://tmrkz.example/api/v1/sites?x=1', 'https://tmrkz.example/#home')).toBe('/api/v1/sites?x=1');
    expect(shortPath('/assets/index-abc.js', 'http://localhost:8088/')).toBe('/assets/index-abc.js');
    expect(shortPath('https://other.example/a', 'https://tmrkz.example/')).toBe('https://other.example/a');
    expect(isWatchedUrl('data:image/png;base64,xx')).toBe(false);
    expect(isWatchedUrl('blob:https://x/1')).toBe(false);
    expect(isWatchedUrl('/api/v1/me')).toBe(true);
  });

  it('leaves out only the session check before signing in', () => {
    expect(expectedFailure(401, '/api/v1/me')).toBe(true);
    expect(expectedFailure(401, '/api/v1/sites')).toBe(false);
    expect(expectedFailure(502, '/api/v1/me')).toBe(false);
  });

  it('names the build by the main script file', () => {
    expect(buildName([{ src: 'http://h/assets/vendor-1.js' }, { src: 'http://h/assets/index-DlCtGqSq.js' }])).toBe('index-DlCtGqSq.js');
    expect(buildName([{ src: 'http://h/sw.js' }])).toBe('غير معروف');
  });

  it('writes the details for the clipboard', () => {
    const text = detailsText({
      screen: '#home',
      entries: [{ kind: 'api', text: '502 /api/v1/sites', at: 1000 }],
      waiting: [{ path: '/api/v1/home/cards', since: 0 }],
      env: { userAgent: 'UA', webgl2: false, window: '1920×1080', pixelRatio: 1.25, build: 'index-x.js', address: 'https://h/#home', online: true },
      now: 11_000,
      emptyFor: 9000,
    });
    expect(text).toContain('[طلب للخادم فشل] 502 /api/v1/sites (قبل 10 ث)');
    expect(text).toContain('/api/v1/home/cards (منذ 11 ث)');
    expect(text).toContain('تسريع الرسوميات (WebGL2): غير متاح');
    expect(text).toContain('نسخة الواجهة: index-x.js');
  });
});

describe('a content area squeezed to nothing shows nothing (Edge 105, owner 30 Nov 2026)', () => {
  it('only the part of the box inside the window counts', () => {
    expect(visiblePart({ left: 0, top: 52, right: 1500, bottom: 52 }, 1500, 900)).toBeNull();
    expect(visiblePart({ left: 0, top: 950, right: 1500, bottom: 1400 }, 1500, 900)).toBeNull();
    expect(visiblePart({ left: 0, top: 52, right: 1500, bottom: 1400 }, 1500, 900)).toEqual({ left: 0, top: 52, right: 1500, bottom: 900 });
  });
});
