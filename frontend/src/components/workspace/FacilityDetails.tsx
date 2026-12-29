import { useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import type { MapFeature, RequestDetail, RestationingRequest } from '../../api/types';
import { hasEnd, fullDate, fullTime } from '../../lib/dates';
import { ACTION_LABEL, type BoardItem } from '../../lib/requestsBoard';
import { StatusPill } from '../ui';
import { No } from './RequestsRail';

/** A facility or booking request as the map of «متابعة الطلبات» shows it: where its facilities are, nothing to edit. */
export function useFacility(id: string | null, revision: number) {
  const [detail, setDetail] = useState<RequestDetail | null>(null);
  const [sites, setSites] = useState<MapFeature[]>([]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    setDetail(null);
    setSites([]);
    setError(null);
    if (!id) return;
    let live = true;
    api.request(id).then((d) => {
      if (!live) return;
      setDetail(d);
      const siteIds = [...new Set(d.resources.map((x) => x.siteId))];
      if (!siteIds.length) return;
      return api.mapFeatures({ siteIds: siteIds.join(','), from: d.period.start, to: d.period.end, open: d.period.end === null })
        .then((m) => live && setSites(m.features), () => undefined);
    }).catch((e: Error) => live && setError(e.message));
    return () => {
      live = false;
    };
  }, [id, revision]);
  const onMap = useMemo(() => ({
    id: id ?? '-', number: detail?.number ?? '', state: 'ACTIVATED_PERMANENT', purpose: 'SITE_REGISTRATION',
    requestingUnit: { id: '', name: '' }, requester: { id: '', name: '' }, units: [],
    currentSites: sites.map((s) => ({ unit: '', site: { id: s.siteId, name: s.name },
      geometry: s.boundary?.geojson ?? (s.lat != null && s.lng != null ? { type: 'Point', coordinates: [s.lng, s.lat] } : null) })),
    content: { kind: 'PERMANENT', scope: [], reason: '', primary: null, alternative: null, site: null },
    policyVersion: null, routeNo: 0, route: [], previousRoutes: [], revisions: [], returned: null, paused: null, finalApprover: null,
    can: { edit: false, submit: false, decide: false, activate: false },
  }) as unknown as RestationingRequest, [id, detail, sites]);
  return { detail, sites, error, onMap };
}

export function FacilityDetails({ item, detail, error, onAct, onResend }: { item: BoardItem; detail: RequestDetail | null; error: string | null; onAct: () => void; onResend: () => void }) {
  const when = item.facility?.period;
  return (
    <aside className="tz-context" aria-label="تفاصيل الطلب">
      <div className="tz-context-body rb-panel" data-testid="facility-details">
        <section className="tz-card">
          <h3 className="rb-h"><No n={1} /> تفاصيل الطلب</h3>
          {detail?.subject && <p className="tz-reason">{detail.subject}</p>}
          {error && <p className="rs-error">{error}</p>}
          {detail?.lastNote && (detail.status === 'REJECTED' || detail.status === 'RETURNED') && (
            <div className={'rs-banner ' + (detail.status === 'REJECTED' ? 'red' : 'orange')} data-testid="facility-reason">
              <b>{detail.status === 'REJECTED' ? 'رُفض الطلب' : 'أُعيد للتعديل'}</b><div>السبب: {detail.lastNote}</div>
            </div>
          )}
          <dl className="rs-facts">
            <div><dt>النوع</dt><dd>{item.typeLabel}</dd></div>
            <div><dt>الجهة</dt><dd>{item.unit.name}</dd></div>
            <div><dt>المرافق</dt><dd>{item.facility?.resources.map((x) => x.name).join('، ') || '—'}</dd></div>
            <div><dt>{hasEnd(item.facility?.type.kind) ? 'الفترة' : 'تاريخ النفاذ'}</dt><dd>{!when ? '—' : hasEnd(item.facility?.type.kind) ? `${fullDate(when.start)} ← ${fullDate(when.end)}` : fullDate(when.start)}</dd></div>
            <div><dt>الحالة</dt><dd>{item.facility && <StatusPill status={item.facility.status} />}</dd></div>
            <div><dt>آخر تحديث</dt><dd>{fullTime(item.updatedAt)}</dd></div>
          </dl>
        </section>
        <section className="tz-card rs-actions">
          <h3 className="rb-h"><No n={2} /> المطلوب منك</h3>
          {item.tab !== 'needs' && item.action === 'open' && <p className="tz-muted">لا يوجد عمل مطلوب منك في هذا الطلب.</p>}
          <button type="button" className={'button' + (item.action === 'open' ? '' : ' primary')} onClick={onAct}>{item.action === 'open' ? 'عرض الطلب كاملاً' : ACTION_LABEL[item.action]}</button>
          {item.resend && <button type="button" className="button primary" onClick={onResend} data-testid="resend-request">تعديل وإعادة الإرسال</button>}
        </section>
      </div>
    </aside>
  );
}
