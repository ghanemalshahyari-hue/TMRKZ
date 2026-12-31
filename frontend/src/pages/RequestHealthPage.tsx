import { useEffect, useRef, useState } from 'react';
import { api } from '../api/client';
import type { OrgBranch, RequestFamily, RequestHealthDiagnosis, RequestHealthRow, RequestHealthSummary, RequestStatus, RequestStep, RestationingState, StepDirection } from '../api/types';
import { UnitTree } from '../components/tree/UnitTree';
import type { TreeSource } from '../components/tree/tree';
import { Dialog, DialogHead, Heading, Icon, KeyValue, StatusPill } from '../components/ui';
import { StatePill } from '../components/workspace/StatePill';
import { useApp } from '../lib/app';
import { fullTime } from '../lib/dates';
import { permissionName } from '../lib/labels';
import { FAMILY_NAME, HEALTH_LABEL, peopleLine, waitingLine } from '../lib/requestAdmin';

const units: TreeSource<OrgBranch> = {
  roots: () => api.orgRoots(),
  children: (id) => api.orgChildren(id),
  search: (q, signal) =>
    api.orgSearch(q, signal).then((r) => r.map((o) => ({ item: o, path: (o.path ?? []).map((x) => x.name).join(' ‹ '), trail: (o.path ?? []).map((x) => x.id), chain: o.path ?? [] }))),
};

function State({ family, state }: { family: RequestFamily; state: string }) {
  return family === 'STATIONING' ? <StatePill state={state as RestationingState} /> : <StatusPill status={state as RequestStatus} />;
}

/**
 * «توجيه إلى جهة»: a unit from the hierarchy, who would decide there, and why. The server says who decides before anything is
 * saved, refuses a unit where nobody can, and never lets whoever directs a request decide it.
 */
function DirectStep({ request, step, onDone, onCancel }: { request: RequestHealthDiagnosis; step: RequestStep; onDone: (d: RequestHealthDiagnosis) => void; onCancel: () => void }) {
  const app = useApp();
  const [unit, setUnit] = useState<{ id: string; name: string } | null>(null);
  const [there, setThere] = useState<StepDirection | null>(null);
  const [error, setError] = useState('');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const asked = useRef('');

  const choose = async (u: { id: string; name: string }) => {
    asked.current = u.id;
    setUnit({ id: u.id, name: u.name });
    setThere(null);
    setError('');
    try {
      const d = await api.requestDirection(request.id, step.id, u.id);
      if (asked.current === u.id) setThere(d);
    } catch (e) {
      if (asked.current === u.id) setError((e as Error).message);
    }
  };
  const here = unit && step.unit?.id === unit.id;
  const save = async () => {
    if (!unit) return;
    setBusy(true);
    setError('');
    try {
      const d = await api.directRequest(request.id, { stepId: step.id, unitId: unit.id, reason: reason.trim() });
      app.toast('وُجّه الطلب ' + request.number + ' إلى «' + unit.name + '»');
      onDone(d);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="rq-direct" data-testid="direct-step">
      <div className="rq-direct-tree">
        <b>اختر الجهة من الشجرة الهرمية</b>
        <UnitTree source={units} label="الجهات" searchLabel="بحث عن جهة" search="اسم الجهة أو رمزها…" selected={unit?.id ?? null} openSingleRoot onSelect={choose} testId="direct-tree" />
      </div>
      <div className="rq-direct-form">
        {!unit && <p className="muted">اختر الجهة التي تقرر خطوة «{step.name}»؛ يظهر هنا من يقررها فيها قبل أن توجّه الطلب.</p>}
        {unit && (
          <>
            <KeyValue k="الجهة المختارة" v={unit.name} />
            {here ? <div className="note">الطلب عند هذه الجهة الآن.</div>
              : there?.ok ? <KeyValue k="من يقرر فيها" v={<b data-testid="direct-people">{peopleLine(there.people)}</b>} />
              : there ? <div className="note red" role="alert" data-testid="direct-nobody">{there.message} امنح الصفة لمعتمد فيها أولاً، أو اختر جهة أخرى.</div>
              : !error && <p className="muted">جارٍ معرفة من يقرر في هذه الجهة…</p>}
          </>
        )}
        <label className="field">
          <span>سبب التوجيه</span>
          <textarea rows={3} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} placeholder="يظهر لمقدم الطلب ولمعتمد الجهة، ويُحفظ في السجل" data-testid="direct-reason" />
        </label>
        {error && <div className="note red" role="alert">{error}</div>}
        <div className="flex" style={{ gap: 8 }}>
          <button type="button" className="button primary" disabled={busy || here || !there?.ok || reason.trim().length < 5} onClick={() => void save()} data-testid="direct-save">
            {unit ? 'توجيه إلى «' + unit.name + '»' : 'توجيه'}
          </button>
          <button type="button" className="button" onClick={onCancel}>إلغاء</button>
        </div>
      </div>
    </div>
  );
}

/** Back to the unit the step's own route names. */
function ReturnStep({ request, step, onDone, onCancel }: { request: RequestHealthDiagnosis; step: RequestStep; onDone: (d: RequestHealthDiagnosis) => void; onCancel: () => void }) {
  const app = useApp();
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const save = async () => {
    setBusy(true);
    try {
      const d = await api.directRequest(request.id, { stepId: step.id, unitId: null, reason: reason.trim() });
      app.toast('عاد الطلب ' + request.number + ' إلى مساره الأصلي');
      onDone(d);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="rq-direct-form">
      <label className="field">
        <span>سبب الإرجاع إلى {step.home ? '«' + step.home.name + '»' : 'المسار الأصلي'}</span>
        <textarea rows={2} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} />
      </label>
      {error && <div className="note red" role="alert">{error}</div>}
      <div className="flex" style={{ gap: 8 }}>
        <button type="button" className="button primary" disabled={busy || reason.trim().length < 5} onClick={() => void save()}>إرجاع إلى الجهة الأصلية</button>
        <button type="button" className="button" onClick={onCancel}>إلغاء</button>
      </div>
    </div>
  );
}

/** One open step: the unit it waits at, who can decide it there, and what the administrator may do about it. */
function OpenStep({ request, step, onDone }: { request: RequestHealthDiagnosis; step: RequestStep; onDone: (d: RequestHealthDiagnosis) => void }) {
  const [doing, setDoing] = useState<'direct' | 'back' | null>(null);
  const done = (d: RequestHealthDiagnosis) => (setDoing(null), onDone(d));
  return (
    <div className="rq-step" data-testid="open-step">
      <h3>الخطوة المنتظرة: {step.name}</h3>
      <KeyValue k="عند الجهة" v={<b data-testid="step-unit">{waitingLine(step)}</b>} />
      <KeyValue k="من يستطيع القرار الآن" v={step.people.length ? peopleLine(step.people) : <span style={{ color: 'var(--red)' }}>{step.problemText}</span>} />
      {step.since && <KeyValue k="تنتظر منذ" v={fullTime(step.since)} />}
      {doing === null && (
        <div className="flex" style={{ gap: 8, marginTop: 10, flexWrap: 'wrap' }}>
          <button type="button" className={'button' + (step.problem ? ' primary' : '')} onClick={() => setDoing('direct')} data-testid="direct-open">توجيه إلى جهة</button>
          {step.directed && <button type="button" className="button" onClick={() => setDoing('back')}>إرجاع إلى الجهة الأصلية</button>}
        </div>
      )}
      {doing === 'direct' && <DirectStep request={request} step={step} onDone={done} onCancel={() => setDoing(null)} />}
      {doing === 'back' && <ReturnStep request={request} step={step} onDone={done} onCancel={() => setDoing(null)} />}
    </div>
  );
}

function RequestDialog({ request, onChange, onClose }: { request: RequestHealthDiagnosis; onChange: (d: RequestHealthDiagnosis) => void; onClose: () => void }) {
  const tone = request.health === 'STUCK' ? 'red' : request.health === 'WARNING' ? 'orange' : '';
  return (
    <Dialog open onClose={onClose} className="large-dialog">
      <DialogHead title={'الطلب ' + request.number} small={FAMILY_NAME[request.family] + ' — ' + request.title} onClose={onClose} />
      <div className="dialog-content rq-dialog" data-testid="rh-diagnosis">
        <div className={'note ' + tone}><b>{HEALTH_LABEL[request.health][0]}:</b> <span data-code={request.reason.code}>{request.reason.message}</span></div>
        <KeyValue k="الوحدة الطالبة" v={request.requestingUnit ?? '—'} />
        <KeyValue k="الحالة" v={<State family={request.family} state={request.state} />} />
        <KeyValue k="آخر تحديث" v={fullTime(request.updatedAt)} />
        {request.steps.map((s) => <OpenStep key={s.id + (s.unit?.id ?? '')} request={request} step={s} onDone={onChange} />)}
        {request.reason.code === 'HIERARCHY_CHANGED' && <p className="muted">يعيد مقدم الطلب إرساله من صفحته فيُبنى مساره على الهيكل الحالي؛ ثم يمكن توجيهه إن لزم.</p>}
        {request.repairs.map((r) => (
          <p key={r.code} className="rq-repair"><b>{r.label}</b> — {r.why} {r.endpoint.startsWith('/#') && <a href={r.endpoint.slice(1)}>فتح إدارة الصلاحيات</a>}</p>
        ))}
        {request.stages.length > 0 && (
          <>
            <h3 style={{ marginTop: 16 }}>مسار الطلب</h3>
            <ol className="rh-stages">
              {request.stages.map((s) => (
                <li key={s.position} data-decided={s.decided}>
                  <span className="rh-stage-icon"><Icon name={s.decided ? 'check' : 'clock'} /></span>
                  <span className="rh-stage-text">
                    <b>{s.label}</b>
                    <small className="muted">
                      {[s.permission ? permissionName(s.permission) : null, s.mark === 'SKIPPED' ? 'تم التجاوز لعدم وجود معتمد عند الإرسال' : s.decidedAt ? 'قُررت في ' + fullTime(s.decidedAt) : null].filter(Boolean).join(' · ')}
                    </small>
                  </span>
                </li>
              ))}
            </ol>
          </>
        )}
        {request.outboxFailed.length > 0 && (
          <>
            <h3 style={{ marginTop: 14 }}>أحداث لم تُرسل</h3>
            <ul className="rh-outbox">
              {request.outboxFailed.map((e) => <li key={e.eventId}><small className="muted">{fullTime(e.createdAt ?? request.updatedAt)} · محاولات {e.attempts} · {e.lastError}</small></li>)}
            </ul>
          </>
        )}
      </div>
    </Dialog>
  );
}

/**
 * «إدارة الطلبات» (owner, 28 Dec 2026; ADR-143), first «صحة الطلبات» (20 Nov 2026): every open request of the three kinds, what is
 * stuck first with the reason in plain words, and directing one to a unit chosen from the hierarchy. It never decides a request.
 */
export function RequestHealthPage() {
  const app = useApp();
  const [summary, setSummary] = useState<RequestHealthSummary | null>(null);
  const [q, setQ] = useState('');
  const [health, setHealth] = useState<'' | RequestHealthRow['health']>('');
  const [family, setFamily] = useState<'' | RequestFamily>('');
  const [rows, setRows] = useState<RequestHealthRow[] | null>(null);
  const [picked, setPicked] = useState<RequestHealthDiagnosis | null>(null);
  const [busy, setBusy] = useState(false);

  const load = () => {
    // the list looks again at every open request, so the numbers read after it are those of the same moment
    api.requestHealthSearch({ q, health: health || undefined })
      .then(setRows).catch((e: Error) => (setRows([]), app.toast(e.message)))
      .finally(() => void api.requestHealthSummary().then(setSummary).catch(() => setSummary(null)));
  };
  useEffect(load, [app.revision, health]); // eslint-disable-line react-hooks/exhaustive-deps
  const open = async (id: string) => {
    setBusy(true);
    try { setPicked(await api.requestHealthDiagnose(id)); }
    catch (e) { app.toast((e as Error).message); }
    finally { setBusy(false); }
  };
  const shown = rows?.filter((r) => !family || r.family === family);
  const counts: [string, number, string, RequestHealthRow['health']][] = summary
    ? [['عالق', summary.stuck, 'red', 'STUCK'], ['متأخر', summary.warning, 'orange', 'WARNING'], ['عند مقدم الطلب', summary.waitingRequester, '', 'WAITING_REQUESTER'], ['يسير', summary.healthy, 'green', 'HEALTHY']]
    : [];

  return (
    <section data-testid="request-health">
      <Heading
        title="إدارة الطلبات"
        description="الطلب ينتظر عند الجهة لا عند شخص: يقرره من يحمل الصفة فيها، ويصل إلى من يُضاف إليها لاحقاً. وإن علق طلب فوجّهه إلى جهة أخرى من الشجرة الهرمية."
        actions={<button type="button" className="button" onClick={load}>تحديث</button>}
      />
      <div className="rq-counts">
        {counts.map(([label, n, tone, key]) => (
          <button key={key} type="button" className={'rh-chip ' + tone} aria-pressed={health === key} onClick={() => setHealth(health === key ? '' : key)} data-testid={'rq-count-' + key}>
            <b>{n.toLocaleString('ar-AE')}</b><small>{label}</small>
          </button>
        ))}
      </div>
      <section className="card padding" style={{ marginTop: 14 }}>
        <form className="rq-filter" onSubmit={(e) => (e.preventDefault(), load())}>
          <input aria-label="بحث برقم الطلب أو الوحدة" value={q} onChange={(e) => setQ(e.target.value)} placeholder="رقم الطلب أو الوحدة الطالبة" />
          <select value={family} onChange={(e) => setFamily(e.target.value as '' | RequestFamily)} aria-label="نوع الطلب">
            <option value="">كل الأنواع</option>
            {(Object.keys(FAMILY_NAME) as RequestFamily[]).map((f) => <option key={f} value={f}>{FAMILY_NAME[f]}</option>)}
          </select>
          <select value={health} onChange={(e) => setHealth(e.target.value as '' | RequestHealthRow['health'])} aria-label="وضع الطلب">
            <option value="">كل الأوضاع</option>
            {(Object.keys(HEALTH_LABEL) as RequestHealthRow['health'][]).map((h) => <option key={h} value={h}>{HEALTH_LABEL[h][0]}</option>)}
          </select>
          <button type="submit" className="button">بحث</button>
        </form>
        <div className="rq-table">
          <table className="data-table">
            <thead><tr><th>الطلب</th><th>الوحدة الطالبة</th><th>الوضع</th><th>ينتظر عند</th><th>السبب</th><th></th></tr></thead>
            <tbody>
              {shown?.length === 0 && <tr><td colSpan={6} className="muted">لا توجد طلبات مفتوحة بهذه الشروط.</td></tr>}
              {shown?.map((r) => (
                <tr key={r.id} data-testid="rh-row" data-health={r.health} data-number={r.number}>
                  <td><b>{r.number}</b><br /><small className="muted">{r.title}</small></td>
                  <td>{r.requestingUnit}</td>
                  <td><span className={'pill ' + HEALTH_LABEL[r.health][1]}>{HEALTH_LABEL[r.health][0]}</span></td>
                  <td>{r.waitingAt ?? '—'}{r.directed && <><br /><small className="muted">وُجّه إليها</small></>}</td>
                  <td className="micro">{r.reasonText}</td>
                  <td><button type="button" className="button small" disabled={busy} onClick={() => void open(r.id)} data-testid="rq-open">فتح</button></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </section>
      {summary && (summary.outboxFailed > 0 || summary.peopleWithoutLocalUnit > 0) && (
        <p className="micro muted" style={{ marginTop: 10 }}>
          {[summary.outboxFailed > 0 ? 'أحداث تمركز لم تُرسل: ' + summary.outboxFailed.toLocaleString('ar-AE') : null,
            summary.peopleWithoutLocalUnit > 0 ? 'مستخدمون بلا وحدة: ' + summary.peopleWithoutLocalUnit.toLocaleString('ar-AE') : null].filter(Boolean).join(' · ')}
        </p>
      )}
      {picked && <RequestDialog key={picked.id} request={picked} onChange={(d) => (setPicked(d), load())} onClose={() => setPicked(null)} />}
    </section>
  );
}

export default RequestHealthPage;
