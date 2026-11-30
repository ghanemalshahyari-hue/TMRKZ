# USB guides for release 20261130-050617-123c735 (30 Nov 2026; ADR-126...130).
# Usage: python -I docs/evidence/assistant-okf-20261130/usb-guides-update.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')
OLD, NEW = '20261130-040825-1f4b2de-local', '20261130-050617-123c735'


def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    for a, b in pairs:
        assert a in s, f'{name}: {a[:60]!r} not found'
        s = s.replace(a, b)
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


edit('START_HERE.txt', [
    ('release ' + OLD + ': 955 files,', 'release ' + NEW + ': 981 files,'),
    ('    = GitHub main 1f4b2de + the changes of 30 Nov 2026 (ADR-126 ... ADR-129), not yet committed to GitHub.',
     '    = GitHub main 123c735 (30 Nov 2026, ADR-126 ... ADR-130).'),
    ('  - The screens are in Arabic only, apart from TMRKZ, licence notices and names you type (Oracle, LDAP, Keycloak ...).',
     '  - The screens are in Arabic only, apart from TMRKZ, licence notices and names you type (Oracle, LDAP, Keycloak ...).\n'
     '  - «المساعد الذكي» answers ONLY through the AI model and ONLY from «دليل تمركز» (OKF, now 37 guides of the whole app):\n'
     '    no answer is written in the code any more. On the VM it needs a model server: set it in «إعدادات النظام ←\n'
     '    إعدادات التكامل ← المساعد الذكي» (server, model, key, test). Without one the assistant says the model is off.'),
])
edit('TMRKZ_COPY_TO_VM.txt', [
    ('The folder TMRKZ next to this file is GitHub main 1f4b2de + the changes of 30 Nov 2026 (ADR-126 ... ADR-129),',
     'The folder TMRKZ next to this file is GitHub main 123c735 (30 Nov 2026, ADR-126 ... ADR-130),'),
    ('release ' + OLD + ': 955 files,', 'release ' + NEW + ': 981 files,'),
])
edit('0_HOW_IT_WORKS.html', [(OLD, NEW)])
print('guides updated to', NEW)
