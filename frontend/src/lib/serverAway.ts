/**
 * «جارٍ تحديث تمركز» over an open screen (ADR-161). The web server answers 502/503/504 for a backend that is away; the health
 * address is then asked twice before anything is shown (the backend's own 503, a slow answer, change nothing), and every three
 * seconds until it answers. A computer without a network gets no answer at all: the screen is left as it is, and forms keep
 * their copy on the device (ADR-141).
 */
export type Waiting = { down: boolean; newVersion: boolean };

const HEALTH = '/api/v1/system/health';
let state: Waiting = { down: false, newVersion: false };
let asking = false;
let following = false;
let typed = false;
const listeners = new Set<() => void>();

export const waitingState = () => state;
export function onWaiting(fn: () => void) {
  listeners.add(fn);
  return () => void listeners.delete(fn);
}
function set(next: Partial<Waiting>) {
  state = { ...state, ...next };
  listeners.forEach((fn) => fn());
}
const pause = (ms: number) => new Promise((r) => setTimeout(r, ms));

/** 'up', 'away' (the web server answers, the backend does not) or 'none' (nothing answers). */
async function health(): Promise<'up' | 'away' | 'none'> {
  const stop = new AbortController();
  const t = setTimeout(() => stop.abort(), 5000);
  try {
    return (await fetch(HEALTH, { cache: 'no-store', signal: stop.signal })).ok ? 'up' : 'away';
  } catch {
    return 'none';
  } finally {
    clearTimeout(t);
  }
}

/** «مركز التحديث» follows its own update: nothing covers it and nothing reloads it. */
export function followingUpdate(on: boolean) {
  following = on;
  if (on && state.down) set({ down: false });
}

/** Told of every refused answer; only 502, 503 and 504 can mean that the backend is away. */
export function serverGone(status: number) {
  if (asking || ![502, 503, 504].includes(status)) return;
  asking = true;
  void watch().finally(() => (asking = false));
}

async function watch() {
  if ((await health()) !== 'away') return;
  await pause(1500);
  if ((await health()) !== 'away') return;
  if (!following) set({ down: true });
  do await pause(3000);
  while ((await health()) !== 'up');
  const covered = state.down;
  // nothing typed since this screen was opened: go straight to the new version; otherwise the person chooses when
  if ((await changed()) && covered && !typed && mayReload()) return location.reload();
  set({ down: false });
  // the pages may be published some minutes after the backend is back
  for (let i = 0; i < 40 && !state.newVersion; i++) {
    if (await changed()) return set({ newVersion: true });
    await pause(15_000);
    if ((await health()) === 'away') return void setTimeout(() => serverGone(502), 0);
  }
}

/** The script a published page names, or null. */
export const scriptOf = (html: string) => /<script[^>]+type="module"[^>]+src="([^"]+)"/.exec(html)?.[1] ?? null;

async function changed(): Promise<boolean> {
  try {
    const res = await fetch('/index.html', { cache: 'no-store' });
    const next = res.ok ? scriptOf(await res.text()) : null;
    const mine = document.querySelector('script[type="module"][src]')?.getAttribute('src');
    return !!next && !!mine && next !== mine;
  } catch {
    return false;
  }
}

/** At most one reload a minute (main.tsx keeps the same record). */
function mayReload(): boolean {
  try {
    if (Date.now() - Number(sessionStorage.getItem('tmrkz-reloaded-at') ?? 0) < 60_000) return false;
    sessionStorage.setItem('tmrkz-reloaded-at', String(Date.now()));
    return true;
  } catch {
    return false;
  }
}

if (typeof window !== 'undefined') {
  window.addEventListener('input', () => (typed = true), true);
  window.addEventListener('hashchange', () => (typed = false));
}
