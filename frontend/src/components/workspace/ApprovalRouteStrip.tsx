import type { RestationingChecks, RestationingRequest } from '../../api/types';
import { fullDate } from '../../lib/dates';
import { routeStrip, type StripStatus } from '../../lib/workspace';
import { Icon } from '../ui';

/** The request's audit actions in words (owner, 29 Nov 2026); an unknown action shows its code. */
const ACTION: Record<string, string> = {
  RESTATIONING_CREATED: 'إنشاء الطلب',
  RESTATIONING_EDITED: 'تعديل المسودة',
  RESTATIONING_APPROVER_EDITED: 'تعديل من المعتمد أثناء الاعتماد',
  RESTATIONING_SUBMITTED: 'إرسال الطلب',
  RESTATIONING_RESUBMITTED: 'إعادة الإرسال بعد التعديل',
  HIERARCHY_LEVEL_SKIPPED: 'تجاوز مستوى (لا معتمد للسلسلة الهرمية)',
  RESTATIONING_STAGE_APPROVED: 'اعتماد مرحلة',
  RESTATIONING_FINAL_APPROVAL: 'الاعتماد النهائي',
  RESTATIONING_RETURNED: 'إرجاع للتعديل',
  RESTATIONING_REJECTED: 'رفض',
  RESTATIONING_PAUSED: 'إيقاف مؤقت (تغيّر الهيكل)',
  RESTATIONING_RECONFIRMED: 'إعادة تأكيد بعد تغيّر الهيكل',
  RESTATIONING_ACTIVATED: 'تفعيل التمركز',
  DEPLOYMENT_AREAS_ACTIVATED: 'تفعيل مناطق الانتشار',
  RESTATIONING_FYI_DISTRIBUTED: 'إرسال للعلم',
  RESTATIONING_CANCELLATION_REQUESTED: 'طلب إلغاء',
  RESTATIONING_START_CANCELLATION_REQUESTED: 'طلب إلغاء قبل البدء',
  RESTATIONING_EARLY_RETURN_REQUESTED: 'طلب عودة مبكرة',
  RESTATIONING_RETURNED_EARLY: 'عودة مبكرة',
  RESTATIONING_TEMPORARY_STARTED: 'بدء التمركز المؤقت',
  RESTATIONING_TEMPORARY_RETURNED: 'انتهاء التمركز المؤقت',
  RESTATIONING_EXTENSION_CREATED: 'طلب تمديد',
  RESTATIONING_EXTENSION_ACTIVATED: 'تفعيل التمديد',
  RESTATIONING_EXTENSION_LAPSED: 'انقضاء التمديد',
  STATIONING_START_HELD: 'تعليق البدء',
};

/** Who decides a stage still to come: its unit with its level, or the permission that decides it. */
function stageWho(s: { kind: string; unit: { name: string } | null; unitLevel?: number | null }): string {
  if (s.unit) return 'الجهة: ' + s.unit.name + (s.unitLevel != null ? ` (المستوى ${s.unitLevel})` : '');
  if (s.kind === 'UNIT_OPERATIONS') return 'صاحب «اعتماد عمليات الوحدة»';
  if (s.kind === 'FINAL') return 'صاحب «الاعتماد النهائي»';
  return '—';
}

const MARK: Record<StripStatus, [string, string]> = {
  done: ['✓', 'مكتملة'],
  carried: ['↺', 'محمولة من قرار سابق'],
  skipped: ['⤼', 'تم التجاوز — لا يوجد معتمد للسلسلة الهرمية'],
  current: ['●', 'المرحلة الحالية'],
  upcoming: ['', 'قادمة'],
  rejected: ['✕', 'رُفض الطلب'],
  returned: ['↩', 'أعادت الطلب للتعديل'],
};


/**
 * The approval strip along the bottom of the map (§15): the request's ACTUAL route, stage by stage — fixed label, unit,
 * status, who decided and when, the current stage — with the full history (every stage's facts, earlier routes and the
 * submissions) one click away. Nothing is assumed about which levels exist.
 */
export function ApprovalRouteStrip({ request, checks, open, setOpen }: { request: RestationingRequest; checks: RestationingChecks | null; open: boolean; setOpen: (o: boolean) => void }) {
  const { nodes, expected } = routeStrip(request, checks);
  const r = request;
  // the stages not decided yet: the request's own route, or the route expected when a draft is sent
  const pending: { key: string; label: string; kind: string; unit: { name: string } | null; unitLevel?: number | null; current: boolean }[] =
    r.route.length > 0
      ? r.route.filter((s) => !s.mark).map((s) => ({ key: s.key, label: s.label, kind: s.kind, unit: s.unit, unitLevel: s.unitLevel, current: s.current }))
      : expected && checks?.route
        ? checks.route.map((s) => ({ key: s.key, label: s.label, kind: s.kind, unit: s.unit, current: false }))
        : [];
  return (
    <div className={'tz-strip rs-route' + (open ? ' open' : '')}>
      <div className="tz-strip-head">
        <h3>
          <Icon name="route" /> مسار الاعتماد {r.routeNo > 1 ? `(البناء ${r.routeNo})` : ''} {expected && <small>المسار المتوقع عند الإرسال</small>}
        </h3>
        <button className="tz-tool" aria-expanded={open} onClick={() => setOpen(!open)}>
          {open ? 'إخفاء التفاصيل' : 'السجل الكامل'} <Icon name="chevron" />
        </button>
      </div>
      <ol className="tz-steps" aria-label="مراحل الاعتماد">
        {nodes.map((n) => (
          <li key={n.key} className={'tz-step ' + n.status} aria-current={n.status === 'current' ? 'step' : undefined} title={MARK[n.status][1]}>
            <span className="tz-step-mark" aria-label={MARK[n.status][1]}>{MARK[n.status][0]}</span>
            <b>{n.label}</b>
            {n.unit && <small className="rs-stage-unit">الجهة: {n.unit}</small>}
            {n.person && <small>{n.status === 'carried' ? 'حمله' : n.key === 'requester' ? '' : 'قرره'} {n.person}</small>}
            {n.at && n.key !== 'requester' && <small className="tz-muted">{fullDate(n.at)}</small>}
            {n.status === 'current' && n.key !== 'requester' && n.key !== 'activation' && <small className="rs-now">المرحلة الحالية</small>}
            {n.note && <small className="tz-muted">{n.note}</small>}
          </li>
        ))}
      </ol>
      <div className="tz-strip-history" hidden={!open}>
        {/* «سجل الإجراءات» (owner, 29 Nov 2026): one table — every action in order (approvals, a passed level, returns,
            rejections, cancellations, activation), then the stages still to come; the stage cards that followed it are folded in */}
        <table className="data-table" data-testid="route-actions">
          <thead>
            <tr>
              <th>#</th>
              <th>الإجراء</th>
              <th>المرحلة</th>
              <th>بواسطة</th>
              <th>الصفة / الجهة</th>
              <th>التاريخ</th>
              <th>السبب / الملاحظة</th>
            </tr>
          </thead>
          <tbody>
            {(r.actionLog ?? []).map((a, i) => (
              <tr key={'a' + i} data-action={a.action}>
                <td className="latin">{i + 1}</td>
                <td>{ACTION[a.action] ?? a.action}</td>
                <td>{a.stage ?? '—'}</td>
                <td>{a.actor ?? '—'}</td>
                <td>{[a.role, a.unit].filter(Boolean).join(' · ') || '—'}</td>
                <td>{fullDate(a.at)}</td>
                <td>{a.reason || '—'}</td>
              </tr>
            ))}
            {pending.map((s, i) => (
              <tr key={'p' + s.key} data-pending={s.current ? 'current' : 'upcoming'} className={s.current ? 'is-current' : 'tz-muted'}>
                <td className="latin">{(r.actionLog?.length ?? 0) + i + 1}</td>
                <td>{s.current ? '● بانتظار القرار' : expected ? 'متوقع عند الإرسال' : 'قادمة'}</td>
                <td>{s.label}</td>
                <td>—</td>
                <td>{stageWho(s)}</td>
                <td>—</td>
                <td>—</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

