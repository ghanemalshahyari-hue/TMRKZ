import { useEffect, useState, useSyncExternalStore } from 'react';
import { onWaiting, waitingState } from '../lib/serverAway';
import './waitingPage.css';

/**
 * The web server's own waiting page (frontend/public/updating) over the open screen while the backend is away (ADR-161). The screen under it
 * is kept as it was, with what was typed, and cannot be used until the server answers.
 */
export function WaitingPage() {
  const { down, newVersion } = useSyncExternalStore(onWaiting, waitingState);
  const [page, setPage] = useState(false);
  const [later, setLater] = useState(false);

  useEffect(() => {
    if (!down) return;
    const root = document.getElementById('root');
    root?.setAttribute('inert', '');
    // a server started before this page was delivered does not have it: the plain words below stay
    fetch('/updating/page.js', { cache: 'no-store' }).then((r) => setPage(r.ok), () => setPage(false));
    return () => root?.removeAttribute('inert');
  }, [down]);

  if (down) {
    return (
      <div className="waiting-page" data-testid="waiting-page" role="alertdialog" aria-label="تمركز متوقف لحظات">
        {page ? <iframe src="/updating/index.html?in=app" title="جارٍ تحديث تمركز" />
          : <div><h1>تمركز متوقف لحظات</h1><p>بياناتك محفوظة، وتعود إلى البرنامج تلقائياً.</p></div>}
      </div>
    );
  }
  if (!newVersion || later) return null;
  return (
    <div className="waiting-new" data-testid="new-version" role="status">
      <span>وصل إصدار جديد من تمركز. احفظ ما تكتبه ثم حدّث الصفحة.</span>
      <button className="button primary" onClick={() => location.reload()}>تحديث الصفحة</button>
      <button className="button" onClick={() => setLater(true)}>لاحقاً</button>
    </div>
  );
}
