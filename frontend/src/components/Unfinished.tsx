import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { RestationingListItem } from '../api/types';
import { recovered } from '../lib/autosave';
import { fullTime } from '../lib/dates';

/** «لديك طلب لم يكتمل» above a new request: go on with the last draft of this kind, or start another and it stays a draft (ADR-141). */
export function Unfinished({ purpose, onOpen }: { purpose: string; onOpen: (id: string) => void }) {
  const [mine, setMine] = useState<RestationingListItem[]>([]);
  useEffect(() => {
    recovered()
      .then(() => api.restationingRequests('DRAFT'))
      .then((l) => setMine(l.filter((r) => r.mine && r.purpose === purpose).sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))))
      .catch(() => setMine([]));
  }, [purpose]);
  if (!mine.length) return null;
  return (
    <div className="unfinished" data-testid="unfinished">
      <p><b>لديك طلب لم يكتمل</b> — {mine[0].requestingUnit.name} · آخر حفظ {fullTime(mine[0].updatedAt)}</p>
      <button type="button" className="button compact" onClick={() => onOpen(mine[0].id)} data-testid="unfinished-open">أكمل من حيث توقفت</button>
      <small>أو ابدأ طلباً جديداً من هنا، ويبقى السابق في «متابعة الطلبات»{mine.length > 1 ? ` مع ${mine.length - 1 === 1 ? 'مسودة أخرى' : mine.length - 1 + ' غيره'}` : ''}.</small>
    </div>
  );
}
