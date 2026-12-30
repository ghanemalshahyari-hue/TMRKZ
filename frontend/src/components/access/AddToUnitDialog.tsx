import { useState } from 'react';
import { api, type NewUserAdded, type NewUserSearch } from '../../api/client';
import { Dialog, DialogHead } from '../ui';
import { loginNote, normalLogin, personLine, whoBody, whoName, type Who } from './newUser';
import './addUser.css';

type Unit = { id: string; name: string };
type Method = 'NUMBER' | 'DIRECT';

/**
 * «إضافة مستخدم» in a unit, as «تنقل» does it (owner, 29 Dec 2026; ADR-144): one small window for the unit already chosen, two
 * ways — a number that HR (or TMRKZ) recognises, or the User ID alone without HR — and «حفظ». No permission is asked here: the
 * table opens on the new person's row, where the permissions are ticked. «AddUserDialog» stays for a role that is given at once.
 */
export function AddToUnitDialog({ unit, onClose, onAdded }: { unit: Unit; onClose: () => void; onAdded: (added: NewUserAdded) => void }) {
  const [method, setMethod] = useState<Method>('NUMBER');
  const [text, setText] = useState('');
  const [found, setFound] = useState<NewUserSearch | null>(null);
  const [who, setWho] = useState<Who | null>(null);
  const [userId, setUserId] = useState('');
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const change = (m: Method, login = '') => (setMethod(m), setError(null), login && setUserId(login));
  const typed = (v: string) => (setText(v), setFound(null), setWho(null), setError(null));
  const work = (job: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    job().catch((e: Error) => setError(e.message)).finally(() => setBusy(false));
  };

  const search = () => {
    const q = text.trim();
    if (q.length < 2) return setError('اكتب الرقم العسكري أو رقم المستخدم.');
    work(async () => {
      const r = await api.newUserSearch(q, true);
      setFound(r);
      const open = r.people.filter((p) => !p.lock);
      setWho(r.hr ? { kind: 'HR', person: r.hr } : r.people.length === 1 && open.length === 1 ? { kind: 'PERSON', person: open[0] } : null);
    });
  };

  const add = async (w: Who) => onAdded(await api.addNewUser({ ...whoBody(w), roleCode: null, organizationId: unit.id, includeDescendants: true }));
  const save = () => {
    if (busy) return;
    if (method === 'NUMBER') return who ? work(() => add(who)) : search();
    const login = normalLogin(userId);
    if (!login) return setError('اكتب رقم المستخدم الذي يدخل به: أحرف لاتينية وأرقام، مثل u1234567.');
    // somebody already here under this User ID is added to the unit; a second account is never made
    work(async () => {
      const r = await api.newUserSearch(login, true);
      const same = r.people.find((p) => p.userId?.toLowerCase() === login);
      if (same?.lock) return setError(same.lock);
      if (same) return add({ kind: 'PERSON', person: same });
      if (r.login) return add({ kind: 'LOGIN', login: r.login, name: name.trim() });
      if (r.hr) return add({ kind: 'HR', person: r.hr });
      setError(r.note ?? 'لا يمكن إضافة هذا الرقم.');
    });
  };

  const asLogin = normalLogin(text);
  const nobody = found && !found.hr && !found.people.length;
  return (
    <Dialog open onClose={onClose} className="small-dialog">
      <DialogHead title="إضافة مستخدم" small={'إلى «' + unit.name + '»'} onClose={onClose} />
      <form className="dialog-content au-form au-quick" data-testid="add-user-dialog" noValidate onSubmit={(e) => (e.preventDefault(), save())}>
        <div className="au-methods" role="radiogroup" aria-label="طريقة الإضافة">
          <label className="au-check">
            <input type="radio" name="au-method" checked={method === 'NUMBER'} onChange={() => change('NUMBER')} data-testid="add-by-number" />
            <span>بحث بالرقم العسكري أو رقم المستخدم</span>
          </label>
          <label className="au-check">
            <input type="radio" name="au-method" checked={method === 'DIRECT'} onChange={() => change('DIRECT')} data-testid="add-by-login" />
            <span>إضافة رقم المستخدم بدون ربط الموارد البشرية</span>
          </label>
        </div>

        {method === 'NUMBER' ? (
          <>
            <div className="au-search">
              <input dir="ltr" aria-label="الرقم العسكري أو رقم المستخدم" placeholder="الرقم العسكري أو رقم المستخدم" value={text} data-testid="add-user-search" data-focus autoFocus
                onChange={(e) => typed(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && !who && (e.preventDefault(), search())} />
              <button type="button" className="button" disabled={busy} onClick={search}>بحث</button>
            </div>
            {who && who.kind !== 'LOGIN' && (
              <div className="au-person on" data-testid="add-user-card">
                <span>
                  <b>{whoName(who)}</b>
                  <small>{who.kind === 'PERSON' ? personLine(who.person) : [who.person.employeeNo, who.person.unitName, who.person.positionTitle].filter(Boolean).join(' · ')}</small>
                  {who.kind === 'PERSON' && <small>له حساب في تمركز{who.person.roles ? '، ولديه الآن: ' + who.person.roles : ''}. يُضاف إلى هذه الوحدة أيضاً.</small>}
                </span>
                <span className="au-tag">{who.kind === 'PERSON' ? 'في تمركز' : 'من الموارد البشرية'}</span>
              </div>
            )}
            {found && !who && found.people.length > 0 && (
              <ul className="au-hits" aria-label="نتائج البحث">
                {found.people.map((p) => (
                  <li key={p.personId}>
                    <button type="button" className="au-person" disabled={!!p.lock} data-testid="add-user-hit" data-person={p.personId} onClick={() => setWho({ kind: 'PERSON', person: p })}>
                      <span>
                        <b>{p.displayName}</b>
                        <small>{personLine(p)}</small>
                        {p.lock && <small className="au-warn">{p.lock}</small>}
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            )}
            {nobody && (
              <div className="note" data-testid="add-user-none">
                {found.note ?? 'لم يُعثر على أحد بهذا الرقم.'}
                {found.login && <> {loginNote(found.login).warn ? loginNote(found.login).text : 'يمكنك إضافته برقم المستخدم الذي يدخل به.'}</>}
                {asLogin && (
                  <div>
                    <button type="button" className="button compact" onClick={() => change('DIRECT', asLogin)} data-testid="add-user-switch">
                      إضافته برقم المستخدم <bdi className="latin">{asLogin}</bdi>
                    </button>
                  </div>
                )}
              </div>
            )}
          </>
        ) : (
          <>
            <label className="field">
              <span>رقم المستخدم</span>
              <input dir="ltr" placeholder="u1234567" maxLength={64} value={userId} autoFocus data-testid="add-user-login" onChange={(e) => (setUserId(e.target.value), setError(null))} />
            </label>
            <label className="field">
              <span>الاسم (اختياري، ويظهر من الدليل عند أول دخول)</span>
              <input maxLength={200} value={name} data-testid="add-user-name" onChange={(e) => setName(e.target.value)} />
            </label>
            <p className="au-note">يدخل بحسابه المؤسسي بهذا الرقم، ولا تُنشأ له كلمة مرور هنا.</p>
          </>
        )}
        {error && <div className="error-text" role="alert" data-testid="add-user-error">{error}</div>}
        <button type="submit" hidden />
      </form>
      <div className="dialog-actions">
        <button className="button primary" onClick={save} data-testid="add-user-save" disabled={busy || (method === 'NUMBER' ? !who : !userId.trim())}>{busy ? 'لحظة…' : 'حفظ'}</button>
        <button className="button" onClick={onClose}>إلغاء</button>
      </div>
    </Dialog>
  );
}
