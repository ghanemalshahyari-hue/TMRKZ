import { useEffect, useMemo, useRef, useState } from 'react';
import { api, type NewUserAdded, type NewUserOptions, type NewUserPerson, type NewUserSearch, type WorkspaceNode } from '../../api/client';
import type { TreeSource } from '../tree/tree';
import { UnitTree } from '../tree/UnitTree';
import { Dialog, DialogHead, Icon } from '../ui';
import { dubaiISO } from '../../lib/dates';
import { loginNote, missing, needsSure, normalLogin, personLine, sentence, whoBody, whoLogin, whoName, type Who } from './newUser';
import './addUser.css';

export { normalLogin } from './newUser';

type Unit = { id: string; name: string };
/** The choice of role: one of the server's codes, or «بلا صلاحية الآن». */
const NONE = '';

/** The units of the manager's reach, as in the access workspace. */
export const workspaceUnits: TreeSource<WorkspaceNode> = {
  roots: () => api.workspaceTree(),
  children: (id) => api.workspaceTree(id),
  search: (q) =>
    api.workspaceSearch(q, 'UNITS').then((hits) =>
      hits.map((h) => ({ item: { id: h.id, name: h.name ?? '', code: h.code ?? null, main: false, childCount: 0, peopleCount: 0 }, path: h.path })),
    ),
};

/**
 * «إضافة مستخدم», the one way to add anybody (owner, 16 Dec 2026; ADR-133): who — one search by name, military number or User ID —
 * what they will do, and where. An ordinary user, someone who adds others («مدير صلاحيات الوحدة») and a system administrator are
 * three answers to the same second question; only an administrator also asks for a reason. The server offers the roles this
 * manager may give, and decides again on saving: person and role are saved together or not at all.
 */
export function AddUserDialog({ unit = null, role: preset = null, title: heading = null, person = null, onClose, onAdded }: {
  unit?: Unit | null;
  /** Someone already known, given one more permission (ADR-136). */
  person?: NewUserPerson | null;
  /** A role chosen beforehand, e.g. «مدير النظام» from the settings. */
  role?: string | null;
  /** The window was opened for that one role: its name is the title, and no other role is offered. */
  title?: string | null;
  onClose: () => void;
  onAdded: (added: NewUserAdded, unit: Unit | null) => void;
}) {
  const [text, setText] = useState('');
  const [found, setFound] = useState<NewUserSearch | null>(null);
  const [searching, setSearching] = useState(false);
  const [who, setWho] = useState<Who | null>(person ? { kind: 'PERSON', person } : null);
  const [fresh, setFresh] = useState<{ userId: string; name: string } | null>(null);
  const [title, setTitle] = useState('');
  const [from, setFrom] = useState('');
  const [until, setUntil] = useState('');
  const [options, setOptions] = useState<NewUserOptions | null>(null);
  const [code, setCode] = useState<string | null>(preset);
  const [at, setAt] = useState<Unit | null>(unit);
  const [path, setPath] = useState('');
  const [picking, setPicking] = useState(false);
  const [below, setBelow] = useState(true);
  const [reason, setReason] = useState('');
  const [sure, setSure] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const asked = useRef(0);

  useEffect(() => {
    api.newUserOptions(at?.id).then(setOptions).catch((e: Error) => setError(e.message));
  }, [at?.id]);
  // many units share a name («محطة الدعم»): the chosen one is shown with its place in the structure
  useEffect(() => {
    setPath('');
    if (at) api.workspaceUnit(at.id).then((u) => setPath(u.path.split(' / ').slice(0, -1).join(' ‹ '))).catch(() => undefined);
  }, [at?.id]);
  // a manager of one branch starts with its top unit; a global one chooses
  useEffect(() => {
    if (unit) return;
    api.workspaceTree().then((r) => setAt((now) => now ?? (r.length === 1 ? { id: r[0].id, name: r[0].name } : null))).catch(() => undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // typing looks among the people in TMRKZ; «بحث», Enter, or nobody found asks HR and the directory too
  const search = (deep: boolean) => {
    const q = text.trim();
    if (q.length < 2) return deep ? setError('اكتب حرفين على الأقل.') : setFound(null);
    const mine = ++asked.current;
    setSearching(true);
    setError(null);
    api
      .newUserSearch(q, deep)
      .then((r) => mine === asked.current && setFound(r))
      .catch((e: Error) => mine === asked.current && (setFound(null), setError(e.message)))
      .finally(() => mine === asked.current && setSearching(false));
  };
  useEffect(() => {
    if (who) return;
    const t = window.setTimeout(() => search(false), 300);
    return () => window.clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [text, who]);

  const roles = options?.roles ?? [];
  const role = roles.find((r) => r.code === code) ?? null;
  const others = roles.filter((r) => !r.first);
  const needsUnit = !role || role.needsUnit;
  const why = missing({ who, role, chosen: code !== null, unit: at, reason, sure });
  const pick = (w: Who) => (setWho(w), setSure(false), setError(null));
  const choose = (c: string) => (setCode(c), setError(null));

  // «غير موجود؟»: someone nobody found is added as a new user by the User ID they sign in with; one who is here after all is shown instead
  const startFresh = () => {
    const login = normalLogin(text);
    setError(null);
    setFresh({ userId: login ?? '', name: login ? '' : text.trim() });
  };
  const addFresh = () => {
    if (!fresh || searching) return;
    const login = normalLogin(fresh.userId);
    if (!login) return setError('اكتب رقم المستخدم الذي يدخل به: أحرف لاتينية وأرقام، مثل u1234567.');
    const mine = ++asked.current;
    setSearching(true);
    setError(null);
    api
      .newUserSearch(login, true)
      .then((r) => {
        if (mine !== asked.current) return;
        if (r.login) {
          setFresh(null);
          return pick({ kind: 'LOGIN', login: r.login, name: fresh.name.trim() });
        }
        if (!r.people.length && !r.hr) return setError(r.note ?? 'لا يمكن إضافة هذا الرقم.');
        setFresh(null);
        setText(login);
        setFound(r);
        setError('هذا المستخدم موجود بالفعل: اختره من القائمة.');
      })
      .catch((e: Error) => mine === asked.current && setError(e.message))
      .finally(() => mine === asked.current && setSearching(false));
  };

  const save = () => {
    if (!who || why || busy) return;
    setBusy(true);
    setError(null);
    api
      .addNewUser({
        ...whoBody(who),
        roleCode: code || null,
        organizationId: needsUnit ? at!.id : null,
        includeDescendants: below,
        reason: role?.needsReason ? reason.trim() : null,
        positionTitle: role && needsUnit ? title.trim() || null : null,
        validFrom: role && needsUnit && from ? dubaiISO(from) : null,
        validTo: role && needsUnit && until ? dubaiISO(until) : null,
      })
      .then((r) => onAdded(r, needsUnit ? at : null))
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };

  const noAdd = options && !options.canAdd && needsUnit;
  const nothing = found && !found.people.length && !found.hr && !found.login;
  const source = useMemo(() => workspaceUnits, []);

  return (
    <Dialog open onClose={onClose} className="large-dialog au-dialog">
      <DialogHead title={heading ?? 'إضافة مستخدم'} small={heading ? 'من هو، وأين. تُحفظ الصلاحية معه مباشرة.' : 'من هو، وماذا سيعمل، وأين. يدخل بعدها بحسابه المؤسسي، فلا تُنشأ له كلمة مرور هنا.'} onClose={onClose} />
      <div className="dialog-content au-form" data-testid="add-user-dialog">
        {noAdd && <div className="note red" role="alert">لا تملك حق «إضافة المستخدمين إلى الوحدة»{at ? ' في «' + at.name + '»' : ''}؛ يمنحه لك مدير الصلاحيات العام.</div>}

        <section className="au-step" aria-labelledby="au-who">
          <h3 id="au-who"><i>1</i> من هو؟</h3>
          {who ? (
            <div className="au-person on" data-testid="add-user-card">
              <span>
                <b>{whoName(who)}</b>
                <small>
                  {who.kind === 'PERSON' ? personLine(who.person) : who.kind === 'HR' ? [who.person.employeeNo, who.person.unitName, who.person.positionTitle].filter(Boolean).join(' · ')
                    : <span className="latin">{who.login.userId}</span>}
                </small>
                {who.kind === 'PERSON' && who.person.roles && <small>لديه الآن: {who.person.roles}</small>}
                {who.kind === 'HR' && !who.person.personId && <small data-testid="add-user-import">يُستورد سجله من الموارد البشرية عند الإضافة.</small>}
                {who.kind === 'LOGIN' && <small className={loginNote(who.login).warn ? 'au-warn' : undefined}>{loginNote(who.login).text}</small>}
              </span>
              {!person && <button type="button" className="button compact" onClick={() => (setWho(null), setError(null))}>تغيير</button>}
            </div>
          ) : fresh ? (
            <div className="au-fresh" data-testid="add-user-fresh">
              <label className="field">
                <span>رقم المستخدم الذي يدخل به</span>
                <input dir="ltr" data-focus autoFocus placeholder="u1234567" value={fresh.userId} maxLength={64} data-testid="add-user-fresh-id"
                  onChange={(e) => setFresh({ ...fresh, userId: e.target.value })} onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), addFresh())} />
              </label>
              <label className="field">
                <span>الاسم (اختياري)</span>
                <input value={fresh.name} maxLength={200} data-testid="add-user-fresh-name" onChange={(e) => setFresh({ ...fresh, name: e.target.value })}
                  onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), addFresh())} />
              </label>
              <p className="au-note">لا تُنشأ له كلمة مرور هنا: يدخل بحسابه المؤسسي بهذا الرقم، ويظهر اسمه ورقمه العسكري عند أول دخول.</p>
              <div className="pd-save">
                <button type="button" className="button compact" onClick={() => (setFresh(null), setError(null))}>رجوع إلى البحث</button>
                <button type="button" className="button compact primary" disabled={searching || !fresh.userId.trim()} onClick={addFresh} data-testid="add-user-fresh-ok">{searching ? 'جارٍ التحقق…' : 'متابعة'}</button>
              </div>
            </div>
          ) : (
            <>
              <div className="au-search">
                <input
                  type="search"
                  aria-label="الاسم أو الرقم العسكري أو رقم المستخدم"
                  placeholder="الاسم، أو الرقم العسكري، أو رقم المستخدم مثل u1234567"
                  value={text}
                  onChange={(e) => setText(e.target.value)}
                  onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), search(true))}
                  data-testid="add-user-search"
                  data-focus
                  autoFocus
                />
                <button className="button" type="button" disabled={searching} onClick={() => search(true)}>بحث</button>
              </div>
              {found && (
                <ul className="au-hits" aria-label="نتائج البحث">
                  {found.people.map((p) => (
                    <li key={p.personId}>
                      <button type="button" className="au-person" disabled={!!p.lock} onClick={() => pick({ kind: 'PERSON', person: p })} data-testid="add-user-hit" data-person={p.personId}>
                        <span>
                          <b>{p.displayName}</b>
                          <small>{personLine(p)}</small>
                          {(p.lock || p.roles) && <small className={p.lock ? 'au-warn' : undefined}>{p.lock ?? 'لديه الآن: ' + p.roles}</small>}
                        </span>
                        <span className="au-tag">في تمركز</span>
                      </button>
                    </li>
                  ))}
                  {found.hr && (
                    <li>
                      <button type="button" className="au-person" onClick={() => pick({ kind: 'HR', person: found.hr! })} data-testid="add-user-hit-hr">
                        <span>
                          <b>{found.hr.displayName}</b>
                          <small>{[found.hr.employeeNo, found.hr.unitName, found.hr.positionTitle].filter(Boolean).join(' · ')}</small>
                        </span>
                        <span className="au-tag">من الموارد البشرية</span>
                      </button>
                    </li>
                  )}
                  {found.login && (
                    <li>
                      <button type="button" className="au-person" onClick={() => pick({ kind: 'LOGIN', login: found.login!, name: '' })} data-testid="add-user-hit-login">
                        <span>
                          <b>{found.login.displayName ?? 'إضافة رقم المستخدم'} <span className="latin">{found.login.userId}</span></b>
                          <small className={loginNote(found.login).warn ? 'au-warn' : undefined}>{loginNote(found.login).text}</small>
                        </span>
                        <span className="au-tag">جديد</span>
                      </button>
                    </li>
                  )}
                  {found.people.length > 0 && !found.login && !found.hr && (
                    <li className="au-more">ليس في القائمة؟ اكتب رقمه العسكري أو رقم المستخدم كاملاً ثم «بحث».</li>
                  )}
                </ul>
              )}
              <button type="button" className="button compact au-new" onClick={startFresh} data-testid="add-user-new">＋ غير موجود؟ أضفه مستخدماً جديداً</button>
              {found?.note && <p className="au-note au-warn">{found.note}</p>}
              {nothing && !found?.note && !searching && (
                <p className="au-note">لا أحد بهذا الاسم. إن لم يكن قد دخل تمركز من قبل فاكتب رقمه العسكري أو رقم المستخدم الذي يدخل به (أحرف لاتينية وأرقام).</p>
              )}
            </>
          )}
          {who?.kind === 'LOGIN' && !who.login.displayName && (
            <label className="field">
              <span>الاسم (اختياري)</span>
              <input aria-label="الاسم" value={who.name} maxLength={200} onChange={(e) => setWho({ ...who, name: e.target.value })} />
            </label>
          )}
        </section>

        {!heading && <section className="au-step" aria-labelledby="au-what">
          <h3 id="au-what"><i>2</i> ماذا سيعمل؟</h3>
          <div className="au-roles" role="radiogroup" aria-labelledby="au-what">
            {roles.filter((r) => r.first).map((r) => (
              <RoleCard key={r.code} code={r.code} on={code === r.code} name={r.name} does={r.does} lock={r.lock} onPick={choose} />
            ))}
            <RoleCard code={NONE} on={code === NONE} name="بلا صلاحية الآن" does="يُضاف إلى الوحدة فقط، وتُحدد صلاحياته لاحقاً." lock={null} onPick={choose} />
          </div>
          {others.length > 0 && (
            <label className="field au-other">
              <span>صلاحية أخرى</span>
              <select aria-label="صلاحية أخرى" value={role && !role.first ? role.code : ''} data-testid="add-user-other"
                onChange={(e) => e.target.value && choose(e.target.value)}>
                <option value="">اختر…</option>
                {others.map((r) => (
                  <option key={r.code} value={r.code} disabled={!!r.lock}>{r.name}{r.lock ? ' — ' + r.lock : ''}</option>
                ))}
              </select>
              {role && !role.first && role.does && <small>{role.does}</small>}
            </label>
          )}
        </section>}
        {heading && role?.lock && <div className="note red" role="alert">{role.lock}</div>}

        {needsUnit ? (
          <section className="au-step" aria-labelledby="au-where">
            <h3 id="au-where"><i>{heading ? 2 : 3}</i> أين؟</h3>
            <div className="au-unit">
              <span><b data-testid="add-user-unit">{at ? at.name : 'لم تُختر وحدة بعد'}</b>{path && <small>{path}</small>}</span>
              <button type="button" className="button compact" onClick={() => setPicking(!picking)} aria-expanded={picking || !at} data-testid="add-user-unit-change">{picking ? 'إغلاق القائمة' : at ? 'تغيير الوحدة' : 'اختيار الوحدة'}</button>
            </div>
            {(picking || !at) && (
              <div className="au-tree">
                <UnitTree source={source} label="الوحدات" searchLabel="بحث عن وحدة" search="اسم الوحدة أو رمزها…" selected={at?.id ?? null} openSingleRoot
                  onSelect={(u) => (setAt({ id: u.id, name: u.name }), setPicking(false))} testId="add-user-tree" />
              </div>
            )}
            {role && (
              <label className="au-check">
                <input type="checkbox" checked={below} onChange={(e) => setBelow(e.target.checked)} data-testid="add-user-below" /> تشمل الوحدات التابعة لها
              </label>
            )}
            {role && (
              <details className="au-dates" data-testid="add-user-dates">
                <summary>المسمى والمدة (اختياري)</summary>
                <label className="field"><span>المسمى</span><input value={title} maxLength={200} onChange={(e) => setTitle(e.target.value)} /></label>
                <div className="row">
                  <label className="field"><span>تبدأ في (فارغ = الآن)</span><input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
                  <label className="field"><span>تنتهي في (فارغ = مستمرة)</span><input type="date" value={until} onChange={(e) => setUntil(e.target.value)} /></label>
                </div>
              </details>
            )}
          </section>
        ) : (
          role && <p className="au-note">هذه الصلاحية على النظام كله، ولا تحتاج إلى اختيار وحدة.</p>
        )}

        {role?.needsReason && (
          <section className="au-step" aria-labelledby="au-why">
            <h3 id="au-why"><i>{heading ? 2 : 3}</i> السبب</h3>
            <input aria-label="سبب المنح" placeholder="لماذا تُمنح له؟ يُحفظ في سجل التدقيق" value={reason} maxLength={300} onChange={(e) => setReason(e.target.value)} data-testid="add-user-reason" />
            {needsSure(who, role) && (
              <label className="au-check">
                <input type="checkbox" checked={sure} onChange={(e) => setSure(e.target.checked)} data-testid="add-user-sure" />
                <span>تأكدت من رقم المستخدم <b className="latin">{who ? whoLogin(who) : ''}</b>: من يدخل به يصبح صاحب هذه الصلاحية.</span>
              </label>
            )}
          </section>
        )}
        {error && <div className="error-text" role="alert" data-testid="add-user-error">{error}</div>}
      </div>
      <div className="dialog-actions au-actions">
        <span className="au-say" aria-live="polite" data-testid="add-user-say">{who && !why ? sentence(who, role, at, below) : why}</span>
        <button className="button" onClick={onClose}>إلغاء</button>
        <button className="button primary" disabled={!!why || busy || !!noAdd} onClick={save} data-testid="add-user-save">{busy ? 'جارٍ الإضافة…' : 'إضافة'}</button>
      </div>
    </Dialog>
  );
}

function RoleCard({ code, on, name, does, lock, onPick }: { code: string; on: boolean; name: string; does: string | null; lock: string | null; onPick: (code: string) => void }) {
  return (
    <label className={'au-role' + (on ? ' on' : '') + (lock ? ' off' : '')} data-role={code || 'NONE'}>
      <input type="radio" name="au-role" checked={on} disabled={!!lock} onChange={() => onPick(code)} />
      <span>
        <b>{name}</b>
        <small>{does}</small>
        {lock && <small className="au-lock"><Icon name="lock" /> {lock}</small>}
      </span>
    </label>
  );
}
