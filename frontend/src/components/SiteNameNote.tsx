import { useEffect, useState } from 'react';
import { api } from '../api/client';

/**
 * Says, while a site is named, that a registered site already has that name (owner, 28 Dec 2026). It never blocks the save: two
 * sites may rightly share a name. The server compares every site, also those outside the person's reach, and answers yes or no only.
 */
export function SiteNameNote({ name, except }: { name: string; except?: string }) {
  const [taken, setTaken] = useState(''); // the name found to be in use
  const asked = name.trim();
  useEffect(() => {
    if (asked.length < 2) return;
    const stop = new AbortController();
    const wait = setTimeout(() => {
      api.siteNameTaken(asked, except, stop.signal).then((r) => !stop.signal.aborted && setTaken(r.taken ? asked : '')).catch(() => {});
    }, 350);
    return () => (clearTimeout(wait), stop.abort());
  }, [asked, except]);
  if (!asked || taken !== asked) return null;
  return (
    <p className="site-name-note" role="status" data-testid="site-name-taken">
      يوجد موقع مسجل بالاسم نفسه. ميّز الاسم إن كان موقعاً آخر، أو تابع كما هو.
    </p>
  );
}
