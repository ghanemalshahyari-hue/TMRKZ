# The USB's TMRKZ folder and guides with the signed release of 17 Dec 2026, midday (ADR-136), over the one of that morning (ADR-135).
# Usage: python -I usb-refresh.py <TMRKZ folder with release/> F:/TMRKZ_FINAL_20261127_2de0978
import hashlib
import io
import json
import os
import sys

STAGE, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
OLD = '20261217-025428-af3da1b'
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
        ('(updated 17 Dec 2026)', '(updated 17 Dec 2026, midday)'),
        (('    release 20261217-', 'NEW ON 17 DEC 2026 (no database'), f'''    release {NEW}: {N} files, SIGNED.
    = GitHub main {C} (17 Dec 2026, up to ADR-136).

HOW TO APPLY IT
  FIRST, ALWAYS — a database backup on the VM (three small database changes: V71, V72, V73):
       CONNECT_VM.cmd → 4 → type:   cd /data/TMRKZ && sudo sh ops/tmrkzctl.sh backup        then   exit
  WAY 1 — VM_TOOL (recommended; the folder VM_TOOL on this same USB):
    1. Double-click VM_TOOL\\VM_TOOL.cmd. First time on this PC: press S and enter your PAM login for TMRKZ.
    2. Press 2 (Update an app) → choose the folder TMRKZ_FINAL_20261127_2de0978 (it finds TMRKZ inside it).
    3. PAM password. It checks every file against the signed list, then shows what differs.
    4. Type ALL → Enter for «remove extra files» (no) → YES. It backs up what it replaces, writes, runs start.sh, checks the
       app, and puts everything back by itself if the check fails. The first start rebuilds: several minutes.
    5. Open TMRKZ in its own tab, Ctrl+F5, sign in. Then the portal, Ctrl+F5.
       To go back: VM_TOOL → 4 (Undo the last update).
  WAY 2 — UPDATE_DRAG_HERE.cmd → Enter → YES → PAM password (twice) → sudo password → wait for «SUCCESS».
  WAY 3 — the browser: «إعدادات النظام ← الصيانة والتحديث ← مركز التحديث» → «اختيار مجلد TMRKZ» → the TMRKZ folder («موقّع ✓») →
       «رفع الملفات المختلفة» → reason → «اعتماد وتطبيق». Then ONCE on the VM:  cd /data/TMRKZ && sudo docker compose restart web

NEW ON 17 DEC 2026, MIDDAY (two small database changes V72 and V73, applied by themselves; no new images, no new library)
  - THE TWO CARDS THAT DID NOT SHOW on «الموقف العملياتي» (and faint backgrounds on other pages): the work PC's Edge 105 does not know a
    newer colour command, so the cards were transparent. Corrected on every page, checked in a browser of version 105.
  - DELETING TRIAL UNITS: «الوحدات» → the unit → «حذف الوحدة وما يتبعها». Units that came from HR can go now: tick that their HR source is
    switched off, «معاينة الحذف», a reason, type «حذف نهائي». Everything under the unit goes: units, people, requests. NO WAY BACK.
  - ADDING from «الوحدات»: «＋ إضافة مستخدم», the same form as everywhere. Not found? «غير موجود؟ أضفه مستخدماً جديداً». An HR source that does not
    answer no longer stops it.
  - «تعديل الصلاحيات» beside each person in «العضويات المؤرخة» and in «مديرو النظام»: change the role, the unit or the end, or take it back.
    The fixed roles of admin and developer stay locked.
  - MAIN UNITS WITHOUT HR: «الوحدات» → «الوحدات الرئيسية» at the top: search the units in the database, then «تحديد كرئيسية».

'''),
        ('NEW ON 17 DEC 2026 (no database change,', 'NEW ON 17 DEC 2026, MORNING (no database change,'),
        ('DATABASE: one change, V71 (the deletion above). The backend applies it by itself when it starts.', 'DATABASE: V71 (the deletion of 16 Dec), V72 (two indexes) and V73 (main units declared here). The backend applies them by itself when it starts.'),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [
        (('The folder TMRKZ next to this file is GitHub main', 'The easy way:'), f'''The folder TMRKZ next to this file is GitHub main {C} (17 Dec 2026, up to ADR-136),
release {NEW}: {N} files, 76 MB, SIGNED, each file checked on this USB
against TMRKZ\\release\\MANIFEST.tsv. It is the only code folder on this USB.
'''),
        ('The easy way: UPDATE_DRAG_HERE.cmd, or the browser', 'The easy way: VM_TOOL option 2, UPDATE_DRAG_HERE.cmd, or the browser'),
        ('One database change, V71 (', 'Three database changes, V71, V72 and V73 ('),
    ]),
    edit('0_HOW_IT_WORKS.html', [
        (OLD, NEW),
        ('Apply it with <b>UPDATE_DRAG_HERE.cmd</b>,', 'Apply it with <b>VM_TOOL → 2</b> or <b>UPDATE_DRAG_HERE.cmd</b>,'),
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
