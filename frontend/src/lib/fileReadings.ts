import { fmtLatLon } from './coordFormats';

/** «قراءة الملفات» (ADR-147): the shapes the server answers with, and the page's pure parts. */
export type RowType = 'MAIN' | 'SUB' | 'DEPLOY_PRIMARY' | 'DEPLOY_ALTERNATIVE';
export type FileSpot = {
  raw: string;
  lat: number | null;
  lng: number | null;
  kind?: string | null;
  problem: 'SWAPPED' | 'NO_ZONE' | 'OUTSIDE' | 'UNREAD' | null;
  altLat?: number | null;
  altLng?: number | null;
  by: 'FILE' | 'PICTURE' | 'PERSON';
};
export type FileUnit = { text: string | null; id: string | null; name: string | null; options: { id: string; name: string; under: string | null }[] };
export type FileRow = {
  ref: string;
  state: 'OPEN' | 'SAVED' | 'EXCLUDED';
  type: RowType;
  name: string;
  siteKind: string;
  parentText: string | null;
  parentRef: string | null;
  parentSiteId: string | null;
  parentName: string | null;
  units: FileUnit[];
  points: FileSpot[];
  shape: 'POINT' | 'POLYGON' | 'RECT' | 'CIRCLE';
  width: number | null;
  length: number | null;
  radius: number | null;
  notes: string | null;
  file: string | null;
  fileId: string | null;
  also: string[];
  page: string | null;
  evidence: string | null;
  fromPicture: boolean;
  checked: boolean;
  doubts: string[];
  siteId: string | null;
  siteCode: string | null;
  problems: string[];
  sameName: boolean;
  outline: { type: 'Polygon'; coordinates: number[][][] } | null;
};
export type FileState = { state: 'WAITING' | 'READING' | 'READ' | 'FAILED'; found: number; error: string | null };
export type FileOfReading = FileState & { id: string; name: string; kind: string; size: number; notes: string[]; pages: { label: string; words: number; pictures: number }[] };
export type ReadingMessage = { id: number; who: 'PERSON' | 'ASSISTANT'; body: string; changes: string[]; canUndo: boolean; undone: boolean; at: string };
export type FileReading = {
  id: string;
  title: string;
  state: 'OPEN' | 'READING' | 'READY';
  progress: string | null;
  problem: string | null;
  server: string | null;
  version: number;
  pointRadius: number | null;
  /** Metres: the largest circle the policy lets a site be; null when it is not known beforehand. */
  largestCircle: number | null;
  updatedAt: string;
  files: FileOfReading[];
  rows: FileRow[];
  messages: ReadingMessage[];
};
/** How far a reading is: asked every two seconds, so without its rows. */
export type ReadingProgress = Pick<FileReading, 'state' | 'progress' | 'problem' | 'version'> & { elapsed: number; total: number; done: number; stopping: boolean; files: (FileState & { id: string })[] };
export type SavedReading = FileReading & { saved: number; refused: Record<string, string> };
export type ReadingSummary = { id: string; title: string; state: FileReading['state']; updatedAt: string; open: number; saved: number };
export type ReadingStatus = { ready: boolean; switchedOff: boolean; server: string | null; admin: boolean };
export type RowEdit = Partial<{
  name: string;
  type: RowType;
  siteKind: string;
  parent: string;
  unitIds: string[];
  points: string[];
  shape: FileRow['shape'];
  width: number;
  length: number;
  radius: number;
  notes: string;
  checked: boolean;
  excluded: boolean;
}>;

export const TYPE_LABEL: Record<RowType, string> = {
  MAIN: 'موقع رئيسي',
  SUB: 'موقع تابع',
  DEPLOY_PRIMARY: 'منطقة انتشار رئيسية',
  DEPLOY_ALTERNATIVE: 'منطقة انتشار فرعية',
};

export const rowNumber = (r: FileRow) => r.ref.replace(/^R/, '');
export const isReady = (r: FileRow) => r.state === 'OPEN' && r.problems.length === 0;
/** Ready, and nothing about it asks for a second look: chosen for the person from the start (owner, 29 Dec 2026: the fewest presses). */
export const isClean = (r: FileRow) => isReady(r) && r.doubts.length === 0 && !r.sameName;
export const readingId = (hash: string): string | null => /^#siteSetup\/files\/([0-9a-f-]{36})$/.exec(hash)?.[1] ?? null;

/** The upper site of a row in words. */
export function parentLabel(r: FileRow, rows: FileRow[]): string {
  if (r.parentRef) {
    const up = rows.find((x) => x.ref === r.parentRef);
    return up ? up.name || 'صف ' + rowNumber(up) : '';
  }
  return r.parentName ?? r.parentText ?? '';
}

/** The rows as they are read: an upper site, then what follows it, then the rest; the excluded ones last. */
export function ordered(rows: FileRow[]): { row: FileRow; depth: number }[] {
  const out: { row: FileRow; depth: number }[] = [];
  const seen = new Set<string>();
  const on = rows.filter((r) => r.state !== 'EXCLUDED');
  const put = (r: FileRow, depth: number) => {
    if (seen.has(r.ref)) return;
    seen.add(r.ref);
    out.push({ row: r, depth });
    on.filter((x) => x.parentRef === r.ref).forEach((x) => put(x, Math.min(depth + 1, 3)));
  };
  on.filter((r) => !r.parentRef || !on.some((x) => x.ref === r.parentRef)).forEach((r) => put(r, 0));
  on.forEach((r) => put(r, 0)); // rows that follow each other in a ring
  rows.filter((r) => r.state === 'EXCLUDED').forEach((r) => out.push({ row: r, depth: 0 }));
  return out;
}

/** The choices for a coordinate the program would not decide alone. */
export function spotChoices(s: FileSpot): { label: string; text: string }[] {
  if (s.lat == null || s.lng == null || s.altLat == null || s.altLng == null) return [];
  if (s.problem === 'SWAPPED') return [{ label: `نعم، المقصود ${fmtLatLon(s.altLat, s.altLng)}`, text: fmtLatLon(s.altLat, s.altLng) }];
  if (s.problem === 'NO_ZONE')
    return [
      { label: `النطاق 40 (${fmtLatLon(s.lat, s.lng, 4)})`, text: fmtLatLon(s.lat, s.lng) },
      { label: `النطاق 39 (${fmtLatLon(s.altLat, s.altLng, 4)})`, text: fmtLatLon(s.altLat, s.altLng) },
    ];
  return [];
}

type Fc = { type: 'FeatureCollection'; features: { type: 'Feature'; geometry: { type: string; coordinates: unknown }; properties: Record<string, string | number | boolean> }[] };
/** What the map draws: each row's outline or point, numbered, the chosen one marked. */
export function mapOf(rows: FileRow[], chosen: string | null): Fc {
  const features: Fc['features'] = [];
  for (const r of rows) {
    if (r.state === 'EXCLUDED') continue;
    const properties = { ref: r.ref, label: rowNumber(r) + (r.name ? ' · ' + r.name : ''), chosen: r.ref === chosen, saved: r.state === 'SAVED', area: !r.type.startsWith('D') ? 0 : 1 };
    if (r.outline) features.push({ type: 'Feature', geometry: r.outline, properties });
    for (const p of r.outline ? [] : r.points)
      if (!p.problem && p.lat != null && p.lng != null) features.push({ type: 'Feature', geometry: { type: 'Point', coordinates: [p.lng, p.lat] }, properties });
  }
  return { type: 'FeatureCollection', features };
}

export function extentOf(fc: Fc): [[number, number], [number, number]] | null {
  const box = [Infinity, Infinity, -Infinity, -Infinity];
  const walk = (c: unknown) => {
    if (Array.isArray(c) && typeof c[0] === 'number') {
      const [x, y] = c as number[];
      box[0] = Math.min(box[0], x);
      box[1] = Math.min(box[1], y);
      box[2] = Math.max(box[2], x);
      box[3] = Math.max(box[3], y);
    } else if (Array.isArray(c)) c.forEach(walk);
  };
  fc.features.forEach((f) => walk(f.geometry.coordinates));
  return Number.isFinite(box[0]) ? [[box[0], box[1]], [box[2], box[3]]] : null;
}

/** What is left of a reading, in words; null while too little is behind it to tell. */
export function timeLeft(p: { done: number; total: number; elapsed: number }): string | null {
  if (p.done < 2 || p.elapsed < 10 || p.done >= p.total) return null;
  const s = (p.elapsed / p.done) * (p.total - p.done);
  if (s < 50) return 'أقل من دقيقة';
  const m = Math.round(s / 60);
  if (m < 60) return m <= 1 ? 'نحو دقيقة' : m === 2 ? 'نحو دقيقتين' : `نحو ${m} ${m <= 10 ? 'دقائق' : 'دقيقة'}`;
  const h = Math.round(m / 30) / 2;
  return h <= 1 ? 'نحو ساعة' : h === 2 ? 'نحو ساعتين' : `نحو ${h} ساعات`;
}

export type RowsShown = 'ALL' | 'READY' | 'NEEDS' | 'SAVED' | 'EXCLUDED';
const plain = (s: string) => s.replace(/[\u064B-\u0652\u0640]/g, '').replace(/[أإآ]/g, 'ا').replace(/ى/g, 'ي').replace(/ة/g, 'ه').toLowerCase();

/** The rows a person looks for among many: by words, by what they need, by file. The order and the indent stay. */
export function narrowed(list: { row: FileRow; depth: number }[], by: { q: string; show: RowsShown; file: string }): { row: FileRow; depth: number }[] {
  const q = plain(by.q.trim());
  const hit = ({ row: r }: { row: FileRow }) =>
    (by.show === 'ALL' || (by.show === 'READY' ? isReady(r) : by.show === 'NEEDS' ? r.state === 'OPEN' && r.problems.length > 0 : r.state === by.show)) &&
    (!by.file || r.fileId === by.file || (r.also ?? []).includes(by.file)) &&
    (!q || rowNumber(r) === q || [r.name, r.siteKind, r.parentName ?? r.parentText ?? '', ...r.units.map((u) => u.name ?? u.text ?? ''), ...r.points.map((p) => p.raw)].some((t) => plain(t).includes(q)));
  return !q && by.show === 'ALL' && !by.file ? list : list.filter(hit).map((x) => ({ ...x, depth: 0 }));
}

/** The rows to save, a few at a time: an upper site before those under it, a unit's deployment areas in the same request as its site. */
export function batches(rows: FileRow[], chosen: string[], size = 15): string[][] {
  const on = new Set(chosen);
  const list = ordered(rows).map((x) => x.row).filter((r) => on.has(r.ref) && isReady(r));
  const areas = list.filter((r) => r.type.startsWith('D'));
  const put = new Set<string>();
  const groups = list.filter((r) => !r.type.startsWith('D')).map((r) => {
    const mine = areas.filter((a) => !put.has(a.ref) && a.units[0]?.id && r.units.some((u) => u.id === a.units[0].id));
    mine.forEach((a) => put.add(a.ref));
    return [r.ref, ...mine.map((a) => a.ref)];
  });
  areas.filter((a) => !put.has(a.ref)).forEach((a) => groups.push([a.ref]));
  const out: string[][] = [];
  for (const g of groups) {
    const last = out[out.length - 1];
    if (last && last.length + g.length <= size) last.push(...g);
    else out.push([...g]);
  }
  return out;
}

/** What went wrong, one line for each file, to copy and send to whoever can mend it. */
export const errorText = (title: string, errors: { name: string; error: string }[], problem: string | null, at: string): string =>
  [`أخطاء قراءة الملفات: ${title}`, `الوقت: ${at}`, ...(problem ? [problem] : []), ...errors.map((e, i) => `${i + 1}. ${e.name}: ${e.error.replace(/\n/g, '؛ ')}`)].join('\n');
