import { useEffect, useId, useState, type FormEvent } from 'react';
import { Dialog, DialogHead } from './ui';

/**
 * A question asked in the application's own words (ADR-133): a reason before something is ended, or «are you sure». It replaces the
 * browser's prompt() and confirm() boxes on the screens people work in: those speak the browser's language, and a reason shorter
 * than the server accepts was dropped without a word, so the button looked broken.
 */
type Ask = {
  title: string;
  text: string;
  /** Null: yes or no. Otherwise the label of the one line to fill in. */
  field: string | null;
  initial: string;
  min: number;
  ok: string;
  danger: boolean;
  done: (answer: string | null) => void;
};
type Options = { text?: string; ok?: string; danger?: boolean; initial?: string; min?: number; field?: string };

let show: ((a: Ask) => void) | null = null;
const ask = (a: Omit<Ask, 'done'>) => new Promise<string | null>((done) => (show ? show({ ...a, done }) : done(null)));

/** The line written, trimmed and long enough — or null when the person changed their mind. */
export const askReason = (title: string, o: Options = {}): Promise<string | null> =>
  ask({ title, text: o.text ?? '', field: o.field ?? 'السبب (يُحفظ في سجل الإجراءات)', initial: o.initial ?? '', min: o.min ?? 5, ok: o.ok ?? 'تأكيد', danger: o.danger ?? true });

export const askSure = (title: string, o: Options = {}): Promise<boolean> =>
  ask({ title, text: o.text ?? '', field: null, initial: '', min: 0, ok: o.ok ?? 'متابعة', danger: o.danger ?? false }).then((a) => a !== null);

/** Where the questions appear: once, in the shell. A question over an open dialog comes on top of it. */
export function AskHost() {
  const [now, setNow] = useState<Ask | null>(null);
  const [value, setValue] = useState('');
  const id = useId();
  useEffect(() => {
    show = (a) => {
      setValue(a.initial);
      setNow((before) => (before?.done(null), a));
    };
    return () => void (show = null);
  }, []);
  if (!now) return null;
  const short = now.field !== null && value.trim().length < now.min;
  const end = (answer: string | null) => (setNow(null), now.done(answer));
  const submit = (e: FormEvent) => (e.preventDefault(), short || end(value.trim()));
  return (
    <Dialog open onClose={() => end(null)} className="small-dialog" labelledBy={id + 't'}>
      <form onSubmit={submit} data-testid="ask">
        <div id={id + 't'}><DialogHead title={now.title} onClose={() => end(null)} /></div>
        <div className="dialog-content">
          {now.text && <p>{now.text}</p>}
          {now.field !== null && (
            <label className="field">
              <span>{now.field}</span>
              <input data-focus value={value} maxLength={300} onChange={(e) => setValue(e.target.value)} data-testid="ask-reason" />
            </label>
          )}
          {short && now.min > 1 && <p className="micro muted" style={{ margin: 0 }}>{now.min} أحرف على الأقل.</p>}
        </div>
        <div className="dialog-actions">
          <button type="button" className="button" onClick={() => end(null)}>إلغاء</button>
          <button type="submit" className={'button ' + (now.danger ? 'danger' : 'primary')} disabled={short} data-testid="ask-ok" data-focus={now.field === null || undefined}>{now.ok}</button>
        </div>
      </form>
    </Dialog>
  );
}
