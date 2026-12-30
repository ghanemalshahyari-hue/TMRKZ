import { useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import type { AttachmentHost, UnitAttachment, UnitAttachmentsView } from '../api/types';
import { useApp } from '../lib/app';
import { fullDate, todayDubai } from '../lib/dates';
import { askSure } from './ask';
import type { TreeItem, TreeSource } from './tree/tree';
import { UnitTree } from './tree/UnitTree';
import { Dialog, DialogHead, Icon } from './ui';
import './unitAttachments.css';

type Unit = { id: string; name: string };

/** What an attachment covers and until when, in words. */
export function attachmentText(a: Pick<UnitAttachment, 'includeDescendants' | 'subUnits' | 'endsOn' | 'daysLeft'>): string {
  const what = !a.includeDescendants ? 'الوحدة فقط' : a.subUnits ? 'مع وحداتها الفرعية (' + a.subUnits.toLocaleString('en-US') + ')' : 'مع وحداتها الفرعية';
  if (!a.endsOn) return what + ' · بلا تاريخ انتهاء';
  const left = a.daysLeft === 0 ? 'ينتهي اليوم' : a.daysLeft === 1 ? 'ينتهي غداً' : 'حتى ' + fullDate(a.endsOn);
  return what + ' · ' + left;
}

/** The end is near: the same seven days the alert is sent at. */
export const endsSoon = (a: Pick<UnitAttachment, 'daysLeft'>) => a.daysLeft != null && a.daysLeft <= 7;

/** The attachments of one unit, read again whenever the page's data changes. */
export function useAttachments(unitId: string | null, revision: number) {
  const [view, setView] = useState<{ id: string; data: UnitAttachmentsView } | null>(null);
  useEffect(() => {
    if (!unitId) return;
    let mine = true;
    api.unitAttachments(unitId).then((data) => mine && setView({ id: unitId, data })).catch(() => mine && setView(null));
    return () => void (mine = false);
  }, [unitId, revision]);
  return view?.id === unitId ? view.data : null;
}

/** «ملحقة بـ…» and «ملحق بها…» beside a unit's name: what the alert opens on, and what everybody who sees the unit reads. */
export function AttachmentChips({ view }: { view: UnitAttachmentsView | null }) {
  if (!view || !(view.out.length + view.in.length)) return null;
  const names = (l: Unit[]) => [...new Set(l.map((u) => '«' + u.name + '»'))];
  const list = (l: string[]) => l.slice(0, 3).join(' و') + (l.length > 3 ? ' و' + (l.length - 3) + ' غيرها' : '');
  return (
    <span className="ua-chips">
      {view.out.length > 0 && <span className="ua-chip" data-testid="unit-attached-to">ملحقة بـ{list(names(view.out.map((a) => a.host)))}</span>}
      {view.in.length > 0 && <span className="ua-chip" data-testid="unit-has-attached">ملحق بها {list(names(view.in.map((a) => a.unit)))}</span>}
    </span>
  );
}

/** The button both pages show for the chosen unit; it opens the one window. */
export function AttachButton({ unit, view }: { unit: Unit; view: UnitAttachmentsView | null }) {
  const [open, setOpen] = useState(false);
  if (!view || !(view.canAttach || view.out.length + view.in.length + view.below.length)) return null;
  return (
    <>
      <button type="button" className="button compact" data-testid="unit-attach" onClick={() => setOpen(true)}><Icon name="link" /> إلحاق وحدة</button>
      {open && <AttachWindow unit={unit} view={view} onClose={() => setOpen(false)} />}
    </>
  );
}

type Tab = 'out' | 'in' | 'new';

/**
 * «إلحاق وحدة», one window as in «تنقل» (owner, 29 Dec 2026; ADR-146): what is attached, who is attached to us, and a new one.
 * Whoever manages the unit's access attaches it; nothing of the hierarchy, the permissions or the approvals changes.
 */
function AttachWindow({ unit, view, onClose }: { unit: Unit; view: UnitAttachmentsView; onClose: () => void }) {
  const app = useApp();
  const ours = [...view.out, ...view.below];
  const [tab, setTab] = useState<Tab>(ours.length ? 'out' : view.in.length ? 'in' : view.canAttach ? 'new' : 'out');
  const [editing, setEditing] = useState<UnitAttachment | null>(null);
  const go = (t: Tab) => (setEditing(null), setTab(t));
  const end = async (a: UnitAttachment) => {
    if (!(await askSure('إنهاء الإلحاق', { text: '«' + a.unit.name + '» لن تبقى ملحقة بـ«' + a.host.name + '» من الآن.', ok: 'إنهاء', danger: true }))) return;
    api.endAttachment(a.id).then(() => (app.toast('انتهى الإلحاق'), app.bump())).catch((e: Error) => app.toast(e.message));
  };
  const row = (a: UnitAttachment) => (
    <li key={a.id} data-testid="attachment-row" data-soon={!a.endedAt && endsSoon(a) ? '' : undefined}>
      <div>
        <p><b>{a.unit.name}</b> <span className="ua-to">{a.endedAt ? 'كانت ملحقة بـ' : 'ملحقة بـ'}</span> <b>{a.host.name}</b></p>
        <small>{a.endedAt ? fullDate(a.since) + ' ← ' + fullDate(a.endedAt) + ' · ' + a.endReason : attachmentText(a)}{a.note ? ' · ' + a.note : ''}</small>
      </div>
      {a.canChange && (
        <span className="ua-acts">
          <button type="button" className="button compact" data-testid="attachment-edit" onClick={() => (setEditing(a), setTab('new'))}>تعديل</button>
          <button type="button" className="button compact danger" data-testid="attachment-end" onClick={() => end(a)}>إنهاء</button>
        </span>
      )}
    </li>
  );
  const rows = (list: UnitAttachment[], none: string) => (list.length ? <ul className="ua-list">{list.map(row)}</ul> : <p className="ua-none">{none}</p>);
  const tabs: [Tab, string][] = [
    ['out', 'الإلحاقات (' + ours.length + ')'],
    ['in', 'ملحقة بنا (' + view.in.length + ')'],
    ...(view.canAttach ? ([['new', editing ? 'تعديل الإلحاق' : '＋ إلحاق جديد']] as [Tab, string][]) : []),
  ];
  return (
    <Dialog open onClose={onClose} className="small-dialog">
      <DialogHead title="إلحاق وحدة" small={unit.name} onClose={onClose} />
      <div className="dialog-content ua-window" data-testid="unit-attachments">
        <div className="ua-tabs" role="tablist" aria-label="الإلحاق">
          {tabs.map(([k, label]) => (
            <button key={k} type="button" role="tab" aria-selected={tab === k} data-testid={'attach-tab-' + k} onClick={() => (k === 'new' && editing ? undefined : go(k))}>{label}</button>
          ))}
        </div>
        {tab === 'out' && (
          <>
            {rows(ours, 'لا وحدة من وحداتكم ملحقة بجهة أخرى.')}
            {view.ended.length > 0 && <details data-testid="attachments-past"><summary>ما انتهى ({view.ended.length})</summary><ul className="ua-list">{view.ended.map(row)}</ul></details>}
          </>
        )}
        {tab === 'in' && rows(view.in, 'لا وحدة ملحقة بكم.')}
        {tab === 'new' && <AttachForm key={editing?.id ?? 'new'} unit={unit} editing={editing} onSaved={() => go('out')} onCancel={editing ? () => go('out') : onClose} />}
      </div>
    </Dialog>
  );
}

function AttachForm({ unit, editing, onSaved, onCancel }: { unit: Unit; editing: UnitAttachment | null; onSaved: () => void; onCancel: () => void }) {
  const app = useApp();
  // the unit itself, when nothing lies below it to choose from
  const [leaf, setLeaf] = useState(!!editing);
  const [mine, setMine] = useState<Unit | null>(editing?.unit ?? null);
  const [host, setHost] = useState<Unit | null>(editing?.host ?? null);
  const [subs, setSubs] = useState(editing?.includeDescendants ?? false);
  const [endsOn, setEndsOn] = useState(editing?.endsOn ?? '');
  const [note, setNote] = useState(editing?.note ?? '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    if (editing) return;
    let live = true;
    api.orgChildren(unit.id).then((k) => live && !k.length && (setLeaf(true), setMine(unit))).catch(() => undefined);
    return () => void (live = false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [unit.id]);
  const ownUnits = useMemo<TreeSource<TreeItem>>(() => ({
    roots: () => api.orgChildren(unit.id).then((k) => [{ id: unit.id, name: unit.name, childCount: k.length }]),
    children: (id) => api.orgChildren(id),
    search: (q, signal) => api.orgSearch(q, signal, { under: [unit.id] }).then((l) => l.map((item) => ({ item, path: (item.path ?? []).map((x) => x.name).join(' ‹ ') }))),
  }), [unit.id, unit.name]);
  const hostUnits = useMemo<TreeSource<AttachmentHost>>(() => {
    const of = mine?.id ?? unit.id;
    return {
      roots: () => api.attachmentHosts(of, {}),
      children: (parent) => api.attachmentHosts(of, { parent }),
      search: (q) => api.attachmentHosts(of, { q }).then((l) => l.map((item) => ({ item, path: item.path ?? '' }))),
    };
  }, [mine?.id, unit.id]);
  const save = () => {
    if (busy) return;
    if (!mine || !host) return setError(mine ? 'اختر الجهة التي تُلحق بها.' : 'اختر الوحدة التي ستُلحق.');
    setBusy(true);
    setError('');
    const body = { includeDescendants: subs, endsOn: endsOn || null, note: note.trim() || null };
    (editing ? api.changeAttachment(editing.id, body).then(() => 'حُفظ تعديل الإلحاق') : api.attachUnit(mine.id, { hostId: host.id, ...body }).then((r) => (r.hostTold
      ? 'أُلحقت الوحدة، وأُبلغت الجهة المستضيفة' : 'أُلحقت الوحدة. لا مسؤول معيّن في «' + host.name + '»، فلم يصل التنبيه إلى أحد؛ أبلغها بنفسك.')))
      .then((said) => (app.toast(said), app.bump(), onSaved()))
      .catch((e: Error) => (setError(e.message), setBusy(false)));
  };
  return (
    <form className="ua-form" data-testid="attach-dialog" noValidate onSubmit={(e) => (e.preventDefault(), save())}>
      <Picker label="الوحدة التي ستُلحق" chosen={mine} fixed={leaf} testId="attach-unit" source={ownUnits} onChoose={(u) => (setMine(u), setHost(null), setError(''))} />
      {mine && <Picker label="تُلحق بـ" chosen={host} fixed={!!editing} testId="attach-host" source={hostUnits}
        disabled={(h) => (h.own ? 'في سلسلة الوحدة نفسها' : null)} onChoose={(u) => (setHost(u), setError(''))} />}
      <div className="ua-choice" role="radiogroup" aria-label="ما الذي يُلحق">
        <label><input type="radio" name="ua-subs" checked={!subs} data-testid="attach-one" onChange={() => setSubs(false)} /> الوحدة فقط</label>
        <label><input type="radio" name="ua-subs" checked={subs} data-testid="attach-branch" onChange={() => setSubs(true)} /> الوحدة مع وحداتها الفرعية</label>
      </div>
      <div className="ua-pair">
        <label className="field"><span>ينتهي في (اختياري)</span><input type="date" min={todayDubai()} value={endsOn} data-testid="attach-ends" onChange={(e) => setEndsOn(e.target.value)} /></label>
        <label className="field"><span>ملاحظات (اختياري)</span><input value={note} maxLength={300} data-testid="attach-note" onChange={(e) => setNote(e.target.value)} /></label>
      </div>
      {error && <div className="error-text" role="alert">{error}</div>}
      <div className="ua-save">
        <button type="submit" className="button primary" disabled={busy} data-testid="attach-save">{busy ? 'لحظة…' : editing ? 'حفظ' : 'حفظ الإلحاق'}</button>
        <button type="button" className="button" onClick={onCancel}>إلغاء</button>
      </div>
    </form>
  );
}

/** One unit chosen by a search or from the tree; then its name, and «تغيير». */
function Picker<T extends TreeItem>({ label, chosen, fixed, testId, source, disabled, onChoose }: {
  label: string; chosen: Unit | null; fixed: boolean; testId: string; source: TreeSource<T>; disabled?: (u: T) => string | null; onChoose: (u: Unit | null) => void;
}) {
  return (
    <div className="ua-pick" data-testid={testId}>
      <span className="ua-label">{label}</span>
      {chosen ? (
        <div className="ua-chosen"><b>{chosen.name}</b>{!fixed && <button type="button" className="button compact" onClick={() => onChoose(null)}>تغيير</button>}</div>
      ) : (
        <div className="ua-tree"><UnitTree source={source} label={label} search="ابحث بالاسم، أو اختر من القائمة" searchLabel={label} openSingleRoot minSearch={2} disabled={disabled} onSelect={(u) => onChoose({ id: u.id, name: u.name })} /></div>
      )}
    </div>
  );
}
