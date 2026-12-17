import { useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import type { StartFreshHrSource, StartFreshRequests, StartFreshRequestsResult, StartFreshUnit, StartFreshUnitsResult } from '../api/types';
import { useApp } from '../lib/app';
import { byId, canConfirm, CONFIRM_WORDS, hrHolds, pathOf, searchUnits, selectionOf, unitsToChoose } from '../lib/startFresh';
import { Dialog, DialogHead } from './ui';

const n = (v: number | undefined) => (v ?? 0).toLocaleString('ar');

/** The reason and the typed words that send a deletion for good (ADR-126). */
function Confirm({ label, busy, onConfirm, testid }: { label: string; busy: boolean; onConfirm: (reason: string) => void; testid: string }) {
  const [reason, setReason] = useState('');
  const [typed, setTyped] = useState('');
  const ok = canConfirm(typed, reason);
  return (
    <div className="start-fresh-confirm" data-testid={testid + '-confirm'}>
      <label className="field">
        <span>سبب الحذف (يُكتب في سجل التدقيق)</span>
        <textarea value={reason} onChange={(e) => setReason(e.target.value)} aria-label="سبب الحذف" data-testid={testid + '-reason'} />
      </label>
      <label className="field">
        <span>اكتب «{CONFIRM_WORDS}» للتأكيد</span>
        <input value={typed} onChange={(e) => setTyped(e.target.value)} placeholder={CONFIRM_WORDS} aria-label="كلمات التأكيد" data-testid={testid + '-typed'} />
      </label>
      <button className="button danger" disabled={!ok || busy} onClick={() => onConfirm(reason.trim())} data-testid={testid + '-go'}>
        {label}
      </button>
    </div>
  );
}

function RequestCounts({ r, verb }: { r: StartFreshRequests; verb: string }) {
  return (
    <ul className="start-fresh-list">
      <li>طلبات إعادة التمركز ومناطق الانتشار وتحديد المواقع {verb}: <b>{n(r.restationing)}</b></li>
      <li>طلبات أخرى (حجوزات وتسجيل مواقع) {verb}: <b>{n(r.other)}</b> · طلبات صلاحية: <b>{n(r.access)}</b>{r.siteDeletion != null && <> · طلبات حذف مواقع: <b>{n(r.siteDeletion)}</b></>}</li>
      <li>
        يبقى ما نفّذته الطلبات المعتمدة: تمركز ساري <b>{n(r.stationingKept)}</b> (يبقى تصحيحاً يذكر رقم الطلب المحذوف) · مناطق انتشار <b>{n(r.deploymentAreasKept)}</b>
        {' '}· حجوزات <b>{n(r.bookingsKept)}</b>{r.deploymentAreasDeleted ? <> · مناطق انتشار منتهية تُحذف: <b>{n(r.deploymentAreasDeleted)}</b></> : null}
      </li>
    </ul>
  );
}

/** Units HR still has go only with their source switched off (ADR-136): said before anything is counted. */
function StopHr({ source, on, set }: { source: StartFreshHrSource | null; on: boolean; set: (on: boolean) => void }) {
  return (
    <label className="check-label start-fresh-hr" data-testid="start-fresh-stop-hr">
      <input type="checkbox" checked={on} onChange={(e) => set(e.target.checked)} />
      <span>
        <b>احذف أيضاً وحدات الموارد البشرية، وأوقف مصدرها{source?.name ? ' «' + source.name + '»' : ''}</b>
        <small className="muted" style={{ display: 'block' }}>
          {source?.enabled ? 'المزامنة من هذا المصدر تعيد وحداته كل مرة، فيتوقف مع الحذف.' : 'هذا المصدر متوقف الآن.'} تبقى إعداداته محفوظة: عند توفر المصدر الحقيقي عدّلها وشغّله من «إعدادات التكامل».
        </small>
      </span>
    </label>
  );
}

function UnitsOutcome({ r, done }: { r: StartFreshUnitsResult; done: boolean }) {
  const verb = done ? 'حُذف' : 'يُحذف';
  return (
    <div className={'note ' + (done ? '' : 'red')} data-testid={done ? 'start-fresh-units-done' : 'start-fresh-units-preview'}>
      <b>{done ? 'تم الحذف' : 'معاينة دقيقة: نُفّذ الحذف ثم تُراجع عنه، فلم يتغير شيء بعد'}</b>
      <ul className="start-fresh-list">
        <li>الوحدات {verb}: <b>{n(r.units)}</b>{r.unitNames.length > 0 && <> — {r.unitNames.slice(0, 12).map((x, i) => <span key={x}>{i > 0 && '، '}<bdi>{x}</bdi></span>)}{r.units > 12 ? '…' : ''}</>}</li>
        <li>
          الأشخاص: {verb} <b>{n(r.people.deleted)}</b> · يبقى اسماً فقط دون صلاحيات <b>{n(r.people.keptAsNames)}</b>
          {r.people.keptAsNames > 0 && <> ({r.people.keptSample.join('، ')}{r.people.keptAsNames > r.people.keptSample.length ? '…' : ''}: تذكرهم سجلات وحدات أخرى)</>}
          {' '}· يبقى في وحداته الأخرى ويفقد ارتباطه بها <b>{n(r.people.moved)}</b>
        </li>
        {r.hr && (
          <li data-testid="start-fresh-hr-outcome">
            مصدر الموارد البشرية{r.hr.name ? ' «' + r.hr.name + '»' : ''}: {r.hr.stopped ? (done ? 'أُوقف' : 'يُوقف') : 'متوقف'}، فلا تعيد المزامنة هذه الوحدات
          </li>
        )}
        <li>الصلاحيات الممنوحة فيها: <b>{n(r.grants)}</b> · سجلات التمركز: <b>{n(r.stationing)}</b> · مناطق الانتشار: <b>{n(r.deploymentAreas)}</b> · روابط المواقع: <b>{n(r.siteLinks)}</b></li>
      </ul>
      <RequestCounts r={r.requests} verb={verb} />
      {r.sitesWithoutUnit.length > 0 && <p className="micro">مواقع تبقى دون وحدة مسؤولة: {r.sitesWithoutUnit.join('، ')}</p>}
      {!!r.keptUnits && (
        <p className="micro" data-testid="start-fresh-kept">
          تبقى {n(r.keptUnits)} وحدة لا تُحذف{r.keptSample?.length ? ': ' + r.keptSample.slice(0, 6).map((k) => `«${k.name}» (${k.reason})`).join('؛ ') + (r.keptUnits > 6 ? '…' : '') : ''}
        </p>
      )}
    </div>
  );
}

/** «حذف الوحدات»: chosen units with their branches, or every unit that may go (ADR-126). */
function UnitDeletion() {
  const app = useApp();
  const [read, setRead] = useState<StartFreshUnit[] | null>(null);
  const [source, setSource] = useState<StartFreshHrSource | null>(null);
  const [stopHr, setStopHr] = useState(false);
  const units = useMemo(() => read && unitsToChoose(read, stopHr), [read, stopHr]);
  const [mode, setMode] = useState<'chosen' | 'all'>('chosen');
  const [chosen, setChosen] = useState<string[]>([]);
  const [query, setQuery] = useState('');
  const [onlyDeletable, setOnlyDeletable] = useState(true);
  const [preview, setPreview] = useState<StartFreshUnitsResult | null>(null);
  const [done, setDone] = useState<StartFreshUnitsResult | null>(null);
  const [busy, setBusy] = useState(false);
  const load = () => api.startFreshUnits().then((r) => (setRead(r.units), setSource(r.hrSource))).catch((e: Error) => (setRead([]), app.toast(e.message)));
  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  const all = useMemo(() => byId(units ?? []), [units]);
  const shown = useMemo(() => searchUnits(units ?? [], query, onlyDeletable), [units, query, onlyDeletable]);
  const selection = useMemo(() => selectionOf(units ?? [], chosen), [units, chosen]);
  const deletableBranches = useMemo(() => (units ?? []).filter((u) => u.branchDeletable).length, [units]);
  const body = { ...(mode === 'all' ? { all: true } : { unitIds: chosen }), ...(stopHr ? { stopHr } : {}) };
  const reset = () => (setPreview(null), setDone(null));
  const toggle = (id: string) => (reset(), setChosen((c) => (c.includes(id) ? c.filter((x) => x !== id) : [...c, id])));

  const runPreview = async () => {
    setBusy(true);
    try {
      setDone(null);
      setPreview(await api.previewUnitDeletion(body));
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const runDelete = async (reason: string) => {
    setBusy(true);
    try {
      const r = await api.deleteUnits({ ...body, reason, confirm: CONFIRM_WORDS });
      setDone(r);
      setPreview(null);
      setChosen([]);
      app.toast('حُذفت ' + r.units + ' وحدة مع ما يتبعها');
      void load();
      app.bump();
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card padding start-fresh" data-testid="start-fresh-units">
      <h2>حذف الوحدات</h2>
      <p className="micro muted" style={{ margin: '8px 0 12px' }}>
        تُحذف الوحدة مع كل الوحدات تحتها، ومعها الأشخاص الذين لا ينتمون إلا إليها (حساباتهم وصلاحياتهم)، وتمركزها ومناطق انتشارها وروابط مواقعها،
        وكل طلب يخصها. يُحذف ما أُضيف في «تمركز»، وما أوقفته المزامنة لأنه لم يعد في الموارد البشرية؛ أما ما زال فيها فيُحذف مع إيقاف مصدرها.
        ولا تُحذف الوحدة الجذرية للتهيئة الأولى. <b>لا رجوع عن الحذف</b>: خذ نسخة احتياطية قبله.
      </p>
      <fieldset className="start-fresh-mode">
        <legend className="micro">ما يُحذف</legend>
        <label className="check-label">
          <input type="radio" name="fresh-mode" checked={mode === 'chosen'} onChange={() => (reset(), setMode('chosen'))} data-testid="start-fresh-mode-chosen" /> وحدات أختارها مع فروعها
        </label>
        <label className="check-label">
          <input type="radio" name="fresh-mode" checked={mode === 'all'} onChange={() => (reset(), setMode('all'))} data-testid="start-fresh-mode-all" /> كل الوحدات القابلة للحذف
          <span className="pill">{units ? n(deletableBranches) : '…'}</span>
        </label>
      </fieldset>
      {read && hrHolds(read) && <StopHr source={source} on={stopHr} set={(on) => (reset(), setChosen([]), setStopHr(on))} />}
      {mode === 'chosen' && (
        <>
          <div className="flex" style={{ gap: 10, flexWrap: 'wrap', margin: '10px 0' }}>
            <input type="search" value={query} onChange={(e) => setQuery(e.target.value)} placeholder="ابحث باسم الوحدة أو رمزها…" aria-label="ابحث عن وحدة"
              style={{ flex: '1 1 220px' }} data-testid="start-fresh-search" />
            <label className="check-label">
              <input type="checkbox" checked={onlyDeletable} onChange={(e) => setOnlyDeletable(e.target.checked)} /> القابلة للحذف فقط
            </label>
          </div>
          {units === null && <p className="micro muted">جارٍ تحميل الوحدات…</p>}
          {units && !shown.length && (
            <p className="micro muted" data-testid="start-fresh-none">{onlyDeletable ? 'لا توجد وحدة قابلة للحذف' + (query ? ' تطابق البحث' : '') + '. ألغِ «القابلة للحذف فقط» لترى السبب لكل وحدة.' : 'لا وحدة تطابق البحث.'}</p>
          )}
          <ul className="start-fresh-units" data-testid="start-fresh-unit-list">
            {shown.map((u) => (
              <li key={u.id} className={u.branchDeletable ? '' : 'blocked'}>
                <label className="check-label">
                  <input type="checkbox" checked={chosen.includes(u.id)} disabled={!u.branchDeletable} onChange={() => toggle(u.id)} data-unit={u.code} />
                  <span>
                    <b>{u.name}</b> <span className="latin tiny muted">{u.code}</span>
                    {u.source === 'HR' && <span className="pill">{u.status === 'RETIRED' ? 'موارد بشرية · موقوفة' : 'موارد بشرية'}</span>}
                    <small className="muted" style={{ display: 'block' }}>{pathOf(u, all)}</small>
                    {!u.branchDeletable && <small className="error-text" style={{ display: 'block', margin: 0 }}>{u.refusal ?? 'تحتها وحدة لا تُحذف.'}</small>}
                  </span>
                </label>
              </li>
            ))}
          </ul>
          {chosen.length > 0 && (
            <p className="micro" data-testid="start-fresh-selection">
              المختار: {chosen.map((id) => all.get(id)?.name).join('، ')} — <b>{n(selection.ids.size)}</b> وحدة مع فروعها
              {' '}<button type="button" className="text-link" onClick={() => (reset(), setChosen([]))}>إلغاء الاختيار</button>
            </p>
          )}
        </>
      )}
      <button className="button" disabled={busy || (mode === 'chosen' && !chosen.length)} onClick={runPreview} data-testid="start-fresh-units-preview-btn" style={{ marginTop: 8 }}>
        {busy ? 'جارٍ العمل… قد يستغرق دقيقة' : 'معاينة الحذف'}
      </button>
      {preview && <UnitsOutcome r={preview} done={false} />}
      {preview && preview.units > 0 && <Confirm label="حذف نهائي للوحدات" busy={busy} onConfirm={runDelete} testid="start-fresh-units" />}
      {done && <UnitsOutcome r={done} done />}
    </section>
  );
}

/** «حذف نهائي» on a unit's own page (owner, 17 Dec 2026; ADR-136): the same deletion for this unit and everything under it. */
export function DeleteUnitDialog({ unit, onClose, onDeleted }: { unit: { id: string; name: string }; onClose: () => void; onDeleted: () => void }) {
  const app = useApp();
  const [at, setAt] = useState<StartFreshUnit | null>(null);
  const [source, setSource] = useState<StartFreshHrSource | null>(null);
  const [stopHr, setStopHr] = useState(false);
  const [preview, setPreview] = useState<StartFreshUnitsResult | null>(null);
  const [done, setDone] = useState<StartFreshUnitsResult | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    api.startFreshUnits().then((r) => (setAt(r.units.find((u) => u.id === unit.id) ?? null), setSource(r.hrSource))).catch((e: Error) => setError(e.message));
  }, [unit.id]);
  const withHr = !!at && !at.branchDeletable && at.branchDeletableWithHr;
  const body = { unitIds: [unit.id], ...(stopHr ? { stopHr } : {}) };
  const run = (work: () => Promise<void>) => {
    setBusy(true);
    setError('');
    work().catch((e: Error) => setError(e.message)).finally(() => setBusy(false));
  };
  const close = () => (done ? onDeleted() : onClose());
  return (
    <Dialog open onClose={close} className="large-dialog start-fresh-dialog">
      <DialogHead eyebrow="حذف نهائي" title={'حذف «' + unit.name + '» وكل ما يتبعها'} small="الوحدات تحتها، ومستخدموها الذين لا ينتمون إلى غيرها، وطلباتها وتمركزها." onClose={close} />
      <div className="dialog-content start-fresh" data-testid="delete-unit-dialog">
        {!at && !error && <p className="micro muted">جارٍ التحقق…</p>}
        {at && !at.branchDeletable && !withHr && <div className="note red">{at.refusal ?? 'تحتها وحدة لا تُحذف.'}</div>}
        {withHr && !done && <StopHr source={source} on={stopHr} set={(on) => (setPreview(null), setStopHr(on))} />}
        {at && (at.branchDeletable || withHr) && !done && (
          <>
            <p className="micro muted"><b>لا رجوع عن الحذف</b>: خذ نسخة احتياطية قبله. المعاينة لا تغيّر شيئاً.</p>
            <button className="button" disabled={busy || (withHr && !stopHr)} data-testid="delete-unit-preview"
              onClick={() => run(async () => setPreview(await api.previewUnitDeletion(body)))}>
              {busy ? 'جارٍ العمل… قد يستغرق دقيقة' : 'معاينة الحذف'}
            </button>
          </>
        )}
        {preview && !done && <UnitsOutcome r={preview} done={false} />}
        {preview && !done && (
          <Confirm label="حذف نهائي للوحدة" busy={busy} testid="delete-unit"
            onConfirm={(reason) => run(async () => {
              const r = await api.deleteUnits({ ...body, reason, confirm: CONFIRM_WORDS });
              setDone(r);
              app.toast('حُذفت ' + r.units + ' وحدة مع ما يتبعها');
            })} />
        )}
        {done && <UnitsOutcome r={done} done />}
        {error && <div className="error-text" role="alert">{error}</div>}
      </div>
      <div className="dialog-actions"><button className="button" onClick={close}>{done ? 'تم' : 'إغلاق'}</button></div>
    </Dialog>
  );
}

/** «حذف جميع الطلبات»: every request of every kind; what they put in force stays (ADR-126). */
function RequestDeletion() {
  const app = useApp();
  const [preview, setPreview] = useState<StartFreshRequestsResult | null>(null);
  const [done, setDone] = useState<StartFreshRequestsResult | null>(null);
  const [busy, setBusy] = useState(false);
  const total = (r: StartFreshRequests) => r.restationing + r.other + r.access + (r.siteDeletion ?? 0);
  const runPreview = async () => {
    setBusy(true);
    try {
      setDone(null);
      setPreview(await api.previewRequestDeletion());
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const runDelete = async (reason: string) => {
    setBusy(true);
    try {
      const r = await api.deleteAllRequests({ reason, confirm: CONFIRM_WORDS });
      setDone(r);
      setPreview(null);
      app.toast('حُذفت جميع الطلبات (' + total(r) + ')');
      app.bump();
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="card padding start-fresh" data-testid="start-fresh-requests">
      <h2>حذف جميع الطلبات</h2>
      <p className="micro muted" style={{ margin: '8px 0 12px' }}>
        يحذف كل الطلبات بكل أنواعها — إعادة التمركز، مناطق الانتشار، تحديد المواقع، طلبات الصلاحية، الحجوزات وطلبات حذف المواقع — مع مراحلها وقراراتها
        ومهامها وتوقيعاتها ومرفقاتها وإشعاراتها. ما نفّذته الطلبات المعتمدة يبقى: التمركز الساري يبقى تصحيحاً يذكر رقم الطلب المحذوف، ومنطقة الانتشار
        السارية تبقى، والحجز يبقى دون طلبه. لحذف طلب واحد افتحه واضغط «حذف الطلب نهائياً». <b>لا رجوع عن الحذف.</b>
      </p>
      <button className="button" disabled={busy} onClick={runPreview} data-testid="start-fresh-requests-preview-btn">معاينة الحذف</button>
      {preview && (
        <div className="note red" data-testid="start-fresh-requests-preview">
          <b>معاينة دقيقة: نُفّذ الحذف ثم تُراجع عنه، فلم يتغير شيء بعد</b>
          <RequestCounts r={preview} verb="يُحذف" />
        </div>
      )}
      {preview && total(preview) > 0 && <Confirm label="حذف جميع الطلبات نهائياً" busy={busy} onConfirm={runDelete} testid="start-fresh-requests" />}
      {preview && total(preview) === 0 && <p className="micro muted">لا توجد طلبات.</p>}
      {done && (
        <div className="note" data-testid="start-fresh-requests-done">
          <b>تم الحذف</b>
          <RequestCounts r={done} verb="حُذف" />
        </div>
      )}
    </section>
  );
}

/** «البدء من جديد» in «إعدادات النظام» (owner, 30 Nov 2026; ADR-126). */
export function StartFresh() {
  return (
    <>
      <UnitDeletion />
      <RequestDeletion />
    </>
  );
}
