# USB guides for release 20261130-065437-c29deed-local (30 Nov 2026: map bubbles and occupied ground on every map).
# Usage: python -I docs/evidence/map-bubbles-20261130/usb-guides-update.py F:/TMRKZ_FINAL_20261127_2de0978
import io
import sys

U = sys.argv[1].rstrip('/')
OLD, NEW = '20261130-063208-d102766', '20261130-065437-c29deed-local'


def edit(name, pairs):
    p = U + '/' + name
    s = io.open(p, encoding='utf-8', newline='').read()
    for a, b in pairs:
        assert a in s, f'{name}: {a[:60]!r} not found'
        s = s.replace(a, b)
    io.open(p, 'w', encoding='utf-8', newline='').write(s)


edit('START_HERE.txt', [
    ('release ' + OLD + ': 986 files,', 'release ' + NEW + ': 986 files,'),
    ('    = GitHub main d102766 (30 Nov 2026, ADR-126 ... ADR-131).',
     '    = GitHub main c29deed (ADR-126 ... ADR-131) + the map fix of 30 Nov evening (not yet committed to GitHub).'),
    ('  - EMPTY PAGES FIXED (ADR-131):',
     '  - MAPS: the group bubbles («3 مواقع», and sites + units in «الموقف العملياتي») fit their text, and the occupied camps\n'
     '    (red outlines, markers and «منطقة التمركز رقم …») show only once you zoom in to where sites stand on their own,\n'
     '    so nothing covers the bubbles or overlaps any more — on every map page.\n'
     '  - EMPTY PAGES FIXED (ADR-131):'),
])
edit('TMRKZ_COPY_TO_VM.txt', [
    ('GitHub main d102766 (30 Nov 2026, ADR-126 ... ADR-131),', 'GitHub main c29deed (ADR-126 ... ADR-131) + the 30 Nov map fix,'),
    ('release ' + OLD + ': 986 files,', 'release ' + NEW + ': 986 files,'),
])
edit('0_HOW_IT_WORKS.html', [(OLD, NEW)])
print('guides updated to', NEW)
