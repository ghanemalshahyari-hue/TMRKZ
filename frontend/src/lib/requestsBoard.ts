import { ranked } from './people';
import type { RequestListItem, RestationingListItem, RestationingState } from '../api/types';
import { RS_STATE } from '../components/workspace/StatePill';
import { localDay } from './dates';
import { STATUS } from './labels';
import { PURPOSE_TITLE, isPurpose } from './requestPurpose';

/**
 * «متابعة الطلبات» as the owner asked for it on 28 Dec 2026 (ADR-139): the screen gathers the requests — the stationing ones and
 * the facility and booking ones — each in ONE of four tabs, found by a precise search that applies only when «بحث» is pressed.
 * Nothing here decides anything: whose turn it is and what may be done come from the server.
 */
export type BoardTab = 'needs' | 'running' | 'done' | 'draft';
export const TABS: { key: BoardTab; label: string; empty: string }[] = [
  { key: 'needs', label: 'تحتاج إجراءً منك', empty: 'لا يوجد طلب ينتظر إجراءً منك.' },
  { key: 'running', label: 'جارية', empty: 'لا توجد طلبات جارية.' },
  { key: 'done', label: 'منتهية', empty: 'لا توجد طلبات منتهية.' },
  { key: 'draft', label: 'مسودات', empty: 'لا توجد مسودات.' },
];

/** The one button of a row: what this person does with this request. */
export type RowAction = 'edit' | 'decide' | 'open';
export const ACTION_LABEL: Record<RowAction, string> = { edit: 'عدّل الطلب', decide: 'اتخذ القرار', open: 'افتح الطلب' };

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
  rejected: { by: string | null; stage: string | null; reason: string | null } | null;
  /** Areas refused while the rest was activated: «منطقة الانتشار الفرعية: السبب». */
  refusedParts: string[];
  exceeds: boolean;
  fyi: boolean;
  returned: boolean;
  stageKind: string | null;
  resend: boolean;
  /** Everything the search looks in, folded. */
  text: string;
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
    waiting, since: r.since ?? r.updatedAt, updatedAt: r.updatedAt,
    stage: r.stageNo && r.stageCount ? { no: r.stageNo, count: r.stageCount } : null,
    rejected: r.state === 'REJECTED' ? { by: r.rejected?.by ?? null, stage: r.rejected?.stage ?? null, reason: r.rejected?.reason ?? null } : null,
    refusedParts: (r.partsRefused ?? []).map((p) => p.label + (p.reason ? ': ' + p.reason : '')),
    exceeds: !!r.exceedsPolicy, fyi: !!r.fyi, returned: r.state === 'RETURNED_FOR_CHANGES',
    stageKind: r.state === 'UNDER_REVIEW' ? r.currentStageKind ?? null : null,
    resend: !!r.resend,
    text: fold([r.number, typeLabel, r.requestingUnit.name, r.requestingUnit.code, ranked(r.requester), label, waiting, r.rejected?.reason].filter(Boolean).join(' ')),
  };
}

/** A facility or booking request. {@code toDecide}: the requests with a task open for this person. */
export function fromFacility(r: RequestListItem, toDecide: ReadonlySet<string>, may: { edit: boolean; create: boolean }): BoardItem {
  const [label, tone] = STATUS[r.status];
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
    waiting, since: r.updatedAt, updatedAt: r.updatedAt, stage: null,
    rejected: r.status === 'REJECTED' ? { by: null, stage: null, reason: null } : null,
    refusedParts: [], exceeds: false, fyi: false, returned: r.status === 'RETURNED', stageKind: null, resend: r.status === 'REJECTED' && r.createdByMe && may.create,
    text: fold([r.number, r.type.name, r.subject, unit, r.ownerOrg?.code, ...r.resources.map((x) => x.name), label, waiting].filter(Boolean).join(' ')),
    facility: r,
  };
}

export type Search = { q: string; type: string; from: string; to: string; units: string[]; sub: boolean };
export const NO_SEARCH: Search = { q: '', type: '', from: '', to: '', units: [], sub: true };
export const searching = (s: Search) => !!(fold(s.q) || s.type || s.from || s.to || s.units.length);
/** Whether what is typed or chosen differs from what the list shows now: the bar then says that «بحث» applies it. */
export const pendingSearch = (form: Search, applied: Search) =>
  fold(form.q) !== fold(applied.q) || form.type !== applied.type || form.from !== applied.from || form.to !== applied.to
  || form.units.length !== applied.units.length || form.units.some((u) => !applied.units.includes(u))
  || (form.units.length > 0 && form.sub !== applied.sub);

export type Units = readonly { id: string; name: string; code?: string; parentId: string | null }[];

/** The chosen units, with everything under them when asked for. */
export function unitReach(chosen: string[], sub: boolean, units: Units): Set<string> {
  const reach = new Set(chosen);
  if (!sub || !chosen.length) return reach;
  const kids = new Map<string, string[]>();
  for (const u of units) if (u.parentId) kids.set(u.parentId, [...(kids.get(u.parentId) ?? []), u.id]);
  const queue = [...chosen];
  while (queue.length) for (const k of kids.get(queue.pop()!) ?? []) if (!reach.has(k)) (reach.add(k), queue.push(k));
  return reach;
}

/** Every word must be found, in any order; the dates are whole days in Dubai of the request's last update, both ends included. */
export function applySearch(items: BoardItem[], s: Search, units: Units): BoardItem[] {
  const words = fold(s.q).split(' ').filter(Boolean);
  const reach = s.units.length ? unitReach(s.units, s.sub, units) : null;
  return items.filter((i) => {
    if (s.type && i.type !== s.type) return false;
    if (reach && !(i.unit.id && reach.has(i.unit.id))) return false;
    if (s.from || s.to) {
      const day = localDay(i.updatedAt);
      if ((s.from && day < s.from) || (s.to && day > s.to)) return false;
    }
    return words.every((w) => i.text.includes(w));
  });
}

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
export function unitsWithRequests(items: BoardItem[], units: Units): { id: string; name: string; parentId: string | null; count: number }[] {
  const byId = new Map(units.map((u) => [u.id, u]));
  const out = new Map<string, { id: string; name: string; parentId: string | null; count: number }>();
  const add = (id: string, name: string, parentId: string | null) => {
    let u = out.get(id);
    if (!u) out.set(id, (u = { id, name, parentId, count: 0 }));
    return u;
  };
  for (const i of items) {
    if (!i.unit.id) continue;
    add(i.unit.id, i.unit.name, byId.get(i.unit.id)?.parentId ?? null).count++;
    for (let p = byId.get(i.unit.id)?.parentId ?? null; p && !out.has(p) && byId.has(p); p = byId.get(p)!.parentId) add(p, byId.get(p)!.name, byId.get(p)!.parentId);
  }
  return [...out.values()];
}

export const inTab = (items: BoardItem[], tab: BoardTab) => items.filter((i) => i.tab === tab);

/** Opens on what needs this person, and otherwise on what is running (owner, 28 Dec 2026). */
export const firstTab = (items: BoardItem[]): BoardTab => (items.some((i) => i.tab === 'needs') ? 'needs' : 'running');

/** What waits longest comes first where something waits; elsewhere the newest. */
export function ordered(items: BoardItem[], tab: BoardTab): BoardItem[] {
  const old = tab === 'needs' || tab === 'running';
  return [...items].sort((a, b) => (old ? a.since.localeCompare(b.since) : b.updatedAt.localeCompare(a.updatedAt)));
}

/** The strip under the map: where the open requests stand. */
export function figures(items: BoardItem[]): { key: string; label: string; n: number }[] {
  const open = items.filter((i) => i.tab === 'needs' || i.tab === 'running');
  const n = (f: (i: BoardItem) => boolean) => open.filter(f).length;
  return [
    { key: 'levels', label: 'عند السلسلة الهرمية', n: n((i) => !!i.stageKind && i.stageKind !== 'UNIT_OPERATIONS' && i.stageKind !== 'FINAL') },
    { key: 'ops', label: 'عند عمليات الوحدة', n: n((i) => i.stageKind === 'UNIT_OPERATIONS') },
    { key: 'final', label: 'عند المعتمد النهائي', n: n((i) => i.stageKind === 'FINAL') },
    { key: 'returned', label: 'معادة للتعديل', n: n((i) => i.returned) },
    { key: 'rejected', label: 'مرفوضة', n: items.filter((i) => i.rejected).length },
  ];
}
