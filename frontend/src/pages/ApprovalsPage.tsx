import { useEffect, useState } from 'react';
import { api, type OverviewItem } from '../api/client';
import { Heading, Icon } from '../components/ui';
import { StatePill } from '../components/workspace/StatePill';
import { useApp } from '../lib/app';
import { since } from '../lib/ago';
import { fullDate } from '../lib/dates';
import { EXCEEDS_CHIP } from '../lib/workspace';
import { waitingGroups, waitingHref, waitingType } from '../lib/waiting';
import { ReviewPage } from './ReviewPage';

/**
 * «الاعتمادات» (ADR-133): everything that waits for this person, stationing and permission requests together, each opened where it
 * is decided. The page used to open the desk of the facility requests, which is empty wherever only stationing requests are made,
 * while the approver's own requests waited elsewhere. That desk is still here, below, whenever it has something to show.
 */
export function ApprovalsPage() {
  const app = useApp();
  const [items, setItems] = useState<OverviewItem[] | null>(null);
  const [facility, setFacility] = useState(false);
  const [facilityTasks, setFacilityTasks] = useState(0);
  const [tick, setTick] = useState(0);
  // another approver may decide first: read again when the window comes back, and every half minute while it is in front
  useEffect(() => {
    const bump = () => document.visibilityState === 'visible' && setTick((t) => t + 1);
    const timer = window.setInterval(bump, 30_000);
    window.addEventListener('focus', bump);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', bump);
    };
  }, []);
  useEffect(() => {
    api.requestOverview('MY_TURN').then(setItems).catch((e: Error) => (setItems((x) => x ?? []), app.toast(e.message)));
    api.requests({ excludeDrafts: true, size: 1 }).then((p) => setFacility(p.items.length > 0)).catch(() => setFacility(false));
    if (app.can('REVIEW')) api.tasks().then((t) => setFacilityTasks(t.length)).catch(() => setFacilityTasks(0));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [app.revision, tick]);
  const groups = waitingGroups(items ?? []);
  const waiting = groups.decide.length + facilityTasks;
  return (
    <section data-testid="approvals">
      <Heading
        title="الاعتمادات"
        description="كل ما ينتظر قرارك: طلبات التمركز والصلاحيات والمرافق. اضغط الطلب لفتحه واتخاذ القرار."
        actions={<span className={'pill' + (waiting ? ' orange' : '')} data-testid="approvals-count">{waiting ? waiting + ' بانتظار قرارك' : 'لا شيء بانتظارك'}</span>}
      />
      {items == null && <div className="empty">جارٍ التحميل…</div>}
      {items?.length === 0 && !facility && (
        <div className="empty" data-testid="approvals-empty">
          <p>لا ينتظرك أي طلب الآن. يصلك تنبيه عند وصول طلب جديد.</p>
        </div>
      )}
      <Group title="بانتظار قرارك" items={groups.decide} testid="approvals-decide" />
      <Group title="أُعيدت إليك للتعديل" items={groups.returned} testid="approvals-returned" />
      <Group title="معتمدة وتنتظر التفعيل" items={groups.activate} testid="approvals-activate" />
      <Group title="للعلم: أكّد اطلاعك" items={groups.fyi} testid="approvals-fyi" />
      {facility && <div style={{ marginTop: 28 }} data-testid="approvals-facility"><ReviewPage embedded /></div>}
    </section>
  );
}

function Group({ title, items, testid }: { title: string; items: OverviewItem[]; testid: string }) {
  if (!items.length) return null;
  return (
    <section className="card padding" data-testid={testid} style={{ marginBottom: 14 }}>
      <h3 style={{ marginTop: 0 }}>{title} <span className="pill">{items.length}</span></h3>
      <ul className="ap-list">
        {items.map((i) => (
          <li key={i.type + i.id}>
            <a href={waitingHref(i)} data-testid="approval-item" data-type={i.type}>
              <span className="ap-what">
                <b>{waitingType(i)}</b>
                <small>{[i.requestingUnit?.name, i.person ?? i.requester?.name].filter(Boolean).join(' · ')}</small>
              </span>
              <span className="ap-where">
                {i.currentStage ? <small>المرحلة: {i.currentStage}</small> : i.stateLabel ? <small>{i.stateLabel}</small> : <StatePill state={i.state as never} />}
                {i.exceedsPolicy && <span className="pill orange">{EXCEEDS_CHIP}</span>}
              </span>
              <small className="ap-when"><span className="latin">{i.number}</span>{i.updatedAt ? ' · ' : ''}{i.updatedAt && <span title={fullDate(i.updatedAt)}>{since(i.since ?? i.updatedAt)}</span>}</small>
              <span className="ap-go">فتح <Icon name="chevron" /></span>
            </a>
          </li>
        ))}
      </ul>
    </section>
  );
}
