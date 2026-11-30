# One TMRKZ folder on the USB (owner, 30 Nov 2026: «there are multiple folders have TMRKZ, only keep one that has everything»).
# 2_FIRST_BROWSER_UPDATE (a duplicate), 9_SUPERSEDED_DO_NOT_APPLY, 1_VM_FORCE_RELEASE and 1_VM_BOOTSTRAP (older code) were removed;
# this points the tools and guides at the one folder TMRKZ. The .cmd files keep CRLF and ASCII.
# Usage: python -I docs/evidence/start-fresh-20261130/usb-one-folder.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')


def read(p):
    return io.open(p, encoding='utf-8', newline='').read()


def write(p, s):
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


def rep(s, a, b, count=1, name=''):
    n = s.count(a)
    assert n == count, f'{name}: expected {count} of {a!r}, found {n}'
    return s.replace(a, b)


# ---- UPDATE_DRAG_HERE.cmd: Enter uses the one TMRKZ folder ----
p = U + '/UPDATE_DRAG_HERE.cmd'
s = read(p)
s = rep(s, '%~dp02_FIRST_BROWSER_UPDATE\\TMRKZ', '%~dp0TMRKZ', 3, 'drag')
write(p, s)

# ---- CONNECT_VM.cmd: start.sh from TMRKZ; options F and 7 retired with a pointer ----
p = U + '/CONNECT_VM.cmd'
s = read(p)
s = rep(s, '%SCRIPTDIR%2_FIRST_BROWSER_UPDATE\\TMRKZ\\start.sh', '%SCRIPTDIR%TMRKZ\\start.sh', 1, 'newstart')
s = rep(s, 'echo    F   FORCE THE CODE TO THE RELEASE (when the backend does not compile)',
        'echo    F   retired: update the code with the browser Update Center or UPDATE_DRAG_HERE.cmd', 1, 'menu F')
s = rep(s, 'echo    7   First setup                (send the bootstrap folder)',
        'echo    7   retired: the code is in the folder TMRKZ on this USB', 1, 'menu 7')
s = rep(s, 'echo  Keep the folder 1_VM_FORCE_RELEASE next to this tool.',
        'echo  Option F is retired - the code is in the folder TMRKZ on this USB.\r\n'
        'echo  Update it in the browser: system settings, maintenance, Update Center - choose the TMRKZ folder.\r\n'
        'echo  Or drag the TMRKZ folder onto UPDATE_DRAG_HERE.cmd.', 1, 'force msg')
s = rep(s, 'echo  Folder 1_VM_BOOTSTRAP not found next to this tool.',
        'echo  Option 7 is retired - the code is in the folder TMRKZ on this USB.\r\n'
        'echo  Update it in the browser Update Center, or drag the TMRKZ folder onto UPDATE_DRAG_HERE.cmd.', 1, 'boot msg')
assert '\r\n' in s and '\n' not in s.replace('\r\n', ''), 'CONNECT_VM.cmd must stay CRLF'
write(p, s)

NOTE = ('30 Nov 2026: ONE code folder only - TMRKZ. The folders 2_FIRST_BROWSER_UPDATE, 1_VM_FORCE_RELEASE, 1_VM_BOOTSTRAP and '
        '9_SUPERSEDED_DO_NOT_APPLY were removed (a duplicate and older code). Where this text names them, use TMRKZ; '
        'CONNECT_VM.cmd options F and 7 are retired (update with the browser Update Center or UPDATE_DRAG_HERE.cmd).')

# ---- START_HERE.txt: the top section names the one folder ----
p = U + '/START_HERE.txt'
s = read(p)
s = rep(s, '>>> THE UPDATE: the folder TMRKZ next to this file (the same in 2_FIRST_BROWSER_UPDATE\\TMRKZ) is the NEW code — SIGNED <<<',
        '>>> THE UPDATE: the folder TMRKZ next to this file is the NEW code — SIGNED. It is the ONLY code folder on this USB. <<<', 1, 'start top')
s = rep(s, '  Also possible: UPDATE_DRAG_HERE.cmd (press Enter = 2_FIRST_BROWSER_UPDATE\\TMRKZ) or VM_TOOL option 2.',
        '  Also possible: UPDATE_DRAG_HERE.cmd (press Enter = the TMRKZ folder) or VM_TOOL option 2.', 1, 'start alt')
a = s.index('DO NOT USE AFTER THIS UPDATE (older code)')
b = s.index('NEVER touch on the VM', a)
s = s[:a] + ('REMOVED FROM THIS USB (30 Nov): 2_FIRST_BROWSER_UPDATE (a copy of TMRKZ), 1_VM_FORCE_RELEASE and 1_VM_BOOTSTRAP\n'
             '  (older code 100f51d) and 9_SUPERSEDED_DO_NOT_APPLY (older code). The 27 Nov guide below still names them: read TMRKZ\n'
             '  instead. CONNECT_VM.cmd options F and 7 are retired; options 2, 3, 6, 8, 9 work as before.\n\n') + s[b:]
write(p, s)

# ---- TMRKZ_COPY_TO_VM.txt ----
p = U + '/TMRKZ_COPY_TO_VM.txt'
s = read(p)
s = rep(s, 'against TMRKZ\\release\\MANIFEST.tsv. The same folder is in 2_FIRST_BROWSER_UPDATE\\TMRKZ.',
        'against TMRKZ\\release\\MANIFEST.tsv. It is the only code folder on this USB.', 1, 'copy')
s = s.replace('(CONNECT_VM.cmd -> F holds the OLDER release 100f51d: do not use it for this update.)',
              '(CONNECT_VM.cmd option F is retired.)')
write(p, s)

# ---- 0_HOW_IT_WORKS.html: banner ----
p = U + '/0_HOW_IT_WORKS.html'
s = read(p)
i = s.index('30 Nov 2026: the folders <b>TMRKZ</b>')
j = s.index('</div>', i)
s = s[:i] + ('30 Nov 2026: <b>TMRKZ</b> is the ONLY code folder on this USB — the new SIGNED code (release 20261130-040825-1f4b2de-local). '
             'Apply it in the browser: <b>«مركز التحديث» → choose the folder</b> — nothing to run. 2_FIRST_BROWSER_UPDATE, '
             '1_VM_FORCE_RELEASE, 1_VM_BOOTSTRAP and 9_SUPERSEDED_DO_NOT_APPLY were removed (a copy and older code); where this page '
             'names them, use TMRKZ. See START_HERE.txt.') + s[j:]
write(p, s)

# ---- 0_COMMANDS.txt / .html and the delivery guide: a note on top ----
p = U + '/0_COMMANDS.txt'
s = read(p)
s = s.replace('2_FIRST_BROWSER_UPDATE\\TMRKZ\\start.sh', 'TMRKZ\\start.sh')
write(p, NOTE + '\n\n' + s)
for p in (U + '/0_COMMANDS.html', U + '/3_GUIDE/TMRKZ_FINAL_DELIVERY_GUIDE.html'):
    s = read(p)
    k = s.index('<body')
    k = s.index('>', k) + 1
    banner = ('<div style="border:2px solid #b45309;background:#fff7ed;color:#1a2233;padding:10px 14px;margin:10px;border-radius:8px;'
              'font-weight:600">' + NOTE + '</div>')
    write(p, s[:k] + banner + s[k:])
print('tools and guides point at the one TMRKZ folder')
