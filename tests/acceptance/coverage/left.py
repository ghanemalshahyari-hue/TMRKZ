# The controls not used yet, one short line each: python left.py <part> <parts>
import subprocess, re, sys
sys.stdout.reconfigure(encoding='utf8')
t = subprocess.run([sys.executable, 'tests/acceptance/coverage/report.py', 'ALL', '220'], capture_output=True).stdout.decode('utf8').split('\n## ')
out = []
for b in t[1:]:
    n, *ls = b.split('\n')
    if 'RestationingEditor' in n or 'AreaControls' in n: continue
    l2 = []
    for l in ls:
        if not l.strip(): continue
        s = l[:5] == 'seen '; pos = l.split()[1]; x = l[l.find('<'):] if '<' in l else l
        m = re.search(r'data-testid=(?:"([^"]+)"|\{([^}]{1,40}))', x); a = re.search(r'aria-label=(?:"([^"]+)"|\{([^}]{1,40}))', x); tx = re.search(r'>\s*([^<>{}=]*[\u0600-\u06ff][^<>{}]{1,30})', x); h = re.search(r'on\w+=\{(.{1,45})', x)
        l2.append(('~' if s else '!') + pos.split(':')[0] + ' ' + x[1:x.find(' ')][:6] + ' ' + next((g for r in (m, a, tx, h) if r for g in r.groups() if g), x[:60]).strip())
    out.append('## ' + n + '\n' + ' | '.join(l2))
p, q = int(sys.argv[1]), int(sys.argv[2]); k = len(out) // q + 1; print('\n'.join(out[(p - 1) * k:p * k]))
