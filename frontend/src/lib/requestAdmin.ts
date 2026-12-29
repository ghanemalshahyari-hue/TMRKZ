import type { RequestFamily, RequestHealthRow, RequestStep } from '../api/types';

/** Words of «إدارة الطلبات» (ADR-143). */
export const FAMILY_NAME: Record<RequestFamily, string> = { STATIONING: 'طلب تمركز', FACILITY: 'طلب مرفق', ACCESS: 'طلب صلاحية' };

/** In the order they matter to an administrator. */
export const HEALTH_LABEL: Record<RequestHealthRow['health'], [string, string]> = {
  STUCK: ['عالق', 'red'],
  WARNING: ['متأخر', 'orange'],
  WAITING_REQUESTER: ['عند مقدم الطلب', ''],
  HEALTHY: ['يسير', 'green'],
};

/** The first names, and how many more: a step open to a whole unit may have many. */
export function peopleLine(people: string[], most = 4): string {
  const rest = people.length - most;
  return people.slice(0, most).join('، ') + (rest > 0 ? ` و${rest.toLocaleString('ar-AE')} غيرهم` : '');
}

/** The unit a step waits at, and where it was before it was directed there. */
export function waitingLine(s: Pick<RequestStep, 'unit' | 'home' | 'directed'>): string {
  if (s.directed) return (s.unit?.name ?? '—') + ' (وُجّه إليها' + (s.home ? ' من «' + s.home.name + '»' : '') + ')';
  return s.unit?.name ?? (s.home ? 'أقرب جهة تشمل «' + s.home.name + '»' : 'أي جهة يشمل نطاقها الطلب');
}
