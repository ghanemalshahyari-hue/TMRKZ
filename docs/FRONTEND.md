# MOVER frontend

React 19 + TypeScript + Vite single-page app in `frontend/`, Arabic RTL, served by nginx inside the isolated network.

## Visual fidelity

The approved prototype (`dist/prototype.html`, source `unified/`, identical to the hosted concept site apart from a host-injected
Cloudflare script) is the visual reference:

- `src/styles/prototype.css` is the prototype stylesheet **verbatim** — do not edit it. Additions live in `src/styles/app.css`.
- `src/icons.ts` holds the prototype's SVG icon fragments; `<Icon>` renders the same `<svg class="icon">` wrapper.
- The DOM structure and class names of each screen mirror the prototype's render functions (sidebar, header, map card,
  wizard, review desk, calendar, studios, permissions matrix, settings, audit).
- Font: Noto Kufi Arabic (OFL) served from `/fonts/noto-kufi-*.woff2` (ADR-154); map labels keep Noto Sans Arabic. Map: Leaflet 1.9.4 from npm with the local SVG
  basemap (from `GET /api/v1/map/context`; no fallback image — a missing package is stated, ADR-017).

## Offline / isolation

No CDN, web fonts, analytics or tile servers. The built bundle was scanned: the only `http(s)` strings are XML namespaces,
attribution anchor links (not fetched) and React error-doc URLs. nginx sends a CSP with no external origins
(`connect-src 'self'`). `/docs/` uses a separate CSP so the archived self-contained prototype can run, still with `connect-src 'none'`.

## Behaviour notes

- Identity, permissions and scope come from `GET /me`; screens are hidden with the prototype's "no access" card, but every
  rule is enforced by the server. Summary-only users see only the map, calendar and docs.
- Mutations send `X-Requested-With: mover`; submit/decision/close/execution/export send an `Idempotency-Key`
  (kept across a network failure so a retry replays instead of duplicating).
- Draft edits send `expectedVersion`; decisions send `expectedRevision`. `STALE_REVISION` and `RESERVATION_CONFLICT` are
  shown with explicit guidance.
- Counts and notifications use 30 s short polling through scoped endpoints, so revoked access stops updates immediately.
- Times are stored/sent as UTC and displayed in `Asia/Dubai`; period ends are exclusive.

## GIS workspace «مساحة التمركز» (ADR-017, ADR-025, ADR-029)

- `pages/StationingPage.tsx` (`#stationing`) is the only GIS screen: the organisation tree
  (`stationing/StationOrgTree.tsx`), the map (`map/MapCanvas.tsx`, `map/OrgSymbolLayer.tsx`) with the stationing layer
  chips, and the stationing panel (`stationing/StationingPanel.tsx`, `FootprintEditor.ts`). The retired «الخريطة
  والمرافق» (`#map`, former `pages/MapPage.tsx`) has no navigation entry and its route opens `#stationing`. Its merge
  into this page (ADR-029) was removed by owner decision on 2 Nov 2026; the facility components below are kept for the
  planned rebuild but are not on any screen now: `map/SiteDetailPanel.tsx`, `map/SiteActionMenu.tsx`,
  `map/BoundaryEditor.tsx`, `map/SiteMarkerEditor.tsx`, `map/MapAdmin.tsx` (imports, map packages), `map/MapPanels.tsx`
  (layers, legend, coverage; `BackgroundPanel` is used), `map/BrowseTrees.tsx` (`OrgTree` is used by the permission
  pickers). Review and calendar maps: `map/StaticMap.tsx`.
- `MapCanvas` draws only what the server returned: registered Polygon/MultiPolygon boundaries and markers. A site
  without a boundary keeps a dashed marker and «حدود غير مسجلة». Sites and zones (sub-sites) have their own panes,
  visibility, opacity and order. The view changes only on the user's own pan/zoom or an explicit fit (selection,
  «ملاءمة الاختيار»); data never moves the map.
- Viewport requests are debounced by the map (300 ms), the previous request is aborted and a late answer is ignored
  (sequence number). A failed refresh switches every colour to the neutral «تعذر التحديث» state.
- Every colour has a symbol and a name (`lib/mapState.ts`): متاح ✓, إشغال جزئي ◐, غير متاح ✕, قيد المراجعة ⏳, معتمد ✓,
  and the neutral state. Request badges appear only when the server says the role may see requests.
- A request started on the map opens `RequestWizard` as a drawer beside the map, prefilled from the selection; it can be
  minimised («تصغير والعودة للخريطة») and a later map selection is shown as a difference before it is applied.
- Leaflet-Geoman Free is loaded on demand (separate chunk) and attached to the existing map; the vertex table,
  coordinate entry, click-to-add, undo and start-over make dragging optional.
- The last map context (identifiers, period, view, background, layers — no data) is kept per person in
  `localStorage`, validated against the server on return and cleared at sign-out. `ScreenBoundary` keeps a screen
  failure from blanking the whole application.

## Commands

```bash
cd frontend
npm ci
npm run dev        # http://localhost:5173, proxies /api → http://localhost:8080
npm test           # vitest: date helpers, rule evaluator, API error parsing, CSV parsing
npm run build      # tsc -b && vite build → dist/
```

Docker (context = repository root): `docker build -f frontend/Dockerfile -t mover-frontend .` — the image listens on
port 80, proxies `/api/` to `http://backend:8080`, serves `/docs/` from the repository `docs/` folder and exposes `/healthz`.
`frontend/Dockerfile.dockerignore` keeps `node_modules`, `backend/` and `.git` out of the build context.
