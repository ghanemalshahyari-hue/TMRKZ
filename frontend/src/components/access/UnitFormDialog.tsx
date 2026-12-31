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
  const [name, setName] = useState(unit?.name ?? '');
  const [parent, setParent] = useState(parentId);
  const [main, setMain] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const save = () => {
    if (!name.trim()) return setError('اسم الوحدة مطلوب.');
    setBusy(true);
    setError('');
    (unit ? api.updateUnit(unit.id, { name: name.trim(), parentId: parent || null }) : api.createUnit({ name: name.trim(), parentId: parent || undefined, main }))
      .then((u) => (app.toast(unit ? 'حُدثت بيانات الوحدة' : 'أُنشئت الوحدة'), app.bump(), onSaved({ id: u.id, name: u.name })))
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };
  return (
    <Dialog open onClose={onClose} className="small-dialog">
      <DialogHead title={unit ? 'تعديل بيانات الوحدة' : 'وحدة جديدة'} small={unit?.name} onClose={onClose} />
      <div className="dialog-content" data-testid="unit-form">
        <label className="field"><span>اسم الوحدة</span><input value={name} onChange={(e) => setName(e.target.value)} />
          <small className="muted">كما هو في الدليل المؤسسي؛ بالاسم يعرف تمركز وحدة من يدخل بحسابه.</small></label>
        <label className="field"><span>الوحدة الأم</span>
          <select value={parent} onChange={(e) => setParent(e.target.value)}>
            <option value="">بلا (في أعلى الهيكل)</option>
            {app.orgs.filter((o) => o.id !== unit?.id).map((o) => <option key={o.id} value={o.id}>{'—'.repeat(o.depth)} {o.name}</option>)}
          </select>
        </label>
        {!unit && (
          <label className="check-label"><input type="checkbox" checked={main} onChange={(e) => setMain(e.target.checked)} data-testid="unit-main" />
            <span><b>هذه وحدة رئيسية</b> <small className="muted">وما تحتها وحدات فرعية لها.</small></span>
          </label>
        )}
        <div className="error-text" role="alert">{error}</div>
      </div>
      <div className="dialog-actions">
        <button className="button primary" disabled={busy} onClick={save}>{unit ? 'حفظ' : 'إنشاء'}</button>
        <button className="button" onClick={onClose}>إلغاء</button>
      </div>
    </Dialog>
  );
}
