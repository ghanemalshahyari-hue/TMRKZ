# The USB's TMRKZ folder and guides with the signed release of 17 Dec 2026 (ADR-135), over the unsigned one of 16 Dec.
# Usage: python -I usb-refresh.py <TMRKZ folder with release/> F:/TMRKZ_FINAL_20261127_2de0978
import hashlib
import io
import json
import os
import sys

STAGE, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
OLD = '20261216-175136-4fa354c-unsigned'
R = json.load(io.open(STAGE + '/release/RELEASE.json', encoding='utf-8'))
NEW, N, C = R['release'], R['files'], R['commit'][:7]
META = ('MANIFEST.tsv', 'RELEASE.json', 'RELEASE.sig', 'SHA256SUMS')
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


T = U + '/TMRKZ'
on_usb = json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release']
assert on_usb == OLD, f'another release is on the USB: {on_usb}'

guides = [
    edit('START_HERE.txt', [
        (('TMRKZ — START HERE  (updated 16 Dec', '==='), 'TMRKZ — START HERE  (updated 17 Dec 2026)\n'),
        (('    release 20261216-', 'NEW ON 16 DEC 2026, EVENING'), f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (17 Dec 2026, up to ADR-135).

HOW TO APPLY IT
  WAY 1 — recommended: one tool does everything, also the restart the portal fix needs.
    1. First time on this PC only: CONNECT_VM.cmd → S (your PAM login, /data/TMRKZ, the app IP).
    2. Database backup, on the VM (CONNECT_VM.cmd → 4 opens it):   cd /data/TMRKZ && sudo sh ops/tmrkzctl.sh backup
    3. Double-click UPDATE_DRAG_HERE.cmd → Enter → type YES → PAM password (twice) → sudo password.
       It backs up the old code, sends the new one, starts, checks, and puts the old code back if the check fails.
    4. Wait for «SUCCESS». Open TMRKZ in its own tab and sign in. Then open the portal and press Ctrl+F5.
  WAY 2 — the browser:
    1. «إعدادات النظام ← الصيانة والتحديث ← مركز التحديث» → «اختيار مجلد TMRKZ» → choose the TMRKZ folder («موقّع ✓»).
    2. «رفع الملفات المختلفة» → write a reason → «اعتماد وتطبيق» → wait until it says it is applied.
    3. ONCE, for this version only, on the VM:   cd /data/TMRKZ && sudo docker compose restart web

NEW ON 17 DEC 2026 (no database change, no new images, no new library)
  - TMRKZ INSIDE THE PORTAL: the Keycloak sign-in was refused, or the page was blank after signing in, whenever TMRKZ had restarted:
    it forgot the sites allowed to show it until it was fully up again. It now keeps them.
    The portal's address must be in «إعدادات النظام ← الصيانة والتحديث ← التضمين في مواقع أخرى» (https://name, nothing after it).
    Tested on the PC with a stand-in portal address; not yet on the VM.

'''),
        ('No library (pom.xml / package.json), Dockerfile, Compose or start.sh change:', 'No library (pom.xml / package.json), Dockerfile or Compose change (start.sh changed on 17 Dec):'),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        ('to copy to the VM (16 Dec 2026)', 'to copy to the VM (17 Dec 2026)'),
        (('The folder TMRKZ next to this file is GitHub main', 'One database change, V71'), f'''The folder TMRKZ next to this file is GitHub main {C} (17 Dec 2026, up to ADR-135),
release {NEW}: {N} files, 76 MB, SIGNED, each file checked on this USB
against TMRKZ\\release\\MANIFEST.tsv. It is the only code folder on this USB.
The easy way: UPDATE_DRAG_HERE.cmd, or the browser «مركز التحديث»; the steps are at the top of START_HERE.txt.
'''),
        ('no library, Dockerfile, Compose or start.sh change:', 'no library, Dockerfile or Compose change:'),
        ('(the list of files with their checksums; not signed this time)', '(the signed list of files with their checksums)'),
    ]),
    edit('0_HOW_IT_WORKS.html', [
        (('16 Dec 2026, evening: <b>TMRKZ</b>', '</div>'), f'17 Dec 2026: <b>TMRKZ</b> is the ONLY code folder on this USB — the new code (release {NEW}, signed). Apply it with <b>UPDATE_DRAG_HERE.cmd</b>, or in the browser: <b>«مركز التحديث» → choose the folder</b>, then once on the VM: <span dir="ltr">sudo docker compose restart web</span>. The steps are at the top of START_HERE.txt.'),
        (f'release {OLD}, not signed: accepted with your approval by a VM on a release of 30 Nov or later; only', f'release {NEW}, signed; only'),
    ]),
]
before, after = listed(T), listed(STAGE)
assert not set(before) - set(after), sorted(set(before) - set(after))
bad = [p for p in after if sha(STAGE + '/' + p) != after[p]]
assert not bad, f'the folder changed after the release was made: {bad[:5]}'
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
print('to write:', len(todo), todo)
if '--write' not in sys.argv:
    sys.exit('trial only: every guide text was found, nothing written')
for p in todo:
    write(T + '/' + p, open(STAGE + '/' + p, 'rb').read())
for n in META:
    write(T + '/release/' + n, open(STAGE + '/release/' + n, 'rb').read())
for p, b in guides:
    write(p, b)

wrong = [p for p in after if sha(T + '/' + p) != after[p]]
names = []
for d, _, fs in os.walk(U):
    names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))  # the second: the owner's own notes
write(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
extra = sorted(set(n[6:] for n in names if n.startswith('TMRKZ/')) - set(after) - {'release/' + n for n in META})
print('USB files that differ from the release:', wrong)
print('package:', len(names), 'files listed; not in the release list:', extra, '- guides name', NEW)
