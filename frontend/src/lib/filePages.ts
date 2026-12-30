/**
 * Opens a PDF or a photograph in the browser and gives the server each page's words and, where the words are not enough, its
 * picture (ADR-147). The reader is pdf.js, kept inside the program (public/pdfjs): nothing is fetched from outside.
 */
export type SentPage = { label: string; text: string; pictures: number };
export type OpenedFile = { pages: SentPage[]; pictures: Blob[]; dropped: number };

const SIDE = 2400;
const MAX_PAGES = 150;
const MAX_PICTURES = 30;
/** The web server takes 25 MB a request: the original first, then as many pictures as still fit. */
const BUDGET = 23.5 * 1024 * 1024;

export const openedHere = (name: string) => /\.(pdf|png|jpe?g|webp|gif|bmp)$/i.test(name);

type TextItem = { str: string; transform: number[]; width: number; height: number };
type Piece = { s: string; x: number; w: number; y: number; h: number };

/** Letters as they are typed: joined shapes undone, and the two look-alikes some fonts write for «ه» and «ي». */
const plain = (s: string) => s.normalize('NFKC').replace(/ھ/g, 'ه').replace(/ی/g, 'ي').trim();
const ARABIC = /[\u0600-\u06FF\uFB50-\uFDFF\uFE70-\uFEFF]/;

/**
 * The page's words as lines: pieces at one height make a line, read right to left when it is Arabic, with a wide gap between
 * two pieces written « | » so a table keeps its columns. Numbers standing together inside an Arabic line keep their own order.
 */
export function linesOf(items: TextItem[]): string {
  const pieces: Piece[] = items
    .filter((i) => i.str.trim())
    .map((i) => ({ s: plain(i.str), x: i.transform[4], w: i.width, y: i.transform[5], h: i.height || Math.hypot(i.transform[2], i.transform[3]) || 10 }));
  pieces.sort((a, b) => b.y - a.y);
  const lines: Piece[][] = [];
  for (const p of pieces) {
    const line = lines[lines.length - 1];
    if (line && Math.abs(line[0].y - p.y) < 0.5 * Math.max(line[0].h, p.h)) line.push(p);
    else lines.push([p]);
  }
  return lines
    .map((line) => {
      const rtl = line.some((p) => ARABIC.test(p.s));
      line.sort((a, b) => a.x - b.x);
      const gap = (a: Piece, b: Piece) => b.x - (a.x + a.w);
      const wide = (a: Piece, b: Piece) => gap(a, b) > 1.1 * Math.max(a.h, b.h);
      // the cells of the line, left to right
      const cells: Piece[][] = [];
      line.forEach((p, i) => (i && !wide(line[i - 1], p) ? cells[cells.length - 1].push(p) : cells.push([p])));
      const words = cells.map((cell) => {
        if (!rtl || !cell.some((p) => ARABIC.test(p.s))) return join(cell, gap);
        const runs: { latin: boolean; of: Piece[] }[] = [];
        for (const p of cell) {
          const latin = !ARABIC.test(p.s);
          const last = runs[runs.length - 1];
          if (last && last.latin === latin && latin) last.of.push(p);
          else runs.push({ latin, of: [p] });
        }
        // some programs write every letter by itself: a space only where there is one on the page
        return runs.reverse().map((r, i) => (i && spaced(r.of[r.of.length - 1], runs[i - 1].of[0], gap) ? ' ' : '') + join(r.of, gap)).join('');
      });
      return (rtl ? words.reverse() : words).join(' | ');
    })
    .join('\n');
}
const spaced = (a: Piece, b: Piece, gap: (a: Piece, b: Piece) => number) => gap(a, b) > 0.12 * Math.max(a.h, b.h);
const join = (cell: Piece[], gap: (a: Piece, b: Piece) => number) => cell.map((p, i) => (i && spaced(cell[i - 1], p, gap) ? ' ' : '') + p.s).join('');

/** Whether a page shows something its words do not say: a sizeable picture, a drawing of many strokes, or almost no words. */
export function needsPicture(words: string, ops: { fn: number[]; args: unknown[] }, page: { w: number; h: number }, OPS: Record<string, number>): boolean {
  if (words.replace(/\s/g, '').length < 60) return true;
  const images = new Set([OPS.paintImageXObject, OPS.paintInlineImageXObject, OPS.paintImageMaskXObject, OPS.paintImageXObjectRepeat].filter((x) => x !== undefined));
  let m = [1, 0, 0, 1];
  const stack: number[][] = [];
  let strokes = 0;
  for (let i = 0; i < ops.fn.length; i++) {
    const f = ops.fn[i];
    if (f === OPS.save) stack.push(m);
    else if (f === OPS.restore) m = stack.pop() ?? [1, 0, 0, 1];
    else if (f === OPS.transform) {
      const [a, b, c, d] = ops.args[i] as number[];
      m = [m[0] * a + m[2] * b, m[1] * a + m[3] * b, m[0] * c + m[2] * d, m[1] * c + m[3] * d];
    } else if (f === OPS.constructPath) strokes++;
    else if (images.has(f) && Math.abs(m[0] * m[3] - m[1] * m[2]) > 0.06 * page.w * page.h) return true;
  }
  return strokes > 600;
}

const jpeg = (c: HTMLCanvasElement) => new Promise<Blob>((ok, no) => c.toBlob((b) => (b ? ok(b) : no(new Error('تعذر تحضير الصورة.'))), 'image/jpeg', 0.85));

export async function openFile(file: File, progress: (t: string) => void): Promise<OpenedFile> {
  return /\.pdf$/i.test(file.name) ? openPdf(file, progress) : openPicture(file);
}

async function openPicture(file: File): Promise<OpenedFile> {
  let img: ImageBitmap;
  try {
    img = await createImageBitmap(file);
  } catch {
    throw new Error(`تعذر فتح الصورة «${file.name}». احفظها بصيغة png أو jpg ثم أضفها.`);
  }
  const k = Math.min(1, SIDE / Math.max(img.width, img.height));
  const c = document.createElement('canvas');
  c.width = Math.max(1, Math.round(img.width * k));
  c.height = Math.max(1, Math.round(img.height * k));
  const g = c.getContext('2d')!;
  g.fillStyle = '#fff';
  g.fillRect(0, 0, c.width, c.height);
  g.drawImage(img, 0, 0, c.width, c.height);
  img.close();
  return { pages: [{ label: 'الصورة', text: '', pictures: 1 }], pictures: [await jpeg(c)], dropped: 0 };
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
let lib: Promise<any> | null = null;
function pdfjs() {
  const at = new URL('/pdfjs/pdf.js', location.href).href;
  lib ??= import(/* @vite-ignore */ at).then(
    (m) => ((m.GlobalWorkerOptions.workerSrc = new URL('/pdfjs/pdf.worker.js', location.href).href), m),
    (e) => {
      lib = null;
      throw e;
    },
  );
  return lib;
}

async function openPdf(file: File, progress: (t: string) => void): Promise<OpenedFile> {
  const p = await pdfjs();
  const task = p.getDocument({ data: new Uint8Array(await file.arrayBuffer()), isEvalSupported: false, standardFontDataUrl: new URL('/pdfjs/standard_fonts/', location.href).href });
  let doc;
  try {
    doc = await task.promise;
  } catch (e) {
    throw new Error((e as Error).name === 'PasswordException' ? `«${file.name}» محمي بكلمة مرور. احفظه دونها ثم أضفه.` : `تعذر فتح «${file.name}»: الملف تالف أو ليس PDF.`);
  }
  try {
    const pages: SentPage[] = [];
    const pictures: Blob[] = [];
    let dropped = 0;
    let size = file.size;
    const n = Math.min(doc.numPages, MAX_PAGES);
    for (let i = 1; i <= n; i++) {
      progress(`يفتح الصفحة ${i} من ${n}`);
      const page = await doc.getPage(i);
      const view = page.getViewport({ scale: 1 });
      const text = linesOf((await page.getTextContent()).items);
      const list = await page.getOperatorList();
      let mine = 0;
      if (needsPicture(text, { fn: list.fnArray, args: list.argsArray }, { w: view.width, h: view.height }, p.OPS)) {
        if (pictures.length >= MAX_PICTURES) dropped++;
        else {
          const v = page.getViewport({ scale: SIDE / Math.max(view.width, view.height) });
          const c = document.createElement('canvas');
          c.width = Math.round(v.width);
          c.height = Math.round(v.height);
          await page.render({ canvasContext: c.getContext('2d')!, viewport: v, background: '#fff' }).promise;
          const b = await jpeg(c);
          if (size + b.size > BUDGET) dropped++;
          else {
            size += b.size;
            pictures.push(b);
            mine = 1;
          }
        }
      }
      pages.push({ label: `الصفحة ${i}`, text, pictures: mine });
      page.cleanup();
    }
    return { pages, pictures, dropped: dropped + (doc.numPages - n) };
  } finally {
    void task.destroy();
  }
}
