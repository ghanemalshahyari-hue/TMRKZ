import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { ApiError, api, newIdempotencyKey, onUnauthorized } from './api/client';
import type { SystemState, Me, OrgNode, Permission, RequestType, Settings, Site } from './api/types';
import { RequestWizard } from './components/RequestWizard';
import { AskHost } from './components/ask';
import { TopNavigation } from './components/shell/TopNavigation';
import { NoAccess, ScreenBoundary } from './components/ui';
import { AppContext, NAV, flattenOrgs, type AppContextValue, type View, type WizardRequest } from './lib/app';
import { todayDubai } from './lib/dates';
import { startVisibilityPoll } from './lib/visibilityPoll';
import { clearMapContexts } from './lib/mapState';
import { moreNav, primaryNav, restriction } from './lib/navigation';
import { AccessRequestsPage } from './pages/AccessRequestsPage';
import { NewRequestPage } from './pages/NewRequestPage';
import { AuditPage } from './pages/AuditPage';
import { CalendarPage } from './pages/CalendarPage';
import { DocsPage } from './pages/DocsPage';
import { HomePage } from './pages/HomePage';
import { FormStudio } from './pages/FormStudio';
import { LoginPage } from './pages/LoginPage';
import { OrgPage } from './pages/OrgPage';
import { PermissionsPage } from './pages/PermissionsPage';
import { RequestsPage } from './pages/RequestsPage';
import { ApprovalsPage } from './pages/ApprovalsPage';
import { SettingsPage } from './pages/SettingsPage';
import { RequestHealthPage } from './pages/RequestHealthPage';
import { SitesPage } from './pages/SitesPage';
import { WorkflowStudio } from './pages/WorkflowStudio';
import { clearDesktopUser, startDesktopNotifications } from './lib/desktopNotifications';
import { LAST_VIEW_KEY } from './lib/support';
import { setBookable, setGrantFacts, setSupportSeat } from './lib/navigation';
import { setSiteSetupRule } from './lib/stationingHub';
import { pageName, tabTitle } from './lib/title';
import { LATE_SAVE, recoverUnfinished } from './lib/autosave';
import { waitingGroups } from './lib/waiting';
import { SupportConsolePage } from './pages/SupportConsolePage';
import { SupportPage } from './pages/SupportPage';
import { FloatingAssist } from './components/assist/FloatingAssist';

// Stationing V3 (behind VITE_STATIONING_V3): loaded on demand, so the offline map code is a separate chunk
const StationingPolicyPage = lazy(() => import('./pages/StationingPolicyPage').then((m) => ({ default: m.StationingPolicyPage })));
const RestationingPage = lazy(() => import('./pages/RestationingPage').then((m) => ({ default: m.RestationingPage })));
const PosturePage = lazy(() => import('./pages/PosturePage').then((m) => ({ default: m.PosturePage })));
const FileReadingPage = lazy(() => import('./pages/FileReadingPage').then((m) => ({ default: m.FileReadingPage })));
const SiteSetupPage = lazy(() => import('./pages/SiteSetupPage').then((m) => ({ default: m.SiteSetupPage })));

const POLL_MS = 30_000;

/**
 * The address names the view. An empty address opens the home dashboard; the retired «الخريطة والمرافق» route and any
 * unknown one open «المواقع» (#stationing), and the address shows the real route.
 */
/** Who last worked in this tab: the page in the address is theirs. */
const LAST_PERSON_KEY = 'tmrkz-last-person';

/**
 * Where a sign-in lands (bug of 29 Nov 2026: a person signing in opened «طلب مناطق انتشار», the page the previous person had left
 * in the address): someone else than this tab's last person starts at home; the same person, back after the session ended,
 * stays where he was, and so does a link opened in a new tab.
 */
function landFor(person: string) {
  let last: string | null = null;
  try {
    last = sessionStorage.getItem(LAST_PERSON_KEY);
  } catch {
    /* private window */
  }
  // a new tab (nobody yet) keeps the address: a link opened before signing in still opens after it
  if (last && last !== person) history.replaceState(null, '', '#home');
}

function viewFromHash(): View {
  const next = location.hash.replace('#', '').split(/[/?]/)[0];
  if (next === 'home' || !next) return 'home';
  if (NAV.some(([id]) => id === next)) return next as View;
  history.replaceState(null, '', '#stationing');
  return 'stationing';
}

export function App() {
  const [me, setMe] = useState<Me | null>(null);
  const [checking, setChecking] = useState(true);
  const [waiting, setWaiting] = useState(false);

  // only «no session» (401) shows the sign-in page (bug of 29 Nov 2026: a reload while the server restarted after a rebuild got
  // a 502 and signed the person out though the session was still valid): the server unreachable is waited for and asked again
  useEffect(() => {
    let stop = false;
    let tries = 0;
    let timer: number | undefined;
    const attempt = () =>
      api
        .me()
        .then((m) => {
          if (stop) return;
          setMe(m);
          setWaiting(false);
          setChecking(false);
        })
        .catch((e: unknown) => {
          if (stop) return;
          const status = e instanceof ApiError ? e.status : 0;
          // a server that does not answer (an update) is waited for however long it takes, under the waiting page (ADR-161)
          if (status === 401 || status === 403 || (tries >= 60 && ![0, 502, 503, 504].includes(status))) {
            setMe(null);
            setWaiting(false);
            setChecking(false);
            return;
          }
          tries++;
          setWaiting(true);
          timer = window.setTimeout(attempt, 3000);
        });
    attempt();
    const off = onUnauthorized(() => setMe(null));
    return () => {
      stop = true;
      window.clearTimeout(timer);
      off();
    };
  }, []);

  // desktop notifications as in TNQL (ADR-050): for the signed-in person; at the sign-in page every toast closes
  useEffect(() => {
    if (checking) return;
    if (!me) return clearDesktopUser();
    return startDesktopNotifications(me.id);
  }, [checking, me?.id]);

  if (checking) return <div className="login-shell"><div className="empty" data-testid="session-check">{waiting ? 'الخادم غير متاح الآن (قد يُعاد تشغيله). تُستأنف جلستك تلقائياً عند عودته…' : 'جارٍ التحقق من الجلسة…'}</div></div>;
  if (!me) return <LoginPage onLogin={(m) => (landFor(m.id), setMe(m))} />;
  return <Workspace me={me} setMe={setMe} />;
}

/** «تهيئة المواقع»: the map screen, or «قراءة المواقع من ملف» at #siteSetup/files (ADR-147). */
function SiteSetupRoot() {
  const here = () => /^#siteSetup\/files(\/|$)/.test(location.hash);
  const [files, setFiles] = useState(here);
  useEffect(() => {
    const on = () => setFiles(here());
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  return files ? <FileReadingPage /> : <SiteSetupPage />;
}

function Workspace({ me, setMe }: { me: Me; setMe: (m: Me | null) => void }) {
  const [view, setView] = useState<View>(viewFromHash);
  const [revision, setRevision] = useState(0);
  const [toastMsg, setToastMsg] = useState<string | null>(null);
  const toastTimer = useRef<number | undefined>(undefined);
  const [wizard, setWizard] = useState<WizardRequest | null>(null);
  const [wizardUpdate, setWizardUpdate] = useState<(WizardRequest & { key: number }) | null>(null);
  const [selectedSiteId, setSelectedSiteId] = useState<string | null>(null);
  const [selectedRequestId, setSelectedRequestId] = useState<string | null>(null);
  const [mapDate, setMapDate] = useState(() => todayDubai());
  const [sites, setSites] = useState<Site[]>([]);
  const [state, setState] = useState<SystemState | null>(null);
  const [requestTypes, setRequestTypes] = useState<RequestType[]>([]);
  const [orgTree, setOrgTree] = useState<OrgNode[]>([]);
  const [settings, setSettings] = useState<Settings | null>(null);
  const [counts, setCounts] = useState({ tasks: 0, submitted: 0 });
  const [navOpen, setNavOpen] = useState(false);
  const [requestSlot, setRequestSlot] = useState<HTMLElement | null>(null);

  const can = useCallback((p: Permission) => me.permissions.includes(p), [me]);
  const toast = useCallback((message: string) => {
    setToastMsg(message);
    window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToastMsg(null), 4500);
  }, []);
  const bump = useCallback(() => setRevision((r) => r + 1), []);
  const [countRevision, setCountRevision] = useState(0);
  const recount = useCallback(() => setCountRevision((r) => r + 1), []);
  const refreshMe = useCallback(async () => {
    setMe(await api.me());
    bump();
  }, [setMe, bump]);
  const navigate = useCallback((v: View) => {
    location.hash = v;
  }, []);

  useEffect(() => {
    const onHash = () => {
      setView(viewFromHash());
      setNavOpen(false);
      window.scrollTo({ top: 0 });
      const m = document.getElementById('main');
      if (m) m.scrollTop = 0;
    };
    window.addEventListener('hashchange', onHash);
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && setNavOpen(false);
    document.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('hashchange', onHash);
      document.removeEventListener('keydown', onKey);
    };
  }, []);

  useEffect(() => {
    document.body.classList.toggle('nav-open', navOpen);
  }, [navOpen]);

  // «مركز الدعم» (ADR-053): a report names the screen the person came from; the console opens for a support seat
  useEffect(() => {
    if (view === 'support' || view === 'supportConsole') return;
    try {
      sessionStorage.setItem(LAST_VIEW_KEY, view);
    } catch {
      /* private window */
    }
  }, [view]);
  useEffect(() => {
    try {
      sessionStorage.setItem(LAST_PERSON_KEY, me.id);
    } catch {
      /* private window */
    }
  }, [me.id]);
  // what an interrupted session left on this device becomes a draft in the system (ADR-141)
  useEffect(() => {
    if (!me.permissions.length) return undefined;
    const recover = () => void recoverUnfinished(me.id).then((n) => n > 0 && (toast(n === 1 ? 'حُفظ ما كتبته قبل انقطاع الاتصال: تجده في «متابعة الطلبات»' : `حُفظت ${n} طلبات كتبتها قبل انقطاع الاتصال: تجدها في «مسودات»`), bump()));
    const late = () => bump();
    recover();
    window.addEventListener('online', recover);
    window.addEventListener(LATE_SAVE, late);
    return () => {
      window.removeEventListener('online', recover);
      window.removeEventListener(LATE_SAVE, late);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [me.id]);
  const wizardKey = useMemo(() => (wizard ? newIdempotencyKey() : 'none'), [wizard]);
  setSupportSeat(me.supportSeat);
  setSiteSetupRule(me.siteSetup);
  setGrantFacts(me.grants);
  setBookable(!sites.length || sites.some((x) => x.resources.length > 0));

  // reference data shared by screens; reloaded after mutations and identity changes
  // each list is asked for only with a right its endpoint accepts (a user holding one single action asks for none)
  useEffect(() => {
    const any = (...p: Permission[]) => p.some((x) => me.permissions.includes(x));
    if (any('VIEW', 'VIEW_SUMMARY', 'MANAGE_FACILITIES')) api.sites().then(setSites).catch(() => setSites([]));
    else setSites([]);
    if (any('VIEW', 'VIEW_SUMMARY', 'CREATE', 'CONFIGURE')) api.requestTypes().then(setRequestTypes).catch(() => setRequestTypes([]));
    else setRequestTypes([]);
    if (any('VIEW', 'VIEW_SUMMARY', 'MANAGE_ACCESS', 'MANAGE_FACILITIES', 'CONFIGURE')) api.orgTree().then(setOrgTree).catch(() => setOrgTree([]));
    else setOrgTree([]);
    // a person with no permission yet has one page, and these answers are refused to them
    if (me.permissions.length) api.policy().then((p) => setSettings(p.settings)).catch(() => setSettings(null));
    else setSettings(null);
    api.systemState().then(setState).catch(() => setState(null));
  }, [revision, me.id]);

  // short polling for counts; every call is scoped server-side, so revoked access stops updates immediately.
  // Visibility-aware: paused while the tab is hidden, one refresh on wake-up (ADR-094 Gate 2 §N). The poller
  // itself lives in `lib/visibilityPoll` so it can be unit-tested with a fake document.
  useEffect(() => {
    let live = true;
    const load = () => {
      Promise.all([
        can('REVIEW') ? api.tasks({ silent401: true }).then((t) => t.length).catch(() => 0) : Promise.resolve(0),
        me.summaryOnly || !me.permissions.length ? Promise.resolve(0) : api.requests({ status: 'SUBMITTED', size: 1 }, { silent401: true }).then((p) => p.total).catch(() => 0),
        // what waits for this person's decision, on the bar beside «الاعتمادات»: stationing and permission requests (ADR-133)
        can('REVIEW') ? api.requestOverview('MY_TURN', { silent401: true }).then((l) => waitingGroups(l).decide.length).catch(() => 0) : Promise.resolve(0),
      ]).then(([tasks, submitted, waiting]) => live && setCounts({ tasks: tasks + waiting, submitted }));
    };
    const stop = startVisibilityPoll({ load, intervalMs: POLL_MS });
    return () => {
      live = false;
      stop();
    };
  }, [revision, countRevision, me, can]);

  const orgs = useMemo(() => flattenOrgs(orgTree), [orgTree]);

  const ctx: AppContextValue = {
    me,
    refreshMe,
    can,
    summaryOnly: me.summaryOnly,
    toast,
    openWizard: (w) => {
      if (!can('CREATE')) return toast('لا تملك صلاحية إنشاء الطلبات');
      // A new map selection while a map draft is open is shown to the user as a change before it is applied.
      if (wizard && wizard.layout === 'drawer' && w.prefill && !w.requestId && !wizard.requestId) {
        setWizardUpdate({ ...w, key: Date.now() });
        return;
      }
      setWizardUpdate(null);
      setWizard(w);
    },
    revision,
    bump,
    recount,
    selectedSiteId,
    setSelectedSiteId,
    selectedRequestId,
    setSelectedRequestId,
    mapDate,
    setMapDate,
    sites,
    state,
    requestTypes,
    orgs,
    settings,
    counts,
    navigate,
    requestSlot,
    setRequestSlot,
    wizardActive: !!wizard && wizard.layout === 'drawer',
  };

  const pages: Record<View, () => ReactNode> = {
    home: () => <HomePage />,
    stationing: () => <SitesPage />,
    stationingPolicy: () => (
      <Suspense fallback={<div className="tz-suspense-pane" aria-busy="true" />}>
        <StationingPolicyPage />
      </Suspense>
    ),
    // Owner, 20 Nov 2026: Suspense fallback is an invisible pane (not a centred text), so the way tabs don't flash a
    // «جارٍ تحميل الخريطة…» box before the editor shell renders — the editor shows its own loading state once mounted.
    restationing: () => (
      <Suspense fallback={<div className="tz-suspense-pane" aria-busy="true" />}>
        <RestationingPage />
      </Suspense>
    ),
    newRequest: () => <NewRequestPage />,
    // «الطلبات» is merged into «متابعة الطلبات» (owner, 29 Nov 2026): its address opens it; someone without the stationing
    // workspace has the permission requests (ADR-141)
    allRequests: () => <MovedTo hash={restriction('restationing', can, me.summaryOnly) ? '#accessInbox?tab=all' : '#restationing?filter=mine'} />,
    posture: () => (
      <Suspense fallback={<div className="tz-suspense-pane" aria-busy="true" />}>
        <PosturePage />
      </Suspense>
    ),
    siteSetup: () => (
      <Suspense fallback={<div className="tz-suspense-pane" aria-busy="true" />}>
        <SiteSetupRoot />
      </Suspense>
    ),
    requests: () => <RequestsPage />,
    review: () => <ApprovalsPage />,
    calendar: () => <CalendarPage />,
    org: () => <OrgPage />,
    workflow: () => <WorkflowStudio />,
    forms: () => <FormStudio />,
    permissions: () => <PermissionsPage />,
    settings: () => <SettingsPage />,
    requestHealth: () => <RequestHealthPage />,
    audit: () => <AuditPage />,
    docs: () => <DocsPage />,
    requestAccess: () => <AccessRequestsPage />,
    accessInbox: () => <AccessRequestsPage />,
    support: () => <SupportPage />,
    supportConsole: () => <SupportConsolePage />,
  };
  // signing in is not a permission: a person with none has only the page to ask (ADR-044)
  const noAccess = me.permissions.length === 0;
  // «مركز الدعم» stays open to someone with no permission yet: they are the ones who most need help. Nothing else — not even a
  // request sent to them «للعلم» (owner, 16 Nov 2026: «request page and support only»); the server refuses the rest
  const shownView: View = noAccess && view !== 'support' ? 'requestAccess' : view;
  const links = useMemo(
    () => (noAccess ? [{ view: 'requestAccess' as View, label: 'طلب صلاحية', icon: 'shield' }, { view: 'support' as View, label: 'مركز الدعم', icon: 'help' }] : primaryNav(can, me.summaryOnly)),
    [can, me.summaryOnly, noAccess],
  );
  const more = useMemo(() => (noAccess ? [] : moreNav(can, me.summaryOnly)), [can, me.summaryOnly, noAccess]);
  // the tab names the page on screen; the two request ways share a view, so the address is read again when it changes
  useEffect(() => {
    const name = () => (document.title = tabTitle(pageName(shownView, links, location.hash)));
    name();
    window.addEventListener('hashchange', name);
    return () => window.removeEventListener('hashchange', name);
  }, [shownView, links]);
  // Owner, 20 Nov 2026: the global «＋ إنشاء» button is removed from the top bar. The three way tabs on top handle their
  // requests; other requests (SITE_REGISTRATION, ACCESS) open through «المزيد → طلب جديد / طلب صلاحية» and context actions.
  const create: { id: string; label: string; href: string; icon: string }[] = [];
  // the operational views fill the screen below the top bar; every other page keeps its own layout inside the shell
  const console = shownView === 'home' || shownView === 'restationing' || shownView === 'stationing' || shownView === 'posture' || shownView === 'siteSetup';
  const logout = async () => {
    let target = '/';
    try {
      target = (await api.logout()).redirect || '/';
    } finally {
      clearMapContexts();
      setMe(null);
      window.location.assign(target);
    }
  };

  return (
    <AppContext.Provider value={ctx}>
      <div className={'tz-app' + (console ? ' is-console' : ' is-page')} data-view={shownView}>
        <a className="tz-skip" href="#main" onClick={(e) => (e.preventDefault(), document.getElementById('main')?.focus())}>تخطي إلى المحتوى</a>
        <TopNavigation me={me} view={shownView} links={links} more={more} create={create} onLogout={logout} navOpen={navOpen} setNavOpen={setNavOpen} />
        <button id="navShade" className="nav-shade" aria-label="إغلاق القائمة" onClick={() => setNavOpen(false)} hidden={!navOpen} />
        <main id="main" className="tz-main" tabIndex={-1}>
          <ScreenBoundary resetKey={shownView}>{!restriction(shownView, can, me.summaryOnly) ? pages[shownView]()
            // an old link to the approver's part, opened by someone who only asks: their own requests, never a refusal
            : shownView === 'accessInbox' && !restriction('requestAccess', can, me.summaryOnly) ? <MovedTo hash="#requestAccess" /> : <NoAccess />}</ScreenBoundary>
        </main>
      </div>
      {/* TNQL's floating «الدعم» and «المساعد الذكي» on every signed-in screen (ADR-056) */}
      <FloatingAssist view={shownView} />
      {/* each request opened has its own form: one left before its last save still saves itself (ADR-141) */}
      <RequestWizard key={wizardKey} request={wizard} update={wizardUpdate} onUpdateHandled={() => setWizardUpdate(null)} onClose={() => (setWizard(null), setWizardUpdate(null))} />
      <AskHost />
      <div id="toast" className="toast" role="status" hidden={!toastMsg}>
        {toastMsg}
      </div>
    </AppContext.Provider>
  );
}

/** An address that moved: replaced at once by its new one, so «رجوع» does not come back to it. */
function MovedTo({ hash }: { hash: string }) {
  useEffect(() => {
    location.replace(hash);
  }, [hash]);
  return null;
}
