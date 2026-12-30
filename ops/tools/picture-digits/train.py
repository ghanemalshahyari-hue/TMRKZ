"""Trains the small reader of the digits ٠–٩ (ADR-151). Invented numbers drawn with the fonts of this computer, spoilt the way a
scan or a phone spoils them. Only the learned weights are kept, no font. Usage: python train.py OUT [held-out font prefixes…]"""
import glob, math, random, sys, os, struct, time
import numpy as np, cv2, torch, torch.nn as nn
from concurrent.futures import ProcessPoolExecutor
from fontTools.ttLib import TTFont
from PIL import Image, ImageDraw, ImageFont
BAD = ('OUT', 'SHD', 'STR', 'ART', 'RUL', 'JUT', 'BAL', 'BRK', 'DSK', 'MRR', 'DEC', 'OUTSH', 'DWNSH', 'SPOUTPAT', 'LEDIT', 'PTBLDARC', 'BLDITLAR', 'seguihis', 'PTBLSSTR', 'aldhabi', 'ITL')
DIG = '٠١٢٣٤٥٦٧٨٩'; WORDS = ['مخيم', 'موقع', 'الشروق', 'نقطة', 'الرمال', 'معسكر', 'خط', 'الطول', 'وحدة', 'شعبة', 'أ', 'ب', 'هـ', 'ع', 'ك', 'لا', 'ص', 'س', 'N', 'E', 'BM', 'Q', 'R', 'W', 'S', 'mm', 'ab', '=', '/', '-', '+', 'x', 'K', 'Z']
# classes: 0-9 the digits, 10 a point or comma, 11 a mark above (degree, minute, second), 12 something else
def fonts():
    out = []
    for f in glob.glob('C:/Windows/Fonts/*.ttf'):
        n = os.path.basename(f)
        if any(b in n.upper() for b in (x.upper() for x in BAD)): continue
        try:
            if all(x in TTFont(f, lazy=True).getBestCmap() for x in range(0x660, 0x66a)): out.append(f)
        except Exception: pass
    return out
def norm(g, b):  # ink of a box, its shape kept, in 24 x 24: what PictureDigits.java does
    x0, y0, x1, y1 = b; w, h = x1 - x0 + 1, y1 - y0 + 1; k = 20 / max(w, h); o = np.zeros((24, 24), np.float32); H, W = g.shape
    s = (np.arange(72) + .5) / 3
    sx = (s - 12) / k + (x0 + x1 + 1) / 2 - .5; sy = (s - 12) / k + (y0 + y1 + 1) / 2 - .5
    inx = (sx >= x0 - 1.5) & (sx <= x1 + 1.5); iny = (sy >= y0 - 1.5) & (sy <= y1 + 1.5)
    ix = np.clip(np.floor(sx).astype(int), 0, W - 2); iy = np.clip(np.floor(sy).astype(int), 0, H - 2); ax = np.clip(sx - ix, 0, 1); ay = np.clip(sy - iy, 0, 1)[:, None]
    G = g.astype(np.float32); v = (G[np.ix_(iy, ix)] * (1 - ax) + G[np.ix_(iy, ix + 1)] * ax) * (1 - ay) + (G[np.ix_(iy + 1, ix)] * (1 - ax) + G[np.ix_(iy + 1, ix + 1)] * ax) * ay
    v = np.where(iny[:, None] & inx[None, :], 1 - v / 255, 0); return v.reshape(24, 3, 24, 3).mean((1, 3))
def sample(r, files):
    f = r.choice(files); size = r.randint(15, 46); font = ImageFont.truetype(f, size)
    t = r.random(); point = r.choice(['٫', '٫', '.', ',', '،'])
    if t < .62: s = ''.join(r.choice(DIG) for _ in range(2)) + point + ''.join(r.choice(DIG) for _ in range(r.randint(3, 6)))
    elif t < .78: s = ''.join(r.choice(DIG) for _ in range(2)) + '°' + ''.join(r.choice(DIG) for _ in range(2)) + r.choice(["'", '′', '’']) + ''.join(r.choice(DIG) for _ in range(2)) + r.choice(['"', '″', ''])
    elif t < .9: s = r.choice(WORDS) + ' ' + ''.join(r.choice('0123456789') for _ in range(r.randint(1, 4)))
    else: s = ' '.join(r.choices(WORDS, k=2))
    spans, x = [], 12.0; W = 60 + size * (len(s) + 3); im = Image.new('L', (W, size * 3), 255); d = ImageDraw.Draw(im); y = size * .7
    if t < .78:  # one character after another, left to right, as numbers are written
        track = r.uniform(-.09, .06) * size
        for c in s:
            x = round(x) if r.random() < .5 else x
            before = np.array(im).astype(int); d.text((x, y), c, font=font, fill=0); cols = np.where((np.array(im) < before - 25).any(0))[0]
            if len(cols): spans.append((cols[0], cols[-1] + 1, c))
            x += d.textlength(c, font=font) + track
    else: d.text((12, y), s, font=font, fill=0)
    g = np.array(im).astype(np.float32); ink = r.uniform(0, 110); paper = r.uniform(190, 255); g = ink + g / 255 * (paper - ink)
    if r.random() < .25: g = cv2.erode(g, np.ones((2, 2)))
    if r.random() < .15 and size > 26: g = cv2.dilate(g, np.ones((2, 2)))
    if r.random() < .7: g = cv2.GaussianBlur(g, (0, 0), r.uniform(.3, 1.3))
    tall0 = size * .55; k = r.uniform(max(1, 20 / tall0), max(1.2, 58 / tall0)); k = min(k, 3.2)
    rot, sh = r.uniform(-1.6, 1.6), r.uniform(-.12, .12); h, w = g.shape
    M = cv2.getRotationMatrix2D((w / 2, h / 2), rot, 1); M[0, 1] += sh; M[0, 2] -= sh * h / 2; M = np.array(M) * k
    if r.random() < .6: g = g + np.random.default_rng(r.getrandbits(32)).normal(0, r.uniform(1, 12), g.shape)
    g = np.clip(g, 0, 255).astype(np.uint8)
    if r.random() < .6: g = cv2.imdecode(cv2.imencode('.jpg', g, [cv2.IMWRITE_JPEG_QUALITY, r.randint(35, 92)])[1], 0)
    g = cv2.warpAffine(g, M, (int(w * k), int(h * k)), flags=cv2.INTER_CUBIC, borderValue=float(paper))
    lo, hi = np.percentile(g, .05), np.percentile(g, 80); g = np.clip((g - lo) * 255 / max(1, hi - lo), 0, 255).astype(np.uint8)
    th = cv2.threshold(g, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)[0] + r.uniform(-25, 25)
    n, lab, st, _ = cv2.connectedComponentsWithStats((g <= th).astype(np.uint8), connectivity=8)
    P = sorted([[a, b, a + c - 1, b + e - 1] for a, b, c, e, z in st[1:] if z >= 6]); out = []
    if not P: return out
    tall = max(p[3] - p[1] + 1 for p in P); i = 1
    while i < len(P):
        p, q = P[i - 1], P[i]
        if q[0] - p[2] <= max(1, tall * .06) and min(p[3], q[3]) - max(p[1], q[1]) > .15 * tall: P[i - 1] = [min(p[0], q[0]), min(p[1], q[1]), max(p[2], q[2]), max(p[3], q[3])]; P.pop(i)
        else: i += 1
    full = [p for p in P if p[3] - p[1] + 1 > tall * .6]; top = sorted(p[1] for p in full)[len(full) // 2]; base = sorted(p[3] for p in full)[len(full) // 2]
    q0 = lambda p: (p[3] - p[1] + 1) < tall * .1
    for p in P:
        c = 12
        if t >= .78 and p[2] - p[0] + 1 < .34 * tall: continue  # an alef is written like ١: told apart by its neighbours, not here
        if t < .78:
            cx, cy = (p[0] + p[2]) / 2, (p[1] + p[3]) / 2; ox = (np.linalg.inv(np.vstack([M, [0, 0, 1]])) @ [cx, cy, 1])[0]
            a, b, z = min(spans, key=lambda v: abs((v[0] + v[1]) / 2 - ox))
            if abs((a + b) / 2 - ox) > max(2, size * .22) or q0(p): continue
            wide = (p[2] - p[0] + 1) / k
            c = DIG.index(z) if z in DIG else 10 if z in '٫.,،' else 11
            inv = lambda X: (np.linalg.inv(np.vstack([M, [0, 0, 1]])) @ [X, cy, 1])[0]
            inside = sum(inv(p[0]) - .5 < (v[0] + v[1]) / 2 < inv(p[2]) + .5 for v in spans)
            if inside > 1 and c != 11 or c < 10 and wide > (b - a) * 1.3 + 5: c = 12
            elif c < 10 and wide < (b - a) * .6 - 1: continue
        h1, w1 = p[3] - p[1] + 1, p[2] - p[0] + 1
        out.append((norm(g, p), [h1 / tall, min(w1 / tall, 3), max(-1, min(2, ((p[1] + p[3]) / 2 - top) / max(1, base - top)))], c))
    return out
def many(a):
    seed, n, files = a; r = random.Random(seed); X, F, Y = [], [], []; cv2.setNumThreads(1)
    for _ in range(n):
        try:
            for x, f, y in sample(r, files): X.append((x * 255).astype(np.uint8)); F.append(f); Y.append(y)
        except Exception as e:
            if seed == 1 and _ < 3: raise
    return np.array(X), np.array(F, np.float32), np.array(Y)
class Net(nn.Module):
    def __init__(s):
        super().__init__(); s.a = nn.Conv2d(1, 12, 3, padding=1); s.b = nn.Conv2d(12, 24, 3, padding=1); s.c = nn.Linear(24 * 36 + 3, 64); s.d = nn.Linear(64, 13); s.drop = nn.Dropout(.25)
    def forward(s, x, f):
        x = torch.max_pool2d(torch.relu(s.a(x)), 2); x = torch.max_pool2d(torch.relu(s.b(x)), 2)
        return s.d(s.drop(torch.relu(s.c(torch.cat([x.flatten(1), f], 1)))))
if __name__ == '__main__':
    t0 = time.time(); files = fonts(); held = [f for f in files if any(os.path.basename(f).lower().startswith(p) for p in sys.argv[2:])]; use = [f for f in files if f not in held]
    print(len(use), 'fonts, held out', [os.path.basename(f) for f in held], flush=True)
    with ProcessPoolExecutor(14) as ex:
        A = list(ex.map(many, [(i + 1, 1500, use) for i in range(28)])); B = list(ex.map(many, [(900 + i, 700, held or use) for i in range(4)]))
    X, F, Y = (np.concatenate([a[i] for a in A]) for i in range(3)); x, f, y = (np.concatenate([a[i] for a in B]) for i in range(3))
    print(len(Y), 'pieces', np.bincount(Y), round(time.time() - t0), 's', flush=True)
    torch.manual_seed(1); torch.set_num_threads(16); T = lambda v: torch.tensor(v); X, F, Y, x, f, y = T(X), T(F), T(Y).long(), T(x), T(f), T(y).long(); m = Net(); EP = 7
    o = torch.optim.AdamW(m.parameters(), 2e-3, weight_decay=1e-3); sc = torch.optim.lr_scheduler.OneCycleLR(o, 4e-3, total_steps=EP * (len(Y) // 256 + 1))
    for e in range(EP):
        m.train()
        for i in torch.randperm(len(Y)).split(256):
            o.zero_grad(); nn.functional.cross_entropy(m(X[i].float().unsqueeze(1) / 255, F[i]), Y[i], label_smoothing=.03).backward(); o.step(); sc.step()
    m.eval()
    with torch.no_grad(): p = torch.softmax(m(x.float().unsqueeze(1) / 255, f), 1)
    q, z = p.max(1); d = y < 10
    print('held-out: digits right', round((z == y)[d].float().mean().item(), 4), '| all', round((z == y).float().mean().item(), 4))
    for c in (.6, .75, .85, .9): s = q >= c; print(c, 'digit answers wrong', round(((z != y) & s & (z < 10)).sum().item() / max(1, (s & (z < 10)).sum().item()), 5), 'digits left unsure', round((~s)[d].float().mean().item(), 4))
    with open(sys.argv[1], 'wb') as w:
        for v in (m.a.weight, m.a.bias, m.b.weight, m.b.bias, m.c.weight, m.c.bias, m.d.weight, m.d.bias):
            v = v.detach().numpy().ravel(); k = np.abs(v).max() / 32767; w.write(struct.pack('>f', k)); w.write(np.round(v / k).astype('>i2').tobytes())
    print(os.path.getsize(sys.argv[1]), 'bytes', round(time.time() - t0), 's')
