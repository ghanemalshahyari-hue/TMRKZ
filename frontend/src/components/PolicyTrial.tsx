import { useEffect, useRef, useState } from 'react';
import { api, type StationingRouteRow, type StationingRouteTry } from '../api/client';
import type { DirectoryInspectResult, DirectoryPlacement, IntegrationView, StationingPolicyValues } from '../api/types';
import { useApp } from '../lib/app';
import { directoryFromSaved, directoryProblem, mappedValue, type DirectoryForm } from '../lib/integrationSettings';
import { CREATABLE_PURPOSES, PURPOSE_TITLE, type Purpose } from '../lib/requestPurpose';
import { DirectoryVariables } from './DirectoryVariables';
import { OrgPicker } from './studio/PlacePicker';
import '../pages/workflowStudio.css';
import './policyTrial.css';

type Chosen = { id: string; name: string; mainId?: string };
const NO_STAGES = { unitOperations: false, finalByPermission: false, fyiBeforeActivation: false };
const BY = { NUMBER: 'بالرقم', NAME: 'بالاسم', NEAR: 'باسم قريب منه' } as const;

/**
 * Two cards beside «مسار الاعتماد» (owner, 31 Dec 2026; ADR-164): the person's own data from the directory with the variable of each
 * field chosen by them, and a request tried from a unit — who decides each step, and where it would stop. Neither sends a request.
 */
export function PolicyTrial({ routing, stages }: { routing: StationingPolicyValues['routing']; stages: StationingPolicyValues['approvalStages'] }) {
  const app = useApp();
  const [unit, setUnit] = useState<Chosen | null>(null);
  const [asked, setAsked] = useState(0);
  const mine = app.me?.primaryOrg;
  const from = unit ?? (mine ? { id: mine.id, name: mine.name } : null);
  return (
    <>
      <DirectoryCard onTry={(u) => (setUnit(u), setAsked((n) => n + 1))} />
      <RequestCard routing={routing} stages={stages} unit={from} asked={asked} onUnit={setUnit} />
    </>
  );
}

function DirectoryCard({ onTry }: { onTry: (u: Chosen) => void }) {
  const app = useApp();
  const [view, setView] = useState<IntegrationView | null>(null);
  const [form, setForm] = useState<DirectoryForm | null>(null);
  const [login, setLogin] = useState('');
  const [password, setPassword] = useState('');
  const [found, setFound] = useState<DirectoryInspectResult | null>(null);
  const [place, setPlace] = useState<DirectoryPlacement | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const wanted = useRef(0);
  const inForce = (v: IntegrationView) => directoryFromSaved((v.saved ?? v.env) as never);
  useEffect(() => {
    api.integrationDirectory().then((v) => (setView(v), setForm(inForce(v)))).catch((e: Error) => setError(e.message));
  }, []);
  const ready = !!view && view.source !== 'NONE' && !!form;
  const stored = !!((view?.saved ?? view?.env) as { bindPasswordSet?: boolean } | null)?.bindPasswordSet;
  const problem = ready ? directoryProblem(form, stored) : '';
  const read = (key: keyof DirectoryForm) => (form && found?.ok ? mappedValue(found.attributes, key, String(form[key] ?? '')) : null);
  const stated = { unitId: read('unitIdAttribute'), unitName: read('unitNameAttribute'), mainUnitId: read('mainUnitIdAttribute'), mainUnitName: read('mainUnitNameAttribute') };
  const key = found?.ok ? JSON.stringify(stated) : '';
  useEffect(() => {
    const ticket = ++wanted.current;
    setPlace(null);
    if (key) api.directoryPlacement(JSON.parse(key)).then((p) => ticket === wanted.current && setPlace(p)).catch((e: Error) => ticket === wanted.current && setError(e.message));
  }, [key]);
  const act = async (fn: () => Promise<void>) => {
    setBusy(true);
    setError('');
    try {
      await fn();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const pull = () => act(async () => {
    setFound(null);
    const r = await api.inspectIntegrationDirectory(form!, login.trim(), password);
    // with a service account the entry is read whatever was typed: the password is then tried by itself, once
    if (r.ok && r.step !== 'FOUND_OTHERWISE' && form!.bindDn.trim()) {
      const signed = await api.testIntegrationDirectory(form!, login.trim(), password);
      if (!signed.ok) return setFound({ ...r, ok: false, message: signed.message, attributes: [] });
    }
    setFound(r);
  });
  const save = () => act(async () => {
    const v = await api.saveIntegrationDirectory(form!);
    setView(v);
    setForm(inForce(v));
    const r = await api.refreshDirectoryPeople(login.trim() || undefined, password || undefined);
    app.toast('حُفظ الاختيار وحُدّث ' + r.updated + ' من ' + r.total);
  });
  const placed = place?.line[0];
  return (
    <section className="card rs-form pt-card" data-testid="trial-directory">
      <h3>جرّب ببياناتك من الدخول (LDAP)</h3>
      <small className="muted">اكتب رقم المستخدم وكلمة المرور، فيُسحب كل ما في الدليل عنك، وتختار أنت المتغير لكل خانة. كلمة المرور لا تُحفظ.</small>
      {view && view.source === 'NONE' && <div className="note orange">الدليل المؤسسي غير مهيأ بعد. اكتب عنوانه أولاً في «الإعدادات»، «إعدادات التكامل».</div>}
      {ready && (
        <form className="pt-login" onSubmit={(e) => (e.preventDefault(), void pull())}>
          <label>رقم المستخدم<input dir="ltr" autoComplete="off" value={login} onChange={(e) => setLogin(e.target.value)} /></label>
          <label>كلمة المرور<input type="password" dir="ltr" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} /></label>
          <button className="button primary" data-testid="trial-pull" disabled={busy || !!problem || !login.trim() || !password}>{busy ? 'جارٍ السحب…' : 'اسحب بياناتي'}</button>
        </form>
      )}
      {(error || problem) && <p className="error-text" role="alert">{error || problem}</p>}
      {found && !found.ok && <div className="note red" data-testid="trial-refused">{found.message}</div>}
      {found?.ok && form && (
        <>
          {found.step === 'FOUND_OTHERWISE' && <div className="note orange">{found.message}</div>}
          <div className="pt-place" data-testid="trial-place">
            <b>أين يضعك البرنامج بهذا الاختيار؟</b>
            {!place ? <span className="muted">…</span> : (
              <dl>
                <dt>الوحدة الرئيسية</dt>
                <dd>{place.main ? <>✓ {place.main.name} <small className="muted">({BY[place.main.by]})</small></>
                  : <span className="int-missing">{stated.mainUnitId || stated.mainUnitName ? 'لا توجد في تمركز وحدة واحدة بهذا الرقم أو الاسم: ' + [stated.mainUnitId, stated.mainUnitName].filter(Boolean).join(' — ') : 'لم يُقرأ رقمها ولا اسمها: اختر متغيرها أدناه'}</span>}</dd>
                <dt>الوحدة الفرعية</dt>
                <dd>{place.unit ? <>✓ {place.unit.name} <small className="muted">({BY[place.unit.by]})</small></>
                  : <span className={place.main ? 'muted' : 'int-missing'}>{stated.unitName || stated.unitId ? 'غير موجودة في تمركز: ' + (stated.unitName ?? stated.unitId) + (place.main ? '. تُعد في الوحدة الرئيسية نفسها' : '') : 'لم تُقرأ: اختر متغيرها أدناه'}</span>}</dd>
              </dl>
            )}
            {placed && (
              <button type="button" className="button primary" data-testid="trial-from-here" onClick={() => onTry({ id: placed.id, name: placed.name, mainId: place!.main?.id })}>
                جرّب طلباً من «{placed.name}»
              </button>
            )}
          </div>
          <DirectoryVariables form={form} saved={inForce(view!)} variables={found.attributes} busy={busy || !!problem} onPick={(p) => setForm({ ...form, ...p })} onSave={() => void save()} refreshes />
        </>
      )}
    </section>
  );
}

const STOPS = {
  NO_HOLDER: 'لا أحد يحمل هذه الصلاحية لهذه الوحدة. أضف من يحملها من «إدارة الصلاحيات».',
  ONLY_ME: 'مقدم الطلب وحده يحملها، ولا أحد يعتمد طلبه بنفسه. أضف شخصاً آخر من «إدارة الصلاحيات».',
  ALL_AWAY: 'كل من يحملها غير متاح الآن، فينتظر الطلب حتى يعود أحدهم أو يُوجَّه.',
} as const;

function RequestCard({ routing, stages, unit, asked, onUnit }: {
  routing: StationingPolicyValues['routing'];
  stages: StationingPolicyValues['approvalStages'];
  unit: Chosen | null;
  /** raised when the first card asks for a try */
  asked: number;
  onUnit: (u: Chosen | null) => void;
}) {
  const [purpose, setPurpose] = useState<Purpose>('RESTATIONING');
  const [routes, setRoutes] = useState<StationingRouteRow[]>([]);
  const [mine, setMine] = useState(true);
  const [picking, setPicking] = useState(false);
  const [tried, setTried] = useState<StationingRouteTry | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const card = useRef<HTMLElement>(null);
  const wanted = useRef(0);
  useEffect(() => {
    api.stationingRoutes().then((r) => setRoutes(r.routes)).catch((e: Error) => setError(e.message));
  }, []);
  // a type with a path of its own in «مسار الموافقات» does not follow the policy's route
  const own = routes.find((r) => r.purpose === purpose)?.published ?? null;
  const tryIt = async () => {
    if (!unit) return;
    const ticket = ++wanted.current;
    setBusy(true);
    setError('');
    try {
      const r = await api.tryStationingRoute(purpose, {
        routing: own?.routing ?? routing, stages: own?.stages ?? stages ?? NO_STAGES, orgId: unit.id, mainId: unit.mainId, mine, policy: !own,
      });
      if (ticket === wanted.current) setTried(r);
    } catch (e) {
      if (ticket === wanted.current) setError((e as Error).message);
    } finally {
      if (ticket === wanted.current) setBusy(false);
    }
  };
  useEffect(() => {
    wanted.current++; // an answer to what was chosen before no longer counts
    setBusy(false);
    setTried(null);
  }, [routing, stages, purpose, mine, unit?.id, unit?.mainId, own]);
  useEffect(() => {
    if (!asked) return;
    setPicking(false);
    void tryIt();
    card.current?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [asked]);
  const stopAt = tried ? tried.stages.findIndex((s) => s.stopsHere) : -1;
  const ends = !!tried && tried.complete && stopAt < 0;
  return (
    <section className="card rs-form pt-card" ref={card} data-testid="trial-request">
      <h3>جرّب طلباً: كيف يسير وأين يقف</h3>
      <small className="muted">تجربة على المسار الظاهر في هذه الصفحة، قبل نشره. لا يُرسل طلب ولا يصل إشعار لأحد.</small>
      <label>نوع الطلب
        <select data-testid="trial-purpose" value={purpose} onChange={(e) => setPurpose(e.target.value as Purpose)}>
          {[...CREATABLE_PURPOSES].reverse().map((p) => <option key={p} value={p}>{PURPOSE_TITLE[p]}</option>)}
        </select>
      </label>
      {own && <div className="note orange" data-testid="trial-own">لهذا النوع مسار خاص مفعّل في «مسار الموافقات»، فهو الذي يُجرَّب هنا، لا مسار هذه الصفحة.</div>}
      <div className="pt-unit">
        <span>الوحدة الطالبة</span>
        <OrgPicker label="الوحدة الطالبة" value={picking ? undefined : unit?.id} name={unit?.name}
          onChange={(id, name) => (id ? (onUnit({ id, name: name ?? '' }), setPicking(false)) : setPicking(true))} />
      </div>
      <label className="rs-check"><input type="checkbox" checked={mine} onChange={(e) => setMine(e.target.checked)} /> أنا مقدم الطلب (لا أعتمد طلبي بنفسي)</label>
      <div className="rs-tools">
        <button type="button" className="button primary" data-testid="trial-run" disabled={busy || !unit || picking} onClick={() => void tryIt()}>{busy ? 'جارٍ التجربة…' : 'شغّل التجربة'}</button>
      </div>
      {error && <p className="error-text" role="alert">{error}</p>}
      {tried && (
        <div data-testid="trial-result">
          <div className={'pt-verdict ' + (ends ? 'ok' : 'no')} data-testid="trial-verdict">
            {ends ? 'يصل الطلب إلى نهايته ويُفعَّل.'
              : stopAt >= 0 ? 'يقف الطلب عند: ' + tried.stages[stopAt].label + '.'
                : 'لا يُقبل إرسال الطلب من هذه الوحدة.'}
          </div>
          {tried.problems.map((p) => <p key={p} className="error-text">{p}</p>)}
          {tried.stages.length > 0 && (
            <ol className="pt-steps">
              <li className="done"><b>إرسال الطلب</b><small>{unit?.name}</small></li>
              {tried.stages.map((s, i) => {
                const state = s.stopsHere ? 'stop' : stopAt >= 0 && i > stopAt ? 'later' : s.skipped ? 'skip' : 'done';
                return (
                  <li key={s.key} className={state} data-state={state}>
                    <b>{s.label}</b>
                    {s.unit && !s.label.includes(s.unit) && <small>{s.unit}</small>}
                    <small>
                      {s.stopsHere ? STOPS[s.stopsHere]
                        : s.skipped ? 'يُتجاوز: لا معتمد غير مقدم الطلب، ويُسجَّل ذلك'
                          : s.people?.length ? s.people.join('، ') + (s.holders > s.people.length ? ' و' + (s.holders - s.people.length) + ' غيرهم' : '')
                            : s.holders ? 'عدد من يعتمدها: ' + s.holders : 'لا أحد يحملها'}
                      {s.inheritedFrom && !s.stopsHere ? ' · يعتمد عنها: ' + s.inheritedFrom : ''}
                    </small>
                  </li>
                );
              })}
              <li className={ends ? 'done' : 'later'}><b>التفعيل</b></li>
            </ol>
          )}
          <small className="muted">
            {tried.mainUnit ? 'الوحدة الرئيسية: ' + tried.mainUnit + '، ولا توقّع. ' : 'لا وحدة رئيسية معروفة فوق هذه الوحدة. '}
            إن كان الموقع على أرض وحدة أخرى تُضاف موافقة صاحب الأرض عند الإرسال.
          </small>
        </div>
      )}
    </section>
  );
}
