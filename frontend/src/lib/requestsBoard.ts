import { ranked } from './people';
import type { RequestBoardChoices, RequestBoardRow, RequestListItem, RestationingListItem, RestationingState } from '../api/types';
import { RS_STATE } from '../components/workspace/StatePill';
import { STATUS } from './labels';
import { PURPOSE_TITLE, isPurpose } from './requestPurpose';

/**
 * «متابعة الطلبات» as «تنقل»'s list (owner, 31 Dec 2026; ADR-172): one table of the requests — the stationing ones and the facility
 * and booking ones — what waits for this person first, then the newest; the search applies only when «بحث» is pressed. The server
 * finds, counts and orders, a page at a time (ADR-173); this file says how a row reads.
 * Nothing here decides anything: whose turn it is and what may be done come from the server.
 */
export type BoardTab = 'needs' | 'running' | 'done' | 'draft';

/** The one button of a row: what this person does with this request. */
export type RowAction = 'edit' | 'decide' | 'open';
export const ACTION_LABEL: Record<RowAction, string> = { edit: 'عدّل الطلب', decide: 'اتخذ القرار', open: 'فتح' };

export const FACILITY = 'FACILITY';
export const TYPE_OPTIONS: { key: string; label: string }[] = [
  { key: 'RESTATIONING', label: 'إعادة التمركز' },
  { key: 'DEPLOYMENT_AREAS', label: 'مناطق الانتشار' },
  { key: 'SITE_REGISTRATION', label: 'اعتماد المواقع' },
  { key: 'INITIAL_STATIONING', label: 'التمركز المبدئي' },
  { key: FACILITY, label: 'المرافق والحجوزات' },
];

export type BoardItem = {
  key: string;
  id: string;
  source: 'stationing' | 'facility';
  number: string;
  type: string;
  typeLabel: string;
  unit: { id: string | null; name: string; code?: string };
  requester: string | null;
  mine: boolean;
  state: { label: string; tone: string };
  tab: BoardTab;
  action: RowAction;
  /** Who has it now, in words that follow «الآن»; null when nobody does. */
  waiting: string | null;
  since: string;
  updatedAt: string;
  stage: { no: number; count: number } | null;
  mainUnit: string;
  from: string[];
  to: string | null;
  createdAt: string;
  /** The way this person may cancel it now, at once (ADR-172); null when they may not. */
  cancel: 'request' | 'start' | null;
  approved: boolean;
  cancelled: boolean;
  rejected: { by: string | null; stage: string | null; reason: string | null } | null;
  /** Areas refused while the rest was activated: «منطقة الانتشار الفرعية: السبب». */
  refusedParts: string[];
  exceeds: boolean;
  fyi: boolean;
  returned: boolean;
  stageKind: string | null;
  resend: boolean;
  facility?: RequestListItem;
};

/** Arabic folded as «تنقل» folds it: one form of alef, ya and ta marbuta, no diacritics or tatweel, Latin digits, single spaces. */
export function fold(s: string | null | undefined): string {
  return String(s ?? '')
    .replace(/[أإآٱ]/g, 'ا')
    .replace(/ى/g, 'ي')
    .replace(/ة/g, 'ه')
    .replace(/[\u064B-\u0652\u0670\u0640]/g, '')
    .replace(/[٠-٩]/g, (d) => String(d.charCodeAt(0) - 0x660))
    .replace(/\s+/g, ' ')
    .trim()
    .toLowerCase();
}

const DONE: RestationingState[] = ['REJECTED', 'CANCELLED_BEFORE_ACTIVATION', 'ACTIVATED_PERMANENT', 'TEMPORARY_RETURNED', 'TEMPORARY_CANCELLED_BEFORE_START',
  'TEMPORARY_WINDOW_EXPIRED_WITHOUT_START', 'EXTENSION_ACTIVATED', 'LAPSED_NOT_ACTIVATED'];

const KIND: Record<RestationingListItem['kind'], string> = { PERMANENT: 'دائم', TEMPORARY: 'مؤقت', EXTENSION: 'تمديد' };

const APPROVED: RestationingState[] = ['APPROVED_NOT_ACTIVATED', 'ACTIVATED_PERMANENT', 'TEMPORARY_SCHEDULED', 'ACTIVE_TEMPORARY', 'TEMPORARY_RETURNED', 'EXTENSION_ACTIVATED'];
const CANCELLED: RestationingState[] = ['CANCELLED_BEFORE_ACTIVATION', 'TEMPORARY_CANCELLED_BEFORE_START'];

export function fromStationing(r: RestationingListItem): BoardItem {
  const purpose = isPurpose(r.purpose) ? r.purpose : 'RESTATIONING';
  const paused = r.state === 'PAUSED_HIERARCHY_CHANGED' && r.mine;
  const needs = !!r.myTurn || paused;
  const correcting = r.state === 'RETURNED_FOR_CHANGES' || r.state === 'PAUSED_HIERARCHY_CHANGED';
  const [label, tone] = RS_STATE[r.state] ?? [r.state, ''];
  const typeLabel = purpose === 'RESTATIONING' ? `${PURPOSE_TITLE.RESTATIONING} (${KIND[r.kind] ?? 'دائم'})` : PURPOSE_TITLE[purpose];
  const at = r.waitingAt?.length ? r.waitingAt.join('، ') : r.currentStageUnit ?? null;
  const waiting = r.state === 'RETURNED_FOR_CHANGES' ? (r.mine ? 'عندك للتعديل' : 'عند مقدم الطلب للتعديل')
    : r.state === 'PAUSED_HIERARCHY_CHANGED' ? (r.mine ? 'عندك لتأكيد المسار بعد تغيّر الهيكل' : 'عند مقدم الطلب لتأكيد المسار بعد تغيّر الهيكل')
    : r.pendingAction ? 'عندك لقرار الإلغاء أو العودة المبكرة'
    : r.state === 'CANCELLATION_PENDING' || r.state === 'START_HELD_PENDING_CANCELLATION' ? 'عند المعتمد النهائي لقرار الإلغاء'
    : r.currentStage ? (r.myTurn ? 'عندك: ' : 'عند: ') + r.currentStage + (at ? ' — ' + at : '') : null;
  return {
    key: 's:' + r.id, id: r.id, source: 'stationing', number: r.number, type: purpose, typeLabel,
    unit: { id: r.requestingUnit.id ?? null, name: r.requestingUnit.name, code: r.requestingUnit.code },
    requester: ranked(r.requester), mine: r.mine, state: { label, tone },
    tab: r.state === 'DRAFT' ? 'draft' : needs ? 'needs' : DONE.includes(r.state) ? 'done' : 'running',
    action: r.state === 'DRAFT' && r.mine ? 'edit' : needs && !paused ? (correcting ? 'edit' : 'decide') : 'open',
    mainUnit: r.mainUnit ?? '', from: r.from ?? [], createdAt: r.createdAt ?? r.updatedAt,
    to: r.to ?? (purpose === 'DEPLOYMENT_AREAS' ? 'مناطق الانتشار' : purpose === 'RESTATIONING' ? 'موقع مرسوم على الخريطة' : null),
    cancel: !r.cancellable ? null : r.state === 'TEMPORARY_SCHEDULED' || r.state === 'START_HELD_PENDING_CANCELLATION' ? 'start' : 'request',
    approved: APPROVED.includes(r.state), cancelled: CANCELLED.includes(r.state),
    waiting, since: r.since ?? r.updatedAt, updatedAt: r.updatedAt,
    stage: r.stageNo && r.stageCount ? { no: r.stageNo, count: r.stageCount } : null,
    rejected: r.state === 'REJECTED' ? { by: r.rejected?.by ?? null, stage: r.rejected?.stage ?? null, reason: r.rejected?.reason ?? null } : null,
    refusedParts: (r.partsRefused ?? []).map((p) => p.label + (p.reason ? ': ' + p.reason : '')),
    exceeds: !!r.exceedsPolicy, fyi: !!r.fyi, returned: r.state === 'RETURNED_FOR_CHANGES',
    stageKind: r.state === 'UNDER_REVIEW' ? r.currentStageKind ?? null : null,
    resend: !!r.resend,
  };
}

/** A facility or booking request. {@code toDecide}: the requests with a task open for this person. */
export function fromFacility(r: RequestListItem, toDecide: ReadonlySet<string>, may: { edit: boolean; create: boolean }): BoardItem {
  const [label, tone] = STATUS[r.status] ?? ['ملغى', ''];
  const mustDecide = toDecide.has(r.id);
  const mustCorrect = r.status === 'RETURNED' && r.createdByMe && may.edit;
  const draft = r.status === 'DRAFT';
  const unit = r.view === 'SUMMARY' || !r.ownerOrg ? 'جهة مقيدة' : r.ownerOrg.name;
  const waiting = r.status === 'SUBMITTED' ? (mustDecide ? 'عندك للقرار' : 'عند المراجعين المختصين')
    : r.status === 'RETURNED' ? (r.createdByMe ? 'عندك للتعديل' : 'عند مقدم الطلب للتعديل')
    : r.status === 'APPROVED' ? 'بانتظار الإنجاز الإداري' : null;
  return {
    key: 'f:' + r.id, id: r.id, source: 'facility', number: r.number, type: FACILITY, typeLabel: r.type.name,
    unit: { id: r.ownerOrg?.id ?? null, name: unit, code: r.ownerOrg?.code },
    requester: null, mine: r.createdByMe, state: { label, tone },
    tab: draft ? 'draft' : mustDecide || mustCorrect ? 'needs' : r.status === 'REJECTED' || r.status === 'CLOSED' ? 'done' : 'running',
    action: mustDecide ? 'decide' : mustCorrect || (draft && r.createdByMe && (may.create || may.edit)) ? 'edit' : 'open',
    mainUnit: '', from: [], to: r.resources.map((x) => x.name).join('، ') || null, createdAt: r.updatedAt, cancel: null, approved: r.status === 'APPROVED' || r.status === 'CLOSED', cancelled: (r.status as string) === 'CANCELLED',
    waiting, since: r.updatedAt, updatedAt: r.updatedAt, stage: null,
    rejected: r.status === 'REJECTED' ? { by: null, stage: null, reason: null } : null,
    refusedParts: [], exceeds: false, fyi: false, returned: r.status === 'RETURNED', stageKind: null, resend: r.status === 'REJECTED' && r.createdByMe && may.create,
    facility: r,
  };
}

/** A row of the server's page. */
export const fromRow = (r: RequestBoardRow, may: { edit: boolean; create: boolean }): BoardItem =>
  r.source === 'stationing' ? fromStationing(r.request) : fromFacility(r.request, new Set(r.toDecide ? [r.request.id] : []), may);

/** `year`, `unitNo`, `seq`: the boxes of the number — TMRKZ–year–unit number–serial — any of them alone. */
export type Search = { q: string; year: string; unitNo: string; seq: string; type: string; from: string; to: string; units: string[]; sub: boolean; state: string };
export const NO_SEARCH: Search = { q: '', year: '', unitNo: '', seq: '', type: '', state: '', from: '', to: '', units: [], sub: true };
const BOXES = ['year', 'unitNo', 'seq'] as const;
export const searching = (s: Search) => !!(fold(s.q) || BOXES.some((b) => s[b].trim()) || s.type || s.state || s.from || s.to || s.units.length);
/** Whether what is typed or chosen differs from what the list shows now: the bar then says that «بحث» applies it. */
export const pendingSearch = (form: Search, applied: Search) =>
  fold(form.q) !== fold(applied.q) || BOXES.some((b) => fold(form[b]) !== fold(applied[b])) || form.type !== applied.type || form.state !== applied.state || form.from !== applied.from || form.to !== applied.to
  || form.units.length !== applied.units.length || form.units.some((u) => !applied.units.includes(u))
  || (form.units.length > 0 && form.sub !== applied.sub);

export type Units = readonly { id: string; name: string; code?: string; parentId: string | null }[];

const STATES: { source: 's' | 'f'; state: string; label: string }[] = [
  ...Object.entries(RS_STATE).map(([state, [label]]) => ({ source: 's' as const, state, label })),
  ...Object.entries(STATUS).map(([state, [label]]) => ({ source: 'f' as const, state, label })),
];
/** The words of the states there are requests in, each once. */
export const stateWords = (there: RequestBoardChoices['states']) =>
  [...new Set(there.map((t) => STATES.find((s) => s.source === t.source && s.state === t.state)?.label).filter((x): x is string => !!x))].sort((a, b) => a.localeCompare(b, 'ar'));

/** The search as the server is asked for it. */
export const ask = (s: Search, whose: Whose) => ({
  mine: whose === 'mine', q: s.q.trim(), year: s.year.trim(), unitNo: s.unitNo.trim(), seq: s.seq.trim(), type: s.type,
  states: s.state ? STATES.filter((x) => x.label === s.state).map((x) => x.source + ':' + x.state).join(',') : undefined,
  units: s.units.join(',') || undefined, sub: s.units.length ? s.sub : undefined, from: s.from, to: s.to,
});

/** Quick ranges as in «تنقل»: today, this week (Monday to Sunday), this month. */
export function quickRange(kind: 'today' | 'week' | 'month', today: string): [string, string] {
  if (kind === 'today') return [today, today];
  const d = new Date(today + 'T00:00:00Z');
  const iso = (x: Date) => x.toISOString().slice(0, 10);
  const y = d.getUTCFullYear();
  const m = d.getUTCMonth();
  if (kind === 'month') return [iso(new Date(Date.UTC(y, m, 1))), iso(new Date(Date.UTC(y, m + 1, 0)))];
  const monday = new Date(Date.UTC(y, m, d.getUTCDate() - ((d.getUTCDay() + 6) % 7)));
  return [iso(monday), iso(new Date(monday.getTime() + 6 * 86_400_000))];
}

/**
 * Only the units that have requests, running or finished (owner: «فقط اللتي لديها طلبات قائمه ومنتهيه»), under their ancestors so
 * they still read as a hierarchy; `count` is a unit's own requests, 0 for an ancestor shown for its place alone.
 */
export function unitsWithRequests(counts: RequestBoardChoices['units'], units: Units): { id: string; name: string; parentId: string | null; count: number }[] {
  const byId = new Map(units.map((u) => [u.id, u]));
  const out = new Map<string, { id: string; name: string; parentId: string | null; count: number }>();
  const add = (id: string, name: string, parentId: string | null) => {
    let u = out.get(id);
    if (!u) out.set(id, (u = { id, name, parentId, count: 0 }));
    return u;
  };
  for (const c of counts) {
    const u = byId.get(c.id);
    if (!u) continue;
    add(u.id, u.name, u.parentId).count += c.count;
    for (let p = u.parentId; p && !out.has(p) && byId.has(p); p = byId.get(p)!.parentId) add(p, byId.get(p)!.name, byId.get(p)!.parentId);
  }
  return [...out.values()];
}

/** «كل الطلبات» or «طلباتي»; the chips over the table, each one a press away. */
export type Whose = 'all' | 'mine';
export type Chip = 'all' | 'needs' | 'running' | 'approved' | 'rejected';
export const CHIPS: { key: Chip; label: string }[] = [
  { key: 'all', label: 'الإجمالي' },
  { key: 'needs', label: 'بانتظار إجرائك' },
  { key: 'running', label: 'جارية' },
  { key: 'approved', label: 'معتمدة' },
  { key: 'rejected', label: 'مرفوضة' },
];

/** «TMRKZ-2026-0300102-022» in the two pieces a reader tells apart: what every number starts with, and the unit with its serial. */
export function numberPieces(n: string): [string, string] {
  const m = /^(TMRKZ-\d{4}-)(\d+-\d+)$/.exec(n);
  return m ? [m[1], m[2]] : ['', n];
}
