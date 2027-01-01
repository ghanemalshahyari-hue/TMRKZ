import { useEffect, useMemo, useState } from 'react';
import { api, type NewUserOptions, type NewUserPerson } from '../../api/client';
import type { PersonRole, PersonRoles } from '../../api/types';
import { useApp } from '../../lib/app';
import { dubaiISO, fullDate, localDay } from '../../lib/dates';
import { askReason } from '../ask';
import { UnitTree } from '../tree/UnitTree';
import { Dialog, DialogHead, Icon } from '../ui';
import { AddUserDialog, workspaceUnits } from './AddUserDialog';
import { addedText } from './newUser';
import { changeBody, changed, type Change } from './permissions';
import './addUser.css';

/**
 * «تعديل الصلاحيات» (owner, 17 Dec 2026; ADR-136): everything one person holds, opened from the units page and from «مديرو النظام». Each
 * permission is changed — its role, its unit, its end — or taken back, with a reason; another is added by the same form as for
 * everybody. What may not be changed says why, and the server decides again on saving.
 */
export function PermissionsDialog({ personId, organizationId, onClose, onChanged }: {
  personId: string;
  /** the unit the person was opened from: what a manager of one branch may see */
  organizationId?: string;
  onClose: () => void;
  onChanged: () => void;
}) {
  const app = useApp();
  const [view, setView] = useState<PersonRoles | null>(null);
  const [options, setOptions] = useState<NewUserOptions | null>(null);
  const [edit, setEdit] = useState<Change | null>(null);
  const [adding, setAdding] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = () => api.personRoles(personId, organizationId).then(setView).catch((e: Error) => setError(e.message));
  useEffect(() => {
    void load();
    api.newUserOptions(organizationId).then(setOptions).catch((e: Error) => setError(e.message));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [personId, organizationId]);

  const done = (message: string) => {
    setEdit(null);
    setError(null);
    app.toast(message);
    void load();
    onChanged();
  };
  const remove = async (g: PersonRole) => {
    const reason = await askReason('سحب صلاحية «' + g.roleName + '»', { text: 'يتوقف عن ' + (view?.displayName ?? '') + ' كل ما تتيحه فوراً، وتبقى قراراته السابقة كما هي.', ok: 'سحب الصلاحية', min: 3 });
    if (!reason) return;
    api.changeGrant(g.id, { remove: true, reason }).then(() => done('سُحبت صلاحية «' + g.roleName + '»')).catch((e: Error) => setError(e.message));
  };
  const save = (g: PersonRole, c: Change) => {
    setBusy(true);
    setError(null);
    api
      .changeGrant(g.id, changeBody(g, c, localDay, dubaiISO))
      .then((r) => done('عُدّلت الصلاحية: «' + (r.roleName ?? '') + '»'))
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };

  const asPerson: NewUserPerson | null = view && {
    personId: view.personId, displayName: view.displayName, employeeNo: view.employeeNo, userId: view.userId, unitName: null, userOf: null,
    roles: view.grants.map((g) => g.roleName).join('، ') || null, signedIn: true, lock: null,
  };
  const home = organizationId ? app.orgs.find((o) => o.id === organizationId) : undefined;
  if (adding && asPerson)
    // opened from a unit: that unit is chosen already, and one press changes it
    return <AddUserDialog person={asPerson} unit={home ? { id: home.id, name: home.name } : null} onClose={() => setAdding(false)} onAdded={(a) => (setAdding(false), done(addedText(a)))} />;

  return (
    <Dialog open onClose={onClose} className="large-dialog au-dialog">
      <DialogHead eyebrow="تعديل الصلاحيات" title={view?.displayName ?? '…'} small={[view?.employeeNo, view?.userId].filter(Boolean).join(' · ')} onClose={onClose} />
      <div className="dialog-content au-form" data-testid="permissions-dialog">
        {view?.self && <div className="note">هذا حسابك: ترى صلاحياتك هنا، ويغيّرها مدير آخر.</div>}
        {view && !view.grants.length && <p className="au-note">لا صلاحيات له الآن.</p>}
        {view?.grants.map((g) => (
          <section key={g.id} className={'au-step pd-grant' + (edit?.id === g.id ? ' on' : '')} data-testid="permission-row" data-role={g.roleCode}>
            <div className="pd-line">
              <span>
                <b>{g.roleName}</b>
                <small>{g.wholeSystem ? 'النظام كله' : g.scopeText}</small>
                <small>
                  {g.active ? 'منذ ' : 'تبدأ '}{fullDate(g.validFrom)}{g.validTo ? ' حتى ' + fullDate(g.validTo) : ' · مستمرة'}{g.positionTitle ? ' · ' + g.positionTitle : ''}
                </small>
                {g.lock && <small className="au-lock" data-testid="permission-lock"><Icon name="lock" /> {g.lock}</small>}
              </span>
              {!g.lock && edit?.id !== g.id && (
                <span className="pd-acts">
                  <button type="button" className="button compact" data-testid="permission-edit" disabled={!options}
                    onClick={() => (setError(null), setEdit({ id: g.id, roleCode: g.roleCode, unit: null, below: true, title: g.positionTitle ?? '', until: g.validTo ? localDay(g.validTo) : '', reason: '' }))}>
                    تغيير
                  </button>
                  <button type="button" className="button compact danger" data-testid="permission-remove" onClick={() => void remove(g)}>سحب</button>
                </span>
              )}
            </div>
            {edit?.id === g.id && options && (
              <ChangeForm grant={g} change={edit} options={options} busy={busy} onChange={setEdit} onCancel={() => setEdit(null)} onSave={() => save(g, edit)} />
            )}
          </section>
        ))}
        {error && <div className="error-text" role="alert" data-testid="permissions-error">{error}</div>}
      </div>
      <div className="dialog-actions au-actions">
        <span className="au-say">كل تعديل يُحفظ في سجل الإجراءات مع سببه.</span>
        {view && !view.self && !view.platform && <button type="button" className="button" data-testid="permission-add" onClick={() => setAdding(true)}>＋ صلاحية أخرى</button>}
        <button type="button" className="button primary" onClick={onClose}>تم</button>
      </div>
    </Dialog>
  );
}

function ChangeForm({ grant, change, options, busy, onChange, onCancel, onSave }: {
  grant: PersonRole;
  change: Change;
  options: NewUserOptions;
  busy: boolean;
  onChange: (c: Change) => void;
  onCancel: () => void;
  onSave: () => void;
}) {
  const [picking, setPicking] = useState(false);
  const source = useMemo(() => workspaceUnits, []);
  const role = options.roles.find((r) => r.code === change.roleCode) ?? null;
  const needsUnit = !role || role.needsUnit;
  const place = change.unit?.name ?? (grant.wholeSystem ? null : grant.scopeText);
  const missing = change.unit === null && needsUnit && grant.wholeSystem ? 'اختر الوحدة.'
    : !changed(grant, change, localDay) ? 'غيّر الدور أو الوحدة أو المدة.' : change.reason.trim().length < 3 ? 'اكتب سبب التعديل.' : null;
  return (
    <div className="pd-form" data-testid="permission-form">
      <label className="field">
        <span>الصلاحية</span>
        <select aria-label="الصلاحية" value={change.roleCode} data-testid="permission-role" onChange={(e) => onChange({ ...change, roleCode: e.target.value })}>
          {!role && <option value={change.roleCode}>{grant.roleName}</option>}
          {options.roles.map((r) => (
            <option key={r.code} value={r.code} disabled={!!r.lock && r.code !== grant.roleCode}>{r.name}{r.lock && r.code !== grant.roleCode ? ' — ' + r.lock : ''}</option>
          ))}
        </select>
        {role?.does && <small>{role.does}</small>}
      </label>
      {needsUnit ? (
        <>
          <div className="au-unit">
            <span><b data-testid="permission-unit">{place ?? 'لم تُختر وحدة بعد'}</b></span>
            <button type="button" className="button compact" aria-expanded={picking} data-testid="permission-unit-change" onClick={() => setPicking(!picking)}>
              {picking ? 'إغلاق القائمة' : place ? 'تغيير الوحدة' : 'اختيار الوحدة'}
            </button>
          </div>
          {picking && (
            <div className="au-tree">
              <UnitTree source={source} label="الوحدات" searchLabel="بحث عن وحدة" search="اسم الوحدة أو رمزها…" selected={change.unit?.id ?? null} openSingleRoot
                onSelect={(u) => (onChange({ ...change, unit: { id: u.id, name: u.name } }), setPicking(false))} testId="permission-tree" />
            </div>
          )}
          {change.unit && (
            <label className="au-check">
              <input type="checkbox" checked={change.below} onChange={(e) => onChange({ ...change, below: e.target.checked })} /> تشمل الوحدات التابعة لها
            </label>
          )}
          <div className="row">
            <label className="field"><span>المسمى (اختياري)</span><input value={change.title} maxLength={200} onChange={(e) => onChange({ ...change, title: e.target.value })} /></label>
            <label className="field"><span>تنتهي في (فارغ = مستمرة)</span><input type="date" value={change.until} data-testid="permission-until" onChange={(e) => onChange({ ...change, until: e.target.value })} /></label>
          </div>
        </>
      ) : (
        <p className="au-note">هذه الصلاحية على النظام كله، ولا تحتاج إلى اختيار وحدة.</p>
      )}
      <label className="field">
        <span>السبب (يُحفظ في سجل الإجراءات)</span>
        <input value={change.reason} maxLength={300} data-testid="permission-reason" onChange={(e) => onChange({ ...change, reason: e.target.value })} />
      </label>
      <div className="pd-save">
        <span className="au-say" aria-live="polite">{missing}</span>
        <button type="button" className="button compact" onClick={onCancel}>إلغاء</button>
        <button type="button" className="button compact primary" data-testid="permission-save" disabled={!!missing || busy} onClick={onSave}>{busy ? 'جارٍ الحفظ…' : 'حفظ التعديل'}</button>
      </div>
    </div>
  );
}
