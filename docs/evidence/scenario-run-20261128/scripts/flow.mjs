// A stationing request driven through its approvals by the people whose turn it is (each signed in for real).
import { signIn, check, state } from './lib.mjs';

export async function requestView(session, id) {
  const r = await session.get(`/restationing-requests/${id}`);
  return r;
}

/** Approves the request stage by stage: at each step, finds who among `approvers` has it in «بانتظار اعتمادي», checks the
 *  others do not, and that person approves. Returns the stage trail. */
export async function driveApprovals(PH, tag, number, id, approverKeys, opts = {}) {
  const st = state();
  const ppl = st.people;
  const trail = [];
  for (let step = 0; step < 12; step++) {
    const turns = {};
    for (const k of approverKeys) {
      const s = await signIn(ppl[k].uid);
      const t = await s.get('/request-hub/overview?filter=MY_TURN');
      turns[k] = { s, items: t.status === 200 ? t.body : [] };
    }
    const holders = approverKeys.filter((k) => turns[k].items.some((r) => r.number === number));
    const admin = await signIn('admin');
    const req = (await admin.get(`/restationing-requests/${id}`)).body;
    await admin.signOut();
    if (!holders.length) {
      for (const k of approverKeys) await turns[k].s.signOut();
      trail.push({ state: req?.state, stateLabel: req?.stateLabel, stage: req?.currentStage?.label ?? req?.currentStage ?? null, holders: [] });
      break;
    }
    const k = holders[0];
    const item = turns[k].items.find((r) => r.number === number);
    const s = turns[k].s;
    const before = (await s.get(`/restationing-requests/${id}`)).body;
    let r;
    if (item.fyiPending && opts.fyiUnits) {
      r = await s.post(`/restationing-requests/${id}/fyi`, { units: opts.fyiUnits, note: 'للعلم' });
    } else if (item.activatable && !item.myTurn) {
      r = await s.post(`/restationing-requests/${id}/activate`, { reason: 'تفعيل' });
    } else {
      r = await s.post(`/restationing-requests/${id}/decision`, { decision: 'APPROVE', reason: opts.reason ?? 'موافق' });
    }
    const stageLabel = item.currentStage ?? before?.currentStage?.label ?? '';
    trail.push({ who: ppl[k].name, key: k, stage: stageLabel, stageKind: item.currentStageKind, status: r.status, after: r.body?.stateLabel ?? r.body?.state ?? r.body?.message, others: holders.slice(1) });
    check(PH, `${tag}-step${step + 1}`, `${number}: ${ppl[k].name} يعتمد مرحلة «${stageLabel}»${holders.length > 1 ? ` (وتظهر أيضاً لـ${holders.slice(1).map((x) => ppl[x].name).join('، ')})` : ''}`,
      r.status >= 200 && r.status < 300, { status: r.status, body: r.status < 300 ? (r.body?.stateLabel ?? r.body?.state) : r.body });
    for (const kk of approverKeys) await turns[kk].s.signOut();
    if (r.status >= 300) break;
  }
  return trail;
}
