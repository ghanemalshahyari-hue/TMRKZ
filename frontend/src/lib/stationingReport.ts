import type { RestationingListItem, StationingRecord } from '../api/types';

const DAY = 86_400_000;
export const SOON_DAYS = 30;

/** The figures and rows of «تقارير التمركز», from the register and the requests this person already reads. */
export function stationingReport(current: StationingRecord[], requests: RestationingListItem[], now = Date.now()) {
  const temporary = current.filter((c) => c.kind === 'TEMPORARY');
  const endsIn = (c: StationingRecord) => (c.plannedEnd ? Math.ceil((new Date(c.plannedEnd).getTime() - now) / DAY) : null);
  const soon = temporary.filter((c) => (endsIn(c) ?? Infinity) <= SOON_DAYS).sort((a, b) => a.plannedEnd!.localeCompare(b.plannedEnd!));
  const open = requests.filter((r) => ['UNDER_REVIEW', 'RETURNED_FOR_CHANGES', 'PAUSED_HIERARCHY_CHANGED', 'APPROVED_NOT_ACTIVATED', 'CANCELLATION_PENDING'].includes(r.state))
    .sort((a, b) => a.updatedAt.localeCompare(b.updatedAt));
  return {
    units: new Set(current.map((c) => c.orgId)).size,
    sites: new Set(current.map((c) => c.siteId)).size,
    permanent: new Set(current.filter((c) => c.kind === 'PERMANENT').map((c) => c.orgId)).size,
    temporary: new Set(temporary.map((c) => c.orgId)).size,
    soon, open, endsIn,
  };
}

/** A field a spreadsheet opens as text: quoted, and never read as a formula. */
const cell = (v: string) => '"' + (/^[=+\-@\t\r]/.test(v) ? "'" + v : v).replace(/"/g, '""') + '"';
/** For a spreadsheet: the byte-order mark makes it read the Arabic as it is. */
export const toCsv = (head: string[], rows: string[][]) => '\ufeff' + [head, ...rows].map((r) => r.map(cell).join(',')).join('\r\n');
