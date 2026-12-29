import type { OverviewItem } from '../api/client';
import { PURPOSE_TITLE, isPurpose } from './requestPurpose';

/** What waits for a person (GET /request-hub/overview?filter=MY_TURN), by what they are to do with it. */
export type Waiting = { decide: OverviewItem[]; returned: OverviewItem[]; activate: OverviewItem[]; fyi: OverviewItem[] };

/** Each request in one group: a request returned to its requester is theirs to correct, not to approve (owner, 29 Nov 2026). */
export function waitingGroups(items: OverviewItem[]): Waiting {
  const out: Waiting = { decide: [], returned: [], activate: [], fyi: [] };
  for (const i of items) {
    if (i.myTurn) (i.currentStageKind === 'REQUESTER' ? out.returned : out.decide).push(i);
    else if (i.activatable) out.activate.push(i);
    else if (i.fyiPending) out.fyi.push(i);
  }
  return out;
}

/** Where it is decided: a permission request in «طلبات الصلاحيات», a stationing request in its own workspace. */
export const waitingHref = (i: OverviewItem): string => (i.type === 'ACCESS' ? (i.mine ? '#requestAccess' : '#accessInbox') : '#restationing/' + i.id);

export const waitingType = (i: OverviewItem): string => (i.type === 'ACCESS' ? 'طلب صلاحية' : isPurpose(i.type) ? PURPOSE_TITLE[i.type] : 'طلب');
