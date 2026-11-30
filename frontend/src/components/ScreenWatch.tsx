import { useEffect, useState, useSyncExternalStore } from 'react';
import { supportsWebGL2 } from './map/maplibre/webgl';
import {
  KIND_LABEL,
  WATCH_START,
  buildName,
  detailsText,
  hasVisibleText,
  nextWatchState,
  type Environment,
  type ScreenLog,
  type WatchState,
} from '../lib/screenWatch';
import './screenWatch.css';

const screenOf = () => location.hash.split('?')[0] || '#home';

function environment(): Environment {
  return {
    userAgent: navigator.userAgent,
    webgl2: supportsWebGL2(),
    window: `${window.innerWidth}×${window.innerHeight}`,
    pixelRatio: Math.round(window.devicePixelRatio * 100) / 100,
    build: buildName([...document.querySelectorAll('script[src]')] as HTMLScriptElement[]),
    address: location.origin + location.pathname + location.hash,
    online: typeof navigator.onLine === 'boolean' ? navigator.onLine : null,
  };
}

async function copy(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    // not a secure address (http://IP): the old way still copies
    const area = document.createElement('textarea');
    area.value = text;
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    let ok = false;
    try {
      ok = document.execCommand('copy');
    } catch {
      ok = false;
    }
    area.remove();
    return ok;
  }
}

/**
 * «لم تظهر هذه الشاشة» (30 Nov 2026): rendered once, beside the application, in its own root. Once a second it looks at the
 * workspace's content area; when that has shown no text for 8 s it shows what the page logged and the browser's facts, so a
 * screenshot or «نسخ التفاصيل» tells the cause. It closes itself as soon as the screen shows anything.
 */
export function ScreenWatch({ log }: { log: ScreenLog }) {
  const [state, setState] = useState<WatchState>(WATCH_START);
  const [copied, setCopied] = useState<string | null>(null);
  // the entries shown follow the log while the panel is open
  useSyncExternalStore(
    (l) => log.subscribe(l),
    () => log.recent(10).length + ':' + (log.recent(1)[0]?.at ?? 0),
  );

  useEffect(() => {
    const tick = () => {
      const main = document.querySelector<HTMLElement>('main#main');
      const content = main ? hasVisibleText(main) : null;
      setState((prev) => {
        const next = nextWatchState(prev, { content, screen: screenOf(), now: Date.now() });
        return next.open === prev.open && next.emptySince === prev.emptySince && next.screen === prev.screen && next.dismissed === prev.dismissed ? prev : next;
      });
    };
    const timer = window.setInterval(tick, 1000);
    window.addEventListener('hashchange', tick);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('hashchange', tick);
    };
  }, []);

  if (!state.open) return null;
  const now = Date.now();
  const env = environment();
  const entries = log.recent(10);
  const waiting = log.waiting();
  const emptyFor = state.emptySince === null ? 0 : now - state.emptySince;
  const text = detailsText({ screen: state.screen, entries, waiting, env, now, emptyFor });

  return (
    <section className="card tz-screenwatch" role="alertdialog" aria-labelledby="tz-screenwatch-title" data-testid="screen-watch" dir="rtl">
      <h2 id="tz-screenwatch-title">لم تظهر هذه الشاشة</h2>
      <p className="muted">
        بقيت مساحة المحتوى فارغة {Math.round(emptyFor / 1000)} ثانية. هذه التفاصيل تبين السبب: صوّر هذه النافذة أو اضغط «نسخ التفاصيل» وأرسلها
        للدعم الفني.
      </p>
      <h3>ما سُجّل في الصفحة</h3>
      {entries.length === 0 ? (
        <p className="muted">لا أخطاء مسجلة.</p>
      ) : (
        <ul className="tz-screenwatch-list">
          {entries.map((e, i) => (
            <li key={i}>
              <b>{KIND_LABEL[e.kind]}</b> <span dir="auto">{e.text}</span>
            </li>
          ))}
        </ul>
      )}
      {waiting.length > 0 && (
        <>
          <h3>طلبات ما زالت تنتظر الخادم</h3>
          <ul className="tz-screenwatch-list">
            {waiting.slice(0, 10).map((p, i) => (
              <li key={i}>
                <span dir="ltr">{p.path}</span> — منذ {Math.round((now - p.since) / 1000)} ث
              </li>
            ))}
          </ul>
        </>
      )}
      <h3>المتصفح</h3>
      <dl className="tz-screenwatch-facts">
        <dt>الشاشة</dt>
        <dd dir="ltr">{env.address}</dd>
        <dt>تسريع الرسوميات (WebGL2)</dt>
        <dd>{env.webgl2 ? 'متاح' : 'غير متاح (لا تُرسم الخرائط)'}</dd>
        <dt>النافذة</dt>
        <dd dir="ltr">
          {env.window} · نسبة البكسل {env.pixelRatio}
        </dd>
        <dt>نسخة الواجهة</dt>
        <dd dir="ltr">{env.build}</dd>
        <dt>المتصفح</dt>
        <dd dir="ltr">{env.userAgent}</dd>
      </dl>
      <div className="tz-screenwatch-actions">
        <button type="button" className="button primary" onClick={() => location.reload()}>
          إعادة تحميل الصفحة
        </button>
        <button
          type="button"
          className="button"
          data-testid="screen-watch-copy"
          onClick={async () => setCopied((await copy(text)) ? 'نُسخت التفاصيل.' : 'تعذر النسخ: صوّر النافذة بدلاً من ذلك.')}
        >
          نسخ التفاصيل
        </button>
        <button type="button" className="button ghost" onClick={() => setState((s) => ({ ...s, dismissed: true, open: false }))}>
          إغلاق
        </button>
        {copied && <span className="muted">{copied}</span>}
      </div>
    </section>
  );
}
