import { useState } from 'react';
import { MAPPED_FIELDS, choicesFor, findVariables, mappedValue, type DirectoryForm, type DirectoryVariable } from '../lib/integrationSettings';

const short = (s: string) => (s.length > 60 ? s.slice(0, 60) + '…' : s);

/**
 * The variables the directory returned for the test user, and which of them the app reads for each of its fields (ADR-152).
 * Every choice shows its real value beside it, so the right one is recognised by looking. Nothing is saved until «حفظ الاختيار».
 */
export function DirectoryVariables({ form, saved, variables, busy, onPick, onSave, refreshes }: {
  form: DirectoryForm;
  /** the names in force now, to say what changed; null when no directory is set up yet */
  saved: DirectoryForm | null;
  variables: DirectoryVariable[];
  busy: boolean;
  onPick: (p: Partial<DirectoryForm>) => void;
  onSave: () => void;
  /** the save also reads everyone already registered again (ADR-159) */
  refreshes: boolean;
}) {
  const [words, setWords] = useState('');
  const name = (key: keyof DirectoryForm) => String(form[key] ?? '').trim();
  const changed = MAPPED_FIELDS.filter((f) => !saved || name(f.key) !== String(saved[f.key] ?? '').trim());
  const missing = MAPPED_FIELDS.filter((f) => f.required && mappedValue(variables, f.key, name(f.key)) == null);
  const usedFor = (v: DirectoryVariable) =>
    MAPPED_FIELDS.filter((f) => f.key !== 'userObjectClass' && name(f.key).toLowerCase() === v.name.toLowerCase());
  const shown = findVariables(variables, words);
  return (
    <>
      <h3 className="int-inspect-h">اختر المتغير الصحيح لكل حقل</h3>
      <div className="int-attr-scroll int-pick">
        <table className="int-attr-table" data-testid="directory-pick">
          <thead><tr><th>الحقل في تمركز</th><th>المتغير في الدليل</th><th>ما سيقرؤه تمركز</th></tr></thead>
          <tbody>
            {MAPPED_FIELDS.map((f) => {
              const current = name(f.key);
              const value = mappedValue(variables, f.key, current);
              const choices = choicesFor(variables, f.key);
              const listed = choices.find((c) => c.name.toLowerCase() === current.toLowerCase());
              return (
                <tr key={f.key}>
                  <td>{f.label}</td>
                  <td>
                    <select dir="ltr" aria-label={'متغير ' + f.label} value={listed ? listed.name : current} disabled={busy} onChange={(e) => onPick({ [f.key]: e.target.value } as Partial<DirectoryForm>)}>
                      {!f.required && <option value="">{f.key === 'displayNameAttribute' ? 'تلقائي (displayName ثم cn)' : 'لا يُقرأ'}</option>}
                      {current && !listed && <option value={current}>{current} (غير موجود)</option>}
                      {f.required && !current && <option value="">—</option>}
                      {choices.map((c) => <option key={c.name} value={c.name}>{c.value ? c.name + ' = ' + short(c.value) : c.name}</option>)}
                    </select>
                  </td>
                  <td>
                    {value != null ? <bdi>{value}</bdi>
                      : current ? <span className="int-missing">لا يوجد متغير بهذا الاسم لهذا المستخدم</span>
                        : f.key === 'displayNameAttribute' ? <bdi>{mappedValue(variables, f.key, 'displayName') ?? mappedValue(variables, f.key, 'cn') ?? '—'}</bdi>
                          : <span className="muted">لا يُقرأ</span>}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {saved && changed.some((f) => f.key === 'uuidAttribute') && (
        <p className="note orange" style={{ marginTop: 8 }}>
          «المعرّف الثابت» هو ما يعرف به تمركز الحسابات التي دخلت من قبل. غيّره فقط إن كان المحفوظ خاطئاً: قد يلزم بعده ربط تلك الحسابات من جديد.
        </p>
      )}
      <div className="flex" style={{ gap: 10, marginTop: 10, flexWrap: 'wrap' }}>
        <button type="button" className="button primary" data-testid="directory-pick-save" disabled={busy || !changed.length} onClick={onSave}>
          {refreshes ? 'حفظ الاختيار وتحديث المستخدمين' : 'حفظ الاختيار'}
        </button>
        <span className="micro muted" data-testid="directory-pick-state">
          {changed.length ? 'لم يُحفظ بعد: ' + changed.map((f) => f.label).join('، ') : 'هذا هو المستخدم حالياً.'}
          {missing.length > 0 && <span className="int-missing"> · يحتاج إلى اختيار: {missing.map((f) => f.label).join('، ')}</span>}
        </span>
      </div>
      <div className="flex spread" style={{ gap: 10, marginTop: 14, flexWrap: 'wrap' }}>
        <h3 className="int-inspect-h" style={{ margin: 0 }}>كل ما أعاده الدليل لهذا المستخدم ({variables.length})</h3>
        <input className="int-find" type="search" dir="auto" placeholder="ابحث بالاسم أو القيمة" aria-label="بحث في متغيرات الدليل" value={words} onChange={(e) => setWords(e.target.value)} />
      </div>
      <div className="int-attr-scroll" style={{ marginTop: 6 }}>
        <table className="int-attr-table" data-testid="directory-variables">
          <thead><tr><th>المتغير</th><th>القيمة</th><th>يستخدمه تمركز في</th></tr></thead>
          <tbody>
            {shown.map((v) => (
              <tr key={v.name}>
                <td><bdi>{v.name}</bdi></td>
                <td><bdi>{v.values.map(short).join('، ')}</bdi>{v.binary ? <span className="pill" style={{ marginInlineStart: 6 }}>قيمة ثنائية</span> : null}</td>
                <td>{usedFor(v).map((f) => <span key={f.key} className="pill green" style={{ marginInlineEnd: 4 }}>{f.label}</span>)}</td>
              </tr>
            ))}
            {!shown.length && <tr><td colSpan={3} className="muted">لا شيء يطابق البحث.</td></tr>}
          </tbody>
        </table>
      </div>
    </>
  );
}
