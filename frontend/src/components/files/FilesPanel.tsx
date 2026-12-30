import { useRef, useState } from 'react';
import { urls } from '../../api/client';
import { useApp } from '../../lib/app';
import { fullTime } from '../../lib/dates';
import { errorText, timeLeft, type FileOfReading, type FileReading, type ReadingProgress } from '../../lib/fileReadings';
import { ACCEPTED, drop, dropped, readable, sendAgain, upload, type Uploads } from '../../lib/uploads';

/** Where files are added: dropped, chosen, or a whole folder. */
export function Drop({ reading, uploads, small }: { reading: string | null; uploads: Uploads; small?: boolean }) {
  const app = useApp();
  const [over, setOver] = useState(false);
  const folder = useRef<HTMLInputElement>(null);
  const add = (files: File[], fromFolder = false) => {
    const some = fromFolder ? files.filter((f) => readable(f.name)) : files;
    if (!some.length) return files.length ? app.toast('لا ملف في المجلد من الأنواع المقبولة') : undefined;
    if (!upload(some, reading)) return app.toast('ما زالت ملفات قراءة أخرى تُرفع. انتظر انتهاءها.');
    if (some.length < files.length) app.toast(`تُرك ${files.length - some.length} من ملفات المجلد: ليست من الأنواع المقبولة`);
  };
  return (
    <div className={'fr-add' + (small ? ' small' : '')}>
      <label className={'fr-drop' + (over ? ' over' : '') + (small ? ' small' : '')} data-testid="fr-drop"
        onDragOver={(e) => (e.preventDefault(), setOver(true))} onDragLeave={() => setOver(false)}
        onDrop={(e) => { e.preventDefault(); setOver(false); void dropped(e.dataTransfer).then((f) => add(f)); }}>
        <input type="file" multiple accept={ACCEPTED} onChange={(e) => { add([...(e.target.files ?? [])]); e.target.value = ''; }} />
        {small ? <b>＋ ملفات</b> : <><b>اسحب الملفات أو المجلدات إلى هنا، أو انقر لاختيارها</b><span>أي عدد معاً: PDF، وWord، وExcel، وPowerPoint، والصور، والنصوص، وملفات الخرائط</span></>}
      </label>
      <button type="button" className="sw-link" onClick={() => folder.current?.click()}>{uploads.running && small ? '＋ مجلد' : 'اختر مجلداً كاملاً'}</button>
      <input ref={(el) => { folder.current = el; el?.setAttribute('webkitdirectory', ''); }} type="file" hidden data-testid="fr-folder" onChange={(e) => { add([...(e.target.files ?? [])], true); e.target.value = ''; }} />
    </div>
  );
}

const Bar = ({ done, total, label }: { done: number; total: number; label: string }) => (
  <div className="fr-bar" role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={total} aria-valuenow={done}><i style={{ width: (total ? (done / total) * 100 : 0) + '%' }} /></div>
);

/** The files on their way: what is sent, and what could not be, with its reason. */
export function UploadState({ uploads }: { uploads: Uploads }) {
  const sent = uploads.items.filter((x) => x.state === 'SENT').length;
  const failed = uploads.items.filter((x) => x.state === 'FAILED');
  const now = uploads.items.find((x) => x.state === 'SENDING');
  if (!uploads.running && !failed.length) return null;
  return (
    <>
      {uploads.running && (
        <div className="fr-card" data-testid="fr-uploading"><p role="status"><b>يُرفع {sent + failed.length + 1} من {uploads.items.length}</b> {now && <span className="muted">«{now.file.name}»: {now.step}</span>}</p>
          <Bar done={sent + failed.length} total={uploads.items.length} label="رفع الملفات" /><small className="muted">أبقِ البرنامج مفتوحاً حتى يكتمل الرفع.</small></div>
      )}
      {failed.length > 0 && !uploads.running && (
        <div className="fr-card bad" data-testid="fr-upload-errors"><p><b>لم يُرفع {failed.length} من الملفات</b> <button type="button" className="sw-link" onClick={() => sendAgain(failed.map((x) => x.key))}>أعد المحاولة للكل</button></p>
          <ul>{failed.map((x) => <li key={x.key}><b>{x.file.name}</b><span>{x.error}</span><button type="button" className="sw-link" onClick={() => sendAgain([x.key])}>أعد المحاولة</button><button type="button" className="sw-link" onClick={() => drop(x.key)}>اتركه</button></li>)}</ul></div>
      )}
    </>
  );
}

/** «شريط التقدم»: how many files are read, what they gave, and what is left; then the files that need the person. */
export function FilesPanel({ r, p, uploads, busy, onStart, onStop, onRemove, onPicture, onWords }: {
  r: FileReading;
  p: ReadingProgress | null;
  uploads: Uploads;
  busy: boolean;
  onStart: (files?: string[]) => void;
  onStop: () => void;
  onRemove: (file: string) => void;
  onPicture: (f: FileOfReading, page: number, n: number) => void;
  onWords: (f: FileOfReading, page: number) => void;
}) {
  const app = useApp();
  const reading = r.state === 'READING';
  const files = r.files;
  const read = files.filter((f) => f.state === 'READ' || f.state === 'FAILED').length;
  const failed = files.filter((f) => f.state === 'FAILED');
  const waiting = files.filter((f) => f.state === 'WAITING').length;
  const left = p && reading ? timeLeft(p) : null;
  const mine = uploads.reading === r.id;
  const warned = mine ? uploads.items.filter((x) => x.warning) : [];
  const refused = mine ? uploads.items.filter((x) => x.state === 'FAILED').map((x) => ({ name: x.file.name, error: x.error ?? '' })) : [];
  const errors = [...refused, ...failed.map((f) => ({ name: f.name, error: f.error ?? '' }))];
  const copy = async () => {
    const t = errorText(r.title, errors, r.problem, fullTime(new Date().toISOString()));
    try {
      await navigator.clipboard.writeText(t);
      app.toast('نُسخت قائمة الأخطاء');
    } catch {
      // no clipboard without https: a text file instead
      const a = document.createElement('a');
      a.href = URL.createObjectURL(new Blob(['\ufeff' + t], { type: 'text/plain;charset=utf-8' }));
      a.download = 'أخطاء قراءة الملفات.txt';
      a.click();
      window.setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    }
  };
  return (
    <div className="fr-panel">
      {mine && <UploadState uploads={uploads} />}
      {reading && (
        <div className="fr-card" data-testid="fr-progress">
          <p role="status"><b>قُرئ {read} من {files.length} {files.length > 10 ? 'ملفاً' : 'ملفات'}</b> <span>وُجد {files.reduce((a, f) => a + f.found, 0)} من المواقع</span>{left && <span data-testid="fr-left">بقي {left}</span>}
            <button type="button" className="button compact" disabled={p?.stopping} data-testid="fr-stop" onClick={onStop}>{p?.stopping ? 'يتوقف بعد هذه الخطوة…' : 'أوقف القراءة'}</button></p>
          <Bar done={p?.done ?? 0} total={p?.total ?? 1} label="تقدم القراءة" />
          <small className="muted">{p?.progress ?? 'ينتظر دوره'}. تستمر القراءة على الخادم ولو أغلقت الصفحة، ويصلك تنبيه عند انتهائها.</small>
        </div>
      )}
      {!reading && r.problem && <div className="fr-card bad" data-testid="fr-problem">{r.problem.split('\n').map((x) => <p key={x}>{x}</p>)}</div>}
      {!reading && waiting > 0 && !(mine && uploads.running) && (
        <button type="button" className="button primary" disabled={busy} data-testid="fr-read" onClick={() => onStart()}>{read ? `أكمل القراءة (${waiting})` : waiting > 1 ? `اقرأ ${waiting} ملفات` : 'اقرأ الملف'}</button>
      )}
      {failed.length > 0 && (
        <div className="fr-card bad" data-testid="fr-errors">
          <p><b>تعذرت قراءة {failed.length} {failed.length > 1 ? 'من الملفات' : 'ملف'}</b> <span>لم يؤثر ذلك في باقي الملفات.</span>
            <button type="button" className="sw-link" disabled={busy} data-testid="fr-retry-all" onClick={() => onStart(failed.map((f) => f.id))}>أعد المحاولة للكل</button>
          </p>
          <ul>{failed.map((f) => <li key={f.id}><b>{f.name}</b><span>{f.error}</span><button type="button" className="sw-link" disabled={busy} onClick={() => onStart([f.id])}>أعد المحاولة</button></li>)}</ul>
        </div>
      )}
      {errors.length > 0 && <button type="button" className="sw-link fr-copy" data-testid="fr-copy-errors" onClick={() => void copy()}>انسخ قائمة الأخطاء لإرسالها</button>}
      {warned.length > 0 && <div className="fr-card"><ul>{warned.map((x) => <li key={x.key}><b>{x.file.name}</b><span>{x.warning}</span></li>)}</ul></div>}
      <details className="fr-all" open={files.length <= 3 || undefined}>
        <summary>الملفات ({files.length})</summary>
        <ul>
          {files.map((f) => (
            <li key={f.id} className="fr-file" data-state={f.state}>
              <b>{f.name}</b>
              <span className={'fr-filestate ' + f.state.toLowerCase()}>{f.state === 'READ' ? (f.found ? `${f.found} من المواقع` : 'لا مواقع فيه') : f.state === 'FAILED' ? 'تعذر' : f.state === 'READING' ? 'يُقرأ الآن' : 'ينتظر'}</span>
              <span className="fr-pages">
                {f.pages.map((g, i) => (
                  <span key={i}>{f.pages.length > 1 && g.label + ': '}
                    {g.words > 0 && <button type="button" className="sw-link" onClick={() => onWords(f, i)}>النص</button>}{' '}
                    {Array.from({ length: g.pictures }, (_, n) => <button key={n} type="button" className="sw-link" onClick={() => onPicture(f, i, n)}>الصورة{g.pictures > 1 ? ' ' + (n + 1) : ''}</button>)}
                  </span>
                ))}
              </span>
              <a className="sw-link" href={urls.readingOriginal(f.id)}>تنزيل</a>
              {f.state === 'WAITING' && <button type="button" className="sw-link" disabled={busy} onClick={() => onRemove(f.id)}>إزالة</button>}
              {f.notes.map((n) => <small key={n}>{n}</small>)}
            </li>
          ))}
        </ul>
      </details>
    </div>
  );
}
