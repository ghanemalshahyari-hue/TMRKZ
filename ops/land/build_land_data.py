#!/usr/bin/env python3
"""Buildings and roads of the UAE for «المباني والطرق» (ADR-157): one compact .landdata file from the Overture Maps GeoParquet files.

Only on a computer with internet, never on the server. Preparation (about 220 MB):
  uv venv venv && uv pip install --python venv duckdb overturemaps shapely
  for t in building segment division_area; do overturemaps download --bbox=51.4,22.5,56.5,26.2 -f geoparquet -r <release> -t $t -o $t.parquet; done
Then:  python ops/land/build_land_data.py <folder of the three files> <release> <output folder>
The file is loaded in the program: «إدارة النظام» ← «إدارة الخرائط» ← «اختيار ملف».

The file is gzip text. Line 1: a JSON header with the counts, the source, the licence and the outline of the country. Then one line for
each feature, coordinates as whole millionths of a degree, each after the first as its difference from the one before:
  B<TAB>polygon|polygon…     polygon = ring;ring…     ring = x y dx dy dx dy …   (the closing point is left out)
  R<TAB>group<TAB>name<TAB>number<TAB>x y dx dy …      group: M main, L local, S service, T track
"""
import gzip, io, json, os, sys
import duckdb, shapely
from shapely import wkb
from shapely.geometry import mapping

SRC, RELEASE, OUT = sys.argv[1], sys.argv[2], sys.argv[3]
GROUP = {'motorway': 'M', 'trunk': 'M', 'primary': 'M', 'secondary': 'M', 'tertiary': 'L', 'residential': 'L', 'unclassified': 'L',
         'living_street': 'L', 'service': 'S', 'track': 'T', 'unknown': 'T'}  # paths for walking and riding are not roads

c = duckdb.connect()
c.sql("install spatial; load spatial; set geometry_always_xy = true")
f = lambda t: f"'{SRC}/{t}.parquet'".replace('\\', '/')
c.sql(f"create table land as select ST_Union_Agg(geometry) g from {f('division_area')} where country = 'AE' and subtype = 'country'")
outline = wkb.loads(bytes(c.sql("select ST_AsWKB(g) from land").fetchall()[0][0]))
shapely.prepare(outline)


def rows(sql):
    cur = c.execute(sql)
    while part := cur.fetchmany(50_000):
        geoms = shapely.from_wkb([bytes(r[0]) for r in part])
        inside = shapely.intersects(outline, geoms)
        yield from ((g, r) for g, r, i in zip(geoms, part, inside) if i)


def run(points, closed):
    q = [(round(x * 1e6), round(y * 1e6)) for x, y in points]
    q = [p for i, p in enumerate(q) if i == 0 or p != q[i - 1]]
    if closed:
        q = q[:-1]
    if len(q) < (3 if closed else 2):
        return None
    out = [f'{q[0][0]} {q[0][1]}']
    out += [f'{b[0] - a[0]} {b[1] - a[1]}' for a, b in zip(q, q[1:])]
    return ' '.join(out)


BOX = "ST_Extent(ST_MakeEnvelope(51.4, 22.5, 56.5, 26.2))"  # near things stay near in the file: smaller, and quicker to read later
lines, n = [], {'B': 0, 'R': 0}
for g, _ in rows(f"select ST_AsWKB(geometry) from {f('building')} where not coalesce(is_underground, false) order by ST_Hilbert(ST_Centroid(geometry), {BOX})"):
    polygons = []
    for p in getattr(g, 'geoms', [g]):
        rings = [run(p.exterior.coords, True)] + [run(i.coords, True) for i in p.interiors]
        if rings[0]:
            polygons.append(';'.join(r for r in rings if r))
    if polygons:
        lines.append('B\t' + '|'.join(polygons))
        n['B'] += 1
clean = lambda s: ' '.join((s or '').split())[:120]
for g, (_, cls, ar, primary, ref) in rows(f"""
        select ST_AsWKB(geometry), class, names.common['ar'], names.primary,
               list_filter(routes, lambda r: r.ref is not null and r.network like 'AE%')[1].ref
          from {f('segment')} where subtype = 'road' and class in ({','.join(repr(k) for k in GROUP)})
         order by ST_Hilbert(ST_Centroid(geometry), {BOX})"""):
    line = run(g.coords, False)
    if line:
        lines.append(f'R\t{GROUP[cls]}\t{clean(ar or primary)}\t{clean(ref)}\t{line}')
        n['R'] += 1

shape = shapely.set_precision(outline.simplify(0.002), 1e-5)
head = {'format': 'tmrkz-land', 'version': 1, 'region': 'الإمارات العربية المتحدة', 'source': 'Overture Maps', 'release': RELEASE,
        'licence': 'ODbL 1.0', 'attribution': '© OpenStreetMap contributors, Microsoft, TomTom, Overture Maps Foundation',
        'buildings': n['B'], 'roads': n['R'], 'coverage': mapping(shape)}
path = os.path.join(OUT, f'uae-buildings-roads-{RELEASE[:10]}.landdata')
with open(path, 'wb') as raw, gzip.GzipFile('', 'wb', 9, raw, 0) as z, io.TextIOWrapper(z, 'utf-8', newline='\n') as t:
    t.write(json.dumps(head, ensure_ascii=False, separators=(',', ':')) + '\n')
    t.write('\n'.join(lines) + '\n')
print(path, os.path.getsize(path), 'bytes;', n)
