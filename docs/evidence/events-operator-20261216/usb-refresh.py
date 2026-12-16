# The USB's TMRKZ folder and guides once «مشغّل أحداث التمركز» is deleted (ADR-134), over the folder of the same evening (ADR-133).
# Usage: python -I usb-refresh.py <staged TMRKZ folder> G:/TMRKZ_FINAL_20261127_2de0978
import hashlib
import io
import json
import os
import sys

STAGE, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
OLD = '20261216-170252-3ce44c2-local-unsigned'
R = json.load(io.open(STAGE + '/release/RELEASE.json', encoding='utf-8'))
NEW, N = R['release'], R['files']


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
    for a, b in pairs:
        assert s.count(a) >= 1, f'{name}: {a[:70]!r} not found'
        s = s.replace(a, b)
    return p, s.encode('utf-8')


T = U + '/TMRKZ'
assert json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release'] == OLD, 'another release is on the USB'
# every edit is found before anything is written
guides = [
    edit('START_HERE.txt', [
        (f'release {OLD}: 1001 files.', f'release {NEW}: {N} files.'),
        ('+ the work of 16 Dec evening (ADR-133, not yet on GitHub).', '+ the work of 16 Dec evening (ADR-133, ADR-134; not yet on GitHub).'),
        ('''TESTED (16 Dec, on a separate copy on the PC, not on the VM): from the release before (345cd32) to this folder by way 1:
  12 files added, 63 changed, 926 the same; applied and running again in under a minute, without internet.
''', '''TESTED (16 Dec, on the PC, not on the VM): way 1 from the release before (345cd32) on a separate copy: applied and running again in
  under a minute, without internet. The deletion below was added after that: it runs on the PC's own TMRKZ, where the database
  change V71 applied by itself at the start.
'''),
        ('NEW ON 16 DEC 2026, EVENING (no database change, no new images, no new library)\n',
         '''NEW ON 16 DEC 2026, EVENING (one small database change V71; no new images, no new library)
  - DELETED: the role «مشغّل أحداث التمركز» and its permission «إعادة إرسال أحداث التمركز», from the code and the database. It had
    no screen and nothing used it. If somebody on the VM holds the role, that grant ends; every other permission stays.
'''),
        ('DATABASE: nothing new since 30 Nov. For a VM older than that, ONE migration (V70). It only adds',
         '''DATABASE: one change, V71 (the deletion above). The backend applies it by itself when it starts. Take a backup first:
  sudo sh ops/tmrkzctl.sh backup   (in /data/TMRKZ). For a VM older than 30 Nov also V70, which only adds'''),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        ('+ the work of 16 Dec evening (ADR-133),', '+ the work of 16 Dec evening (ADR-133, ADR-134),'),
        (f'release {OLD}: 1001 files,', f'release {NEW}: {N} files,'),
        ('No database change since 30 Nov (a VM older than that gets V70, applied by the backend itself);',
         'One database change, V71 (a VM older than 30 Nov also gets V70), applied by the backend itself - take a backup first;'),
    ]),
    edit('0_HOW_IT_WORKS.html', [(OLD, NEW)]),
]
before, after = listed(T), listed(STAGE)
assert not set(before) - set(after), sorted(set(before) - set(after))
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
for p in todo:
    write(T + '/' + p, open(STAGE + '/' + p, 'rb').read())
for n in ('MANIFEST.tsv', 'RELEASE.json', 'SHA256SUMS'):
    write(T + '/release/' + n, open(STAGE + '/release/' + n, 'rb').read())
for p, b in guides:
    write(p, b)
print('written', len(todo), 'of', N, '- guides name', NEW)

names = []
for d, _, fs in os.walk(U):
    names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))  # the second: the owner's own notes
write(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
extra = sorted(set(n[6:] for n in names if n.startswith('TMRKZ/')) - set(after) - {'release/MANIFEST.tsv', 'release/RELEASE.json', 'release/SHA256SUMS'})
print('package:', len(names), 'files listed; not in the release list:', extra)
