import { useEffect, useId, useMemo, useState } from 'react';
import { api, type AccessMine, type AccessScope, type OverviewItem, type ScopeMode } from '../api/client';
import { SCOPE_MODES, SCOPE_MODES_OF_PERSON, scopesFor } from '../lib/accessScopes';
import { identityCard, UNIT_NOT_CONFIGURED } from '../lib/identityCard';
import { AccessTrail } from '../components/access/AccessTrail';
import { askSure } from '../components/ask';
import { unitTrail } from '../lib/hrState';
import { flatSource, withParents } from '../components/tree/tree';
import { UnitTree } from '../components/tree/UnitTree';
import { MyPermits } from '../components/access/AccessAdmin';
import { KeyValue, Heading } from '../components/ui';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import '../components/access/addUser.css';

/** What each current role means, in plain words. */
export const ROLE_MEANING: Record<string, string> = {
  STATIONING_REQUESTER: 'يقدّم طلبات التمركز لوحدته — إعادة التمركز ومناطق الانتشار واعتماد المواقع — ويتابعها.',
  CHAIN_APPROVER: 'يوافق على طلبات وحدته عندما تصل إليها وهي تصعد في المستويات.',
  UNIT_OPERATIONS_APPROVER: 'يعتمد طلبات الوحدات المعيّنة له بعد انتهاء المستويات، ويدير مرافقها وروابط وحداتها بالمواقع.',
  FINAL_APPROVER: 'يعطي الموافقة النهائية على الطلبات في نطاقه، ويقرر فيها ما يتجاوز المسموح وإلغاءها وعودتها المبكرة.',
  FYI_DISTRIBUTOR: 'يحدد الوحدات التي تعلم بالطلب بعد الاعتماد النهائي.',
  FYI_RECEIVER: 'يطّلع على الطلبات بعد اعتمادها النهائي، بدون قرار.',
  STATIONING_ACTIVATOR: 'يفعّل التمركز بعد اعتماده.',
  POSTURE_VIEWER: 'يتابع على الخريطة تمركز وحدته وما يتبعها ومناطق انتشارها، عرضاً فقط.',
  SITE_ADMINISTRATOR: 'يدير سجل المواقع وحدودها.',
};

/** The order of the choices: what most people ask for first. */
const ROLE_ORDER = ['STATIONING_REQUESTER', 'POSTURE_VIEWER', 'CHAIN_APPROVER', 'UNIT_OPERATIONS_APPROVER', 'FINAL_APPROVER', 'FYI_RECEIVER'];
const rank = (code: string) => (ROLE_ORDER.includes(code) ? ROLE_ORDER.indexOf(code) : ROLE_ORDER.length);

const STATUS: Record<string, string> = { SUBMITTED: 'قيد المراجعة', APPROVED: 'فُعّلت', REJECTED: 'رُفض', RETURNED: 'أُعيد', CANCELLED: 'ملغى' };

/** The scope choices (ADR-045). The whole system is never offered here: it is not a default, and it cannot be asked for. */
export function ScopeChoice({ scope, setScope, units, sites, allowed, current, ofPerson = false }: { scope: AccessScope; setScope: (s: AccessScope) => void; units: { id: string; name: string; depth?: number }[]; sites: { id: string; name: string }[]; allowed?: ScopeMode[]; current?: string | null; ofPerson?: boolean }) {
  // a page may hold several requests: one shared name made their choices one group, and all but the last looked unchosen
  const group = useId();
  const toggle = (id: string) => setScope({ ...scope, ids: scope.ids.includes(id) ? scope.ids.filter((x) => x !== id) : [...scope.ids, id] });
  // the one units tree of the application (owner, 16 Nov 2026)
  const tree = useMemo(() => flatSource(withParents(units)), [units]);
  // ADR-094: the tree begins at the person's main unit; their own unit is highlighted and brought into view
  const trail = useMemo(() => unitTrail(units, current ?? null), [units, current]);
  const ticked = useMemo(() => new Set(scope.ids), [scope.ids]);
  return (
    <fieldset className="access-scope" data-testid="access-scope">
      <legend>النطاق</legend>
      {(ofPerson ? SCOPE_MODES_OF_PERSON : SCOPE_MODES).filter(([m]) => !allowed || allowed.includes(m)).map(([m, label]) => (
        <label key={m} className="check-label" style={{ marginInlineEnd: 12 }}>
          <input type="radio" name={group} data-scope={m} checked={scope.mode === m} disabled={m === 'SITES' && !sites.length} onChange={() => setScope({ mode: m, ids: [] })} /> {label}
          {m === 'SITES' && !sites.length && <small className="muted"> — لا مواقع مسجلة للاختيار منها</small>}
        </label>
      ))}
      {scope.mode === 'UNITS' && (
        <UnitTree source={tree} label="الوحدات المطلوبة" searchLabel="بحث في الوحدات" checked={ticked} onCheck={(u) => toggle(u.id)}
          initialOpen={units.length <= 80 ? units.map((u) => u.id) : []} openSingleRoot selected={current ?? null} reveal={current ?? null} trail={trail}
          rowClass={(u) => (u.id === current ? 'ut-current' : undefined)} />
      )}
      {scope.mode === 'SITES' && sites.map((u) => (
        <label key={u.id} className="check-label" style={{ display: 'block' }}><input type="checkbox" checked={scope.ids.includes(u.id)} onChange={() => toggle(u.id)} /> {u.name}</label>
      ))}
    </fieldset>
  );
}

/**
 * Who signed in and where their asking stands (owner, 16 Nov 2026: LDAP first login, zero access), from the one employment
 * context (ADR-068): Oracle while it is in force, the directory before. A unit TMRKZ does not hold is shown as received.
 */
function IdentityCard({ who, overall, title }: { who: NonNullable<AccessMine['identity']>; overall?: AccessMine['overall']; title?: string }) {
  const { rows, notice } = identityCard(who);
  return (
    <div className="card padding" data-testid="access-identity" data-source={who.sourceCode} style={{ marginBottom: 12 }}>
      {title && <h2 style={{ marginTop: 0 }}>{title}</h2>}
      {overall && <p data-testid="access-overall" data-code={overall.code} style={{ margin: '0 0 8px', fontWeight: 700 }}>{overall.text}</p>}
      {notice && <p className="error-text" data-testid="access-unit-not-configured" style={{ margin: '0 0 8px' }}>{notice}</p>}
      <dl className="access-identity">
        {rows.map(([k, v]) => (
          <div key={k}><dt className="muted">{k}</dt><dd>{v}</dd></div>
        ))}
      </dl>
    </div>
  );
}

/**
 * Asking for permissions (ADR-044): the only page of a person who has none, and open to anyone asking for more. A request is not a
 * grant: a reviewer advises, and only the final approval gives anything.
 */
export function AccessRequestPage({ embedded = false }: { embedded?: boolean }) {
  const app = useApp();
  const [mine, setMine] = useState<AccessMine | null>(null);
  const [roles, setRoles] = useState<string[]>([]);
  const [reason, setReason] = useState('');
  // null: their own unit, the level being the approver's choice (ADR-153, as «تنقل»); another unit is said only by who opens it
  const [scope, setScope] = useState<AccessScope | null>(null);
  const [busy, setBusy] = useState(false);
  const none = app.me.permissions.length === 0;
  const [fyi, setFyi] = useState<OverviewItem[]>([]);
  const load = () => {
    // a person with no permission sees no request «للعلم» (owner, 16 Nov 2026); the server refuses it too
    if (!none) api.requestOverview('FYI').then(setFyi).catch(() => setFyi([]));
    return api.accessMine().then(setMine).catch((e: Error) => app.toast(e.message));
  };
  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [app.revision]);
  // granted since this page opened: the rest of the application opens
  useEffect(() => {
    if (none && mine && mine.held.length > 0) void app.refreshMe();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [mine?.held.length]);

  // ADR-094: admitted from the directory before HR confirmed them; their HR record is matched on a later sign-in or lookup
  const pendingHr = app.me.hrMatch === 'PENDING';
  const open = mine?.requests.some((r) => r.status === 'SUBMITTED');
  const returned = mine?.requests.find((r) => r.status === 'RETURNED') ?? null;
  const offered = (mine?.requestable.filter((r) => !mine.held.includes(r.code)) ?? []).sort((a, b) => rank(a.code) - rank(b.code));
  // the scopes the chosen roles allow (set by the system administrator); a choice they no longer allow moves to their default
  const allowedScopes = useMemo(() => scopesFor(offered.filter((r) => roles.includes(r.code))), [offered, roles]);
  useEffect(() => {
    if (scope && allowedScopes.start && !allowedScopes.modes.includes(scope.mode as ScopeMode)) setScope({ mode: allowedScopes.start, ids: [] });
  }, [allowedScopes, scope?.mode]);
  const send = async () => {
    setBusy(true);
    try {
      if (returned) await api.resubmitAccessRequest(returned.id, { roles, reason, scope: scope ?? undefined });
      else await api.submitAccessRequest({ roles, reason, scope: scope ?? undefined });
      setRoles([]);
      setReason('');
      app.toast('أُرسل طلبك');
      await load();
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  // «إلغاء الطلب» (owner, 17 Dec 2026, as the movement programme): whoever sent it takes it back while nobody has decided it
  const withdraw = async (id: string, number: string) => {
    if (!(await askSure('إلغاء الطلب ' + number, { text: 'يُسحب الطلب ممن ينتظر قراره. يمكنك بعدها تقديم طلب جديد.', ok: 'إلغاء الطلب', danger: true }))) return;
    try {
      await api.withdrawAccessRequest(id);
      app.toast('أُلغي الطلب');
      await load();
    } catch (e) {
      app.toast((e as Error).message);
    }
  };
  return (
    <section data-testid="access-request">
      {!embedded && <Heading title="طلب صلاحية" description={mine?.stopped ? 'تم التحقق من هويتك، لكن حسابك موقوف في تمركز.' : none ? 'تم التحقق من هويتك، ولا توجد لك صلاحيات بعد. اطلب ما يلزم عملك، وتُفعَّل بعد الموافقة.' : 'اطلب صلاحية إضافية يحتاجها عملك.'} />}
      {none && mine && !mine.identity && (
        <section className="card padding" data-testid="my-details" style={{ marginBottom: 12 }}>
          <h2>بياناتي</h2>
          {/* the sign-in is known but no employment record stands behind it yet: what the account itself says */}
          <KeyValue k="الرقم" v={app.me.employeeNo ?? '—'} />
          <KeyValue k="الاسم" v={app.me.displayName} />
          <KeyValue k="الوحدة" v={mine.unit ?? '—'} />
          <KeyValue k="اسم المستخدم" v={app.me.username ?? '—'} />
          {/* no «تحديث بياناتي من الموارد البشرية»: HR is for looking up and adding people only (owner, 29 Nov 2026; ADR-114) */}
        </section>
      )}
      {pendingHr && (
        <div className="note orange" data-testid="hr-match-pending" style={{ marginBottom: 12 }}>
          تحقق الدليل المؤسسي من هويتك ودخلت بلا صلاحيات؛ بياناتك بانتظار مطابقة الموارد البشرية وتُحدَّث عند توفرها. يمكنك طلب الصلاحية الآن.
        </div>
      )}
      {/* one card says who they are, in the owner's order (29 Nov 2026); it used to be said twice on this page */}
      {/* what was approved once and has ended since is not «مفعّلة» for someone who holds nothing now (ADR-175) */}
      {mine?.identity && <IdentityCard who={mine.identity} overall={none && mine.overall?.code.endsWith('APPROVED') ? { code: 'ENDED', text: 'انتهت الصلاحيات التي اعتُمدت لك سابقاً' } : mine.overall} title={none ? 'بياناتي' : undefined} />}
      <MyPermits />
      {mine?.stopped && <div className="note orange" role="status" data-testid="access-stopped" style={{ marginBottom: 12 }}>حسابك موقوف في تمركز، فلا تعمل صلاحياتك ولا يُقدَّم طلب جديد. راجع مسؤول الصلاحيات لتفعيله.</div>}
      {mine && !mine.stopped && !mine.available && <div className="empty" data-testid="access-unavailable">لم يُفعَّل بعد مسار طلب الصلاحيات؛ راجع مدير النظام.</div>}
      {mine?.available && !mine.stopped && (
        <div className="card padding ar-form">
          <p style={{ margin: 0 }}><b>وحدتك:</b> {mine.unit ?? (mine.identity?.unitConfigured === false ? UNIT_NOT_CONFIGURED + '؛ لا يُقدَّم طلب الصلاحية حتى تُهيأ.' : 'لم تُحدَّد وحدتك بعد؛ اطلب من مدير النظام إضافتك إلى وحدتك، ثم أرسل الطلب.')}</p>
          {open ? (
            <p className="muted" data-testid="access-open">لديك طلب قيد المراجعة. يمكنك تقديم طلب جديد بعد القرار فيه.</p>
          ) : offered.length === 0 ? (
            <p className="muted">لديك كل الصلاحيات التي يمكن طلبها من هنا.</p>
          ) : (
            <>
              <p className="muted" style={{ margin: 0 }}>اختر ما تحتاجه. هذا طلب فقط: يقرر المعتمد ما يُمنح فعلاً، وقد يختلف عمّا طلبت.</p>
              {returned && <p className="error-text" data-testid="access-returned">أُعيد طلبك {returned.number} للتعديل{returned.note ? ': ' + returned.note : ''}. عدّله وأرسله مرة أخرى.</p>}
              {/* what and why, as «تنقل» asks (ADR-153); the approver chooses the level and the unit */}
              <section className="au-step" aria-labelledby="ar-what">
                <h3 id="ar-what"><i>1</i> ماذا تحتاج أن تعمل؟</h3>
                <div className="au-roles">
                  {offered.map((r) => (
                    <label key={r.code} className={'au-role' + (roles.includes(r.code) ? ' on' : '')}>
                      <input type="checkbox" data-role={r.code} checked={roles.includes(r.code)} onChange={(e) => setRoles(e.target.checked ? [...roles, r.code] : roles.filter((x) => x !== r.code))} />
                      <span><b>{r.name}</b><small>{r.description || ROLE_MEANING[r.code]}</small></span>
                    </label>
                  ))}
                </div>
              </section>
              <section className="au-step" aria-labelledby="ar-why">
                <h3 id="ar-why"><i>2</i> لماذا تحتاجها؟ <small className="muted">(اختياري)</small></h3>
                <textarea aria-label="سبب الطلب" rows={3} placeholder="جملة واحدة تكفي: عملك وما تحتاجه." value={reason} onChange={(e) => setReason(e.target.value)} />
              </section>
              <details className="ad-elsewhere" data-testid="access-elsewhere" open={!!scope} onToggle={(e) => setScope(e.currentTarget.open ? scope ?? { mode: 'UNIT', ids: [] } : null)}>
                <summary>تحتاجها خارج وحدتك؟ <small className="muted">(اختياري)</small></summary>
                {scope && <ScopeChoice scope={scope} setScope={setScope} units={mine.scopeUnits ?? []} sites={mine.scopeSites ?? []} allowed={allowedScopes.modes} current={mine.identity?.unitId ?? null} />}
              </details>
              {/* say what still holds the button (owner, 29 Nov 2026: a disabled button with no reason looked broken) */}
              {(() => {
                const missing = [
                  !roles.length && 'اختر صلاحية واحدة على الأقل',
                  !mine.unit && 'لا توجد لك وحدة بعد',
                  scope?.mode === 'UNITS' && !scope.ids.length && 'اختر وحدة واحدة على الأقل من الشجرة',
                  scope?.mode === 'SITES' && !scope.ids.length && 'اختر موقعاً واحداً على الأقل',
                ].filter(Boolean) as string[];
                return (
                  <>
                    {missing.length > 0 && <p className="muted" data-testid="access-missing" style={{ margin: '0 0 8px' }}>قبل الإرسال: {missing.join('، ')}.</p>}
                    <button className="button primary" disabled={busy || missing.length > 0} onClick={send}>{returned ? 'إعادة إرسال الطلب' : 'إرسال طلب الصلاحية'}</button>
                  </>
                );
              })()}
            </>
          )}
        </div>
      )}
      {fyi.length > 0 && (
        <div className="card padding" style={{ marginBottom: 14 }} data-testid="fyi-list">
          <h3>طلبات للعلم</h3>
          <p className="micro muted">وصلتك للاطلاع فقط، ولا تمنحك صلاحية على غيرها.</p>
          <ul className="test-list">
            {fyi.map((i) => <li key={i.id}><a href={'#restationing/' + i.id}>{i.number}</a> · {i.requestingUnit?.name}</li>)}
          </ul>
        </div>
      )}
      {!!mine?.requests.length && (
        <div className="card padding" style={{ marginTop: 14 }}>
          <h3>طلباتي</h3>
          <ul className="ad-mine" data-testid="access-mine">
            {mine.requests.map((r, i) => (
              <li key={r.id}>
                <div className="flex spread">
                  <span><b className="latin">{r.number}</b> · <b data-testid="access-status">{r.statusLabel ?? STATUS[r.status] ?? r.status}</b> · {fullDate(r.submittedAt)}</span>
                  {['SUBMITTED', 'RETURNED'].includes(r.status) && <button className="button compact danger" data-testid="access-withdraw" onClick={() => withdraw(r.id, r.number)}>إلغاء الطلب</button>}
                </div>
                <div className="micro"><b>طلبت:</b> {r.requested.map((x) => x.name).join('، ')}{r.scope ? ' — ' + SCOPE_MODES.find(([m]) => m === r.scope!.mode)?.[1] : ''}{r.scopeNames?.length ? ': ' + r.scopeNames.join('، ') : ''}</div>
                {r.reason && <div className="micro"><b>السبب:</b> {r.reason}</div>}
                {r.status === 'APPROVED' && <div className="micro"><b>فُعّل:</b> {r.granted.map((x) => x.name).join('، ') || 'لا شيء جديد'}</div>}
                {r.status === 'REJECTED' && r.note && <div className="micro"><b>سبب الرفض:</b> {r.note}</div>}
                <AccessTrail trail={r.trail} open={i === 0} />
              </li>
            ))}
          </ul>
        </div>
      )}
    </section>
  );
}
