import { useEffect, useMemo, useState } from 'react';
import { api } from '../api/client';
import type { MapFeature, RequestBoundaries, RequestDetail, RequestListItem } from '../api/types';
import { DecisionDialog, type DecisionTarget } from '../components/DecisionDialog';
import { StaticMap } from '../components/map/StaticMap';
import { RequestDocument } from '../components/RequestDocument';
import { Heading, StatusPill } from '../components/ui';
import { useApp } from '../lib/app';
import { localDay } from '../lib/dates';

/** The desk of the facility and booking requests; {@code embedded} under «الاعتمادات», which has the page's title. */
export function ReviewPage({ embedded = false }: { embedded?: boolean }) {
  const app = useApp();
  const { selectedRequestId, setSelectedRequestId, revision } = app;
  const [list, setList] = useState<RequestListItem[] | null>(null);
  const [loaded, setDetail] = useState<RequestDetail | null>(null);
  const [features, setFeatures] = useState<MapFeature[]>([]);
  const [pinned, setPinned] = useState<RequestBoundaries | null>(null);
  const [decision, setDecision] = useState<DecisionTarget | null>(null);
  const [error, setError] = useState<string | null>(null);
  // the inbox follows the server: reloaded every 30 s while the tab is in front, when the window regains focus and when
  // an item is opened, so a reviewer never acts on a state another person has already changed (the server refuses stale
  // decisions anyway). A tab in the background asks nothing: each reload is the list, the request and its map.
  const [tick, setTick] = useState(0);
  // the requests with a review of this person open: they stand first and say so, as the count on the bar does
  const [waiting, setWaiting] = useState<string[]>([]);
  useEffect(() => {
    const bump = () => setTick((t) => t + 1);
    const timer = window.setInterval(() => document.visibilityState === 'visible' && bump(), 30_000);
    window.addEventListener('focus', bump);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', bump);
    };
  }, []);

  useEffect(() => {
    Promise.all([api.requests({ excludeDrafts: true, size: 200 }), app.can('REVIEW') ? api.tasks().catch(() => []) : []])
      .then(([p, tasks]) => {
        const mine = [...new Set(tasks.map((t) => t.requestId))];
        setWaiting(mine);
        setList([...p.items.filter((x) => mine.includes(x.id)), ...p.items.filter((x) => !mine.includes(x.id))]);
      })
      .catch((e: Error) => setError(e.message));
  }, [revision, tick]); // eslint-disable-line react-hooks/exhaustive-deps

  const current = useMemo(() => list?.find((x) => x.id === selectedRequestId) ?? list?.[0], [list, selectedRequestId]);

  // only the request chosen in the list: the one read before it must never stand here with its decision buttons
  const detail = loaded && loaded.id === current?.id ? loaded : null;

  useEffect(() => {
    if (!current) {
      setDetail(null);
      return;
    }
    let live = true;
    api
      .request(current.id)
      .then((d) => live && setDetail(d))
      .catch((e: Error) => live && setError(e.message));
    return () => {
      live = false;
    };
  }, [current?.id, revision, tick]); // eslint-disable-line react-hooks/exhaustive-deps

  // the request's sites for its period, drawn with the boundary versions recorded in the revision under review
  useEffect(() => {
    if (!detail) return;
    let live = true;
    const siteIds = [...new Set(detail.resources.map((x) => x.siteId))];
    Promise.all([
      api.mapFeatures({ siteIds: siteIds.join(','), from: detail.period.start, to: detail.period.end, open: detail.period.end === null }).catch(() => null),
      api.requestBoundaries(detail.id).catch(() => null),
    ]).then(([d, b]) => {
      if (!live) return;
      setPinned(b);
      const byId = new Map((b?.boundaries ?? []).map((x) => [x.siteId, x]));
      setFeatures(
        (d?.features ?? []).map((f) => {
          const p = byId.get(f.siteId);
          if (!p || !b?.pinned) return f;
          const registered = p.type === 'Polygon' || p.type === 'MultiPolygon';
          return {
            ...f,
            boundary: registered && p.geojson && p.version != null ? { version: p.version, type: p.type as 'Polygon', geojson: p.geojson, simplified: false } : null,
            boundaryStatus: registered ? 'REGISTERED' : 'NOT_REGISTERED',
          };
        }),
      );
    });
    return () => {
      live = false;
    };
  }, [detail]);
  const changed = (pinned?.boundaries ?? []).filter((b) => b.version != null && b.currentVersion != null && b.currentVersion !== b.version);

  return (
    <>
      <Heading
        title={embedded ? 'طلبات المرافق والحجوزات' : 'مكتب المراجعة'}
        description="البيانات، ومهام المراجعة، وسجل القرار، في مساحة واحدة."
        actions={embedded ? undefined : <span className={'pill' + (waiting.length ? ' orange' : '')} data-testid="facility-waiting">{waiting.length ? waiting.length + ' بانتظار قرارك' : 'لا شيء بانتظارك'}</span>}
      />
      {error && <div className="note red" style={{ marginBottom: 15 }}>{error}</div>}
      <div className="review-layout">
        <aside className="card inbox">
          <h3>الطلبات الواردة</h3>
          <div className="inbox-items">
            {list === null && <div className="empty">جارٍ التحميل…</div>}
            {list?.map((x) => (
              <button
                key={x.id}
                className={'inbox-item ' + (current?.id === x.id ? 'active' : '')}
                onClick={() => {
                  setSelectedRequestId(x.id);
                  setTick((t) => t + 1);
                  app.setMapDate(localDay(x.period.start));
                }}
              >
                <span className="latin">{x.number}</span>
                <b>{x.type.name}</b>
                <small>{x.ownerOrg?.name ?? 'جهة مقيدة'}</small>
                <div style={{ marginTop: 10 }}>
                  {waiting.includes(x.id) ? <span className="pill orange">بانتظار قرارك</span> : <StatusPill status={x.status} />}
                </div>
              </button>
            ))}
          </div>
          <p className="micro muted" style={{ marginTop: 12 }}>
            تظهر أزرار القرار في الطلبات التي تنتظر قرار جهتك فقط.
          </p>
        </aside>
        <div className="stack">
          {detail ? (
            <>
              <article className="card request-document">
                <RequestDocument
                  request={detail}
                  onDecision={(task, d) => setDecision({ request: detail, task, decision: d })}
                  onChanged={(r) => r && setDetail(r)}
                />
              </article>
              <StaticMap
                className="document-map"
                features={features}
                selectedSiteId={detail.resources[0]?.siteId ?? null}
                onSelect={(id) => app.toast((features.find((f) => f.siteId === id)?.name ?? '') + ' · مرفق وارد في الطلب')}
                label="مواقع الطلب بحدودها المسجلة في المراجعة"
                caption={pinned ? (pinned.pinned ? 'الحدود كما في المراجعة ' + pinned.revision : 'الحدود الحالية — تُثبَّت عند الإرسال') : undefined}
              />
              {pinned && (
                <section className="card padding pinned-boundaries" aria-label="نسخ الحدود في الطلب">
                  <h3>نسخ الحدود {pinned.pinned ? 'المسجلة في المراجعة ' + pinned.revision : 'الحالية (مسودة)'}</h3>
                  <ul>
                    {pinned.boundaries.map((b) => (
                      <li key={b.siteId}>
                        <b>{b.siteName}</b> —{' '}
                        {b.type === 'Polygon' || b.type === 'MultiPolygon' ? 'الإصدار ' + b.version : 'حدود غير مسجلة وقت الإرسال'}
                        {b.currentVersion != null && b.version != null && b.currentVersion !== b.version && (
                          <span className="pill orange">عُدّلت حدود السجل لاحقاً (الإصدار الحالي {b.currentVersion}) — الطلب يبقى على نسخته</span>
                        )}
                      </li>
                    ))}
                  </ul>
                  {!pinned.recorded && <p className="micro muted">هذه المراجعة سابقة لتسجيل نسخ الحدود.</p>}
                  {changed.length > 0 && <p className="micro muted">المستند والقرار يعتمدان النسخة المسجلة في المراجعة، لا الإصدار الأحدث.</p>}
                </section>
              )}
            </>
          ) : (
            <section className="card empty">{list === null || current ? 'جارٍ التحميل…' : 'لا توجد طلبات ضمن النطاق'}</section>
          )}
        </div>
      </div>
      <DecisionDialog
        target={decision}
        onClose={() => setDecision(null)}
        onDone={(r) => {
          setDecision(null);
          setDetail(r);
        }}
      />
    </>
  );
}
