# The USB's TMRKZ folder and guides for the unsigned release of 16 Dec 2026 evening (ADR-133). The signed folder before it
# (345cd32) is kept on the PC first (backups/usb-previous-20261216-080629-345cd32).
# Usage: python -I usb-refresh.py <staged TMRKZ folder> G:/TMRKZ_FINAL_20261127_2de0978
import hashlib
import io
import json
import os
import shutil
import sys

STAGE, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
OLD = '20261216-080629-345cd32'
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


# 1. the code folder: only what differs is written; files the release no longer has would be named, not removed
T = U + '/TMRKZ'
assert json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release'] in (OLD, NEW), 'another release is on the USB'
before, after = listed(T), listed(STAGE)
assert not set(before) - set(after), sorted(set(before) - set(after))
todo = [p for p in after if not os.path.isfile(T + '/' + p) or sha(T + '/' + p) != after[p]]
for p in todo:
    write(T + '/' + p, open(STAGE + '/' + p, 'rb').read())
for n in ('MANIFEST.tsv', 'RELEASE.json', 'SHA256SUMS'):
    write(T + '/release/' + n, open(STAGE + '/release/' + n, 'rb').read())
if os.path.exists(T + '/release/RELEASE.sig'):
    os.remove(T + '/release/RELEASE.sig')  # it signs the list before; left here it would make the folder «changed after signing»
print('written', len(todo), 'of', N)


# 2. the guides
def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    nl = '\r\n' if '\r\n' in s else '\n'
    for a, b in pairs:
        a, b = a.replace('\n', nl), b.replace('\n', nl)
        assert s.count(a) == 1, f'{name}: {a[:70]!r} found {s.count(a)} times'
        s = s.replace(a, b)
    write(p, s.encode('utf-8'))


def between(name, start, end, text):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    nl = '\r\n' if '\r\n' in s else '\n'
    assert s.count(start) == 1 and s.count(end) == 1, f'{name}: {start!r} … {end!r}'
    i, j = s.index(start), s.index(end)
    write(p, (s[:i] + text.replace('\n', nl) + s[j:]).encode('utf-8'))


between('START_HERE.txt', 'TMRKZ — START HERE  (updated 16 Dec 2026)', 'NEW ON 16 DEC 2026 (no database change', f'''TMRKZ — START HERE  (updated 16 Dec 2026, evening)
===============================================================================================================

>>> THE UPDATE: the folder TMRKZ next to this file is the NEW code. It is the ONLY code folder on this USB. <<<
    release {NEW}: {N} files.
    = GitHub main 3ce44c2 (up to ADR-132) + the work of 16 Dec evening (ADR-133, not yet on GitHub).
    NOT SIGNED this time: the signing key is not on the PC that made this copy. Every file is listed with its checksum.

HOW TO APPLY IT
  WAY 1 — the browser, when the VM already runs a release of 30 Nov 2026 or later:
    «إعدادات النظام ← الصيانة والتحديث ← مركز التحديث» → «اختيار مجلد TMRKZ» → choose the TMRKZ folder.
    It says «غير موقّع», lists what differs → «رفع الملفات المختلفة» → tick «أعتمد هذا الإصدار غير الموقّع» → write a reason →
    «اعتماد وتطبيق». The maintenance worker backs up, applies, rebuilds, checks, and puts the old code back by itself if the
    check fails.
  WAY 2 — when «مركز التحديث» refuses the folder because it has no signature (the VM still runs a release before 30 Nov):
    UPDATE_DRAG_HERE.cmd (press Enter = the TMRKZ folder) or VM_TOOL option 2. After that, way 1 works.

  A folder whose signature is WRONG is always refused (it was changed after signing).
  If you want it signed: on the PC that holds the signing key, after the work is on GitHub: sh ops/update/make-release.sh

TESTED (16 Dec, on a separate copy on the PC, not on the VM): from the release before (345cd32) to this folder by way 1:
  12 files added, 63 changed, 926 the same; applied and running again in under a minute, without internet.

NEW ON 16 DEC 2026, EVENING (no database change, no new images, no new library)
  - ADDING A PERSON IS ONE FORM, THE SAME FOR EVERYBODY: «إضافة مستخدم» → who (name, military number or User ID) → what they will
    do → where. An ordinary user, «مدير صلاحيات الوحدة» (who adds others) and «مدير نظام» are added the same way; for a system
    administrator it also asks for a reason. «مديرو النظام ← إضافة مدير نظام» opens the same form.
  - A new «مدير صلاحيات الوحدة» can add people from the first day. One appointed BEFORE this update cannot until you give them
    «إضافة المستخدمين إلى الوحدة» in «إدارة الصلاحيات».
  - Someone added by User ID can sign in both ways (the form and «الدخول الآلي»); the second way used to be refused.
  - «الاعتمادات» lists everything that waits for the person. It was empty for approvers while requests waited for them.
  - «طلب صلاحية» and «طلب جديد» are shorter and clearer; the decision buttons are right under the reason.
  - The home page shows no «0» for what a person may not see, and offers only the pages that open for them.

''')
edit('START_HERE.txt', [('NEW ON 16 DEC 2026 (no database change, no new images since 30 Nov)', 'NEW ON 16 DEC 2026, MORNING (also in this one; no database change, no new images since 30 Nov)')])
between('TMRKZ_COPY_TO_VM.txt', 'The folder TMRKZ next to this file is GitHub main 345cd32', 'No database change since 30 Nov', f'''The folder TMRKZ next to this file is GitHub main 3ce44c2 (up to ADR-132) + the work of 16 Dec evening (ADR-133),
release {NEW}: {N} files, 76 MB, NOT SIGNED, each file checked on this USB
against TMRKZ\\release\\MANIFEST.tsv. It is the only code folder on this USB.
The easy way: the browser «مركز التحديث» - choose the folder and accept it unsigned (a VM on a release before 30 Nov refuses it:
then UPDATE_DRAG_HERE.cmd or VM_TOOL option 2; see START_HERE.txt).
''')
edit('0_HOW_IT_WORKS.html', [
    ('30 Nov 2026: <b>TMRKZ</b> is the ONLY code folder on this USB — the new SIGNED code (release ' + OLD + '). Apply it in the browser: <b>«مركز التحديث» → choose the folder</b> — nothing to run.',
     '16 Dec 2026, evening: <b>TMRKZ</b> is the ONLY code folder on this USB — the new code (release ' + NEW + ', not signed). Apply it in the browser: <b>«مركز التحديث» → choose the folder → accept it unsigned</b>. A VM on a release before 30 Nov refuses it: use UPDATE_DRAG_HERE.cmd.'),
    ('the signed release ' + OLD + ' (nothing to run): only the files that differ are uploaded, checked and applied by the maintenance worker; later an unsigned folder is accepted too, with your approval',
     'release ' + NEW + ', not signed: accepted with your approval by a VM on a release of 30 Nov or later; only the files that differ are uploaded, checked and applied by the maintenance worker'),
])
print('guides name', NEW)

# 3. the list of every file of the package, then each file read back from the USB
names = []
for d, _, fs in os.walk(U):
    names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))  # the second: the owner's own notes
write(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
bad = [p for p, h in after.items() if sha(T + '/' + p) != h]
extra = sorted(set(n[6:] for n in names if n.startswith('TMRKZ/')) - set(after) - {'release/MANIFEST.tsv', 'release/RELEASE.json', 'release/SHA256SUMS'})
print('package:', len(names), 'files listed; TMRKZ:', len(after) - len(bad), 'of', len(after), 'match the list; not in the list:', extra, 'bad:', bad)
