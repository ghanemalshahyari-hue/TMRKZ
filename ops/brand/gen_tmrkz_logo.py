#!/usr/bin/env python
"""Generates the «تمركز» (TMRKZ) brand in the same design as the owner's other applications («تنقل», «طقس», «إستدامة»,
«سند», «موسوعة»): the same hexagon badge frame, centre divider, palette, Cairo wordmark, gold divider and spaced Latin name.

Badge = every unit in its place:
  right half (read first in Arabic)  a map pin holding a camp, standing on its ground
  left half                          a unit and the units under it, with the dotted line of the family
The small mark (48 px and less) keeps one sign only: the pin with its camp.

Pure vector SVG, no font dependency: every letter is an outline shaped with HarfBuzz from Cairo (fonts/, SIL OFL 1.1, see
fonts/OFL.txt). Writes into ops/brand/out/:

  tmrkz-logo-primary.svg / -dark.svg    badge + «تمركز» + divider + Latin, light and dark (and .png, transparent)
  tmrkz-icon-mark.svg / -dark.svg       the badge alone
  tmrkz-small-mark.svg / -dark.svg      48 px and less: the pin only
  tmrkz-favicon-32.png, apple-touch-icon.png, pwa-icon-192.png, pwa-icon-512.png, preview.png

and into the application, so that every place shows the same mark (owner's approval, 28 Dec 2026):

  frontend/src/components/shell/brandArt.generated.ts     the badge, the small mark and the whole logo, coloured by theme.css
  frontend/public/favicon*.svg, notify-icon-192.png       the browser tab and the desktop notices
  ops/keycloak/themes/tmrkz/login/template.ftl            the whole logo of the identity provider's page

  python ops/brand/gen_tmrkz_logo.py            needs: fonttools uharfbuzz playwright (Edge installed)
"""
import base64
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[sys.argv.index('--out') + 1] if '--out' in sys.argv else os.path.join(ROOT, 'out')
FONTS = os.path.join(ROOT, 'fonts')
AR = 'تمركز'
LAT = sys.argv[sys.argv.index('--latin') + 1] if '--latin' in sys.argv else 'TMRKZ'

# the family palette («تنقل»), unchanged
LIGHT = dict(ink='#1E1813', brown='#6B4A2E', gold='#B0874A', paper='#FBF6EC', latin='#6B4A2E')
DARK = dict(ink='#E6E9EE', brown='#A58B6B', gold='#C29A5B', paper='#1D252F', latin='#CDB08A')

MARK_BOX = '90 37 420 420'
LOCKUP_BOX = '30 34 540 740'


def text_path(text, font_file, size, cx, baseline, spacing=0.0):
    """Shaped text -> (svg path d, width). `spacing` adds px between glyphs (Latin only: it would break Arabic joins)."""
    import uharfbuzz as hb
    from fontTools.pens.svgPathPen import SVGPathPen
    from fontTools.pens.transformPen import TransformPen
    from fontTools.ttLib import TTFont
    face = hb.Face(hb.Blob.from_file_path(font_file))
    buf = hb.Buffer()
    buf.add_str(text)
    buf.guess_segment_properties()
    hb.shape(hb.Font(face), buf, {})
    tt = TTFont(font_file)
    glyphs, order = tt.getGlyphSet(), tt.getGlyphOrder()
    s = size / face.upem
    advs = [p.x_advance * s for p in buf.glyph_positions]
    width = sum(advs) + spacing * (len(advs) - 1)
    x, parts = cx - width / 2, []
    for info, pos, adv in zip(buf.glyph_infos, buf.glyph_positions, advs):
        pen = SVGPathPen(glyphs, ntos=lambda v: f'{v:.2f}'.rstrip('0').rstrip('.'))
        glyphs[order[info.codepoint]].draw(
            TransformPen(pen, (s, 0, 0, -s, x + pos.x_offset * s, baseline - pos.y_offset * s)))
        parts.append(pen.getCommands())
        x += adv + spacing
    return ' '.join(p for p in parts if p), width


def frame(c, divider=True):
    return f'''
    <path d="M300,48 L466,128 V352 L300,446 L134,352 V128 Z" fill="{c['paper']}" stroke="{c['gold']}" stroke-width="12" stroke-linejoin="round"/>
    <path d="M300,74 L444,143 V340 L300,421 L156,340 V143 Z" fill="none" stroke="{c['gold']}" stroke-width="3" opacity=".7"/>''' + (f'''
    <path d="M300,96 V398" stroke="{c['gold']}" stroke-width="3" opacity=".45"/>''' if divider else '')


def camp_pin(c):
    """A map pin with a camp (a tent on its ground line) in its window."""
    return f'''
    <path d="M373,300 C360,272 323,254 323,212 A50,50 0 1 1 423,212 C423,254 386,272 373,300 Z" fill="{c['gold']}"/>
    <circle cx="373" cy="212" r="36" fill="{c['paper']}"/>
    <path d="M373,189 L398,229 H380 L373,215 L366,229 H348 Z" fill="{c['brown']}" stroke="{c['brown']}" stroke-width="4" stroke-linejoin="round"/>'''


def site(c):
    """Right half: the pin on the ground it occupies."""
    return f'''
    <g fill="none" stroke="{c['brown']}" stroke-width="8" stroke-linecap="round"><path d="M346,296 C328,300 319,307 319,315 C319,329 343,337 373,337 C403,337 427,329 427,315 C427,307 418,300 400,296"/></g>''' + camp_pin(c) + f'''
    <ellipse cx="373" cy="314" rx="15" ry="5" fill="{c['brown']}"/>'''


def units(c):
    """Left half: a unit and the three units under it, the dotted line of the family below."""
    return f'''
    <path d="M227,216 V244 M185,268 V252 a8,8 0 0 1 8,-8 H261 a8,8 0 0 1 8,8 V268 M227,244 V268" fill="none" stroke="{c['gold']}" stroke-width="7" stroke-linecap="round"/>
    <rect x="200" y="170" width="54" height="48" rx="7" fill="{c['brown']}"/>
    <path d="M213,204 L227,185 L241,204" fill="none" stroke="{c['paper']}" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/>
    <rect x="168" y="266" width="34" height="34" rx="6" fill="{c['gold']}"/>
    <rect x="210" y="266" width="34" height="34" rx="6" fill="{c['gold']}"/>
    <rect x="252" y="266" width="34" height="34" rx="6" fill="{c['gold']}"/>
    <path d="M179,333 H277" fill="none" stroke="{c['brown']}" stroke-width="8" stroke-linecap="round" stroke-dasharray="1 18.4"/>'''


def badge(c):
    return frame(c) + units(c) + site(c)


def small_badge(c):
    """48 px and less: one sign only (the pin), in the middle and as large as the frame allows."""
    return f'''
    <path d="M300,48 L466,128 V352 L300,446 L134,352 V128 Z" fill="{c['paper']}" stroke="{c['gold']}" stroke-width="22" stroke-linejoin="round"/>
    <g transform="translate(300 250) scale(1.9) translate(-373 -231)">{camp_pin(c)}
    </g>'''


def lockup(c, ar, lat, half):
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="{LOCKUP_BOX}" width="540" height="740" role="img">
  <title>{LAT} — {AR}</title>
  <!-- generated by ops/brand/gen_tmrkz_logo.py — edit the generator, not this file -->
  <g id="symbol">{badge(c)}
  </g>
  <path id="arabic-wordmark" d="{ar}" fill="{c['ink']}"/>
  <g id="divider" fill="{c['gold']}">
    <path d="M{300 - half:.1f},680 H284 M316,680 H{300 + half:.1f}" stroke="{c['gold']}" stroke-width="3"/>
    <path d="M300,672 l8,8 -8,8 -8,-8 z"/>
  </g>
  <path id="latin-wordmark" d="{lat}" fill="{c['latin']}"/>
</svg>
'''


def mark(c, body=badge):
    return f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="{MARK_BOX}" width="420" height="420" role="img">
  <title>{LAT} — {AR}</title>
  <!-- generated by ops/brand/gen_tmrkz_logo.py — edit the generator, not this file -->{body(c)}
</svg>
'''


def write_svgs():
    os.makedirs(OUT, exist_ok=True)
    bold = os.path.join(FONTS, 'Cairo-Bold.ttf')
    size = min(150, 150 * 440 / text_path(AR, bold, 150, 300, 610)[1])
    ar, ar_w = text_path(AR, bold, size, 300, 610)
    lat, lat_w = text_path(LAT, os.path.join(FONTS, 'Cairo-SemiBold.ttf'), 50, 300, 758, spacing=30)
    print(f'arabic size {size:.0f} width {ar_w:.0f}, latin width {lat_w:.0f}')
    assert ar_w < 520 and lat_w < 520, ('wordmark wider than the canvas', ar_w, lat_w)
    half = max(ar_w, lat_w) / 2
    global LOGO
    LOGO = lambda c: lockup(c, ar, lat, half)
    for name, body in (('tmrkz-logo-primary.svg', lockup(LIGHT, ar, lat, half)),
                       ('tmrkz-logo-primary-dark.svg', lockup(DARK, ar, lat, half)),
                       ('tmrkz-icon-mark.svg', mark(LIGHT)),
                       ('tmrkz-icon-mark-dark.svg', mark(DARK)),
                       ('tmrkz-small-mark.svg', mark(LIGHT, small_badge)),
                       ('tmrkz-small-mark-dark.svg', mark(DARK, small_badge))):
        with open(os.path.join(OUT, name), 'w', encoding='utf-8', newline='\n') as fh:
            fh.write(body)
        print('wrote', name)


def write_app():
    """The same drawings inside the application. Colours are the variables of theme.css, so they follow light and dark."""
    import re
    repo = os.path.dirname(os.path.dirname(ROOT))
    v = dict(brown='var(--tz-mark-1, #6B4A2E)', gold='var(--tz-mark-2, #B0874A)', paper='var(--tz-mark-3, #FBF6EC)',
             ink='var(--tz-mark-ink, #1E1813)', latin='var(--tz-mark-latin, #6B4A2E)')
    flat = lambda x: re.sub(r'\s*\n\s*', '', x)
    whole = flat(LOGO(v).split('-->', 1)[1].rsplit('</svg>', 1)[0])
    # beside the mark in the top bar: the logo's own two names, the Latin one moved up under the Arabic (ADR-154)
    names = [re.sub(r' id="[^"]*"', '', re.search(rf'<path id="{n}-wordmark".*?/>', whole).group(0)) for n in ('arabic', 'latin')]
    word = f'{names[0]}<g transform="translate(0 -56)">{names[1]}</g>'
    ts = ('// Generated by ops/brand/gen_tmrkz_logo.py: edit the generator, not this file.\n'
          f"export const MARK_BOX = '{MARK_BOX}';\nexport const LOGO_BOX = '100 34 400 740';\n"
          f"export const BADGE = `{flat(badge(v))}`;\nexport const SMALL = `{flat(small_badge(v))}`;\nexport const LOGO = `{whole}`;\n"
          f"export const WORD_BOX = '110 496 380 210';\nexport const WORD = `{word}`;\n")
    out = {'frontend/src/components/shell/brandArt.generated.ts': ts}
    tight = lambda c: (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{MARK_BOX}">'
                       f'{flat(small_badge(c))}</svg>\n')
    out['frontend/public/favicon.svg'] = out['frontend/public/favicon-light.svg'] = tight(LIGHT)
    out['frontend/public/favicon-dark.svg'] = tight(DARK)
    ftl = 'ops/keycloak/themes/tmrkz/login/template.ftl'
    with open(os.path.join(repo, ftl), encoding='utf-8', newline='') as fh:
        text = fh.read()
    out[ftl], n = re.subn(r'(<span class="tm-mark"[^>]*>\s*)<svg.*?</svg>',
                          lambda m: f'{m.group(1)}<svg viewBox="100 34 400 740" width="124" height="229" aria-hidden="true">{whole}</svg>', text, count=1, flags=re.S)
    assert n == 1, 'the mark of template.ftl was not found'
    for name, body in out.items():
        with open(os.path.join(repo, *name.split('/')), 'w', encoding='utf-8', newline='') as fh:
            fh.write(body)
        print('wrote', name)
    icon = os.path.join(OUT, 'pwa-icon-192.png')
    if os.path.exists(icon):
        shutil.copyfile(icon, os.path.join(repo, 'frontend', 'public', 'notify-icon-192.png'))


def read_svg(name):
    with open(os.path.join(OUT, name), encoding='utf-8') as fh:
        return fh.read().replace('<svg ', '<svg style="width:100%;height:100%" ', 1)


def write_pngs():
    """favicon: transparent, full size. apple-touch + PWA (maskable): full-bleed paper, badge in the 72% safe zone.
    Then preview.png: both lockups, the mark and the small icons side by side."""
    from playwright.sync_api import sync_playwright
    svg, small = read_svg('tmrkz-icon-mark.svg'), read_svg('tmrkz-small-mark.svg')
    jobs = (('tmrkz-favicon-32.png', 32, None, 1.0), ('apple-touch-icon.png', 180, '#F5EFE3', .72),
            ('pwa-icon-192.png', 192, '#F5EFE3', .72), ('pwa-icon-512.png', 512, '#F5EFE3', .72))
    with sync_playwright() as p:
        browser = p.chromium.launch(channel='msedge')
        page = browser.new_page()
        for name, size, bg, scale in jobs:
            inner = round(size * scale)
            page.set_viewport_size({'width': size, 'height': size})
            page.set_content(f'<html><body style="margin:0;width:{size}px;height:{size}px;display:grid;place-items:center;'
                             f'background:{bg or "transparent"}"><div style="width:{inner}px;height:{inner}px">'
                             f'{small if size <= 48 else svg}</div></body></html>')
            page.screenshot(path=os.path.join(OUT, name), omit_background=bg is None)
            print('wrote', name)
        for name in ('tmrkz-logo-primary', 'tmrkz-logo-primary-dark'):          # for Word and PowerPoint
            page.set_viewport_size({'width': 1080, 'height': 1480})
            page.set_content(f'<html><body style="margin:0;background:transparent"><div style="width:1080px;height:1480px">{read_svg(name + ".svg")}</div></body></html>')
            page.screenshot(path=os.path.join(OUT, name + '.png'), omit_background=True)
            print('wrote', name + '.png')
        light, dark = read_svg('tmrkz-logo-primary.svg'), read_svg('tmrkz-logo-primary-dark.svg')
        with open(os.path.join(OUT, 'pwa-icon-192.png'), 'rb') as fh:
            pwa_b64 = base64.b64encode(fh.read()).decode()
        page.set_viewport_size({'width': 1500, 'height': 820})
        page.set_content(f'''<html><body style="margin:0;display:flex;height:820px;font-family:sans-serif">
          <div style="flex:1;background:#FBF6EC;display:grid;place-items:center"><div style="width:540px;height:740px">{light}</div></div>
          <div style="flex:1;background:#141A21;display:grid;place-items:center"><div style="width:540px;height:740px">{dark}</div></div>
          <div style="width:300px;background:#F5EFE3;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:28px">
            <div style="width:200px;height:200px">{svg}</div>
            <div style="display:flex;gap:20px;align-items:end">
              <img src="data:image/png;base64,{pwa_b64}" style="width:96px;border-radius:20px">
              <div style="width:32px;height:32px">{small}</div><div style="width:16px;height:16px">{small}</div>
            </div></div></body></html>''')
        page.screenshot(path=os.path.join(OUT, 'preview.png'))
        print('wrote preview.png')
        browser.close()


if __name__ == '__main__':
    write_svgs()
    if '--svg-only' not in sys.argv:
        write_pngs()
    if '--out' not in sys.argv:
        write_app()
