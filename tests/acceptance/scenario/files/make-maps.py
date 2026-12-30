"""Invented maps for the trial of «إدارة الخرائط» (ADR-155): squares and numbers, no real map and no real place. Usage: make-maps.py OUT"""
import os, random, sqlite3, struct, sys, zipfile
from io import BytesIO
from PIL import Image, ImageDraw, ImageFont, TiffImagePlugin

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
font = lambda s: ImageFont.truetype('frontend/public/fonts/NotoSansArabic.ttf' if os.path.exists('frontend/public/fonts/NotoSansArabic.ttf') else 'arial.ttf', s)


def sheet(label, w, h, ground, seed):
    """A sheet that looks printed: contours, a grid, a road, a white margin."""
    random.seed(seed)
    i = Image.new('RGB', (w, h), ground)
    d = ImageDraw.Draw(i)
    for k in range(60):
        x, y, r = random.randint(0, w), random.randint(0, h), random.randint(20, w // 6)
        d.ellipse((x - r, y - r * 0.7, x + r, y + r * 0.7), outline=(176, 128, 84), width=2)
    for k in range(0, w, 200):
        d.line((k, 0, k, h), fill=(70, 110, 150), width=2)
    for k in range(0, h, 200):
        d.line((0, k, w, k), fill=(70, 110, 150), width=2)
    d.line([(0, h * 0.3), (w * 0.4, h * 0.5), (w, h * 0.45)], fill=(178, 50, 40), width=10)
    d.text((w // 2, h // 2), label, font=font(w // 9), fill=(40, 30, 20), anchor='mm')
    return i


def geotiff(path, img, west, north, m, epsg, **kw):
    t = TiffImagePlugin.ImageFileDirectory_v2()
    t[33550] = (float(m), float(m), 0.0); t.tagtype[33550] = 12
    t[33922] = (0.0, 0.0, 0.0, float(west), float(north), 0.0); t.tagtype[33922] = 12
    t[34735] = (1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, epsg); t.tagtype[34735] = 3
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, tiffinfo=t, **kw)


f = out + '/لوحات تجريبية'
geotiff(f + '/250k/A.tif', sheet('250', 2400, 2000, (236, 228, 205), 1), 180000, 2760000, 60, 32640, compression='tiff_lzw')
for c in range(2):
    for r in range(2):
        geotiff(f'{f}/50k/B{r}{c}.tif', sheet(f'{r}{c}', 2000, 2000, (244, 240, 226), 10 + r * 2 + c), 205000 + c * 25000, 2735000 - r * 25000, 12.5, 32640,
                compression='jpeg' if c else 'tiff_adobe_deflate')
os.makedirs(f, exist_ok=True)
open(f + '/50k/broken.tif', 'wb').write(b'II*\0' + b'\0' * 60)
open(f + '/readme.txt', 'w').write('x')
geotiff(out + '/old-datum.tif', sheet('OLD', 900, 900, (240, 235, 215), 3), 300000, 2700000, 30, 32767)
sheet('PHOTO', 1200, 800, (225, 215, 190), 4).save(out + '/photo.jpg')

b = sqlite3.connect(':memory:')
if os.path.exists(out + '/ready.mbtiles'):
    os.remove(out + '/ready.mbtiles')
b = sqlite3.connect(out + '/ready.mbtiles')
b.executescript('create table metadata(name text, value text); create table tiles(zoom_level integer, tile_column integer, tile_row integer, tile_data blob);')
b.executemany('insert into metadata values(?,?)', [('name', 'خريطة جاهزة تجريبية'), ('format', 'png'), ('attribution', 'رسم تجريبي')])
for z in range(6, 11):
    n = 1 << z
    for x in range(int(n * (53 + 180) / 360), int(n * (55 + 180) / 360) + 1):
        for y in range(int(n * 0.4275), int(n * 0.4335) + 1):
            i = Image.new('RGB', (256, 256), (205, 222, 214) if (x + y) % 2 else (188, 208, 199))
            ImageDraw.Draw(i).text((128, 128), f'{z}/{x}/{y}', fill=(40, 60, 50), font=font(26), anchor='mm')
            o = BytesIO(); i.save(o, 'PNG', optimize=True)
            b.execute('insert into tiles values(?,?,?,?)', (z, x, n - 1 - y, o.getvalue()))
b.commit(); b.close()

open(out + '/lines.kml', 'w', encoding='utf-8').write('''<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>
<Placemark><name>مسار تجريبي</name><description><![CDATA[<img src=x onerror=alert(1)>]]></description><LineString><coordinates>53.9,24.1 54.2,24.3 54.6,24.2 54.9,24.5</coordinates></LineString></Placemark>
<Placemark><name>مساحة تجريبية</name><Polygon><outerBoundaryIs><LinearRing><coordinates>54.3,23.7 54.7,23.7 54.7,24 54.3,24 54.3,23.7</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>
<Placemark><name>نقطة تجريبية</name><Point><coordinates>54.1,23.9</coordinates></Point></Placemark></Document></kml>''')
open(out + '/notes.docx', 'wb').write(b'x')
print({n: os.path.getsize(os.path.join(p, n)) for p, _, fs in os.walk(out) for n in fs})
