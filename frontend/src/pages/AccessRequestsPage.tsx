import { useEffect, useState } from 'react';
import { api, type OverviewItem } from '../api/client';
import { Heading } from '../components/ui';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { accessTabs, tabOfHash, type AccessTab } from '../lib/accessTabs';
import { AccessDesk, useAccessDesk } from './AccessInboxPage';
import { AccessRequestPage } from './AccessRequestPage';

const TITLE: Record<AccessTab, string> = { waiting: 'تنتظر قرارك', following: 'تتابعها', mine: 'طلبي', all: 'كل الطلبات' };

/**
 * «طلبات الصلاحيات» (owner, 28 Dec 2026; ADR-141): asking for a permission, deciding what others ask for and looking up any of them
 * were three pages of nearly one name. One page now, each part a tab shown only to whoever has it; someone who only asks sees the
 * asking alone. The older addresses (#accessInbox, #requestAccess, #allRequests) open their tab.
 */
export function AccessRequestsPage() {
  const app = useApp();
  const tabs = accessTabs(app.can);
  const [asked, setAsked] = useState<AccessTab | null>(() => tabOfHash(location.hash));
  useEffect(() => {
    const follow = () => setAsked(tabOfHash(location.hash));
    window.addEventListener('hashchange', follow);
    return () => window.removeEventListener('hashchange', follow);
  }, []);
  const decides = tabs.includes('waiting');
  const desk = useAccessDesk(decides);
  const tab = asked && tabs.includes(asked) ? asked : tabs[0];
  if (tabs.length === 1 && tab === 'mine') return <AccessRequestPage />;
  const count: Partial<Record<AccessTab, number>> = { waiting: desk.items?.length ?? 0, following: desk.following.advised.length + desk.following.underReview.length };
  const go = (t: AccessTab) => {
    history.replaceState(null, '', '#accessInbox?tab=' + t);
    setAsked(t);
  };
  return (
    <section data-testid="access-requests">
      <Heading title="طلبات الصلاحيات" description={tabs.includes('mine') ? 'ما ينتظر قرارك، وما تتابعه، وما تطلبه لنفسك.' : 'ما ينتظر قرارك، وما تتابعه، وكل الطلبات ضمن نطاقك.'} />
      <div className="arq-tabs" role="tablist" aria-label="أقسام طلبات الصلاحيات">
        {tabs.map((t) => (
          <button key={t} type="button" role="tab" aria-selected={tab === t} className={tab === t ? 'on' : ''} data-tab={t} onClick={() => go(t)}>
            {TITLE[t]}{!!count[t] && <b className={t === 'waiting' ? 'due' : ''}>{count[t]}</b>}
          </button>
        ))}
      </div>
      {tab === 'mine' ? <AccessRequestPage embedded /> : tab === 'all' ? <AllAccess /> : <AccessDesk desk={desk} part={tab} />}
    </section>
  );
}

/** Every permission request this person may see, newest first, with a search; one that waits for them opens where it is decided. */
function AllAccess() {
  const app = useApp();
  const [all, setAll] = useState<OverviewItem[] | null>(null);
  const [q, setQ] = useState('');
  useEffect(() => {
    api.requestOverview('ALL').then((l) => setAll(l.filter((i) => i.type === 'ACCESS'))).catch((e: Error) => (setAll([]), app.toast(e.message)));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [app.revision]);
  const has = q.trim();
  const shown = (all ?? []).filter((i) => !has || [i.number, i.person, i.requestingUnit?.name, i.stateLabel].some((v) => v?.includes(has)));
  if (all == null) return <div className="empty">جارٍ التحميل…</div>;
  if (!all.length) return <div className="empty">لا توجد طلبات صلاحية ضمن نطاقك.</div>;
  return (
    <div className="card padding">
      <label className="field arq-search"><span>بحث</span><input type="search" value={q} placeholder="رقم الطلب أو الاسم أو الوحدة" onChange={(e) => setQ(e.target.value)} /></label>
      <div className="table-scroll">
        <table className="table" data-testid="overview-list">
          <thead><tr><th>الرقم</th><th>مقدم الطلب</th><th>الوحدة</th><th>الحالة</th><th>المرحلة</th><th>آخر تحديث</th></tr></thead>
          <tbody>
            {shown.map((i) => (
              <tr key={i.id + (i.mine ? 'm' : 't')} data-type={i.type} data-my-turn={!!i.myTurn}>
                <td><b><bdi>{i.number}</bdi></b></td>
                <td>{i.person ?? '—'}</td>
                <td>{i.requestingUnit?.name ?? '—'}</td>
                <td>{i.stateLabel ?? i.state}</td>
                <td>{i.myTurn ? <a href="#accessInbox?tab=waiting">بانتظار قرارك ←</a> : i.currentStage ?? '—'}</td>
                <td>{i.updatedAt ? fullDate(i.updatedAt) : '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {!shown.length && <div className="empty">لا يوجد طلب يطابق البحث.</div>}
    </div>
  );
}
