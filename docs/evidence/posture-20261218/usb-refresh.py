# The USB's TMRKZ folder with signed release 20261218-070122-19a4f37 (posture camps and a lighter 3D), over 20261217-194209-3cfea02.
# Usage: python -I usb-refresh.py <TMRKZ folder with release/> F:/TMRKZ_FINAL_20261127_2de0978 [--write]
import hashlib, io, json, os, sys
STAGE, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
OLD = '20261217-194209-3cfea02'
R = json.load(io.open(STAGE + '/release/RELEASE.json', encoding='utf-8'))
NEW, N, C = R['release'], R['files'], R['commit'][:7]
META = ('MANIFEST.tsv', 'RELEASE.json', 'RELEASE.sig', 'SHA256SUMS')
assert not R['localChanges'] and os.path.isfile(STAGE + '/release/RELEASE.sig')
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
    for a, b in pairs:
        assert s.count(a) >= 1, (name, a[:60]); s = s.replace(a, b)
    return p, s.encode('utf-8')
T = U + '/TMRKZ'
assert json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release'] == OLD, 'another release is on the USB'
guides = [
    edit('START_HERE.txt', [
        ('(updated 18 Dec 2026, morning)', '(updated 18 Dec 2026, late morning)'),
        (f'    release {OLD}: 1020 files, SIGNED.\n    = GitHub main 3cfea02 (17 Dec 2026, up to ADR-138).\n',
         f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (18 Dec 2026).
    NEW ON 18 DEC: «الموقف العملياتي» - a camp chosen on the map opens its unit (one unit) or shows every unit's stationing and
    main and secondary deployment areas, each named (several units); the camp list shows its units. The 3D view is lighter on a
    PC without a graphics card (13 -> 22 frames a second measured on the PC; unchanged with a graphics card). No database change.
'''),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        ('GitHub main 3cfea02 (17 Dec 2026, up to ADR-138),', f'GitHub main {C} (18 Dec 2026),'),
        (f'release {OLD}: 1020 files,', f'release {NEW}: {N} files,'),
    ]),
    edit('0_HOW_IT_WORKS.html', [(OLD, NEW)]),
]
before, after = listed(T), listed(STAGE)
assert not set(before) - set(after), sorted(set(before) - set(after))
assert all(sha(STAGE + '/' + p) == after[p] for p in after), 'the folder changed after the release was made'
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
print('to write:', todo)
if '--write' not in sys.argv:
    print('trial only: every guide text was found, nothing written'); sys.exit(0)
for p in todo: put(T + '/' + p, open(STAGE + '/' + p, 'rb').read())
for n in META: put(T + '/release/' + n, open(STAGE + '/release/' + n, 'rb').read())
for p, b in guides: put(p, b)
wrong = [p for p in after if sha(T + '/' + p) != after[p]]
names = []
for d, _, fs in os.walk(U): names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))
put(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
print('USB files differing from the release:', wrong, '| listed:', len(names), '| guides name', NEW)
