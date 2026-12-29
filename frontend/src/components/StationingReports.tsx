import { useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import type { RestationingListItem, StationingRecord } from '../api/types';
import { useApp } from '../lib/app';
import { fullDate, todayDubai } from '../lib/dates';
import { restriction } from '../lib/navigation';
import { PURPOSE_TITLE, isPurpose } from '../lib/requestPurpose';
import { SOON_DAYS, stationingReport, toCsv } from '../lib/stationingReport';
import { Heading, Icon, Stat, download } from './ui';
import { StatePill } from './workspace/StatePill';

const KIND = { PERMANENT: 'دائم', TEMPORARY: 'مؤقت' } as const;

/** «تقارير التمركز» (owner, 28 Dec 2026; ADR-141): for whoever has no facility to book, where an empty booking grid used to stand. */
export function StationingReports() {
  const app = useApp();
  const [current, setCurrent] = useState<StationingRecord[] | null>(null);
  const [requests, setRequests] = useState<RestationingListItem[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [q, setQ] = useState('');
  const [kind, setKind] = useState<'' | 'PERMANENT' | 'TEMPORARY'>('');
  const readsRequests = !restriction('restationing', app.can, app.summaryOnly);
  useEffect(() => {
    api.stationingCurrent().then(setCurrent).catch((e: Error) => (setCurrent([]), setError(e.message)));
    if (readsRequests) api.restationingRequests().then(setRequests).catch(() => setRequests([]));
  }, [app.revision, readsRequests]);
  const report = useMemo(() => stationingReport(current ?? [], requests), [current, requests]);
  const has = q.trim();
  const rows = (current ?? []).filter((c) => (!kind || c.kind === kind) && (!has || c.orgName.includes(has) || c.siteName.includes(has)))
    .sort((a, b) => a.siteName.localeCompare(b.siteName, 'ar') || a.orgName.localeCompare(b.orgName, 'ar'));
  const save = () => download('stationing-' + todayDubai() + '.csv', toCsv(['الوحدة', 'الموقع', 'نوع التمركز', 'منذ', 'النهاية المخططة'],
    rows.map((c) => [c.orgName, c.siteName, KIND[c.kind], fullDate(c.validFrom), c.plannedEnd ? fullDate(c.plannedEnd) : ''])), 'text/csv;charset=utf-8');
  return (
    <div data-testid="stationing-reports" className="srep">
      <Heading title="تقارير التمركز" description="من أين تتمركز وحداتك اليوم، وما ينتهي قريباً، والطلبات الجارية."
        actions={<span className="flex" style={{ gap: 8 }}>
          <button type="button" className="button" disabled={!rows.length} onClick={save} data-testid="srep-export"><Icon name="download" /> تصدير الجدول</button>
          <button type="button" className="button" onClick={() => window.print()}>طباعة</button>
        </span>} />
      {error && <div className="note red" role="alert">{error}</div>}
      <div className="stats">
        <Stat value={current ? report.units : '…'} label="وحدات متمركزة" icon="units" />
        <Stat value={current ? report.sites : '…'} label="مواقع مشغولة" icon="pin" />
        <Stat value={current ? report.temporary : '…'} label="تمركز مؤقت" icon="clock" />
        <Stat value={current ? report.soon.length : '…'} label={`تنتهي خلال ${SOON_DAYS} يوماً`} icon="bell" />
      </div>
      <section className="card padding">
        <div className="srep-head">
          <h3>التمركز الحالي</h3>
          <input type="search" value={q} placeholder="الوحدة أو الموقع" aria-label="بحث في التمركز" onChange={(e) => setQ(e.target.value)} />
          <select value={kind} aria-label="نوع التمركز" onChange={(e) => setKind(e.target.value as typeof kind)}>
            <option value="">كل الأنواع</option><option value="PERMANENT">دائم</option><option value="TEMPORARY">مؤقت</option>
          </select>
        </div>
        {current && !rows.length ? <div className="empty">{current.length ? 'لا نتيجة لهذا البحث.' : 'لا يوجد تمركز مسجل ضمن نطاقك.'}</div> : (
          <div className="table-scroll"><table className="table" data-testid="srep-current">
            <thead><tr><th>الوحدة</th><th>الموقع</th><th>النوع</th><th>منذ</th><th>النهاية المخططة</th></tr></thead>
            <tbody>{rows.map((c) => (
              <tr key={c.id}><td><b>{c.orgName}</b></td><td><bdi>{c.siteName}</bdi></td><td>{KIND[c.kind]}</td><td>{fullDate(c.validFrom)}</td><td>{c.plannedEnd ? fullDate(c.plannedEnd) : '—'}</td></tr>
            ))}</tbody>
          </table></div>
        )}
      </section>
      <div className="srep-two">
        <section className="card padding">
          <h3>تمركز مؤقت ينتهي قريباً</h3>
          {!report.soon.length ? <p className="muted">لا شيء ينتهي خلال {SOON_DAYS} يوماً.</p> : (
            <ul className="srep-list">{report.soon.map((c) => {
              const d = report.endsIn(c)!;
              return <li key={c.id}><b>{c.orgName}</b><span className={'pill ' + (d <= 7 ? 'orange' : '')}>{d < 0 ? 'تجاوز نهايته' : d === 0 ? 'ينتهي اليوم' : `بعد ${d} يوماً`}</span><small><bdi>{c.siteName}</bdi> · {fullDate(c.plannedEnd!)}</small></li>;
            })}</ul>
          )}
        </section>
        {readsRequests && (
          <section className="card padding">
            <h3>الطلبات الجارية، الأقدم أولاً</h3>
            {!report.open.length ? <p className="muted">لا توجد طلبات جارية.</p> : (
              <ul className="srep-list">{report.open.slice(0, 12).map((r) => (
                <li key={r.id}><a href={'#restationing/' + r.id}><bdi>{r.number}</bdi></a><StatePill state={r.state} /><small>{isPurpose(r.purpose) ? PURPOSE_TITLE[r.purpose] : 'طلب'} · {r.requestingUnit.name} · آخر تحديث {fullDate(r.updatedAt)}</small></li>
              ))}</ul>
            )}
            {report.open.length > 12 && <a href="#restationing?filter=all">كل الطلبات الجارية ({report.open.length}) ←</a>}
          </section>
        )}
      </div>
    </div>
  );
}
