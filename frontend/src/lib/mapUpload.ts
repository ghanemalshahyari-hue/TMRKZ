import { ApiError, api, type MapUpload } from '../api/client';

/** A chosen file with its place in the chosen folder. */
export interface Chosen {
  path: string;
  file: File;
}

const USEFUL = /\.(landdata|pmtiles|mbtiles|gpkg|geojson|json|kml|kmz|gpx|shp|dbf|prj|cpg|tiff?|png|jpe?g|tfw|tifw|jgw|jpgw|pgw|pngw|wld|zip|tar|tgz|tar\.gz)$/i;
const TILE = /(^|\/)\d{1,2}\/\d{1,8}\/\d{1,8}\.(webp|pbf|mvt)$|(^|\/)tilemapresource\.xml$/i;

/** Keeps what the server can use of a folder (the same list as MapConverter.useful); hidden system files are never sent. */
export function usefulFiles(all: Chosen[]): Chosen[] {
  return all.filter(({ path }) => !/(^|\/)(\.|__MACOSX)/.test(path) && (USEFUL.test(path) || TILE.test(path)));
}

export const chosenFiles = (list: FileList | File[]): Chosen[] =>
  Array.from(list).map((file) => ({ file, path: (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name }));

/** Files and whole folders dropped on the page. */
export async function droppedFiles(data: DataTransfer): Promise<Chosen[]> {
  const entries = Array.from(data.items).map((i) => i.webkitGetAsEntry?.()).filter((e): e is FileSystemEntry => !!e);
  if (!entries.length) return chosenFiles(data.files);
  const out: Chosen[] = [];
  const walk = async (e: FileSystemEntry): Promise<void> => {
    if (e.isFile) {
      const file = await new Promise<File>((ok, no) => (e as FileSystemFileEntry).file(ok, no));
      out.push({ path: e.fullPath.replace(/^\//, ''), file });
      return;
    }
    const reader = (e as FileSystemDirectoryEntry).createReader();
    // a folder is given a hundred entries at a time
    for (;;) {
      const some = await new Promise<FileSystemEntry[]>((ok, no) => reader.readEntries(ok, no));
      if (!some.length) return;
      for (const x of some) await walk(x);
    }
  };
  for (const e of entries) await walk(e);
  return out;
}

/** The map's first name: the folder's, or the file's without its ending. */
export function firstName(files: Chosen[]): string {
  const p = files[0]?.path ?? '';
  const name = p.includes('/') && files.length > 1 ? p.split('/')[0] : p.split('/').pop()!.replace(/\.(tar\.gz|[a-z0-9]+)$/i, '');
  return name.replace(/_/g, ' ').trim().slice(0, 120) || 'خريطة';
}

/** The times of the files in a few letters: the same names and sizes with other contents are another upload. */
function times(files: Chosen[]): string {
  let h = 2166136261;
  for (const { file } of files) for (const c of String(file.lastModified)) h = Math.imul(h ^ c.charCodeAt(0), 16777619);
  return (h >>> 0).toString(36);
}

const wait = (ms: number, signal: AbortSignal) =>
  new Promise<void>((ok) => {
    const t = setTimeout(ok, ms);
    signal.addEventListener('abort', () => (clearTimeout(t), ok()), { once: true });
  });

/**
 * Sends the files in parts and goes on by itself after a cut in the network; what the server already has is not sent again. Ends when
 * the server has taken everything over. Throws an AbortError when paused: the same files chosen again go on from there.
 */
export async function uploadMap(files: Chosen[], name: string, replaces: string | null, signal: AbortSignal, onProgress: (p: { done: number; total: number; waiting: boolean }) => void): Promise<string> {
  const sorted = [...files].sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0));
  const u: MapUpload = await api.beginMapUpload({ name, replaces, signature: times(sorted), files: sorted.map((f) => ({ path: f.path, size: f.file.size })) });
  const received = [...u.received];
  let waiting = false;
  const tell = () => onProgress({ done: received.reduce((a, b) => a + b, 0), total: u.totalBytes, waiting });
  tell();
  const send = async (i: number) => {
    let tries = 0;
    const { file, path } = sorted[i];
    while (received[i] < file.size) {
      if (signal.aborted) throw new DOMException('paused', 'AbortError');
      try {
        const at = received[i];
        const r = await api.sendMapPart(u.id, i, at, file.slice(at, at + u.partBytes), signal);
        if (r.received === at && tries++ > 5) throw new Error('توقف رفع «' + path + '». أعد المحاولة.');
        if (r.received > at) tries = 0;
        received[i] = r.received;
        waiting = false;
        tell();
      } catch (e) {
        if (signal.aborted) throw new DOMException('paused', 'AbortError');
        const cut = e instanceof ApiError && (e.status === 0 || e.status === 502 || e.status === 503 || e.status === 504);
        if (!cut || ++tries > 40) throw e;
        waiting = true;
        tell();
        await wait(Math.min(15_000, 1000 * tries), signal);
      }
    }
  };
  let next = 0;
  const lane = async () => {
    while (next < sorted.length) await send(next++);
  };
  await Promise.all([lane(), lane(), lane()]);
  return (await api.finishMapUpload(u.id)).id;
}
