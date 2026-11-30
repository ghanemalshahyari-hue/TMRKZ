# Updates the guides of the TMRKZ USB folder for release 20261130-040825-1f4b2de-local (30 Nov 2026; ADR-126...129).
# Usage: python -I docs/evidence/start-fresh-20261130/usb-guides-update.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')
RELEASE = '20261130-040825-1f4b2de-local'


def read(p):
    return io.open(p, encoding='utf-8', newline='').read()


def write(p, s):
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


# ---- START_HERE.txt: a new top section; the 27 Nov guide below it stays ----
p = U + '/START_HERE.txt'
s = read(p)
cut = s.index('THE TEXT BELOW IS THE 27 NOV GUIDE')
cut = s.rindex('=====', 0, cut)
cut = s.rindex('\n', 0, cut) + 1
top = r'''TMRKZ — START HERE  (updated 30 Nov 2026)
===============================================================================================================

>>> THE UPDATE: the folder TMRKZ next to this file (the same in 2_FIRST_BROWSER_UPDATE\TMRKZ) is the NEW code — SIGNED <<<
    release RELEASE: 955 files, signed with the key the VM already trusts (450e633c...).
    = GitHub main 1f4b2de + the changes of 30 Nov 2026 (ADR-126 ... ADR-129), not yet committed to GitHub.

HOW TO APPLY IT — NOTHING TO RUN
  In the browser on the VM's address: «إعدادات النظام ← الصيانة والتحديث ← مركز التحديث» → «اختيار مجلد TMRKZ»
  → choose the TMRKZ folder (copied from this USB to the Desktop, or the folder that holds it).
  It shows «موقّع ✓», compares with the VM and uploads only what differs → «رفع الملفات المختلفة» → write a reason →
  «اعتماد وتطبيق». The maintenance worker backs up, applies, rebuilds, checks, and puts the old code back by itself if the
  check fails.
  Also possible: UPDATE_DRAG_HERE.cmd (press Enter = 2_FIRST_BROWSER_UPDATE\TMRKZ) or VM_TOOL option 2.

  FROM NOW ON: «مركز التحديث» also takes a folder that is NOT signed (e.g. prepared on the home PC). The app reads the folder,
  lists its files itself and asks you to tick «أعتمد هذا الإصدار غير الموقّع» (written to the audit). A folder whose signature
  is WRONG is still refused (it was changed after signing). THIS first update must be the signed folder: the VM's current
  maintenance worker accepts nothing else.

WHAT IT BRINGS
  - «البدء من جديد» in «إعدادات النظام» (system administrator only):
      «حذف الوحدات»: chosen units with everything under them, or «كل الوحدات القابلة للحذف» — with the people who belong only
      there (their accounts and permissions), their stationing, deployment areas, site links and requests.
      «حذف جميع الطلبات»: every request of every kind; what approved requests put in force stays.
      «حذف الطلب نهائياً» on a request's page.
      Always: an exact preview first, a reason, and typing «حذف نهائي». Nothing can be undone — back up first.
    Which units may go: units added in TMRKZ, and HR units the HR sync already retired because HR no longer has them.
    An HR unit still in the HR source would come back with the next hourly sync, so it is refused with that reason.
    «Level 1 (تجريبي)» is the root of the HR DEMO organisation: if the VM still syncs from the demo Oracle, point
    «مصدر الموارد البشرية» to the real one first; after the next sync the demo units are retired and can be deleted.
    The root «المؤسسة (تهيئة أولى)» is never deleted (it holds the admin and developer accounts).
  - A map that cannot draw on a PC (no WebGL2) now says so inside its own box; the rest of the page keeps working.
  - An empty screen explains itself after 8 seconds: «لم تظهر هذه الشاشة» lists what failed and what the browser lacks.
    If the home page is still empty on the VM: take a picture of that panel (or press «نسخ التفاصيل») and send it.
  - «مركز التحديث» asks to run nothing (above).
  - The screens are in Arabic only, apart from TMRKZ, licence notices and names you type (Oracle, LDAP, Keycloak ...).

DATABASE: ONE new migration (V70). It only adds the controlled delete guard «البدء من جديد» needs; the backend applies it by
  itself when it starts with the new code. Take a database backup first if you want one (0_COMMANDS.txt, backup).
  No library (pom.xml / package.json), Dockerfile, Compose or start.sh change: the image parts already on the VM stay valid.

SEEN IN YOUR VM LOG (30 Nov 06:46): "map-data/ not found" — no map package is installed on the VM, so maps there show no
  background. That is separate from the empty home page.

DO NOT USE AFTER THIS UPDATE (older code): 1_VM_FORCE_RELEASE and 1_VM_BOOTSTRAP (100f51d, 27 Nov), and everything in
  9_SUPERSEDED_DO_NOT_APPLY — including TMRKZ_5acc0a1_unsigned_20261129 (the unsigned folder of 29 Nov, moved there today).

NEVER touch on the VM: .env, certs/, data/, backups/, map-data/, map-runtime/, ops/local/.generated/,
docker-compose.dc-hosts.yml (or any other docker-compose.*.yml). The tools never send them.

'''.replace('RELEASE', RELEASE)
nl = '\r\n' if '\r\n' in s else '\n'
write(p, top.replace('\n', nl) + s[cut:])

# ---- TMRKZ_COPY_TO_VM.txt: the header names the signed release ----
p = U + '/TMRKZ_COPY_TO_VM.txt'
s = read(p)
cut = s.index('It holds ONLY what the app needs')
head = r'''TMRKZ folder - the updated code, to copy to the VM (30 Nov 2026)
=================================================================

The folder TMRKZ next to this file is GitHub main 1f4b2de + the changes of 30 Nov 2026 (ADR-126 ... ADR-129),
release RELEASE: 955 files, 76 MB, SIGNED (key 450e633c..., the one the VM trusts), each file checked
against TMRKZ\release\MANIFEST.tsv. The same folder is in 2_FIRST_BROWSER_UPDATE\TMRKZ.
The easy way: the browser «مركز التحديث» - choose the folder, nothing to run (see START_HERE.txt).
ONE database migration (V70), applied by the backend itself; no library, Dockerfile, Compose or start.sh change:
the images already on the VM stay valid.

'''.replace('RELEASE', RELEASE)
rest = s[cut:].replace('(not signed this time)', '(signed)')
rest = rest.replace('(CONNECT_VM.cmd -> F holds the OLDER signed release 100f51d: do not use it for this update.)',
                    '(CONNECT_VM.cmd -> F holds the OLDER release 100f51d: do not use it for this update.)')
write(p, head + rest)

# ---- 0_HOW_IT_WORKS.html: the banner and the browser step ----
p = U + '/0_HOW_IT_WORKS.html'
s = read(p)
i = s.index('29 Nov 2026: the folder <b>TMRKZ</b> now holds')
j = s.index('</div>', i)
s = s[:i] + ('30 Nov 2026: the folders <b>TMRKZ</b> and <b>2_FIRST_BROWSER_UPDATE\\TMRKZ</b> hold the new SIGNED code (release '
             + RELEASE + '). Apply it in the browser: <b>«مركز التحديث» → choose the folder</b> — nothing to run. From then on an '
             'unsigned folder is accepted too, with your explicit approval. 1_VM_FORCE_RELEASE and 1_VM_BOOTSTRAP hold the older '
             'release 100f51d: do not apply them. See START_HERE.txt.') + s[j:]
a = ('<b>Browser «مركز التحديث» → choose 2_FIRST_BROWSER_UPDATE\\TMRKZ</b><span>the signed release 20261127-071808-100f51d: only the '
     'files that differ are uploaded, checked and applied by the maintenance worker</span>')
assert s.count(a) == 1, 'browser step not found'
s = s.replace(a, '<b>Browser «مركز التحديث» → choose the TMRKZ folder</b><span>the signed release ' + RELEASE + ' (nothing to run): '
              'only the files that differ are uploaded, checked and applied by the maintenance worker; later an unsigned folder '
              'is accepted too, with your approval</span>')
write(p, s)
print('guides updated')
