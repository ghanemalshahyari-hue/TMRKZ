import { useState } from 'react';
import { api } from '../api/client';
import { useApp } from '../lib/app';

/**
 * «حذف الطلب نهائياً» on a request's page (owner, 30 Nov 2026; ADR-126): the system administrator deletes one request in any
 * state, after a reason and a second confirming click. What the request put in force stays; the deletion is audited.
 */
export function PurgeRequest({ kind, id, number, onDeleted }: { kind: 'restationing' | 'request'; id: string; number: string; onDeleted: () => void }) {
  const app = useApp();
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  if (!app.me.startFresh) return null;
  const go = async () => {
    setBusy(true);
    try {
      await (kind === 'restationing' ? api.purgeRestationing(id, reason.trim()) : api.purgeRequest(id, reason.trim()));
      app.toast('حُذف الطلب ' + number + ' نهائياً');
      app.bump();
      onDeleted();
    } catch (e) {
      app.toast((e as Error).message);
      setBusy(false);
    }
  };
  if (!open) {
    return (
      <button type="button" className="button danger" onClick={() => setOpen(true)} data-testid="purge-request">
        حذف الطلب نهائياً
      </button>
    );
  }
  return (
    <div className="rs-banner red" data-testid="purge-request-confirm" style={{ flex: '1 1 100%' }}>
      <b>حذف الطلب {number} نهائياً؟</b> يُحذف بمراحله وقراراته ومهامه ومرفقاته وإشعاراته، ولا يُستعاد. ما نفّذه يبقى (التمركز الساري ومناطق الانتشار
      والحجز)، ويُسجَّل الحذف في سجل التدقيق.
      <textarea className="rs-reason" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="سبب الحذف (5 أحرف على الأقل)" aria-label="سبب حذف الطلب"
        data-testid="purge-request-reason" style={{ display: 'block', width: '100%', marginTop: 6 }} />
      <div className="flex" style={{ gap: 8, marginTop: 6 }}>
        <button type="button" className="button danger" disabled={busy || reason.trim().length < 5} onClick={go} data-testid="purge-request-yes">تأكيد الحذف</button>
        <button type="button" className="button" disabled={busy} onClick={() => (setOpen(false), setReason(''))}>تراجع</button>
      </div>
    </div>
  );
}
