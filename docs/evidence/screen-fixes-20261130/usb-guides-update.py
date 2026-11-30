# USB guides for release 20261130-051949-f7c1ffa (30 Nov 2026; ADR-126...130 and the three screen fixes).
# Usage: python -I docs/evidence/screen-fixes-20261130/usb-guides-update.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')
OLD, NEW = '20261130-050617-123c735', '20261130-051949-f7c1ffa'


def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    for a, b in pairs:
        assert a in s, f'{name}: {a[:60]!r} not found'
        s = s.replace(a, b)
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


edit('START_HERE.txt', [
    ('release ' + OLD + ': 981 files,', 'release ' + NEW + ': 983 files,'),
    ('    = GitHub main 123c735 (30 Nov 2026, ADR-126 ... ADR-130).',
     '    = GitHub main f7c1ffa (30 Nov 2026, ADR-126 ... ADR-130 and three screen fixes).'),
    ('    إعدادات التكامل ← المساعد الذكي» (server, model, key, test). Without one the assistant says the model is off.',
     '    إعدادات التكامل ← المساعد الذكي» (server, model, key, test). Without one the assistant says the model is off.\n'
     '  - The home map\'s «طبقات», «الفلاتر» and «عرض حسب» work; «طلبات الصلاحية» re-routes a request whose applicant moved\n'
     '    units («إعادة توجيه الطلب إلى …»); the Keycloak card names the real sign-in button.'),
])
edit('TMRKZ_COPY_TO_VM.txt', [
    ('GitHub main 123c735 (30 Nov 2026, ADR-126 ... ADR-130),', 'GitHub main f7c1ffa (30 Nov 2026, ADR-126 ... ADR-130 and screen fixes),'),
    ('release ' + OLD + ': 981 files,', 'release ' + NEW + ': 983 files,'),
])
edit('0_HOW_IT_WORKS.html', [(OLD, NEW)])
print('guides updated to', NEW)
