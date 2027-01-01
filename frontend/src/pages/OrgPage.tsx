import { useEffect, useMemo, useState } from 'react';
import { askReason, askSure } from '../components/ask';
import { api } from '../api/client';
import type { Delegation, Member, OrgDetail } from '../api/types';
import { openAddUser } from '../components/access/addUserLink';
import { UnitFormDialog } from '../components/access/UnitFormDialog';
import { PermissionsDialog } from '../components/access/PermissionsDialog';
import { PersonPicker } from '../components/access/pickers';
import { MainUnitsDialog } from '../components/MainUnitsDialog';
import { DeleteUnitDialog } from '../components/StartFresh';
import { MainUnitCard } from '../components/MainUnitCard';
import { UnitLandCard } from '../components/LandParts';
import { AttachButton, AttachmentChips, useAttachments } from '../components/UnitAttachments';
import { OrgSymbol, SymbolAssignment, SymbolLegend } from '../components/UnitSymbol';
import { Icon } from '../components/ui';
import { rememberReturn } from '../lib/returnContext';
import { flatSource } from '../components/tree/tree';
import { UnitTree } from '../components/tree/UnitTree';
import { Dialog, DialogHead, Heading } from '../components/ui';
import { useApp } from '../lib/app';
import { addDays, dubaiISO, fullDate, todayDubai } from '../lib/dates';
import { counted } from '../lib/ago';
import { stationingSiteHash } from '../lib/stationingLink';

type DelegationForm = { membership: Member; delegateId: string; validFrom: string; validTo: string; reason: string };
type LevelItem = { level: number; name: string; unitCount: number };

const unitInHash = () => /^#org\/([0-9a-f-]{36})$/.exec(location.hash)?.[1] ?? null;

export function OrgPage() {
  const app = useApp();
  const { orgs, revision } = app;
  const canConfigure = app.can('MANAGE_ACCESS');
  const canAdmin = app.can('CONFIGURE');
  const [selected, setSelected] = useState<string | null>(unitInHash);
  const [loaded, setLoaded] = useState<OrgDetail | null>(null);
  const [delegations, setDelegations] = useState<Delegation[]>([]);
  const [editing, setEditing] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<{ id: string; name: string } | null>(null);
  const [mains, setMains] = useState(false);
  const [delegationForm, setDelegationForm] = useState<DelegationForm | null>(null);
  const [unitForm, setUnitForm] = useState<'NEW' | 'EDIT' | null>(null);
  const [levels, setLevels] = useState<LevelItem[]>([]);
  const [levelName, setLevelName] = useState('');
  const [levelNum, setLevelNum] = useState(1);
  const [formError, setFormError] = useState('');
  // the search on the bar opens the unit it found: #org/<id>
  useEffect(() => {
    const on = () => unitInHash() && setSelected(unitInHash());
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  const current = selected ?? orgs[0]?.id ?? null;
  const attached = useAttachments(current, revision);
  // only the chosen unit's own data: while another loads, nothing on the page may name or act on the one before
  const detail = loaded?.org.id === current ? loaded : null;

  useEffect(() => {
    if (!current) return;
    let mine = true;
    api
      .org(current)
      .then((d) => mine && setLoaded(d))
      .catch((e: Error) => mine && app.toast(e.message));
    return () => void (mine = false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current, revision]);

  useEffect(() => {
    api
      .delegations()
      .then(setDelegations)
      .catch(() => setDelegations([]));
    if (canAdmin)
      api.levels().then(setLevels).catch(() => setLevels([]));
  }, [revision, canConfigure, canAdmin]);

  const run = async (fn: () => Promise<unknown>, ok: string) => {
    setFormError('');
    try {
      await fn();
      app.toast(ok);
      app.bump();
      return true;
    } catch (e) {
      setFormError((e as Error).message);
      app.toast((e as Error).message);
      return false;
    }
  };

  const endMembership = async (m: Member) => {
    const reason = await askReason('إنهاء العضوية', { text: 'تُسحب صلاحيات الجهة فوراً، وتبقى قراراته السابقة كما هي.', initial: 'نقل إلى جهة أخرى', ok: 'إنهاء العضوية' });
    if (!reason) return;
    await run(() => api.endMembership(m.membershipId, reason), 'انتهت العضوية؛ تُسحب صلاحيات الجهة فوراً وتبقى القرارات السابقة بصفتها التاريخية');
  };

  const saveDelegation = async () => {
    if (!delegationForm) return;
    const f = delegationForm;
    if (!f.delegateId || !f.validFrom || !f.validTo || f.reason.trim().length < 5) return setFormError('أكمل المفوَّض إليه والفترة وسبب التفويض.');
    const ok = await run(
      () =>
        api.createDelegation({
          delegateId: f.delegateId,
          membershipId: f.membership.membershipId,
          validFrom: dubaiISO(f.validFrom),
          validTo: dubaiISO(f.validTo),
          reason: f.reason.trim(),
        }),
      'سُجل التفويض؛ لا يتجاوز نطاق العضوية الأصلية',
    );
    if (ok) setDelegationForm(null);
  };

  const revoke = async (d: Delegation) => {
    const reason = await askReason('إلغاء التفويض', { text: 'تتوقف الإجراءات المفوضة فوراً.', initial: 'انتهاء الحاجة', ok: 'إلغاء التفويض' });
    if (!reason) return;
    await run(() => api.revokeDelegation(d.id, reason), 'أُلغي التفويض؛ تتوقف الإجراءات المفوضة فوراً');
  };

  const retireUnit = async () => {
    if (!current) return;
    const reason = await askReason('إيقاف الوحدة', { ok: 'إيقاف الوحدة' });
    if (!reason) return;
    await run(() => api.retireUnit(current, reason), 'أُوقفت الوحدة');
  };

  const setEmployeeNo = async (personId: string, displayName: string) => {
    const newNo = await askReason('تعديل الرقم الوظيفي', { text: displayName, field: 'الرقم الوظيفي الجديد', min: 1, ok: 'حفظ', danger: false });
    if (!newNo) return;
    await run(() => api.setEmployeeNo(personId, newNo.trim()), 'حُدث الرقم الوظيفي');
  };

  const saveLevel = async () => {
    if (!levelName.trim()) return setFormError('اسم المستوى مطلوب.');
    const ok = await run(() => api.setLevel(levelNum, levelName.trim()), 'حُفظ المستوى');
    if (ok) { setLevelName(''); setLevelNum(Math.max(...levels.map((l) => l.level), 0) + 1); }
  };

  const removeLevel = async (l: LevelItem) => {
    if (!(await askSure('حذف المستوى ' + l.level + ' (' + l.name + ')؟', { ok: 'حذف', danger: true }))) return;
    await run(() => api.deleteLevel(l.level), 'حُذف المستوى');
  };

  const root = orgs.find((o) => o.depth === 0);
  const tree = useMemo(() => flatSource(orgs), [orgs]);
  const name = detail?.org.name ?? orgs.find((o) => o.id === current)?.name ?? root?.name ?? 'المؤسسة';

  return (
    <>
      <Heading
        title="الهيكل التنظيمي"
        description="الجهة والموقع سجّلان مستقلان، ويرتبطان بالحجوزات والطلبات."
        actions={<>
          <span className="pill">{orgs.length} جهة ضمن نطاقك</span>
          {canAdmin && <button className="button compact" data-testid="org-main-units" onClick={() => setMains(true)}>الوحدات الرئيسية</button>}
          {canAdmin && <button className="button compact primary" onClick={() => setUnitForm('NEW')}>＋ وحدة جديدة</button>}
        </>}
      />
      <div className="org-layout">
        <aside className="card org-tree">
          <h3>شجرة الجهات</h3>
          {/* the one units tree of the application (owner, 16 Nov 2026), not a page-made list of nested cards */}
          <UnitTree
            source={tree}
            label="شجرة الجهات"
            searchLabel="البحث في شجرة الجهات"
            search="ابحث عن جهة بالاسم…"
            selected={current}
            trail={tree.trail(current)}
            openSingleRoot
            onSelect={(o) => setSelected(o.id)}
            icon={(o) => <OrgSymbol orgId={o.id} size={18} />}
            meta={(o) => (o.siteCount ? counted(o.siteCount, 'موقع واحد', 'موقعان', 'مواقع', 'موقعاً') : null)}
            testId="org-page-tree"
          />
        </aside>
        <div className="stack">
          <section className="card org-summary">
            <span className="eyebrow" dir="rtl">الوحدة</span>
            <div className="org-identity">
              <OrgSymbol orgId={current} size={44} withText />
              <h2>{name}</h2>
            </div>
            <AttachmentChips view={attached} />
            {current && attached && <div className="flex" style={{ margin: '8px 0 6px' }}><AttachButton key={current} unit={{ id: current, name }} view={attached} /></div>}
            {app.can('CREATE_RESTATIONING') && current && (
              <div className="flex" style={{ gap: 8, margin: '8px 0 6px' }}>
                {/* Owner UX consolidation §5 (20 Nov 2026): the unit → مساحة التمركز path, with the unit preselected. */}
                <a
                  className="button compact primary"
                  data-testid="org-start-restation"
                  href={'#restationing/new?unit=' + current + '&purpose=RESTATIONING'}
                  onClick={() => rememberReturn('#org')}
                >
                  <Icon name="map" /> طلب إعادة تمركز لهذه الوحدة
                </a>
              </div>
            )}
            {canAdmin && detail && (
              <div className="flex" style={{ gap: 8, flexWrap: 'wrap', margin: '8px 0 6px' }}>
                <button className="button compact" onClick={() => setUnitForm('EDIT')}>تعديل الوحدة</button>
                {detail.org.status === 'ACTIVE' && <button className="button compact danger" onClick={retireUnit}>إيقاف الوحدة</button>}
                {app.me.startFresh && current && <button className="button compact danger" data-testid="org-delete" onClick={() => setDeleting({ id: current, name: detail.org.name })}>حذف الوحدة وما يتبعها</button>}
              </div>
            )}
            {canAdmin && current && <MainUnitCard orgId={current} revision={revision} onSelect={setSelected} />}
            <SymbolLegend />
            {app.can('CONFIGURE') && current && <SymbolAssignment key={current} orgId={current} orgName={name} />}
            <p className="micro muted" style={{ marginTop: 7 }}>
              عند انتهاء عضوية شخص تتوقف صلاحياته في هذه الوحدة فوراً.
            </p>
            {detail && !detail.members.some((m) => m.active) && <p className="micro muted">لا أفراد نشطين في هذه الوحدة.</p>}
          </section>
          {current && <UnitLandCard key={'land' + current} unitId={current} revision={revision} />}
          <section className="card">
            <div className="column-heading flex spread">
              <h3>أفراد الوحدة</h3>
              {canConfigure && current && (
                <button
                  className="button compact primary"
                  data-testid="org-add-user"
                  onClick={() => openAddUser({ id: current, name })}
                >
                  ＋ إضافة مستخدم
                </button>
              )}
            </div>
            <div className="table-scroll">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>الشخص</th>
                    <th>الدور</th>
                    <th>النطاق</th>
                    <th>من</th>
                    <th>إلى</th>
                    <th>الحالة</th>
                    <th>إجراء</th>
                  </tr>
                </thead>
                <tbody>
                  {(detail?.members ?? []).map((m) => (
                    <tr key={m.membershipId}>
                      <td>
                        {m.person.displayName}
                        <br />
                        <span className="latin tiny muted">{m.person.employeeNo}</span>
                        {canAdmin && m.person.id && <button className="text-link" style={{ marginInlineStart: 6 }} onClick={() => setEmployeeNo(m.person.id, m.person.displayName)}>تغيير الرقم</button>}
                      </td>
                      <td>{m.role.name}</td>
                      <td>{m.site?.name ?? 'الجهة'}</td>
                      <td>{fullDate(m.validFrom)}</td>
                      <td>{m.validTo ? fullDate(m.validTo) : 'مستمرة'}</td>
                      <td>
                        <span className={'pill ' + (m.active ? 'green' : '')}>{m.active ? 'نشطة' : 'منتهية'}</span>
                      </td>
                      <td>
                        {m.active && canConfigure && (
                          <button className="button compact" style={{ marginInlineEnd: 6 }} data-testid="org-edit-roles" onClick={() => setEditing(m.person.id)}>
                            تعديل الصلاحيات
                          </button>
                        )}
                        {m.active && canConfigure && (
                          <button className="button compact danger" onClick={() => endMembership(m)}>
                            إنهاء
                          </button>
                        )}
                        {/* rights of administration are never delegated (the server refuses them): no button that can only be refused */}
                        {m.active && m.person.id === app.me.id && m.role.delegable !== 'false' && (
                          <button
                            className="button compact"
                            style={{ marginInlineStart: 6 }}
                            onClick={() => {
                              setFormError('');
                              setDelegationForm({ membership: m, delegateId: '', validFrom: todayDubai(), validTo: addDays(todayDubai(), 7), reason: '' });
                            }}
                          >
                            تفويض
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                  {detail && !detail.members.length && (
                    <tr>
                      <td colSpan={7} className="empty">
                        لا توجد عضويات
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </section>
          <section className="card">
            <div className="column-heading">
              <h3>المرافق المرتبطة</h3>
            </div>
            <div className="table-scroll">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>المرفق</th>
                    <th>التصنيف</th>
                    <th>السعة</th>
                    <th>إجراء</th>
                  </tr>
                </thead>
                <tbody>
                  {(detail?.sites ?? []).map((s) => (
                    <tr key={s.id}>
                      <td>{s.name}</td>
                      <td>{s.kind}</td>
                      <td>{s.capacity ?? '—'}</td>
                      <td>
                        <button
                          className="button compact"
                          onClick={() => {
                            // opens «مساحة التمركز» on this site with this organisation selected (V-09)
                            app.setSelectedSiteId(s.id);
                            location.hash = stationingSiteHash(s.id, current);
                          }}
                        >
                          على الخريطة
                        </button>
                      </td>
                    </tr>
                  ))}
                  {detail && !detail.sites.length && (
                    <tr>
                      <td colSpan={4} className="empty">
                        لا توجد مرافق مسؤولة عنها هذه الجهة
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </section>
          <section className="card">
            <div className="column-heading">
              <h3>التفويضات</h3>
            </div>
            <div className="table-scroll">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>المفوِّض</th>
                    <th>المفوَّض إليه</th>
                    <th>الدور والجهة</th>
                    <th>الفترة</th>
                    <th>الحالة</th>
                    <th>إجراء</th>
                  </tr>
                </thead>
                <tbody>
                  {delegations.map((d) => (
                    <tr key={d.id}>
                      <td>{d.delegator.name}</td>
                      <td>{d.delegate.name}</td>
                      <td>
                        {d.role.name} · {d.organization.name}
                      </td>
                      <td>
                        {fullDate(d.validFrom)} ← {fullDate(d.validTo)}
                      </td>
                      <td>
                        <span className={'pill ' + (d.active ? 'green' : d.revokedAt ? 'red' : '')}>{d.active ? 'نشط' : d.revokedAt ? 'ملغى' : 'منتهٍ'}</span>
                      </td>
                      <td>
                        {d.active && (canConfigure || d.delegator.id === app.me.id) && (
                          <button className="button compact danger" onClick={() => revoke(d)}>
                            إلغاء
                          </button>
                        )}
                      </td>
                    </tr>
                  ))}
                  {!delegations.length && (
                    <tr>
                      <td colSpan={6} className="empty">
                        لا توجد تفويضات ضمن نطاقك
                      </td>
                    </tr>
                  )}
                </tbody>
              </table>
            </div>
          </section>
          <div className="note">
            تغيير تبعية الشخص يعيد تحديد نطاقه فوراً. تبقى الطلبات مرتبطة بالجهة، وتُحفظ هوية المعتمد وصفته وقت القرار، وتعود المهام المفتوحة إلى شاغلي الدور.
          </div>
        </div>
      </div>

      {editing && <PermissionsDialog personId={editing} organizationId={current ?? undefined} onClose={() => setEditing(null)} onChanged={app.bump} />}
      {deleting && <DeleteUnitDialog unit={deleting} onClose={() => setDeleting(null)} onDeleted={() => (setDeleting(null), setSelected(null), app.bump())} />}
      {mains && <MainUnitsDialog onClose={() => setMains(false)} onOpen={(id) => (setMains(false), setSelected(id))} />}

      <Dialog open={!!delegationForm} onClose={() => setDelegationForm(null)} className="small-dialog">
        {delegationForm && (
          <>
            <DialogHead
              eyebrow="تفويض جديد"
              title={'تفويض دور ' + delegationForm.membership.role.name}
              small="لا يمنح التفويض صلاحية أوسع من العضوية الأصلية"
              onClose={() => setDelegationForm(null)}
            />
            <div className="dialog-content">
              <label className="field">
                <span>المفوَّض إليه</span>
                {/* the directory opens only to an access manager (ADR-027): say so instead of an empty list */}
                {canConfigure
                  ? <PersonPicker value={delegationForm.delegateId} onChange={(delegateId) => setDelegationForm({ ...delegationForm, delegateId })} />
                  : <p className="micro muted" role="status" data-testid="delegate-by-manager">اختيار الأشخاص متاح لمدير صلاحيات الوحدة. اطلب منه إضافة الصلاحية لمن ينوب عنك في هذه الفترة.</p>}
              </label>
              <div className="row">
                <label className="field">
                  <span>من</span>
                  <input type="date" value={delegationForm.validFrom} onChange={(e) => setDelegationForm({ ...delegationForm, validFrom: e.target.value })} />
                </label>
                <label className="field">
                  <span>إلى — غير مشمول</span>
                  <input type="date" value={delegationForm.validTo} onChange={(e) => setDelegationForm({ ...delegationForm, validTo: e.target.value })} />
                </label>
              </div>
              <label className="field">
                <span>سبب التفويض</span>
                <textarea value={delegationForm.reason} onChange={(e) => setDelegationForm({ ...delegationForm, reason: e.target.value })} />
              </label>
              <div className="error-text" role="alert">
                {formError}
              </div>
            </div>
            <div className="dialog-actions">
              <button className="button primary" disabled={!canConfigure} onClick={saveDelegation}>
                تسجيل التفويض
              </button>
              <button className="button" onClick={() => setDelegationForm(null)}>
                إلغاء
              </button>
            </div>
          </>
        )}
      </Dialog>

      {unitForm && (
        <UnitFormDialog unit={unitForm === 'EDIT' && detail ? { id: detail.org.id, name: detail.org.name } : null}
          parentId={(unitForm === 'EDIT' ? detail?.org.parentId : current) ?? ''} onClose={() => setUnitForm(null)} onSaved={() => setUnitForm(null)} />
      )}

      {/* Level Management — shown below the main layout for CONFIGURE holders */}
      {canAdmin && (
        <section className="card" style={{ marginTop: 18 }}>
          <div className="column-heading flex spread">
            <h3>المستويات التنظيمية</h3>
          </div>
          <div className="table-scroll">
            <table className="data-table">
              <thead><tr><th>المستوى</th><th>الاسم</th><th>الوحدات</th><th>إجراء</th></tr></thead>
              <tbody>
                {levels.map((l) => (
                  <tr key={l.level}>
                    <td className="latin">{l.level}</td>
                    <td>{l.name}</td>
                    <td>{l.unitCount}</td>
                    <td>{l.unitCount === 0 && <button className="button compact danger" onClick={() => removeLevel(l)}>حذف</button>}</td>
                  </tr>
                ))}
                {!levels.length && <tr><td colSpan={4} className="empty">لا توجد مستويات معرّفة</td></tr>}
              </tbody>
            </table>
          </div>
          <div className="flex" style={{ gap: 8, padding: '12px 16px' }}>
            <label className="field" style={{ marginBottom: 0, flex: '0 0 80px' }}><span>رقم</span><input type="number" min={1} max={20} value={levelNum} onChange={(e) => setLevelNum(Number(e.target.value))} /></label>
            <label className="field" style={{ marginBottom: 0, flex: 1 }}><span>اسم المستوى</span><input value={levelName} onChange={(e) => setLevelName(e.target.value)} placeholder="مثال: فرع، قسم، إدارة" /></label>
            <button className="button primary" style={{ alignSelf: 'flex-end', minHeight: 42 }} onClick={saveLevel}>＋ حفظ المستوى</button>
          </div>
          {formError && <p className="error-text" style={{ padding: '0 16px 10px' }}>{formError}</p>}
        </section>
      )}
    </>
  );
}
