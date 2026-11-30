/**
 * An empty screen explains itself (owner, 30 Nov 2026: on the VM the home page stayed empty under the top bar, even after
 * Ctrl+F5, with nothing on screen to say why). From the first script line the page keeps a short log of what went wrong —
 * script errors, unhandled promise failures, files that did not load, server answers that failed, errors written to the
 * console — and of the server calls still waiting. When the signed-in workspace's content area (main#main) shows no text for
 * {@link EMPTY_AFTER_MS} after the screen opened, the shell shows that log with the browser's facts (ScreenWatch.tsx), so
 * one screenshot carries the cause. The sign-in page has no main#main and is never watched.
 */

export type WatchKind = 'error' | 'rejection' | 'resource' | 'api' | 'console';
export type WatchEntry = { kind: WatchKind; text: string; at: number };
export type PendingCall = { path: string; since: number };

export const EMPTY_AFTER_MS = 8000;
const MAX_ENTRIES = 50;
const MAX_TEXT = 300;

export const KIND_LABEL: Record<WatchKind, string> = {
  error: 'خطأ في الصفحة',
  rejection: 'عملية لم تكتمل',
  resource: 'ملف لم يُحمّل',
  api: 'طلب للخادم فشل',
  console: 'رسالة خطأ',
};

/** The log itself: newest last, bounded; plus the server calls not answered yet. */
export class ScreenLog {
  private readonly entries: WatchEntry[] = [];
  private readonly pending = new Map<number, PendingCall>();
  private next = 1;
  private readonly listeners = new Set<() => void>();

  add(kind: WatchKind, text: string, at = Date.now()): void {
    const clean = clip(text);
    if (!clean) return;
    const last = this.entries[this.entries.length - 1];
    if (last && last.kind === kind && last.text === clean) {
      last.at = at; // the same failure repeating (a poller) stays one line
    } else {
      this.entries.push({ kind, text: clean, at });
      if (this.entries.length > MAX_ENTRIES) this.entries.splice(0, this.entries.length - MAX_ENTRIES);
    }
    this.listeners.forEach((l) => l());
  }

  recent(n = 10): WatchEntry[] {
    return this.entries.slice(-n);
  }

  begin(path: string, at = Date.now()): number {
    const id = this.next++;
    this.pending.set(id, { path, since: at });
    return id;
  }

  end(id: number): void {
    this.pending.delete(id);
  }

  /** Calls still waiting for an answer, the oldest first. */
  waiting(): PendingCall[] {
    return [...this.pending.values()].sort((a, b) => a.since - b.since);
  }

  subscribe(l: () => void): () => void {
    this.listeners.add(l);
    return () => this.listeners.delete(l);
  }
}

export function clip(text: string, max = MAX_TEXT): string {
  const t = text.replace(/\s+/g, ' ').trim();
  return t.length > max ? t.slice(0, max) + '…' : t;
}

/** One line for anything thrown or rejected: an Error's name and message, a string, or a short JSON. */
export function describeError(value: unknown): string {
  if (value instanceof Error) return clip(`${value.name}: ${value.message}`);
  if (typeof value === 'string') return clip(value);
  if (value === undefined || value === null) return String(value);
  if (typeof value === 'object') {
    const v = value as { name?: unknown; message?: unknown };
    if (typeof v.message === 'string') return clip(`${typeof v.name === 'string' ? v.name : 'Error'}: ${v.message}`);
    try {
      return clip(JSON.stringify(value));
    } catch {
      return clip(Object.prototype.toString.call(value));
    }
  }
  return clip(String(value));
}

/** A request's address as the panel shows it: this site's path (and query), or the full address of another site. */
export function shortPath(url: string, base: string): string {
  try {
    const u = new URL(url, base);
    const b = new URL(base);
    return clip(u.origin === b.origin ? u.pathname + u.search : u.origin + u.pathname, 160);
  } catch {
    return clip(url, 160);
  }
}

/** The session check before signing in answers 401 by design: not a failure worth showing. */
export function expectedFailure(status: number, path: string): boolean {
  return status === 401 && path === '/api/v1/me';
}

/** Data and blob addresses are the page's own drawings, not files from the server. */
export function isWatchedUrl(url: string): boolean {
  return !/^(data|blob):/i.test(url);
}

/**
 * The detection rule, one tick at a time. `content` is null when there is no workspace content area (sign-in, session
 * check), true when it shows visible text. A screen is empty from the moment it opened (or emptied); after
 * {@link EMPTY_AFTER_MS} the panel opens, unless closed for this screen. Any content closes it and starts again.
 */
export type WatchState = { emptySince: number | null; screen: string; dismissed: boolean; open: boolean };

export const WATCH_START: WatchState = { emptySince: null, screen: '', dismissed: false, open: false };

export function nextWatchState(prev: WatchState, tick: { content: boolean | null; screen: string; now: number; delay?: number }): WatchState {
  const delay = tick.delay ?? EMPTY_AFTER_MS;
  const changed = tick.screen !== prev.screen;
  if (tick.content !== false) return { emptySince: null, screen: tick.screen, dismissed: false, open: false };
  const emptySince = changed || prev.emptySince === null ? tick.now : prev.emptySince;
  const dismissed = changed ? false : prev.dismissed;
  return { emptySince, screen: tick.screen, dismissed, open: !dismissed && tick.now - emptySince >= delay };
}

export type Environment = {
  userAgent: string;
  webgl2: boolean;
  window: string;
  pixelRatio: number;
  build: string;
  address: string;
  online: boolean | null;
};

/** The main script's file name: it changes with every build, so it names the build the browser runs. */
export function buildName(scripts: readonly { src?: string | null }[]): string {
  const names = scripts.map((s) => s.src ?? '').filter((s) => /\/assets\/[^/]+\.js(\?|$)/.test(s)).map((s) => s.split('/').pop()!.split('?')[0]);
  return names.find((n) => /^index[-.]/.test(n)) ?? names[0] ?? 'غير معروف';
}

const ago = (ms: number) => `${Math.max(0, Math.round(ms / 1000))} ث`;

/** The details as plain text, for «نسخ التفاصيل». */
export function detailsText(input: { screen: string; entries: WatchEntry[]; waiting: PendingCall[]; env: Environment; now: number; emptyFor: number }): string {
  const { env, now } = input;
  const lines = [
    'TMRKZ — لم تظهر هذه الشاشة',
    `الوقت: ${new Date(now).toISOString()}`,
    `الشاشة: ${input.screen || '(الرئيسية)'} · فارغة منذ ${ago(input.emptyFor)}`,
    `العنوان: ${env.address}`,
    `نسخة الواجهة: ${env.build}`,
    `المتصفح: ${env.userAgent}`,
    `تسريع الرسوميات (WebGL2): ${env.webgl2 ? 'متاح' : 'غير متاح'}`,
    `النافذة: ${env.window} · نسبة البكسل ${env.pixelRatio}`,
    `الاتصال: ${env.online === null ? 'غير معروف' : env.online ? 'متصل' : 'غير متصل'}`,
    '',
    input.entries.length ? 'ما سُجّل:' : 'ما سُجّل: لا أخطاء مسجلة',
    ...input.entries.map((e) => `- [${KIND_LABEL[e.kind]}] ${e.text} (قبل ${ago(now - e.at)})`),
    '',
    input.waiting.length ? 'طلبات ما زالت تنتظر الخادم:' : 'طلبات ما زالت تنتظر الخادم: لا شيء',
    ...input.waiting.map((p) => `- ${p.path} (منذ ${ago(now - p.since)})`),
  ];
  return lines.join('\n');
}

// ---- the browser side ---------------------------------------------------------------------------------------------------

type Box = { left: number; top: number; right: number; bottom: number };

/** The part of a box inside the window, or null when nothing of it is on screen. */
export function visiblePart(b: Box, width: number, height: number): Box | null {
  const v = { left: Math.max(b.left, 0), top: Math.max(b.top, 0), right: Math.min(b.right, width), bottom: Math.min(b.bottom, height) };
  return v.right - v.left >= 1 && v.bottom - v.top >= 1 ? v : null;
}

/**
 * True when the element shows any text on screen (stops at the first visible text; skips hidden elements). Only text inside the
 * visible part of the element counts: a content area squeezed to nothing — a height the browser cannot compute (Edge 105 on the
 * VM, owner 30 Nov 2026) — shows nothing, whatever text it holds.
 */
export function hasVisibleText(root: HTMLElement): boolean {
  const win = root.ownerDocument.defaultView;
  const box = visiblePart(root.getBoundingClientRect(), win?.innerWidth ?? Infinity, win?.innerHeight ?? Infinity);
  if (!box) return false;
  const walker = root.ownerDocument.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  for (let n = walker.nextNode(); n; n = walker.nextNode()) {
    if (!n.nodeValue || !n.nodeValue.trim()) continue;
    const el = n.parentElement;
    if (!el) continue;
    const range = root.ownerDocument.createRange();
    range.selectNodeContents(n);
    const rects = range.getClientRects();
    if (rects.length === 0) continue;
    const style = getComputedStyle(el);
    if (style.visibility === 'hidden' || Number(style.opacity) === 0) continue;
    if ([...rects].some((r) => r.width > 0 && r.height > 0 && r.right > box.left && r.left < box.right && r.bottom > box.top && r.top < box.bottom)) return true;
  }
  return false;
}

let installed: ScreenLog | null = null;

/**
 * Starts the log once per page: error, unhandledrejection and file-load errors (capture phase), failed or unanswered fetch
 * calls, and console.error. Everything it wraps behaves exactly as before.
 */
export function installScreenWatch(win: Window = window): ScreenLog {
  if (installed) return installed;
  const log = new ScreenLog();
  installed = log;
  const base = () => win.location.href;

  win.addEventListener(
    'error',
    (e: Event) => {
      const target = e.target as (EventTarget & { tagName?: string; src?: string; href?: string }) | null;
      if (target && target !== win && typeof target.tagName === 'string') {
        const url = target.src || target.href || '';
        if (url && isWatchedUrl(url)) log.add('resource', `${target.tagName.toLowerCase()} ${shortPath(url, base())}`);
        return;
      }
      const ev = e as ErrorEvent;
      const where = ev.filename ? ` — ${shortPath(ev.filename, base())}:${ev.lineno ?? 0}` : '';
      log.add('error', (ev.error ? describeError(ev.error) : ev.message || 'خطأ غير معروف') + where);
    },
    true,
  );
  win.addEventListener('unhandledrejection', (e: PromiseRejectionEvent) => log.add('rejection', describeError(e.reason)));

  const originalFetch = win.fetch?.bind(win);
  if (originalFetch) {
    win.fetch = async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
      if (!isWatchedUrl(url)) return originalFetch(input, init);
      const path = shortPath(url, base());
      const id = log.begin(path);
      try {
        const res = await originalFetch(input, init);
        if (!res.ok && !expectedFailure(res.status, path)) log.add('api', `${res.status} ${path}`);
        return res;
      } catch (err) {
        if (!(err instanceof DOMException && err.name === 'AbortError')) log.add('api', `لا جواب ${path} — ${describeError(err)}`);
        throw err;
      } finally {
        log.end(id);
      }
    };
  }

  const con = (win as Window & { console: Console }).console;
  const originalError = con.error.bind(con);
  con.error = (...args: unknown[]) => {
    try {
      log.add('console', args.map((a) => describeError(a)).join(' '));
    } catch {
      /* the log never breaks the console */
    }
    originalError(...args);
  };
  return log;
}
