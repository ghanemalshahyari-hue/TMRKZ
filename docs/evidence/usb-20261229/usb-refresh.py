# The USB's TMRKZ folder with signed release 20261229-013336-dcaabda (ADR-139 to ADR-143, the new logo), over 20261218-070122-19a4f37.
# What it replaces or takes away is kept on the PC first. Usage:
#   python -I usb-refresh.py <TMRKZ folder with release/> <drive>:/TMRKZ_FINAL_20261127_2de0978 <backup folder on the PC> [--write]
import hashlib, io, json, os, sys
STAGE, U, BK = (a.rstrip('/') for a in sys.argv[1:4])
OLD = '20261218-070122-19a4f37'
R = json.load(io.open(STAGE + '/release/RELEASE.json', encoding='utf-8'))
NEW, N, C = R['release'], R['files'], R['commit'][:7]
META = ('MANIFEST.tsv', 'RELEASE.json', 'RELEASE.sig', 'SHA256SUMS')
assert not R['localChanges'] and os.path.isfile(STAGE + '/release/RELEASE.sig')
def read(p):
    with open(p, 'rb') as f: return f.read()
def sha(p):
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1 << 20), b''): h.update(b)
    return h.hexdigest()
def listed(folder):
    return {p: h for _, h, _, p in (l.rstrip('\n').split('\t') for l in io.open(folder + '/release/MANIFEST.tsv', encoding='utf-8') if l.strip())}
def put(dst, data):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    with open(dst, 'wb') as f:
        f.write(data); f.flush(); os.fsync(f.fileno())
def edit(name, pairs):
    p = U + '/' + name; s = io.open(p, encoding='utf-8', newline='').read()
    nl = '\r\n' if '\r\n' in s else '\n'
    for a, b in pairs:
        a, b = a.replace('\n', nl), b.replace('\n', nl)
        assert s.count(a) >= 1, (name, a[:70]); s = s.replace(a, b)
    return p, s.encode('utf-8')
T = U + '/TMRKZ'
assert json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release'] == OLD, 'another release is on the USB'
guides = [
    edit('START_HERE.txt', [
        ('(updated 18 Dec 2026, late morning)', '(updated 29 Dec 2026)'),
        (f'    release {OLD}: 1022 files, SIGNED.\n    = GitHub main 19a4f37 (18 Dec 2026).\n    NEW ON 18 DEC:',
         f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (29 Dec 2026, up to ADR-143).
    USE THE EASY WAY (F) THIS TIME: six old source files are gone from the release, and F moves them aside on the VM.

    NEW ON 29 DEC (two database changes V76 and V77, applied by themselves; no new images, no new library)
      - «متابعة الطلبات» rebuilt: the list, the map and the steps of a request on one page. The new «تمركز» logo.
      - A REQUEST BELONGS TO THE UNIT, not to a person. Without an approver it is sent and waits at its unit.
      - «إدارة الطلبات» (system administrator, under «المزيد»): stuck requests first, and why; direct one to a unit of the hierarchy.
      - DRAFTS SAVE THEMSELVES. New requests take their numbers from one register; old numbers stay as they are.
      - Return, refusal, approval in part, cancellation, extension and closing were tried from the screens and corrected.
      - A WARNING when a site is given the name of a registered one. It does not stop the saving.
    ON 18 DEC:'''),
        ('five small database changes: V71, V72, V73, V74, V75', 'seven small database changes: V71 to V77'),
        ('WAY 1 — VM_TOOL (recommended;', 'WAY 1 — VM_TOOL (not for this release, use F;'),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        ('to copy to the VM (17 Dec 2026)', 'to copy to the VM (29 Dec 2026)'),
        ('GitHub main 19a4f37 (18 Dec 2026),', f'GitHub main {C} (29 Dec 2026),'),
        (f'release {OLD}: 1022 files,', f'release {NEW}: {N} files,'),
        ('The easy way: VM_TOOL option 2, UPDATE_DRAG_HERE.cmd, or the browser «مركز التحديث»; the steps are',
         'The easy way: CONNECT_VM.cmd option F (it also moves aside the old source files this release no longer has); the steps are'),
        ('Five database changes, V71 to V75', 'Seven database changes, V71 to V77'),
        ('VM_TOOL option 2 again and answer yes to removing the files the copy does not have (it keeps a backup).\n(The easiest way: CONNECT_VM.cmd option F - it sends this folder, writes every file and starts TMRKZ.)',
         'CONNECT_VM.cmd option F: it moves such files aside and starts TMRKZ.\nDo NOT answer yes to «remove extra files» in VM_TOOL for TMRKZ: it would also take the certificates of ops/tls/private.'),
    ]),
    edit('0_HOW_IT_WORKS.html', [(OLD, NEW), ('17 Dec 2026: <b>TMRKZ</b>', '29 Dec 2026: <b>TMRKZ</b>')]),
]
before, after = listed(T), listed(STAGE)
assert all(sha(STAGE + '/' + p) == after[p] for p in after), 'the folder changed after the release was made'
gone = sorted(p for p in set(before) - set(after) if os.path.isfile(T + '/' + p))
assert all(p.startswith(('frontend/src/', 'backend/src/main/')) for p in gone), gone
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
print('to write:', len(todo), '| no longer in the release:', gone)
if '--write' not in sys.argv:
    print('trial only: every guide text was found, nothing written'); sys.exit(0)
assert not os.path.exists(BK), 'the backup folder exists already'
for p in todo + gone:
    if os.path.isfile(T + '/' + p): put(BK + '/TMRKZ/' + p, read(T + '/' + p))
for n in META:
    if os.path.isfile(T + '/release/' + n): put(BK + '/TMRKZ/release/' + n, read(T + '/release/' + n))
for p in [g[0] for g in guides] + [U + '/SHA256SUMS.txt']: put(BK + p[len(U):], read(p))
for p in todo: put(T + '/' + p, read(STAGE + '/' + p))
for n in META: put(T + '/release/' + n, read(STAGE + '/release/' + n))
for p in gone:
    assert sha(T + '/' + p) == sha(BK + '/TMRKZ/' + p); os.remove(T + '/' + p)
for p, b in guides: put(p, b)
wrong = [p for p in after if sha(T + '/' + p) != after[p]]
names = []
for d, _, fs in os.walk(U): names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))
put(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
extra = sorted(set(n[6:] for n in names if n.startswith('TMRKZ/')) - set(after) - {'release/' + n for n in META})
print('USB files differing from the release:', wrong, '| not in the release:', extra, '| listed:', len(names), '| guides name', NEW)
