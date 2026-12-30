import { useCallback, useEffect, useMemo, useRef, useState, type DragEvent, type ReactNode } from 'react';
import { LngLatBounds, type Map as MlMap } from 'maplibre-gl';
import { api, type LandDataset, type LibraryItem, type MapHistoryRow, type MapLibraryState, type MapSettingsInput, type MapUpload } from '../api/client';
import { useApp } from '../lib/app';
import { parseCoordinate } from '../lib/coordFormats';
import { formatBytes, fullTime } from '../lib/dates';
import { chosenFiles, droppedFiles, firstName, uploadMap, usefulFiles, type Chosen } from '../lib/mapUpload';
import { OfflineMapLibre } from './map/maplibre/OfflineMapLibre';
import { refreshLand } from './map/maplibre/land';
import { refreshLibrary, type LibraryMap } from './map/maplibre/library';
import { BASEMAP_URL, HILLSHADE } from './map/maplibre/mapPackage';
import { OrgPicker } from './studio/PlacePicker';
import { Dialog, DialogHead, ErrorNote, Icon, Loading, Pill } from './ui';
import './mapLibrary.css';

const STATE: Record<LibraryItem['state'], [string, string]> = {
  WORKING: ['قيد التحويل', 'blue'],
  NEEDS_PLACE: ['تحتاج معلومة منك', 'orange'],
  FAILED: ['تعذر التحويل', 'red'],
  READY: ['بانتظار النشر', 'orange'],
  PUBLISHED: ['منشورة', 'green'],
  HIDDEN: ['مخفية', ''],
  ARCHIVED: ['مؤرشفة', ''],
};
const SYSTEMS: [string, string][] = [
  ['EPSG:32640', 'UTM 40 شمال، WGS84'],
  ['EPSG:32639', 'UTM 39 شمال، WGS84'],
  ['EPSG:27040', 'UTM 40 شمال، نهروان 1967'],
  ['EPSG:27039', 'UTM 39 شمال، نهروان 1967'],
  ['EPSG:4326', 'درجات، WGS84'],
  ['EPSG:3857', 'خرائط الإنترنت'],
];
const CORNERS = ['العليا اليسرى', 'العليا اليمنى', 'السفلى اليمنى', 'السفلى اليسرى'];
const COLOURS = ['#8b5a2b', '#a83232', '#c2410c', '#4b6b47', '#4a6583', '#5b4a8a', '#2c2620'];

/** What the map is, in one line. */
function about(m: LibraryItem): string {
  const r = m.report;
  const scales = m.parts.filter((p) => p.scale).map((p) => '1:' + p.scale + ',000');
  return [
    r.format,
    r.placed && r.placed > 1 ? r.placed + ' لوحة' : null,
    scales.length ? scales.join(' و') : null,
    r.features ? r.features + ' عنصراً' : null,
    r.maxZoom != null ? 'التكبير ' + r.minZoom + '–' + r.maxZoom : null,
    m.bytes ? formatBytes(m.bytes) : null,
  ].filter(Boolean).join(' · ');
}

type Sending = { name: string; done: number; total: number; waiting: boolean };

/**
 * «إدارة الخرائط» (owner, 30 Dec 2026, as in «تنقل»; ADR-155): add a map from a file or a whole folder, look at it, publish it. The
 * server checks and converts by itself; nothing reaches the maps of the program before «نشر».
 */
export function MapLibrary({ shown }: { shown: boolean }) {
  const app = useApp();
  const [state, setState] = useState<MapLibraryState | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [sending, setSending] = useState<Sending | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [over, setOver] = useState(false);
  const [dialog, setDialog] = useState<{ kind: 'view' | 'settings' | 'history' | 'delete'; id: string } | null>(null);
  const stop = useRef<AbortController | null>(null);
  const file = useRef<HTMLInputElement>(null);
  const folder = useRef<HTMLInputElement>(null);
  /** The map a new version is chosen for, while the file window is open. */
  const replaces = useRef<LibraryItem | null>(null);

  const load = useCallback(() => api.mapLibrary().then((s) => (setState(s), setError(null))).catch(setError), []);
  useEffect(() => {
    if (shown) void load();
  }, [shown, load]);
  const working = !!state?.items.some((m) => m.state === 'WORKING') || !!state?.land?.some((d) => d.state === 'WORKING');
  // the maps of the program offer «المباني والطرق» as soon as its data is in
  const landNow = state?.land?.find((d) => d.state === 'READY')?.no;
  useEffect(() => {
    if (state) void refreshLand();
  }, [landNow]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    if (!shown || !working) return;
    const t = setInterval(() => void load(), 1500);
    return () => clearInterval(t);
  }, [shown, working, load]);
  useEffect(() => () => stop.current?.abort(), []);
  // the browser asks before it closes a page that is still sending
  useEffect(() => {
    if (!sending) return;
    const ask = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener('beforeunload', ask);
    return () => window.removeEventListener('beforeunload', ask);
  }, [!!sending]); // eslint-disable-line react-hooks/exhaustive-deps

  const send = async (all: Chosen[]) => {
    const old = replaces.current;
    replaces.current = null;
    if (sending || !all.length) return;
    const files = usefulFiles(all);
    setProblem(null);
    if (!files.length) {
      setProblem(all.length === 1 ? '«' + all[0].file.name + '» ليس ملف خريطة مدعوماً.' : 'لا توجد في المجلد ملفات خريطة مدعومة.');
      return;
    }
    const name = old?.name ?? firstName(files);
    const c = new AbortController();
    stop.current = c;
    setSending({ name, done: 0, total: files.reduce((n, f) => n + f.file.size, 0), waiting: false });
    try {
      await uploadMap(files, name, old?.id ?? null, c.signal, (p) => setSending({ name, ...p }));
      if (all.length > files.length) app.toast('رُفع ' + files.length + ' ملفاً، وتُرك ' + (all.length - files.length) + ' ليست خرائط');
    } catch (e) {
      if (!(e instanceof DOMException && e.name === 'AbortError')) setProblem((e as Error).message);
    } finally {
      setSending(null);
      void load();
    }
  };
  const drop = (e: DragEvent) => {
    e.preventDefault();
    setOver(false);
    void droppedFiles(e.dataTransfer).then(send);
  };
  const act = async (run: Promise<unknown>, done?: string) => {
    try {
      await run;
      if (done) app.toast(done);
      setDialog(null);
      void refreshLibrary();
    } catch (e) {
      app.toast((e as Error).message);
    }
    void load();
  };
  const choose = (m: LibraryItem | null, whole = false) => {
    replaces.current = m;
    (whole ? folder : file).current?.click();
  };

  const items = state?.items ?? [];
  const now = items.filter((m) => m.state !== 'ARCHIVED');
  const old = items.filter((m) => m.state === 'ARCHIVED');
  const open = dialog && items.find((m) => m.id === dialog.id);
  const row = (m: LibraryItem) => (
    <MapRow key={m.id} m={m} busy={!!sending} act={act} reload={load} onOpen={(kind) => setDialog({ kind, id: m.id })} onNewVersion={() => choose(m)} />
  );

  return (
    <section className="card padding ml-admin" data-testid="map-library">
      <div className={'ml-drop' + (over ? ' over' : '')} onDragOver={(e) => (e.preventDefault(), setOver(true))} onDragLeave={() => setOver(false)} onDrop={drop} data-testid="map-drop">
        {sending ? (
          <div className="ml-sending" role="status" data-testid="map-sending">
            <b>{sending.waiting ? 'انقطع الاتصال. يكمل الرفع وحده عند عودته.' : 'جارٍ رفع «' + sending.name + '»'}</b>
            <progress value={sending.done} max={sending.total || 1} aria-label="تقدم الرفع" />
            <span>{formatBytes(sending.done)} من {formatBytes(sending.total)}</span>
            <button type="button" className="button compact" onClick={() => stop.current?.abort()}>إيقاف مؤقت</button>
          </div>
        ) : (
          <>
            <Icon name="map" />
            <div>
              <b>إضافة خريطة</b>
              <p>اسحب ملف الخريطة أو المجلد إلى هنا، أو اختره من جهازك.</p>
            </div>
            <div className="ml-drop-buttons">
              <button type="button" className="button primary" disabled={!state} onClick={() => choose(null)} data-testid="map-choose-file">اختيار ملف</button>
              <button type="button" className="button" disabled={!state} onClick={() => choose(null, true)} data-testid="map-choose-folder">اختيار مجلد كامل</button>
            </div>
          </>
        )}
        <input ref={file} type="file" multiple hidden aria-label="ملف الخريطة" data-testid="map-file" onChange={(e) => (void send(chosenFiles(e.target.files!)), (e.target.value = ''))} />
        <input ref={folder} type="file" multiple hidden aria-label="مجلد الخريطة" data-testid="map-folder" {...({ webkitdirectory: '' } as object)}
          onChange={(e) => (void send(chosenFiles(e.target.files!)), (e.target.value = ''))} />
      </div>
      {problem && <div className="note red" role="alert">{problem}</div>}
      <details className="ml-types">
        <summary>الملفات المدعومة</summary>
        <ul>
          <li>خرائط جاهزة: PMTiles وMBTiles، أو مجلد مربّعات مضغوط.</li>
          <li>صور ولوحات: GeoTIFF، أو صورة PNG وJPEG مع ملف إحداثياتها. الصورة بلا إحداثيات تحدد أنت زواياها.</li>
          <li>نقاط وخطوط ومساحات: GeoJSON وKML وKMZ وGPX وShapefile وGeoPackage.</li>
          <li>المباني والطرق: ملف واحد ينتهي بـ<bdi>.landdata</bdi>، ويأتي مع البرنامج.</li>
          <li>مجلد كامل أو ZIP أو TAR فيه لوحات بمقاييس مختلفة: تُرتَّب وحدها، الأدق فوق الأوسع.</li>
          {state && <li>الحجم الأقصى {formatBytes(state.maxUploadBytes)}. المساحة الفارغة على الخادم {formatBytes(state.freeBytes)}.</li>}
        </ul>
      </details>

      {!sending && !!state?.uploads.length && (
        <div className="ml-open" data-testid="map-open-uploads">
          <h3>رفع لم يكتمل</h3>
          {state.uploads.map((u: MapUpload) => (
            <div className="ml-open-row" key={u.id}>
              <span><b>{u.name}</b> وصل {formatBytes(u.doneBytes)} من {formatBytes(u.totalBytes)}. اختر الملف نفسه ليكمل من حيث توقف.</span>
              <button type="button" className="button compact" onClick={() => choose(items.find((m) => m.id === u.replaces) ?? null, u.files > 1)}>إكمال</button>
              <button type="button" className="button compact danger" onClick={() => void act(api.cancelMapUpload(u.id), 'أُلغي الرفع')}>إلغاء</button>
            </div>
          ))}
        </div>
      )}

      {error ? <ErrorNote error={error} /> : !state ? <Loading /> : (
        <>
          <LandCard land={state.land ?? []} act={act} />
          {!items.length && !sending && <p className="ml-none">لا توجد خرائط مضافة. البرنامج يعرض خريطته المعتادة.</p>}
          <div className="ml-list">{now.map(row)}</div>
          {!!old.length && (
            <details className="ml-old">
              <summary>المؤرشفة ({old.length})</summary>
              <div className="ml-list">{old.map(row)}</div>
            </details>
          )}
        </>
      )}

      <Dialog open={!!open && dialog!.kind === 'view'} onClose={() => setDialog(null)} className="large-dialog ml-view">
        {open && <ViewDialog m={open} onClose={() => setDialog(null)} act={act} />}
      </Dialog>
      <Dialog open={!!open && dialog!.kind === 'settings'} onClose={() => setDialog(null)} className="detail-dialog">
        {open && <SettingsDialog m={open} onClose={() => setDialog(null)} act={act} />}
      </Dialog>
      <Dialog open={!!open && dialog!.kind === 'history'} onClose={() => setDialog(null)} className="detail-dialog">
        {open && <HistoryDialog m={open} onClose={() => setDialog(null)} />}
      </Dialog>
      <Dialog open={!!open && dialog!.kind === 'delete'} onClose={() => setDialog(null)} className="small-dialog">
        {open && (
          <>
            <DialogHead title="حذف نهائي" onClose={() => setDialog(null)} />
            <div className="dialog-content">
              <p>تُحذف «{open.name}» وملفها من الخادم{open.state === 'PUBLISHED' ? '، وتختفي من خرائط البرنامج' : ''}. لا يمكن التراجع.</p>
              <div className="ml-actions">
                <button type="button" className="button danger" onClick={() => void act(api.deleteMap(open.id), 'حُذفت الخريطة')} data-testid="map-delete-confirm">حذف نهائي</button>
                <button type="button" className="button" onClick={() => setDialog(null)}>رجوع</button>
              </div>
            </div>
          </>
        )}
      </Dialog>
    </section>
  );
}

type Act = (run: Promise<unknown>, done?: string) => Promise<void>;

const many = (n: number) => n.toLocaleString('ar-AE');

/** «المباني والطرق» (ADR-157): the data behind the counting of buildings and roads inside an area. */
function LandCard({ land, act }: { land: LandDataset[]; act: Act }) {
  const [asking, setAsking] = useState(false);
  const now = land.find((d) => d.state === 'READY');
  const next = land.find((d) => d.state === 'WORKING');
  const bad = land.find((d) => d.state === 'FAILED');
  return (
    <article className="ml-item ml-land" data-testid="land-card" data-state={next ? 'WORKING' : now ? 'READY' : bad ? 'FAILED' : 'NONE'}>
      <div className="ml-item-head">
        <b>المباني والطرق</b>
        <Pill tone={next ? 'blue' : now ? 'green' : bad ? 'red' : ''}>{next ? 'قيد التحميل' : now ? 'جاهزة' : bad ? 'تعذر التحميل' : 'لم تُرفع'}</Pill>
      </div>
      {next ? (
        <div className="ml-progress" role="status">
          <progress value={next.percent} max={100} aria-label="تقدم التحميل" /> <span>{next.percent < 98 ? `تُحفظ المباني والطرق، ${many(next.percent)}٪` : 'اللمسات الأخيرة'}</span>
        </div>
      ) : null}
      {now ? (
        <>
          <p className="ml-about">{many(now.buildings)} مبنى و{many(now.roads)} قطعة طريق في {now.region} · {now.source} <bdi>{now.release.slice(0, 10)}</bdi>{now.loadedAt && ' · حُمّلت ' + fullTime(now.loadedAt)}</p>
          <p className="ml-about">يرى المستخدم زر «المباني والطرق» على كل خريطة، والعدد بجانب أي منطقة يرسمها.</p>
          <p className="ml-about"><bdi>{now.attribution} · {now.licence}</bdi></p>
        </>
      ) : !next && <p className="ml-about">ليعرف البرنامج كم مبنى وطريقاً في أي منطقة، ارفع ملفها من «اختيار ملف»، وهو ملف ينتهي بـ<bdi>.landdata</bdi>.</p>}
      {bad && <div className="note red">{bad.problem}</div>}
      {!next && (now || bad) && (
        <div className="ml-actions">
          {bad && <button type="button" className="button compact" onClick={() => void act(api.deleteLand(bad.no))}>إخفاء هذه الرسالة</button>}
          {now && !asking && <button type="button" className="button compact danger" onClick={() => setAsking(true)}>حذف البيانات</button>}
          {now && asking && (
            <>
              <span>يختفي العدد من كل الخرائط حتى تُرفع من جديد.</span>
              <button type="button" className="button compact danger" onClick={() => (setAsking(false), void act(api.deleteLand(now.no), 'حُذفت بيانات المباني والطرق'))}>حذف</button>
              <button type="button" className="button compact" onClick={() => setAsking(false)}>رجوع</button>
            </>
          )}
        </div>
      )}
    </article>
  );
}

function MapRow({ m, busy, act, reload, onOpen, onNewVersion }: {
  m: LibraryItem; busy: boolean; act: Act; reload: () => void; onOpen: (kind: 'view' | 'settings' | 'history' | 'delete') => void; onNewVersion: () => void;
}) {
  const app = useApp();
  const [label, tone] = STATE[m.state];
  const view = m.parts.length > 0 && !m.missing && ['READY', 'PUBLISHED', 'HIDDEN', 'ARCHIVED'].includes(m.state);
  const check = () => api.checkMap(m.id).then((r) => app.toast(r.ok ? 'الملف سليم' : r.problem!)).catch((e: Error) => app.toast(e.message));
  const more: ReactNode[] = [
    view && <button type="button" key="s" onClick={() => onOpen('settings')}>الإعدادات</button>,
    m.state === 'PUBLISHED' && m.role === 'BASE' && (
      <button type="button" key="d" onClick={() => void act(api.defaultMap(m.id, !m.isDefault), m.isDefault ? 'لم تعد الافتراضية' : 'صارت الخريطة الافتراضية')}>{m.isDefault ? 'إلغاء كونها الافتراضية' : 'جعلها الافتراضية'}</button>
    ),
    ['PUBLISHED', 'HIDDEN'].includes(m.state) && <button type="button" key="v" disabled={busy} onClick={onNewVersion}>رفع إصدار جديد</button>,
    m.parts.length > 0 && m.state !== 'WORKING' && <button type="button" key="c" onClick={() => void check()}>فحص الملف</button>,
    <button type="button" key="h" onClick={() => onOpen('history')}>السجل</button>,
    ['PUBLISHED', 'HIDDEN'].includes(m.state) && <button type="button" key="a" onClick={() => void act(api.mapAction(m.id, 'archive'), 'أُرشفت الخريطة')}>أرشفة</button>,
    <button type="button" key="x" className="danger" onClick={() => onOpen('delete')}>حذف نهائي</button>,
  ];
  return (
    <article className="ml-item" data-testid="map-item" data-state={m.state}>
      <div className="ml-item-head">
        <b>{m.name}</b>
        {m.version > 1 && <small>الإصدار {m.version}</small>}
        <Pill tone={tone}>{label}</Pill>
        {m.isDefault && <Pill tone="blue">الافتراضية</Pill>}
      </div>
      {m.state === 'WORKING' ? (
        <div className="ml-progress" role="status">
          <progress value={m.percent ?? 0} max={100} aria-label="تقدم التحويل" /> <span>{m.progress}</span>
        </div>
      ) : (
        <p className="ml-about">{about(m) || m.files.join('، ')}</p>
      )}
      {view && (
        <p className="ml-about">
          {m.role === 'BASE' ? 'خلفية' : 'طبقة فوق الخلفية'} · {m.audience.length ? 'تظهر لـ' + m.audience.map((a) => a.name).join('، ') + ' وما تحتها' : 'تظهر للجميع'}
          {m.publishedAt && ' · نُشرت ' + fullTime(m.publishedAt)}
        </p>
      )}
      {m.missing && <div className="note red">ملف الخريطة غير موجود على الخادم. ارفعه من جديد.</div>}
      {m.problem && <div className={'note ' + (m.state === 'FAILED' ? 'red' : '')}>{m.problem}</div>}
      {m.state === 'NEEDS_PLACE' && (m.needs === 'CORNERS' ? <CornersForm m={m} reload={reload} /> : <SystemForm m={m} reload={reload} />)}
      <div className="ml-actions">
        {view && <button type="button" className={'button compact' + (m.state === 'READY' ? ' primary' : '')} onClick={() => onOpen('view')} data-testid="map-view">معاينة</button>}
        {(m.state === 'HIDDEN' || m.state === 'ARCHIVED') && !m.missing && (
          <button type="button" className="button compact" onClick={() => void act(api.mapAction(m.id, 'publish'), 'ظهرت الخريطة في البرنامج')}>{m.state === 'HIDDEN' ? 'إظهار' : 'استعادة'}</button>
        )}
        {m.state === 'PUBLISHED' && <button type="button" className="button compact" onClick={() => void act(api.mapAction(m.id, 'hide'), 'أُخفيت الخريطة')}>إخفاء</button>}
        {m.state === 'FAILED' && m.hasSources && <button type="button" className="button compact" onClick={() => void act(api.convertMap(m.id, {}))}>إعادة التحويل</button>}
        <More>{more}</More>
      </div>
    </article>
  );
}

/** «المزيد»: the rarer actions of a map. */
function More({ children }: { children: ReactNode }) {
  const ref = useRef<HTMLDetailsElement>(null);
  const shut = () => ref.current && (ref.current.open = false);
  /** Opens upwards where the window ends below it. */
  const place = () => {
    const d = ref.current, list = d?.lastElementChild;
    if (d?.open && list) d.classList.toggle('up', d.getBoundingClientRect().bottom + list.clientHeight + 12 > window.innerHeight);
  };
  return (
    <details className="ml-more" ref={ref} onToggle={place} onBlur={(e) => !e.currentTarget.contains(e.relatedTarget as Node | null) && shut()}>
      <summary className="button compact" data-testid="map-more">المزيد</summary>
      <div onClick={shut}>{children}</div>
    </details>
  );
}

function SystemForm({ m, reload }: { m: LibraryItem; reload: () => void }) {
  const app = useApp();
  const [srs, setSrs] = useState('');
  const [code, setCode] = useState('');
  const value = srs === 'other' ? (/^\d{4,6}$/.test(code) ? 'EPSG:' + code : '') : srs;
  return (
    <form className="ml-form" onSubmit={(e) => (e.preventDefault(), void api.convertMap(m.id, { srs: value }).then(reload).catch((x: Error) => app.toast(x.message)))}>
      <label>
        نظام إحداثيات الملف
        <select value={srs} onChange={(e) => setSrs(e.target.value)} data-testid="map-srs">
          <option value="">اختر النظام</option>
          {SYSTEMS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
          <option value="other">نظام آخر برقم EPSG</option>
        </select>
      </label>
      {srs === 'other' && <label>رقم EPSG<input inputMode="numeric" dir="ltr" value={code} onChange={(e) => setCode(e.target.value.trim())} /></label>}
      <button className="button compact primary" disabled={!value}>تحويل</button>
      <small className="muted">تجد النظام مكتوباً في هامش الخريطة، أو عند الجهة التي أصدرتها.</small>
    </form>
  );
}

function CornersForm({ m, reload }: { m: LibraryItem; reload: () => void }) {
  const app = useApp();
  const [text, setText] = useState(['', '', '', '']);
  const read = text.map((t) => (t.trim() ? parseCoordinate(t) : null));
  const good = read.every((r) => r?.ok);
  const save = () =>
    void api.convertMap(m.id, { corners: read.map((r) => (r?.ok ? [r.lat, r.lon] : [0, 0]) as [number, number]) }).then(reload).catch((x: Error) => app.toast(x.message));
  return (
    <form className="ml-corners" onSubmit={(e) => (e.preventDefault(), save())} data-testid="map-corners">
      <img src={`/api/v1/map/library/${m.id}/picture`} alt={'صورة «' + m.name + '»'} />
      <div>
        <p>اكتب إحداثيات زوايا الصورة، بأي صيغة: درجات أو UTM أو MGRS.</p>
        {CORNERS.map((c, i) => {
          const r = read[i];
          return (
            <label key={c}>
              {c}
              <input dir="ltr" value={text[i]} placeholder="24.4539, 54.3773" onChange={(e) => setText(text.map((t, k) => (k === i ? e.target.value : t)))} />
              {r && !r.ok && <small className="ml-bad">{r.error}</small>}
            </label>
          );
        })}
        <button className="button compact primary" disabled={!good}>تحويل</button>
      </div>
    </form>
  );
}

/** The map on the program's own background, before or after publishing, with what the check found. */
function ViewDialog({ m, onClose, act }: { m: LibraryItem; onClose: () => void; act: Act }) {
  const [margin, setMargin] = useState(Math.round((m.options.margin ?? 0) * 100));
  const preview = useMemo(() => ({ ...m, minZoom: null, maxZoom: null }) as unknown as LibraryMap, [m.id, m.updatedAt]); // eslint-disable-line react-hooks/exhaustive-deps
  const r = m.report;
  const bad = r.sheets?.filter((s) => s.problem) ?? [];
  const guessed = r.sheets?.some((s) => s.guessed);
  return (
    <>
      <DialogHead title={m.name} small={about(m)} onClose={onClose} />
      <div className="dialog-content">
        <div className="ml-preview" data-testid="map-preview">
          <OfflineMapLibre basemapUrl={BASEMAP_URL} hillshade={HILLSHADE} mode="street" center={[54.4, 24.4]} zoom={7} preview={preview}
            onReady={(map: MlMap) => m.bounds && map.fitBounds(new LngLatBounds([m.bounds[0], m.bounds[1]], [m.bounds[2], m.bounds[3]]), { padding: 24, duration: 0 })} />
        </div>
        {(r.notes ?? []).map((n) => <div className="note" key={n}>{n}</div>)}
        {bad.length > 0 && <div className="note red">{bad.length} من {r.sheets!.length} لوحة لم تُضف. الأسباب في الجدول.</div>}
        {guessed && <div className="note">بعض اللوحات لا يذكر اسمها المقياس، فقُدّر من مساحتها. راجعها في الجدول.</div>}
        {!!r.sheets?.length && (
          <details open={bad.length > 0}>
            <summary>ما وُجد في الملفات ({r.sheets.length})</summary>
            <div className="ml-table">
              <table>
                <thead><tr><th>اللوحة</th><th>المقياس</th><th>نظام الإحداثيات</th><th>الدقة</th><th>الحالة</th></tr></thead>
                <tbody>
                  {r.sheets.map((s, i) => (
                    <tr key={i}>
                      <td dir="auto">{s.name}</td>
                      <td>{s.scale ? '1:' + s.scale + ',000' + (s.guessed ? ' (مُقدّر)' : '') : '—'}</td>
                      <td>{s.srs ?? '—'}</td>
                      <td>{s.metres ? s.metres + ' م' : '—'}</td>
                      <td className={s.problem ? 'ml-bad' : ''}>{s.problem ?? 'أُضيفت'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </details>
        )}
        {m.state === 'READY' && m.hasSources && !!r.sheets?.length && (
          <form className="ml-form" onSubmit={(e) => (e.preventDefault(), void act(api.convertMap(m.id, { margin: margin / 100 })))}>
            <label>
              قص الهامش المطبوع من كل جهة (%)
              <input type="number" min={0} max={25} value={margin} onChange={(e) => setMargin(Math.max(0, Math.min(25, Number(e.target.value) || 0)))} />
            </label>
            <button className="button compact" disabled={margin === Math.round((m.options.margin ?? 0) * 100)}>إعادة التحويل</button>
          </form>
        )}
        {m.state === 'READY' && (
          <div className="ml-actions">
            <button type="button" className="button primary" onClick={() => void act(api.mapAction(m.id, 'publish'), 'نُشرت الخريطة على خرائط البرنامج')} data-testid="map-publish">نشر</button>
            <small className="muted">{m.hasSources ? 'بعد النشر تُحذف الملفات الأصلية من الخادم ويبقى ملف الخريطة المحوّل.' : ''}</small>
          </div>
        )}
      </div>
    </>
  );
}

function SettingsDialog({ m, onClose, act }: { m: LibraryItem; onClose: () => void; act: Act }) {
  const [v, setV] = useState<Omit<MapSettingsInput, 'audience'> & { audience: { id: string; name: string }[] }>({
    name: m.name, role: m.role, labels: m.labels, shownFirst: m.shownFirst, opacity: m.opacity, colour: m.colour, sort: m.sort, minZoom: m.minZoom, maxZoom: m.maxZoom,
    attribution: m.attribution ?? '', audience: m.audience,
  });
  const set = (p: Partial<typeof v>) => setV({ ...v, ...p });
  const zoom = (s: string) => (s === '' ? null : Math.max(0, Math.min(24, Number(s) || 0)));
  const shapes = m.kind === 'FEATURES' || (m.kind === 'VECTOR' && !m.parts.some((p) => p.streets));
  return (
    <>
      <DialogHead title="إعدادات الخريطة" small={m.name} onClose={onClose} />
      <form className="dialog-content ml-settings" onSubmit={(e) => (e.preventDefault(), void act(api.mapSettings(m.id, { ...v, audience: v.audience.map((a) => a.id) }), 'حُفظت الإعدادات'))} data-testid="map-settings">
        <label>اسم الخريطة<input value={v.name} maxLength={120} required onChange={(e) => set({ name: e.target.value })} /></label>
        {m.kind !== 'FEATURES' && (
          <label>
            مكانها
            <select value={v.role} onChange={(e) => set({ role: e.target.value as 'BASE' | 'OVERLAY' })}>
              <option value="BASE">خلفية بدل الشوارع</option>
              <option value="OVERLAY">طبقة فوق الخلفية</option>
            </select>
          </label>
        )}
        {v.role === 'BASE' ? (
          <label className="ml-check"><input type="checkbox" checked={v.labels} onChange={(e) => set({ labels: e.target.checked })} /> إظهار أسماء الأماكن والطرق فوقها</label>
        ) : (
          <label className="ml-check"><input type="checkbox" checked={v.shownFirst} onChange={(e) => set({ shownFirst: e.target.checked })} /> ظاهرة للجميع من البداية</label>
        )}
        <label>وضوحها {Math.round(v.opacity * 100)}%<input type="range" min={10} max={100} step={5} value={Math.round(v.opacity * 100)} onChange={(e) => set({ opacity: Number(e.target.value) / 100 })} /></label>
        {shapes && (
          <div className="ml-colours" role="group" aria-label="اللون">
            <span>اللون</span>
            {COLOURS.map((c) => <button type="button" key={c} style={{ background: c }} aria-label={'لون ' + (COLOURS.indexOf(c) + 1)} aria-pressed={v.colour === c} onClick={() => set({ colour: c })} />)}
          </div>
        )}
        <fieldset>
          <legend>من يراها</legend>
          {!v.audience.length && <p className="muted">الجميع. اختر وحدة لتظهر لها ولما تحتها فقط.</p>}
          {v.audience.map((a) => (
            <div className="ml-open-row" key={a.id}><span>{a.name}</span><button type="button" className="button compact" onClick={() => set({ audience: v.audience.filter((x) => x.id !== a.id) })}>إزالة</button></div>
          ))}
          <OrgPicker label="إضافة وحدة" onChange={(id, name) => id && !v.audience.some((a) => a.id === id) && set({ audience: [...v.audience, { id, name: name ?? '' }] })} />
        </fieldset>
        <details>
          <summary>إعدادات أخرى</summary>
          <label>الترتيب في القائمة (الأصغر أولاً)<input type="number" min={0} max={9999} value={v.sort} onChange={(e) => set({ sort: Math.max(0, Math.min(9999, Number(e.target.value) || 0)) })} /></label>
          <label>تظهر من درجة التكبير<input type="number" min={0} max={24} step="any" value={v.minZoom ?? ''} placeholder="من البداية" onChange={(e) => set({ minZoom: zoom(e.target.value) })} /></label>
          <label>إلى درجة التكبير<input type="number" min={0} max={24} step="any" value={v.maxZoom ?? ''} placeholder="حتى النهاية" onChange={(e) => set({ maxZoom: zoom(e.target.value) })} /></label>
          <label>المصدر والترخيص<input value={v.attribution} maxLength={300} onChange={(e) => set({ attribution: e.target.value })} placeholder="يظهر أسفل الخريطة" /></label>
        </details>
        <div className="ml-actions">
          <button className="button primary" data-testid="map-settings-save">حفظ</button>
          <button type="button" className="button" onClick={onClose}>إلغاء</button>
        </div>
      </form>
    </>
  );
}

function HistoryDialog({ m, onClose }: { m: LibraryItem; onClose: () => void }) {
  const [rows, setRows] = useState<MapHistoryRow[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  useEffect(() => {
    api.mapHistory(m.id).then(setRows).catch(setError);
  }, [m.id]);
  return (
    <>
      <DialogHead title="سجل الخريطة" small={m.name} onClose={onClose} />
      <div className="dialog-content">
        {error ? <ErrorNote error={error} /> : !rows ? <Loading /> : (
          <ul className="ml-history">
            {rows.map((r, i) => (
              <li key={i}><b>{r.what}</b>{r.version ? ' (الإصدار ' + r.version + ')' : ''}<small>{r.who} · {fullTime(r.at)}</small></li>
            ))}
          </ul>
        )}
      </div>
    </>
  );
}
