import { useSyncExternalStore } from 'react';
import { api } from '../api/client';
import { openFile, openedHere } from './filePages';

/**
 * Many files on their way to one reading (ADR-147): one after another, outside any page, so moving between screens does not stop them.
 * The reading begins with the first and goes on while the rest arrive; a file that fails is kept with its reason and can be sent again.
 */
export type Upload = { key: number; file: File; state: 'WAITING' | 'SENDING' | 'SENT' | 'FAILED'; step: string; error: string | null; warning: string | null };
export type Uploads = { reading: string | null; items: Upload[]; running: boolean };

const ACCEPT = ['pdf', 'docx', 'xlsx', 'pptx', 'csv', 'txt', 'kml', 'kmz', 'gpx', 'geojson', 'json', 'html', 'png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp'];
export const ACCEPTED = ACCEPT.map((x) => '.' + x).join(',');
/** Files of a chosen folder that are not for reading: other kinds, and the hidden ones programs leave behind. */
export const readable = (name: string) => !/^[.~]/.test(name) && ACCEPT.includes(name.toLowerCase().split('.').pop() ?? '');

let now: Uploads = { reading: null, items: [], running: false };
let next = 1;
const watchers = new Set<() => void>();
const set = (u: Partial<Uploads>) => {
  now = { ...now, ...u };
  watchers.forEach((w) => w());
};
const change = (key: number, u: Partial<Upload>) => set({ items: now.items.map((x) => (x.key === key ? { ...x, ...u } : x)) });
const leaving = (e: BeforeUnloadEvent) => e.preventDefault();

async function send(x: Upload) {
  change(x.key, { state: 'SENDING', step: 'يُفتح', error: null });
  try {
    const opened = openedHere(x.file.name) ? await openFile(x.file, (step) => change(x.key, { step })) : null;
    change(x.key, { step: 'يُرفع' });
    const v = await api.addReadingFile(x.file, now.reading, opened);
    if (!now.reading) set({ reading: v.id });
    change(x.key, { state: 'SENT', step: '', warning: opened?.dropped ? `${opened.dropped} من صفحاته لن تُقرأ لكبر الملف. قسّمه لقراءة باقيه.` : null });
    if (v.state !== 'READING') await api.startReading(v.id);
  } catch (e) {
    change(x.key, { state: 'FAILED', step: '', error: (e as Error).message });
  }
}

async function run() {
  if (now.running) return;
  set({ running: true });
  window.addEventListener('beforeunload', leaving);
  try {
    for (let x; (x = now.items.find((i) => i.state === 'WAITING')); ) await send(x);
  } finally {
    window.removeEventListener('beforeunload', leaving);
    set({ running: false });
  }
}

/** False when another reading's files are still on their way. */
export function upload(files: File[], reading: string | null): boolean {
  if (now.running && now.reading !== reading) return false;
  const fresh: Upload[] = files.map((file) => ({ key: next++, file, state: 'WAITING', step: '', error: null, warning: null }));
  set(now.running || (reading && now.reading === reading) ? { items: [...now.items, ...fresh] } : { reading, items: fresh });
  void run();
  return true;
}
export function sendAgain(keys: number[]) {
  set({ items: now.items.map((x) => (keys.includes(x.key) && x.state === 'FAILED' ? { ...x, state: 'WAITING' } : x)) });
  void run();
}
export const drop = (key: number) => set({ items: now.items.filter((x) => x.key !== key || x.state === 'SENDING') });
export const useUploads = () => useSyncExternalStore((w) => (watchers.add(w), () => watchers.delete(w)), () => now);

/** Every file of what was dropped, folders opened. */
export async function dropped(d: DataTransfer): Promise<File[]> {
  const entries = [...d.items].map((i) => i.webkitGetAsEntry?.()).filter((e): e is FileSystemEntry => !!e);
  if (!entries.some((e) => e.isDirectory)) return [...d.files];
  const out: File[] = [];
  const walk = async (e: FileSystemEntry): Promise<void> => {
    if (e.isFile) {
      const f = await new Promise<File>((ok, no) => (e as FileSystemFileEntry).file(ok, no));
      if (readable(f.name)) out.push(f);
      return;
    }
    const reader = (e as FileSystemDirectoryEntry).createReader();
    // a folder answers a hundred at a time
    for (;;) {
      const some = await new Promise<FileSystemEntry[]>((ok, no) => reader.readEntries(ok, no));
      if (!some.length) break;
      for (const x of some) await walk(x);
    }
  };
  for (const e of entries) await walk(e);
  return out;
}
