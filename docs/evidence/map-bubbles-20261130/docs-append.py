# Status and traceability for the map bubbles and occupied ground (owner, 30 Nov 2026: «fix the UI issue here … for all pages»).
#   python -I docs/evidence/map-bubbles-20261130/docs-append.py
import io


def append(path, text):
    s = io.open(path, encoding='utf-8', newline='').read().rstrip('\r\n')
    io.open(path, 'w', encoding='utf-8', newline='').write(s + '\n' + text)


append('docs/TRACEABILITY.md', '''| FIX-MAP-BUBBLES (owner 30 Nov 2026) | Group bubbles fit their two lines on every map (count larger, word smaller, circle sized; the count's collision box padded so names make way): request maps, editors, site setup (`siteLayers.clusterCountLayout`, `CLUSTER_RADIUS`) and «الموقف العملياتي» (sites and units) | MapLibre style validator (all layers valid); Edge on :8088 (map pages load, no layer error) |
| FIX-OCCUPIED-ZOOM (owner 30 Nov 2026) | Occupied ground (other units' camps and areas: outlines, markers, «منطقة التمركز رقم …») shows only where sites stand on their own (zoom ≥ 11, `OCCUPIED_FROM_ZOOM`); its names no longer overlap (`RequestMap` occ-*, `SiteSetupPage` setup-occ-*) | same |
''')

append('docs/STATUS.md', '''
## Map bubbles and occupied ground on every map (30 Nov 2026; owner)
- **Owner's picture:** «3 مواقع» spilled out of its bubble, and the occupied camps' red markers and long names «منطقة التمركز رقم …» lay
  over the bubbles and each other.
- **Fixed on every map:** a group bubble fits its two lines (the count larger, the word smaller, the circle sized for them) and keeps
  other names off it — the request maps and editors, site setup, and «الموقف العملياتي» (sites and units). Occupied ground appears only
  from the zoom where sites stand on their own (11, where the bubbles open); while grouped the camps are inside the bubbles. Its names
  no longer overlap one another.
- **Tests:** MapLibre's style validator accepts every new layer; the map pages load on :8088 without a layer error. Not seen in the
  browser with grouped sites (this PC has one site).
''')
print('docs appended')
