# The USB's TMRKZ folder and guides with the signed release of 17 Dec 2026, late evening (ADR-137, ADR-138), over the one of midday (ADR-136).
# Usage: python -I usb-refresh.py <TMRKZ folder with release/> [<TMRKZ_FINAL folder on the USB>] [--write]
# Without the second one it looks for the folder on every drive. Without --write nothing is written. With it, the USB's copy is kept first in
# backups/usb-previous-<release> of the TMRKZ folder. Only TMRKZ and its guides are touched, never the other programs' folders.
import hashlib
import io
import json
import os
import shutil
import sys

args = [a.rstrip('/\\').replace('\\', '/') for a in sys.argv[1:] if not a.startswith('--')]
STAGE = args[0]
FOLDER = 'TMRKZ_FINAL_20261127_2de0978'
found = [args[1]] if len(args) > 1 else [f'{d}:/{FOLDER}' for d in 'DEFGHIJKLMNOPQRSTUVWXYZ' if os.path.isfile(f'{d}:/{FOLDER}/TMRKZ/release/RELEASE.json')]
if len(found) != 1:
    sys.exit(f'the USB folder {FOLDER} was found {len(found)} times: connect and unlock the USB')
U = found[0]
T = U + '/TMRKZ'
OLD = '20261217-060849-27a062e'
R = json.load(io.open(STAGE + '/release/RELEASE.json', encoding='utf-8'))
NEW, N, C = R['release'], R['files'], R['commit'][:7]
META = ('MANIFEST.tsv', 'RELEASE.json', 'RELEASE.sig', 'SHA256SUMS')
GUIDES = ('START_HERE.txt', 'TMRKZ_COPY_TO_VM.txt', '0_HOW_IT_WORKS.html')
assert not R['localChanges'] and os.path.isfile(STAGE + '/release/RELEASE.sig'), 'not a signed release of a commit'


def sha(p):
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1 << 20), b''):
            h.update(b)
    return h.hexdigest()


def listed(folder):
    return {p: h for _, h, _, p in (l.rstrip('\n').split('\t') for l in io.open(folder + '/release/MANIFEST.tsv', encoding='utf-8'))}


def write(dst, data):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    with open(dst, 'wb') as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())


def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    crlf = '\r\n' in s
    s = s.replace('\r\n', '\n')
    for a, b in pairs:
        if isinstance(a, tuple):  # from the first text up to (not including) the second
            assert s.count(a[0]) >= 1 and s.index(a[1]) > s.index(a[0]), f'{name}: {a!r} not found'
            s = s[:s.index(a[0])] + b + s[s.index(a[1]):]
        else:
            assert s.count(a) >= 1, f'{name}: {a[:70]!r} not found'
            s = s.replace(a, b)
    return p, (s.replace('\n', '\r\n') if crlf else s).encode('utf-8')


on_usb = json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release']
assert on_usb == OLD, f'another release is on the USB: {on_usb}'
print('USB folder:', U, '- release on it:', on_usb, '- new:', NEW)

guides = [
    edit('START_HERE.txt', [
        ('(updated 17 Dec 2026, midday)', '(updated 17 Dec 2026, late evening)'),
        (('    release 20261217-', 'NEW ON 17 DEC 2026, MIDDAY'), f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (17 Dec 2026, up to ADR-138).

HOW TO APPLY IT
  FIRST, ALWAYS — a database backup on the VM (five small database changes: V71, V72, V73, V74, V75):
       CONNECT_VM.cmd → 4 → type:   cd /data/TMRKZ && sudo sh ops/tmrkzctl.sh backup        then   exit
  WAY 1 — VM_TOOL (recommended; the folder VM_TOOL on this same USB):
    1. Double-click VM_TOOL\\VM_TOOL.cmd. If you have not yet, press S and enter your PAM login for TMRKZ: without it the tool stops
       (that is why it stopped last time).
    2. Press 2 (Update an app) → choose the folder TMRKZ_FINAL_20261127_2de0978 (it finds TMRKZ inside it).
    3. PAM password. It checks every file against the signed list, then shows what differs.
    4. Type ALL → Enter for «remove extra files» (no) → YES. It backs up what it replaces, writes, runs start.sh, checks the
       app, and puts everything back by itself if the check fails. The first start rebuilds: several minutes.
    5. Open TMRKZ in its own tab, Ctrl+F5, sign in. Then the portal, Ctrl+F5.
       To go back: VM_TOOL → 4 (Undo the last update).
  WAY 2 — UPDATE_DRAG_HERE.cmd → Enter → YES → PAM password (twice) → sudo password → wait for «SUCCESS».
  WAY 3 — the browser. The page now on the VM leaves files unticked, so the last update said «لا يُبنى الخادم بهذا الإصدار» and nothing was applied.
       ONCE, on the VM, before it:   cd /data/TMRKZ && sudo mv backups/updates/installed-MANIFEST.tsv backups/updates/installed-MANIFEST.old
       Then «إعدادات النظام ← الصيانة والتحديث ← مركز التحديث» → «اختيار مجلد TMRKZ» → the TMRKZ folder («موقّع ✓») → everything must be
       ticked → «رفع الملفات المختلفة» → reason → «اعتماد وتطبيق». Then ONCE on the VM:  cd /data/TMRKZ && sudo docker compose restart web

AFTER IT — two things to press
  - «إعدادات النظام» → Keycloak → «اختبار الاتصال». It names the field to correct and what to write. If Keycloak's address begins with
    http://, the next time you save the section it asks for the switch «السماح بـ http».
  - «مصدر الموارد البشرية» → «تحديث الأشخاص المرتبطين في كل مزامنة»: ticked, whoever HR says has left is stopped at the next synchronisation.
    It was turned on for the PC only; the VM has its own setting.

NEW ON 17 DEC 2026, LATE EVENING (two small database changes V74 and V75, applied by themselves; no new images, no new library)
  - KEYCLOAK AS IN THE MOVEMENT PROGRAMME: a difference between the two servers' clocks no longer refuses the sign-in. «اختبار الاتصال» goes
    through the server, its certificate, the realm, the client, the return address and the secret. A refused sign-in says why on the page.
    Not yet tried with the real Keycloak.
  - PERMISSION REQUESTS: a level and a unit for each permission; a notice at every turn; «إلغاء الطلب» by the one who asked; «تجاوز المراجعة
    المحلية» by the final approver (recorded with who and why); the applicant's card, the steps and the log on the request's page.
    A system administrator gives the final approval. Nobody grants himself a permission. Requests already waiting follow the new rules at once.
  - WHO LEFT THE SERVICE is stopped when HR says so. A system administrator is reported to the other administrators, not stopped.
  - A UNIT MADE BY HAND now counts as a level in an approval route.
  - THE UPDATE PAGE ticks the whole release and says when a part of it is left out.

'''),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        (('The folder TMRKZ next to this file is GitHub main', 'The easy way:'), f'''The folder TMRKZ next to this file is GitHub main {C} (17 Dec 2026, up to ADR-138),
release {NEW}: {N} files, 76 MB, SIGNED, each file checked on this USB
against TMRKZ\\release\\MANIFEST.tsv. It is the only code folder on this USB.
'''),
        ('Three database changes, V71, V72 and V73 (', 'Five database changes, V71 to V75 ('),
    ]),
    edit('0_HOW_IT_WORKS.html', [(OLD, NEW)]),
]
before, after = listed(T), listed(STAGE)
gone = sorted(set(before) - set(after))
assert gone == ['frontend/src/components/access/AccessRoute.tsx'], gone  # left on a machine it still builds (type check of 17 Dec)
bad = [p for p in after if not os.path.isfile(STAGE + '/' + p) or sha(STAGE + '/' + p) != after[p]]
assert not bad, f'the folder changed after the release was made: {bad[:5]}'
broken = [p for p in before if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != before[p]]
print('files on the USB that no longer match the release on it:', broken)
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
print('to write:', len(todo), '- to remove:', gone)
if '--write' not in sys.argv:
    sys.exit('trial only: every guide text was found, nothing written')

KEEP = f'{STAGE}/backups/usb-previous-{OLD}'
assert not os.path.exists(KEEP), f'already there: {KEEP}'
shutil.copytree(T, KEEP + '/TMRKZ')
for n in GUIDES + ('SHA256SUMS.txt',):
    shutil.copy2(U + '/' + n, KEEP + '/' + n)
assert not [p for p in before if p not in broken and sha(KEEP + '/TMRKZ/' + p) != before[p]], 'the copy kept here is not right'
print('kept:', KEEP)

for p in todo:
    write(T + '/' + p, open(STAGE + '/' + p, 'rb').read())
for p in gone:
    if os.path.isfile(T + '/' + p):
        os.remove(T + '/' + p)
for n in META:
    write(T + '/release/' + n, open(STAGE + '/release/' + n, 'rb').read())
for p, b in guides:
    write(p, b)

wrong = [p for p in after if sha(T + '/' + p) != after[p]] + [n for n in META if sha(T + '/release/' + n) != sha(STAGE + '/release/' + n)]
names = []
for d, _, fs in os.walk(U):
    names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))  # the second: the owner's own notes
write(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
extra = sorted(set(n[6:] for n in names if n.startswith('TMRKZ/')) - set(after) - {'release/' + n for n in META})
print('USB files that differ from the release:', wrong)
print('package:', len(names), 'files listed; not in the release list:', extra, '- guides name', NEW)
if wrong:
    sys.exit('NOT right: see the list above')
