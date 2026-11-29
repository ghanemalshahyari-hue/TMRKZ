import { signIn, check, state, saveState } from './lib.mjs';
import { driveApprovals } from './flow.mjs';
import { routeWaiting } from './route-waiting.mjs';
const PH = '5 طلب مناطق انتشار — بحر';
const st = state();
const { id, number } = st.bahr;
const routed = await routeWaiting(PH, [number], st.people.F6_final_mudiriya.personId);
const trail = await driveApprovals(PH, 'P5-final-approve', number, id, ['F6_final_mudiriya', 'N1_newcomer_L7_shuba1', 'C8_commander_L8_bahr', 'A7_commander_L7_shuba2'],
  { fyiUnits: [st.units['100056'].id] });
const admin = await signIn('admin');
const fin = (await admin.get(`/restationing-requests/${id}`)).body;
const posture = await admin.get(`/operational-posture/units/${st.sites.S2.unitId}`);
await admin.signOut();
check(PH, 'P5-final', `${number} بعد الاعتماد النهائي: ${fin?.stateLabel ?? fin?.state}`, /ACTIVATED|ACTIVE/.test(fin?.state ?? ''), { state: fin?.state, stateLabel: fin?.stateLabel, trail });
const pu = posture.body ?? {};
check(PH, 'P5-areas-active', 'منطقتا انتشار بحر أصبحتا نافذتين (أرض مشغولة لغيرها)', !!(pu.primary ?? pu.unit?.primary) && !!(pu.alternative ?? pu.unit?.alternative), { keys: Object.keys(pu), primary: !!(pu.primary ?? pu.unit?.primary) });
saveState({ bahr: { ...st.bahr, trail: [...(st.bahr.trail ?? []), ...trail], routed } });
console.log(JSON.stringify(trail).slice(0, 1500)); console.log(JSON.stringify(pu).slice(0, 800));
