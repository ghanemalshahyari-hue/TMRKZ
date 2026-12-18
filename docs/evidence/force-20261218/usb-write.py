# Option F of CONNECT_VM.cmd back on the USB (owner, 18 Dec 2026): the tool, its two VM scripts, the guides and the checksum list.
# Usage: python -I usb-write.py <folder> F:/TMRKZ_FINAL_20261127_2de0978
# <folder> holds tmrkz-force-update.sh (here) and CONNECT_VM.cmd + tmrkz-app-vm.sh, which name the organisation's addresses and stay off this
# public repository (on the USB, and on the PC that made it under ops/local/.generated/force-20261218-private/).
import hashlib, io, os, sys
SRC, U = sys.argv[1].rstrip('/'), sys.argv[2].rstrip('/')
def put(dst, data):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    with open(dst, 'wb') as f:
        f.write(data); f.flush(); os.fsync(f.fileno())
def edit(name, pairs):
    p = U + '/' + name; s = io.open(p, encoding='utf-8', newline='').read()
    for a, b in pairs:
        assert s.count(a) == 1, (name, s.count(a), a[:60])
        s = s.replace(a, b)
    return p, s.encode('utf-8')
guides = [
    edit('START_HERE.txt', [
        ('(updated 17 Dec 2026, late evening)', '(updated 18 Dec 2026, morning)'),
        ('''HOW TO APPLY IT
  FIRST, ALWAYS''', '''HOW TO APPLY IT — THE EASY WAY (18 Dec): CONNECT_VM.cmd → F → type YES
    F sends this TMRKZ folder and writes EVERY file of it on the VM after checking each against the signed list, moves aside old
    source files the release no longer has, then starts TMRKZ (several minutes). If the start fails it puts everything back by itself.
    It asks your PAM password (twice) and your sudo password. First time on this PC: S, and your PAM login.
    The update page of the browser and VM_TOOL are not needed for it.

  FIRST, ALWAYS'''),
        ('  instead. CONNECT_VM.cmd options F and 7 are retired; options 2, 3, 6, 8, 9 work as before.', '  instead. CONNECT_VM.cmd option 7 is retired; F is back since 18 Dec (it forces this TMRKZ folder); 2, 3, 6, 8, 9 work as before.'),
    ]),
    edit('TMRKZ_COPY_TO_VM.txt', [('(CONNECT_VM.cmd option F is retired.)', '(The easiest way: CONNECT_VM.cmd option F - it sends this folder, writes every file and starts TMRKZ.)')]),
    edit('SECURITY_AND_USAGE.txt', [('the one TMRKZ folder (First setup and Force were retired on 30 Nov 2026).', 'the one TMRKZ folder (First setup was retired on 30 Nov 2026; Force came back on 18 Dec for this TMRKZ folder).')]),
]
files = [(SRC + '/CONNECT_VM.cmd', U + '/CONNECT_VM.cmd'), (SRC + '/tmrkz-force-update.sh', U + '/0_UPDATE_TOOL/tmrkz-force-update.sh'),
         (SRC + '/tmrkz-app-vm.sh', U + '/0_UPDATE_TOOL/tmrkz-app-vm.sh')]
if '--write' not in sys.argv:
    sys.exit('trial only: every guide text was found, nothing written')
for a, b in files:
    put(b, open(a, 'rb').read())
for p, b in guides:
    put(p, b)
def sha(p):
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for c in iter(lambda: f.read(1 << 20), b''): h.update(c)
    return h.hexdigest()
names = []
for d, _, fs in os.walk(U):
    names += [os.path.relpath(os.path.join(d, f), U).replace('\\', '/') for f in fs]
names = sorted(n for n in names if n not in ('SHA256SUMS.txt', 'New Text Document.txt'))
put(U + '/SHA256SUMS.txt', ''.join(f'{sha(U + "/" + n)} *{n}\n' for n in names).encode('utf-8'))
bad = [b for a, b in files if sha(a) != sha(b)]
print('written; differ from this PC:', bad, '- listed:', len(names))
