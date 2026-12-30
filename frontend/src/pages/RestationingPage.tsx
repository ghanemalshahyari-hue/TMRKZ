import { personFacts, ranked } from '../lib/people';
import { startName } from '../lib/requestMap';
import { PURPOSE_TITLE, isCreatablePurpose, isPurpose, type Purpose } from '../lib/requestPurpose';
import { PartReviewPanel, ReturnedParts } from '../components/workspace/PartReviewPanel';
import { flatSource } from '../components/tree/tree';
import { UnitTree } from '../components/tree/UnitTree';
import { DeploymentAreasRequest } from './DeploymentAreasRequest';
import { StationingShell, type ShellMode } from '../components/workspace/StationingShell';
import { popReturn } from '../lib/returnContext';
import { ApprovalStamps } from '../components/workspace/ApprovalStamps';
import type { RestationingUnit } from '../api/types';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { askReason } from '../components/ask';
import { api } from '../api/client';
import type { RequestListItem, RestationingChecks, RestationingListItem, RestationingRequest } from '../api/types';
import { Icon } from '../components/ui';
import type { BasemapMode } from '../components/map/maplibre/offlineStyle';
import { ApprovalRouteStrip } from '../components/workspace/ApprovalRouteStrip';
import { ApproverEditDialog } from '../components/workspace/ApproverEditDialog';
import { DeploymentCheckCard } from '../components/workspace/DeploymentCheckCard';
import { MapFrame, MapLegend } from '../components/workspace/MapFrame';
import { OperationalWorkspace } from '../components/workspace/OperationalWorkspace';
import { EmptyCentre } from '../components/workspace/EmptyCentre';
import { FacilityDetails, useFacility } from '../components/workspace/FacilityDetails';
import { RequestMap } from '../components/workspace/RequestMap';
import { RequestDocument } from '../components/RequestDocument';
import { Dialog, DialogHead } from '../components/ui';
import { BoardFigures, No, RequestsRail, useBoard } from '../components/workspace/RequestsRail';
import { RS_STATE, StatePill } from '../components/workspace/StatePill';
import { useApp } from '../lib/app';
import { since } from '../lib/ago';
import { fullDate, fullTime } from '../lib/dates';
import { ACTION_LABEL, fromFacility, fromStationing, type BoardItem } from '../lib/requestsBoard';
import { formatArea } from '../lib/footprint';
import { LandInside } from '../components/map/LandInside';
import { restriction } from '../lib/navigation';
import { parseRestationingHash } from '../lib/restationingRoute';
import { partsOf, siteArea } from '../lib/siteGeometry';
import { HIERARCHY_CHANGED } from '../lib/stationingV3';
import { decidesExcess, excessLines } from '../lib/workspace';
import { isFlowPurpose } from '../lib/deploymentAreasFlow';
import { PurgeRequest } from '../components/PurgeRequest';
import { RestationingEditor } from './RestationingEditor';
import { mayLeave } from '../lib/unsaved';
import { recovered } from '../lib/autosave';
import './restationing.css';
import './requestsBoard.css';

export { RS_STATE, StatePill, RequestMap };

/** The lifecycle actions (ADR-034) with the owner's wording. */
const ACTION_KIND: Record<string, string> = {
  PRE_ACTIVATION_CANCELLATION: 'إلغاء قبل التفعيل',
  BEFORE_START_CANCELLATION: 'إلغاء التمركز المؤقت قبل بدء نفاذه',
  EARLY_RETURN: 'عودة مبكرة',
};
const ACTION_STATE: Record<string, string> = {
  REQUESTED: 'بانتظار القرار',
  APPROVED: 'قُبل',
  REJECTED: 'رُفض',
  NO_LONGER_ACTIONABLE: 'لم يعد قابلاً للقرار',
  SUPERSEDED: 'تجاوزه انتهاء المؤقت',
};

/** The proposed site as an approver reads it: type, part count, area and, once submitted, the submission holding it. */
function proposedSite(r: RestationingRequest): string {
  const g = r.content.site?.geometry;
  if (!g) return '—';
  const parts = partsOf(g);
  const held = r.state !== 'DRAFT' && r.state !== 'RETURNED_FOR_CHANGES' ? r.revisions.at(-1)?.n : undefined;
  return [g.type === 'MultiPolygon' ? 'مضلع متعدد' : 'مضلع', parts.length === 1 ? 'جزء واحد' : `${parts.length} أجزاء`,
    formatArea(siteArea(parts)), ...(held ? [`الإرسال #${held}`] : [])].join(' · ');
}

/** What an areas request asks for: both, or the one the unit has not. */
const areasAsked = (c: { primary?: unknown; alternative?: unknown }) =>
  c.primary && c.alternative ? 'منطقتا الانتشار فقط' : c.primary ? 'منطقة الانتشار الرئيسية فقط' : c.alternative ? 'منطقة الانتشار الفرعية فقط' : 'منطقتا الانتشار فقط';

const route = () => parseRestationingHash(location.hash);
const idFromHash = () => {
  const r = route();
  return r.kind === 'request' ? r.id : null;
};
/**
 * #restationing/new?site=<siteId> or ?unit=<orgId>: a new request opened from a site (the Sites page) or a unit. An address
 * naming initial stationing opens a re-stationing instead: that request is no longer made (ADR-078).
 */
const newFromHash = (): { id: null; unit: string | null; site: string | null; purpose: Purpose | null } | null => {
  const r = route();
  return r.kind === 'new' ? { id: null, unit: r.unit, site: r.site, purpose: isCreatablePurpose(r.purpose) ? r.purpose : null } : null;
};

/** On a phone the list is the page: a request is opened, never previewed beside it. */
const narrow = () => window.matchMedia('(max-width: 760px)').matches;

/**
 * «متابعة الطلبات» (owner, 28 Dec 2026; ADR-139): the requests gathered in one list — stationing, facilities and bookings — in
 * four tabs with a precise search; the chosen one on the map with its details beside it, numbered; one button for what this
 * person does with it. Units and the operational posture have their own screens. The request editors open in the same shell.
 * Every action and check is the server's; nothing here grants or decides anything.
 */
export function RestationingPage() {
  const app = useApp();
  const [items, setItems] = useState<RestationingListItem[] | null>(null);
  const [selected, setSelected] = useState<string | null>(idFromHash);
  const [editing, setEditing] = useState<{ id: string | null; unit?: string | null; site?: string | null; purpose?: Purpose | null; part?: string | null } | null>(newFromHash);
  const [again, setAgain] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [tick, setTick] = useState(0);
  const [historyOpen, setHistoryOpen] = useState(false);
  // the request shown beside the list before it is opened: the one pressed, or the first of the tab
  const [preview, setPreview] = useState<string | null>(null);
  const [facilities, setFacilities] = useState<{ items: RequestListItem[]; total: number; toDecide: Set<string> } | null>(null);
  const [shownDoc, setShownDoc] = useState<BoardItem | null>(null);
  const [wide, setWide] = useState(() => !narrow());
  const reload = useCallback(() => setTick((t) => t + 1), []);

  useEffect(() => {
    api
      .restationingRequests()
      .then((l) => {
        setItems(l);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
  }, [tick, app.revision]);

  // the facility and booking requests are gathered here too, for whoever may read them; their own page keeps the older ones
  const readsFacilities = !restriction('requests', app.can, app.summaryOnly);
  const decidesFacilities = app.can('REVIEW');
  useEffect(() => {
    if (!readsFacilities) return setFacilities({ items: [], total: 0, toDecide: new Set() });
    Promise.all([api.requests({ size: 100, sort: 'updated', dir: 'desc' }), decidesFacilities ? api.tasks().catch(() => []) : Promise.resolve([])])
      .then(([p, tasks]) => setFacilities({ items: p.items, total: p.total, toDecide: new Set(tasks.map((t) => t.requestId)) }))
      // the stationing requests are still shown when these cannot be read
      .catch((e: Error) => (setFacilities({ items: [], total: 0, toDecide: new Set() }), setError(e.message)));
  }, [tick, app.revision, readsFacilities, decidesFacilities]);
  useEffect(() => {
    const m = window.matchMedia('(max-width: 760px)');
    const on = () => setWide(!m.matches);
    m.addEventListener('change', on);
    return () => m.removeEventListener('change', on);
  }, []);
  const mayEdit = app.can('EDIT');
  const mayCreate = app.can('CREATE');
  const gathered = useMemo(() => (!items || !facilities ? null
    : [...items.map(fromStationing), ...facilities.items.map((r) => fromFacility(r, facilities.toDecide, { edit: mayEdit, create: mayCreate }))]),
  [items, facilities, mayEdit, mayCreate]);
  const board = useBoard(gathered);

  // the address carries the open request: a link, the search or the back button opens it here
  useEffect(() => {
    const onHash = () => {
      const id = idFromHash();
      // a link, a notification or the back button naming a request opens it in the read-only workspace, leaving any editor
      if (id) {
        setSelected(id);
        setEditing(null);
      }
      const fresh = newFromHash();
      if (fresh) setEditing(fresh);
      // back to the list (the browser's back button, the menu)
      // — an editor left open there hid the list although the menu said «متابعة الطلبات» (28 Dec 2026)
      if (!id && !fresh) {
        setSelected(null);
        setEditing(null);
        // what others decided meanwhile is on it
        reload();
      }
    };
    // «طلب مناطق انتشار» pressed again while such a request is open: another one starts, and what was filled stays a draft (ADR-141)
    const onSame = (e: MouseEvent) => {
      const href = (e.target as Element | null)?.closest?.('a[href]')?.getAttribute('href');
      if (!href || href !== location.hash) return;
      if (newFromHash()) setAgain((n) => n + 1);
      // «متابعة الطلبات» pressed while a request opened from the list is on the screen: back to the list
      else if (!idFromHash()) {
        setSelected(null);
        setEditing(null);
        reload();
      }
    };
    window.addEventListener('hashchange', onHash);
    document.addEventListener('click', onSame);
    return () => {
      window.removeEventListener('hashchange', onHash);
      document.removeEventListener('click', onSame);
    };
  }, [reload]);
  const select = (id: string) => {
    setSelected(id);
    setEditing(null);
    setHistoryOpen(false);
    // opened from the list: the browser's back button returns to it
    if (selected || editing) history.replaceState(null, '', '#restationing/' + id);
    else history.pushState(null, '', '#restationing/' + id);
  };
  const toList = () => {
    setSelected(null);
    history.replaceState(null, '', '#restationing');
  };
  /** A deleted request leaves the list at once: nothing asks the server for it again. */
  const gone = (id: string | null) => {
    setItems((l) => l?.filter((x) => x.id !== id) ?? null);
    setPreview(null);
    setEditing(null);
    toList();
    reload();
  };

  // «طلب إعادة التمركز ومناطق الانتشار» and «طلب اعتماد موقع»: initial stationing is set up in «تهيئة المواقع» (ADR-078)
  const canCreate = (['CREATE_RESTATIONING', 'REQUEST_SITE_REGISTRATION'] as const).some((p) => app.can(p));
  // the one map-first editor (owner brief §4–§5; release closure, 20 Nov 2026): a new «طلب مناطق انتشار» or «طلب إعادة تمركز»,
  // one opened from a site (the site preselected), and every saved draft or returned request of those two purposes.
  // Only a legacy purpose (a site registration, an initial stationing made before ADR-078) still opens the old editor.
  const closeEditor = (id?: string | null) => {
    setEditing(null);
    if (id) {
      select(id);
      popReturn(); // the stored referrer is discarded when we stay on a saved request
    } else if (route().kind === 'new') {
      // Owner UX §9: cancelling a new request returns to the origin (Sites, Units, Requests), not generic restationing.
      const back = popReturn('');
      if (back) {
        location.hash = back.startsWith('#') ? back.slice(1) : back;
        return;
      }
      history.replaceState(null, '', '#restationing');
    }
    reload();
  };
  // a link or a saved address to a new request this person may not make: said at once, never an editor with no unit to choose
  if (editing && !editing.id && !(editing.purpose === 'SITE_REGISTRATION' ? app.can('REQUEST_SITE_REGISTRATION') : editing.purpose ? app.can('CREATE_RESTATIONING') : canCreate)) {
    return (
      <StationingShell mode={null} onExit={null}>
        <section className="tz-mapframe tz-empty" data-testid="new-request-refused">
          <p>تقديم هذا الطلب يحتاج صلاحية «مقدم الطلب»، وهي ليست لديك.</p>
          <p className="flex" style={{ gap: 8, justifyContent: 'center' }}>
            {!restriction('requestAccess', app.can, app.summaryOnly) && <a className="button primary" href="#requestAccess">طلب هذه الصلاحية</a>}
            <button type="button" className="button" onClick={() => (setEditing(null), history.replaceState(null, '', '#restationing'))}>متابعة الطلبات</button>
          </p>
        </section>
      </StationingShell>
    );
  }
  if (editing && !editing.id && (editing.purpose === 'DEPLOYMENT_AREAS' || editing.purpose === 'RESTATIONING')) {
    const mode: ShellMode = editing.purpose === 'DEPLOYMENT_AREAS' ? 'deployment' : 'restationing';
    return (
      <StationingShell mode={mode} onExit={() => void mayLeave().then((ok) => ok && closeEditor())}>
        <DeploymentAreasRequest
          key={again + ':' + editing.purpose + ':' + (editing.unit ?? '') + ':' + (editing.site ?? '')}
          purpose={editing.purpose}
          onOpenDraft={(id) => {
            history.replaceState(null, '', '#restationing/' + id);
            setSelected(id);
            setEditing({ id });
          }}
          preselectUnit={editing.unit ?? null}
          preselectSite={editing.site ?? null}
          onClose={() => closeEditor()}
        />
      </StationingShell>
    );
  }
  if (editing && editing.id) {
    return (
      <StationingShell mode="view-or-edit" onExit={() => void mayLeave().then((ok) => ok && closeEditor())}>
        <OpenSavedRequest key={editing.id} id={editing.id} part={editing.part ?? null} historyOpen={historyOpen} setHistoryOpen={setHistoryOpen} onClose={closeEditor} onDeleted={() => (app.toast('حُذفت المسودة'), gone(editing.id!))} />
      </StationingShell>
    );
  }
  if (editing) {
    return (
      // Owner UX §9 (20 Nov 2026): the shell banner states «طلب اعتماد موقع», never «إعادة تمركز».
      <StationingShell mode="legacy" onExit={() => (setEditing(null), history.replaceState(null, '', '#restationing'), reload())}>
        <RestationingEditor
          key={editing.id ?? 'new:' + (editing.purpose ?? '') + ':' + (editing.unit ?? '') + ':' + (editing.site ?? '')}
          requestId={editing.id}
          purpose={editing.purpose ?? null}
          preselectUnit={editing.unit ?? null}
          preselectSite={editing.site ?? null}
          historyOpen={historyOpen}
          setHistoryOpen={setHistoryOpen}
          onClose={(id) => {
            setEditing(null);
            if (id) select(id);
            else if (route().kind === 'new') history.replaceState(null, '', '#restationing');
            reload();
          }}
        />
      </StationingShell>
    );
  }
  return (
    <BoardWorkspace
      board={board}
      opened={selected}
      preview={wide ? preview : null}
      previewFirst={wide}
      error={error}
      revision={tick + app.revision}
      accessHref={!restriction('accessInbox', app.can, app.summaryOnly) ? '#accessInbox' : !restriction('requestAccess', app.can, app.summaryOnly) ? '#requestAccess' : null}
      moreFacilities={facilities && facilities.total > facilities.items.length ? facilities.total : null}
      historyOpen={historyOpen}
      setHistoryOpen={setHistoryOpen}
      onPreview={(i) => (wide ? setPreview(i.key) : i.source === 'stationing' ? select(i.id) : setShownDoc(i))}
      onOpen={select}
      onBack={toList}
      onEdit={(id, part) => (setSelected(id), setEditing({ id, part: part ?? null }))}
      onFacility={(i) => {
        if (i.action === 'edit') app.openWizard({ origin: 'LIST', requestId: i.id });
        else if (i.action === 'decide') (app.setSelectedRequestId(i.id), app.navigate('review'));
        else setShownDoc(i);
      }}
      onChanged={reload}
      onDeleted={() => gone(selected)}
      shownDoc={shownDoc}
      closeDocument={() => setShownDoc(null)}
    />
  );
}

/**
 * A saved request opened for editing (a draft, or one returned for changes): read once to know its purpose, then the map-first
 * editor for a re-stationing or a deployment-areas request — as saved, nothing changed by opening — and the old editor only
 * for a legacy purpose (a site registration, an initial stationing made before ADR-078). Reading it writes nothing.
 */
function OpenSavedRequest({ id, part = null, historyOpen, setHistoryOpen, onClose, onDeleted }: { onDeleted: () => void; id: string; part?: string | null; historyOpen: boolean; setHistoryOpen: (o: boolean) => void; onClose: (id?: string | null) => void }) {
  const [purpose, setPurpose] = useState<string | null | undefined>(undefined);
  const [failed, setFailed] = useState<string | null>(null);
  useEffect(() => {
    recovered().then(() => api.restationingRequest(id)).then((r) => setPurpose(r.purpose ?? 'RESTATIONING'), (e: Error) => setFailed(e.message));
  }, [id]);
  if (failed) return <section className="tz-mapframe tz-empty" data-testid="open-failed"><p>{failed}</p><button type="button" className="button" onClick={() => onClose()}>رجوع</button></section>;
  if (purpose === undefined) return <section className="tz-mapframe tz-empty"><p>جارٍ فتح الطلب…</p></section>;
  if (isFlowPurpose(purpose)) {
    return <DeploymentAreasRequest purpose={purpose} requestId={id} openPart={part} onClose={() => onClose(id)} onDeleted={onDeleted} />;
  }
  return <RestationingEditor requestId={id} purpose={isPurpose(purpose) ? purpose : null} preselectUnit={null} preselectSite={null} historyOpen={historyOpen} setHistoryOpen={setHistoryOpen} onClose={(x) => onClose(x)} />;
}

/** «تحديد وحدات العلم»: after final approval, a holder chooses the units informed. Not a vote, and no lasting right (ADR-045). */
function FyiDistribution({ r, busy, act }: { r: RestationingRequest; busy: boolean; act: (what: () => Promise<RestationingRequest>, done: string) => void }) {
  const [options, setOptions] = useState<RestationingUnit[] | null>(null);
  const [chosen, setChosen] = useState<string[]>([]);
  const [note, setNote] = useState('');
  // the one units tree of the application (owner, 16 Nov 2026)
  const tree = useMemo(() => flatSource(options ?? []), [options]);
  const ticked = useMemo(() => new Set(chosen), [chosen]);
  return (
    <section className="tz-card" data-testid="fyi-distribution">
      <h4>توزيع للعلم</h4>
      {options == null ? (
        <button className="button primary" onClick={() => api.fyiOptions(r.id).then(setOptions)}>تحديد وحدات العلم</button>
      ) : (
        <>
          <p className="micro tz-muted">ليس تصويتاً: يطّلع أفراد هذه الوحدات على هذا الطلب وحده، ولا تُمنح لهم أي صلاحية دائمة.</p>
          <div style={{ ['--ut-max-height' as string]: '220px' }}>
            <UnitTree source={tree} label="وحدات العلم" searchLabel="بحث عن وحدة علم" search="بحث عن وحدة…" checked={ticked} checkData="fyi-unit"
              onCheck={(o) => setChosen(chosen.includes(o.id) ? chosen.filter((x) => x !== o.id) : [...chosen, o.id])}
              initialOpen={(options ?? []).length <= 80 ? (options ?? []).map((o) => o.id) : []} openSingleRoot />
          </div>
          <label className="field"><span>ملاحظة (اختياري)</span><input aria-label="ملاحظة العلم" value={note} onChange={(e) => setNote(e.target.value)} /></label>
          <button className="button primary" data-testid="fyi-send" disabled={busy} onClick={() => act(() => api.distributeFyi(r.id, chosen, note), chosen.length ? 'أُرسل للعلم' : 'سُجل: لا وحدات للعلم')}>{chosen.length ? 'إرسال للعلم' : 'تأكيد: بلا وحدات'}</button>
        </>
      )}
    </section>
  );
}

type Act = (what: () => Promise<RestationingRequest>, done: string) => void;

/** One stationing request as the server holds it now, its checks, and the one way every action on it runs. */
function useStationingRequest(id: string | null, revision: number, onChanged: () => void) {
  const app = useApp();
  const [r, setR] = useState<RestationingRequest | null>(null);
  const [checks, setChecks] = useState<RestationingChecks | null>(null);
  const [failed, setFailed] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    setR(null);
    setChecks(null);
    setReason('');
    setFailed(null);
    if (!id) return;
    // the answer of a request left behind never replaces the one shown now
    let live = true;
    api.restationingRequest(id).then((x) => live && setR(x)).catch((e: Error) => live && setFailed(e.message));
    api.restationingChecks(id).then((x) => live && setChecks(x)).catch(() => live && setChecks(null));
    return () => {
      live = false;
    };
  }, [id]);
  // something changed elsewhere (another request, a refresh): read again in place, without clearing what is on the screen
  useEffect(() => {
    if (!id) return;
    let live = true;
    api.restationingRequest(id).then((x) => live && setR(x)).catch(() => undefined);
    return () => {
      live = false;
    };
  }, [revision]); // eslint-disable-line react-hooks/exhaustive-deps
  const edited = (x: RestationingRequest) => {
    setR(x);
    api.restationingChecks(x.id).then(setChecks).catch(() => undefined);
    onChanged();
  };
  const act: Act = async (what, done) => {
    setBusy(true);
    try {
      edited(await what());
      setReason('');
      app.toast(done);
      app.recount();
    } catch (e) {
      app.toast((e as Error).message);
      // refused because the request moved on elsewhere: show it as it is now, never the buttons of an older one
      if (id && r) {
        const now = await api.restationingRequest(id).catch(() => null);
        if (now && now.version !== r.version) edited(now);
      }
    } finally {
      setBusy(false);
    }
  };
  return { r: r && r.id === id ? r : null, checks, failed, reason, setReason, busy, act, edited };
}

const requestTitle = (r: RestationingRequest) =>
  `${isPurpose(r.purpose) && r.purpose !== 'RESTATIONING' ? PURPOSE_TITLE[r.purpose] : r.requestKind === 'EXTENSION' ? 'تمديد' : r.content.kind === 'TEMPORARY' ? 'إعادة تمركز مؤقتة' : 'إعادة تمركز دائمة'} — ${r.requestingUnit.name}`;

/** The list, the chosen request on the map, and its details: the same three places before and after opening a request. */
function BoardWorkspace({ board, opened, preview, previewFirst, error, revision, accessHref, moreFacilities, historyOpen, setHistoryOpen, onPreview, onOpen, onBack, onEdit, onFacility, onChanged, onDeleted, shownDoc, closeDocument }: {
  board: ReturnType<typeof useBoard>;
  opened: string | null;
  preview: string | null;
  previewFirst: boolean;
  error: string | null;
  revision: number;
  accessHref: string | null;
  moreFacilities: number | null;
  historyOpen: boolean;
  setHistoryOpen: (o: boolean) => void;
  onPreview: (i: BoardItem) => void;
  onOpen: (id: string) => void;
  onBack: () => void;
  onEdit: (id: string, part?: string) => void;
  onFacility: (i: BoardItem) => void;
  onChanged: () => void;
  onDeleted: () => void;
  shownDoc: BoardItem | null;
  closeDocument: () => void;
}) {
  const app = useApp();
  const [mode, setMode] = useState<BasemapMode>('street');
  const [refit, setRefit] = useState(0);
  const item = opened ? board.items?.find((i) => i.key === 's:' + opened) ?? null
    : board.shown.find((i) => i.key === preview) ?? (previewFirst ? board.shown[0] ?? null : null);
  const stationingId = opened ?? (item?.source === 'stationing' ? item.id : null);
  const facilityId = !opened && item?.source === 'facility' ? item.id : null;
  const q = useStationingRequest(stationingId, revision, onChanged);
  const f = useFacility(facilityId, revision);
  const doc = useFacility(shownDoc?.id ?? null, revision);
  const { r, checks } = q;

  const act = (i: BoardItem) => (i.source === 'facility' ? onFacility(i) : i.action === 'edit' ? onEdit(i.id) : onOpen(i.id));
  // «تعديل وإعادة الإرسال»: a new draft with the same content, opened at once in the editor; the rejected one stays as it is
  const resend = async (id: string) => {
    try {
      const made = await api.resendRestationing(id);
      app.toast(made.state === 'DRAFT' ? 'فُتحت نسخة جديدة «' + made.number + '» — عدّلها ثم أرسلها' : 'أُعيد هذا الطلب من قبل بالرقم «' + made.number + '»، وهذا هو');
      onChanged();
      if (made.state === 'DRAFT') onEdit(made.id);
      else onOpen(made.id);
    } catch (e) {
      app.toast((e as Error).message);
    }
  };

  const wait = (text: string) => <aside className="tz-context"><div className="tz-context-body"><div className="tz-card tz-muted">{text}</div></div></aside>;
  const context = !item && !opened ? wait(board.items ? 'اختر طلباً من القائمة لتظهر تفاصيله هنا.' : 'جارٍ التحميل…')
    : facilityId && item ? <FacilityDetails item={item} detail={f.detail} error={f.error} onAct={() => onFacility(item)} onResend={() => app.openWizard({ origin: 'LIST', copyFrom: item.id })} />
    : !r ? wait(q.failed ?? 'جارٍ تحميل الطلب…')
    : (
      <aside className="tz-context" aria-label="تفاصيل الطلب">
        <div className="tz-context-body rb-panel">
          <RequestPanel key={r.id} r={r} item={item} opened={!!opened} checks={checks} busy={q.busy} act={q.act} reason={q.reason} setReason={q.setReason}
            onAct={() => item && act(item)} onEdit={(part) => onEdit(r.id, part)} onResend={() => resend(r.id)} onOpen={(x) => (onOpen(x), onChanged())} onDeleted={onDeleted} onEdited={q.edited} />
        </div>
      </aside>
    );
  const centre = !item && !opened ? <EmptyCentre title={board.items ? 'لا يوجد طلب لعرضه' : 'جارٍ تحميل الطلبات…'} hint="يظهر هنا موقع الطلب ومناطقه على الخريطة." />
    : facilityId && item ? (
      <MapFrame title={<><No n={3} /><b className="tz-reqno">{item.number}</b><span className="tz-reqtitle">{item.typeLabel} — {item.unit.name}</span></>} mode={mode} setMode={setMode} onFit={() => setRefit((k) => k + 1)}>
        <RequestMap key={facilityId + ':' + f.sites.length} request={f.onMap} checks={null} mode={mode} fitKey={refit} whole />
      </MapFrame>
    ) : !r ? <section className="tz-mapframe tz-empty"><p>{q.failed ?? 'جارٍ تحميل الطلب…'}</p></section>
    : (
      <MapFrame
        title={<><No n={3} /><b className="tz-reqno">{r.number}</b><span className="tz-reqtitle">{requestTitle(r)}</span></>}
        badge={<StatePill state={r.state} />}
        mode={mode}
        setMode={setMode}
        onFit={() => setRefit((k) => k + 1)}
        legend={<MapLegend />}
        strip={<ApprovalRouteStrip request={r} checks={checks} open={historyOpen} setOpen={setHistoryOpen} no={4} />}
      >
        <RequestMap request={r} checks={checks} mode={mode} fitKey={refit} whole />
      </MapFrame>
    );
  return (
    <StationingShell mode={null} onExit={opened ? onBack : null} exitLabel="رجوع إلى الطلبات">
      <div className={'rb-page' + (opened ? ' is-open' : '')} data-testid={opened ? 'request-open' : 'requests-page'}>
        <OperationalWorkspace
          listRail
          swapSides
          railLabel="الطلبات"
          contextLabel="التفاصيل"
          sheetKey={opened ?? ''}
          rail={<RequestsRail board={board} chosen={opened ? 's:' + opened : item?.key ?? null} error={error} accessHref={accessHref} moreFacilities={moreFacilities}
            onSelect={(i) => (opened ? (i.source === 'stationing' ? onOpen(i.id) : (onBack(), onPreview(i))) : onPreview(i))} onAct={act} />}
          context={context}
          centre={centre}
        />
        {!opened && <BoardFigures board={board} />}
      </div>
      <Dialog open={!!shownDoc} onClose={closeDocument} className="detail-dialog">
        {shownDoc && (
          <>
            <DialogHead title="تفاصيل الطلب" onClose={closeDocument} />
            <div className="dialog-content">
              {doc.detail ? <RequestDocument request={doc.detail} actions={doc.detail.status === 'APPROVED' || doc.detail.actions.canEditDraft} onChanged={onChanged} /> : <p className="tz-muted">{doc.error ?? 'جارٍ تحميل الطلب…'}</p>}
            </div>
          </>
        )}
      </Dialog>
    </StationingShell>
  );
}

/** The request's details in the context panel: summary and facts, the server's actions, the checks and the lifecycle. */
function RequestPanel({ r, item, opened, checks, busy, act, reason, setReason, onAct, onEdit, onResend, onOpen, onEdited, onDeleted }: {
  r: RestationingRequest;
  item: BoardItem | null;
  /** False while the request is only shown beside the list: its details, and the one button that opens it. */
  opened: boolean;
  checks: RestationingChecks | null;
  busy: boolean;
  act: (what: () => Promise<RestationingRequest>, done: string) => void;
  reason: string;
  setReason: (s: string) => void;
  onAct: () => void;
  onEdit: (part?: string) => void;
  onResend: () => void;
  onOpen: (id: string) => void;
  onEdited: (r: RestationingRequest) => void;
  onDeleted: () => void;
}) {
  const app = useApp();
  const c = r.content;
  const [editPart, setEditPart] = useState<'primary' | 'alternative' | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [dropping, setDropping] = useState(false);
  const resubmit = r.state === 'RETURNED_FOR_CHANGES' || r.state === 'PAUSED_HIERARCHY_CHANGED';
  const excess = excessLines(r);
  return (
    <>
      {/* the numbers follow the request in order (owner, 28 Dec 2026): 1 details, 2 what is asked of this person, 3 the map, 4 the route */}
      <section className="tz-card rs-summary">
        <h3 className="rb-h"><No n={1} /> تفاصيل الطلب</h3>
        <p className="tz-reason">{c.reason}</p>
        {item?.waiting && item.tab !== 'done' && item.tab !== 'draft' && (
          <p className="rb-now" data-testid="request-now">الآن <b>{item.waiting}</b> · {since(item.since)}{item.stage && ` · المرحلة ${item.stage.no} من ${item.stage.count}`}</p>
        )}
        {r.state === 'REJECTED' && (
          <div className="rs-banner red" data-testid="request-rejected">
            <b>رُفض الطلب{r.rejected?.by ? ` — رفضه ${r.rejected.by}` : ''}</b>{r.rejected?.stage ? ` (${r.rejected.stage})` : ''}{r.rejected?.at ? ` في ${fullTime(r.rejected.at)}` : ''}
            {r.rejected?.reason && <div>السبب: {r.rejected.reason}</div>}
            {r.resentAs && <div>أُعيد إعداده بالرقم <button type="button" className="rb-link" onClick={() => onOpen(r.resentAs!.id)}><bdi className="latin">{r.resentAs.number}</bdi></button></div>}
          </div>
        )}
        {!!r.partsRefused?.length && (
          <div className="rs-banner red" data-testid="parts-refused">
            {r.partsRefused.map((p) => (
              <div key={p.part}><b>رُفضت {p.label}{p.by ? ` — رفضها ${p.by}` : ''}</b>{p.stage ? ` (${p.stage})` : ''}{p.reason && <div>السبب: {p.reason}</div>}</div>
            ))}
            <div>اعتُمد الباقي ونُفّذ.{item?.mine && app.can('CREATE_RESTATIONING') && <> <a className="rb-link" href={`#restationing/new?purpose=DEPLOYMENT_AREAS&unit=${r.requestingUnit.id}`}>اطلبها وحدها بطلب جديد</a></>}</div>
          </div>
        )}
        {r.copiedFrom && <p className="micro tz-muted">أُعدّ من الطلب المرفوض <button type="button" className="rb-link" onClick={() => onOpen(r.copiedFrom!.id)}><bdi className="latin">{r.copiedFrom.number}</bdi></button></p>}
        {r.state === 'PAUSED_HIERARCHY_CHANGED' && (
          <div className="rs-banner red">
            <b>موقوف — تغيّر الهيكل:</b> {HIERARCHY_CHANGED}. المسار السابق محفوظ بقراراته، وبعد التأكيد يُعاد بناء المسار من الوحدة نفسها وتُعاد كل المراحل.
          </div>
        )}
        {/* ADR-117: what an approver corrected himself — seen by the requester and every later stage */}
        {(r.approverEdits?.length ?? 0) > 0 && (
          <div className="rs-banner orange" data-testid="approver-edits">
            <b>عدّلها المعتمد أثناء الاعتماد</b>
            <ul>
              {r.approverEdits!.map((e, i) => (
                <li key={i}>
                  {e.part === 'primary' ? 'منطقة الانتشار الرئيسية' : 'منطقة الانتشار الفرعية'} — {e.by}
                  {(e.role || e.unit) && ` (${[e.role, e.unit].filter(Boolean).join(' · ')})`}
                  {e.stage && ` في مرحلة «${e.stage}»`}
                  {e.areaBeforeM2 != null && e.areaAfterM2 != null && formatArea(e.areaBeforeM2) === formatArea(e.areaAfterM2) && ' — غيّر مكانها، والمساحة كما هي'}
                  {e.areaBeforeM2 != null && e.areaAfterM2 != null && formatArea(e.areaBeforeM2) !== formatArea(e.areaAfterM2) && ` — المساحة من ${formatArea(e.areaBeforeM2)} إلى ${formatArea(e.areaAfterM2)}`}
                  {e.note && <div className="micro">ملاحظته: {e.note}</div>}
                  {(e.stagesReopened?.length ?? 0) > 0 && <div className="micro">أُعيد للاعتماد من جديد في: {e.stagesReopened!.join('، ')}</div>}
                </li>
              ))}
            </ul>
          </div>
        )}
        {excess.length > 0 && (
          // flagged on every stage; no stage of its own: the final approver decides it with the request (ADR-078)
          <div className="rs-banner orange" data-testid="exceeds-policy">
            <b>يتجاوز المسموح</b> — يقرره المعتمد النهائي مع الطلب: اعتماده يقبل التجاوز، وله الإرجاع للتعديل أو الرفض.
            <ul>
              {excess.map((e) => (
                <li key={e.leg} data-exceeds-leg={e.leg}>
                  {e.label}: <b>{e.text}</b> ({e.detail}){e.reason ? ' — السبب: ' + e.reason : ''}
                </li>
              ))}
            </ul>
          </div>
        )}
        {r.returned && r.state === 'RETURNED_FOR_CHANGES' && (
          <div className="rs-banner orange">
            <b>أعاده {r.returned.byName}</b> ({r.returned.stageLabel}): {r.returned.reason}
            {/* «الاعتماد الجزئي» (ADR-090): what is approved stays so unless it is changed; what needs changes */}
            {!!r.parts?.some((p) => p.last) && <ReturnedParts parts={r.parts} onEdit={r.can.edit ? onEdit : undefined} />}
          </div>
        )}
        {r.purpose !== 'DEPLOYMENT_AREAS' && <LandInside geometry={c.site?.geometry} brief title="المباني والطرق في الموقع" />}
        <LandInside geometry={c.primary} brief title="المباني والطرق في المنطقة الرئيسية" />
        <LandInside geometry={c.alternative} brief title="المباني والطرق في المنطقة الفرعية" />
        <dl className="rs-facts">
          <div>
            <dt>{isPurpose(r.purpose) && r.purpose !== 'RESTATIONING' ? 'الوحدات' : 'الوحدات المنتقلة'}</dt>
            <dd>{r.units.map((u) => u.name).join('، ') || '—'}</dd>
          </div>
          <div>
            <dt>{startName(r)}</dt>
            <dd>{r.currentSites.map((s) => s.site.name).join('، ') || '—'}</dd>
          </div>
          <div>
            <dt>{r.purpose === 'INITIAL_STATIONING' || r.purpose === 'SITE_REGISTRATION' ? 'الموقع المطلوب' : r.purpose === 'DEPLOYMENT_AREAS' ? 'ما يتغير' : 'موقع إعادة التمركز'}</dt>
            <dd data-testid="proposed-site">{r.purpose === 'INITIAL_STATIONING' ? r.targetSite?.name ?? '—' : r.purpose === 'SITE_REGISTRATION' ? `${c.siteInfo?.name ?? '—'} (${c.siteInfo?.code ?? ''})` : r.purpose === 'DEPLOYMENT_AREAS' ? areasAsked(c) : proposedSite(r)}</dd>
          </div>
          <div>
            <dt>{c.kind === 'TEMPORARY' ? 'المدة' : 'النفاذ'}</dt>
            <dd>{c.kind === 'TEMPORARY' ? `${fullDate(c.start ?? '')} ← ${fullDate(c.end ?? '')}` : 'فور الاعتماد النهائي'}</dd>
          </div>
          <div>
            <dt>نسخة السياسة</dt>
            <dd>{r.policyVersion ?? (checks?.policyVersion != null ? `${checks.policyVersion} (النافذة؛ تُقفل عند الإرسال)` : '—')}</dd>
          </div>
          <div>
            <dt>مقدم الطلب</dt>
            <dd data-testid="requester-facts">{ranked(r.requester)}{personFacts(r.requester) && <small className="muted" style={{ display: 'block' }}>{personFacts(r.requester)}</small>}</dd>
          </div>
          {r.activation && (
            <div>
              <dt>النفاذ</dt>
              <dd>
                {fullDate(r.activation.at)} · {r.activation.site.name}
              </dd>
            </div>
          )}
        </dl>
      </section>


      {!opened && (
        <section className="tz-card rs-actions" aria-label="المطلوب منك">
          <h3 className="rb-h"><No n={2} /> المطلوب منك</h3>
          {item?.tab !== 'needs' && item?.action === 'open' && !r.can.resend && <p className="tz-muted">{NOTHING_TO_DO}</p>}
          {item && <button type="button" className={'button' + (item.action === 'open' ? '' : ' primary')} onClick={onAct} data-testid="preview-act">{ACTION_LABEL[item.action]}</button>}
          {r.can.resend && <button type="button" className="button primary" disabled={busy} onClick={onResend} data-testid="resend-request">تعديل وإعادة الإرسال</button>}
        </section>
      )}
      {opened && (
      <section className="tz-card rs-actions" aria-label="المطلوب منك">
        <h3 className="rb-h"><No n={2} /> المطلوب منك</h3>
        {r.can.resend && (
          <>
            <button type="button" className="button primary" disabled={busy} onClick={onResend} data-testid="resend-request">تعديل وإعادة الإرسال</button>
            <p className="micro tz-muted">تُفتح نسخة جديدة بالمحتوى نفسه لتعدّلها وترسلها، ويبقى الطلب المرفوض في السجل.</p>
          </>
        )}
        {r.can.edit && (
          <button className={'button' + (r.state === 'RETURNED_FOR_CHANGES' ? ' primary' : '')} onClick={() => onEdit()} disabled={busy} data-testid="edit-request">
            <Icon name="file" /> {r.state === 'RETURNED_FOR_CHANGES' ? 'فتح الطلب للتعديل' : 'تعديل الطلب'}
          </button>
        )}
        {r.can.decide && r.can.decideAs && <p className="micro" data-testid="decide-stage">قرارك في مرحلة «{r.route.find((x) => x.current)?.label ?? r.can.decideAs}»</p>}
        {(r.can.submit || r.can.decide) && (
          <textarea
            className="rs-reason"
            placeholder={r.can.decide ? 'سبب القرار (مطلوب للإرجاع والرفض)' : resubmit ? 'ما الذي عدّلته أو أكّدته (مطلوب)' : 'ملاحظة (اختيارية)'}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
          />
        )}
        {r.can.submit && (
          <button className="button primary" disabled={busy} onClick={() => act(() => api.submitRestationing(r.id, reason), resubmit ? 'أُعيد الإرسال' : 'أُرسل الطلب')}>
            {r.state === 'PAUSED_HIERARCHY_CHANGED' ? 'تأكيد وإعادة بناء المسار' : resubmit ? 'إعادة الإرسال' : 'إرسال للاعتماد'}
          </button>
        )}
        {/* «حذف المسودة» (owner, 29 Nov 2026; ADR-125): a request never sent, removed after a second confirming click */}
        {r.can.deleteDraft && !deleting && (
          <button className="button danger" disabled={busy} onClick={() => setDeleting(true)} data-testid="delete-draft">
            حذف المسودة
          </button>
        )}
        {r.can.deleteDraft && deleting && (
          <div className="rs-banner orange" data-testid="delete-draft-confirm">
            <b>حذف المسودة {r.number}؟</b> لا تُستعاد بعد الحذف، ويبقى الحذف في سجل التدقيق.
            <div className="flex" style={{ gap: 8, marginTop: 6 }}>
              <button className="button danger" disabled={busy || dropping} data-testid="delete-draft-yes" onClick={async () => {
                setDropping(true);
                try {
                  await api.deleteRestationingDraft(r.id);
                  app.toast('حُذفت المسودة');
                  onDeleted();
                } catch (e) {
                  app.toast((e as Error).message);
                  setDropping(false);
                }
              }}>تأكيد الحذف</button>
              <button className="button" disabled={dropping} onClick={() => setDeleting(false)}>تراجع</button>
            </div>
          </div>
        )}
        {/* «حذف الطلب نهائياً» (owner, 30 Nov 2026; ADR-126): the system administrator, any state; a draft keeps its own button */}
        {r.can.purge && !r.can.deleteDraft && <PurgeRequest kind="restationing" id={r.id} number={r.number} onDeleted={onDeleted} />}
        {r.can.decide && decidesExcess(r) && (
          <p className="micro" data-testid="final-decides-excess">قرارك يشمل ما يتجاوز المسموح أعلاه: الاعتماد يقبله، والإرجاع أو الرفض يردّه.</p>
        )}
        {r.can.decide && (
          <>
            {/* the button says what it does — «اعتماد الطلب» — for every stage; the stage is named once above it (owner, 29 Nov 2026) */}
            {editPart && <ApproverEditDialog request={r} part={editPart} onClose={() => setEditPart(null)} onDone={(x) => { setEditPart(null); onEdited(x); }} />}
            <button className="button primary" data-testid="approve-request" disabled={busy} onClick={() => act(() => api.decideRestationing(r.id, 'APPROVE', reason, undefined, undefined, r.version), 'اعتُمد الطلب في مرحلتك')}>
              اعتماد الطلب
            </button>
            <button className="button" disabled={busy} onClick={() => act(() => api.decideRestationing(r.id, 'RETURN', reason, undefined, undefined, r.version), 'أُعيد الطلب للتعديل')}>
              إرجاع للتعديل
            </button>
            <button className="button danger" disabled={busy} onClick={() => act(() => api.decideRestationing(r.id, 'REJECT', reason, undefined, undefined, r.version), 'رُفض الطلب')}>
              رفض
            </button>
            {/* «تعديل بنفسي» (ADR-117): correct an area here instead of returning the whole request */}
            {/* inside the unit only: the final approver returns the request instead (owner, 29 Nov 2026) */}
            {r.can.editAreas && (c.primary || c.alternative) && (
              <div className="flex" style={{ gap: 8, flexWrap: 'wrap', margin: '4px 0 8px' }} data-testid="approver-edit-buttons">
                {c.primary && <button className="button compact" disabled={busy} onClick={() => setEditPart('primary')}>✎ تعديل منطقة الانتشار الرئيسية بنفسي</button>}
                {c.alternative && <button className="button compact" disabled={busy} onClick={() => setEditPart('alternative')}>✎ تعديل منطقة الانتشار الفرعية بنفسي</button>}
              </div>
            )}
          </>
        )}
        {/* the parts one by one come after the decision on the whole request: the everyday answer needs no scrolling (ADR-133) */}
        {r.can.decide && !!r.parts?.length && (
          <PartReviewPanel key={r.id + ':' + r.routeNo + ':' + r.route.findIndex((x) => x.current)} parts={r.parts} busy={busy}
            finalStage={!!r.route.find((x) => x.current)?.final}
            onDecide={(parts, notes) => act(() => api.decideRestationing(r.id, 'PARTS', reason, parts, notes, r.version),
              Object.values(parts).includes('CHANGES') ? 'أُعيد الطلب لتعديل الأجزاء المطلوبة'
                : Object.values(parts).every((x) => x === 'REJECT') ? 'رُفض الطلب'
                : Object.values(parts).includes('REJECT') ? 'اعتُمد المعتمد وفُعِّل، ورُفض الباقي — يطلبه مقدم الطلب وحده'
                : 'اعتُمدت الأجزاء')} />
        )}
        {/* ADR-095: activation is part of final approval — no separate activate button in the UI. */}
        {!r.can.edit && !r.can.submit && !r.can.decide && !r.can.resend && (
          <span className="tz-muted" data-testid="nothing-to-do">{hasLifecycle(r) ? 'الإجراء المتاح لك في «دورة حياة الطلب» أسفل الصفحة.' : NOTHING_TO_DO}</span>
        )}
      </section>
      )}

      {opened && r.can.fyi && !r.fyi?.doneAt && <FyiDistribution r={r} busy={busy} act={act} />}
      {r.readOnlyFyi && (
        <section className="tz-card rs-banner" data-testid="fyi-read-only">
          <b>للعلم:</b> وصلك هذا الطلب للاطلاع فقط. لا يمنحك صلاحية على غيره.
        </section>
      )}
      {opened && r.fyi?.doneAt && (
        <section className="tz-card" data-testid="fyi-done">
          <h4>توزيع للعلم</h4>
          <p className="micro">{r.fyi.units.length ? r.fyi.units.join('، ') : 'لا وحدات'} · {r.fyi.doneBy} · {fullDate(r.fyi.doneAt)}</p>
          {r.can.fyi && r.fyi.active?.map((u) => (
            <button key={u.id} className="button compact" data-end-fyi={u.id} disabled={busy} onClick={async () => { const why = await askReason('إنهاء اطلاع ' + u.name, { ok: 'إنهاء الاطلاع' }); if (why) act(() => api.endFyi(r.id, u.id, why), 'أُنهي الاطلاع'); }}>إنهاء اطلاع {u.name}</button>
          ))}
        </section>
      )}
      {opened && <DeploymentCheckCard request={r} checks={checks} />}
      {opened && <Lifecycle r={r} busy={busy} act={act} onOpen={onOpen} />}
      {/* «ختم عمليات الوحدة» and «ختم الاعتماد النهائي», as TNQL's (ADR-055) — at the end: the decision comes first (owner, 29 Nov 2026) */}
      {opened && <ApprovalStamps
        requestId={r.id}
        state={r.state}
        title={isPurpose(r.purpose) ? PURPOSE_TITLE[r.purpose] : PURPOSE_TITLE.RESTATIONING}
        facts={[
          ['الوحدات', r.units.map((u) => u.name).join('، ') || '—'],
          [startName(r), r.currentSites.map((x) => x.site.name).join('، ') || '—'],
          ['الموقع المطلوب', r.purpose === 'INITIAL_STATIONING' ? r.targetSite?.name ?? '—' : r.purpose === 'SITE_REGISTRATION' ? c.siteInfo?.name ?? '—' : r.purpose === 'DEPLOYMENT_AREAS' ? areasAsked(c) : proposedSite(r)],
          [c.kind === 'TEMPORARY' ? 'المدة' : 'النفاذ', c.kind === 'TEMPORARY' ? `${fullDate(c.start ?? '')} ← ${fullDate(c.end ?? '')}` : 'فور الاعتماد النهائي'],
          ['مقدم الطلب', [ranked(r.requester), r.requester.position].filter(Boolean).join(' — ')],
          ['السبب', c.reason],
        ]}
      />}
    </>
  );
}

const NOTHING_TO_DO = 'لا يوجد عمل مطلوب منك في هذا الطلب.';

const hasLifecycle = (r: RestationingRequest) =>
  !!(r.can.askCancellation || r.can.askStartCancellation || r.can.askEarlyReturn || r.can.askExtension || r.can.decideAction);

/**
 * The lifecycle of a request (ADR-034, ADR-078): whoever holds the request's right for the requesting unit asks for a
 * cancellation, a cancellation before the start, an early return or an extension; the unit's final approver (nearest scope)
 * decides a pending action, never the one who asked; an approved extension is activated with «تفعيل التمركز». The history of
 * actions and extensions follows. Every button follows the server's `can`; the server refuses anything else.
 */
function Lifecycle({ r, busy, act, onOpen }: { r: RestationingRequest; busy: boolean; act: (what: () => Promise<RestationingRequest>, done: string) => void; onOpen: (id: string) => void }) {
  const [why, setWhy] = useState('');
  const [end, setEnd] = useState('');
  const pending = r.actions?.find((a) => a.state === 'REQUESTED');
  const asks = r.can.askCancellation || r.can.askStartCancellation || r.can.askEarlyReturn || r.can.askExtension;
  if (!asks && !pending && !(r.actions?.length || r.extensions?.length || r.parent)) return null;
  return (
    <section className="tz-card rs-lifecycle">
      <h3>دورة حياة الطلب</h3>
      {r.parent && (
        <p>
          تمديد للتمركز المؤقت{' '}
          <button className="link" onClick={() => onOpen(r.parent!.id)}>
            {r.parent.number}
          </button>
        </p>
      )}
      {r.effectiveEnd && r.requestKind === 'TEMPORARY' && <p className="muted">النهاية الفعالة: {fullDate(r.effectiveEnd)}</p>}
      {pending && (
        <div className="rs-banner orange">
          <b>{ACTION_KIND[pending.kind]}</b> — طلبه {pending.requestedBy} · {fullDate(pending.requestedAt)} · السبب: {pending.reason}
          <div className="micro" data-testid="action-decider">يقرره المعتمد النهائي للوحدة الطالبة، ولا يقرره من طلبه.</div>
          {pending.heldAt && <div>أُوقف البدء في {fullDate(pending.heldAt)}: التمركز الدائم هو المعتمد حتى القرار.</div>}
        </div>
      )}
      {(asks || r.can.decideAction) && (
        <textarea className="rs-reason" placeholder="السبب (مطلوب للطلب وللرفض)" value={why} onChange={(e) => setWhy(e.target.value)} />
      )}
      <div className="rs-tools">
        {r.can.decideAction && (
          <>
            <button className="button primary" disabled={busy} onClick={() => act(() => api.decideRestationingAction(r.id, r.can.decideAction!, 'APPROVE', why), 'قُبل الإجراء')}>
              قبول {pending ? ACTION_KIND[pending.kind] : ''}
            </button>
            <button className="button danger" disabled={busy} onClick={() => act(() => api.decideRestationingAction(r.id, r.can.decideAction!, 'REJECT', why), 'رُفض الإجراء')}>
              رفض
            </button>
          </>
        )}
        {r.can.askCancellation && (
          <button className="button" disabled={busy} onClick={() => act(() => api.askRestationingCancellation(r.id, why), 'طُلب الإلغاء قبل التفعيل')}>
            طلب إلغاء قبل التفعيل
          </button>
        )}
        {r.can.askStartCancellation && (
          <button className="button" disabled={busy} onClick={() => act(() => api.askStartCancellation(r.id, why), 'طُلب إلغاء التمركز المؤقت قبل بدئه')}>
            طلب إلغاء قبل بدء النفاذ
          </button>
        )}
        {r.can.askEarlyReturn && (
          <button className="button" disabled={busy} onClick={() => act(() => api.askEarlyReturn(r.id, why), 'طُلبت العودة المبكرة')}>
            طلب عودة مبكرة
          </button>
        )}
        {r.can.askExtension && (
          <>
            <label>
              نهاية التمديد <input type="datetime-local" value={end} onChange={(e) => setEnd(e.target.value)} />
            </label>
            <button
              className="button"
              disabled={busy || !end}
              onClick={() =>
                act(async () => {
                  const ext = await api.createRestationingExtension(r.id, new Date(end).toISOString(), why);
                  onOpen(ext.id);
                  return ext;
                }, 'أُعدّت مسودة التمديد — أرسلها للاعتماد')
              }
            >
              طلب تمديد
            </button>
          </>
        )}
      </div>
      {!!r.actions?.length && (
        <details open={!!pending}>
          <summary>الإجراءات ({r.actions.length})</summary>
          <ul className="rs-revisions">
            {r.actions.map((a) => (
              <li key={a.id}>
                <b>{ACTION_KIND[a.kind]}</b> · {ACTION_STATE[a.state]} — طلبه {a.requestedBy} ({fullDate(a.requestedAt)}): {a.reason}
                {a.decidedBy && <> · قرره {a.decidedBy} ({fullDate(a.decidedAt ?? '')}){a.decisionReason ? ': ' + a.decisionReason : ''}</>}
                {a.closeReason && <> · {a.closeReason}</>}
              </li>
            ))}
          </ul>
        </details>
      )}
      {!!r.extensions?.length && (
        <details>
          <summary>التمديدات ({r.extensions.length})</summary>
          <ul className="rs-revisions">
            {r.extensions.map((e) => (
              <li key={e.id}>
                <button className="link" onClick={() => onOpen(e.id)}>
                  {e.number}
                </button>{' '}
                · حتى {fullDate(e.end)} · <StatePill state={e.state} />
                {e.lapseReason && <> · {e.lapseReason}</>}
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  );
}
