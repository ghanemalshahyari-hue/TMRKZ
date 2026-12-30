import type { LandInside } from '../api/client';

const whole = (n: number) => Math.round(n).toLocaleString('ar-AE');
const kmText = (m: number) => (m < 1000 ? whole(m) + ' م' : (m / 1000).toLocaleString('ar-AE', { maximumFractionDigits: m < 10_000 ? 1 : 0 }) + ' كم');

/** «مبنى واحد»، «مبنيان»، «5 مبانٍ»، «42 مبنى». */
export function buildingCount(n: number): string {
  if (n === 1) return 'مبنى واحد';
  if (n === 2) return 'مبنيان';
  const r = n % 100;
  return whole(n) + (r >= 3 && r <= 10 ? ' مبانٍ' : ' مبنى');
}

const ROAD = { M: 'رئيسية', L: 'فرعية', S: 'خدمة ومداخل', T: 'ترابية أو غير مصنفة' } as const;

export interface LandText {
  /** The answer in one line. */
  title: string;
  found: boolean;
  rows: [string, string][];
  notes: string[];
}

/** The answer in words. Nothing found is «nothing recorded»: the data is not complete, so it never says there is no building. */
export function landText(r: LandInside): LandText {
  const road = r.roads.reduce((n, x) => n + x.metres, 0);
  const rows: [string, string][] = [];
  const notes: string[] = [];
  if (r.coveredPct < 0.5) return { title: 'لا بيانات لهذه المنطقة', found: false, rows, notes: ['المنطقة خارج الدولة، والبيانات تغطي الدولة فقط.'] };
  if (r.buildings) {
    const pct = (r.builtM2 / r.areaM2) * 100;
    rows.push(['المباني', buildingCount(r.buildings) + (r.partly ? `، منها ${whole(r.partly)} على الحد` : '')]);
    rows.push(['مساحة المباني', `${whole(r.builtM2)} م² (${pct < 0.1 ? 'أقل من 0.1' : pct.toLocaleString('ar-AE', { maximumFractionDigits: 1 })}٪ من المنطقة)`]);
  }
  if (road >= 1) {
    rows.push(['الطرق', kmText(road)]);
    for (const x of r.roads) if (x.metres >= 1) rows.push(['— ' + ROAD[x.kind], kmText(x.metres)]);
  }
  if (r.names.length) rows.push(['أسماء الطرق', r.names.join('، ')]);
  if (r.coveredPct < 99.5) notes.push('جزء من المنطقة خارج الدولة، ولا بيانات له.');
  if (!r.shapes) notes.push('المباني والطرق كثيرة، فلا تُلوَّن على الخريطة. الأعداد كاملة.');
  const title = r.buildings ? `في المنطقة ${buildingCount(r.buildings)}${road >= 1 ? ' وطرق' : ''}` : road >= 1 ? 'في المنطقة طرق، ولا مبانٍ مسجلة' : 'لا مبانٍ ولا طرق مسجلة';
  return { title, found: r.buildings > 0 || road >= 1, rows, notes };
}
/** «16 ديسمبر 2026» of a release such as 2026-12-16.0. */
export const landRelease = (release: string) => release.slice(0, 10);
