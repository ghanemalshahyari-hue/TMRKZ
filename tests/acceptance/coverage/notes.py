# What the runs named in a jobs file found: python notes.py jobs1
import json, re, sys
sys.stdout.reconfigure(encoding='utf8'); seen = set()
for j in json.load(open(f'tests/acceptance/coverage/{sys.argv[1]}.json', encoding='utf8')):
    for l in open(f"docs/evidence/full-ui-20270101/runs/{j['name']}.log", encoding='utf8'):
        if l[:4] in ('NOTE', 'FAIL') and 'land/inside' not in l:
            k = re.sub(r'traceId.*|[0-9a-f-]{13,}', '', l)[:330]
            if k not in seen: seen.add(k); print(j['name'], k.strip())
