import { useEffect, useMemo, useRef, useState } from 'react';
import { counted, since } from '../../lib/ago';
import { useApp } from '../../lib/app';
import { fullDate, todayDubai } from '../../lib/dates';
import {
  ACTION_LABEL, NO_SEARCH, TABS, TYPE_OPTIONS, applySearch, figures, firstTab, inTab, ordered, pendingSearch, quickRange, searching, unitsWithRequests,
  type BoardItem, type BoardTab, type Search,
} from '../../lib/requestsBoard';
import { EXCEEDS_CHIP } from '../../lib/workspace';
import { flatSource } from '../tree/tree';
import { UnitTree } from '../tree/UnitTree';
import { Icon } from '../ui';

const requestsCount = (n: number) => counted(n, 'طلب واحد', 'طلبان', 'طلبات', 'طلباً');

/** What the list shows, kept by the page so that opening a request and coming back finds the same tab and the same search. */
export function useBoard(items: BoardItem[] | null) {
  const app = useApp();
  const [chosen, setTab] = useState<BoardTab | null>(null);
  const [search, setSearch] = useState<Search>(NO_SEARCH);
  const tab = chosen ?? firstTab(items ?? []);
  const found = useMemo(() => applySearch(items ?? [], search, app.orgs), [items, search, app.orgs]);
  const shown = useMemo(() => ordered(inTab(found, tab), tab), [found, tab]);
  return { items, tab, setTab, search, setSearch, found, shown };
}
export type Board = ReturnType<typeof useBoard>;

/** «الوحدات»: only the units that have requests, each with how many; nothing changes in the list before «تطبيق» and «بحث». */
function UnitPicker({ items, value, sub, onChange }: { items: BoardItem[]; value: string[]; sub: boolean; onChange: (units: string[], sub: boolean) => void }) {
  const app = useApp();
  const [open, setOpen] = useState(false);
  const [ticked, setTicked] = useState<string[]>(value);
  const [under, setUnder] = useState(sub);
  const box = useRef<HTMLDivElement>(null);
  const units = useMemo(() => unitsWithRequests(items, app.orgs), [items, app.orgs]);
  const tree = useMemo(() => flatSource(units), [units]);
  const set = useMemo(() => new Set(ticked), [ticked]);
  useEffect(() => {
    setTicked(value);
    setUnder(sub);
  }, [value, sub, open]);
  useEffect(() => {
    if (!open) return;
    const away = (e: MouseEvent) => !box.current?.contains(e.target as Node) && setOpen(false);
    const esc = (e: KeyboardEvent) => e.key === 'Escape' && setOpen(false);
    document.addEventListener('mousedown', away);
    document.addEventListener('keydown', esc);
    return () => (document.removeEventListener('mousedown', away), document.removeEventListener('keydown', esc));
  }, [open]);
  const label = !value.length ? 'كل الوحدات' : value.length === 1 ? units.find((u) => u.id === value[0])?.name ?? 'وحدة واحدة' : counted(value.length, '', 'وحدتان', 'وحدات', 'وحدة');
  return (
    <div className="rb-units" ref={box}>
      <button type="button" className="rb-input rb-units-btn" aria-expanded={open} aria-label="الوحدات" onClick={() => setOpen(!open)} data-testid="board-units">
        <span>{label}</span><Icon name="chevron" />
      </button>
      {open && (
        <div className="rb-units-panel" role="dialog" aria-label="اختيار الوحدات">
          <p className="rb-hint">الوحدات التي لها طلبات فقط.</p>
          <div style={{ ['--ut-max-height' as string]: '260px' }}>
            <UnitTree source={tree} label="الوحدات التي لها طلبات" search="اكتب اسم الوحدة…" searchLabel="بحث عن وحدة" checked={set}
              onCheck={(u) => setTicked(set.has(u.id) ? ticked.filter((x) => x !== u.id) : [...ticked, u.id])}
              initialOpen={units.length <= 60 ? units.map((u) => u.id) : []} openSingleRoot
              tags={(u) => (u.count ? <em className="ut-tag">{requestsCount(u.count)}</em> : null)} empty="لا توجد وحدات لها طلبات." />
          </div>
          <label className="rb-check"><input type="checkbox" checked={under} onChange={(e) => setUnder(e.target.checked)} /> مع الوحدات التابعة لها</label>
          <div className="rb-units-acts">
            <button type="button" className="button primary compact" onClick={() => (onChange(ticked, under), setOpen(false))} data-testid="board-units-apply">تطبيق</button>
            <button type="button" className="button compact" onClick={() => setTicked([])}>مسح</button>
          </div>
        </div>
      )}
    </div>
  );
}

/** The search as in «تنقل»: writing and choosing only fill the form; «بحث» or Enter applies everything together, once. */
function SearchBar({ board }: { board: Board }) {
  const { search, setSearch } = board;
  const [form, setForm] = useState<Search>(search);
  const [more, setMore] = useState(() => !!(search.type || search.from || search.to || search.units.length));
  useEffect(() => setForm(search), [search]);
  const set = (p: Partial<Search>) => setForm((f) => ({ ...f, ...p }));
  const pending = pendingSearch(form, search);
  const today = todayDubai();
  const extra = [search.type, search.from || search.to, search.units.length].filter(Boolean).length;
  return (
    <form className="rb-search" role="search" aria-label="بحث في الطلبات" onSubmit={(e) => (e.preventDefault(), setSearch(form))}>
      <div className="rb-search-row">
        <input className="rb-input" type="search" aria-label="بحث في الطلبات" placeholder="رقم الطلب أو الوحدة أو مقدم الطلب" value={form.q} onChange={(e) => set({ q: e.target.value })} data-testid="board-q" />
        <button type="submit" className={'button compact' + (pending ? ' primary' : '')} data-testid="board-search">بحث</button>
      </div>
      <div className="rb-search-row rb-search-links">
        <button type="button" className="rb-link" aria-expanded={more} onClick={() => setMore(!more)} data-testid="board-more">
          {more ? 'إخفاء خيارات البحث' : 'بحث بالنوع والوحدة والتاريخ'}{!more && extra > 0 ? ` (${extra})` : ''}
        </button>
        {searching(search) && <button type="button" className="rb-link" onClick={() => setSearch(NO_SEARCH)} data-testid="board-clear">مسح البحث</button>}
      </div>
      {more && (
        <div className="rb-more">
          <label><span>نوع الطلب</span>
            <select className="rb-input" value={form.type} onChange={(e) => set({ type: e.target.value })} data-testid="board-type">
              <option value="">كل الأنواع</option>
              {TYPE_OPTIONS.filter((t) => t.key === form.type || board.items?.some((i) => i.type === t.key)).map((t) => <option key={t.key} value={t.key}>{t.label}</option>)}
            </select>
          </label>
          <div className="rb-field"><span>الوحدة</span>
            <UnitPicker items={board.items ?? []} value={form.units} sub={form.sub} onChange={(units, sub) => set({ units, sub })} />
          </div>
          <label><span>آخر تحديث من</span><input className="rb-input" type="date" value={form.from} max={form.to || undefined} onChange={(e) => set({ from: e.target.value })} /></label>
          <label><span>إلى</span><input className="rb-input" type="date" value={form.to} min={form.from || undefined} onChange={(e) => set({ to: e.target.value })} /></label>
          <div className="rb-quick" role="group" aria-label="مدة سريعة">
            {([['today', 'اليوم'], ['week', 'هذا الأسبوع'], ['month', 'هذا الشهر']] as const).map(([k, label]) => {
              const [a, b] = quickRange(k, today);
              const on = form.from === a && form.to === b;
              return <button key={k} type="button" aria-pressed={on} className={'rb-chip' + (on ? ' on' : '')} onClick={() => set(on ? { from: '', to: '' } : { from: a, to: b })}>{label}</button>;
            })}
          </div>
        </div>
      )}
      {pending && <p className="rb-pending" role="status">اضغط «بحث» لتطبيق ما كتبته أو اخترته.</p>}
    </form>
  );
}

/** One request, one clear row: what and whose, with whom it is now and since when, its stage, and the one thing to do. */
function Row({ item, chosen, onSelect, onAct }: { item: BoardItem; chosen: boolean; onSelect: () => void; onAct: () => void }) {
  const wait = item.tab !== 'done' && item.tab !== 'draft';
  return (
    <li className={'rb-row' + (chosen ? ' on' : '') + (item.tab === 'needs' ? ' needs' : '')} data-request={item.id} data-source={item.source}>
      <button type="button" className="rb-row-main" aria-current={chosen || undefined} onClick={onSelect}>
        <span className="rb-row-title"><b>{item.typeLabel}</b><span className={'pill ' + item.state.tone}><i className="dot" />{item.state.label}</span></span>
        <span className="rb-row-unit">{item.unit.name}</span>
        <span className="rb-row-sub"><bdi className="latin">{item.number}</bdi>{item.requester && <> · {item.requester}{item.mine ? ' (أنت)' : ''}</>}</span>
        {item.rejected && (item.rejected.by || item.rejected.reason) && (
          <span className="rb-row-now is-bad">
            {item.rejected.by && <b>رفضه {item.rejected.by}{item.rejected.stage ? ` (${item.rejected.stage})` : ''}</b>}
            {item.rejected.reason && <span>السبب: {item.rejected.reason}</span>}
          </span>
        )}
        {item.refusedParts.map((t) => <span key={t} className="rb-row-now is-bad"><b>رُفضت {t}</b></span>)}
        {wait && item.waiting && <span className="rb-row-now"><b>الآن {item.waiting}</b></span>}
        <span className="rb-row-sub">
          {wait ? since(item.since) : fullDate(item.since)}{item.stage && ` · المرحلة ${item.stage.no} من ${item.stage.count}`}
          {item.fyi && ' · للعلم'}
        </span>
        {item.stage && <span className="rb-progress" aria-hidden="true">{Array.from({ length: item.stage.count }, (_, i) => <i key={i} className={i + 1 < item.stage!.no ? 'done' : i + 1 === item.stage!.no ? 'now' : ''} />)}</span>}
        {item.exceeds && <span className="pill orange" data-exceeds>{EXCEEDS_CHIP}</span>}
      </button>
      <button type="button" className={'button compact rb-act' + (item.action === 'open' ? '' : ' primary')} onClick={onAct} data-act={item.action}>{ACTION_LABEL[item.action]}</button>
    </li>
  );
}

/**
 * The requests of «متابعة الطلبات» (owner, 28 Dec 2026; ADR-139): four tabs, a precise search, one row for each request with one
 * button. It stays beside the open request. No new request is made from here: this screen follows and decides.
 */
export function RequestsRail({ board, chosen, onSelect, onAct, error, accessHref, moreFacilities }: {
  board: Board;
  chosen: string | null;
  onSelect: (i: BoardItem) => void;
  onAct: (i: BoardItem) => void;
  error: string | null;
  accessHref: string | null;
  /** Facility requests beyond the newest ones gathered here: how many there are in all. */
  moreFacilities: number | null;
}) {
  const { items, tab, setTab, found, shown, search } = board;
  const elsewhere = TABS.filter((t) => t.key !== tab && found.some((i) => i.tab === t.key));
  return (
    <section className="rb-rail" aria-label="الطلبات" data-testid="requests-board">
      <div className="rb-tabs" role="tablist" aria-label="الطلبات حسب ما يلزم">
        {TABS.map((t) => (
          <button key={t.key} type="button" role="tab" aria-selected={tab === t.key} className={'rb-tab' + (tab === t.key ? ' on' : '')} onClick={() => setTab(t.key)} data-tab={t.key}>
            {t.label} <b>{items ? found.filter((i) => i.tab === t.key).length : '…'}</b>
          </button>
        ))}
      </div>
      <SearchBar board={board} />
      {error && <div className="rs-error" role="alert">{error}</div>}
      <ul className="rb-list" aria-busy={!items}>
        {!items && !error && <li className="rb-empty">جارٍ تحميل الطلبات…</li>}
        {items && !shown.length && (
          <li className="rb-empty">
            <p>{searching(search) ? 'لا يوجد هنا طلب يطابق البحث.' : TABS.find((t) => t.key === tab)!.empty}</p>
            {searching(search) && elsewhere.map((t) => (
              <button key={t.key} type="button" className="rb-link" onClick={() => setTab(t.key)}>{requestsCount(found.filter((i) => i.tab === t.key).length)} في «{t.label}»</button>
            ))}
          </li>
        )}
        {shown.map((i) => <Row key={i.key} item={i} chosen={i.key === chosen} onSelect={() => onSelect(i)} onAct={() => onAct(i)} />)}
      </ul>
      {(accessHref || moreFacilities) && (
        <div className="rb-foot">
          {moreFacilities && <a className="rb-link" href="#requests">كل طلبات المرافق والحجوزات ({moreFacilities})</a>}
          {accessHref && <a className="rb-link" href={accessHref} data-testid="access-requests-link">طلبات الصلاحيات</a>}
        </div>
      )}
    </section>
  );
}

/** The strip under the map: the requests now in the list, by where they stand. */
export function BoardFigures({ board }: { board: Board }) {
  return (
    <footer className="tz-posture-strip rb-figures" aria-label="أين تقف الطلبات">
      {figures(board.found).map((f) => <span key={f.key} data-figure={f.key}><b>{f.n}</b><small>{f.label}</small></span>)}
    </footer>
  );
}

/** The number of a part of an open request, the same on the map and in the details, so that a person follows it in order. */
export function No({ n }: { n: number }) {
  return <span className="rb-no" aria-hidden="true">{n}</span>;
}
