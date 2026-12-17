import { useEffect, useState } from 'react';
import { api, type Administrator } from '../api/client';
import { useApp } from '../lib/app';
import { fullTime } from '../lib/dates';
import { AddUserDialog } from './access/AddUserDialog';
import { addedText } from './access/newUser';
import { PermissionsDialog } from './access/PermissionsDialog';

/**
 * «مديرو النظام» (ADR-103): who they are, and removal with a reason; the last effective administrator and permanent platform
 * accounts cannot be removed here. Adding one is «إضافة مستخدم» with «مدير النظام» already chosen — the same form as for every
 * other user (owner, 16 Dec 2026; ADR-133). «تعديل الصلاحيات» opens everything the person holds (ADR-136).
 */
export function AdminLifecycle() {
  const app = useApp();
  const [admins, setAdmins] = useState<Administrator[]>([]);
  const [adding, setAdding] = useState(false);
  const [editing, setEditing] = useState<string | null>(null);
  const [ending, setEnding] = useState<Administrator | null>(null);
  const [endReason, setEndReason] = useState('');
  const [busy, setBusy] = useState(false);

  const load = () => api.listAdministrators().then(setAdmins).catch((e: Error) => app.toast(e.message));
  useEffect(() => { void load(); }, []);
  const effectiveCount = admins.filter((a) => a.effective).length;

  const end = async () => {
    if (!ending || endReason.trim().length < 3) return;
    setBusy(true);
    try {
      await api.endAdministrator(ending.personId, endReason.trim());
      setEnding(null);
      setEndReason('');
      await load();
      app.toast('سُحبت صلاحية مدير النظام (مسجلة في التدقيق)');
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card padding" data-testid="admin-lifecycle" style={{ gridColumn: '1 / -1' }}>
      <div className="flex spread">
        <h2>مديرو النظام والمطوّرون</h2>
        <button className="button small" data-testid="admin-add" onClick={() => setAdding(true)}>＋ إضافة مدير نظام</button>
      </div>
      <p className="micro muted" style={{ margin: '6px 0 12px' }}>
        يُضاف مدير النظام كما يُضاف أي مستخدم: ابحث عنه، ثم اكتب السبب. «مدير النظام»: تهيئة النظام وإدارة المستخدمين والصلاحيات.
        «مطوّر النظام»: صلاحية كاملة على كل شيء، ولا يمنحها إلا مطوّر.
      </p>

      {adding && (
        <AddUserDialog
          role="SYSTEM_ADMIN"
          onClose={() => setAdding(false)}
          onAdded={(added) => {
            setAdding(false);
            void load();
            app.toast(addedText(added));
          }}
        />
      )}

      {editing && <PermissionsDialog personId={editing} onClose={() => setEditing(null)} onChanged={() => void load()} />}

      {admins.length === 0 && <p className="micro muted">لا يوجد مديرو نظام حالياً.</p>}

      {admins.map((a) => (
        <div key={a.personId} className="key-value" data-testid="admin-row" style={{ alignItems: 'center' }}>
          <span>
            <b>{a.displayName}</b>
            {a.role === 'DEVELOPER' && <small className="muted" data-testid="admin-role-badge"> · مطوّر نظام</small>}
            {a.platform && <small className="muted"> · حساب منصة</small>}
            {!a.effective && <small> · غير فعّال (وحدته أو حسابه موقوف)</small>}
            <br />
            <small className="muted" dir="ltr">{a.username}</small>
            {a.employeeNumber && <small className="muted"> · {a.employeeNumber}</small>}
            {a.grantedAt && <small className="muted"> · منذ {fullTime(a.grantedAt)}</small>}
            {a.grantedBy && <small className="muted"> · بواسطة {a.grantedBy}</small>}
          </span>
          <span className="flex" style={{ gap: 8 }}>
            <button className="button small" data-testid="admin-edit" onClick={() => setEditing(a.personId)}>تعديل الصلاحيات</button>
            {!a.platform && (
              <button
                className="button small"
                disabled={busy || (a.effective && effectiveCount <= 1)}
                title={a.effective && effectiveCount <= 1 ? 'لا يُسحب آخر مدير نظام فعّال' : 'سحب صلاحية مدير النظام'}
                onClick={() => { setEnding(a); setEndReason(''); }}
              >
                سحب
              </button>
            )}
          </span>
        </div>
      ))}

      {ending && (
        <div className="card padding" data-testid="admin-end" style={{ marginTop: 12 }}>
          <p>سحب صلاحية {ending.role === 'DEVELOPER' ? 'مطوّر النظام' : 'مدير النظام'} عن <b>{ending.displayName}</b>؟</p>
          <input placeholder="سبب السحب (يُسجل في التدقيق)" value={endReason} onChange={(e) => setEndReason(e.target.value)} style={{ width: '100%' }} />
          <div className="flex" style={{ gap: 8, marginTop: 8 }}>
            <button className="button danger" disabled={busy || endReason.trim().length < 3} onClick={end}>تأكيد السحب</button>
            <button className="button" onClick={() => setEnding(null)}>إلغاء</button>
          </div>
        </div>
      )}
    </section>
  );
}
