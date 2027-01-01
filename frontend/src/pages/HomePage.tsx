import { Suspense, lazy, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import type { GeoJSONSource, Map as MlMap } from 'maplibre-gl';
import { ranked } from '../lib/people';
import { homeEmpty } from '../lib/homeEmpty';
import { api, type HomeCard, type OverviewItem } from '../api/client';
import type { Notification, Permission, RequestHealthSummary, RestationingListItem, RestationingState, Site, StationingRecord, TaskItem } from '../api/types';
import { BrandMark } from '../components/shell/TopNavigation';
import { Icon } from '../components/ui';
import { StatePill } from '../components/workspace/StatePill';
import { useApp } from '../lib/app';
import { since } from '../lib/ago';
import { fromStationing } from '../lib/requestsBoard';
import { homeActions, type HomeAction } from '../lib/homeActions';
import { restriction } from '../lib/navigation';
import { rememberReturn } from '../lib/returnContext';
import { STATIONING_V3_ENABLED } from '../lib/stationingV3';
import { waitingGroups, waitingHref } from '../lib/waiting';
import type { Selection } from '../components/workspace/CommandMap';
import { MapBoundary } from '../components/map/maplibre/MapUnavailable';
import type { BasemapMode } from '../components/map/maplibre/offlineStyle';
import { drawn, setMapChoice, useLibraryMaps, useMapChoice } from '../components/map/maplibre/library';
import { ALL_SITES, KIND_LABEL, SITE_KINDS, VIEW_LABEL, isNarrowed, siteKinds, visibleSites, type HomeMapFilter, type HomeMapView, type SiteKind } from '../lib/homeMapView';
import { RowGrip, Splits } from '../components/Resize';

// The offline map is loaded on demand.
const CommandMap = lazy(() => import('../components/workspace/CommandMap'));

const REVIEW: RestationingState[] = ['UNDER_REVIEW', 'CANCELLATION_PENDING', 'START_HELD_PENDING_CANCELLATION'];
const RETURNED: RestationingState[] = ['RETURNED_FOR_CHANGES'];
const DAY = 86_400_000;

function Stat({ icon, value, label, tone = '', href, testid }: { icon: string; value: ReactNode; label: string; tone?: string; href?: string; testid?: string }) {
  const body = (
    <>
      <span className={'tz-stat-icon ' + tone}><Icon name={icon} /></span>
      <span className="tz-stat-text"><b>{value}</b><span>{label}</span></span>
    </>
  );
  return href ? <a className="tz-stat" data-testid={testid} href={href}>{body}</a> : <div className="tz-stat" data-testid={testid}>{body}</div>;
}

const ar = (n: number | null | undefined) => (n == null ? '…' : n.toLocaleString('ar-AE'));

/**
 * The person's role for the dashboard: what the shell knows about them decides which panels load and which numbers show. Its name
 * is the role they were given, as the bar shows it (a chain approver was called «صاحب الاعتماد النهائي» here).
 */
function useRoleData(can: (p: Permission) => boolean, given: string | null | undefined) {
  const isConfig = can('CONFIGURE');
  const isFinal = can('FINAL_APPROVE_STATIONING') || can('APPROVE') || can('APPROVE_HIERARCHY');
  const isReviewer = can('REVIEW');
  const isAccess = can('MANAGE_ACCESS');
  const isRequester = can('CREATE_RESTATIONING') || can('REQUEST_SITE_REGISTRATION') || can('CREATE');
  const isAudit = can('AUDIT');
  const isViewer = can('VIEW') || can('VIEW_SUMMARY') || can('VIEW_OPERATIONAL_POSTURE');
  const isOperations = can('DECIDE_UNIT_OPERATIONS');
  const isSiteOps = can('MANAGE_FACILITIES') || can('MANAGE_SITE_LINKS') || can('CORRECT_STATIONING');
  const isNoAccess = !isConfig && !isFinal && !isReviewer && !isAccess && !isRequester && !isAudit && !isViewer && !isOperations && !isSiteOps;
  const title = given ? given
    : isConfig ? 'مدير النظام'
    : isFinal ? 'معتمد الطلبات'
    : isOperations ? 'معتمد عمليات الوحدة'
    : isAccess ? 'مدير الصلاحيات'
    : isReviewer ? 'مراجع الطلبات'
    : isSiteOps ? 'مدير المواقع'
    : isAudit ? 'مدقق السجلات'
    : isRequester ? 'مقدم طلب'
    : isViewer ? 'مطّلع'
    : 'مستخدم';
  return { isConfig, isFinal, isReviewer, isAccess, isRequester, isAudit, isViewer, isOperations, isSiteOps, isNoAccess, title };
}

/** The dashboard's three questions (owner brief, 20 Nov 2026): what needs me, where is it, what may I do about it. */
export function HomePage() {
  const app = useApp();
  const role = useRoleData(app.can, app.me.primaryRole?.name);
  const canRs = STATIONING_V3_ENABLED && !restriction('restationing', app.can, app.summaryOnly);
  const canSites = !restriction('stationing', app.can, app.summaryOnly);
  const canUnits = !restriction('org', app.can, app.summaryOnly);
  // the sites, and who is stationed on them, are two rights: without the first there is no map here, and without the second no
  // count of stationed units — never a zero that means «you may not see it» (owner, 16 Dec 2026)
  const canMap = STATIONING_V3_ENABLED && (app.can('VIEW') || app.can('MANAGE_FACILITIES'));
  const seesStationed = STATIONING_V3_ENABLED && app.can('VIEW');
  const actions = useMemo(() => homeActions(app.can, app.summaryOnly), [app.can, app.summaryOnly]);

  const [requests, setRequests] = useState<RestationingListItem[] | null>(null);
  const [current, setCurrent] = useState<StationingRecord[] | null>(null);
  const [notes, setNotes] = useState<Notification[] | null>(null);
  const [cards, setCards] = useState<HomeCard[]>([]);
  const [tasks, setTasks] = useState<TaskItem[] | null>(null);
  const [turn, setTurn] = useState<OverviewItem[] | null>(null);
  const [healthSummary, setHealthSummary] = useState<RequestHealthSummary | null>(null); // eslint-disable-line @typescript-eslint/no-unused-vars

  useEffect(() => { api.homeCards().then(setCards).catch(() => setCards([])); }, [app.revision]);
  useEffect(() => {
    if (role.isConfig) api.requestHealthSummary().then(setHealthSummary).catch(() => setHealthSummary(null));
    else setHealthSummary(null);
  }, [app.revision, role.isConfig]);
  useEffect(() => {
    if (canRs) api.restationingRequests().then(setRequests).catch(() => setRequests([]));
    else setRequests([]);
    if (seesStationed) api.stationingCurrent().then(setCurrent).catch(() => setCurrent([]));
    else setCurrent([]);
    api.notifications().then(setNotes).catch(() => setNotes([]));
    if (role.isReviewer || role.isFinal || role.isOperations) api.tasks().then(setTasks).catch(() => setTasks([]));
    else setTasks([]);
    // everything that waits for this person, stationing and permission requests together: the server's one answer for every role.
    // «tasks» above is the facility requests alone — an approver with two requests waiting read «0» here (16 Dec 2026)
    if (!role.isNoAccess) api.requestOverview('MY_TURN').then(setTurn).catch(() => setTurn([]));
    else setTurn([]);
  }, [app.revision, canRs, seesStationed, role.isReviewer, role.isFinal, role.isOperations, role.isNoAccess]);

  // Live counts
  const countOf = (states: RestationingState[]) => requests?.filter((r) => states.includes(r.state)).length ?? 0;
  const temporary = useMemo(() => current?.filter((c) => c.kind === 'TEMPORARY') ?? [], [current]);
  const nearReturnStations = useMemo(
    () => temporary.filter((c) => c.plannedEnd && new Date(c.plannedEnd).getTime() - Date.now() < 30 * DAY),
    [temporary],
  );
  const stationedUnits = useMemo(() => new Set(current?.map((c) => c.orgId) ?? []), [current]);
  const overdueTasks = useMemo(() => tasks?.filter((t) => t.overdue).length ?? 0, [tasks]);
  const waiting = useMemo(() => waitingGroups(turn ?? []), [turn]);
  const deciding = turn == null ? null : waiting.decide.length + (tasks?.length ?? 0);
  const toDo = waiting.returned.length + waiting.activate.length + waiting.fyi.length;
  const oldReview = useMemo(
    () => (requests ?? []).filter((r) => REVIEW.includes(r.state) && Date.now() - new Date(r.updatedAt).getTime() > DAY).length,
    [requests],
  );

  // Ground-truth sets of site IDs: the sites a piece of work points to on the map (for highlight and warning).
  const oldReviewSites = useMemo<Set<string>>(() => new Set(), [requests]);
  // Owner, 21 Nov 2026: the «ملخص الحالة» rows become filter buttons on the map.
  //  - permanent/temporary: site IDs come straight from the live stationing records;
  //  - طلبات قيد الاعتماد: the list item carries no siteId, so we take the requesting unit's current site. Those sites are
  //    then styled with a dotted ring on the map so an in-review request reads at a glance (CommandMap `inReview` prop).
  const permanentSiteIds = useMemo(() => [...new Set((current ?? []).filter((c) => c.kind !== 'TEMPORARY').map((c) => c.siteId))], [current]);
  const temporarySiteIds = useMemo(() => [...new Set(temporary.map((c) => c.siteId))], [temporary]);
  const reviewSiteIds = useMemo(() => {
    const siteByUnit = new Map<string, string>();
    for (const c of current ?? []) siteByUnit.set(c.orgId, c.siteId);
    const ids = new Set<string>();
    for (const r of requests ?? []) if (REVIEW.includes(r.state)) {
      const siteId = siteByUnit.get(r.requestingUnit.id);
      if (siteId) ids.add(siteId);
    }
    return [...ids];
  }, [requests, current]);
  const needsAttentionSites = useMemo(
    () => new Set<string>([...nearReturnStations.map((c) => c.siteId), ...oldReviewSites]),
    [nearReturnStations, oldReviewSites],
  );
  const siteById = useMemo(() => new Map(app.sites.map((s) => [s.id, s])), [app.sites]);
  // the map's own tools (owner, 30 Nov 2026): «طبقات» the background, «الفلاتر» and «عرض حسب» which sites it shows
  const [basemap, setBasemap] = useState<BasemapMode>('street');
  // a published map in place of the background (ADR-155): choosing one of the usual two brings it back
  const libraryMaps = useLibraryMaps();
  const mapChoice = useMapChoice();
  const usualMap = !drawn(libraryMaps, mapChoice).base;
  const pickBasemap = (m: BasemapMode) => {
    if (!usualMap) setMapChoice({ ...mapChoice, base: null });
    setBasemap(m);
  };
  const [mapTool, setMapTool] = useState<'layers' | 'filters' | null>(null);
  const [mapFilter, setMapFilter] = useState<HomeMapFilter>(ALL_SITES);
  const kindOf = useMemo(() => siteKinds(current ?? []), [current]);
  const shownSites = useMemo(
    () => visibleSites(app.sites, mapFilter, kindOf, new Set(reviewSiteIds), needsAttentionSites),
    [app.sites, mapFilter, kindOf, reviewSiteIds, needsAttentionSites],
  );
  const shownIds = useMemo(() => new Set(shownSites.map((s) => s.id)), [shownSites]);
  const toggleKind = (k: SiteKind) => setMapFilter((f) => {
    const kinds = new Set(f.kinds);
    if (kinds.has(k)) kinds.delete(k); else kinds.add(k);
    return { ...f, kinds };
  });

  // Selection: nothing, a site, a cluster, or a request from the attention list.
  type DashSelection = Selection | { kind: 'request'; requestId: string };
  const [selection, setSelection] = useState<DashSelection>({ kind: 'none' });
  const [highlight, setHighlight] = useState<readonly string[]>([]);
  const mapRef = useRef<MlMap | null>(null);

  const onSelect = (s: Selection) => {
    setSelection(s);
    setHighlight([]);
  };
  const pickRequest = (r: RestationingListItem) => {
    setSelection({ kind: 'request', requestId: r.id });
    // the list item does not carry the current and proposed site ids; a full read happens on «فتح الطلب»
    setHighlight([]);
  };
  const pickAttention = (ids: string[]) => {
    setSelection({ kind: 'none' });
    setHighlight(ids);
  };
  const expandCluster = async () => {
    if (selection.kind !== 'cluster' || !mapRef.current) return;
    const map = mapRef.current;
    const src = map.getSource('cmd') as GeoJSONSource | undefined;
    if (!src) return;
    try {
      const zoom = await src.getClusterExpansionZoom(selection.clusterId);
      map.easeTo({ center: [selection.lng, selection.lat], zoom: zoom + 0.5, duration: 600 });
      const leaves = await src.getClusterLeaves(selection.clusterId, Math.min(selection.count, 200), 0);
      const ids = leaves.map((f) => f.properties?.id as string).filter(Boolean);
      setHighlight(ids);
    } catch { /* cluster already expanded */ }
  };
  const clearHighlight = () => { setHighlight([]); setSelection({ kind: 'none' }); };
  // Owner, 21 Nov 2026: «عرض الموقع» zooms to the selected site on the dashboard map and keeps it selected instead of
  // navigating away to the Sites page. If the map isn't ready yet, the selection stays — opening the map later lands on it.
  const showSiteOnMap = (siteId: string) => {
    setSelection({ kind: 'site', siteId });
    setHighlight([]);
    const s = siteById.get(siteId);
    const loc = s?.location;
    const m = mapRef.current;
    if (m && loc) m.easeTo({ center: [loc.lng, loc.lat], zoom: Math.max(m.getZoom(), 14), duration: 600 });
  };

  // Empty installation: identity + guidance only (ADR-094).
  // said only to a person who would see the data if it were there; for any other role it would be untrue
  const seesData = app.can('VIEW') || app.can('CONFIGURE') || app.can('MANAGE_FACILITIES');
  const empty = seesData && homeEmpty({ orgs: app.orgs.length, sites: app.sites.length, stationed: current, requests, cards: cards.length });
  if (empty) {
    return (
      <div className="tz-home tz-home-empty" data-testid="home-empty">
        <DashHeader app={app} role={role.title} />
        <section className="tz-dash-empty" aria-label="لا بيانات بعد">
          <p>لا بيانات في النظام بعد: لا وحدات ولا مواقع ولا تمركز.</p>
          {app.can('CONFIGURE') && <p className="muted">تبدأ من «إعدادات النظام ← مصدر الموارد البشرية»، ثم «تهيئة المواقع» و«إعادة التمركز».</p>}
        </section>
      </div>
    );
  }
  if (role.isNoAccess) {
    return (
      <div className="tz-home tz-home-empty" data-testid="home-zero-access">
        <DashHeader app={app} role="لا توجد لديك صلاحيات بعد" />
        <section className="tz-dash-card" style={{ padding: 24, textAlign: 'center' }}>
          <p>لم تُمنح صلاحيات لحسابك بعد.</p>
          <p className="muted">اطلب ما يلزمك من صفحة «طلب صلاحية».</p>
          <a className="button primary" href="#requestAccess">فتح «طلب صلاحية»</a>
        </section>
      </div>
    );
  }

  // The KPI strip: first the role's own urgent counts, then the shared operational state, then inventory last (owner §29).
  const stats: ReactNode[] = [];
  if (role.isReviewer) stats.push(<Stat key="waiting" testid="stat-waiting" icon="shield" tone={(deciding ?? 0) > 0 ? 'amber' : ''} value={ar(deciding)} label="بانتظار قرارك" href="#review" />);
  if (overdueTasks > 0) stats.push(<Stat key="overdue" testid="stat-overdue" icon="clock" tone="red" value={ar(overdueTasks)} label="مهام فائتة الموعد" href="#review" />);
  if (role.isRequester && !role.isConfig)
    stats.push(<Stat key="todo" testid="stat-my-turn" icon="reset" tone={toDo > 0 ? 'amber' : ''} value={turn == null ? '…' : ar(toDo)} label="تنتظر إجراءً منك" href="#restationing?filter=mine" />);
  if (canRs) stats.push(<Stat key="review" testid="stat-review" icon="file" value={requests == null ? '…' : ar(countOf(REVIEW))} label="طلبات قيد الاعتماد" href="#restationing?filter=all" />);
  if (canRs && role.isConfig) stats.push(<Stat key="returned" testid="stat-returned" icon="reset" value={ar(countOf(RETURNED))} label="طلبات معادة للتعديل" href="#restationing?filter=all" />);
  if (seesStationed) {
    stats.push(<Stat key="temporary" testid="stat-temporary" icon="clock" tone={temporary.length > 0 ? 'green' : ''} value={ar(temporary.length)} label="التمركز المؤقت النشط" />);
    stats.push(<Stat key="stationed" testid="stat-stationed" icon="layers" value={ar(stationedUnits.size)} label="الوحدات المتمركزة حالياً" />);
  }
  if (canSites && (seesStationed || canMap || app.sites.length > 0)) stats.push(<Stat key="sites" testid="stat-sites" icon="building" value={ar(app.sites.length)} label="المواقع" href="#stationing" />);
  if (canUnits) stats.push(<Stat key="units" testid="stat-units" icon="units" value={ar(app.orgs.length)} label="الوحدات" href="#org" />);

  // Attention rows: each one lives as a clickable chip that filters the map and updates the right panel.
  const attention: { count: number; label: string; ids?: string[]; href?: string }[] = [];
  if (deciding) attention.push({ count: deciding, label: deciding === 1 ? 'طلب ينتظر قرارك' : 'طلبات تنتظر قرارك', href: role.isReviewer ? '#review' : '#restationing?filter=mine' });
  if (role.isReviewer && overdueTasks > 0) attention.push({ count: overdueTasks, label: 'مهام مراجعة فائتة الموعد', href: '#review' });
  // one item opens itself; several open their list
  const to = (l: OverviewItem[], list: string | undefined) => (l.length === 1 ? waitingHref(l[0]) : list);
  if (waiting.returned.length) attention.push({ count: waiting.returned.length, label: waiting.returned.length === 1 ? 'طلب أُعيد إليك للتعديل' : 'طلبات أُعيدت إليك للتعديل', href: to(waiting.returned, '#restationing?filter=mine') });
  if (waiting.activate.length) attention.push({ count: waiting.activate.length, label: waiting.activate.length === 1 ? 'طلب معتمد ينتظر التفعيل' : 'طلبات معتمدة تنتظر التفعيل', href: to(waiting.activate, canRs ? '#restationing?filter=all' : undefined) });
  if (waiting.fyi.length) attention.push({ count: waiting.fyi.length, label: waiting.fyi.length === 1 ? 'طلب وصلك للعلم' : 'طلبات وصلتك للعلم', href: canRs ? to(waiting.fyi, '#restationing?filter=all') : '#requestAccess' });
  if ((role.isFinal || role.isOperations || role.isReviewer || role.isConfig) && oldReview > 0)
    attention.push({ count: oldReview, label: (oldReview === 1 ? 'طلب' : 'طلبات') + ' قيد الاعتماد منذ أكثر من 24 ساعة', ids: [...oldReviewSites], href: '#restationing?filter=all' });
  if ((role.isOperations || role.isConfig) && nearReturnStations.length > 0)
    attention.push({ count: nearReturnStations.length, label: 'مواقع بتمركز مؤقت يقترب موعد انتهائها', ids: nearReturnStations.map((c) => c.siteId) });

  const recent = (requests ?? []).slice().sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)).slice(0, 4);
  const alerts = (notes ?? []).slice(0, 3);

  return (
    <div className="tz-dash tz-dash-v2" data-testid="home-dashboard" data-role={role.title}>
      <DashHeader app={app} role={role.title} />

      {stats.length > 0 && <section className={'tz-dash-stats' + (stats.length < 6 ? ' few' : '')} aria-label="مؤشرات رئيسية">{stats}</section>}

      <div className={'tz-dash-grid tz-dash-grid-wide' + (canMap ? '' : ' no-map')}>
        <Splits id="home" main={1} />
        {/* ---- LEFT: what needs attention, then latest requests, then latest alerts ------------ */}
        <aside className="tz-dash-side tz-dash-attention" aria-label="ما يحتاج انتباهك">
          <div className={'tz-dash-card tz-attn' + (attention.length ? '' : ' calm')} data-testid="attention-panel">
            <header><Icon name={attention.length ? 'alert' : 'check'} /> ما يحتاج انتباهك الآن</header>
            <ul>
              {attention.length === 0 && <li className="muted">لا شيء ينتظرك الآن.</li>}
              {attention.map((a, i) => {
                const active = a.ids && a.ids.length > 0 && a.ids.every((x) => highlight.includes(x)) && a.ids.length === highlight.length;
                const common = <><em className="tz-attn-badge">{ar(a.count)}</em> <span>{a.label}</span></>;
                if (a.ids && a.ids.length > 0)
                  return (
                    <li key={i}>
                      <button type="button" className={'tz-attn-row' + (active ? ' is-active' : '')} onClick={() => pickAttention(a.ids ?? [])} data-testid="attention-row">{common}</button>
                    </li>
                  );
                return <li key={i}>{a.href ? <a className="tz-attn-row" href={a.href}>{common}</a> : <span className="tz-attn-row">{common}</span>}</li>;
              })}
              {highlight.length > 0 && <li><button type="button" className="tz-attn-clear" onClick={clearHighlight}>إلغاء التصفية</button></li>}
            </ul>
          </div>

          {role.isConfig && healthSummary && (
            <div className="tz-dash-card" data-testid="system-health-widget">
              <header className="tz-dash-card-head">
                <h3>الطلبات المفتوحة</h3>
                <a className="tz-link" href="#requestHealth">فتح ←</a>
              </header>
              <ul className="tz-attn-list">
                {healthSummary.stuck > 0 && <li><em className="tz-attn-badge" style={{ background: '#9a2a22' }}>{ar(healthSummary.stuck)}</em> <a className="tz-attn-row" href="#requestHealth">طلبات عالقة لا يستطيع أحد البت فيها</a></li>}
                {healthSummary.warning > 0 && <li><em className="tz-attn-badge">{ar(healthSummary.warning)}</em> <a className="tz-attn-row" href="#requestHealth">طلبات تحتاج انتباه</a></li>}
                {healthSummary.outboxFailed > 0 && <li><em className="tz-attn-badge" style={{ background: '#9a2a22' }}>{ar(healthSummary.outboxFailed)}</em> <a className="tz-attn-row" href="#requestHealth">حدث تمركز فشل تسليمه</a></li>}
                {healthSummary.peopleWithoutLocalUnit > 0 && <li><em className="tz-attn-badge">{ar(healthSummary.peopleWithoutLocalUnit)}</em> <span className="tz-attn-row">أشخاص بلا وحدة محلية</span></li>}
                {healthSummary.stuck === 0 && healthSummary.warning === 0 && healthSummary.outboxFailed === 0 && healthSummary.peopleWithoutLocalUnit === 0 && (
                  <li className="muted">كل الطلبات المفتوحة سليمة.</li>
                )}
              </ul>
            </div>
          )}

          {canRs && (
            <div className="tz-dash-card">
              <header className="tz-dash-card-head"><h3>آخر الطلبات</h3><a className="tz-link" href="#restationing?filter=all">عرض الكل ←</a></header>
              <ul className="tz-reqs">
                {recent.length === 0 && <li className="muted">لا طلبات ضمن نطاقك.</li>}
                {recent.map((r) => (
                  <li key={r.id}>
                    <button type="button" data-testid="recent-request" className={'tz-req-row' + (selection.kind === 'request' && selection.requestId === r.id ? ' is-active' : '')} onClick={() => pickRequest(r)}>
                      <div className="tz-req-head"><StatePill state={r.state} /><small className="muted">{since(r.updatedAt)}</small></div>
                      <b>{fromStationing(r).typeLabel}</b>
                      <small className="muted">{r.requestingUnit.name} · <bdi>{r.number}</bdi></small>
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}

          <div className="tz-dash-card">
            <header className="tz-dash-card-head"><h3>أحدث التنبيهات</h3>{!restriction('audit', app.can, app.summaryOnly) && <a className="tz-link" href="#audit">سجل الإجراءات ←</a>}</header>
            <ul className="tz-alerts">
              {alerts.length === 0 && <li className="muted">لا تنبيهات جديدة.</li>}
              {alerts.map((n) => (
                <li key={n.id}><Icon name="bell" /><div>{n.link?.startsWith('#') ? <a href={n.link}><b>{n.title}</b></a> : <b>{n.title}</b>}{n.body && <small>{n.body}</small>}<small className="muted">{since(n.createdAt)}</small></div></li>
              ))}
            </ul>
          </div>
        </aside>

        {!canMap && (
          <section className="tz-dash-centre tz-start" aria-label="ابدأ من هنا" data-testid="home-start">
            <h2>ابدأ من هنا</h2>
            <div className="tz-start-grid">
              {actions.map((a) => (
                <a key={a.id} href={a.href} data-action={a.id}><Icon name={a.icon} /><span><b>{a.label}</b><small>{a.hint}</small></span></a>
              ))}
            </div>
          </section>
        )}

        {/* ---- MAP centre (owner §7 — dominant area) -------------------------------------------------- */}
        {canMap && <section className="tz-dash-centre" aria-label="الخريطة">
          <div className="tz-dash-maptool">
            <button type="button" className={'tz-mapbtn' + (mapTool === 'layers' || basemap !== 'street' ? ' is-on' : '')} title="طبقات" aria-label="طبقات"
              aria-expanded={mapTool === 'layers'} data-testid="home-map-layers" onClick={() => setMapTool((t) => (t === 'layers' ? null : 'layers'))}><Icon name="layers" /></button>
            <button type="button" className={'tz-mapbtn' + (mapTool === 'filters' || isNarrowed({ ...mapFilter, view: 'sites' }) ? ' is-on' : '')} title="الفلاتر" aria-label="الفلاتر"
              aria-expanded={mapTool === 'filters'} data-testid="home-map-filters" onClick={() => setMapTool((t) => (t === 'filters' ? null : 'filters'))}><Icon name="filter" /></button>
            <select className="tz-mapselect" aria-label="عرض حسب" value={mapFilter.view} data-testid="home-map-view"
              onChange={(e) => setMapFilter((f) => ({ ...f, view: e.target.value as HomeMapView }))}>
              {(Object.keys(VIEW_LABEL) as HomeMapView[]).filter((v) => seesStationed || v === 'sites').map((v) => <option key={v} value={v}>{VIEW_LABEL[v]}</option>)}
            </select>
            {mapTool === 'layers' && (
              <div className="tz-dash-pop" role="group" aria-label="خلفية الخريطة" data-testid="home-map-layers-pop">
                <b>خلفية الخريطة</b>
                <label className="check-label"><input type="radio" name="home-basemap" checked={usualMap && basemap === 'street'} onChange={() => pickBasemap('street')} /> الشوارع</label>
                <label className="check-label"><input type="radio" name="home-basemap" checked={usualMap && basemap === 'terrain'} onChange={() => pickBasemap('terrain')} /> طبيعة الأرض</label>
              </div>
            )}
            {mapTool === 'filters' && (
              <div className="tz-dash-pop" role="group" aria-label="الفلاتر" data-testid="home-map-filters-pop">
                <b>المواقع المعروضة</b>
                {seesStationed && SITE_KINDS.map((k) => (
                  <label key={k} className="check-label"><input type="checkbox" checked={mapFilter.kinds.has(k)} onChange={() => toggleKind(k)} /> {KIND_LABEL[k]}</label>
                ))}
                <label className="check-label"><input type="checkbox" checked={mapFilter.attentionOnly}
                  onChange={(e) => setMapFilter((f) => ({ ...f, attentionOnly: e.target.checked }))} /> تحتاج انتباه فقط</label>
              </div>
            )}
            {isNarrowed(mapFilter) && (
              <span className="tz-dash-filtertag" data-testid="home-map-narrowed">يُعرض {ar(shownSites.length)} من {ar(app.sites.length)} موقعاً
                {' '}<button type="button" onClick={() => setMapFilter(ALL_SITES)}>إظهار الكل</button></span>
            )}
            {highlight.length > 0 && (
              <span className="tz-dash-filtertag">يُعرض {ar(highlight.length)} موقعاً مرتبطاً <button type="button" onClick={clearHighlight}>مسح</button></span>
            )}
          </div>
          <div className="tz-dash-mapbox">
              {/* a map that fails (its script file, WebGL2) stays inside this box; the dashboard around it keeps working */}
              <MapBoundary>
                <Suspense fallback={<p className="muted" style={{ padding: 16 }}>جارٍ تحميل الخريطة…</p>}>
                  <CommandMap
                    sites={shownSites}
                    current={(current ?? []).filter((c) => shownIds.has(c.siteId))}
                    mode={basemap}
                    highlight={highlight}
                    warning={[...needsAttentionSites]}
                    inReview={reviewSiteIds}
                    selection={selection.kind === 'request' ? { kind: 'none' } : selection}
                    onSelect={onSelect}
                    onMap={(m) => { mapRef.current = m; }}
                  />
                </Suspense>
              </MapBoundary>
          </div>
          <RowGrip id="home-map" of="before" />
          <footer className="tz-dash-legend">
            <b>مفتاح الخريطة</b>
            <span><i className="tz-swatch" style={{ background: 'var(--home-accent)' }} /> موقع</span>
            <span><i className="tz-swatch tz-swatch-cluster" /> تجمع مواقع (عدد)</span>
            <span><i className="tz-swatch" style={{ background: '#d97706' }} /> يحتاج انتباه</span>
            <span><i className="tz-swatch tz-swatch-selected" /> الموقع المحدد</span>
          </footer>
        </section>}

        {/* ---- RIGHT: contextual — summary, site, cluster or request --------------------------------- */}
        {(canMap || selection.kind !== 'none') && <aside className="tz-dash-side tz-dash-details" aria-label="تفاصيل" data-selection={selection.kind}>
          <ContextualPanel
            selection={selection}
            siteById={siteById}
            requests={requests ?? []}
            current={current ?? []}
            stationedUnits={stationedUnits.size}
            review={countOf(REVIEW)}
            temporary={temporary.length}
            role={role}
            seesStationed={seesStationed}
            actions={actions}
            onExpandCluster={expandCluster}
            onClear={clearHighlight}
            onFilter={pickAttention}
            activeHighlight={highlight}
            permanentSiteIds={permanentSiteIds}
            temporarySiteIds={temporarySiteIds}
            reviewSiteIds={reviewSiteIds}
            onShowOnMap={showSiteOnMap}
          />
        </aside>}
      </div>
    </div>
  );
}

function DashHeader({ app, role }: { app: ReturnType<typeof useApp>; role: string }) {
  return (
    <header className="tz-dash-hero" aria-label="منصة تمركز">
      <div className="tz-dash-hero-bg" aria-hidden />
      <div className="tz-dash-hero-title">
        <BrandMark size={60} />
        <div>
          <h1>منصة إدارة التمركز والمواقع والاعتمادات</h1>
          <p>{ranked({ name: app.me.displayName, rank: app.me.who?.rank })} · <b data-testid="dashboard-role">{role}</b>{app.me.primaryOrg ? ' · ' + app.me.primaryOrg.name : ''}</p>
        </div>
      </div>
    </header>
  );
}

type DashSel = Selection | { kind: 'request'; requestId: string };

/** The right panel that answers «what is it» and «what may I do about it» (owner §17–§21). */
function ContextualPanel({ selection, siteById, requests, current, stationedUnits, review, temporary, role, seesStationed, actions, onExpandCluster, onClear, onFilter, activeHighlight, permanentSiteIds, temporarySiteIds, reviewSiteIds, onShowOnMap }: {
  selection: DashSel;
  siteById: Map<string, Site>;
  requests: RestationingListItem[];
  current: StationingRecord[];
  stationedUnits: number;
  review: number;
  temporary: number;
  role: ReturnType<typeof useRoleData>;
  /** Without it the numbers of stationed units are not shown: the server tells this person none. */
  seesStationed: boolean;
  actions: HomeAction[];
  onExpandCluster: () => void;
  onClear: () => void;
  onFilter: (ids: string[]) => void;
  activeHighlight: readonly string[];
  permanentSiteIds: string[];
  temporarySiteIds: string[];
  reviewSiteIds: string[];
  onShowOnMap: (siteId: string) => void;
}) {
  const filterActive = (ids: string[]) => ids.length > 0 && ids.length === activeHighlight.length && ids.every((x) => activeHighlight.includes(x));
  if (selection.kind === 'site') {
    const s = siteById.get(selection.siteId);
    if (!s) return null;
    const stations = current.filter((c) => c.siteId === s.id);
    const temp = stations.filter((c) => c.kind === 'TEMPORARY');
    const permanent = stations.length - temp.length;
    // the requests in review of the units that stand on this site now — never the count of every site (1 Jan 2027)
    const here = new Set(stations.map((c) => c.orgId));
    const inReview = requests.filter((r) => REVIEW.includes(r.state) && here.has(r.requestingUnit.id)).length;
    return (
      <>
        <h3 className="tz-dash-side-head"><Icon name="pin" /> تفاصيل الموقع <button className="tz-link" type="button" onClick={onClear}>✕</button></h3>
        <div className="tz-dash-card tz-site" data-testid="site-detail">
          <div className="tz-site-cover" aria-hidden><Icon name="building" /></div>
          <div className="tz-site-head">
            <b>{s.name}</b>
            <small className="muted">{s.responsibleOrg?.name ?? '—'}</small>
            {seesStationed && <span className={'pill ' + (stations.length > 0 ? 'green' : '')}>{stations.length > 0 ? 'متمركز حالياً' : 'بدون تمركز'}</span>}
          </div>
          {/* Owner, 21 Nov 2026: every chip on the site card is a map action — عدد المواقع zooms to this site, الوحدات
             المتمركزة filters the map to the sites that currently host units (permanent ∪ temporary), and طلبات قيد الاعتماد
             filters to the global in-review sites with their dotted ring. The chips mirror the «ملخص الحالة» rows below. */}
          <div className="tz-site-chips">
            <button type="button" className="tz-site-chip" data-testid="site-chip-sites" onClick={() => onShowOnMap(s.id)} title="تركيز الخريطة على هذا الموقع">
              <b>1</b><small>عدد المواقع</small>
            </button>
            {/* who may not see the stationed units reads no count of them: a zero would be untrue (owner, 16 Dec 2026) */}
            {seesStationed && (() => {
              const stationedSiteIds = [...new Set([...permanentSiteIds, ...temporarySiteIds])];
              return (
                <button type="button" className={'tz-site-chip' + (filterActive(stationedSiteIds) ? ' is-active' : '')} data-testid="site-chip-units" onClick={() => onFilter(stationedSiteIds)} disabled={stationedSiteIds.length === 0} title="تصفية الخريطة على المواقع المتمركزة">
                  <b>{ar(stations.length)}</b><small>الوحدات المتمركزة</small>
                </button>
              );
            })()}
            {seesStationed && <button type="button" className={'tz-site-chip' + (filterActive(reviewSiteIds) ? ' is-active' : '')} data-testid="site-chip-review" onClick={() => onFilter(reviewSiteIds)} disabled={reviewSiteIds.length === 0} title={reviewSiteIds.length > 0 ? 'تصفية الخريطة على مواقع الطلبات قيد الاعتماد' : 'لا توجد طلبات قيد الاعتماد'}>
              <b>{ar(inReview)}</b><small>طلبات قيد الاعتماد</small>
            </button>}
          </div>
          {/* Owner, 21 Nov 2026: the per-site «ملخص الحالة» rows are now filter buttons too — a click narrows the map to the
             sites behind that status (not just this site), the same way as the no-selection summary. The current site stays
             highlighted while the filter is on so the person keeps their bearings. */}
          {seesStationed && <section><h4>ملخص الحالة</h4>
            <ul className="tz-site-rows">
              <li>
                <button type="button" className={'tz-summary-row' + (filterActive(permanentSiteIds) ? ' is-active' : '')} data-testid="site-summary-permanent" onClick={() => onFilter(permanentSiteIds)} disabled={permanentSiteIds.length === 0} title="تصفية الخريطة على مواقع التمركز الدائم">
                  <span>وحدات بتمركز دائم</span><span className="pill">{ar(permanent)}</span>
                </button>
              </li>
              <li>
                <button type="button" className={'tz-summary-row' + (filterActive(temporarySiteIds) ? ' is-active' : '')} data-testid="site-summary-temporary" onClick={() => onFilter(temporarySiteIds)} disabled={temporarySiteIds.length === 0} title="تصفية الخريطة على مواقع التمركز المؤقت">
                  <span>وحدات بتمركز مؤقت</span><span className="pill">{ar(temp.length)}</span>
                </button>
              </li>
              <li>
                {reviewSiteIds.length > 0 ? (
                  <button type="button" className={'tz-summary-row' + (filterActive(reviewSiteIds) ? ' is-active' : '')} data-testid="site-summary-review" onClick={() => onFilter(reviewSiteIds)} title="تصفية الخريطة على مواقع الطلبات قيد الاعتماد (علامتها خط منقّط)">
                    <span><i className="tz-dotted-dot" aria-hidden="true" /> طلبات إعادة تمركز نشطة</span>
                    <span className="pill">{ar(inReview)}</span>
                  </button>
                ) : (
                  <span className="tz-summary-row is-plain"><span>طلبات إعادة تمركز نشطة</span><span className="pill">لا توجد</span></span>
                )}
              </li>
              {activeHighlight.length > 0 && <li><button type="button" className="tz-summary-clear" onClick={onClear}>إلغاء التصفية على الخريطة</button></li>}
            </ul>
          </section>}
          <section><h4>إجراءات سريعة</h4>
            <div className="tz-site-actions">
              <button type="button" className="button primary" data-testid="site-show-on-map" onClick={() => onShowOnMap(s.id)}>عرض الموقع على الخريطة</button>
              <a className="button" href={'#stationing/site/' + s.id} onClick={() => rememberReturn('#home')}>فتح صفحة الموقع</a>
              {role.isRequester && <a className="button" href={'#restationing/new?purpose=RESTATIONING&site=' + s.id} onClick={() => rememberReturn('#home')}>إنشاء طلب إعادة تمركز</a>}
            </div>
          </section>
        </div>
      </>
    );
  }
  if (selection.kind === 'cluster') {
    // Everything inside this cluster: a count summary, then «تكبير وعرض المواقع».
    return (
      <>
        <h3 className="tz-dash-side-head"><Icon name="layers" /> ملخص التجمع <button className="tz-link" type="button" onClick={onClear}>✕</button></h3>
        <div className="tz-dash-card tz-site" data-testid="cluster-detail">
          <div className="tz-site-head">
            <b>مجموعة مواقع</b>
            <small className="muted">المواقع مجمَّعة على مستوى التكبير الحالي</small>
          </div>
          <div className="tz-site-chips">
            <span><b>{ar(selection.count)}</b><small>موقعاً</small></span>
          </div>
          <section><h4>إجراءات سريعة</h4>
            <div className="tz-site-actions">
              <button type="button" className="button primary" onClick={onExpandCluster} data-testid="cluster-expand">تكبير وعرض المواقع</button>
            </div>
          </section>
          <p className="muted" style={{ fontSize: 12 }}>التكبير يوزع المواقع إلى علامات فردية؛ لا تُعرض كل الأسماء إلا على مستوى قريب.</p>
        </div>
      </>
    );
  }
  if (selection.kind === 'request') {
    const r = requests.find((x) => x.id === selection.requestId);
    if (!r) return null;
    return (
      <>
        <h3 className="tz-dash-side-head"><Icon name="file" /> تفاصيل الطلب <button className="tz-link" type="button" onClick={onClear}>✕</button></h3>
        <div className="tz-dash-card tz-site" data-testid="request-detail">
          <div className="tz-site-head">
            <b>{r.number}</b>
            <small className="muted">{r.requestingUnit.name}</small>
            <StatePill state={r.state} />
          </div>
          <section><h4>المسار</h4>
            <ul className="tz-site-rows">
              <li><span>الوحدة الطالبة</span><span>{r.requestingUnit.name}</span></li>
              <li><span>النوع</span><span>{r.kind === 'TEMPORARY' ? 'مؤقت' : r.kind === 'EXTENSION' ? 'تمديد' : 'دائم'}</span></li>
              {r.currentStage && <li><span>المرحلة</span><span>{r.currentStage}</span></li>}
            </ul>
          </section>
          <section><h4>إجراءات سريعة</h4>
            <div className="tz-site-actions">
              <a className="button primary" href={'#restationing/' + r.id}>فتح الطلب</a>
            </div>
          </section>
        </div>
      </>
    );
  }
  // No selection — a summary of the current situation (owner §21).
  return (
    <>
      <h3 className="tz-dash-side-head"><Icon name="target" /> ملخص الوضع الحالي</h3>
      <div className="tz-dash-card tz-site">
        {/* the counts stand in the strip above; here is what one may start, then what narrows the map (28 Dec 2026) */}
        <section><h4>إجراءات سريعة</h4>
          <div className="tz-site-actions">
            {actions.slice(0, 5).map((a, i) => <a key={a.id} className={'button' + (i === 0 ? ' primary' : '')} href={a.href} data-action={a.id}>{a.label}</a>)}
          </div>
        </section>
        <section><h4>التمركز على الخريطة</h4>
          <ul className="tz-site-rows">
            {seesStationed && <li>
              <button type="button" className={'tz-summary-row' + (filterActive(permanentSiteIds) ? ' is-active' : '')} data-testid="summary-permanent" onClick={() => onFilter(permanentSiteIds)} disabled={permanentSiteIds.length === 0} title="تصفية الخريطة على مواقع التمركز الدائم">
                <span>وحدات بتمركز دائم</span><span className="pill">{ar(Math.max(stationedUnits - temporary, 0))}</span>
              </button>
            </li>}
            {seesStationed && <li>
              <button type="button" className={'tz-summary-row' + (filterActive(temporarySiteIds) ? ' is-active' : '')} data-testid="summary-temporary" onClick={() => onFilter(temporarySiteIds)} disabled={temporarySiteIds.length === 0} title="تصفية الخريطة على مواقع التمركز المؤقت">
                <span>وحدات بتمركز مؤقت</span><span className="pill">{ar(temporary)}</span>
              </button>
            </li>}
            <li>
              {review > 0 && reviewSiteIds.length > 0 ? (
                <button type="button" className={'tz-summary-row' + (filterActive(reviewSiteIds) ? ' is-active' : '')} data-testid="summary-review" onClick={() => onFilter(reviewSiteIds)} title="تصفية الخريطة على مواقع الطلبات قيد الاعتماد (علامتها خط منقّط)">
                  <span><i className="tz-dotted-dot" aria-hidden="true" /> طلبات قيد الاعتماد</span><span className="pill">{ar(review)}</span>
                </button>
              ) : review > 0 ? (
                <a className="tz-summary-row" data-testid="summary-review" href="#allRequests" title="فتح الطلبات قيد الاعتماد">
                  <span>طلبات قيد الاعتماد</span><span className="pill">{ar(review)}</span>
                </a>
              ) : (
                <span className="tz-summary-row is-plain"><span>طلبات قيد الاعتماد</span><span className="pill">لا توجد</span></span>
              )}
            </li>
            {activeHighlight.length > 0 && <li><button type="button" className="tz-summary-clear" onClick={onClear}>إلغاء التصفية على الخريطة</button></li>}
          </ul>
        </section>
      </div>
    </>
  );
}

export default HomePage;
