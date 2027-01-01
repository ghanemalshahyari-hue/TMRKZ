import { personFacts, ranked } from '../../lib/people';
import { ThemeToggle } from '../ThemeToggle';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { api } from '../../api/client';
import type { Me, Notification, RestationingListItem } from '../../api/types';
import { useApp, type View } from '../../lib/app';
import { fullTime } from '../../lib/dates';
import { activeEntry, restriction, type NavLink } from '../../lib/navigation';
import { Icon } from '../ui';
import { rememberReturn } from '../../lib/returnContext';
import { startVisibilityPoll } from '../../lib/visibilityPoll';
import { BADGE, LOGO, LOGO_BOX, MARK_BOX, SMALL, WORD, WORD_BOX } from './brandArt.generated';

const POLL_MS = 30_000;

/** The TMRKZ mark (owner, 28 Dec 2026): a unit in its place, in the hexagon of his other applications. 48 px and less: the pin alone. */
export function BrandMark({ size = 34 }: { size?: number }) {
  return (
    <svg className="tz-mark" width={size} height={size} viewBox={MARK_BOX} aria-hidden="true"
      dangerouslySetInnerHTML={{ __html: size > 48 ? BADGE : SMALL }} />
  );
}

/** The whole logo: the badge, «تمركز», the divider and TMRKZ. The letters are outlines: the same in every browser. */
export function BrandLogo() {
  return <svg className="tz-logo" viewBox={LOGO_BOX} role="img" aria-label="تمركز TMRKZ" dangerouslySetInnerHTML={{ __html: LOGO }} />;
}

/**
 * The dark top bar of the operational shell (owner brief, §4): brand and workspace on the right, the five entries of
 * the reference, «المزيد» with every other page the person may open, search, notifications and the identity menu.
 * Links come from `primaryNav`/`moreNav`, which mirror the server's permissions; the server still decides every call.
 */
export function TopNavigation({ me, view, links, more, create, onLogout, navOpen, setNavOpen }: {
  me: Me;
  view: View;
  links: NavLink[];
  more: NavLink[];
  create?: { id: string; label: string; href: string; icon: string }[];
  onLogout: () => void;
  navOpen: boolean;
  setNavOpen: (o: boolean) => void;
}) {
  const app = useApp();
  // the two request ways share a view: the highlight follows the address, which changes without a change of view
  const [hash, setHash] = useState(typeof location !== 'undefined' ? location.hash : '');
  useEffect(() => {
    const on = () => setHash(location.hash);
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  const active = activeEntry(view, links, hash);
  const [moreOpen, setMoreOpen] = useState(false);
  const moreRef = useRef<HTMLDivElement>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const createRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const close = (e: MouseEvent) => createRef.current && !createRef.current.contains(e.target as Node) && setCreateOpen(false);
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, []);
  useEffect(() => setCreateOpen(false), [view]);
  useEffect(() => {
    const close = (e: MouseEvent) => moreRef.current && !moreRef.current.contains(e.target as Node) && setMoreOpen(false);
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, []);
  useEffect(() => setMoreOpen(false), [view]);
  // «المزيد» opens below the bar, but the bar clips what leaves it (it hides the items that do not fit): the menu is therefore
  // placed in the window, under its button, kept inside the window (owner report 25 Nov 2026: «the more tab is not working»)
  const moreBtn = useRef<HTMLButtonElement>(null);
  const [menuPos, setMenuPos] = useState<{ top: number; right?: number; left?: number; maxHeight: number } | null>(null);
  useEffect(() => {
    if (!moreOpen) return;
    const place = () => {
      const b = moreBtn.current?.getBoundingClientRect();
      if (!b) return;
      const W = window.innerWidth;
      const rtl = getComputedStyle(document.documentElement).direction === 'rtl';
      const top = b.bottom + 8;
      const maxHeight = Math.max(160, window.innerHeight - top - 12);
      setMenuPos(rtl ? { top, right: Math.max(8, Math.min(W - b.right, W - 268)), maxHeight }
        : { top, left: Math.max(8, Math.min(b.left, W - 268)), maxHeight });
    };
    place();
    window.addEventListener('resize', place);
    return () => window.removeEventListener('resize', place);
  }, [moreOpen]);

  const navRef = useRef<HTMLElement>(null);
  const [overflowStart, setOverflowStart] = useState(links.length);
  const overflowLinks = links.slice(overflowStart);
  const allMore = [...overflowLinks, ...more];
  // the page open now when it lives in «المزيد»: its name stands on the button, so the bar always says where one is (owner,
  // 29 Nov 2026: «if I click on the more, I don't know which page I opened»)
  const openInMore = overflowLinks.find((ol) => active === (ol.id ?? ol.view)) ?? (active === 'more' ? more.find((l) => l.view === view) : undefined);
  useEffect(() => {
    const nav = navRef.current;
    if (!nav) return;
    const GAP = 4;
    const compute = () => {
      const items = Array.from(nav.querySelectorAll<HTMLElement>(':scope > a[data-nav]'));
      if (!items.length) return;
      const all = Array.from(nav.querySelectorAll<HTMLElement>(':scope > *'));
      const saved = all.map(el => el.style.display);
      all.forEach(el => { el.style.display = ''; });
      const navW = nav.clientWidth;
      const itemW = items.map(el => el.offsetWidth);
      const moreEl = nav.querySelector<HTMLElement>('.tz-more');
      const moreW = moreEl ? moreEl.offsetWidth + GAP : 120;
      all.forEach((el, i) => { el.style.display = saved[i]; });
      let total = 0, cut = items.length;
      if (more.length === 0) {
        for (const w of itemW) total += w + GAP;
        if (total <= navW) { setOverflowStart(items.length); return; }
      }
      total = 0;
      for (let i = 0; i < itemW.length; i++) {
        total += itemW[i] + GAP;
        if (total + moreW > navW) { cut = i; break; }
      }
      setOverflowStart(cut);
    };
    compute();
    const ro = new ResizeObserver(compute);
    ro.observe(nav);
    return () => ro.disconnect();
    // the button of «المزيد» widens to the name of the page open in it, and a tab widens with its count: what fits is counted again
  }, [links.length, more.length, openInMore?.label, app.counts.tasks]);

  return (
    <header className="tz-top" role="banner">
      <button className="tz-icon-btn tz-burger" aria-label="فتح القائمة" aria-expanded={navOpen} onClick={() => setNavOpen(!navOpen)}>
        <Icon name="menu" />
      </button>
      <a className="tz-brand" href="#home" aria-label="TMRKZ — الرئيسية">
        <BrandMark size={40} />
        <svg className="tz-wordmark" viewBox={WORD_BOX} aria-hidden="true" dangerouslySetInnerHTML={{ __html: WORD }} />
      </a>
      <span className="tz-workspace" title="الجهة الحالية">
        <Icon name="building" />
        <span>{me.primaryOrg?.name ?? 'مساحة العمل'}</span>
      </span>
      <nav ref={navRef} id="navigation" className={'tz-nav' + (navOpen ? ' open' : '')} aria-label="القائمة الرئيسية">
        {links.map((l, i) => (
          <a key={l.id ?? l.view} data-nav={l.id ?? l.view} title={l.title ?? l.label} className={'nav-item tz-nav-item' + (active === (l.id ?? l.view) ? ' active' : '')} href={l.href ?? '#' + l.view} aria-current={active === (l.id ?? l.view) ? 'page' : undefined} style={!navOpen && i >= overflowStart ? { display: 'none' } : undefined}>
            <Icon name={l.icon} />
            <span>{l.label}</span>
            {(l.view === 'review' || l.view === 'accessInbox') && app.counts.tasks > 0 && <span className="tz-count" data-testid="nav-waiting" aria-label={app.counts.tasks + ' بانتظار قرارك'}>{app.counts.tasks}</span>}
          </a>
        ))}
        <div className="tz-more" ref={moreRef} style={allMore.length === 0 ? { display: 'none' } : undefined}>
          <button ref={moreBtn} className={'nav-item tz-nav-item' + (active === 'more' || overflowLinks.some(ol => active === (ol.id ?? ol.view)) ? ' active' : '')} aria-haspopup="menu" aria-expanded={moreOpen} onClick={() => setMoreOpen((o) => !o)}
            data-testid="more-button" title={openInMore ? 'المزيد — الصفحة المفتوحة: ' + openInMore.label : 'المزيد'}>
            <Icon name={openInMore ? openInMore.icon : 'grid'} />
            <span>{openInMore ? openInMore.label : 'المزيد'}</span>
            <Icon name="chevron" />
          </button>
          {(moreOpen || navOpen) && (
            <div className="tz-menu" role="menu" data-testid="more-menu"
              style={!navOpen && menuPos ? { position: 'fixed', top: menuPos.top, right: menuPos.right, left: menuPos.left,
                maxHeight: menuPos.maxHeight, overflowY: 'auto' } : undefined}>
              {overflowLinks.map((l) => (
                <a key={l.id ?? l.view} role="menuitem" className={'tz-menu-item' + (active === (l.id ?? l.view) ? ' active' : '')} href={l.href ?? '#' + l.view}>
                  <Icon name={l.icon} />
                  <span>{l.label}</span>
                  {l.view === 'review' && app.counts.tasks > 0 && <span className="tz-count">{app.counts.tasks}</span>}
                </a>
              ))}
              {overflowLinks.length > 0 && more.length > 0 && <hr className="tz-menu-sep" />}
              {more.map((l) => (
                <a key={l.view} role="menuitem" className={'tz-menu-item' + (view === l.view ? ' active' : '')} href={'#' + l.view}>
                  <Icon name={l.icon} />
                  <span>{l.label}</span>
                  {l.view === 'review' && app.counts.tasks > 0 && <span className="tz-count">{app.counts.tasks}</span>}
                </a>
              ))}
              {app.can('CREATE') && (
                <button role="menuitem" className="tz-menu-item" onClick={() => app.openWizard({ origin: 'LIST', layout: 'dialog' })}>
                  <Icon name="plus" />
                  <span>طلب مرفق جديد</span>
                </button>
              )}
            </div>
          )}
        </div>
      </nav>
      <div className="tz-top-tools">
        {create && create.length > 0 && (
          <div className="tz-create" ref={createRef}>
            <button className="tz-create-btn" aria-haspopup="menu" aria-expanded={createOpen} onClick={() => setCreateOpen((o) => !o)} data-testid="create-menu-btn">
              <Icon name="plus" />
              <span>إنشاء</span>
            </button>
            {createOpen && (
              <div className="tz-menu tz-create-menu" role="menu" data-testid="create-menu">
                {create.map((c) => (
                  <a key={c.id} role="menuitem" className="tz-menu-item" href={c.href} onClick={() => { rememberReturn(location.hash || '#home'); setCreateOpen(false); }}>
                    <Icon name={c.icon} />
                    <span>{c.label}</span>
                  </a>
                ))}
              </div>
            )}
          </div>
        )}
        <GlobalSearch />
        <Notifications />
        <IdentityMenu me={me} onLogout={onLogout} />
      </div>
    </header>
  );
}

type Hit = { kind: 'unit' | 'site' | 'request'; id: string; title: string; sub: string };

/**
 * Search across the units, sites and re-stationing requests this person can already see (the lists the server returned
 * to them); choosing a result opens its page.
 */
function GlobalSearch() {
  const app = useApp();
  const [q, setQ] = useState('');
  const [open, setOpen] = useState(false);
  const [requests, setRequests] = useState<RestationingListItem[]>([]);
  const box = useRef<HTMLDivElement>(null);
  const canRequests = !restriction('restationing', app.can, app.summaryOnly);
  useEffect(() => {
    // asked of the server as it is typed: any request of any year, by any part of its number (ADR-173)
    if (!open || !canRequests || q.trim().length < 2) return setRequests([]);
    let live = true;
    const wait = setTimeout(() => {
      Promise.all((['all', 'cancelled'] as const).map((chip) => api.requestBoard({ q: q.trim(), chip, size: 5 })))
        .then((l) => live && setRequests(l.flatMap((p) => p.items).flatMap((i) => (i.source === 'stationing' ? [i.request] : [])).slice(0, 5)))
        .catch(() => live && setRequests([]));
    }, 250);
    return () => (void (live = false), clearTimeout(wait));
  }, [open, q, canRequests]);
  useEffect(() => {
    const close = (e: MouseEvent) => box.current && !box.current.contains(e.target as Node) && setOpen(false);
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, []);
  // Ctrl+K puts the cursor in the search from any page
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!(e.ctrlKey || e.metaKey) || e.code !== 'KeyK' || document.querySelector('dialog[open]')) return;
      e.preventDefault();
      box.current?.querySelector('input')?.focus();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);
  const hits = useMemo<Hit[]>(() => {
    const t = q.trim().toLowerCase();
    if (t.length < 2) return [];
    const has = (...s: (string | undefined)[]) => s.some((x) => x?.toLowerCase().includes(t));
    return [
      ...requests.map((r) => ({ kind: 'request' as const, id: r.id, title: r.number, sub: r.requestingUnit.name })),
      ...app.orgs.filter((o) => has(o.name, o.code)).slice(0, 5).map((o) => ({ kind: 'unit' as const, id: o.id, title: o.name, sub: app.orgs.find((x) => x.id === o.parentId)?.name ?? '' })),
      ...app.sites.filter((s) => has(s.name, s.code)).slice(0, 5).map((s) => ({ kind: 'site' as const, id: s.id, title: s.name, sub: s.kind ?? '' })),
    ];
  }, [q, requests, app.orgs, app.sites]);
  const go = (h: Hit) => {
    setOpen(false);
    setQ('');
    if (h.kind === 'request') location.hash = 'restationing/' + h.id;
    else if (h.kind === 'site') {
      app.setSelectedSiteId(h.id);
      location.hash = 'stationing/site/' + h.id;
    } else location.hash = 'org/' + h.id;
  };
  const KIND = { request: 'طلب', unit: 'وحدة', site: 'موقع' };
  return (
    <div className="tz-search" ref={box} title="البحث (Ctrl+K)">
      <Icon name="search" />
      <input
        type="search"
        placeholder="البحث في الوحدات والمواقع والطلبات…"
        aria-label="البحث في الوحدات والمواقع والطلبات"
        value={q}
        onFocus={() => setOpen(true)}
        onChange={(e) => (setQ(e.target.value), setOpen(true))}
        onKeyDown={(e) => e.key === 'Enter' && hits[0] && go(hits[0])}
      />
      {open && q.trim().length >= 2 && (
        <div className="tz-pop tz-search-pop" role="listbox">
          {hits.length === 0 && <p className="tz-muted">لا نتائج ضمن ما تراه.</p>}
          {hits.map((h) => (
            <button key={h.kind + h.id} role="option" className="tz-hit" onClick={() => go(h)}>
              <span className="tz-hit-kind">{KIND[h.kind]}</span>
              <b>{h.title}</b>
              {h.sub && <small>{h.sub}</small>}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

function Notifications() {
  const [items, setItems] = useState<Notification[]>([]);
  const [open, setOpen] = useState(false);
  const load = useCallback(() => {
    api
      .notifications()
      .then(setItems)
      .catch(() => setItems([]));
  }, []);
  // a tab in the background asks nothing; it refreshes once when it comes back to the front
  useEffect(() => startVisibilityPoll({ load, intervalMs: POLL_MS }), [load]);
  // a page opened by any way — the bell, the home page, a list — reads the notifications that point to it (owner, 29 Nov 2026)
  useEffect(() => {
    const onHash = () => {
      const h = location.hash.split('?')[0];
      if (/^#[A-Za-z]{1,40}(\/[a-z]{1,20})?\/[0-9a-f-]{36}$/.test(h)) api.markLinkRead(h).then(load, () => undefined);
    };
    onHash();
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, [load]);
  const unread = items.filter((n) => !n.readAt).length;
  const act = (what: () => Promise<void>) => what().then(load, () => undefined);
  const read = async (n: Notification) => {
    if (!n.readAt) {
      try {
        await api.markRead(n.id);
      } catch {
        /* ignore */
      }
      load();
    }
    // a notification with a page of its own (a support case, V35) opens it; a request's opens the request list
    if (n.link) {
      setOpen(false);
      location.hash = n.link;
    } else if (n.requestId) {
      setOpen(false);
      location.hash = 'requests';
    }
  };
  return (
    <div className="notif-wrap">
      <ThemeToggle />
      <a className="tz-icon-btn" href="#support" aria-label="مركز الدعم" title="مركز الدعم" data-testid="help-button">
        <Icon name="help" />
      </a>
      <button className="tz-icon-btn" aria-label={'الإشعارات' + (unread ? ' — ' + unread + ' غير مقروءة' : '')} onClick={() => setOpen((o) => !o)}>
        <Icon name="bell" />
        {unread > 0 && <span className="notif-badge">{unread}</span>}
      </button>
      {open && (
        <div className="tz-pop notif-pop" role="dialog" aria-label="الإشعارات">
          <div className="tz-pop-head">
            <h3>الإشعارات</h3>
            <span className="tz-chip">{items.length}</span>
          </div>
          {items.length > 0 && (
            <div className="notif-actions">
              <button type="button" className="button compact" disabled={unread === 0} data-testid="notif-read-all" onClick={() => act(api.markAllRead)}>تعليم الكل كمقروء</button>
              <button type="button" className="button compact" data-testid="notif-clear" onClick={() => act(api.clearNotifications)}>مسح الكل</button>
            </div>
          )}
          {items.length ? (
            items.slice(0, 20).map((n) => (
              <div key={n.id} className="notif-row">
                <button className={'notif-item ' + (n.readAt ? '' : 'unread')} onClick={() => read(n)}>
                  <b>{n.title}</b>
                  {n.body.startsWith('#restationing/') ? <small><a href={n.body.split(' ')[0]}>فتح الطلب</a>{n.body.includes(' — ') ? ' — ' + n.body.split(' — ').slice(1).join(' — ') : ''}</small> : <small>{n.body}</small>}
                  <small className="tz-muted">{fullTime(n.createdAt)}</small>
                </button>
                <button type="button" className="notif-remove" aria-label={'إزالة: ' + n.title} title="إزالة" onClick={() => act(() => api.removeNotification(n.id))}>✕</button>
              </div>
            ))
          ) : (
            <p className="tz-muted">لا توجد إشعارات.</p>
          )}
        </div>
      )}
    </div>
  );
}

/** The signed-in identity and logout (which also ends the identity provider's session). */
function IdentityMenu({ me, onLogout }: { me: Me; onLogout: () => void }) {
  const app = useApp();
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const close = (e: MouseEvent) => box.current && !box.current.contains(e.target as Node) && setOpen(false);
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, []);
  return (
    <div className="tz-identity" ref={box}>
      <button className="tz-avatar-btn" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((o) => !o)} title={ranked({ name: me.displayName, rank: me.who?.rank })}>
        <span className="avatar" id="roleAvatar">{me.initials}</span>
        <span className="tz-identity-text">
          <b className="identity-name">{ranked({ name: me.displayName, rank: me.who?.rank })}</b>
          <small>{me.primaryRole?.name ?? 'المستخدم'}</small>
        </span>
      </button>
      {open && (
        <div className="tz-pop tz-identity-pop" role="menu">
          <b>{ranked({ name: me.displayName, rank: me.who?.rank })}</b>
          {me.who && personFacts(me.who) && <small data-testid="identity-facts">{personFacts(me.who)}</small>}
          <small>{me.primaryRole?.name ?? 'المستخدم'}</small>
          {me.primaryOrg && <small>{me.primaryOrg.name}</small>}
          <small className="tz-muted">المنطقة الزمنية: {me.timezone}</small>
          {!restriction('docs', app.can, app.summaryOnly) && (
            <a role="menuitem" className="tz-menu-item" href="#docs" onClick={() => setOpen(false)}>
              <Icon name="download" />
              <span>التوثيق والتشغيل</span>
            </a>
          )}
          <button role="menuitem" className="tz-menu-item danger" onClick={onLogout}>
            <Icon name="logout" />
            <span>خروج</span>
          </button>
        </div>
      )}
    </div>
  );
}
