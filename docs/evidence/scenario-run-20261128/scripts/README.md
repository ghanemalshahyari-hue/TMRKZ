# Scenario run of 28 Nov 2026 — scripts and raw results

The report is [`../report.html`](../report.html). The decisions it leaves to the owner are recorded in ADR-112
(`docs/ARCHITECTURE_DECISIONS.md`). Everything here works on the home installation at `http://localhost:8088`, with
TMRKZ's own directory and the Oracle sandbox `HR_AI` (fictional people only).

These scripts create real requests, sites and grants. Run them only on a test installation, and run the wipe afterwards.

## Prerequisites

- `.env` and `ops/local/.generated/directory-test-password` (both git-ignored). The scripts read passwords only from these files.
- `tests/acceptance/node_modules` (playwright-core) and Microsoft Edge, for the map scripts.
- After a reset, appoint the role holders first. Nobody may ask for these roles, and `admin` cannot decide access requests:
  «معتمد طلبات الصلاحية», then «المعتمد النهائي» and «معتمد عمليات الوحدة» per branch, then «مقدم الطلب» per unit.

## Order

| Script | What it does |
| --- | --- |
| `phase1-sites.mjs` | The admin registers three sites with their unit's initial stationing («موقع جديد»). |
| `phase2-first-signin.mjs` | Shows first sign-in from the directory: unit, level, rank and position from Oracle, with no access. |
| `phase3a-grants-and-asks.mjs`, `phase3b-decide-access.mjs` | Admin appointments, people asking for roles, access decisions. |
| `phase4-visibility.mjs before` | What each person sees and may request, by level. |
| `phase5*.mjs`, `phase6d`, `phase7*.mjs` | Three deployment-area requests through level 8, level 7, unit operations and final. |
| `phase6a-branch-requester.mjs` | The server refuses a request that overlaps occupied ground. |
| `phase6b-occupied-ui.mjs`, `phase6c-drag-ui.mjs` | Occupied ground shown in red in Edge; drop and drag onto it refused, free ground accepted. |
| `phase4-visibility.mjs after` | Visibility once the requests are active. |
| `ui-shots.mjs`, `build-report.mjs` | Screenshots, then the HTML report from `results.json` and `state.json`. |

`lib.mjs` (sign-in, API session, `check()`), `ui.mjs` (Edge and the live MapLibre map), `flow.mjs` and `route-waiting.mjs`
are helpers. `results.json` holds the 180 checks of the run; `state.json` holds the people, sites and requests it used.
Those ids were removed by the wipe.

## `reset/`

- `wipe-keep-units.sql` (PostgreSQL, one transaction) keeps the units, configuration, access offers and audit log, and deletes everything else.
- `ora-generate-300k.sql` (Oracle sandbox, fixed seed) replaces the `HR_AI` people with 300,000 fictional people. It keeps `*_BAK_20261128` copies.
- `ora-export.sql` exports the Oracle people, and `build-ldif.py` turns them into accounts for TMRKZ's own directory (about 90% of the people get one).
