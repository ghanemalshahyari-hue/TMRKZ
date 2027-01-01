import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { api } from '../../api/client';
import type { RequestBoardChoices, RequestBoardCounts } from '../../api/types';
import { counted, since } from '../../lib/ago';
import { useApp } from '../../lib/app';
import { fullDate, todayDubai } from '../../lib/dates';
import {
  ACTION_LABEL, CHIPS, NO_SEARCH, TYPE_OPTIONS, ask, fromRow, numberPieces, pendingSearch, quickRange, searching, stateWords, unitsWithRequests,
  type BoardItem, type Chip, type Search, type Whose,
} from '../../lib/requestsBoard';
import { EXCEEDS_CHIP } from '../../lib/workspace';
import { flatSource } from '../tree/tree';
import { UnitTree } from '../tree/UnitTree';
import { Icon } from '../ui';

const requestsCount = (n: number) => counted(n, 'طلب واحد', 'طلبان', 'طلبات', 'طلباً');

const PAGE = 25;
const DRAFTS = 20;

/**
 * What the table shows: one page of what the server found among every request this person may see (ADR-173), kept by the page so
 * that opening a request and coming back finds the same search and the same place. `facilities`: with the facility requests.
 */
export function useBoard(facilities: boolean, revision: number, may: { edit: boolean; create: boolean }) {
  const [whose, setWhose] = useState<Whose>('all');
  const [chip, setChip] = useState<Chip>('all');
  const [search, setSearch] = useState<Search>(NO_SEARCH);
  const [page, setPage] = useState(1);
  const [got, setGot] = useState<{ shown: BoardItem[]; total: number; counts: RequestBoardCounts } | null>(null);
  const [drafts, setDrafts] = useState<{ items: BoardItem[]; total: number }>({ items: [], total: 0 });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(true);
  const { edit, create } = may;
  const rows = useCallback((l: Parameters<typeof fromRow>[0][]) => l.map((x) => fromRow(x, { edit, create })), [edit, create]);
  useEffect(() => {
    let live = true;
    setBusy(true);
    api.requestBoard({ ...ask(search, whose), facilities, chip, page: page - 1, size: PAGE })
      .then((p) => {
        if (!live) return;
        setError(null);
        // the last page emptied meanwhile: the one before it
        if (!p.items.length && p.total && page > 1) return setPage(Math.max(1, Math.ceil(p.total / PAGE)));
        setGot({ shown: rows(p.items), total: p.total, counts: p.counts });
      })
      .catch((e: Error) => live && setError(e.message))
      .finally(() => live && setBusy(false));
    return () => void (live = false);
  }, [whose, chip, search, page, facilities, revision, rows]);
  useEffect(() => {
    let live = true;
    api.requestBoard({ facilities, chip: 'drafts', size: DRAFTS }).then((p) => live && setDrafts({ items: rows(p.items), total: p.total })).catch(() => {});
    return () => void (live = false);
  }, [facilities, revision, rows]);
  /** What was cancelled, read when its fold is opened. */
  const cancelled = useCallback((at: number) => api.requestBoard({ ...ask(search, whose), facilities, chip: 'cancelled', page: at - 1, size: PAGE })
    .then((p) => ({ items: rows(p.items), total: p.total })), [search, whose, facilities, rows]);
  const first = <T,>(set: (v: T) => void) => (v: T) => (set(v), setPage(1));
  return {
    whose, setWhose: first(setWhose), chip, setChip: first(setChip), search, setSearch: first(setSearch), page, setPage, facilities, revision, error, busy,
    shown: got?.shown ?? null, total: got?.total ?? 0, counts: got?.counts ?? null, drafts, cancelled,
  };
}
export type Board = ReturnType<typeof useBoard>;

/** «الوحدات»: only the units that have requests, each with how many; nothing changes in the list before «تطبيق» and «بحث». */
function UnitPicker({ there, value, sub, onChange }: { there: RequestBoardChoices['units']; value: string[]; sub: boolean; onChange: (units: string[], sub: boolean) => void }) {
  const app = useApp();
  const [open, setOpen] = useState(false);
  const [ticked, setTicked] = useState<string[]>(value);
  const [under, setUnder] = useState(sub);
  const box = useRef<HTMLDivElement>(null);
  const units = useMemo(() => unitsWithRequests(there, app.orgs), [there, app.orgs]);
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
  const [more, setMore] = useState(() => !!(search.type || search.state || search.from || search.to || search.units.length));
  useEffect(() => setForm(search), [search]);
  const set = (p: Partial<Search>) => setForm((f) => ({ ...f, ...p }));
  const pending = pendingSearch(form, search);
  const today = todayDubai();
  // what there is to choose from is read when the choices are opened
  const [there, setThere] = useState<RequestBoardChoices>({ types: [], states: [], units: [] });
  useEffect(() => {
    if (more) api.requestBoardChoices(board.facilities).then(setThere).catch(() => {});
  }, [more, board.facilities, board.revision]);
  const states = stateWords(there.states);
  const extra = [search.type, search.state, search.from || search.to, search.units.length].filter(Boolean).length;
  return (
    <form className="rb-search" role="search" aria-label="بحث في الطلبات" onSubmit={(e) => (e.preventDefault(), setSearch(form))}>
      <div className="rb-search-row">
        <input className="rb-input" type="search" aria-label="بحث في الطلبات" placeholder="رقم الطلب أو الوحدة أو الموقع أو مقدم الطلب" value={form.q} onChange={(e) => set({ q: e.target.value })} data-testid="board-q" />
        <button type="submit" className={'button compact' + (pending ? ' primary' : '')} data-testid="board-search">بحث</button>
      </div>
      <div className="rb-code-search">
        <span>رقم الطلب:</span>
        <span className="rb-boxes" dir="ltr">
          <b>TMRKZ</b> –
          {([['year', 'السنة', 4, 'سنة رقم الطلب'], ['unitNo', 'رقم الوحدة', 9, 'رقم الوحدة في رقم الطلب'], ['seq', 'التسلسل', 5, 'تسلسل رقم الطلب']] as const).map(([k, hint, max, label], n) => (
            <span key={k} className="rb-box-in">{n > 0 && <i>–</i>}
              <input className={'rb-input rb-box is-' + k} inputMode="numeric" maxLength={max} autoComplete="off" aria-label={label} placeholder={hint} value={form[k]} onChange={(e) => set({ [k]: e.target.value })} data-testid={'board-no-' + k} />
            </span>
          ))}
        </span>
        <small>اكتب أي جزء: التسلسل وحده، أو رقم الوحدة مع التسلسل، أو السنة. الأصفار في البداية غير لازمة.</small>
      </div>
      <div className="rb-search-row rb-search-links">
        <button type="button" className="rb-link" aria-expanded={more} onClick={() => setMore(!more)} data-testid="board-more">
          {more ? 'إخفاء خيارات البحث' : 'بحث بالنوع والحالة والوحدة والتاريخ'}{!more && extra > 0 ? ` (${extra})` : ''}
        </button>
        {searching(search) && <button type="button" className="rb-link" onClick={() => setSearch(NO_SEARCH)} data-testid="board-clear">مسح البحث</button>}
      </div>
      {more && (
        <div className="rb-more">
          <label><span>نوع الطلب</span>
            <select className="rb-input" value={form.type} onChange={(e) => set({ type: e.target.value })} data-testid="board-type">
              <option value="">كل الأنواع</option>
              {TYPE_OPTIONS.filter((t) => t.key === form.type || there.types.includes(t.key)).map((t) => <option key={t.key} value={t.key}>{t.label}</option>)}
            </select>
          </label>
          <label><span>الحالة</span>
            <select className="rb-input" value={form.state} onChange={(e) => set({ state: e.target.value })} data-testid="board-state">
              <option value="">كل الحالات</option>
              {states.map((x) => <option key={x} value={x}>{x}</option>)}
            </select>
          </label>
          <div className="rb-field"><span>الوحدة</span>
            <UnitPicker there={there.units} value={form.units} sub={form.sub} onChange={(units, sub) => set({ units, sub })} />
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

const COLUMNS = ['رقم الطلب', 'النوع', 'الوحدة الطالبة', 'الوحدة الرئيسية', 'من ← إلى', 'الحالة', 'موقع الإجراء', 'مقدم الطلب', 'التاريخ', 'الإجراءات'];

/** The number of a request, broken between its parts and nowhere else when the column is narrow. */
function Number({ n }: { n: string }) {
  const [head, own] = numberPieces(n);
  return <bdi dir={head ? 'ltr' : undefined}>{head && <span className="rb-no-head">{head}</span>}<span className="rb-no-own">{own}</span></bdi>;
}

/** What was cancelled, folded under the table; opened by itself when the search finds nothing else. */
function Cancelled({ board, count, table }: { board: Board; count: number; table: (l: BoardItem[], label: string) => React.ReactNode }) {
  const alone = searching(board.search) && board.counts?.all === 0;
  const [open, setOpen] = useState(alone);
  const [at, setAt] = useState(1);
  const [got, setGot] = useState<{ items: BoardItem[]; total: number } | null>(null);
  const { cancelled, revision } = board;
  useEffect(() => (setOpen(alone), setAt(1)), [alone, board.search, board.whose]);
  useEffect(() => {
    let live = true;
    if (open) cancelled(at).then((g) => live && setGot(g)).catch(() => {});
    return () => void (live = false);
  }, [open, at, cancelled, revision]);
  return (
    <details className="rb-cancelled" data-testid="board-cancelled" open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
      <summary>الطلبات الملغاة ({count})</summary>
      {open && (got ? <><div className="rb-scroll">{table(got.items, 'الطلبات الملغاة')}</div><Pages at={at} total={got.total} go={setAt} /></> : <p className="rb-empty">جارٍ تحميل الطلبات…</p>)}
    </details>
  );
}

function Pages({ at, total, go, id }: { at: number; total: number; go: (n: number) => void; id?: string }) {
  const pages = Math.max(1, Math.ceil(total / PAGE));
  if (pages === 1) return null;
  return (
    <nav className="rb-pages" aria-label="الصفحات">
      {pages > 2 && <button type="button" className="button compact" disabled={at === 1} onClick={() => go(1)}>الأولى</button>}
      <button type="button" className="button compact" disabled={at === 1} onClick={() => go(at - 1)}>السابق</button>
      <span>صفحة {at.toLocaleString('en')} من {pages.toLocaleString('en')}</span>
      <button type="button" className="button compact" disabled={at >= pages} onClick={() => go(at + 1)} data-testid={id}>التالي</button>
      {pages > 2 && <button type="button" className="button compact" disabled={at >= pages} onClick={() => go(pages)}>الأخيرة</button>}
    </nav>
  );
}

/** One request, one row: what and whose, from where to where, its state, with whom it is now and since when, and what to press. */
function Row({ item: i, onOpen, onAct, onCancel }: { item: BoardItem; onOpen: () => void; onAct: () => void; onCancel: () => void }) {
  const wait = i.tab === 'needs' || i.tab === 'running';
  const cell = (n: number) => ({ 'data-label': COLUMNS[n] });
  return (
    <tr className={'rb-row' + (i.tab === 'needs' ? ' needs' : '')} data-request={i.id} data-source={i.source}>
      <td {...cell(0)}><button type="button" className="rb-link rb-code latin" onClick={onOpen}><Number n={i.number} /></button></td>
      <td {...cell(1)}>{i.typeLabel}{i.exceeds && <span className="pill orange" data-exceeds>{EXCEEDS_CHIP}</span>}{i.fyi && <small>للعلم</small>}</td>
      <td {...cell(2)}><b>{i.unit.name}</b></td>
      <td {...cell(3)}>{i.mainUnit || '—'}</td>
      <td {...cell(4)}>{i.from.length || i.to ? <span>{i.from.join('، ') || '—'} <span aria-label="إلى">←</span> {i.to ?? '—'}</span> : '—'}</td>
      <td {...cell(5)}>
        <span className={'pill ' + i.state.tone}><i className="dot" />{i.state.label}</span>
        {i.rejected?.reason && <small className="is-bad">{i.rejected.by ? i.rejected.by + ': ' : ''}{i.rejected.reason}</small>}
        {i.refusedParts.map((t) => <small key={t} className="is-bad">رُفضت {t}</small>)}
      </td>
      <td {...cell(6)}>
        {wait && i.waiting ? <><b className="rb-now-at">{i.waiting}</b><small>{since(i.since)}{i.stage && ` · المرحلة ${i.stage.no} من ${i.stage.count}`}</small></> : '—'}
      </td>
      <td {...cell(7)}>{i.requester ?? (i.mine ? 'أنت' : '—')}{i.requester && i.mine && <small>أنت</small>}</td>
      <td {...cell(8)}>{fullDate(i.createdAt)}</td>
      <td {...cell(9)}>
        <div className="rb-acts">
          <button type="button" className={'button compact' + (i.action === 'open' ? ' primary' : '')} onClick={onOpen} data-act="open">فتح</button>
          {i.action !== 'open' && <button type="button" className="button compact primary" onClick={onAct} data-act={i.action}>{ACTION_LABEL[i.action]}</button>}
          {i.cancel && <button type="button" className="button compact danger" onClick={onCancel} data-act="cancel">إلغاء</button>}
        </div>
      </td>
    </tr>
  );
}

/**
 * «متابعة الطلبات» as in «تنقل» (owner, 31 Dec 2026; ADR-172): one table the width of the page — whose requests, the counts as
 * buttons, a precise search, then a row for each request. «فتح» opens it whole, with its map. What was started and not sent stands
 * above; what was cancelled is folded under it.
 */
export function RequestsTable({ board, onOpen, onAct, onCancel, accessHref, scope }: {
  board: Board;
  onOpen: (i: BoardItem) => void;
  onAct: (i: BoardItem) => void;
  onCancel: (i: BoardItem) => void;
  accessHref: string | null;
  scope: string | null;
}) {
  const { whose, setWhose, chip, setChip, shown, total, counts, drafts, page, setPage, search, error, busy } = board;
  const table = (list: BoardItem[], label: string) => (
    <table className="rb-table" aria-label={label}>
      <thead><tr>{COLUMNS.map((c) => <th key={c} scope="col">{c}</th>)}</tr></thead>
      <tbody>{list.map((i) => <Row key={i.key} item={i} onOpen={() => onOpen(i)} onAct={() => onAct(i)} onCancel={() => onCancel(i)} />)}</tbody>
    </table>
  );
  return (
    <section className="rb-board" aria-label="الطلبات" data-testid="requests-board">
      <header className="rb-head">
        <div>
          <h2>متابعة الطلبات</h2>
          <p>{scope && <>نطاقك: <b>{scope}</b> · </>}{counts ? requestsCount(counts.all) || 'لا طلبات' : '…'}</p>
        </div>
        <div className="rb-tabs" role="tablist" aria-label="طلبات من">
          {([['all', 'كل الطلبات'], ['mine', 'طلباتي']] as const).map(([k, label]) => (
            <button key={k} type="button" role="tab" aria-selected={whose === k} className={'rb-tab' + (whose === k ? ' on' : '')} onClick={() => setWhose(k)} data-whose={k}>{label}</button>
          ))}
        </div>
      </header>
      <div className="rb-chips" role="group" aria-label="عرض">
        {CHIPS.map((c) => (
          <button key={c.key} type="button" className={'rb-chip' + (chip === c.key ? ' on' : '')} aria-pressed={chip === c.key} onClick={() => setChip(c.key)} data-chip={c.key}>
            {c.label} <b>{counts ? counts[c.key].toLocaleString('en') : '…'}</b>
          </button>
        ))}
      </div>
      <SearchBar board={board} />
      {error && <div className="rs-error" role="alert">{error}</div>}
      {drafts.total > 0 && !searching(search) && (
        <div className="rb-drafts" data-testid="board-drafts">
          <b>لم تكتمل — محفوظة تلقائياً ({drafts.total})</b>
          <ul>
            {drafts.items.map((i) => (
              <li key={i.key} data-request={i.id}>
                <span>{i.typeLabel} · {i.unit.name} · <small>{since(i.updatedAt)}</small></span>
                <button type="button" className="button compact" onClick={() => onAct(i)} data-act={i.action}>{i.action === 'edit' ? 'أكملها' : 'فتح'}</button>
              </li>
            ))}
          </ul>
        </div>
      )}
      <div className="rb-scroll" aria-busy={busy}>
        {!shown && !error && <p className="rb-empty">جارٍ تحميل الطلبات…</p>}
        {shown && !shown.length && <p className="rb-empty">{searching(search) || chip !== 'all' ? (counts?.cancelled ? 'لا يوجد طلب غير ملغى يطابق ما اخترته.' : 'لا يوجد طلب يطابق ما اخترته.') : 'لا توجد طلبات بعد.'}</p>}
        {shown && shown.length > 0 && table(shown, 'الطلبات')}
      </div>
      <Pages at={page} total={total} go={setPage} id="board-next" />
      {!!counts?.cancelled && <Cancelled board={board} count={counts.cancelled} table={table} />}
      {accessHref && <div className="rb-foot"><a className="rb-link" href={accessHref} data-testid="access-requests-link">طلبات الصلاحيات</a></div>}
    </section>
  );
}

/** The number of a part of an open request, the same on the map and in the details, so that a person follows it in order. */
export function No({ n }: { n: number }) {
  return <span className="rb-no" aria-hidden="true">{n}</span>;
}
