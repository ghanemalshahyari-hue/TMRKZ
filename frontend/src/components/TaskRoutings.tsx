import { useCallback, useEffect, useState } from 'react';
import { api } from '../api/client';
import type { TaskRouting } from '../api/types';
import { useApp } from '../lib/app';
import { fullTime } from '../lib/dates';

const REASON: Record<string, string> = {
  SEPARATION_OF_DUTIES: 'لا يحمل الصفة أحد مستقل عن مقدم الطلب ومن وافق قبله',
  NO_HOLDER: 'لا يحمل الصفة أحد',
  HR_SYNC: 'تغير الانتماء الوظيفي بعد مزامنة الموارد البشرية',
  GRANT_ENDED: 'انتهت منحة من كان يتولاها',
  DIRECTORY_UNIT_CHANGED: 'انتقل من كان يتولاها إلى وحدة أخرى',
};

/**
 * Steps of facility and permission requests nobody can take now (ADR-027, ADR-143). A step belongs to its unit, never to a person:
 * granting the role there is all it takes, and the system administrator may direct it to another unit from «إدارة الطلبات». A
 * request the manager made never appears here.
 */
export function TaskRoutings() {
  const app = useApp();
  const [items, setItems] = useState<TaskRouting[]>([]);
  const load = useCallback(() => {
    api.taskRoutings().then(setItems).catch(() => setItems([]));
  }, []);
  useEffect(load, [load, app.revision]);

  return (
    <section className="card padding" style={{ gridColumn: '1 / -1' }} data-testid="task-routings">
      <div className="flex spread">
        <h3>خطوات بلا معتمد</h3>
        <span className="pill">{items.length}</span>
      </div>
      <p className="micro muted" style={{ margin: '8px 0 12px' }}>
        الطلب يبقى عند الجهة ولا يُسند إلى شخص. امنح الصفة لمن يتولاها في الجهة من «المنح والنطاقات» فيصل إليه الطلب مباشرة
        {app.can('CONFIGURE') ? '، أو وجّه الطلب إلى جهة أخرى من «إدارة الطلبات».' : '، أو يوجّه مدير النظام الطلب إلى جهة أخرى.'}
      </p>
      {app.can('CONFIGURE') && <p><a className="button compact" href="#requestHealth">فتح إدارة الطلبات</a></p>}
      {!items.length && <p className="micro muted">لا توجد خطوات بلا معتمد.</p>}
      {items.map((i) => (
        <div key={i.id} className="key-value">
          <span>
            <b className="latin">{i.requestNumber}</b> · {i.taskName}
            <br />
            <small className="muted">{REASON[i.reason] ?? 'لا يوجد من يتولاها'} · {i.organization ?? ''} · {fullTime(i.createdAt)}</small>
          </span>
        </div>
      ))}
    </section>
  );
}
