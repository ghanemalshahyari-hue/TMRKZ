import { screenLog } from './lib/screenWatchStart'; // the empty-screen log starts before the rest of the application
import './lib/theme'; // sets the colours before anything is painted
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import './styles/fonts.css';
import 'leaflet/dist/leaflet.css';
import './styles/prototype.css';
import './styles/app.css';
import './styles/map.css';
import './styles/shell.css';
import './styles/theme.generated.css';
import './styles/theme.css';
import { App } from './App';
import { ScreenWatch } from './components/ScreenWatch';
import { WaitingPage } from './components/WaitingPage';

// a page open across a rebuild asks for script files the new build no longer has: reload once onto the new build (the session
// and the address are kept); at most once a minute, so a real outage does not loop
window.addEventListener('vite:preloadError', (e) => {
  try {
    const last = Number(sessionStorage.getItem('tmrkz-reloaded-at') ?? 0);
    if (Date.now() - last < 60_000) return;
    sessionStorage.setItem('tmrkz-reloaded-at', String(Date.now()));
  } catch {
    return;
  }
  e.preventDefault();
  location.reload();
});

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);

// «لم تظهر هذه الشاشة» in a root of its own: it still opens when the application's own tree has failed or never filled
const watchHost = document.createElement('div');
watchHost.id = 'screen-watch-root';
document.body.appendChild(watchHost);
createRoot(watchHost).render(<ScreenWatch log={screenLog} />);

// «جارٍ تحديث تمركز» over whatever is open while the server does not answer (ADR-161); beside the application, which stays as it was
const waitingHost = document.createElement('div');
document.body.appendChild(waitingHost);
createRoot(waitingHost).render(<WaitingPage />);
