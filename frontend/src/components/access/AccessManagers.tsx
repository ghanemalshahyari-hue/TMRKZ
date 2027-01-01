import { useEffect, useRef, useState, type ReactNode } from 'react';
import { api, type AccessManager, type GrantBody, type ManagerOffer, type ManagerPlace, type NewUserSearch, type UnitManagers } from '../../api/client';
import { useApp } from '../../lib/app';
import { dubaiISO, fullDate, localDay, todayDubai } from '../../lib/dates';
import { ranked } from '../../lib/people';
import { askReason } from '../ask';
import { Dialog, DialogHead, Icon } from '../ui';
import { defaultRights } from './adminText';
import { loginNote, personLine, whoBody, whoName, type Who } from './newUser';
import { endOf, givesSent, managerLine, managerMissing, PLACE_TAG, responsibility, sameScope, singleUnit } from './managers';
import './addUser.css';
import './accessManagers.css';

type Unit = { id: string; name: string };
type Place = ManagerPlace & { depth: number };
/** The choice that leaves an old grant's several units or levels untouched. */
const KEEP = 'KEEP';

const FULL = 'مسؤول إدارة الوصول والصلاحيات';

// ---- the table over the users' permissions -------------------------------------------------------------------------------

/** «مسؤولو إدارة الوصول والصلاحيات» (ADR-167): who manages access over the open unit, those of the units above it first. */
export function ManagersTable({ view, total, onEdit, onChanged }: { view: UnitManagers; total: number; onEdit: (m: AccessManager) => void; onChanged: () => void }) {
  const app = useApp();
  if (!view.managers.length) return null;
  const remove = async (m: AccessManager) => {
    const reason = await askReason('إزالة ' + FULL, { text: ranked({ name: m.displayName, rank: m.rank }) + '. من عيّنهم بهذه الصلاحية تُزال صلاحياتهم معها.', ok: 'إزالة' });
    if (!reason) return;
    api.endMembership(m.grant.id, reason).then(() => (app.toast('أُزيل من مسؤولي إدارة الوصول والصلاحيات'), onChanged())).catch((e: Error) => app.toast(e.message));
  };
  return (
    <section className="am-section" aria-labelledby="am-title" data-testid="managers">
      <h3 id="am-title"><Icon name="shield" /> مسؤولو إدارة الوصول والصلاحيات</h3>
      <div className="am-wrap">
        <table className="am-table">
          <thead>
            <tr><th>المسؤول</th><th>مسؤول عن</th><th>الصلاحيات الإدارية</th><th>ينتهي</th><th>الإجراءات</th></tr>
          </thead>
          <tbody>
            {view.managers.map((m) => {
              const place = responsibility(m.grant);
              const rights = m.rightLabels;
              return (
                <tr key={m.grant.id} data-manager={m.personId}>
                  <td>
                    <b>{ranked({ name: m.displayName, rank: m.rank })}</b>
                    <small>{managerLine(m)}</small>
                    {m.unitName && <small>من {m.unitName}</small>}
                  </td>
                  <td><b>{place.unit}</b>{place.scope && <small>{place.scope}</small>}</td>
                  <td>
                    {rights.length >= total ? <ul className="am-rights"><li><Icon name="check" /> كل الصلاحيات الإدارية</li></ul>
                      : <ul className="am-rights">{rights.map((r) => <li key={r}><Icon name="check" /> {r}</li>)}</ul>}
                    {m.giveNames && <small>يعطي فقط: {m.giveNames.join('، ')}</small>}
                  </td>
                  <td>{m.grant.validTo ? fullDate(m.grant.validTo) : 'بلا نهاية'}{!m.grant.active && <small>يبدأ {fullDate(m.grant.validFrom)}</small>}</td>
                  <td className="am-acts">
                    {m.canEdit && view.offer && <button className="button compact" data-testid="manager-edit" onClick={() => onEdit(m)}>تعديل</button>}
                    {m.canEdit && <button className="button compact danger" data-testid="manager-remove" onClick={() => remove(m)}>إزالة</button>}
                    {!m.canEdit && <small>{m.self ? 'هذا حسابك' : 'يعدّله من عيّنه أو مدير الصلاحيات العام'}</small>}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    </section>
  );
}

// ---- appointing and editing ----------------------------------------------------------------------------------------------

function Step({ n, title, locked, wide, children }: { n: number; title: string; locked?: boolean; wide?: boolean; children: ReactNode }) {
  return (
    <section className={'au-step am-step' + (locked ? ' locked' : '') + (wide ? ' wide' : '')} aria-label={title} data-step={n}>
      <h3><i>{n}</i> {title}</h3>
      {locked ? <p className="au-note">{n === 2 ? 'اختر المستخدم أولاً.' : 'اختر المستخدم والوحدة أولاً.'}</p> : children}
    </section>
  );
}

function Check({ on, label, onFlip, data }: { on: boolean; label: string; onFlip: () => void; data: Record<string, string> }) {
  return (
    <label className={'am-check' + (on ? ' on' : '')}>
      <input type="checkbox" checked={on} onChange={onFlip} {...data} /> <span>{label}</span>
    </label>
  );
}

/**
 * «تعيين مسؤول إدارة الوصول والصلاحيات» in the three steps of «تنقل» (ADR-167): the person, the unit they answer for — the main
 * unit down to their own, and what is under it — then how far, the administrative rights and what they may give. Editing is the
 * same window with the person fixed. The server decides again.
 */
export function ManagerDialog({ unit, offer, edit = null, onClose, onSaved }: {
  unit: Unit;
  offer: ManagerOffer;
  edit?: AccessManager | null;
  onClose: () => void;
  onSaved: (at: Unit, name: string) => void;
}) {
  const old = edit?.grant ?? null;
  const oldUnit = singleUnit(old);
  const [text, setText] = useState('');
  const [found, setFound] = useState<NewUserSearch | null>(null);
  const [searching, setSearching] = useState(false);
  const [who, setWho] = useState<Who | null>(null);
  const [places, setPlaces] = useState<Place[] | null>(null);
  const [opened, setOpened] = useState<Record<string, Place[]>>({});
  const [place, setPlace] = useState<string | null>(old ? oldUnit?.id ?? KEEP : null);
  const [below, setBelow] = useState(oldUnit ? oldUnit.below : true);
  const [rights, setRights] = useState<string[]>(() => old ? old.rights ?? offer.rights.map((r) => r.key) : defaultRights(offer.rights));
  const [gives, setGives] = useState<string[]>(() => old?.gives ?? offer.gives.map((g) => g.code));
  const [until, setUntil] = useState(old?.validTo ? localDay(old.validTo) : '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const asked = useRef(0);
  const person = edit ? edit.personId : who && who.kind !== 'LOGIN' ? who.person.personId ?? null : null;
  const chosen = !!edit || !!who;

  const search = (deep: boolean) => {
    const q = text.trim();
    if (q.length < 2) return deep ? setError('اكتب حرفين على الأقل.') : setFound(null);
    const mine = ++asked.current;
    setSearching(true);
    setError(null);
    api.newUserSearch(q, deep).then((r) => mine === asked.current && setFound(r))
      .catch((e: Error) => mine === asked.current && (setFound(null), setError(e.message)))
      .finally(() => mine === asked.current && setSearching(false));
  };
  useEffect(() => {
    if (chosen) return;
    const t = window.setTimeout(() => search(false), 300);
    return () => window.clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [text, chosen]);

  const children = (p: Place) =>
    api.workspaceTree(p.id).then((list) => setOpened((o) => ({ ...o, [p.id]: list.map((c) => ({ id: c.id, name: c.name, kind: 'BELOW', children: c.childCount, depth: p.depth + 1 })) })))
      .catch((e: Error) => setError(e.message));
  useEffect(() => {
    if (!chosen) return setPlaces(null);
    let alive = true;
    api.managerPlaces(unit.id, person).then((list) => {
      if (!alive) return;
      const chain = list.filter((p) => p.kind !== 'OPEN');
      const rows: Place[] = [...chain.map((p, i) => ({ ...p, depth: i })), ...list.filter((p) => p.kind === 'OPEN').map((p) => ({ ...p, depth: 0 }))];
      if (oldUnit && !rows.some((r) => r.id === oldUnit.id)) rows.unshift({ id: oldUnit.id, name: oldUnit.name, kind: 'NOW', children: 0, depth: 0 });
      setPlaces(rows);
      const own = rows.find((r) => r.kind === 'OWN') ?? rows.find((r) => r.kind === 'OPEN');
      if (!edit) setPlace(own?.id ?? null);
      if (own?.children) void children(own);
    }).catch((e: Error) => alive && setError(e.message));
    return () => { alive = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [chosen, person, unit.id]);

  const rows: Place[] = [];
  const lay = (p: Place) => (rows.push(p), opened[p.id]?.forEach(lay));
  places?.forEach(lay);
  const flip = (list: string[], key: string) => (list.includes(key) ? list.filter((x) => x !== key) : [...list, key]);
  const pick = (w: Who | null) => (setWho(w), setPlace(null), setOpened({}), setError(null));
  const at: Unit | null = place === KEEP ? { id: old!.organization.id, name: old!.organization.name } : rows.find((r) => r.id === place) ?? null;
  const why = managerMissing({ who: chosen, place: at && place, rights, gives });
  const name = edit ? ranked({ name: edit.displayName, rank: edit.rank }) : who ? whoName(who) : '';

  const save = async () => {
    if (why || busy || !at) return;
    setBusy(true);
    setError(null);
    const list = givesSent(offer, rights, gives);
    const end = endOf(until, offer.until);
    try {
      const scope: GrantBody['scope'] = place === KEEP ? sameScope(old!)
        : { mode: 'CUSTOM', all: false, targets: [{ kind: 'ORGANIZATION', id: at.id, includeDescendants: below }] };
      const body = (personId: string): GrantBody => ({
        personId, organizationId: at.id, roleCode: old?.role.code ?? offer.roleCode, positionTitle: old?.positionTitle ?? undefined,
        validFrom: old && !old.active ? old.validFrom : dubaiISO(todayDubai()), validTo: end, scope, rights, gives: list,
      });
      if (old) await api.replaceGrant(old.id, body(edit!.personId), 'تعديل ' + FULL);
      else if (person) await api.createGrant(body(person));
      else await api.addNewUser({ ...whoBody(who!), roleCode: offer.roleCode, organizationId: at.id, includeDescendants: below, validTo: end, rights, gives: list });
      onSaved({ id: at.id, name: at.name }, name);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  const nothing = found && !found.people.length && !found.hr && !found.login;
  return (
    <Dialog open onClose={onClose} className="large-dialog au-dialog am-dialog">
      <DialogHead title={(edit ? 'تعديل ' : 'تعيين ') + FULL} small="من هو، وعن أي وحدة هو مسؤول، وماذا يستطيع." onClose={onClose} />
      <div className="dialog-content au-form am-form" data-testid="manager-dialog">
        <Step n={1} title="المستخدم">
          {chosen ? (
            <div className="au-person on" data-testid="manager-person">
              <span>
                <b>{name}</b>
                <small>{edit ? managerLine(edit) : who!.kind === 'PERSON' ? personLine(who!.person)
                  : who!.kind === 'HR' ? [who!.person.employeeNo, who!.person.unitName].filter(Boolean).join(' · ') : <span className="latin">{who!.login.userId}</span>}</small>
                {who?.kind === 'PERSON' && who.person.roles && <small>لديه الآن: {who.person.roles}</small>}
                {who?.kind === 'LOGIN' && <small className={loginNote(who.login).warn ? 'au-warn' : undefined}>{loginNote(who.login).text}</small>}
              </span>
              {!edit && <button type="button" className="button compact" onClick={() => pick(null)}>تغيير</button>}
            </div>
          ) : (
            <>
              <div className="au-search">
                <input type="search" aria-label="ابحث بالرقم العسكري أو الاسم" placeholder="ابحث بالرقم العسكري أو الاسم" value={text} data-focus autoFocus data-testid="manager-search"
                  onChange={(e) => setText(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), search(true))} />
                <button type="button" className="button" disabled={searching} onClick={() => search(true)}>بحث</button>
              </div>
              {found && !nothing && (
                <ul className="au-hits" aria-label="نتائج البحث">
                  {found.people.map((p) => (
                    <li key={p.personId}>
                      <button type="button" className="au-person" disabled={!!p.lock} data-testid="manager-hit" onClick={() => pick({ kind: 'PERSON', person: p })}>
                        <span><b>{p.displayName}</b><small>{personLine(p)}</small>{p.lock && <small className="au-warn">{p.lock}</small>}</span>
                      </button>
                    </li>
                  ))}
                  {found.hr && (
                    <li><button type="button" className="au-person" data-testid="manager-hit" onClick={() => pick({ kind: 'HR', person: found.hr! })}>
                      <span><b>{found.hr.displayName}</b><small>{[found.hr.employeeNo, found.hr.unitName].filter(Boolean).join(' · ')}</small></span><span className="au-tag">من الموارد البشرية</span>
                    </button></li>
                  )}
                  {found.login && (
                    <li><button type="button" className="au-person" data-testid="manager-hit" onClick={() => pick({ kind: 'LOGIN', login: found.login!, name: '' })}>
                      <span><b>{found.login.displayName ?? 'رقم المستخدم'} <span className="latin">{found.login.userId}</span></b><small className={loginNote(found.login).warn ? 'au-warn' : undefined}>{loginNote(found.login).text}</small></span><span className="au-tag">جديد</span>
                    </button></li>
                  )}
                </ul>
              )}
              {nothing && !searching && <p className="au-note">{found?.note ?? 'لا أحد بهذا الاسم أو الرقم. اكتب الرقم كاملاً ثم «بحث»، أو أضفه أولاً من «إضافة مستخدم».'}</p>}
            </>
          )}
        </Step>

        <Step n={2} title="الوحدة المسؤول عنها" locked={!chosen}>
          {!places ? <p className="au-note">جارٍ عرض الوحدات…</p> : (
            <div className="am-places" role="radiogroup" aria-label="الوحدة المسؤول عنها" data-testid="manager-places">
              {old && !oldUnit && (
                <label className={'am-place' + (place === KEEP ? ' on' : '')}>
                  <i className="am-gap" /><input type="radio" name="am-place" checked={place === KEEP} onChange={() => setPlace(KEEP)} />
                  <span>كما هي الآن: {old.scopeText}</span>
                </label>
              )}
              {rows.map((r) => (
                <div key={r.id} className="am-row" style={{ paddingInlineStart: Math.min(r.depth, 7) * 18 }}>
                  {r.children > 0 && r.kind !== 'ABOVE' ? (
                    <button type="button" className="am-toggle" aria-expanded={!!opened[r.id]} aria-label={(opened[r.id] ? 'إغلاق ' : 'عرض الوحدات التابعة لـ ') + r.name}
                      onClick={() => opened[r.id] ? setOpened(({ [r.id]: _, ...rest }) => rest) : void children(r)}>{opened[r.id] ? '−' : '+'}</button>
                  ) : <i className="am-gap" />}
                  <label className={'am-place' + (place === r.id ? ' on' : '')} data-place={r.id} data-kind={r.kind}>
                    <input type="radio" name="am-place" checked={place === r.id} onChange={() => setPlace(r.id)} />
                    <span>{r.name}</span>
                    {PLACE_TAG[r.kind] && <small className="au-tag">{PLACE_TAG[r.kind]}</small>}
                  </label>
                </div>
              ))}
              {!rows.length && <p className="au-note au-warn">لا توجد وحدات صالحة لهذا الشخص ضمن نطاقك.</p>}
            </div>
          )}
        </Step>

        <Step n={3} title="النطاق والصلاحيات" locked={!chosen || !at} wide>
          {place !== KEEP && (
            <div className="am-scopes" role="radiogroup" aria-label="النطاق">
              {[true, false].map((v) => (
                <label key={String(v)} className={'am-check' + (below === v ? ' on' : '')}>
                  <input type="radio" name="am-scope" checked={below === v} onChange={() => setBelow(v)} data-scope={v ? 'BRANCH' : 'ONE'} />
                  <span>{v ? 'هذه الوحدة والوحدات التابعة' : 'هذه الوحدة فقط'}</span>
                </label>
              ))}
            </div>
          )}
          <fieldset className="am-set">
            <legend>الصلاحيات الإدارية</legend>
            {offer.rights.map((r) => <Check key={r.key} on={rights.includes(r.key)} label={r.label} onFlip={() => setRights(flip(rights, r.key))} data={{ 'data-right': r.key }} />)}
          </fieldset>
          {rights.includes('GRANT') && (
            <fieldset className="am-set" data-testid="manager-gives">
              <legend>الصلاحيات التي يستطيع إعطاءها</legend>
              {offer.gives.map((g) => <Check key={g.code} on={gives.includes(g.code)} label={g.name} onFlip={() => setGives(flip(gives, g.code))} data={{ 'data-give': g.code }} />)}
              {!offer.gives.length && <p className="au-note au-warn">لا تسمح السياسة المنشورة لهذا الدور بإعطاء أي صلاحية.</p>}
            </fieldset>
          )}
          <label className="field am-until">
            <span>حتى تاريخ (اختياري)</span>
            <input type="date" value={until} min={todayDubai()} max={offer.until ? localDay(offer.until) : undefined} onChange={(e) => setUntil(e.target.value)} aria-label="حتى تاريخ" />
            {offer.until && <small>لا يتجاوز نهاية صلاحيتك: {fullDate(offer.until)}</small>}
          </label>
        </Step>
        {error && <div className="error-text am-wide" role="alert" data-testid="manager-error">{error}</div>}
      </div>
      <div className="dialog-actions au-actions">
        <span className="au-say" aria-live="polite" data-testid="manager-say">
          {why ?? `«${name}» مسؤول عن ${place === KEEP ? 'الوحدات نفسها' : '«' + at!.name + '»' + (below ? ' والوحدات التابعة' : ' وحدها')}.`}
        </span>
        <button className="button" onClick={onClose}>إلغاء</button>
        <button className="button primary" disabled={!!why || busy} onClick={save} data-testid="manager-save">{busy ? 'جارٍ الحفظ…' : edit ? 'حفظ' : 'تعيين'}</button>
      </div>
    </Dialog>
  );
}
