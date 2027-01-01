import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, newIdempotencyKey } from '../api/client';
import type { DraftInput, RestationingContent } from '../api/types';

/**
 * Saving by itself, as in the movement programme (owner, 28 Dec 2026; ADR-141): what a person fills in is kept as a draft two
 * seconds after they stop, and at once when they leave the page. While the network is away a copy stays on this device, for
 * this person only; it goes to the system when the network returns — or when they next open the application — and is removed.
 */
export type SaveState = { kind: 'idle' | 'saving' | 'saved' | 'offline' | 'bad'; at?: number; message?: string };

/** What is kept on this device until the system has it. */
export type Unfinished =
  | { kind: 'stationing'; id: string | null; version: number | null; requester: string; purpose: string; content: RestationingContent; at: number }
  | { kind: 'facility'; id: string | null; version: number | null; typeCode: string; input: DraftInput; at: number };

const KEEP_DAYS = 7;
const WAIT_MS = 2000;
const RETRY_MS = 10_000;
const PREFIX = 'tmrkz.unfinished.';
/** One place per form opened, so two left unfinished while the network was away do not replace each other. */
const keyOf = (person: string, slot: string) => PREFIX + person + '.' + slot;
/** The forms on the screen now (or still saving): they save themselves. */
const live = new Set<string>();
/** Told to the page when a form already left has been saved, so a list shows its draft. */
export const LATE_SAVE = 'tmrkz:draft-saved';

export function keepCopy(person: string, slot: string, copy: Unfinished): boolean {
  try {
    localStorage.setItem(keyOf(person, slot), JSON.stringify(copy));
    return true;
  } catch {
    return false;
  }
}
export function dropCopy(person: string, slot: string) {
  try {
    localStorage.removeItem(keyOf(person, slot));
  } catch {
    /* no storage */
  }
}
/** What this person left on this device, oldest first; older than a week is removed unread. */
export function readCopies(person: string, now = Date.now()): { slot: string; copy: Unfinished }[] {
  const out: { slot: string; copy: Unfinished }[] = [];
  try {
    const mine = keyOf(person, '');
    for (const key of Object.keys(localStorage).filter((k) => k.startsWith(mine))) {
      const slot = key.slice(mine.length);
      let c: Unfinished | null = null;
      try {
        c = JSON.parse(localStorage.getItem(key) ?? 'null') as Unfinished | null;
      } catch {
        /* not ours to read */
      }
      if (!c || (c.kind !== 'stationing' && c.kind !== 'facility') || now - c.at > KEEP_DAYS * 86_400_000) dropCopy(person, slot);
      else out.push({ slot, copy: c });
    }
  } catch {
    /* no storage */
  }
  return out.sort((a, b) => a.copy.at - b.copy.at);
}

/** The copy sent to the system: into its own draft, or into a new one when that draft was changed or closed meanwhile. */
async function send(c: Unfinished): Promise<void> {
  if (c.kind === 'stationing') {
    const fresh = () => api.createRestationing(c.requester, c.content, c.purpose);
    if (!c.id) await fresh();
    else await api.editRestationing(c.id, c.content, { version: c.version, auto: true }).catch((e: ApiError) => (e.status === 0 || e.status === 401 || e.status >= 500 ? Promise.reject(e) : fresh()));
    return;
  }
  const fresh = () => api.createRequest({ ...c.input, typeCode: c.typeCode });
  if (!c.id) await fresh();
  else await api.updateDraft(c.id, { ...c.input, expectedVersion: c.version ?? 0 }, true).catch((e: ApiError) => (e.status === 0 || e.status === 401 || e.status >= 500 ? Promise.reject(e) : fresh()));
}

let recovering: Promise<number> = Promise.resolve(0);
/** What was left on this device by an interrupted session becomes a draft in the system; how many did. */
export function recoverUnfinished(person: string): Promise<number> {
  recovering = recovering.then(async () => {
    let done = 0;
    for (const { slot, copy } of readCopies(person)) {
      if (live.has(slot)) continue;
      try {
        await send(copy);
        dropCopy(person, slot);
        done++;
      } catch (e) {
        const s = (e as ApiError).status;
        // refused for good (a right since withdrawn, content no longer accepted): it would be refused again on every opening
        if (s >= 400 && s < 500 && s !== 401 && s !== 429) dropCopy(person, slot);
      }
    }
    return done;
  });
  return recovering;
}
/** Opening a saved request waits for this, so the copy of an interrupted session is not opened over. */
export const recovered = () => recovering.then(() => undefined);

export function saveStateText(s: SaveState, returned = false): string {
  const at = s.at ? new Date(s.at).toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Dubai' }) : '';
  switch (s.kind) {
    case 'saving':
      return 'جارٍ الحفظ…';
    case 'saved':
      return returned ? `تعديلاتك محفوظة تلقائياً · آخر حفظ ${at}` : `محفوظ تلقائياً · آخر حفظ ${at} · تجده في «متابعة الطلبات» تحت «متابعة الطلبات»`;
    case 'offline':
      return 'انقطع الاتصال. أكمل التعبئة: ما تكتبه محفوظ على هذا الجهاز، ويُحفظ في النظام فور عودة الاتصال.';
    case 'bad':
      return s.message ?? 'تعذر الحفظ التلقائي.';
    default:
      return 'يُحفظ ما تعبئه تلقائياً كمسودة.';
  }
}

/**
 * `work` names what is on the screen now; `ready` says it may be saved; `push` saves it; `copy` is what stays on this device
 * meanwhile. `push` and `copy` are read at the moment of saving. The result's `stop` ends it (sent or deleted), `flush` saves now.
 */
export function useAutosave({ person, work, ready, push, copy }: { person: string; work: string; ready: boolean; push: () => Promise<void>; copy: () => Unfinished }) {
  const now = useRef({ person, work, ready, push, copy });
  now.current = { person, work, ready, push, copy };
  const slot = useRef(newIdempotencyKey());
  const saved = useRef<string | null>(null);
  const running = useRef<Promise<void> | null>(null);
  const timer = useRef<number | undefined>(undefined);
  const stopped = useRef(false);
  const mounted = useRef(true);
  const [state, setState] = useState<SaveState>({ kind: 'idle' });

  const run = useCallback(async (): Promise<void> => {
    window.clearTimeout(timer.current);
    if (running.current) await running.current;
    const n = now.current;
    if (stopped.current || !n.ready || n.work === saved.current) return;
    const doing = n.work;
    setState((s) => ({ kind: 'saving', at: s.at }));
    const turn = n.push().then(
      () => {
        saved.current = doing;
        // written meanwhile: its own copy stays until its own saving
        if (now.current.work === doing) dropCopy(n.person, slot.current);
        if (!mounted.current) window.dispatchEvent(new Event(LATE_SAVE));
        setState({ kind: 'saved', at: Date.now() });
      },
      (e: ApiError) => {
        const later = !(e instanceof ApiError) || e.status === 0 || e.status === 429 || e.status >= 500;
        setState((s) => (later ? { kind: 'offline', at: s.at } : { kind: 'bad', at: s.at, message: e.code === 'STALE_REVISION' ? 'حُفظ هذا الطلب من جهاز آخر أو من شخص آخر بعد أن فتحته هنا. أغلقه وافتحه من جديد لتكمل على آخر نسخة.' : 'لم يُحفظ تلقائياً: ' + e.message }));
        if (later && mounted.current) timer.current = window.setTimeout(() => void run(), RETRY_MS);
      },
    );
    running.current = turn;
    await turn;
    if (running.current === turn) running.current = null;
  }, []);

  useEffect(() => {
    if (!ready || stopped.current || work === saved.current) return;
    keepCopy(person, slot.current, now.current.copy());
    timer.current = window.setTimeout(() => void run(), WAIT_MS);
    return () => window.clearTimeout(timer.current);
  }, [work, ready, person, run]);

  useEffect(() => {
    mounted.current = true;
    const mine = slot.current;
    live.add(mine);
    const hidden = () => document.visibilityState === 'hidden' && void run();
    const online = () => void run();
    document.addEventListener('visibilitychange', hidden);
    window.addEventListener('pagehide', online);
    window.addEventListener('online', online);
    return () => {
      document.removeEventListener('visibilitychange', hidden);
      window.removeEventListener('pagehide', online);
      window.removeEventListener('online', online);
      mounted.current = false;
      void run().finally(() => mounted.current || live.delete(mine));
    };
  }, [run]);

  /** Saved another way (by a button): nothing is left to save. */
  const markSaved = useCallback((what: string) => {
    saved.current = what;
    dropCopy(now.current.person, slot.current);
    setState({ kind: 'saved', at: Date.now() });
  }, []);
  const stop = useCallback(() => {
    stopped.current = true;
    window.clearTimeout(timer.current);
    dropCopy(now.current.person, slot.current);
  }, []);
  return { state, flush: run, stop, markSaved };
}
