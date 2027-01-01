import { useEffect, useMemo, useRef, useState, type CSSProperties, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent, type ReactNode, type RefObject } from 'react';
import { createPortal } from 'react-dom';
import { askReason, askSure } from '../ask';
import {
  ApiError,
  api,
  type BatchPreview,
  type GrantBody,
  type AccessManager,
  type NewUserAdded,
  type UnitManagers,
  type WorkspaceColumn,
  type WorkspaceHistoryRow,
  type WorkspaceHit,
  type WorkspaceMatrix,
  type WorkspaceNode,
  type WorkspacePerson,
  type WorkspaceSummary,
  type WorkspaceUnit,
} from '../../api/client';
import type { GrantView, RoleDef } from '../../api/types';
import { useApp } from '../../lib/app';
import { dubaiISO, fullDate, todayDubai } from '../../lib/dates';
import { Dialog, DialogHead, Icon } from '../ui';
import { AccountCardDialog, AvailabilityChips, PermitsTab, useRightsCatalogue } from './AccessAdmin';
import { AddToUnitDialog } from './AddToUnitDialog';
import { ManagerDialog, ManagersTable } from './AccessManagers';
import { WithoutUnit } from './WithoutUnit';
import { PermissionsDialog } from './PermissionsDialog';
import { UnitFormDialog } from './UnitFormDialog';
import { takeAddUser } from './addUserLink';
import { DeleteUnitDialog } from '../StartFresh';
import { addedText, shownName } from './newUser';
import { cellText, existingUnits } from './assign';
import { bulk, cellKey, changes, counts, lockOf, ticked, toggle, type Pending } from './stage';
import { loadWidths, resize, saveWidths, widthAt, DEFAULT_WIDTHS, type Panel, type PanelWidths } from './panelWidths';
import { FyiMains, UnitOpsRoutes } from './UnitRouting';
import { UnitsDialog, type UnitChoice } from './UnitsDialog';
import type { TreeSource } from '../tree/tree';
import { UnitTree as TreeView } from '../tree/UnitTree';
import { AttachButton, AttachmentChips, useAttachments } from '../UnitAttachments';
import './accessWorkspace.css';
import './unitsDialog.css';

type Unit = { id: string; name: string };
type Tab = 'manage' | 'permits' | 'audit';

const n = (v: number) => v.toLocaleString('en-US');

/**
 * «إدارة الصلاحيات والوحدات», the access workspace of the movement programme (owner, 11 Nov 2026; ADR-058): search first,
 * then work inside one small scope. 01 finds a unit or a person; 02 is the unit tree with its sub-units and people; 03 is the
 * chosen unit's people in the permission matrix, whose ticks are held as pending changes until «حفظ التعديلات» saves them
 * together under one audit reference. Since 29 Dec 2026 (ADR-144) it opens on that table as «تنقل» does today: the views are
 * chosen in 01, a person is added to the chosen unit from one small window and their row then waits for its permissions, and the
 * unit itself is made, edited and removed here. The server checks every change again.
 */
export function AccessWorkspace({ onStudio }: { onStudio: () => void }) {
  const app = useApp();
  const [summary, setSummary] = useState<WorkspaceSummary | null>(null);
  const [unit, setUnit] = useState<Unit | null>(null);
  const [file, setFile] = useState<WorkspaceUnit | null>(null);
  const [tab, setTab] = useState<Tab>('manage');
  const [q, setQ] = useState('');
  const [roleFilter, setRoleFilter] = useState('');
  const [page, setPage] = useState(0);
  const [matrix, setMatrix] = useState<WorkspaceMatrix | null>(null);
  const [roles, setRoles] = useState<RoleDef[]>([]);
  const [pending, setPending] = useState<Pending>({});
  const [error, setError] = useState<string | null>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const [adding, setAdding] = useState<'USER' | null>(null);
  const [managers, setManagers] = useState<UnitManagers | null>(null);
  const [appointing, setAppointing] = useState<{ edit: AccessManager | null } | null>(null);
  const [unitForm, setUnitForm] = useState<{ unit: Unit | null; parentId: string } | null>(null);
  const [deleting, setDeleting] = useState<Unit | null>(null);
  const [viewing, setViewing] = useState<WorkspacePerson | null>(null);
  const [rolesOf, setRolesOf] = useState<string | null>(null);
  const [fresh, setFresh] = useState<string | null>(null);
  const [account, setAccount] = useState<string | null>(null);
  const catalogue = useRightsCatalogue();
  const colsRef = useRef<HTMLDivElement>(null);
  const [widths, setWidths] = useState<PanelWidths>(loadWidths);
  const total = () => colsRef.current?.getBoundingClientRect().width ?? window.innerWidth;
  const setWidth = (panel: Panel, px: number) => setWidths((w) => resize(w, panel, px, total()));
  const keep = () => setWidths((w) => (saveWidths(w), w));
  const reset = (panel: Panel) =>
    setWidths((w) => {
      const next = { ...w, [panel]: DEFAULT_WIDTHS[panel] };
      saveWidths(next);
      return next;
    });

  useEffect(() => {
    api.workspaceSummary().then(setSummary).catch(() => setSummary(null));
    api.roles().then(setRoles).catch(() => setRoles([]));
  }, [app.revision, reloadKey]);
  useEffect(() => {
    if (!unit) return setFile(null);
    api.workspaceUnit(unit.id).then(setFile).catch(() => setFile(null));
  }, [unit?.id, app.revision, reloadKey]);
  useEffect(() => {
    setManagers(null);
    if (!unit) return;
    let alive = true;
    api.unitManagers(unit.id).then((m) => alive && setManagers(m)).catch(() => undefined);
    return () => { alive = false; };
  }, [unit?.id, app.revision, reloadKey]);
  useEffect(() => {
    if (!unit) return setMatrix(null);
    const t = window.setTimeout(
      () =>
        api
          .workspaceMatrix(unit.id, q || undefined, page, roleFilter || undefined)
          .then((m) => (setMatrix(m), setError(null)))
          .catch((e: Error) => (setMatrix(null), setError(e.message))),
      q ? 250 : 0,
    );
    return () => window.clearTimeout(t);
  }, [unit?.id, q, page, roleFilter, app.revision, reloadKey]);

  const attached = useAttachments(unit?.id ?? null, app.revision + reloadKey);
  const pendingCount = counts(pending).total;
  const choose = async (u: Unit, opts?: { q?: string; tab?: Tab }) => {
    if (unit?.id !== u.id && pendingCount && !(await askSure('تعديلات لم تُحفظ', { text: 'لديك ' + changes(pendingCount) + ' لم يُحفظ في هذه الوحدة. الانتقال إلى وحدة أخرى يتجاهله.', ok: 'الانتقال دون حفظ', danger: true }))) return;
    if (unit?.id !== u.id) setPending({});
    setUnit(u);
    setPage(0);
    setQ(opts?.q ?? '');
    setRoleFilter('');
    if (opts?.tab) setTab(opts.tab);
  };
  const reload = () => setReloadKey((k) => k + 1);
  const pages = matrix ? Math.max(1, Math.ceil(matrix.total / matrix.pageSize)) : 1;
  const tabs: [Tab, string][] = [
    ['manage', 'إدارة الصلاحيات'],
    ...(file?.myRights.includes('DUTY') ? ([['permits', 'تصاريح المناوبة']] as [Tab, string][]) : []),
    ['audit', 'سجل الوحدة'],
  ];
  // the row of whoever was just added, found among the unit's people and ready for its first permission
  const landed = (added: NewUserAdded, at: Unit | null) => {
    setAdding(null);
    if (at) void choose(at, { q: added.key, tab: 'manage' });
    setFresh(added.personId);
    reload();
    app.toast(addedText(added));
  };
  const retire = async (u: Unit) => {
    const reason = await askReason('إيقاف «' + u.name + '»', { ok: 'إيقاف الوحدة' });
    if (!reason) return;
    api.retireUnit(u.id, reason).then(() => (app.toast('أُوقفت الوحدة'), setUnit(null), setPending({}), app.bump())).catch((e: Error) => app.toast(e.message));
  };
  // «إضافة مستخدم» of the units page opens here, on that unit (ADR-144): one way to add, and the permissions are beside it
  useEffect(() => {
    const u = takeAddUser();
    if (!u) return;
    setUnit(u);
    setAdding('USER');
  }, []);

  return (
    <div className="aw" data-testid="access-workspace">
      <section className="aw-hero">
        <div>
          <h1>إدارة الصلاحيات والوحدات</h1>
          <p>اختر الوحدة، ثم عدّل الصلاحيات مباشرة.</p>
        </div>
        <div className="aw-hero-acts">
          {app.can('CONFIGURE') && <a className="button" href="#settings" data-testid="aw-admins" onClick={() => localStorage.setItem('tmrkz.settings.group', 'admins')}><Icon name="shield" /> مديرو النظام</a>}
          <button className="button aw-studio" onClick={onStudio} data-testid="aw-studio">
            <Icon name="external" /> الإعدادات المتقدمة للصلاحيات
          </button>
        </div>
      </section>

      <div className="aw-stats">
        <Stat value={summary?.units} label="وحدة ضمن نطاقك" />
        <Stat value={summary?.people} label="مستخدم" />
        <Stat value={summary?.active} label="مستخدم نشط" />
      </div>

      <TaskSearch
        total={summary?.units}
        onUnit={(u) => choose(u)}
        onPerson={(h) => h.unit && choose(h.unit, { q: h.employeeNo ?? '', tab: 'manage' })}
      >
        <div className="aw-tabs" role="tablist" aria-label="أقسام الوحدة">
          {tabs.map(([id, label]) => (
            <button key={id} role="tab" aria-selected={tab === id} className={tab === id ? 'on' : ''} onClick={() => setTab(id)}>
              {label}
            </button>
          ))}
        </div>
      </TaskSearch>

      {summary?.global && <WithoutUnit unit={unit} revision={app.revision + reloadKey} onAdded={landed} />}

      <div className="aw-cols" ref={colsRef} style={{ '--aw-tree': widths.tree + 'px', '--aw-file': widths.file + 'px' } as CSSProperties}>
        <UnitTree selected={unit?.id ?? null} trail={file && file.id === unit?.id ? file.trail : undefined} onSelect={(u) => choose(u)} revision={app.revision + reloadKey}
          onNew={app.can('CONFIGURE') ? () => setUnitForm({ unit: null, parentId: unit?.id ?? '' }) : undefined} />
        <Divider panel="tree" label="عرض لوحة الوحدات" value={widths.tree} box={colsRef} onWidth={setWidth} onDone={keep} onReset={() => reset('tree')} />

        <section className="aw-card aw-main" aria-label="الوحدة المحددة">
          <header className="aw-head">
            <span className="aw-num">03</span>
            <div className="aw-title">
              <h2>{unit ? unit.name : 'اختر وحدة'}</h2>
              <small>{unit && matrix ? n(matrix.total) + ' مستخدم' : 'يظهر هنا مستخدمو الوحدة التي تختارها.'}</small>
              <AttachmentChips view={attached} />
            </div>
          </header>

          {!unit ? (
            <div className="aw-empty">
              <Icon name="units" />
              <b>اختر وحدة للبدء</b>
              <span>اخترها من الشجرة، أو ابحث باسمها أو باسم أحد أفرادها.</span>
            </div>
          ) : tab === 'audit' ? (
            <AuditTab unit={unit} revision={app.revision + reloadKey} />
          ) : tab === 'permits' && matrix ? (
            <PermitsTab unit={unit} matrix={matrix} onChanged={reload} />
          ) : (
            <>
              <div className="aw-add-row">
                <button className="button compact primary" data-testid="add-user" onClick={() => setAdding('USER')}
                  disabled={file?.id === unit.id && !file.myRights.includes('ANNEXED')}>
                  <Icon name="user-plus" /> إضافة مستخدم
                </button>
                <button className="button compact aw-add-user" data-testid="add-manager" onClick={() => setAppointing({ edit: null })} disabled={!managers?.offer}
                  title={managers && !managers.offer ? 'يحتاج حق «تفويض إدارة الصلاحيات»؛ يمنحه لك مدير الصلاحيات العام.' : undefined}>
                  <Icon name="shield" /> تعيين مسؤول إدارة الوصول والصلاحيات
                </button>
                <AttachButton key={unit.id} unit={unit} view={attached} />
                {app.can('CONFIGURE') && file?.id === unit.id && (
                  <span className="aw-unit-acts" role="group" aria-label="الوحدة نفسها">
                    <button className="button compact" data-testid="unit-edit" onClick={() => setUnitForm({ unit, parentId: file.parent?.id ?? '' })}>تعديل بيانات الوحدة</button>
                    <button className="button compact" data-testid="unit-sub" onClick={() => setUnitForm({ unit: null, parentId: unit.id })}>إضافة وحدة فرعية</button>
                    {app.me.startFresh
                      ? <button className="button compact danger" data-testid="unit-delete" onClick={() => setDeleting(unit)}>حذف الوحدة</button>
                      : <button className="button compact danger" data-testid="unit-retire" onClick={() => retire(unit)}>إيقاف الوحدة</button>}
                  </span>
                )}
                {file?.id === unit.id && !file.myRights.includes('ANNEXED') && (
                  <small className="aw-muted">لا تملك حق «إضافة المستخدمين إلى الوحدة» هنا؛ يمنحه لك مدير الصلاحيات العام.</small>
                )}
              </div>
              <div className="aw-tools">
                <label className="aw-search-in">
                  <Icon name="search" />
                  <input type="search" placeholder="بحث داخل الوحدة المحددة" aria-label="بحث داخل الوحدة المحددة" value={q} onChange={(e) => (setQ(e.target.value), setPage(0))} />
                </label>
                <select aria-label="تصفية حسب الصلاحية" value={roleFilter} onChange={(e) => (setRoleFilter(e.target.value), setPage(0))}>
                  <option value="">كل الصلاحيات</option>
                  {matrix?.columns.filter((c) => c.mode !== 'ADMIN').map((c) => (
                    <option key={c.code} value={c.code}>{c.name}</option>
                  ))}
                </select>
              </div>
              {managers && <ManagersTable view={managers} total={catalogue.length || 10} onEdit={(m) => setAppointing({ edit: m })} onChanged={() => (reload(), app.bump())} />}
              {!!managers?.managers.length && <h3 className="am-users"><Icon name="units" /> صلاحيات المستخدمين</h3>}
              {error && <div className="error-text" role="alert">{error}</div>}
              {matrix && tab === 'manage' && (
                <Manage
                  unit={unit}
                  unitMain={file?.id === unit.id && file.main}
                  matrix={matrix}
                  roles={roles}
                  filtered={!!q || !!roleFilter}
                  onView={setViewing}
                  onAccount={(p) => setAccount(p.id)}
                  pending={pending}
                  setPending={setPending}
                  fresh={fresh}
                  onSaved={() => (reload(), app.bump())}
                />
              )}
              {matrix && pages > 1 && (
                <div className="aw-pager" data-testid="aw-pager">
                  <button className="button compact" disabled={page === 0} onClick={() => setPage(page - 1)}>السابق</button>
                  <span>صفحة {n(page + 1)} من {n(pages)} — الإجمالي {n(matrix.total)}</span>
                  <button className="button compact" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>التالي</button>
                </div>
              )}
              {tab === 'manage' && (
                <div className="aw-routing">
                  <UnitOpsRoutes command={unit} />
                  {summary?.global && <FyiMains />}
                </div>
              )}
            </>
          )}
        </section>

        {/* «ملف الوحدة» removed at the owner's request (17 Nov 2026, ADR-077) */}
      </div>

      <section className="aw-note" role="note">
        <Icon name="shield" />
        <div>
          {/* every standard column saves from its own window: the page promised that nothing was applied before «حفظ التعديلات» */}
          <b>{matrix?.columns.some((x) => x.mode === 'CHECK') ? 'مربعات الصلاحيات لا تُطبَّق حتى الضغط على «حفظ التعديلات»؛ وأعمدة «⚡فوري» تُحفظ من نافذتها مباشرة.' : 'كل تعيين يُحفظ فوراً من نافذته؛ لا يوجد ما ينتظر حفظاً آخر.'}</b>
          <span>جميع التغييرات تخضع لقواعد التفويض والتدقيق المعتمدة، وتُسجَّل في سجل الإجراءات.</span>
        </div>
      </section>

      {adding === 'USER' && unit && <AddToUnitDialog unit={unit} onClose={() => setAdding(null)} onAdded={(a) => landed(a, unit)} />}
      {appointing && unit && managers?.offer && (
        <ManagerDialog unit={unit} offer={managers.offer} edit={appointing.edit} onClose={() => setAppointing(null)}
          onSaved={(at, name) => {
            setAppointing(null);
            app.toast((appointing.edit ? 'حُفظ تعديل ' : 'عُيّن ') + name + ' مسؤولاً عن «' + at.name + '» ✓');
            // appointed on a unit elsewhere: that unit opens, so the new line is seen
            if (!appointing.edit && at.id !== unit.id) void choose(at, { tab: 'manage' });
            reload();
            app.bump();
          }} />
      )}
      {unitForm && (
        <UnitFormDialog unit={unitForm.unit} parentId={unitForm.parentId} onClose={() => setUnitForm(null)}
          onSaved={(u) => (setUnitForm(null), void choose(u))} />
      )}
      {deleting && <DeleteUnitDialog unit={deleting} onClose={() => setDeleting(null)} onDeleted={() => (setDeleting(null), setUnit(null), setPending({}), app.bump())} />}
      {viewing && matrix && <PersonView person={viewing} columns={matrix.columns} unit={unit!} onClose={() => setViewing(null)} onRoles={() => (setRolesOf(viewing.id), setViewing(null))} />}
      {rolesOf && <PermissionsDialog personId={rolesOf} organizationId={unit?.id} onClose={() => setRolesOf(null)} onChanged={() => (reload(), app.bump())} />}
      {account && <AccountCardDialog personId={account} catalogue={catalogue} onClose={() => setAccount(null)} onChanged={reload} />}
    </div>
  );
}

function Stat({ value, label }: { value: number | undefined; label: string }) {
  return (
    <div className="aw-stat">
      <b>{value == null ? '—' : n(value)}</b>
      <span>{label}</span>
    </div>
  );
}

// ---- 01 search -------------------------------------------------------------------------------------------------------

function TaskSearch({ total, onUnit, onPerson, children }: { children?: ReactNode; total: number | undefined; onUnit: (u: Unit) => void; onPerson: (h: WorkspaceHit) => void }) {
  const [kind, setKind] = useState<'UNITS' | 'PEOPLE'>('UNITS');
  const [text, setText] = useState('');
  const [hits, setHits] = useState<WorkspaceHit[] | null>(null);
  useEffect(() => {
    if (!text.trim()) return setHits(null);
    const t = window.setTimeout(() => api.workspaceSearch(text.trim(), kind).then(setHits).catch(() => setHits([])), 250);
    return () => window.clearTimeout(t);
  }, [text, kind]);
  const pick = (h: WorkspaceHit) => {
    setText('');
    setHits(null);
    if (kind === 'UNITS') onUnit({ id: h.id, name: h.name ?? '' });
    else onPerson(h);
  };
  return (
    <section className="aw-card aw-find" aria-label="مركز المهام والبحث">
      <header className="aw-head">
        <span className="aw-num">01</span>
        <h2>البحث</h2>
        <small className="aw-hint">أسرع طريق{total ? ' بين ' + n(total) + ' وحدة' : ''}: اسم الوحدة، أو اسم الشخص أو رقمه.</small>
      </header>
      <div className="aw-find-row">
        <div className="aw-seg" role="radiogroup" aria-label="نوع البحث">
          <button role="radio" aria-checked={kind === 'UNITS'} className={kind === 'UNITS' ? 'on' : ''} onClick={() => setKind('UNITS')}>الوحدات</button>
          <button role="radio" aria-checked={kind === 'PEOPLE'} className={kind === 'PEOPLE' ? 'on' : ''} onClick={() => setKind('PEOPLE')}>الأشخاص</button>
        </div>
        <label className="aw-search-in aw-grow">
          <Icon name="search" />
          <input
            type="search"
            aria-label={kind === 'UNITS' ? 'ابحث عن وحدة بالاسم' : 'ابحث عن شخص بالاسم أو الرقم'}
            placeholder={kind === 'UNITS' ? 'ابحث عن وحدة بالاسم...' : 'ابحث عن شخص بالاسم أو الرقم...'}
            value={text}
            onChange={(e) => setText(e.target.value)}
          />
        </label>
        {children}
      </div>
      {hits && (
        <ul className="aw-hits" role="listbox" aria-label="نتائج البحث">
          {hits.length === 0 && <li className="aw-muted">{kind === 'UNITS' ? 'لا نتائج ضمن نطاقك.' : 'لا أحد بهذا الاسم أو الرقم في وحدات نطاقك. لإضافته: اختر الوحدة، ثم «إضافة مستخدم».'}</li>}
          {hits.map((h) => (
            <li key={h.id + (h.unit?.id ?? '')}>
              <button role="option" aria-selected={false} onClick={() => pick(h)}>
                <b>{kind === 'UNITS' ? h.name : h.displayName}</b>
                {kind === 'PEOPLE' && <span className="latin aw-muted"> · {h.employeeNo}</span>}
                <small>{h.path}</small>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

// ---- 02 tree ---------------------------------------------------------------------------------------------------------

function UnitTree({ selected, trail, onSelect, revision, onNew }: { onNew?: () => void; selected: string | null; trail?: string[]; onSelect: (u: Unit) => void; revision: number }) {
  // the one units tree of the application (owner, 16 Nov 2026), on the workspace's own reach-bound tree and search
  const [collapse, setCollapse] = useState(0);
  const source = useMemo<TreeSource<WorkspaceNode>>(
    () => ({
      roots: () => api.workspaceTree(),
      children: (id) => api.workspaceTree(id),
      search: (q) =>
        api.workspaceSearch(q, 'UNITS').then((hits) =>
          hits.map((h) => ({ item: { id: h.id, name: h.name ?? '', code: h.code ?? null, main: false, childCount: 0, peopleCount: 0 }, path: h.path })),
        ),
    }),
    [],
  );
  return (
    <section className="aw-card aw-tree" aria-label="الوحدات">
      <header className="aw-head">
        <span className="aw-num">02</span>
        <h2>الوحدات</h2>
        {onNew && <button className="button compact aw-new-unit" data-testid="unit-new" onClick={onNew}>＋ إضافة وحدة</button>}
        <button className="icon-button aw-collapse" aria-label="طي الكل" title="طي الكل" onClick={() => setCollapse((k) => k + 1)}>—</button>
      </header>
      <TreeView
        source={source}
        label="شجرة الوحدات"
        searchLabel="بحث بالداخل"
        search="بحث بالداخل — تُعرض النتيجة بمسار..."
        minSearch={1}
        revision={revision}
        selected={selected}
        trail={trail}
        openSingleRoot
        collapseKey={collapse}
        onSelect={(u) => onSelect({ id: u.id, name: u.name })}
        meta={(u) => (
          <span className="latin" title={u.childCount + ' وحدة فرعية · ' + u.peopleCount + ' مستخدم'}>
            {u.childCount > 0 && (
              <>
                {n(u.childCount)} <Icon name="tree" /> ·{' '}
              </>
            )}
            {n(u.peopleCount)} <Icon name="user" />
          </span>
        )}
      />
    </section>
  );
}

// ---- 03 cards ----------------------------------------------------------------------------------------------------

function effectiveRoles(p: WorkspacePerson, columns: WorkspaceColumn[]) {
  return columns
    .map((c) => ({ c, cell: p.cells[c.code] }))
    .filter(({ cell }) => cell && (cell.direct || cell.inherited || cell.temporary));
}

function PersonView({ person, columns, unit, onClose, onRoles }: { onRoles: () => void; person: WorkspacePerson; columns: WorkspaceColumn[]; unit: Unit; onClose: () => void }) {
  const rows = effectiveRoles(person, columns);
  // two different things (owner, 16 Nov 2026): what the person may do, and the unit's responsibilities they occupy now
  const seats = rows.filter(({ c }) => c.seat);
  const own = rows.filter(({ c }) => !c.seat);
  const item = ({ c, cell }: (typeof rows)[number]) => (
    <li key={c.code}>
      <b>{c.name}</b>
      {cell.direct && <span>مباشرة: {cell.direct.scopeText}{cell.direct.validTo ? ' — حتى ' + fullDate(cell.direct.validTo) : ''}</span>}
      {cell.inherited === 'UNIT' && <span className="aw-ok">موروثة من عضوية الوحدة</span>}
      {cell.inherited === 'SEAT' && <span className="aw-ok">من منصبه في الموارد البشرية</span>}
      {cell.temporary && !cell.direct && <span className="aw-warn">مؤقتة: تفويض ساري في هذه الوحدة</span>}
    </li>
  );
  return (
    <Dialog open onClose={onClose} className="small-dialog">
      <DialogHead eyebrow={unit.name} title={person.displayName} small={person.employeeNo + ' · ' + n(rows.length) + ' صلاحية فعالة'} onClose={onClose} />
      <div className="dialog-content">
        {rows.length === 0 && <p className="aw-muted">لا صلاحية فعالة في هذه الوحدة.</p>}
        {seats.length > 0 && (
          <section data-testid="aw-seats">
            <h4 className="aw-why-head">مسؤوليات/مقاعد الوحدة</h4>
            <p className="aw-muted small">مسؤولية تبقى للوحدة إذا تغيّر شاغلها؛ المهام المفتوحة تنتقل إلى من يشغلها بعده.</p>
            <ul className="aw-why">{seats.map(item)}</ul>
          </section>
        )}
        {own.length > 0 && (
          <section data-testid="aw-personal">
            <h4 className="aw-why-head">صلاحيات الشخص</h4>
            <ul className="aw-why">{own.map(item)}</ul>
          </section>
        )}
        {person.lock && <p className="aw-muted"><Icon name="lock" /> {person.lock}</p>}
      </div>
      <div className="dialog-actions">
        <button className="button" data-testid="aw-edit-roles" onClick={onRoles}>تعديل الصلاحيات</button>
        <button className="button" onClick={onClose}>إغلاق</button>
      </div>
    </Dialog>
  );
}

// ---- 03 manage: the matrix with pending changes ------------------------------------------------------------------

function Manage({
  unit,
  unitMain = false,
  matrix,
  roles,
  pending,
  setPending,
  fresh,
  onSaved,
  onAccount,
  onView,
  filtered,
}: {
  onView: (p: WorkspacePerson) => void;
  filtered: boolean;
  unit: Unit;
  unitMain?: boolean;
  matrix: WorkspaceMatrix;
  roles: RoleDef[];
  onAccount: (p: WorkspacePerson) => void;
  pending: Pending;
  setPending: (p: Pending) => void;
  fresh: string | null;
  onSaved: () => void;
}) {
  const app = useApp();
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [bulkRole, setBulkRole] = useState('');
  const [review, setReview] = useState<BatchPreview | null>(null);
  const [saved, setSaved] = useState<{ reference: string; affected: number } | null>(null);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<{ person: WorkspacePerson; column: WorkspaceColumn; grant?: GrantView } | null>(null);
  const [wholeOk, setWholeOk] = useState(false);
  // the departments of «معتمد التوفر» share one column of chips, as TNQL's
  const avail = matrix.columns.filter((col) => col.mode === 'AVAIL');
  // who manages access is in the table above, not a column here (ADR-167)
  const shown = matrix.columns.filter((col) => col.mode !== 'AVAIL' && col.mode !== 'ADMIN');
  const tableRef = useRef<HTMLDivElement | null>(null);
  const c = counts(pending);
  const checkable = matrix.columns.filter((col) => col.mode === 'CHECK' && !col.lock);
  useEffect(() => setChosen(new Set()), [matrix]);
  useEffect(() => {
    if (!fresh) return;
    const row = tableRef.current?.querySelector<HTMLElement>(`tr[data-person="${fresh}"]`);
    if (!row) return;
    row.scrollIntoView({ block: 'center' });
    row.querySelector<HTMLElement>('td.aw-cell input, td.aw-cell .aw-assign')?.focus({ preventScroll: true });
  }, [fresh, matrix]);

  const tick = (p: WorkspacePerson, col: WorkspaceColumn) => {
    const why = lockOf(p, col);
    if (why) return app.toast('🔒 ' + why);
    setSaved(null);
    setReview(null);
    setPending(toggle(pending, p, col.code));
  };
  // owner, 16 Nov 2026: «حفظ الصلاحيات لا يحتاج تأكيد» — «حفظ التعديلات» checks on the server and saves in one step. The bar stays only
  // when the server refuses a line, or when the change reaches every member of the unit (the server asks that to be acknowledged).
  const apply = async (fingerprint: string, whole: boolean) => {
    try {
      const r = await api.workspaceApply(unit.id, Object.values(pending), fingerprint, whole);
      setSaved({ reference: r.reference, affected: r.affected });
      setPending({});
      setReview(null);
      onSaved();
    } catch (e) {
      setReview(null);
      app.toast(e instanceof ApiError && e.status === 409 ? 'تغيّرت هذه الصلاحيات أثناء الحفظ؛ اضغط «حفظ التعديلات» مجدداً.' : (e as Error).message);
    }
  };
  const save = async () => {
    if (!c.total) return;
    setBusy(true);
    try {
      const r = await api.workspacePreview(unit.id, Object.values(pending));
      if (r.ok && !r.wholeUnit) await apply(r.fingerprint, false);
      else {
        setWholeOk(false);
        setReview(r);
      }
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const confirmWhole = async () => {
    if (!review) return;
    setBusy(true);
    try {
      await apply(review.fingerprint, wholeOk);
    } finally {
      setBusy(false);
    }
  };
  const discard = () => (setPending({}), setReview(null));
  const doBulk = (action: 'GRANT' | 'REVOKE') => {
    const col = matrix.columns.find((x) => x.code === bulkRole);
    if (!col) return;
    const rows = matrix.people.filter((p) => chosen.has(p.id));
    const r = bulk(pending, rows, col, action);
    setPending(r.pending);
    setReview(null);
    app.toast(r.staged ? 'أُضيف ' + changes(r.staged) + ' إلى المعلّق — اضغط «حفظ التعديلات»' : 'لا تغيير: الصفوف المحددة على هذه الحالة أو مقفلة');
  };

  // «تعيين» columns are saved at once through the units dialog, as in the movement programme
  const body = (p: WorkspacePerson, code: string, scope: GrantBody['scope']): GrantBody => ({ personId: p.id, organizationId: unit.id, roleCode: code, validFrom: dubaiISO(todayDubai()), scope });
  const saveUnits = async (units: UnitChoice[], everything: boolean) => {
    if (!editing) return;
    const { person, column, grant } = editing;
    setEditing(null);
    const scope = {
      mode: 'CUSTOM' as const,
      all: everything,
      targets: everything ? [] : units.map((u) => ({ kind: 'ORGANIZATION' as const, id: u.id, includeDescendants: u.mode !== 'ONE', levels: u.mode === 'LEVELS' ? u.levels : undefined })),
    };
    try {
      const withdrawn = !everything && !units.length;
      if (withdrawn) {
        // confirmed in the dialog first (bug of 29 Nov 2026: it ended the grant silently)
        if (grant) await api.endMembership(grant.id, 'سحب من «تعيين» في إدارة الصلاحيات والوحدات');
      } else if (grant) await api.replaceGrant(grant.id, body(person, column.code, scope));
      else await api.createGrant(body(person, column.code, scope));
      app.toast((withdrawn ? 'سُحب «' : 'حُفظ «') + column.name + (withdrawn ? '» من ' : '» لـ ') + person.displayName);
      onSaved();
    } catch (e) {
      app.toast((e as Error).message);
    }
  };

  const allChosen = matrix.people.length > 0 && matrix.people.every((p) => chosen.has(p.id));
  return (
    <div className="aw-manage">
      {saved ? (
        <div className="aw-bar ok" role="status">
          <Icon name="check" /> تم حفظ التعديلات — المتأثرون: <b className="latin">{saved.affected}</b> · مرجع التدقيق: <b className="latin">{saved.reference}</b>
          <button className="button compact" onClick={() => setSaved(null)}>إغلاق</button>
        </div>
      ) : review ? (
        <div className={'aw-bar ' + (review.ok ? 'confirm' : 'bad')} role="alert" aria-label={review.ok ? 'تعديل يشمل كل مستخدمي الوحدة' : 'لم تُحفظ التعديلات'}>
          <div>
            <b>
              {review.ok ? 'هذا التعديل يشمل كل مستخدمي الوحدة' : 'لم تُحفظ التعديلات'} — {changes(c.total)}
              {review.grants > 0 && ' · إضافة ' + review.grants}
              {review.revokes > 0 && ' · سحب ' + review.revokes}
            </b>
            {!review.ok && <small>صحّح ما يلي أو ألغِ هذه التعديلات، ثم احفظ مجدداً.</small>}
            {review.lines.filter((l) => l.problem).map((l) => (
              <small key={l.personId + l.roleCode} className="aw-bad-line">✗ {l.person} — {l.role}: {l.problem}</small>
            ))}
            {review.ok && review.wholeUnit && (
              <label className="aw-whole">
                <input type="checkbox" checked={wholeOk} onChange={(e) => setWholeOk(e.target.checked)} data-testid="aw-whole" /> أؤكد أن هذا التعديل يشمل كل مستخدمي الوحدة
              </label>
            )}
          </div>
          {review.ok && (
            <button className="button compact primary" disabled={busy || !wholeOk} onClick={confirmWhole} data-testid="aw-confirm">حفظ</button>
          )}
          <button className="button compact" onClick={() => setReview(null)}>{review.ok ? 'إلغاء' : 'إغلاق'}</button>
        </div>
      ) : matrix.columns.some((x) => x.mode === 'CHECK') && (
        <div className="aw-bar">
          <span>{c.total > 0 ? changes(c.total) + ' لم تُحفظ بعد. اضغط «حفظ التعديلات».' : 'أشّر مربعات الصلاحيات، ثم اضغط «حفظ التعديلات» هنا.'}</span>
          {c.total > 0 && (
            <>
              <button className="button compact primary" disabled={busy} onClick={save}>حفظ التعديلات</button>
              <button className="button compact" onClick={discard}>إلغاء التعديلات</button>
            </>
          )}
        </div>
      )}

      {chosen.size > 0 && (
        <div className="aw-bulk" role="group" aria-label="إجراء على الصفوف المحددة">
          <b>{n(chosen.size)} محدد</b>
          <select aria-label="الصلاحية" value={bulkRole} onChange={(e) => setBulkRole(e.target.value)}>
            <option value="">اختر الصلاحية…</option>
            {checkable.map((col) => (
              <option key={col.code} value={col.code}>{col.name}</option>
            ))}
          </select>
          <button className="button compact" disabled={!bulkRole} onClick={() => doBulk('GRANT')}>إضافة صلاحية</button>
          <button className="button compact" disabled={!bulkRole} onClick={() => doBulk('REVOKE')}>إزالة صلاحية</button>
          <button className="button compact" onClick={() => setChosen(new Set())}>إلغاء التحديد</button>
        </div>
      )}

      <div className="aw-table" ref={tableRef}>
        <table className="aw-matrix" data-testid="aw-matrix">
          <thead>
            <tr>
              <th className="aw-pick">
                <input
                  type="checkbox"
                  aria-label="تحديد كل الصفوف"
                  checked={allChosen}
                  onChange={() => setChosen(allChosen ? new Set() : new Set(matrix.people.map((p) => p.id)))}
                />
              </th>
              <th className="aw-c-mil">الرقم العسكري</th>
              <th className="aw-c-rank">الرتبة العسكرية</th>
              <th className="aw-user">الاسم</th>
              <th className="aw-c-uid">رقم الـــU</th>
              <th className="aw-c-pos">المنصب</th>
              {shown.map((col) => (
                <th key={col.code} title={col.lock ?? (col.mode !== 'CHECK' ? 'يُحفظ فوراً عند الضغط' : undefined)} data-col={col.code}>
                  {col.lock && <Icon name="lock" />} {col.name}
                  {col.mode !== 'CHECK' && <span className="aw-instant" title="يُحفظ فوراً عند الضغط">⚡فوري</span>}
                  {HELP[col.code] && <ColumnHelp code={col.code} name={col.name} />}
                </th>
              ))}
              {avail.length > 0 && <th title="لكل إدارة توفير: فعالة في وحدة مزوّدة، احتياطية في غيرها. يُحفظ فوراً">معتمد التوفر</th>}
              <th>التفاصيل</th>
            </tr>
          </thead>
          <tbody>
            {matrix.people.length === 0 && (
              <tr>
                <td colSpan={shown.length + (avail.length ? 8 : 7)} className="aw-muted" data-testid="aw-no-users">{filtered ? 'لا يوجد مستخدمون مطابقون.' : 'لا يوجد مستخدمون في هذه الوحدة بعد. اضغط «إضافة مستخدم».'}</td>
              </tr>
            )}
            {matrix.people.map((p) => (
              <tr key={p.id} data-person={p.id} className={p.id === fresh ? 'um-fresh' : undefined}>
                <td className="aw-pick">
                  <input
                    type="checkbox"
                    aria-label={'تحديد ' + p.displayName}
                    checked={chosen.has(p.id)}
                    onChange={() => setChosen((s) => {
                      const next = new Set(s);
                      if (next.has(p.id)) next.delete(p.id);
                      else next.add(p.id);
                      return next;
                    })}
                  />
                </td>
                {/* added by user ID only: the number stays empty until the first sign-in (owner, 29 Nov 2026), and so does a name nobody typed */}
                <td className="aw-c-mil"><span className="latin">{p.withoutHr ? '' : p.employeeNo || '—'}</span></td>
                <td className="aw-c-rank" title={p.rank ? undefined : 'غير متوفرة في مصدر بيانات الأشخاص'}>{p.rank || '—'}</td>
                <td className="aw-user">
                  <button className="aw-name" onClick={() => onAccount(p)} title="بطاقة الحساب">
                    <i className={'aw-dot' + (p.active && !p.accessDisabled ? ' on' : '')} title={p.active ? 'نشط' : 'غير نشط'} />
                    {shownName(p)}
                  </button>
                  {p.acting && <span className="um-tag">بالإنابة</span>}
                  {p.withoutHr && <span className="um-tag">بدون موارد</span>}
                  {p.signedIn && !p.effective && <span className="um-tag" data-testid="aw-signed-in" title="دخل بحسابه، وهذه وحدته. لا صلاحية له حتى تُمنح.">دخل بلا صلاحيات</span>}
                  {p.asking && <span className="um-tag" data-testid="aw-asking" title="له طلب صلاحية ينتظر القرار في «طلبات الصلاحيات»">طلب <bdi className="latin">{p.asking}</bdi></span>}
                  {p.hrUnavailable && <span className="um-tag aw-away" title="لا تذهب إليه الخطوات حتى يعود">غائب</span>}
                  {p.accessDisabled && <span className="um-tag">موقوف</span>}
                  {p.added && <RemoveMember unit={unit} person={p} onDone={onSaved} />}
                </td>
                <td className="aw-c-uid"><span className="latin">{p.username || '—'}</span></td>
                <td className="aw-c-pos" title={p.position ?? undefined}>{p.position || '—'}</td>
                {shown.map((col) => {
                  const cell = p.cells[col.code];
                  const key = cellKey(p.id, col.code);
                  const why = lockOf(p, col);
                  const marks = (
                    <>
                      {cell?.inherited && <span className="aw-mark inh" title={cell.inherited === 'UNIT' ? 'موروثة من الوحدة' : 'من منصبه في الموارد البشرية'}>✓</span>}
                      {cell?.temporary && <span className="aw-mark tmp" title="مؤقتة">⌛</span>}
                    </>
                  );
                  const tint = cell?.inherited ? ' inh' : '';
                  if (col.mode === 'ASSIGN') {
                    const grant = p.grants.find((g) => g.role.code === col.code && g.active);
                    const label = cellText(grant);
                    return (
                      <td key={col.code} className={'aw-cell' + tint} title={grant?.scopeText}>
                        {why ? (
                          <button className="aw-lock" aria-label={'مقفلة: ' + why} onClick={() => app.toast('🔒 ' + why)}>
                            <Icon name="lock" />
                            {grant && (
                              <small>
                                {label.anchor}
                                {label.mode && <><br />{label.mode}</>}
                              </small>
                            )}
                          </button>
                        ) : (
                          <button className={'button compact aw-assign' + (grant ? ' primary' : '')} data-cell={col.code} onClick={() => setEditing({ person: p, column: col, grant })}>
                            <span>{label.anchor}</span>
                            {label.mode && <small className="aw-assign-mode">{label.mode}</small>}
                          </button>
                        )}
                        {marks}
                      </td>
                    );
                  }
                  return (
                    <td key={col.code} className={'aw-cell' + tint + (pending[key] ? ' staged' : '')}>
                      {why ? (
                        <button className="aw-lock" aria-label={'مقفلة: ' + why} onClick={() => app.toast('🔒 ' + why)}>
                          <Icon name="lock" />
                          {cell?.direct && <small>✓</small>}
                        </button>
                      ) : (
                        <input
                          type="checkbox"
                          data-cell={col.code}
                          aria-label={col.name + ' — ' + p.displayName}
                          checked={ticked(pending, p.id, col.code, cell)}
                          onChange={() => tick(p, col)}
                          title={cell?.direct?.scopeText}
                        />
                      )}
                      {marks}
                    </td>
                  );
                })}
                {avail.length > 0 && (
                  <td className="aw-cell aa-avail">
                    <AvailabilityChips unit={unit} person={p} columns={avail} providers={matrix.providers} onChanged={onSaved} />
                  </td>
                )}
                <td className="aw-cell">
                  <button className="button compact aw-assign" aria-label={'تفاصيل صلاحيات ' + p.displayName} data-testid="aw-details" onClick={() => onView(p)}>عرض</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="aw-legend" aria-label="دليل الخلايا">
        <span><i className="sq direct" /> مباشرة (مربع اختيار)</span>
        <span><i className="sq inh" /> موروثة من الوحدة</span>
        <span><i className="sq tmp" /> مؤقتة</span>
        <span><i className="sq lock" /> مقفلة (حساب نظام أو مسار مخصص)</span>
        <span className="aw-muted">«تعيين»: يحفظ فوراً عند الضغط</span>
      </div>

      {matrix.columns.some((x) => x.mode === 'CHECK') && <div className="aw-foot">
        <span>
          <b className="aw-count latin">{c.total}</b> {c.total === 1 ? 'تعديل' : 'تعديلاً'} معلقاً — لا يُحفظ شيء قبل الضغط على «حفظ التعديلات»
        </span>
        <button className="button compact" disabled={!c.total} onClick={discard}>تراجع</button>
        <button className="button primary" disabled={!c.total || busy} onClick={save} data-testid="aw-save">حفظ التعديلات</button>
      </div>}

      {editing && (
        <UnitsDialog
          roleName={editing.column.name}
          home={unit}
          homeMain={unitMain}
          chain={editing.column.code === 'CHAIN_APPROVER'}
          person={editing.person.displayName}
          finalApprover={editing.column.code !== 'CHAIN_APPROVER' && !!roles.find((r) => r.code === editing.column.code)?.permissions.includes('APPROVE')}
          everything={!!editing.grant?.all}
          value={existingUnits(editing.grant)}
          onSave={saveUnits}
          onClose={() => setEditing(null)}
        />
      )}
    </div>
  );
}

function RemoveMember({ unit, person, onDone }: { unit: Unit; person: WorkspacePerson; onDone: () => void }) {
  const app = useApp();
  const remove = async () => {
    const reason = await askReason('إزالة «' + person.displayName + '» من الوحدة', { text: 'من «' + unit.name + '». صلاحياته الممنوحة تبقى حتى تسحبها.', ok: 'إزالة' });
    if (!reason) return;
    api
      .endUnitMember(person.id, unit.id, reason)
      .then(() => (app.toast('أُزيل «' + person.displayName + '» من الوحدة'), onDone()))
      .catch((e: Error) => app.toast(e.message));
  };
  return (
    <button className="um-remove" onClick={remove} aria-label={'إزالة ' + person.displayName + ' من الوحدة'}>
      إزالة
    </button>
  );
}

// ---- 03 audit ----------------------------------------------------------------------------------------------------

const ACTIONS: Record<string, string> = {
  MEMBERSHIP_CREATED: 'منح',
  MEMBERSHIP_ENDED: 'سحب',
  UNIT_GRANT_ADDED: 'منح لكل أعضاء الوحدة',
  UNIT_GRANT_ENDED: 'سحب من أعضاء الوحدة',
  ACCESS_BATCH_SAVED: 'حفظة تعديلات',
  UNIT_MEMBER_ADDED: 'إضافة مستخدم',
  UNIT_MEMBER_ENDED: 'إزالة مستخدم',
};

function AuditTab({ unit, revision }: { unit: Unit; revision: number }) {
  const [page, setPage] = useState(0);
  const [data, setData] = useState<{ total: number; rows: WorkspaceHistoryRow[] } | null>(null);
  useEffect(() => {
    api.workspaceHistory(unit.id, page).then(setData).catch(() => setData(null));
  }, [unit.id, page, revision]);
  const pages = data ? Math.max(1, Math.ceil(data.total / 25)) : 1;
  return (
    <div className="aw-audit" data-testid="aw-audit">
      <div className="aw-table">
        <table className="aw-matrix">
          <thead>
            <tr>
              <th>الوقت</th>
              <th>الإجراء</th>
              <th>المستخدم</th>
              <th>الصلاحية</th>
              <th>بواسطة</th>
              <th>السبب</th>
              <th>مرجع التدقيق</th>
            </tr>
          </thead>
          <tbody>
            {data?.rows.length === 0 && (
              <tr>
                <td colSpan={7} className="aw-muted">لا تغييرات مسجلة لهذه الوحدة بعد.</td>
              </tr>
            )}
            {data?.rows.map((r) => (
              <tr key={r.id}>
                <td className="latin">{fullDate(r.at)}</td>
                <td>{ACTIONS[r.action] ?? r.action}{r.action === 'ACCESS_BATCH_SAVED' && r.grants != null ? ' (إضافة ' + r.grants + ' · سحب ' + r.revokes + ')' : ''}</td>
                <td>{r.person ?? (r.action.startsWith('UNIT_GRANT') ? 'كل أعضاء الوحدة' : '—')}{r.employeeNo && <small className="latin aw-muted"> {r.employeeNo}</small>}</td>
                <td>{r.role ?? '—'}</td>
                <td>{r.by ?? '—'}</td>
                <td>{r.reason ?? '—'}</td>
                <td className="latin">{r.reference ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {data && data.total > 25 && (
        <div className="aw-pager">
          <button className="button compact" disabled={page === 0} onClick={() => setPage(page - 1)}>السابق</button>
          <span>صفحة {n(page + 1)} من {n(pages)}</span>
          <button className="button compact" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>التالي</button>
        </div>
      )}
    </div>
  );
}

// ---- the dividers between the panels (owner, 16 Nov 2026) ------------------------------------------------------------

/** A vertical divider the person drags (or moves with the arrow keys) to widen or narrow a side panel; double-click resets it. */
function Divider({ panel, label, value, box, onWidth, onDone, onReset }: {
  panel: Panel;
  label: string;
  value: number;
  box: RefObject<HTMLDivElement | null>;
  onWidth: (panel: Panel, px: number) => void;
  onDone: () => void;
  onReset: () => void;
}) {
  const [dragging, setDragging] = useState(false);
  const rtl = () => (box.current ? getComputedStyle(box.current).direction === 'rtl' : true);
  const down = (e: ReactPointerEvent<HTMLDivElement>) => {
    const el = e.currentTarget;
    const host = box.current;
    if (!host || e.button !== 0) return;
    e.preventDefault();
    el.setPointerCapture(e.pointerId);
    setDragging(true);
    const dir = rtl();
    const move = (ev: PointerEvent) => onWidth(panel, widthAt(panel, ev.clientX, host.getBoundingClientRect(), dir));
    const up = () => {
      el.removeEventListener('pointermove', move);
      el.removeEventListener('pointerup', up);
      el.removeEventListener('pointercancel', up);
      setDragging(false);
      onDone();
    };
    el.addEventListener('pointermove', move);
    el.addEventListener('pointerup', up);
    el.addEventListener('pointercancel', up);
  };
  const key = (e: ReactKeyboardEvent<HTMLDivElement>) => {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    e.preventDefault();
    // the divider moves the way the arrow points: the tree grows when it moves away from the tree's edge, the file likewise
    const dx = (e.key === 'ArrowLeft' ? -1 : 1) * (e.shiftKey ? 64 : 16);
    const growsRight = panel === 'tree' ? !rtl() : rtl();
    onWidth(panel, value + (growsRight ? dx : -dx));
    onDone();
  };
  return (
    <div
      className={'aw-divider' + (dragging ? ' dragging' : '')}
      role="separator"
      aria-orientation="vertical"
      aria-label={label}
      aria-valuenow={value}
      tabIndex={0}
      title={label + ' — اسحب لتغيير العرض، ونقرتان للعرض الأصلي'}
      data-divider={panel}
      onPointerDown={down}
      onKeyDown={key}
      onDoubleClick={onReset}
    >
      <span aria-hidden="true" />
    </div>
  );
}

// ---- a column's «?», as TNQL's permission help (app/permission_help.py) -------------------------------------------------

const HELP: Record<string, { allows: string; who: string; covers: string; excludes: string; sensitive: string }> = {
  CHAIN_APPROVER: {
    allows: 'اعتماد الطلب أو ردّه عند وصوله إلى مستوى الوحدة في السلسلة الهرمية.',
    who: 'قائد الوحدة أو من يُكلَّف بالاسم.',
    covers: 'الطلبات التي تمر بمستوى هذه الوحدة؛ ومع «هذا المستوى ومع جميع الوحدات التابعة» كل وحدة تابعة ليس لها معتمد مباشر.',
    excludes: 'لا يرد على التوفر، ولا يتخذ القرار التشغيلي النهائي، ولا يدير الصلاحيات.',
    sensitive: 'توقيع اعتماد: يُمنح لشخص بالاسم لا لوحدة كاملة.',
  },
};

function ColumnHelp({ code, name }: { code: string; name: string }) {
  // drawn on the page itself at the button's place: inside the table the pinned columns and the scroll box would cover it
  const [at, setAt] = useState<{ top: number; left: number } | null>(null);
  const h = HELP[code];
  const toggle = (e: React.MouseEvent<HTMLButtonElement>) => {
    if (at) return setAt(null);
    const r = e.currentTarget.getBoundingClientRect();
    setAt({ top: r.bottom + 6, left: Math.min(Math.max(8, r.left + r.width / 2 - 150), window.innerWidth - 308) });
  };
  useEffect(() => {
    if (!at) return;
    const close = () => setAt(null);
    window.addEventListener('scroll', close, true);
    window.addEventListener('resize', close);
    return () => {
      window.removeEventListener('scroll', close, true);
      window.removeEventListener('resize', close);
    };
  }, [at]);
  /** Where the window ends under it, it stands higher: its «إغلاق» is always reachable. */
  const fit = (el: HTMLSpanElement | null) => {
    if (el) el.style.top = Math.max(8, Math.min(at!.top, window.innerHeight - el.offsetHeight - 8)) + 'px';
  };
  const open = !!at;
  const setOpen = (v: boolean) => !v && setAt(null);
  return (
    <span className="aw-help">
      <button type="button" className="aw-help-btn" aria-label={'شرح ' + name} aria-expanded={open} onClick={toggle}>?</button>
      {at && createPortal(
        <span ref={fit} className="aw-help-pop" role="dialog" aria-label={'شرح ' + name} style={{ top: at.top, left: at.left }}>
          <b>{name}</b>
          <span><i>ما تتيحه:</i> {h.allows}</span>
          <span><i>لمن:</i> {h.who}</span>
          <span><i>ما تشمله:</i> {h.covers}</span>
          <span><i>ما لا تشمله:</i> {h.excludes}</span>
          <span className="aw-help-warn">{h.sensitive}</span>
          <button type="button" className="button compact" onClick={() => setOpen(false)}>إغلاق</button>
        </span>,
        document.body,
      )}
    </span>
  );
}

