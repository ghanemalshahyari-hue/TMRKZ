# USB guides for release 20261130-063208-d102766 (30 Nov 2026; ADR-126...131).
# Usage: python -I docs/evidence/edge105-empty-20261130/usb-guides-update.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')
OLD, NEW = '20261130-051949-f7c1ffa', '20261130-063208-d102766'


def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    for a, b in pairs:
        assert a in s, f'{name}: {a[:60]!r} not found'
        s = s.replace(a, b)
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


edit('START_HERE.txt', [
    ('release ' + OLD + ': 983 files,', 'release ' + NEW + ': 986 files,'),
    ('    = GitHub main f7c1ffa (30 Nov 2026, ADR-126 ... ADR-130 and three screen fixes).',
     '    = GitHub main d102766 (30 Nov 2026, ADR-126 ... ADR-131).'),
    ('  - The home map\'s «طبقات», «الفلاتر» and «عرض حسب» work;',
     '  - EMPTY PAGES FIXED (ADR-131): the work PC\'s Edge 105 has no «dvh» CSS unit, which made the screens collapse under\n'
     '    the top bar. Fixed in this release (the same change you applied with sed on 30 Nov). If a screen is ever empty again,\n'
     '    wait 8 seconds: «لم تظهر هذه الشاشة» names the cause («نسخ التفاصيل»).\n'
     '  - The https certificate folder (ops/tls/private) is now protected: no update writes or deletes it (the 27 Nov browser\n'
     '    update had deleted it; it was restored on the VM on 30 Nov). The drag tool only overwrites files and is safe.\n'
     '  - VM checks, read-only: sh ops/vm/page-check.sh (empty page) and sh ops/vm/proxy-check.sh (https), run with sudo in\n'
     '    /data/TMRKZ.\n'
     '  - The home map\'s «طبقات», «الفلاتر» and «عرض حسب» work;'),
])
edit('TMRKZ_COPY_TO_VM.txt', [
    ('GitHub main f7c1ffa (30 Nov 2026, ADR-126 ... ADR-130 and screen fixes),', 'GitHub main d102766 (30 Nov 2026, ADR-126 ... ADR-131),'),
    ('release ' + OLD + ': 983 files,', 'release ' + NEW + ': 986 files,'),
])
edit('0_HOW_IT_WORKS.html', [(OLD, NEW)])
print('guides updated to', NEW)
