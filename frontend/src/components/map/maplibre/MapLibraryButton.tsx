import { useEffect, useRef, useState } from 'react';
import { Icon } from '../../ui';
import { drawn, setMapChoice, useMapChoice, type LibraryMap } from './library';

/** «الخرائط»: the published maps on this map — one background, and any layers over it (ADR-155). Shown only when there is one. */
export function MapLibraryButton({ maps, beside, show }: { maps: LibraryMap[]; beside: boolean; show: (bounds: [number, number, number, number]) => void }) {
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  const choice = useMapChoice();
  const now = drawn(maps, choice);
  const bases = maps.filter((m) => m.role === 'BASE');
  const over = maps.filter((m) => m.role === 'OVERLAY');
  useEffect(() => {
    if (!open) return;
    const away = (e: Event) => {
      if (!box.current?.contains(e.target as Node)) setOpen(false);
    };
    const key = (e: KeyboardEvent) => e.key === 'Escape' && setOpen(false);
    document.addEventListener('pointerdown', away, true);
    document.addEventListener('keydown', key);
    return () => {
      document.removeEventListener('pointerdown', away, true);
      document.removeEventListener('keydown', key);
    };
  }, [open]);
  const goTo = (m: LibraryMap) =>
    m.bounds && (
      <button type="button" className="ml-library-go" title="الانتقال إلى مكان الخريطة" aria-label={'الانتقال إلى مكان «' + m.name + '»'} onClick={() => show(m.bounds!)}>
        <Icon name="target" />
      </button>
    );
  return (
    <div className={'ml-library' + (beside ? ' beside' : '')} ref={box}>
      <button type="button" className="ml-library-button" aria-expanded={open} onClick={() => setOpen((o) => !o)} data-testid="map-library-button">
        <Icon name="layers" /> الخرائط
      </button>
      {open && (
        <div className="ml-library-panel" role="group" aria-label="الخرائط المنشورة" data-testid="map-library-panel">
          {bases.length > 0 && (
            <>
              <b>خلفية الخريطة</b>
              <label>
                <input type="radio" name="ml-library-base" checked={!now.base} onChange={() => setMapChoice({ ...choice, base: null })} /> <span>الخلفية المعتادة</span>
              </label>
              {bases.map((m) => (
                <div className="ml-library-row" key={m.id}>
                  <label>
                    <input type="radio" name="ml-library-base" checked={now.base?.id === m.id} onChange={() => setMapChoice({ ...choice, base: m.id })} /> <span>{m.name}</span>
                  </label>
                  {goTo(m)}
                </div>
              ))}
            </>
          )}
          {over.length > 0 && (
            <>
              <b>فوق الخلفية</b>
              {over.map((m) => (
                <div className="ml-library-row" key={m.id}>
                  <label>
                    <input type="checkbox" checked={now.over.includes(m)} onChange={(e) => setMapChoice({ ...choice, over: { ...choice.over, [m.id]: e.target.checked } })} />{' '}
                    {m.kind === 'FEATURES' && <i style={{ background: m.colour }} />}
                    <span>{m.name}</span>
                  </label>
                  {goTo(m)}
                </div>
              ))}
            </>
          )}
        </div>
      )}
    </div>
  );
}
