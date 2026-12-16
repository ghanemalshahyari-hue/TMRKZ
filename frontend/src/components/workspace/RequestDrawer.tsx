import { PURPOSE_TITLE, isPurpose } from '../../lib/requestPurpose';
import { useMemo, useState } from 'react';
import type { RestationingListItem, RestationingState } from '../../api/types';
import { counted } from '../../lib/ago';
import { fullDate } from '../../lib/dates';
import { newRequestHref } from '../../lib/navigation';
import { EXCEEDS_CHIP } from '../../lib/workspace';
import { Icon } from '../ui';
import { StatePill } from './StatePill';

const REVIEW: RestationingState[] = ['UNDER_REVIEW', 'RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED', 'CANCELLATION_PENDING', 'START_HELD_PENDING_CANCELLATION'];
const ACTIVE: RestationingState[] = ['ACTIVATED_PERMANENT', 'ACTIVE_TEMPORARY', 'TEMPORARY_SCHEDULED', 'EXTENSION_ACTIVATED', 'APPROVED_NOT_ACTIVATED'];
/**
 * «متابعة الطلبات» (owner, 29 Nov 2026): the filters of the former «الطلبات» page merged here — whose turn it is, where it
 * waits, its state — and, separately, its type.
 */
const GROUPS: { key: string; label: string; test: (r: RestationingListItem) => boolean }[] = [
  { key: 'all', label: 'الكل', test: () => true },
  { key: 'mine', label: 'بانتظاري', test: (r) => !!r.myTurn },
  { key: 'review', label: 'قيد الاعتماد', test: (r) => REVIEW.includes(r.state) },
  { key: 'ops', label: 'بانتظار عمليات الوحدة', test: (r) => r.state === 'UNDER_REVIEW' && r.currentStageKind === 'UNIT_OPERATIONS' },
  { key: 'final', label: 'بانتظار الاعتماد النهائي', test: (r) => r.state === 'UNDER_REVIEW' && r.currentStageKind === 'FINAL' },
  { key: 'draft', label: 'مسودات', test: (r) => r.state === 'DRAFT' },
  { key: 'active', label: 'مفعّلة', test: (r) => ACTIVE.includes(r.state) },
  { key: 'fyi', label: 'للعلم', test: (r) => !!r.fyi },
];
const TYPES: { key: string; label: string; purposes: string[] | null }[] = [
  { key: 'any', label: 'كل الأنواع', purposes: null },
  { key: 'deployment', label: 'مناطق الانتشار', purposes: ['DEPLOYMENT_AREAS'] },
  { key: 'restationing', label: 'إعادة التمركز', purposes: ['RESTATIONING'] },
  { key: 'initial', label: 'التمركز المبدئي', purposes: ['INITIAL_STATIONING'] },
  { key: 'site', label: 'اعتماد المواقع', purposes: ['SITE_REGISTRATION'] },
];

/**
 * The request list as a collapsible drawer (§16): number, state, requesting unit, permanent/temporary and the current
 * approval stage, and «يتجاوز المسموح» on a request beyond the policy (ADR-078). Choosing a request updates the same workspace.
 */
export function RequestDrawer({ items, selected, onSelect, open, setOpen, canCreate, onCreate, accessHref = null, fixed = false }: {
  items: RestationingListItem[] | null;
  selected: string | null;
  onSelect: (id: string) => void;
  open: boolean;
  setOpen: (o: boolean) => void;
  canCreate: boolean;
  onCreate: () => void;
  /** Where this person's permission requests are followed (they have pages of their own). */
  accessHref?: string | null;
  /** The list is the page itself: always open, nothing to fold. */
  fixed?: boolean;
}) {
  // a home tile or a notice may open the page on «بانتظاري» — a decision to take, or a returned request to correct (#restationing?filter=mine)
  const [group, setGroup] = useState(() => (typeof location !== 'undefined' && /[?&]filter=mine\b/.test(location.hash) ? 'mine' : 'all'));
  const [type, setType] = useState('any');
  const shown = useMemo(() => {
    const g = GROUPS.find((x) => x.key === group) ?? GROUPS[0];
    const t = TYPES.find((x) => x.key === type) ?? TYPES[0];
    return (items ?? []).filter((r) => g.test(r) && (!t.purposes || t.purposes.includes(r.purpose ?? 'RESTATIONING')));
  }, [items, group, type]);
  const count = (g: (typeof GROUPS)[number]) => (items ?? []).filter(g.test).length;
  return (
    <section className={'tz-drawer' + (open ? ' open' : '')} aria-label="طلبات إعادة التمركز">
      <div className="tz-drawer-head">
        {fixed ? (
          <span className="tz-drawer-toggle"><Icon name="file" /><span>الطلبات ضمن نطاقك</span><span className="tz-chip">{items?.length ?? '…'}</span></span>
        ) : (
          <button className="tz-drawer-toggle" aria-expanded={open} onClick={() => setOpen(!open)}>
            <Icon name="file" />
            <span>الطلبات</span>
            <span className="tz-chip">{items?.length ?? '…'}</span>
            <Icon name="chevron" />
          </button>
        )}
        {canCreate && <a className="button primary compact tz-new" href={newRequestHref()} data-create={!!onCreate}>＋ طلب جديد</a>}
      </div>
      {open && (
        <>
          <div className="tz-filters" role="group" aria-label="تصفية الطلبات" style={{ flexWrap: 'wrap' }}>
            {GROUPS.filter((g) => g.key === 'all' || g.key === group || count(g) > 0).map((g) => (
              <button key={g.key} data-filter={g.key} className={'tz-filter' + (group === g.key ? ' active' : '')} aria-pressed={group === g.key} onClick={() => setGroup(g.key)}>
                {g.label}{g.key !== 'all' && count(g) > 0 ? ' ' + count(g) : ''}
              </button>
            ))}
          </div>
          <div className="tz-filters" role="group" aria-label="نوع الطلب" style={{ flexWrap: 'wrap' }}>
            {TYPES.filter((t) => !t.purposes || t.key === type || (items ?? []).some((r) => t.purposes!.includes(r.purpose ?? 'RESTATIONING'))).map((t) => (
              <button key={t.key} data-type={t.key} className={'tz-filter' + (type === t.key ? ' active' : '')} aria-pressed={type === t.key} onClick={() => setType(t.key)}>
                {t.label}
              </button>
            ))}
            {accessHref && <a className="tz-filter" href={accessHref} data-testid="access-requests-link">طلبات الصلاحيات ←</a>}
          </div>
          <div className="rs-list">
            {items == null && <div className="tz-muted tz-pad">جارٍ التحميل…</div>}
            {items?.length === 0 && <div className="tz-muted tz-pad">لا توجد طلبات ضمن نطاقك.</div>}
            {!!items?.length && shown.length === 0 && <div className="tz-muted tz-pad">لا توجد طلبات بهذه التصفية.</div>}
            {shown.map((r) => (
              <button key={r.id} className={'rs-item' + (r.id === selected ? ' active' : '')} aria-current={r.id === selected} onClick={() => onSelect(r.id)}>
                <span className="rs-item-head">
                  <b>{r.number}</b>
                  {r.purpose && r.purpose !== 'RESTATIONING' && isPurpose(r.purpose) && <small className="tz-code">{PURPOSE_TITLE[r.purpose]}</small>}
                  <StatePill state={r.state} />
                  {r.exceedsPolicy && <span className="pill orange" data-exceeds>{EXCEEDS_CHIP}</span>}
                </span>
                <span>
                  {r.requestingUnit.name} · {r.kind === 'TEMPORARY' ? 'مؤقت' : r.kind === 'EXTENSION' ? 'تمديد' : 'دائم'} · {counted(r.units, 'وحدة واحدة', 'وحدتان', 'وحدات', 'وحدة')}
                </span>
                {r.currentStage && (
                  <small>
                    المرحلة الحالية: {r.currentStage}
                    {r.currentStageUnit ? ' · ' + r.currentStageUnit : ''}
                  </small>
                )}
                <small>
                  {r.requester.name}
                  {r.mine ? ' (أنت)' : ''} · {fullDate(r.updatedAt)}
                </small>
              </button>
            ))}
          </div>
        </>
      )}
    </section>
  );
}
