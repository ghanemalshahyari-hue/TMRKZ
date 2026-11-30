# ADR-131, traceability and status for the VM's empty pages (Edge 105) and the lost https certificate (30 Nov 2026).
#   python -I docs/evidence/edge105-empty-20261130/docs-append.py
import io


def append(path, text):
    s = io.open(path, encoding='utf-8', newline='').read().rstrip('\r\n')
    io.open(path, 'w', encoding='utf-8', newline='').write(s + '\n' + text)


append('docs/ARCHITECTURE_DECISIONS.md', '''
## ADR-131 The screens work in Edge 105; updates never touch the https certificate (30 Nov 2026)

**Owner (30 Nov).** «still I get empty pages like before» on the VM — the top bar only, also after the update and Ctrl+F5.

**Finding.**
- The VM's users browse with **Edge 105** (proxy log). `shell.css` (ADR-110) gave the shell `height: calc(100vh / var(--page-zoom))`
  then `height: calc(100dvh / var(--page-zoom))`. `dvh` exists from Chromium 108; with `var()` in the declaration an unknown unit is
  not skipped at parse time but makes the value invalid at computed time, so the height became `auto` and `.tz-main` (flex `1 1 0`)
  collapsed to 0 px on the full-height screens (home, requests, sites, posture, site setup) — the text was there, clipped, so the
  empty-screen panel (ADR-127) stayed quiet. Reproduced on :8088 by forcing that height (`docs/evidence/edge105-empty-20261130/`).
- `nginx -t` in the https proxy failed: `ops/tls/private` was empty. The certificate folder (the default `TMRKZ_TLS_DIR`) was protected
  neither in `managed-paths.conf` nor in the worker's `PROTECTED_CORE`, so the browser update of 27 Nov listed the certificate and key as
  deleted files and removed them (backed up under `backups/updates/…/before/ops/tls/private`); the proxy ran on the copy in memory.

**Decision.**
- The two `dvh` declarations live inside `@supports (height: 100dvh)`; a browser without `dvh` keeps the `vh` height. Any new unit or
  feature combined with `var()` in one declaration is guarded the same way.
- The empty-screen panel counts only text inside the visible part of the content area, so a content area squeezed to nothing opens
  «لم تظهر هذه الشاشة» too.
- `ops/tls/private/**` is protected in `managed-paths.conf` and in `UpdateWorker.PROTECTED_CORE`: no update writes or deletes it.
- VM checks, read-only unless stated: `ops/vm/page-check.sh` (release, web build, page and every script file served, new or old build,
  map), `ops/vm/proxy-check.sh` (why the proxy is unhealthy, the page through https), `ops/vm/tls-restore.sh` (restores a saved
  certificate only when unexpired, for this name and matching its key; missing generated files only; proxy restarted only then).

**On the VM (30 Nov, by the owner with these commands).** The certificate was put back — the same certificate the proxy served
(fingerprint EB:8A:36…4F:44, CN webapps.mil.dir, to 7 Dec 2029); the proxy restarted healthy; the protection line was added to the VM's
`managed-paths.conf`; the `shell.css` change was given as a `sed` that yields the repository's bytes.

**Evidence.** Edge on :8088: forcing the Edge 105 height reproduces 2.png (content 0 px, text 830 characters, no panel); after the fix
the normal home is unchanged (889 px) and the forced collapse opens the panel; `screenWatch.test.ts` (visible part); the worker compiled;
the `sed` patches compared byte for byte with the repository.
''')

append('docs/TRACEABILITY.md', '''| FIX-EDGE105-HEIGHT (ADR-131, owner 30 Nov 2026) | Full-height screens keep their height in browsers without `dvh` (Edge 105): `dvh` only inside `@supports` (`shell.css`) | Edge on :8088 with the Edge 105 height forced (before: 0 px; after: panel); `docs/evidence/edge105-empty-20261130/` |
| FIX-PANEL-VISIBLE-TEXT (ADR-131) | «لم تظهر هذه الشاشة» counts only text inside the visible part of the content area (`screenWatch.visiblePart`, `hasVisibleText`) | `screenWatch.test.ts`; forced collapse opens the panel |
| FIX-TLS-PROTECTED (ADR-131) | Updates never write or delete `ops/tls/private/**` (`managed-paths.conf`, `UpdateWorker.PROTECTED_CORE`) | worker compiled; VM incident 27–30 Nov (certificate restored, proxy healthy) |
| OPS-VM-CHECKS (ADR-131) | VM checks for an empty page and the https entry point, and a guarded certificate restore (`ops/vm/page-check.sh`, `proxy-check.sh`, `tls-restore.sh`) | run on the VM 30 Nov; `sh -n` |
''')

append('docs/STATUS.md', '''
## Empty pages on the VM: Edge 105; the https certificate restored and protected (30 Nov 2026; owner; ADR-131)
- **Cause of the empty pages:** the VM's users browse with Edge 105, which has no `dvh`; combined with `var()` the shell's height became
  `auto` and the content area under the top bar collapsed to 0 px on home, requests, sites, posture and site setup. Fixed with
  `@supports`; the empty-screen panel now also opens for a squeezed content area. Given to the owner as a `sed` for the VM
  (`frontend/src/styles/shell.css`, same bytes as the repository); this release carries it too.
- **Certificate:** the 27 Nov browser update had deleted `ops/tls/private` (not protected); the proxy served from memory and would not have
  started again. Restored on the VM (same certificate, CN webapps.mil.dir, to 2029; proxy healthy) and now protected from updates (also on
  the VM's `managed-paths.conf`). The USB drag tool only overwrites files; it did not remove it.
- **VM checks:** `ops/vm/page-check.sh`, `ops/vm/proxy-check.sh`, `ops/vm/tls-restore.sh`.
- **Open:** the owner's confirmation that the pages show on the VM after the `sed` and the rebuild; a certificate issued for
  `joc-tamarkuz.mil.dir` itself if browsers warn on the name.
''')
print('docs appended')
