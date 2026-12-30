import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { GeoJSONSource, Map as MlMap, MapMouseEvent } from 'maplibre-gl';
import { api, urls } from '../api/client';
import { askSure } from '../components/ask';
import { Drop, FilesPanel, UploadState } from '../components/files/FilesPanel';
import { PictureView } from '../components/files/PictureView';
import { RowEditor } from '../components/files/RowEditor';
import { ManyRows, PointShape, RowsFilter, type Narrow } from '../components/files/RowTools';
import { BASEMAP_URL, HILLSHADE, OfflineMapLibre, addOverlayLayer } from '../components/map/maplibre';
import { LABEL_FONT, type BasemapMode } from '../components/map/maplibre/offlineStyle';
import { Icon } from '../components/ui';
import { MapModeSwitcher } from '../components/workspace/MapFrame';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { useUploads } from '../lib/uploads';
import { TYPE_LABEL, batches, extentOf, isClean, isReady, mapOf, narrowed, ordered, parentLabel, readingId, rowNumber, type FileReading, type FileRow, type ReadingProgress, type ReadingStatus, type ReadingSummary, type RowEdit } from '../lib/fileReadings';
import { fmtLatLon } from '../lib/coordFormats';
import './fileReading.css';
import { Splits } from '../components/Resize';

/**
 * «قراءة المواقع من ملف» (owner, 29 Dec 2026; ADR-147): any file in, its places proposed as rows beside a map, corrected by hand or in
 * conversation, and saved row by row by the person through the same save as «موقع جديد».
 */
export function FileReadingPage() {
  const [id, setId] = useState(() => readingId(location.hash));
  useEffect(() => {
    const on = () => setId(readingId(location.hash));
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  return id ? <Reading key={id} id={id} /> : <Start />;
}

function ServerNote({ status }: { status: ReadingStatus | null }) {
  if (!status) return null;
  return (
    <p className={'fr-server' + (status.ready ? '' : ' off')} data-testid="fr-server">
      {status.ready ? <>تُقرأ الصور على خادم تمركز ولا تُرسل. ويُرسل النص وحده إلى خادم الذكاء الاصطناعي الذي حدده مدير النظام: <b dir="ltr">{status.server}</b></>
        : status.switchedOff ? 'قراءة الملفات بالذكاء الاصطناعي موقوفة في الإعدادات. سيُبحث في النص والصور عن الإحداثيات مباشرة، ولا يخرج شيء من الخادم.'
        : 'المساعد الذكي غير مفعّل. سيُبحث في النص والصور عن الإحداثيات مباشرة.'}
    </p>
  );
}

function Start() {
  const app = useApp();
  const [status, setStatus] = useState<ReadingStatus | null>(null);
  const [list, setList] = useState<ReadingSummary[]>([]);
  const uploads = useUploads();
  // the reading is made by the first file that arrives; the page then follows it
  const before = useRef(uploads.running ? null : uploads.reading);
  useEffect(() => {
    if (uploads.reading && uploads.reading !== before.current) location.hash = '#siteSetup/files/' + uploads.reading;
  }, [uploads.reading]);
  const load = useCallback(() => {
    api.fileReadingStatus().then(setStatus).catch((e: Error) => app.toast(e.message));
    api.fileReadings().then(setList).catch(() => setList([]));
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(load, [load]);
  const remove = async (r: ReadingSummary) => {
    if (!(await askSure(`حذف «${r.title}»؟`, { text: 'تُحذف الملفات وما قُرئ منها. لم يُحفظ منها أي موقع.', ok: 'حذف', danger: true }))) return;
    api.deleteReading(r.id).then(load, (e: Error) => app.toast(e.message));
  };
  return (
    <div className="fr-start" data-testid="fr-start">
      <header><a className="sw-link" href="#siteSetup">رجوع إلى تهيئة المواقع</a><h1>قراءة المواقع من ملف</h1>
        <p className="muted">أضف كل ملفاتك معاً. تُقرأ فور رفعها وتُعرض مواقعها صفوفاً تراجعها، ولا يُسجَّل موقع حتى تحفظه أنت.</p></header>
      <Drop reading={null} uploads={uploads} />
      {!uploads.reading && <UploadState uploads={uploads} />}
      <ServerNote status={status} />
      {list.length > 0 && (
        <section><h2>قراءاتي السابقة</h2>
          <ul className="fr-list">{list.map((r) => (
            <li key={r.id}><a href={'#siteSetup/files/' + r.id}><b>{r.title}</b>
              <small>{fullDate(r.updatedAt)} · {r.state === 'READING' ? 'تُقرأ الآن' : r.state === 'OPEN' ? 'لم تُقرأ بعد' : `${r.open} للمراجعة، ${r.saved} محفوظ`}</small></a>
              {r.saved === 0 && r.state !== 'READING' && <button type="button" className="sw-link" onClick={() => void remove(r)}>حذف</button>}</li>
          ))}</ul></section>
      )}
    </div>
  );
}

const PAGE = 60;

function Reading({ id }: { id: string }) {
  const app = useApp();
  const uploads = useUploads();
  const [r, setR] = useState<FileReading | null>(null);
  const [p, setP] = useState<ReadingProgress | null>(null);
  const [status, setStatus] = useState<ReadingStatus | null>(null);
  const [error, setError] = useState('');
  const [open, setOpen] = useState<string | null>(null);
  // until the person chooses rows, the ones that raise no question are chosen already; saving is still the person's press
  const [byHand, setPicked] = useState<Set<string> | null>(null);
  const picked = useMemo(() => byHand ?? new Set(r && r.state !== 'READING' ? r.rows.filter(isClean).map((x) => x.ref) : []), [byHand, r]);
  const [busy, setBusy] = useState(false);
  const [saving, setSaving] = useState<{ done: number; total: number } | null>(null);
  const [refused, setRefused] = useState<Record<string, string>>({});
  const [typed, setReason] = useState<string | null>(null);
  const reason = typed ?? (r ? `تسجيل من ملف ${r.title}` : '');
  const [placing, setPlacing] = useState<string | null>(null);
  const [by, setBy] = useState<Narrow>({ q: '', show: 'ALL', file: '' });
  const [limit, setLimit] = useState(PAGE);
  const [picture, setPicture] = useState<{ src: string; title: string; target: string | null } | null>(null);
  const [words, setWords] = useState<{ title: string; text: string } | null>(null);
  // an answer that set out earlier never covers a later one
  const show = useCallback((n: FileReading) => setR((old) => (old && old.id === n.id && old.version > n.version ? old : n)), []);
  const load = useCallback(() => api.fileReading(id).then(show), [id, show]);
  const mine = uploads.reading === id;
  const sent = mine ? uploads.items.filter((x) => x.state === 'SENT').length : 0;
  useEffect(() => { load().catch((e: Error) => setError(e.message)); }, [load, sent, uploads.running]);
  useEffect(() => { api.fileReadingStatus().then(setStatus).catch(() => undefined); }, []);
  // the reading goes on at the server; this page asks how far it is, and takes the rows when a file is done
  const reading = r?.state === 'READING';
  const behind = useRef('');
  useEffect(() => {
    if (!reading) return setP(null);
    let on = true;
    const ask = () => api.readingProgress(id).then((n) => {
      if (!on) return;
      setP(n);
      const key = n.state + n.files.map((f) => f.state).join();
      if (key !== behind.current) {
        behind.current = key;
        void load().catch(() => undefined);
      }
    }).catch(() => undefined);
    void ask();
    const t = window.setInterval(ask, 2000);
    return () => { on = false; window.clearInterval(t); };
  }, [reading, id, load]);
  const act = async (fn: () => Promise<FileReading>): Promise<FileReading | null> => {
    setBusy(true);
    try {
      const next = await fn();
      show(next);
      return next;
    } catch (e) {
      app.toast((e as Error).message);
      return null;
    } finally {
      setBusy(false);
    }
  };
  const edit = (ref: string, e: RowEdit) => {
    setRefused((x) => { const n = { ...x }; delete n[ref]; return n; });
    return act(() => api.editReadingRow(id, ref, e));
  };
  const list = useMemo(() => (r ? narrowed(ordered(r.rows), by) : []), [r, by]);
  // a row chosen on the map is brought into the list
  const choose = (ref: string) => {
    const at = list.findIndex((x) => x.row.ref === ref);
    if (at < 0) setBy({ q: '', show: 'ALL', file: '' });
    setLimit((l) => Math.max(l, (at < 0 ? (r?.rows.length ?? 0) : at) + 1));
    setOpen(ref);
    window.setTimeout(() => document.querySelector(`[data-ref="${ref}"]`)?.scrollIntoView({ block: 'nearest' }), 60);
  };
  if (error) return <div className="fr-start"><a className="sw-link" href="#siteSetup/files">رجوع</a><p className="fr-bad">{error}</p></div>;
  if (!r) return <div className="tz-suspense-pane" aria-busy="true" />;
  const waiting = r.files.some((f) => f.state === 'WAITING');
  const opened = r.rows.filter((x) => x.state === 'OPEN');
  const chosen = opened.filter((x) => picked.has(x.ref));
  const toSave = chosen.filter(isReady);
  const inList = list.filter((x) => x.row.state === 'OPEN').map((x) => x.row);
  const readyHere = inList.filter(isReady);
  const pictures = r.files.flatMap((f) => f.pages.flatMap((g, i) => Array.from({ length: g.pictures }, (_, n) => ({ file: f, page: i, n, label: g.label }))));
  const pictureOf = (x: FileRow) => pictures.find((g) => g.file.id === x.fileId && g.label === x.page) ?? null;
  const look = (g: { file: { id: string; name: string }; page: number; n: number; label: string }, target: string | null) => setPicture({ src: urls.readingPicture(id, g.file.id, g.page, g.n), title: `${g.file.name}، ${g.label}`, target });
  const pick = (refs: string[]) => setPicked(new Set(refs));
  const all = (rows: FileRow[]) => rows.length > 0 && rows.length === chosen.length && rows.every((x) => picked.has(x.ref));
  const save = async () => {
    const lots = batches(r.rows, toSave.map((x) => x.ref));
    const total = lots.reduce((a, b) => a + b.length, 0);
    const no: Record<string, string> = {};
    let saved = 0;
    let done = 0;
    setBusy(true);
    try {
      for (const lot of lots) {
        setSaving({ done, total });
        const s = await api.saveReading(id, lot, reason.trim());
        show(s);
        saved += s.saved;
        Object.assign(no, s.refused);
        done += lot.length;
      }
    } catch (e) {
      app.toast(`${(e as Error).message} حُفظ ${saved} قبل التوقف؛ اضغط «احفظ» من جديد للباقي.`);
      void load().catch(() => undefined);
      return;
    } finally {
      setSaving(null);
      setBusy(false);
      setRefused(no);
      if (saved) app.bump();
    }
    const n = Object.keys(no).length;
    setPicked(new Set(Object.keys(no)));
    app.toast(`حُفظ من الصفوف ${saved}` + (n ? `، ولم يُحفظ ${n}: السبب على كل صف` : ''));
  };
  return (
    <div className="fr-page" data-testid="fr-page" data-state={r.state}>
      <header className="fr-head">
        <a className="sw-link" href="#siteSetup/files">كل القراءات</a>
        <div className="fr-titles"><h1>{r.files.length > 1 ? `${r.title} و${r.files.length - 1} غيره` : r.title}</h1><Drop small reading={id} uploads={uploads} /></div>
        <FilesPanel r={r} p={p} uploads={uploads} busy={busy} onStart={(f) => void act(() => api.startReading(id, f))} onStop={() => void api.stopReading(id).then(setP, (e: Error) => app.toast(e.message))}
          onRemove={(f) => void act(() => api.removeReadingFile(id, f))} onPicture={(f, page, n) => look({ file: f, page, n, label: f.pages[page].label }, null)}
          onWords={(f, page) => api.readingPage(id, f.id, page).then((t) => setWords({ title: `${f.name}، ${f.pages[page].label}`, text: t.text })).catch((e: Error) => app.toast(e.message))} />
        {waiting && !reading && <ServerNote status={status} />}
      </header>
      <div className="fr-body">
      <Splits id="file-reading" main={0} />
        <section className="fr-rows" aria-label="المواقع المقروءة">
          {opened.some((x) => x.points.length === 1) && <PointShape value={r.pointRadius} largest={r.largestCircle} busy={busy} onChange={(m) => void act(() => api.readingPointShape(id, m))} />}
          {r.rows.length > 5 && <RowsFilter r={r} by={by} setBy={(n) => (setBy(n), setLimit(PAGE))} />}
          {r.rows.length > 0 && (
            <div className="fr-rowsbar">
              <b>{opened.length} للمراجعة</b><span className="muted">{opened.filter(isReady).length} جاهز للحفظ</span>
              <button type="button" className="sw-link" disabled={!readyHere.length} data-testid="fr-pick-ready" onClick={() => pick(all(readyHere) && !all(inList) ? [] : readyHere.map((x) => x.ref))}>{all(readyHere) && !all(inList) ? 'ألغِ التحديد' : 'حدد الجاهز كله'}</button>
              <button type="button" className="sw-link" disabled={!inList.length} data-testid="fr-pick-all" onClick={() => pick(all(inList) ? [] : inList.map((x) => x.ref))}>{all(inList) ? 'ألغِ التحديد' : by.q || by.file || by.show !== 'ALL' ? 'حدد كل الظاهر' : 'حدد الكل'}</button>
              <button type="button" className="sw-link" disabled={busy} data-testid="fr-add-row" onClick={() => void act(() => api.addReadingRow(id, { name: '' })).then((n) => n && choose(n.rows[n.rows.length - 1].ref))}>＋ صف</button>
            </div>
          )}
          {r.rows.length === 0 && !reading && <p className="fr-empty muted">{waiting ? 'اضغط «اقرأ» لتظهر المواقع هنا.' : 'لم يوجد في الملفات موقع.'}</p>}
          {r.rows.length > 0 && !list.length && <p className="fr-empty muted">لا صف يطابق البحث.</p>}
          <ul>
            {list.slice(0, limit).map(({ row: x, depth }) => (
              <li key={x.ref} data-ref={x.ref} data-name={x.name} className={'fr-row' + (x.ref === open ? ' open' : '') + (x.state !== 'OPEN' ? ' ' + x.state.toLowerCase() : '')} style={{ marginInlineStart: depth * 18 }}>
                <div className="fr-line">
                  {x.state === 'OPEN' ? <input type="checkbox" aria-label={'تحديد ' + (x.name || 'الصف ' + rowNumber(x))} checked={picked.has(x.ref)}
                    onChange={(e) => setPicked((s) => { const n = new Set(s ?? picked); if (e.target.checked) n.add(x.ref); else n.delete(x.ref); return n; })} /> : <span className="fr-tick">{x.state === 'SAVED' ? '✓' : ''}</span>}
                  <button type="button" className="fr-open" aria-expanded={x.ref === open} onClick={() => setOpen(x.ref === open ? null : x.ref)}>
                    <span className="fr-n">{rowNumber(x)}</span>
                    <span className="fr-what"><b>{x.name || 'بلا اسم'}</b>
                      <small>{TYPE_LABEL[x.type]}{x.type === 'SUB' && parentLabel(x, r.rows) ? ` يتبع ${parentLabel(x, r.rows)}` : ''}{x.units.length ? ' · ' + x.units.map((u) => u.name ?? u.text).join('، ') : ''}{r.files.length > 1 && x.file ? ' · ' + x.file : ''}</small></span>
                    <span className="fr-where" dir="ltr">{x.points.length === 0 ? '—' : x.points.length === 1 ? x.points[0].lat != null && !x.points[0].problem ? fmtLatLon(x.points[0].lat, x.points[0].lng!, 5) : x.points[0].raw : <span dir="rtl">{x.points.length} نقاط</span>}
                      {x.shape === 'CIRCLE' && x.radius && <small dir="rtl">دائرة {Math.round(x.radius)} م</small>}</span>
                    <span className={'fr-state ' + (x.state === 'SAVED' ? 'saved' : x.state === 'EXCLUDED' ? 'out' : x.problems.length ? 'needs' : x.doubts.length || x.sameName ? 'look' : 'ready')}>
                      {x.state === 'SAVED' ? 'محفوظ ' + (x.siteCode ?? '') : x.state === 'EXCLUDED' ? 'مستبعد' : x.problems.length ? 'يحتاج إكمالاً' : x.doubts.length || x.sameName ? 'جاهز، راجعه' : 'جاهز'}</span>
                  </button>
                  {x.state !== 'SAVED' && <button type="button" className="sw-link" disabled={busy} onClick={() => void edit(x.ref, { excluded: x.state === 'OPEN' })}>{x.state === 'OPEN' ? 'استبعد' : 'أعده'}</button>}
                </div>
                {x.state === 'OPEN' && x.problems.map((t) => <p key={t} className="fr-need">{t}</p>)}
                {refused[x.ref] && x.state === 'OPEN' && !x.problems.length && <p className="fr-bad" data-testid="fr-refused">لم يُحفظ: {refused[x.ref]}</p>}
                {x.ref === open && x.state === 'OPEN' && (
                  <RowEditor row={x} largest={r.largestCircle} rows={r.rows} sites={app.sites} busy={busy} onEdit={(e) => void edit(x.ref, e)} onSplit={() => void act(() => api.splitReadingRow(id, x.ref))}
                    onMap={() => setPlacing(x.ref)} onPicture={pictureOf(x) ? () => look(pictureOf(x)!, x.points.length ? null : x.ref) : null} />
                )}
              </li>
            ))}
          </ul>
          {list.length > limit && <button type="button" className="button fr-more" data-testid="fr-more" onClick={() => setLimit(limit + PAGE)}>اعرض المزيد (بقي {list.length - limit})</button>}
          {chosen.length > 0 && (
            <div className="fr-save">
              <b>حُدد {chosen.length}</b>
              <ManyRows rows={chosen} all={r.rows} sites={app.sites} busy={busy} onEdit={(e) => void act(() => api.editReadingRows(id, chosen.map((x) => x.ref), e))} />
              <form onSubmit={(e) => (e.preventDefault(), void save())}>
                <input aria-label="سبب التسجيل" placeholder="سبب التسجيل، يُحفظ في سجل التدقيق" value={reason} onChange={(e) => setReason(e.target.value)} data-testid="fr-reason" />
                <button className="button primary" disabled={busy || !toSave.length || reason.trim().length < 5} data-testid="fr-save">{saving ? `يحفظ ${saving.done} من ${saving.total}…` : `احفظ ${toSave.length}`}</button>
              </form>
              {toSave.length < chosen.length && <small className="muted">{chosen.length - toSave.length} من المحدد يحتاج إكمالاً ولن يُحفظ.</small>}
            </div>
          )}
        </section>
        <div className="fr-side">
          <RowsMap rows={r.rows} chosen={open} placing={placing} onChoose={choose} onStop={() => setPlacing(null)}
            onPlace={(at) => { const x = r.rows.find((y) => y.ref === placing); setPlacing(null); if (x) void edit(x.ref, { points: [...(x.points.length === 1 ? [] : x.points.map((q) => q.raw)), fmtLatLon(at.lat, at.lng)] }); }} />
          <Talk r={r} ready={!!status?.ready} disabled={reading || !r.rows.length} about={byHand ? chosen.map((x) => x.ref) : []} onChange={show} />
        </div>
      </div>
      {picture && <PictureView {...picture} rows={r.rows} onClose={() => setPicture(null)} onPlace={async (ref, t) => void (await edit(ref, { points: [t] }))} />}
      {words && <PageWords {...words} onClose={() => setWords(null)} />}
    </div>
  );
}

function PageWords({ title, text, onClose }: { title: string; text: string; onClose: () => void }) {
  useEffect(() => {
    const on = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    document.addEventListener('keydown', on);
    return () => document.removeEventListener('keydown', on);
  }, [onClose]);
  return <div className="fr-words" role="dialog" aria-label={title}><header><b>{title}</b><button type="button" className="icon-button" aria-label="إغلاق" onClick={onClose}><Icon name="close" /></button></header><pre dir="auto">{text}</pre></div>;
}

/** The conversation: what the person says, and under each answer what really changed in the rows. */
function Talk({ r, ready, disabled, about, onChange }: { r: FileReading; ready: boolean; disabled: boolean; about: string[]; onChange: (r: FileReading) => void }) {
  const app = useApp();
  const [text, setText] = useState('');
  const [sent, setSent] = useState<string | null>(null);
  const end = useRef<HTMLDivElement>(null);
  useEffect(() => { const b = end.current?.parentElement; if (b) b.scrollTop = b.scrollHeight; }, [r.messages.length, sent]);
  const send = async () => {
    const t = text.trim();
    if (!t || sent) return;
    setSent(t);
    setText('');
    try { onChange(await api.talkReading(r.id, t, about)); }
    catch (e) { app.toast((e as Error).message); setText(t); }
    finally { setSent(null); }
  };
  const lastUndo = [...r.messages].reverse().find((m) => m.canUndo)?.id;
  return (
    <section className="fr-talk" aria-label="المحادثة مع المساعد">
      <h2>اشرح للمساعد</h2>
      <div className="fr-msgs" data-testid="fr-msgs">
        {r.messages.length === 0 && <p className="muted">بعد القراءة اكتب ما يعرفه الملف ولم يقله، مثل: «الأول هو الموقع الرئيسي والباقي توابع له».</p>}
        {r.messages.map((m) => (
          <div key={m.id} className={'fr-msg ' + m.who.toLowerCase() + (m.undone ? ' undone' : '')}>
            <p>{m.body}</p>
            {m.changes.length > 0 && <ul>{m.changes.map((c, i) => <li key={i}>{c}</li>)}</ul>}
            {m.undone && m.who === 'ASSISTANT' ? <small>تراجعت عن هذا التغيير</small> : m.id === lastUndo && !disabled && !sent && <button type="button" className="sw-link" data-testid="fr-undo" onClick={() => api.undoReading(r.id, m.id).then(onChange, (e: Error) => app.toast(e.message))}>تراجع</button>}
          </div>
        ))}
        {sent && <><div className="fr-msg person"><p>{sent}</p></div><div className="fr-msg assistant" role="status"><p><i className="fr-spin" /> يفكر…</p></div></>}
        <div ref={end} />
      </div>
      {about.length > 0 && <small className="muted">تخص رسالتك الصفوف المحددة وحدها ({about.length}).</small>}
      <form onSubmit={(e) => (e.preventDefault(), void send())}>
        <textarea rows={2} value={text} disabled={!ready || disabled || !!sent} maxLength={2000} aria-label="اكتب للمساعد" data-testid="fr-say" placeholder={r.state === 'READING' ? 'تُفتح المحادثة عند انتهاء القراءة' : ready ? 'اكتب ما تريد تغييره أو اسأل عن الملف' : 'المحادثة تحتاج المساعد الذكي؛ عدّل الصفوف بيدك'}
          onChange={(e) => setText(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && (e.preventDefault(), void send())} />
        <button className="button primary" disabled={!ready || disabled || !!sent || !text.trim()} data-testid="fr-send">أرسل</button>
      </form>
    </section>
  );
}

function RowsMap({ rows, chosen, placing, onChoose, onPlace, onStop }: { rows: FileRow[]; chosen: string | null; placing: string | null; onChoose: (ref: string) => void; onPlace: (p: { lat: number; lng: number }) => void; onStop: () => void }) {
  const [map, setMap] = useState<MlMap | null>(null);
  const [mode, setMode] = useState<BasemapMode>('street');
  const data = useMemo(() => mapOf(rows, chosen), [rows, chosen]);
  const live = useRef({ placing, onPlace, onChoose });
  live.current = { placing, onPlace, onChoose };
  const framed = useRef('');
  useEffect(() => {
    if (!map) return;
    (map.getSource('fr-rows') as GeoJSONSource | undefined)?.setData(data as unknown as GeoJSON.FeatureCollection);
    // framed again only when the places themselves changed, or another row was opened
    const one = chosen ? extentOf({ ...data, features: data.features.filter((f) => f.properties.ref === chosen) }) : null;
    const box = one ?? extentOf(data);
    const key = (one ? chosen : '') + JSON.stringify(box);
    if (!box || framed.current === key) return;
    framed.current = key;
    map.fitBounds(box, { padding: 60, maxZoom: one ? 14 : 13, duration: 400 });
  }, [map, data, chosen]);
  useEffect(() => { if (map) map.getCanvas().style.cursor = placing ? 'crosshair' : ''; }, [map, placing]);
  return (
    <section className="fr-map" aria-label="خريطة المواقع المقروءة" data-testid="fr-map">
      <div className="fr-mapbar">{placing ? <><b>انقر مكان الصف {placing.slice(1)} على الخريطة</b><button type="button" className="sw-link" onClick={onStop}>إلغاء</button></> : <MapModeSwitcher mode={mode} setMode={setMode} />}</div>
      <div className="fr-mapbox">
        <OfflineMapLibre basemapUrl={BASEMAP_URL} hillshade={HILLSHADE} mode={mode} center={[54.4, 24.4]} zoom={7} fullView className="fr-maplibre" onReady={(m) => {
          m.addSource('fr-rows', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
          const colour = ['case', ['get', 'saved'], '#4b6b47', ['get', 'chosen'], '#c2410c', ['==', ['get', 'area'], 1], '#4a6583', '#8b5a2b'] as unknown as string;
          addOverlayLayer(m, { id: 'fr-fill', type: 'fill', source: 'fr-rows', filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'fill-color': colour, 'fill-opacity': 0.18 } });
          addOverlayLayer(m, { id: 'fr-line', type: 'line', source: 'fr-rows', filter: ['==', ['geometry-type'], 'Polygon'], paint: { 'line-color': colour, 'line-width': 2.5 } });
          addOverlayLayer(m, { id: 'fr-dot', type: 'circle', source: 'fr-rows', filter: ['==', ['geometry-type'], 'Point'], paint: { 'circle-color': colour, 'circle-radius': 7, 'circle-stroke-color': '#fff', 'circle-stroke-width': 2 } }, 'top');
          addOverlayLayer(m, { id: 'fr-label', type: 'symbol', source: 'fr-rows', layout: { 'text-field': ['get', 'label'], 'text-font': [LABEL_FONT], 'text-size': 12, 'text-offset': [0, 1.3], 'text-anchor': 'top', 'text-optional': true }, paint: { 'text-color': '#2e2618', 'text-halo-color': '#fff', 'text-halo-width': 1.6 } }, 'top');
          m.on('click', (e: MapMouseEvent) => {
            if (live.current.placing) return live.current.onPlace({ lat: e.lngLat.lat, lng: e.lngLat.lng });
            const f = m.queryRenderedFeatures(e.point, { layers: ['fr-dot', 'fr-fill'] })[0];
            if (f) live.current.onChoose(String(f.properties.ref));
          });
          setMap(m);
        }} />
      </div>
    </section>
  );
}
