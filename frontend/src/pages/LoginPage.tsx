import { useEffect, useRef, useState, type FormEvent } from 'react';
import { ApiError, api } from '../api/client';
import type { AuthStatus, Me } from '../api/types';
import { ThemeToggle } from '../components/ThemeToggle';
import { BrandMark } from '../components/shell/TopNavigation';
import '../styles/signin.css';
import { DEFAULT_BOARD, visibleNotes, type SignInBoard } from '../lib/signInNotes';
import { tabTitle } from '../lib/title';
import { signOutNotice } from '../lib/signOut';

/** Messages for the error the server put in the address after a refused automatic sign-in (never a fallback). */
const ERRORS: Record<string, string> = {
  IDENTITY_NOT_LINKED: 'تحقق الدليل المؤسسي من حسابك، لكنه غير مربوط بسجل في الموارد البشرية.',
  IDENTITY_SIGN_IN_FAILED: 'لم يكتمل الدخول. أعد المحاولة.',
  IDENTITY_PROVIDER_UNAVAILABLE: 'خدمة الدخول الآلي غير متاحة الآن. حاول لاحقاً أو استخدم الإدخال اليدوي.',
  IDENTITY_PROVIDER_NOT_CONFIGURED: 'الدخول الآلي غير مهيأ في هذه البيئة.',
  PROVIDER_ACCESS_DENIED: 'رفضت خدمة الدخول الآلي إتمام العملية.',
};
const REASONS: Record<string, string> = {
  NO_MATCH: 'لم يُعثر على سجلك في الموارد البشرية؛ أُحيل الطلب إلى مسؤول الصلاحيات في جهتك.',
  INACTIVE: 'سجلك غير نشط في الموارد البشرية.',
  AMBIGUOUS: 'الحساب يطابق أكثر من سجل؛ أُحيل الطلب إلى مسؤول الصلاحيات للتحقق.',
  STALE_SOURCE: 'بيانات الموارد البشرية غير محدثة؛ لا يُربط حساب جديد حتى تنجح المزامنة.',
  NO_KEY: 'لا يحمل حسابك في الدليل مفتاح الربط المؤسسي؛ أُحيل الطلب إلى مسؤول الصلاحيات.',
  ALREADY_LINKED: 'سجلك مرتبط بحساب آخر؛ أُحيل الطلب إلى مسؤول الصلاحيات.',
  SOURCE_UNAVAILABLE: 'تعذر التحقق من سجلك في الموارد البشرية الآن؛ أعد المحاولة بعد قليل.',
  // why an automatic sign-in was refused: the fault is in the set-up, so the page says which (as MOVER; the site is a network of
  // its own, and a photo of this page is often all that comes back)
  STATE: 'انتهت صلاحية محاولة الدخول الآلي أو لم تعد صالحة. ابدأ من جديد.',
  CLIENT_SECRET: 'رفض Keycloak «سر العميل» المضبوط لتمركز؛ لم تكتمل عملية الدخول. أبلغ مسؤول النظام.',
  CODE_REFUSED: 'رفض Keycloak إتمام الدخول. أعد المحاولة، فإن تكرر فأبلغ مسؤول النظام.',
  ISSUER: 'رمز الدخول صادر باسم خادم آخر غير المضبوط في «المُصدر (Issuer)». أبلغ مسؤول النظام.',
  AUDIENCE: 'رمز الدخول صادر لتطبيق آخر غير عميل تمركز. أبلغ مسؤول النظام.',
  SIGNATURE: 'تعذر التحقق من توقيع رمز الدخول الصادر من Keycloak. أبلغ مسؤول النظام.',
  CLOCK: 'ساعة الخادم تبعد أكثر من نصف يوم عن ساعة Keycloak؛ رُفض الدخول. أبلغ مسؤول النظام ليضبط الساعة.',
  AUTH_TIME: 'مضى وقت طويل على دخولك في Keycloak. سجّل الدخول من جديد.',
  NO_AUTH_TIME: 'لم يذكر Keycloak وقت التحقق من هويتك، وهو لازم لإعادة التحقق. أبلغ مسؤول النظام (عميل Keycloak يحتاج النطاق basic).',
  KEYCLOAK_REALM: 'الدخول الآلي مضبوط على مجال غير موجود في Keycloak. أبلغ مسؤول النظام.',
  KEYCLOAK_ISSUER: 'عنوان Keycloak المضبوط لا يطابق العنوان الذي يعرّف به نفسه. أبلغ مسؤول النظام.',
  KEYCLOAK_TLS: 'تعذر التحقق من شهادة خادم Keycloak؛ لم تكتمل عملية الدخول. أبلغ مسؤول النظام.',
  KEYCLOAK_NOT_KEYCLOAK: 'العنوان المضبوط للدخول الآلي ليس خادم Keycloak. أبلغ مسؤول النظام.',
  KEYCLOAK_ERROR: 'أجاب خادم الدخول الآلي بما لا يُفهم. أبلغ مسؤول النظام.',
  DIRECTORY_CONFLICT: 'اسم الدخول أو الرقم الوظيفي مسجل لسجل آخر في تمركز؛ أُحيل الطلب إلى مسؤول الصلاحيات.',
};

function readError(hash: string): string | null {
  if (!hash.startsWith('#auth-error=')) return null;
  const params = new URLSearchParams(hash.slice(1));
  const code = params.get('auth-error') ?? '';
  const reason = params.get('reason');
  return (reason && REASONS[reason]) || ERRORS[code] || (code.startsWith('PROVIDER_') ? ERRORS.PROVIDER_ACCESS_DENIED : ERRORS.IDENTITY_SIGN_IN_FAILED);
}

type Alert = { kind: 'error' | 'warning' | 'success' | 'info'; text: string };

const Icon = {
  key: (
    <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
      <circle cx="8" cy="14" r="4.2" fill="none" stroke="currentColor" strokeWidth="2.2" />
      <path d="M11.2 11.4 20 3m-4 4 2.5 2.5M14 9l2 2" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" />
    </svg>
  ),
  user: (
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <circle cx="12" cy="8" r="4" fill="currentColor" />
      <path d="M4 20c1.2-4 4.4-6 8-6s6.8 2 8 6" fill="currentColor" />
    </svg>
  ),
  lock: (
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <rect x="5" y="10" width="14" height="10" rx="2.2" fill="currentColor" />
      <path d="M8 10V7.5a4 4 0 0 1 8 0V10" fill="none" stroke="currentColor" strokeWidth="2" />
    </svg>
  ),
  eye: (
    <svg viewBox="0 0 24 24" width="17" height="17" aria-hidden="true">
      <path d="M2 12s3.6-6.5 10-6.5S22 12 22 12s-3.6 6.5-10 6.5S2 12 2 12Z" fill="none" stroke="currentColor" strokeWidth="1.9" />
      <circle cx="12" cy="12" r="3" fill="currentColor" />
    </svg>
  ),
  eyeOff: (
    <svg viewBox="0 0 24 24" width="17" height="17" aria-hidden="true">
      <path d="M2 12s3.6-6.5 10-6.5S22 12 22 12s-3.6 6.5-10 6.5S2 12 2 12Z" fill="none" stroke="currentColor" strokeWidth="1.9" />
      <path d="M4 4l16 16" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" />
    </svg>
  ),
  forward: (
    <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
      <path d="M19 12H5m6-6-6 6 6 6" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  ),
  back: (
    <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
      <path d="M5 12h14m-6-6 6 6-6 6" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  ),
};

/**
 * The sign-in page, laid out like TNQL's: one card with two ways in.
 * «الدخول الآلي» goes through the identity provider (Keycloak); «الإدخال اليدوي» opens the username and password form in
 * the same card. The allow-listed local platform accounts authenticate through Keycloak; every other login is checked by
 * the enterprise directory (LDAP). TMRKZ keeps no password.
 */
export function LoginPage({ onLogin }: { onLogin: (me: Me) => void }) {
  const [status, setStatus] = useState<AuthStatus | null>(null);
  const [manual, setManual] = useState(() => new URLSearchParams(window.location.search).get('mode') === 'manual');
  const [alert, setAlert] = useState<Alert | null>(() => {
    const error = readError(window.location.hash);
    if (error) return { kind: 'error', text: error };
    // ADR-109: sign-out always comes back here; the server ends the identity provider's session itself
    return signOutNotice(window.location.search);
  });
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [reveal, setReveal] = useState(false);
  const [busy, setBusy] = useState(false);
  // «إرشادات صفحة الدخول» (ADR-083): the board saved in the settings, read before signing in; the page's own notes otherwise
  const [board, setBoard] = useState<SignInBoard>(() => ({ ...DEFAULT_BOARD, notes: visibleNotes(DEFAULT_BOARD.notes, new Date().toISOString().slice(0, 10)) }));
  useEffect(() => {
    document.title = tabTitle('تسجيل الدخول');
  }, []);
  useEffect(() => {
    api.signInNotices().then((r) => {
      if (r.saved) setBoard({ heading: r.heading ?? '', subheading: r.subheading ?? '', footer: r.footer ?? '', notes: (r.notes ?? []).map((n) => ({ ...n, hidden: false, from: null, to: null })) });
    }, () => undefined);
  }, []);
  const usernameRef = useRef<HTMLInputElement>(null);
  const returnTo = '/' + (window.location.hash.startsWith('#auth-error') ? '' : window.location.hash);

  useEffect(() => {
    // Always land on the manual login form when the environment has neither automatic (Keycloak) nor a configured
    // manual directory — asking the operator to "notify the administrator" is worse than showing the form, since
    // this environment may still accept a local/platform account and the submit will surface the real server
    // answer either way. The explicit `?mode=manual` URL hint also wins.
    api
      .authStatus()
      .then((s) => {
        setStatus(s);
        if (!s.configured && !s.manual) setManual(true);
      })
      .catch(() => {
        setStatus({ provider: 'OIDC', configured: false, reachable: false, manual: false });
        setManual(true);
      });
    if (window.location.hash.startsWith('#auth-error') || window.location.search) history.replaceState(null, '', '/');
  }, []);

  useEffect(() => {
    if (manual) usernameRef.current?.focus();
  }, [manual]);

  const automaticReady = !!status?.configured && status.reachable;

  const back = () => {
    setManual(false);
    setPassword('');
    setReveal(false);
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    if (!username.trim() || !password) return setAlert({ kind: 'error', text: 'أدخل اسم المستخدم وكلمة المرور.' });
    setBusy(true);
    setAlert(null);
    try {
      const me = await api.directoryLogin(username.trim(), password);
      if (returnTo !== '/') history.replaceState(null, '', returnTo);
      onLogin(me);
    } catch (err) {
      const ae = err as ApiError;
      const reason = (ae.details as Record<string, string> | undefined)?.reason;
      setAlert({ kind: ae.code === 'SIGN_IN_THROTTLED' || ae.code?.startsWith('DIRECTORY') ? 'warning' : 'error', text: (reason && REASONS[reason]) || ae.message });
      setPassword('');
      setReveal(false);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="tm" dir="rtl">
      <section className="tm-shell">
        <ThemeToggle />
        <div className="tm-backdrop" aria-hidden="true" />
        <main className="tm-main">
          <div className="tm-card">
            {/* the application's own mark, as in the top bar (owner, 19 Nov 2026): Arabic name first, the Latin name under it */}
            <h1 className="tm-logo">
              <span className="tm-mark" aria-hidden="true">
                <BrandMark size={88} />
              </span>
              {/* the Latin name spreads over exactly the width of the Arabic one (owner, 19 Nov 2026) */}
              <span className="tm-names">
                <span className="tm-arabic-name" lang="ar">تمـــــركـــــز</span>
                <span className="tm-word" lang="en">
                  {'TMRKZ'.split('').map((letter, i) => <span key={i}>{letter}</span>)}
                </span>
              </span>
            </h1>
            <p className="tm-sub">المواقع · المرافق · الإجراءات الإدارية</p>
            <span className="tm-rule" aria-hidden="true" />
            <div className="tm-messages" role="status" aria-live="polite">
              {alert && (
                <div className={'tm-alert tm-alert-' + alert.kind}>
                  <span>{alert.text}</span>
                </div>
              )}
            </div>

            {!status && <p className="tm-help">جارٍ التحقق من خدمات الدخول…</p>}

            {status && !manual && (
              <div className="tm-choices">
                {status.configured && (
                  <a
                    className="tm-submit"
                    href={automaticReady ? '/api/v1/auth/oidc/start?return=' + encodeURIComponent(returnTo) : undefined}
                    aria-disabled={!automaticReady}
                    onClick={(e) => !automaticReady && e.preventDefault()}
                  >
                    {Icon.key}
                    <span className="tm-submit-label">{automaticReady ? status.label || 'الدخول الآلي برقم الــــ U' : 'الدخول الآلي غير متاح الآن'}</span>
                  </a>
                )}
                {status.manual && (
                  <button type="button" className="tm-ghost" onClick={() => setManual(true)}>
                    {Icon.user}
                    <span>إدخال رقم الـــــ U وكلمة المرور يدويا</span>
                  </button>
                )}
              </div>
            )}

            {status && manual && (
              <form className="tm-form" onSubmit={submit} onKeyDown={(e) => e.key === 'Escape' && back()} noValidate>
                <div className="tm-field">
                  <label className="tm-sr" htmlFor="tm-username">
                    اسم المستخدم
                  </label>
                  <input id="tm-username" ref={usernameRef} placeholder="اسم المستخدم" autoComplete="username" value={username} onChange={(e) => setUsername(e.target.value)} />
                  <span className="tm-glyph">{Icon.user}</span>
                </div>
                <div className="tm-field tm-with-reveal">
                  <label className="tm-sr" htmlFor="tm-password">
                    كلمة المرور
                  </label>
                  <input
                    id="tm-password"
                    type={reveal ? 'text' : 'password'}
                    placeholder="كلمة المرور"
                    autoComplete="current-password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                  />
                  <span className="tm-glyph">{Icon.lock}</span>
                  <button type="button" className="tm-reveal" aria-controls="tm-password" aria-pressed={reveal} aria-label="إظهار كلمة المرور أو إخفاؤها" onClick={() => setReveal(!reveal)}>
                    {reveal ? Icon.eyeOff : Icon.eye}
                  </button>
                </div>
                <button className={'tm-submit' + (busy ? ' is-loading' : '')} type="submit" disabled={busy}>
                  <span className="tm-submit-label">تسجيل الدخول</span>
                  <span className="tm-spinner" aria-hidden="true" />
                  <span className="tm-arrow">{Icon.forward}</span>
                </button>
                <button type="button" className="tm-ghost" onClick={back}>
                  <span className="tm-arrow">{Icon.back}</span>
                  <span>العودة لخيارات الدخول</span>
                </button>
                <p className="tm-help">الحساب المحلي يتحقق منه Keycloak، والحساب المؤسسي يتحقق منه الدليل. لا يحفظ النظام كلمة المرور.</p>
              </form>
            )}
            <p className="tm-foot">بيئة تشغيل داخلية معزولة · TMRKZ نسخة 1.0.0</p>
          </div>
        </main>
        <aside className="tm-board" aria-label="إرشادات الدخول">
          {/* «إرشادات صفحة الدخول» from the settings (ADR-083); the page's own notes until one is saved */}
          <header className="tm-board-head">
            <strong>{board.heading}</strong>
            <small>{board.subheading}</small>
          </header>
          {board.notes.map((n) => (
            <article key={n.id} className={'tm-note' + (n.kind === 'NOTICE' ? ' is-notice' : '')} data-note-kind={n.kind}>
              {n.meta && <span className="tm-note-meta">{n.meta}</span>}
              <b>{n.title}</b>
              <p>{n.text}</p>
            </article>
          ))}
          <footer className="tm-board-foot">{board.footer}</footer>
        </aside>
      </section>
    </div>
  );
}
