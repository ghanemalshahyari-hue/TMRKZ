# What of the program's controls has been used, seen or never met: python tests/acceptance/coverage/report.py [file part]
import glob, sys, collections
sys.stdout.reconfigure(encoding='utf8')
D = 'docs/evidence/full-ui-20270101/'
all_ = {}
for l in open(D + 'controls.txt', encoding='utf8'):
    k, tag, on, text = l.rstrip('\n').split('\t', 3); all_[k] = (tag, on, text)
built = ''.join(open(f, encoding='utf8').read() for f in glob.glob('ops/test-env/.generated/cover-dist/assets/*.js'))
all_ = {k: v for k, v in all_.items() if '"' + k + '"' in built or '`' + k + '`' in built}  # what the delivered build leaves out is not on any screen
used, seen, api = set(), set(), set()
for f in glob.glob(D + 'coverage/*.txt'):
    for l in open(f, encoding='utf8'):
        a, b = l.rstrip('\n').split(' ', 1); {'USED': used, 'SEEN': seen, 'API': api}[a].add(b)
used &= set(all_); seen &= set(all_)
print(f'controls {len(all_)}  used {len(used)}  seen only {len(seen - used)}  never seen {len(set(all_) - seen - used)}  api {len(api)}')
by = collections.defaultdict(list)
for k in all_:
    if k not in used: by[k.split(':')[0]].append(k)
if len(sys.argv) > 1:
    for f, l in by.items():
        if sys.argv[1] in f or sys.argv[1] == 'ALL':
            print('##', f)
            for k in l: print(('seen  ' if k in seen else 'NEVER ') + k.split(':', 1)[1], *all_[k][:2], all_[k][2][:int(sys.argv[2]) if len(sys.argv) > 2 else 150])
else:
    for f, l in sorted(by.items(), key=lambda x: -len(x[1])): print(f, len(l), 'seen', sum(k in seen for k in l))
