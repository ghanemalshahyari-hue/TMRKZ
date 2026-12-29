import { useEffect } from 'react';
import { askSure } from '../components/ask';

/**
 * Work on the screen that is not saved yet (owner, 28 Dec 2026: «be the user»): a menu entry pressed in the middle of a request
 * dropped the shapes drawn and the reason written without a word. While something is unsaved, a link of the application and the
 * editor's own way out ask first; closing the tab asks in the browser's words.
 */
let unsaved = false;

export async function mayLeave(): Promise<boolean> {
  return !unsaved || askSure('عمل لم يُحفظ', {
    text: 'ما رسمته أو كتبته في هذا الطلب لم يُحفظ بعد. للاحتفاظ به ارجع إلى الطلب واضغط «حفظ كمسودة» في خطوته الأخيرة.',
    ok: 'المغادرة دون حفظ',
    danger: true,
  });
}

/** An address of the application other than the one open now: pressing it leaves the page. */
export function leavesTo(href: string | null, current: string): string | null {
  return href && href.length > 1 && href.startsWith('#') && href !== '#main' && href !== current ? href : null;
}

export function useUnsaved(now: boolean) {
  useEffect(() => {
    if (!now) return undefined;
    unsaved = true;
    const onClick = (e: MouseEvent) => {
      if (e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey) return;
      const a = (e.target as Element | null)?.closest?.('a[href]');
      const to = leavesTo(a?.getAttribute('href') ?? null, location.hash);
      if (!to) return;
      e.preventDefault();
      e.stopPropagation();
      void mayLeave().then((ok) => ok && (location.hash = to));
    };
    const onUnload = (e: BeforeUnloadEvent) => e.preventDefault();
    document.addEventListener('click', onClick, true);
    window.addEventListener('beforeunload', onUnload);
    return () => {
      unsaved = false;
      document.removeEventListener('click', onClick, true);
      window.removeEventListener('beforeunload', onUnload);
    };
  }, [now]);
}
