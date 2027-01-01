import { useEffect, useRef, useState } from 'react';
import { api, type SelfApprovalRule } from '../api/client';
import type { OrgBranch } from '../api/types';
import { useApp } from '../lib/app';
import { askSure } from './ask';
import { UnitTree } from './tree/UnitTree';
import type { TreeSource } from './tree/tree';
import { Dialog, DialogHead } from './ui';
import './selfApproval.css';

const units: TreeSource<OrgBranch> = {
  roots: () => api.orgRoots(),
  children: (id) => api.orgChildren(id),
  search: (q, signal) =>
    api.orgSearch(q, signal).then((r) => r.map((o) => ({ item: o, path: (o.path ?? []).map((x) => x.name).join(' ‹ '), trail: (o.path ?? []).map((x) => x.id), chain: o.path ?? [] }))),
};
const NOBODY = 'لا أحد بعد: يلزم شخص يحمل «مقدم طلب» وصلاحية الاعتماد';
const stages = (r: { chain: boolean; unitOperations: boolean }) => [r.chain && 'السلسلة الهرمية', r.unitOperations && 'عمليات الوحدة'].filter(Boolean).join('، ');

/**
 * «اعتماد مقدّم الطلب لطلبه» as in «تنقل» (owner, 31 Dec 2026; ADR-171): the units where whoever holds the approver's right approves a
 * request they made themselves. Everywhere else nobody approves their own request, and the final approval is always somebody else's.
 */
export function SelfApprovalCard() {
  const app = useApp();
  const [rules, setRules] = useState<SelfApprovalRule[] | null>(null);
  const [error, setError] = useState('');
  const [open, setOpen] = useState<SelfApprovalRule | 'new' | null>(null);
  useEffect(() => {
    api.selfApprovals().then(setRules).catch((e: Error) => setError(e.message));
  }, []);
  const remove = async (r: SelfApprovalRule) => {
    if (!(await askSure('إيقاف اعتماد مقدّم الطلب لطلبه في «' + r.unitName + '»؟', { text: 'الطلبات الجارية ستحتاج معتمداً آخر.', ok: 'إيقاف', danger: true }))) return;
    try {
      setRules(await api.removeSelfApproval(r.unitId));
      app.toast('أُوقف في «' + r.unitName + '»');
    } catch (e) {
      app.toast((e as Error).message);
    }
  };
  return (
    <>
    <section className="card rs-form sa-card" data-testid="self-approval">
      <h3>اعتماد مقدّم الطلب لطلبه</h3>
      <small className="muted">في الوحدات المحددة هنا يستطيع من يحمل صلاحية الاعتماد أن يعتمد الطلب الذي قدّمه بنفسه، بالضغط على «اعتماد» في كل مرحلة يحمل صلاحيتها. في غيرها يبقى الأمر كما هو: لا أحد يعتمد طلبه. يعدّله مدير النظام.</small>
      {error && <p className="error-text" role="alert">{error}</p>}
      {rules && !rules.length && <p className="muted" data-testid="self-none">لا توجد وحدات: لا أحد يعتمد طلبه.</p>}
      {!!rules?.length && (
        <div className="sa-scroll">
          <table className="data-table">
            <thead><tr><th>الوحدة</th><th>النطاق</th><th>المراحل التي يعتمدها لنفسه</th><th>من يستفيد الآن</th><th aria-label="الإجراءات" /></tr></thead>
            <tbody>
              {rules.map((r) => (
                <tr key={r.unitId} data-unit={r.unitId}>
                  <td><b>{r.unitName}</b></td>
                  <td>{r.below ? `مع الوحدات التابعة (${r.under})` : 'الوحدة وحدها'}</td>
                  <td>{stages(r)}</td>
                  <td>{r.people.length ? r.people.join('، ') : <span className="muted">{NOBODY}</span>}</td>
                  <td>
                    <span className="sa-acts">
                      <button type="button" className="button compact" onClick={() => setOpen(r)}>تعديل</button>
                      <button type="button" className="button compact danger" onClick={() => void remove(r)} data-testid="self-remove">إزالة</button>
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <div className="rs-tools"><button type="button" className="button primary" onClick={() => setOpen('new')} data-testid="self-add">إضافة وحدة</button></div>
    </section>
    {/* outside the card: the form styles of the page are not those of the window */}
      {open && <RuleDialog rule={open === 'new' ? null : open} onClose={() => setOpen(null)} onSaved={(list, name) => (setRules(list), setOpen(null), app.toast('حُفظ في «' + name + '»'))} />}
    </>
  );
}

function RuleDialog({ rule, onClose, onSaved }: { rule: SelfApprovalRule | null; onClose: () => void; onSaved: (list: SelfApprovalRule[], name: string) => void }) {
  const [unit, setUnit] = useState(rule && { id: rule.unitId, name: rule.unitName });
  const [below, setBelow] = useState(rule?.below ?? true);
  const [chain, setChain] = useState(rule?.chain ?? true);
  const [unitOperations, setOps] = useState(rule?.unitOperations ?? true);
  const [people, setPeople] = useState<string[] | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const asked = useRef(0);
  const ready = !!unit && (chain || unitOperations);
  useEffect(() => {
    const ticket = ++asked.current;
    setPeople(null);
    setError('');
    if (!unit || !(chain || unitOperations)) return;
    api.selfApprovalPeople({ unitId: unit.id, below, chain, unitOperations })
      .then((p) => ticket === asked.current && setPeople(p), (e: Error) => ticket === asked.current && setError(e.message));
  }, [unit, below, chain, unitOperations]);
  const save = async () => {
    if (!unit) return;
    setBusy(true);
    try {
      onSaved(await api.saveSelfApproval({ unitId: unit.id, below, chain, unitOperations }), unit.name);
    } catch (e) {
      setError((e as Error).message);
      setBusy(false);
    }
  };
  return (
    <Dialog open onClose={onClose} className="large-dialog">
      <DialogHead title={rule ? 'اعتماد مقدّم الطلب لطلبه في «' + rule.unitName + '»' : 'إضافة وحدة إلى «اعتماد مقدّم الطلب لطلبه»'} onClose={onClose} />
      <div className={'dialog-content sa-form' + (rule ? ' one' : '')} data-testid="self-dialog">
        {!rule && (
          <div className="sa-tree">
            <b>الوحدة</b>
            <UnitTree source={units} label="الوحدات" searchLabel="بحث عن وحدة" search="اكتب اسم الوحدة…" selected={unit?.id ?? null} openSingleRoot onSelect={(u) => setUnit({ id: u.id, name: u.name })} testId="self-tree" />
          </div>
        )}
        <div className="sa-choices">
          <p>الوحدة المختارة: <b data-testid="self-unit">{unit?.name ?? 'اختر وحدة من الشجرة'}</b></p>
          <fieldset>
            <legend>النطاق</legend>
            <label><input type="radio" name="sa-scope" checked={below} onChange={() => setBelow(true)} /> <span>الوحدة مع كل الوحدات التابعة<small>أي وحدة تُضاف تحتها لاحقاً تدخل وحدها.</small></span></label>
            <label><input type="radio" name="sa-scope" checked={!below} onChange={() => setBelow(false)} /> <span>هذه الوحدة وحدها<small>تناسب وحدة من مستوى واحد.</small></span></label>
          </fieldset>
          <fieldset>
            <legend>ما يعتمده الشخص لنفسه إذا كان يحمل صلاحيته</legend>
            <label><input type="checkbox" checked={chain} onChange={(e) => setChain(e.target.checked)} /> <span>السلسلة الهرمية</span></label>
            <label><input type="checkbox" checked={unitOperations} onChange={(e) => setOps(e.target.checked)} /> <span>عمليات الوحدة</span></label>
          </fieldset>
          {ready && <div className="note" data-testid="self-people">{people ? <><b>من يستفيد الآن ({people.length}):</b> {people.length ? people.join('، ') : NOBODY}</> : '…'}</div>}
          <p className="micro muted">الاعتماد النهائي يبقى لشخص آخر دائماً. وكل اعتماد لطلب صاحبه يُكتب في «مسار الاعتماد» باسمه.</p>
          {error && <p className="error-text" role="alert">{error}</p>}
        </div>
      </div>
      <div className="dialog-actions">
        <button type="button" className="button" onClick={onClose}>إلغاء</button>
        <button type="button" className="button primary" disabled={!ready || busy} onClick={() => void save()} data-testid="self-save">حفظ</button>
      </div>
    </Dialog>
  );
}
