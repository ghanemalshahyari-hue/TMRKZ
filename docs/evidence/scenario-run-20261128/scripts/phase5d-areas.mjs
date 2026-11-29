import { signIn, check, state } from './lib.mjs';
const PH = '5 طلب مناطق انتشار — بحر';
const st = state();
const v5 = await signIn(st.people.V5_viewer_L5.uid);
const pu = (await v5.get(`/operational-posture/units/${st.sites.S2.unitId}`)).body ?? {};
const u = pu.unit ?? pu;
check(PH, 'P5-areas-active', 'منطقتا انتشار بحر نافذتان الآن — يراهما متابع الموقف (المستوى 5) على الخريطة', !!(u.primary ?? pu.primary) && !!(u.alternative ?? pu.alternative),
  { keys: Object.keys(pu), unitKeys: Object.keys(u), state: u.state, site: u.site?.name });
await v5.signOut();
console.log(JSON.stringify(pu).slice(0, 900));
