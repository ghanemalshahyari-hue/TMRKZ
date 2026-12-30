# The USB's TMRKZ folder with a signed release (ADR-144 to ADR-151) over 20261229-013336-dcaabda, and the new image parts:
# the backend image now holds Tesseract, which reads pictures (ADR-151).
# What it replaces or takes away is kept on the PC first. Usage:
#   python -I usb-refresh.py <TMRKZ folder with release/> <drive>:/TMRKZ_FINAL_20261127_2de0978 <backup folder on the PC> <folder of split-images.sh> [--write]
import hashlib, io, json, os, sys
STAGE, U, BK, IMG = (a.rstrip('/') for a in sys.argv[1:5])
OLD = '20261229-013336-dcaabda'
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
I = U + '/0_IMAGES_IF_NEEDED'
parts = sorted(f for f in os.listdir(IMG) if f.startswith('tmrkz-images.tar.'))
want = {l.split()[1]: l.split()[0] for l in io.open(IMG + '/tmrkz-images.tar.parts.sha256', encoding='utf-8') if l.strip()}
assert want and set(want) == {f for f in parts if '.part-' in f} and all(sha(IMG + '/' + f) == h for f, h in want.items())
WHOLE = io.open(IMG + '/tmrkz-images.tar.sha256', encoding='utf-8').read().split()[0]
guides = [
    edit('START_HERE.txt', [
        ('(updated 29 Dec 2026)', '(updated 30 Dec 2026)'),
        (f'    release {OLD}: 1062 files, SIGNED.\n    = GitHub main dcaabda (29 Dec 2026, up to ADR-143).\n    USE THE EASY WAY (F) THIS TIME: six old source files are gone from the release, and F moves them aside on the VM.\n',
         f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (30 Dec 2026, up to ADR-151).

    DO THESE THREE, IN THIS ORDER, all from CONNECT_VM.cmd:
      1. BACK UP THE DATABASE:  4, then type   cd /data/TMRKZ && sudo sh ops/tmrkzctl.sh backup     then   exit
      2. SEND THE NEW IMAGES:   2      ({len(want)} parts, about 1 GB: every part is new this time. A broken transfer continues.)
      3. FORCE THE CODE:        F      type YES. It writes the release, loads the images and starts: several minutes.
    NOT THE BROWSER'S «مركز التحديث» THIS TIME: the update page now on the VM would delete the directory's certificates again.
    From this release on, they are kept.

    NEW ON 30 DEC (six database changes V78 to V83, applied by themselves; NEW IMAGES)
      - CERTIFICATES STAY after an update, and start.sh puts back missing ones from its own copy.
      - «إدارة الصلاحيات» as in «تنقل»: choose the unit, «إضافة مستخدم», tick. Units are made and edited there too.
      - «فحص الاتصال المؤمَّن» («إدارة النظام» - «الهوية والدخول») says why the directory's connection fails.
      - ATTACHING A UNIT to a unit of another organisation, for a time or open.
      - DIVIDING A CAMP into parts by drawing a line, and giving each part to a unit.
      - THE DISTANCE between units, with a warning limit and a stopping limit. Both are empty until you write them in the settings.
      - READING FILES: Word, Excel, PowerPoint, PDF, text and pictures. The program proposes, a person checks and saves.
        Pictures are read on the server itself. The text goes to the model server set for «المساعد الذكي»; without one, only
        the coordinates in the file are found and the conversation about it is off.
        Handwriting is read poorly, and names read from a picture must be compared with it.
'''),
        ('seven small database changes: V71 to V77', 'thirteen small database changes: V71 to V83'),
        ('  No library (pom.xml / package.json), Dockerfile or Compose change (start.sh changed on 17 Dec): the image parts already on the VM stay valid.',
         '  The image parts are NEW on 30 Dec (the reader of pictures): send them with option 2 before F.'),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        ('to copy to the VM (29 Dec 2026)', 'to copy to the VM (30 Dec 2026)'),
        ('GitHub main dcaabda (29 Dec 2026),', f'GitHub main {C} (30 Dec 2026),'),
        (f'release {OLD}: 1062 files,', f'release {NEW}: {N} files,'),
        ('Seven database changes, V71 to V77', 'Thirteen database changes, V71 to V83'),
        ('take a backup first; no library, Dockerfile or Compose change:\nthe images already on the VM stay valid.',
         'take a backup first.\nTHE IMAGES ARE NEW: send them first with CONNECT_VM.cmd option 2, then F.'),
    ]),
    edit('0_HOW_IT_WORKS.html', [(OLD, NEW), ('29 Dec 2026: <b>TMRKZ</b>', '30 Dec 2026 (new images: option 2 first, then F): <b>TMRKZ</b>'),
                                 ('11 parts of 100 MB', f'{len(want)} parts of 100 MB')]),
    edit('0_IMAGES_IF_NEEDED/IMAGES_MANIFEST.txt', [
        ('TMRKZ - image package manifest (26 Nov 2026, ADR-107)', f'''TMRKZ - image package manifest, 30 Dec 2026 (ADR-151)
=====================================================
Archive : {len(want)} parts joined in order, linux/amd64, sha256
          {WHOLE}
New     : tmrkz/folder-backend:1 holds Tesseract 5 with Arabic, which reads pictures. start.sh loads the parts by itself
          because their checksum differs from the last ones loaded.
THE LIST BELOW IS OF THE PACKAGE BEFORE THIS ONE (26 Nov 2026): its size, checksum and the backend and web image numbers no longer apply.

TMRKZ - image package manifest (26 Nov 2026, ADR-107)''')]),
    edit('0_IMAGES_IF_NEEDED/READ_ME.txt', [
        ('TMRKZ - the Docker images (26 Nov 2026, ADR-107)', 'TMRKZ - the Docker images (30 Dec 2026, ADR-151: the backend image now reads pictures)'),
        ('tmrkz-images.tar.part-00 ... part-10 ', f'tmrkz-images.tar.part-00 ... part-{len(want) - 1:02d} '),
        ('1052575232 bytes', f'{sum(os.path.getsize(IMG + "/" + f) for f in want)} bytes'),
        ('614bed635cb3c7b526b816d6d742cf85bd0b5817a22c9ff139254af623970990', WHOLE),
        ('(with pg_restore 17)', '(with pg_restore 17 and Tesseract 5)'),
        ('then 3 START, then 9 REMOVE', 'then F (the new code; it also starts), then 9 REMOVE'),
    ]),
]
before, after = listed(T), listed(STAGE)
assert all(sha(STAGE + '/' + p) == after[p] for p in after), 'the folder changed after the release was made'
gone = sorted(p for p in set(before) - set(after) if os.path.isfile(T + '/' + p))
assert all(p.startswith(('frontend/src/', 'backend/src/main/')) for p in gone), gone
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
print('to write:', len(todo), '| no longer in the release:', gone, '| image files:', len(parts))
if '--write' not in sys.argv:
    print('trial only: every guide text was found, nothing written'); sys.exit(0)
assert not os.path.exists(BK), 'the backup folder exists already'
for p in todo + gone:
    if os.path.isfile(T + '/' + p): put(BK + '/TMRKZ/' + p, read(T + '/' + p))
for n in META:
    if os.path.isfile(T + '/release/' + n): put(BK + '/TMRKZ/release/' + n, read(T + '/release/' + n))
for p in [g[0] for g in guides] + [U + '/SHA256SUMS.txt']: put(BK + p[len(U):], read(p))
old_parts = sorted(f for f in os.listdir(I) if f.startswith('tmrkz-images.tar.'))
for f in old_parts: put(BK + '/0_IMAGES_IF_NEEDED/' + f, read(I + '/' + f))
assert all(sha(BK + '/0_IMAGES_IF_NEEDED/' + f) == sha(I + '/' + f) for f in old_parts)
for f in old_parts: os.remove(I + '/' + f)
for f in parts:
    put(I + '/' + f, read(IMG + '/' + f)); assert sha(I + '/' + f) == sha(IMG + '/' + f), f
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
