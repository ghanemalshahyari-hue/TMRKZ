import { useState } from 'react';
import { api } from '../../api/client';
import { useApp } from '../../lib/app';
import { Dialog, DialogHead } from '../ui';

type Unit = { id: string; name: string };

/** A unit made (under a parent, or at the top) or edited: its name and its place. Used by the units page and the permissions page. */
export function UnitFormDialog({ unit = null, parentId = '', onClose, onSaved }: {
  /** The unit being edited; null makes a new one. */
  unit?: Unit | null;
  parentId?: string;
  onClose: () => void;
  onSaved: (unit: Unit) => void;
}) {
  const app = useApp();
  const [code, setCode] = useState('');
  const [name, setName] = useState(unit?.name ?? '');
  const [parent, setParent] = useState(parentId);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const save = () => {
    if (!name.trim() || (!unit && !code.trim())) return setError(unit ? 'اسم الوحدة مطلوب.' : 'أكمل رمز الوحدة واسمها.');
    setBusy(true);
    setError('');
    (unit ? api.updateUnit(unit.id, { name: name.trim(), parentId: parent || null }) : api.createUnit({ code: code.trim(), name: name.trim(), parentId: parent || undefined }))
      .then((u) => (app.toast(unit ? 'حُدثت بيانات الوحدة' : 'أُنشئت الوحدة'), app.bump(), onSaved({ id: u.id, name: u.name })))
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };
  return (
    <Dialog open onClose={onClose} className="small-dialog">
      <DialogHead title={unit ? 'تعديل بيانات الوحدة' : 'وحدة جديدة'} small={unit?.name} onClose={onClose} />
      <div className="dialog-content" data-testid="unit-form">
        {!unit && <label className="field"><span>رمز الوحدة</span><input dir="ltr" value={code} onChange={(e) => setCode(e.target.value)} /></label>}
        <label className="field"><span>اسم الوحدة</span><input value={name} onChange={(e) => setName(e.target.value)} /></label>
        <label className="field"><span>الوحدة الأم</span>
          <select value={parent} onChange={(e) => setParent(e.target.value)}>
            <option value="">بلا (في أعلى الهيكل)</option>
            {app.orgs.filter((o) => o.id !== unit?.id).map((o) => <option key={o.id} value={o.id}>{'—'.repeat(o.depth)} {o.name}</option>)}
          </select>
        </label>
        <div className="error-text" role="alert">{error}</div>
      </div>
      <div className="dialog-actions">
        <button className="button primary" disabled={busy} onClick={save}>{unit ? 'حفظ' : 'إنشاء'}</button>
        <button className="button" onClick={onClose}>إلغاء</button>
      </div>
    </Dialog>
  );
}
