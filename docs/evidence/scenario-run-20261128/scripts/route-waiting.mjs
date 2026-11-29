// Assigns the waiting tasks («مهام بانتظار الإسناد») of the given request numbers to their authorised candidate (admin as the
// access manager), recording each assignment.
import { signIn, check } from './lib.mjs';

export async function routeWaiting(PH, numbers, preferPersonId = null) {
  const admin = await signIn('admin');
  const pending = await admin.ok('GET', '/task-reassignments');
  const done = [];
  for (const t of pending.filter((x) => numbers.includes(x.requestNumber))) {
    const c = await admin.ok('GET', `/task-reassignments/${t.id}/candidates`);
    const items = c.items ?? [];
    const who = items.find((x) => x.id === preferPersonId) ?? items[0];
    const r = who ? await admin.post(`/task-reassignments/${t.id}/assign`, { personId: who.id, reason: 'إسناد إلى صاحب الصفة المعيّن' }) : { status: 0, body: 'no authorised candidate' };
    check(PH, `route-${t.requestNumber}-${t.roleCode}`, `${t.requestNumber}: مرحلة «${t.taskName}» تنتظر الإسناد → أُسندت إلى ${who?.displayName ?? '—'}`,
      r.status >= 200 && r.status < 300, { candidates: items.map((x) => x.displayName), status: r.status, body: r.body });
    done.push({ number: t.requestNumber, task: t.taskName, to: who?.displayName });
  }
  await admin.signOut();
  return done;
}
