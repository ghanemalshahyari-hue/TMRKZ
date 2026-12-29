import { useEffect, useMemo, useState } from 'react';
import { api, type AccessCard, type AccessFollowing, type AccessInboxItem, type AccessScope, type RoleName } from '../api/client';
import type { RoleDef } from '../api/types';
import { branchOnly, grantSpec, startReach, unready, type Reach } from '../lib/accessGrants';
import { emptyRoleCodes, withoutEmptyRoles } from '../lib/rolePicker';
import { askReason } from '../components/ask';
import { useApp } from '../lib/app';
import { fullTime } from '../lib/dates';
import { AccessTrail } from '../components/access/AccessTrail';
import { PurgeRequest } from '../components/PurgeRequest';
import { flatSource, withParents } from '../components/tree/tree';
import { UnitTree } from '../components/tree/UnitTree';
import { ROLE_MEANING, ScopeChoice } from './AccessRequestPage';

// said of the person asking (owner, 29 Nov 2026)
const SCOPE_WORD: Record<string, string> = { UNIT: 'وحدته فقط', UNIT_TREE: 'وحدته والوحدات التابعة لها', UNITS: 'وحدات محددة', SITES: 'مواقع محددة', ALL: 'النظام بالكامل' };
/** The server's own rule for the note of a refusal or a return. */
const MIN_NOTE = 5;

/** The main unit at the top of the person's tree, when there is one above or at their unit. */
const mainOf = (item: AccessInboxItem) => (item.scopeUnits[0]?.depth === 0 ? item.scopeUnits[0].id : null);
const homeOf = (item: AccessInboxItem) => ({ id: item.unitId, name: item.unit });
const starting = (item: AccessInboxItem, code: string) => startReach(code, item.proposedScope ?? item.scope, homeOf(item), item.scopeUnits, item.scopeSites, mainOf(item));

/** Who is asking: the number, the rank and the name each in its place, then where they serve. */
function Who({ card, name }: { card: AccessCard; name: string }) {
  const rows: [string, string | null][] = [
    ['الرقم العسكري', card.employeeNo], ['الرتبة', card.rank], ['الاسم', name], ['رقم الـــU', card.userId], ['المنصب', card.position],
    ['الوحدة الرئيسية', card.mainUnit], ['الوحدة', card.unit], ['حالة الدوام', card.away],
  ];
  return (
    <dl className="ad-who" data-testid="access-person-card">
      {rows.filter(([, v]) => v).map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
    </dl>
  );
}

const Chips = ({ label, roles }: { label: string; roles: RoleName[] }) => (
  <div className="ad-chips"><b>{label}</b>{roles.length ? roles.map((r) => <span key={r.code} className="pill">{r.name}</span>) : '—'}</div>
);

/**
 * «القرار النهائي»: every permission with its own level and its own unit (owner, 17 Dec 2026, as the movement programme). It starts
 * from what was advised; what is chosen here is what is given.
 */
function Grants({ item, roles, reaches, set }: { item: AccessInboxItem; roles: RoleName[]; reaches: Record<string, Reach>; set: (next: Record<string, Reach>) => void }) {
  const [tree, setTree] = useState<string | null>(null);
  const home = homeOf(item);
  const mainId = mainOf(item);
  const source = useMemo(() => flatSource(withParents(item.scopeUnits)), [item.scopeUnits]);
  const asked = new Set(item.requested.map((r) => r.code));
  const patch = (code: string, r: Reach) => set({ ...reaches, [code]: branchOnly(code, r, mainId) ? { ...r, mode: 'BRANCH' } : r });
  const tick = (code: string, on: boolean) => (on ? set({ ...reaches, [code]: starting(item, code) }) : set(Object.fromEntries(Object.entries(reaches).filter(([k]) => k !== code))));
  return (
    <div className="ad-roles" data-testid="access-grants">
      {roles.map((r) => {
        const at = reaches[r.code];
        const only = at && branchOnly(r.code, at, mainId);
        return (
          <div key={r.code} className={'ad-role' + (at ? ' on' : '')} data-grant={r.code}>
            <label>
              <input type="checkbox" data-role={r.code} checked={!!at} onChange={(e) => tick(r.code, e.target.checked)} />
              <span><b>{r.name}{!asked.has(r.code) && <small> (لم تُطلب)</small>}</b><small>{ROLE_MEANING[r.code]}</small></span>
            </label>
            {at && (
              <div className="ad-reach">
                {at.units.length > 0 && (
                  <span role="radiogroup" aria-label={'المستوى — ' + r.name}>
                    <i>المستوى</i>
                    {([['ONE', 'هذه الوحدة فقط'], ['BRANCH', 'هذه الوحدة والوحدات التابعة لها']] as const).map(([mode, label]) => (
                      <label key={mode} className="check-label">
                        <input type="radio" name={'lvl' + item.taskId + r.code} data-level={mode} checked={at.mode === mode} disabled={only && mode === 'ONE'} onChange={() => patch(r.code, { ...at, mode })} /> {label}
                      </label>
                    ))}
                  </span>
                )}
                <span>
                  <i>{at.sites.length ? 'الموقع' : 'الوحدة'}</i>
                  <b data-testid="grant-units">{[...at.units, ...at.sites].map((u) => u.name).join('، ') || 'لم تُختر'}</b>
                  <button type="button" className="button compact" data-change-unit={r.code} aria-expanded={tree === r.code} onClick={() => setTree(tree === r.code ? null : r.code)}>
                    {tree === r.code ? 'تم' : 'تغيير الوحدة'}
                  </button>
                  {(at.units.length !== 1 || at.units[0].id !== home.id) && (
                    <button type="button" className="button compact" onClick={() => patch(r.code, { ...at, units: [home], sites: [] })}>وحدة الشخص</button>
                  )}
                </span>
                {only && <small>الوحدة الرئيسية ليست مستوى في السلسلة: يغطي معتمدها ما تحتها.</small>}
              </div>
            )}
            {at && tree === r.code && (
              <div className="ad-tree">
                <UnitTree source={source} label={'وحدات ' + r.name} searchLabel="بحث في الوحدات" checked={new Set(at.units.map((u) => u.id))}
                  onCheck={(u) => patch(r.code, { ...at, sites: [], units: at.units.some((x) => x.id === u.id) ? at.units.filter((x) => x.id !== u.id) : [...at.units, { id: u.id, name: u.name }] })}
                  initialOpen={item.scopeUnits.length <= 80 ? item.scopeUnits.map((u) => u.id) : []} openSingleRoot />
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}

function Item({ item, onDone, catalogue }: { item: AccessInboxItem; onDone: () => void; catalogue: RoleDef[] | null }) {
  const app = useApp();
  // a role with no permissions is never given (ADR-078): not offered, and not sent even when it was asked for before
  const all = [...withoutEmptyRoles(item.offered, catalogue), ...withoutEmptyRoles(item.extras, catalogue)];
  const empty = emptyRoleCodes(catalogue);
  const start = (item.recommended?.length ? item.recommended : item.requested).map((r) => r.code);
  const [roles, setRoles] = useState<string[]>(start);
  const chosen = roles.filter((r) => !empty.has(r));
  const [reaches, setReaches] = useState<Record<string, Reach>>(() => Object.fromEntries(start.map((code) => [code, starting(item, code)])));
  const given = all.filter((r) => reaches[r.code]).map((r) => ({ ...r, reach: reaches[r.code] }));
  const [scope, setScope] = useState<AccessScope>(item.proposedScope ?? item.scope ?? { mode: 'UNIT', ids: [] });
  const [note, setNote] = useState('');
  const [advice, setAdvice] = useState<'APPROVE' | 'REJECT'>('APPROVE');
  const [busy, setBusy] = useState(false);
  const act = async (decision: 'APPROVE' | 'REJECT' | 'RETURN' | 'REROUTE', why: string = note) => {
    setBusy(true);
    try {
      const r = await api.decideAccessRequest(item.requestId, {
        taskId: item.taskId, decision, note: why || undefined,
        ...(item.final ? { grants: given.map((g) => grantSpec(g.code, g.reach)) } : { roles: chosen, scope, recommendReject: advice === 'REJECT' }),
      });
      app.toast(r.rerouted ? r.message ?? 'أُعيد توجيه الطلب' : decision === 'REJECT' ? 'رُفض الطلب' : decision === 'RETURN' ? 'أُعيد الطلب للتعديل' : item.final ? 'فُعّلت الصلاحيات' : 'أُرسلت التوصية');
      onDone();
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const because = async (decision: 'REJECT' | 'RETURN') => {
    const reject = decision === 'REJECT';
    const why = await askReason(reject ? 'رفض طلب الصلاحية ' + item.number : 'إرجاع الطلب ' + item.number + ' للتعديل', {
      text: reject ? 'يُغلق الطلب، ويصل السبب إلى مقدمه.' : 'يعدّله مقدمه ويرسل الطلب نفسه مرة أخرى.', field: 'السبب', initial: note, min: MIN_NOTE, ok: reject ? 'رفض الطلب' : 'إرجاع', danger: reject,
    });
    if (why) await act(decision, why);
  };
  const holds = item.final ? unready(given)
    : advice === 'REJECT' ? (note.trim().length < MIN_NOTE ? 'اكتب في الملاحظة لماذا توصي بالرفض.' : null)
      : chosen.length ? null : 'اختر صلاحية واحدة على الأقل.';
  return (
    <article className="card padding ad-card" data-testid="access-item" data-final={item.final} data-request={item.number}>
      <div className="flex spread">
        <h3 style={{ margin: 0 }}><span className="latin">{item.number}</span> <small className="muted">· {fullTime(item.submittedAt)}</small></h3>
        <span className="pill">{item.stage}</span>
      </div>
      <Who card={item.card} name={item.person} />
      {/* the server never grants for the old unit: it moves the same request — its number and history kept — to the person's
          current unit and that unit's route (AccessRequestService.reroute; owner, 30 Nov 2026: the screen said it would be rejected) */}
      {item.movedTo && (
        <p className="note orange" data-testid="access-moved">
          نُقل إلى «{item.movedTo}» بعد تقديم الطلب، فلا يُمنح شيء لوحدته السابقة. «إعادة توجيه الطلب» ينقل الطلب نفسه — برقمه وسجله — إلى مسار
          وحدته الجديدة؛ أو ارفضه.
        </p>
      )}
      <Chips label="المطلوب:" roles={item.requested} />
      <p className="micro" style={{ margin: 0 }} data-testid="access-scope-asked"><b>النطاق المطلوب:</b> {item.scope ? SCOPE_WORD[item.scope.mode] : 'النطاق الافتراضي للصلاحية'}{item.scopeNames?.length ? ' — ' + item.scopeNames.join('، ') : ''}</p>
      {item.reason && <p style={{ margin: 0 }}><b>السبب:</b> {item.reason}</p>}
      {item.final && (
        <div data-testid="access-advice">
          {item.recommendReject ? <p className="error-text" style={{ margin: 0 }} data-testid="access-advice-reject">أوصى {item.reviewedBy} بالرفض{item.reviewNote ? ': ' + item.reviewNote : ''}</p>
            : item.recommended ? <><Chips label="توصية الوحدة:" roles={item.recommended} /><small className="muted">أوصى: {item.reviewedBy}{item.reviewNote ? ' — ' + item.reviewNote : ''}</small></>
              : <p className="micro muted" style={{ margin: 0 }}>توصية الوحدة: {item.reviewSkipped ?? 'تم التجاوز تلقائياً: لا يوجد مراجع مؤهل لهذه الوحدة'}</p>}
        </div>
      )}
      <AccessTrail trail={item.trail} />
      {!item.movedTo && item.final && (
        <>
          <h4 style={{ margin: 0 }}>القرار النهائي — ما تختاره هنا هو الممنوح فعلاً</h4>
          <Grants item={item} roles={all} reaches={reaches} set={setReaches} />
        </>
      )}
      {!item.movedTo && !item.final && (
        <fieldset data-testid="access-advice-choice">
          <legend>توصيتك</legend>
          <label className="check-label" style={{ marginInlineEnd: 12 }}><input type="radio" name={'adv' + item.taskId} checked={advice === 'APPROVE'} onChange={() => setAdvice('APPROVE')} /> أوصي بالموافقة</label>
          <label className="check-label"><input type="radio" name={'adv' + item.taskId} data-advice="REJECT" checked={advice === 'REJECT'} onChange={() => setAdvice('REJECT')} /> أوصي بالرفض (يقرر المعتمد النهائي، والملاحظة مطلوبة)</label>
        </fieldset>
      )}
      {!item.movedTo && !item.final && advice === 'APPROVE' && (
        <>
          <div className="ad-roles">
            {all.map((r) => (
              <div key={r.code} className={'ad-role' + (roles.includes(r.code) ? ' on' : '')}>
                <label>
                  <input type="checkbox" data-role={r.code} checked={roles.includes(r.code)} onChange={(e) => setRoles(e.target.checked ? [...roles, r.code] : roles.filter((x) => x !== r.code))} />
                  <span><b>{r.name}{!item.requested.some((x) => x.code === r.code) && <small> (لم تُطلب)</small>}</b><small>{ROLE_MEANING[r.code]}</small></span>
                </label>
              </div>
            ))}
          </div>
          <ScopeChoice scope={scope} setScope={setScope} units={item.scopeUnits} sites={item.scopeSites} ofPerson />
        </>
      )}
      {!item.movedTo && (
        <label className="field" style={{ margin: 0 }}>
          <span>{item.final ? 'ملاحظة (اختيارية)' : advice === 'REJECT' ? 'ملاحظة (مطلوبة)' : 'ملاحظة للاعتماد النهائي (اختيارية)'}</span>
          <textarea aria-label="ملاحظة" rows={2} value={note} onChange={(e) => setNote(e.target.value)} />
        </label>
      )}
      {holds && !item.movedTo && <p className="muted" style={{ margin: 0 }} data-testid="access-holds">{holds}</p>}
      <div className="ad-acts">
        {item.movedTo ? (
          <button className="button primary" disabled={busy} onClick={() => act('REROUTE')} data-testid="access-reroute">إعادة توجيه الطلب إلى «{item.movedTo}»</button>
        ) : (
          <button className="button primary" disabled={busy || !!holds} onClick={() => act('APPROVE')} data-testid="access-approve">{item.final ? 'اعتماد وتفعيل' : 'إرسال التوصية'}</button>
        )}
        <button className="button" disabled={busy} onClick={() => because('RETURN')} data-testid="access-return">إرجاع للتعديل</button>
        <button className="button danger" disabled={busy} onClick={() => because('REJECT')} data-testid="access-reject">رفض الطلب</button>
        {/* «حذف الطلب نهائياً» (ADR-126): the system administrator only */}
        <PurgeRequest kind="request" id={item.requestId} number={item.number} onDeleted={onDone} />
      </div>
    </article>
  );
}

function Followed({ r, onDone, bypass = false }: { r: AccessFollowing; onDone: () => void; bypass?: boolean }) {
  const app = useApp();
  const pass = async () => {
    const why = await askReason('تجاوز مراجعة الوحدة للطلب ' + r.number, {
      text: 'ينتقل الطلب إلى الاعتماد النهائي دون انتظار ' + (r.with.join('، ') || 'مراجع الوحدة') + '، ويُسجَّل التجاوز باسمك.', field: 'سبب التجاوز (اختياري)', min: 0, ok: 'تجاوز المراجعة المحلية', danger: false,
    });
    if (why === null) return;
    try {
      await api.bypassAccessReview(r.requestId, why || undefined);
      app.toast('انتقل الطلب إلى الاعتماد النهائي');
      onDone();
    } catch (e) {
      app.toast((e as Error).message);
    }
  };
  return (
    <article className="card padding ad-card" data-testid="access-followed" data-request={r.number}>
      <div className="flex spread">
        <h3 style={{ margin: 0 }}><span className="latin">{r.number}</span> <small className="muted">· {fullTime(r.submittedAt)}</small></h3>
        <span className="pill">{r.stage}</span>
      </div>
      <Who card={r.card} name={r.person} />
      <Chips label="المطلوب:" roles={r.requested} />
      {r.recommendReject ? <p className="micro" style={{ margin: 0 }}>أوصيت بالرفض</p> : r.recommended && <Chips label="أوصيت بـ:" roles={r.recommended} />}
      {bypass && <p className="micro" style={{ margin: 0 }}><b>عند:</b> {r.with.join('، ') || 'لا يوجد من يراجعه الآن'}</p>}
      <AccessTrail trail={r.trail} />
      {bypass && <div className="ad-acts"><button className="button" onClick={pass} data-testid="access-bypass">تجاوز المراجعة المحلية</button></div>}
    </article>
  );
}

type Desk = { items: AccessInboxItem[] | null; following: { advised: AccessFollowing[]; underReview: AccessFollowing[] }; catalogue: RoleDef[] | null; done: () => void };

/**
 * «طلبات الصلاحية» (ADR-044; its sections as the movement programme's, owner 17 Dec 2026): what waits for this person's review, what
 * waits for their final approval, what they advised on and another approver decides, and — for a final approver — what is still with
 * its unit. A reviewer advises; only the final approval gives anything.
 */
export function useAccessDesk(on: boolean): Desk {
  const app = useApp();
  const [items, setItems] = useState<AccessInboxItem[] | null>(null);
  const [following, setFollowing] = useState<{ advised: AccessFollowing[]; underReview: AccessFollowing[] }>({ advised: [], underReview: [] });
  // the role catalogue, to leave out roles with no permissions; a final approver who may not read it relies on the server's lists
  const [catalogue, setCatalogue] = useState<RoleDef[] | null>(null);
  const load = () =>
    Promise.all([api.accessInbox().then(setItems), api.accessFollowing().then(setFollowing)]).catch((e: Error) => (setItems((x) => x ?? []), app.toast(e.message)));
  useEffect(() => {
    if (!on) return;
    void load();
    if ((['VIEW', 'VIEW_SUMMARY', 'MANAGE_ACCESS', 'CONFIGURE'] as const).some((p) => app.can(p))) api.roles().then(setCatalogue).catch(() => setCatalogue(null));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [app.revision, on]);
  return { items, following, catalogue, done: () => (void load(), app.recount()) };
}

/** One part of the desk: what waits for this person, or what they follow until it is decided (ADR-141). */
export function AccessDesk({ desk, part }: { desk: Desk; part: 'waiting' | 'following' }) {
  const { items, following, catalogue, done } = desk;
  const review = items?.filter((i) => !i.final) ?? [];
  const final = items?.filter((i) => i.final) ?? [];
  const sections = [
    { id: 'review', title: 'بانتظار مراجعتك', text: 'موافقتك توصية تذهب إلى الاعتماد النهائي؛ لا تُفعَّل أي صلاحية قبله.', n: review.length, body: review.map((i) => <Item key={i.taskId} item={i} onDone={done} catalogue={catalogue} />) },
    { id: 'final', title: 'بانتظار اعتمادك النهائي', text: 'لا تصبح أي صلاحية فعّالة إلا بعد «اعتماد وتفعيل».', n: final.length, body: final.map((i) => <Item key={i.taskId} item={i} onDone={done} catalogue={catalogue} />) },
    { id: 'advised', title: 'أوصيت بها — بانتظار معتمد آخر', text: 'من أوصى بالطلب لا يعتمده نهائياً؛ يقرر فيه معتمد آخر.', n: following.advised.length, body: following.advised.map((r) => <Followed key={r.requestId} r={r} onDone={done} />) },
    { id: 'unit', title: 'قيد مراجعة الوحدة', text: 'لم يراجعها مسؤول صلاحيات الوحدة بعد. تتابعها من هنا، أو تنقلها إلى الاعتماد النهائي إن طال الانتظار.', n: following.underReview.length, body: following.underReview.map((r) => <Followed key={r.requestId} r={r} onDone={done} bypass />) },
  ].filter((s) => s.n && (part === 'waiting') === (s.id === 'review' || s.id === 'final'));
  return (
    <section data-testid="access-inbox">
      {!items && <div className="empty">جارٍ التحميل…</div>}
      {items && !sections.length && <div className="empty">{part === 'waiting' ? 'لا توجد طلبات تنتظر قرارك.' : 'لا توجد طلبات تتابعها الآن.'}</div>}
      {sections.length > 1 && (
        <nav className="ad-counts" aria-label="أقسام طلبات الصلاحية">
          {sections.map((s) => (
            <button key={s.id} type="button" onClick={() => document.getElementById('ad-' + s.id)?.scrollIntoView({ behavior: 'smooth' })}><b className="latin">{s.n}</b>{s.title}</button>
          ))}
        </nav>
      )}
      {sections.map((s) => (
        <section key={s.id} id={'ad-' + s.id} className="ad-section" data-section={s.id}>
          <header><h2>{s.title} <span className="muted latin">({s.n})</span></h2><p>{s.text}</p></header>
          {s.body}
        </section>
      ))}
    </section>
  );
}
