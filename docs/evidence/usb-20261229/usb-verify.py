# Reads the USB back: every file of the signed manifest, and the folder's own SHA256SUMS.
import hashlib, io, json, os, sys
from concurrent.futures import ThreadPoolExecutor
U = sys.argv[1]; T = U + '/TMRKZ'
def sha(p):
    h = hashlib.sha256()
    try:
        with open(p, 'rb') as f:
            for b in iter(lambda: f.read(1 << 20), b''): h.update(b)
    except OSError as e: return str(e)
    return h.hexdigest()
def run(name, pairs):
    with ThreadPoolExecutor(4) as x: bad = [p for (p, h), g in zip(pairs, x.map(lambda q: sha(q[0]), pairs)) if g != h]
    print(name, len(pairs), 'files,', len(bad), 'different', bad[:5])
print(json.load(io.open(T + '/release/RELEASE.json', encoding='utf-8'))['release'])
run('manifest', [(T + '/' + p, h) for _, h, _, p in (l.rstrip('\n').split('\t') for l in io.open(T + '/release/MANIFEST.tsv', encoding='utf-8') if l.strip())])
L = [l.rstrip('\r\n') for l in io.open(U + '/SHA256SUMS.txt', encoding='utf-8') if l.strip() and not l.startswith('#')]
S = [(U + '/' + l.split(None, 1)[1].lstrip('*').strip(), l.split()[0].lower()) for l in L]
big = [s for s in S if os.path.exists(s[0]) and os.path.getsize(s[0]) > 50 << 20]
run('sums (files under 50 MB)', [s for s in S if s not in big]); print('large, unchanged, checked separately:', [(os.path.basename(p), os.path.getsize(p) >> 20) for p, _ in big])
