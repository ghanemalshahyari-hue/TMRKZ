import { useCallback, useEffect, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import { api, type AssistantAnswer, type HelpDoc } from '../../api/client';
import { NAV, useApp } from '../../lib/app';
import { HelpSearch, ReportForm } from '../../pages/SupportPage';
import { Markdown } from '../support/Markdown';
import { Icon } from '../ui';
import './floatingAssist.css';

/** Where a floating button stands, as a fraction of the free space so a corner stays a corner on another screen (TNQL's rule). */
type Spot = { fx: number; fy: number };
const spotKey = (k: string) => 'tmrkz.pos.' + k;
function loadSpot(k: string): Spot | null {
  try {
    const v = JSON.parse(localStorage.getItem(spotKey(k)) ?? 'null');
    return v && typeof v.fx === 'number' && typeof v.fy === 'number' ? v : null;
  } catch {
    return null;
  }
}

/**
 * TNQL's movable floating button (movable-fab.js): dragged by the pointer, kept in this browser, and a drag never clicks.
 * Double-click the button's handle area to put it back in its corner.
 */
function useMovable(key: string) {
  const ref = useRef<HTMLButtonElement | null>(null);
  const [spot, setSpot] = useState<Spot | null>(() => loadSpot(key));
  const drag = useRef<{ x: number; y: number; moved: boolean } | null>(null);
  const style = spot && typeof window !== 'undefined'
    ? { left: Math.round(spot.fx * Math.max(0, window.innerWidth - 56)) + 'px', top: Math.round(spot.fy * Math.max(0, window.innerHeight - 56)) + 'px', right: 'auto', bottom: 'auto' }
    : undefined;
  const onPointerDown = (e: ReactPointerEvent<HTMLButtonElement>) => {
    drag.current = { x: e.clientX, y: e.clientY, moved: false };
    e.currentTarget.setPointerCapture(e.pointerId);
  };
  const onPointerMove = (e: ReactPointerEvent<HTMLButtonElement>) => {
    const d = drag.current;
    if (!d || !ref.current) return;
    if (!d.moved && Math.hypot(e.clientX - d.x, e.clientY - d.y) < 6) return;
    d.moved = true;
    const r = ref.current.getBoundingClientRect();
    const fx = Math.min(1, Math.max(0, (e.clientX - r.width / 2) / Math.max(1, window.innerWidth - r.width)));
    const fy = Math.min(1, Math.max(0, (e.clientY - r.height / 2) / Math.max(1, window.innerHeight - r.height)));
    setSpot({ fx, fy });
  };
  const onPointerUp = () => {
    if (drag.current?.moved && spot) {
      try {
        localStorage.setItem(spotKey(key), JSON.stringify(spot));
      } catch {
        /* storage blocked: lasts for this page */
      }
    }
  };
  /** True when the pointer gesture was a drag: the click that follows is swallowed. */
  const wasDrag = () => {
    const moved = !!drag.current?.moved;
    drag.current = null;
    return moved;
  };
  const reset = () => {
    setSpot(null);
    try {
      localStorage.removeItem(spotKey(key));
    } catch {
      /* ignore */
    }
  };
  return { ref, style, handlers: { onPointerDown, onPointerMove, onPointerUp }, wasDrag, reset };
}

const viewName = (v: string) => (v === 'home' ? 'الرئيسية' : NAV.find(([id]) => id === v)?.[2] ?? v);

type Part = 'ask' | 'guide' | 'report';
const PARTS: [Part, string][] = [['ask', 'اسأل'], ['guide', 'دليل تمركز'], ['report', 'أبلغ عن مشكلة']];

/**
 * One floating button on every signed-in screen (owner, 28 Dec 2026; ADR-141; two before, ADR-056): it opens one panel with the
 * assistant, which answers from the verified guides, the guides themselves with those of this screen first, and a report to the
 * support. Without a model there is nothing to ask: it opens on the guides.
 */
export function FloatingAssist({ view }: { view: string }) {
  const [open, setOpen] = useState(false);
  const fab = useMovable('help');
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && setOpen(false);
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);
  return (
    <>
      <button
        ref={fab.ref}
        className={'fa-fab fa-help' + (open ? ' on' : '')}
        style={fab.style}
        {...fab.handlers}
        onClick={() => !fab.wasDrag() && setOpen((o) => !o)}
        onDoubleClick={fab.reset}
        aria-label="المساعدة والدعم"
        aria-expanded={open}
        title="المساعدة والدعم — اسحبه لتغيير مكانه"
        data-testid="fab-help"
      >
        <Icon name="headset" />
      </button>
      {open && <HelpPanel view={view} onClose={() => setOpen(false)} />}
    </>
  );
}

type Status = { enabled: boolean; model: string | null; reachable: boolean };

function HelpPanel({ view, onClose }: { view: string; onClose: () => void }) {
  const [chosen, setPart] = useState<Part | null>(null);
  const [status, setStatus] = useState<Status | null | undefined>(undefined);
  useEffect(() => {
    api.assistantStatus().then(setStatus).catch(() => setStatus(null));
  }, []);
  const part = chosen ?? (status === undefined ? null : status?.enabled ? 'ask' : 'guide');
  const badge = !status ? '…' : !status.enabled ? 'غير مُفعَّل' : status.reachable ? status.model ?? 'متصل' : 'النموذج غير متاح';
  return (
    <aside className="fa-panel" role="dialog" aria-label="المساعدة والدعم" data-testid="help-panel">
      <header>
        <b><Icon name="headset" /> المساعدة والدعم</b>
        {part === 'ask' && <span className={'fa-badge' + (status?.enabled && status.reachable ? ' ok' : '')} title="حالة النموذج">{badge}</span>}
        <button className="icon-button" aria-label="إغلاق" onClick={onClose}><Icon name="close" /></button>
      </header>
      <small className="fa-screen">الشاشة: {viewName(view)}</small>
      <div className="fa-tabs" role="tablist">
        {PARTS.map(([id, label]) => (
          <button key={id} role="tab" aria-selected={part === id} className={part === id ? 'on' : ''} data-part={id} onClick={() => setPart(id)}>{label}</button>
        ))}
      </div>
      {/* kept while the person looks at a guide: the conversation is not lost */}
      {part && <div className="fa-part" hidden={part !== 'ask'}><Assistant view={view} /></div>}
      {part === 'guide' && <div className="fa-body"><HelpSearch screen={view} onReport={() => setPart('report')} /></div>}
      {part === 'report' && <div className="fa-body"><ReportForm onSent={onClose} /></div>}
      <footer>
        <a href="#support" onClick={onClose}>مركز الدعم و«بلاغاتي» ←</a>
      </footer>
    </aside>
  );
}

type Turn = { q: string; a: AssistantAnswer | null; error?: string };

function Assistant({ view }: { view: string }) {
  const app = useApp();
  const [q, setQ] = useState('');
  const [turns, setTurns] = useState<Turn[]>([]);
  const [busy, setBusy] = useState(false);
  const [doc, setDoc] = useState<HelpDoc | null>(null);
  // suggestions come from «دليل تمركز» itself (ADR-130): the guides of this screen first, never questions written in the code
  const [guides, setGuides] = useState<{ resource: string; title: string; screen: string | null; type: string }[]>([]);
  const list = useRef<HTMLDivElement | null>(null);
  useEffect(() => {
    api.helpIndex().then(setGuides).catch(() => setGuides([]));
  }, []);
  const suggested = [...guides.filter((g) => g.screen === view), ...guides.filter((g) => g.screen !== view && g.type === 'how-to')].slice(0, 3);
  useEffect(() => {
    list.current?.scrollTo({ top: list.current.scrollHeight, behavior: 'smooth' });
  }, [turns]);
  const ask = useCallback(() => {
    const question = q.trim();
    if (!question || busy) return;
    setQ('');
    setBusy(true);
    setTurns((t) => [...t, { q: question, a: null }]);
    const priorTurns = turns.filter((t) => t.a?.answer).map((t) => ({ question: t.q, answer: t.a?.answer ?? null }));
    api
      .assistantAsk(question, view, priorTurns)
      .then((a) => setTurns((t) => t.map((x, i) => (i === t.length - 1 ? { ...x, a } : x))))
      .catch((e: Error) => setTurns((t) => t.map((x, i) => (i === t.length - 1 ? { ...x, error: e.message } : x))))
      .finally(() => setBusy(false));
  }, [q, busy, view]);
  const open = (resource: string) => api.helpDoc(resource).then(setDoc).catch((e: Error) => app.toast(e.message));
  return (
    <>
      {doc ? (
        <div className="fa-body">
          <button className="button compact" onClick={() => setDoc(null)}>→ رجوع</button>
          <Markdown source={doc.body} />
          <p className="sp-cite">المصدر: <span className="latin">{doc.resource}</span></p>
        </div>
      ) : (
        <>
          <div className="fa-body fa-turns" ref={list} data-testid="assistant-turns">
            {turns.length === 0 && (
              <div className="fa-chips">
                {suggested.map((g) => (
                  <button key={g.resource} className="chip" data-testid="assistant-suggestion" onClick={() => setQ(g.title)}>{g.title}</button>
                ))}
              </div>
            )}
            {turns.map((t, i) => (
              <div key={i} className="fa-turn">
                <p className="fa-q">{t.q}</p>
                {t.error ? (
                  <p className="error-text">{t.error}</p>
                ) : !t.a ? (
                  <p className="fa-a muted">جارٍ البحث في الدليل…</p>
                ) : (
                  <div className="fa-a">
                    {t.a.answer ? (
                      // the model writes Markdown: rendered as React elements, never as HTML
                      <div className="fa-text"><Markdown source={t.a.answer} /></div>
                    ) : (
                      // Owner, 20 and 30 Nov 2026: never a preprogrammed answer. Without the model there is no reply at all — only
                      // the state of the model, shown as a notice, and the guides of «دليل تمركز» the question is closest to.
                      <p className="fa-notice" role="status" data-testid="assistant-no-answer" data-state={t.a.degraded ?? 'OFF'}>
                        <Icon name="alert" />{' '}
                        {{
                          OFF: 'لا إجابة: النموذج غير مُفعَّل («إعدادات التكامل ← المساعد الذكي»).',
                          UNREACHABLE: 'لا إجابة: خادم النموذج لم يستجب.',
                          BUSY: 'لا إجابة: النموذج مشغول الآن.',
                          NO_DOCS: 'لا إجابة: «دليل تمركز» فارغ على هذا الخادم.',
                        }[t.a.degraded ?? 'OFF'] ?? 'لا إجابة: النموذج غير متاح.'}
                      </p>
                    )}
                    {t.a.sources.length > 0 && (
                      <>
                        <p className="fa-text muted" style={{ marginTop: 8 }}>{t.a.answer ? 'من «دليل تمركز»:' : 'أقرب ما في «دليل تمركز»:'}</p>
                        <ul className="fa-sources">
                          {t.a.sources.map((s) => (
                            <li key={s.resource}>
                              <button className="sp-link" onClick={() => void open(s.resource)}>{s.title}</button>
                            </li>
                          ))}
                        </ul>
                      </>
                    )}
                  </div>
                )}
              </div>
            ))}
          </div>
          <form className="fa-ask" onSubmit={(e) => (e.preventDefault(), ask())}>
            <input aria-label="سؤالك للمساعد" placeholder="اكتب سؤالك…" value={q} maxLength={500} onChange={(e) => setQ(e.target.value)} autoFocus />
            <button className="button primary" type="submit" disabled={busy || !q.trim()}>إرسال</button>
          </form>
        </>
      )}
    </>
  );
}
