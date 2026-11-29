"""Directory accounts for TMRKZ's own directory (owner, 28 Nov 2026), from the Oracle sandbox's people export.

Every Oracle person with a domain account (PERSON_USER_ID, about 90 %) gets an inetOrgPerson entry under
ou=people,dc=tmrkz,dc=local with the same number, unit, rank and position as Oracle; the rest stay Oracle-only. A few
deliberate mismatches are added so every identity case can be tested, and listed in the cases file.

usage: python -I build-ldif.py <export.psv> <out.ldif> <cases.csv> <password-file>
"""
import base64
import csv
import hashlib
import os
import random
import sys

src, out_ldif, out_cases, pw_file = sys.argv[1:5]
BASE = 'ou=people,dc=tmrkz,dc=local'
COLS = ['prs_id', 'uid', 'empno', 'mil', 'first', 'full', 'full_e', 'unit', 'unit_name', 'main_unit', 'rank', 'position',
        'mobile', 'status', 'status_desc']

with open(pw_file, encoding='utf-8') as f:
    password = f.read().strip()
salt = os.urandom(8)
ssha = '{SSHA}' + base64.b64encode(hashlib.sha1(password.encode() + salt).digest() + salt).decode()


def attr(name, value):
    value = '' if value is None else str(value)
    if value == '':
        return ''
    try:
        value.encode('ascii')
        safe = not value.startswith((' ', ':', '<')) and not value.endswith(' ') and '\n' not in value
    except UnicodeEncodeError:
        safe = False
    if safe:
        return f'{name}: {value}\n'
    return f'{name}:: {base64.b64encode(value.encode("utf-8")).decode()}\n'


def entry(p):
    family = p['full'].split()[-1] if p['full'] else p['uid']
    return (f'dn: uid={p["uid"]},{BASE}\n'
            'objectClass: top\nobjectClass: person\nobjectClass: organizationalPerson\nobjectClass: inetOrgPerson\n'
            + attr('uid', p['uid']) + attr('cn', p['full']) + attr('sn', family) + attr('givenName', p['first'])
            + attr('displayName', p['full']) + attr('employeeNumber', p['empno']) + attr('departmentNumber', p['unit'])
            + attr('ou', p['unit_name']) + attr('employeeType', p['rank']) + attr('title', p['position'])
            + attr('mobile', p['mobile']) + f'userPassword: {ssha}\n\n')


people = []
with open(src, encoding='utf-8') as f:
    for row in csv.reader(f, delimiter='|'):
        if len(row) != len(COLS) or row[0] == 'PRS_ID':
            continue
        people.append(dict(zip(COLS, [c.strip() for c in row])))
units = sorted({(p['unit'], p['unit_name']) for p in people})
rnd = random.Random(20261128)
active = [p for p in people if p['status'] == '1']
picked = rnd.sample(active, 100)
cases = []
for p in picked[:25]:
    other = rnd.choice([u for u in units if u[0] != p['unit']])
    cases.append(('UNIT_DIFFERS', p['uid'], f'directory unit {other[0]} «{other[1]}», Oracle unit {p["unit"]} «{p["unit_name"]}»'))
    p['unit'], p['unit_name'] = other
for p in picked[25:50]:
    wrong = p['empno'][:-1] + str((int(p['empno'][-1]) + 1) % 10)
    cases.append(('NUMBER_DIFFERS', p['uid'], f'directory number {wrong}, Oracle number {p["empno"]}'))
    p['empno'] = wrong
for p in picked[50:75]:
    cases.append(('RANK_POSITION_STALE', p['uid'], f'directory «وكيل» / «عضو», Oracle «{p["rank"]}» / «{p["position"]}»'))
    p['rank'], p['position'] = 'وكيل', 'عضو'
extra = []
for i in range(1, 26):
    u = rnd.choice(units)
    q = dict(prs_id='', uid=f'ldaponly.{i:02d}', empno=f'L9{i:06d}', mil='', first='سالم', full=f'سالم ناصر علي الدليل{i:02d}',
             full_e='', unit=u[0], unit_name=u[1], main_unit='', rank='رقيب', position='كاتب', mobile='', status='', status_desc='')
    extra.append(q)
    cases.append(('DIRECTORY_ONLY', q['uid'], f'no Oracle person; number {q["empno"]}'))

with open(out_ldif, 'w', encoding='utf-8', newline='\n') as f:
    for p in people:
        if p['uid']:
            f.write(entry(p))
    for q in extra:
        f.write(entry(q))

with_account = sum(1 for p in people if p['uid'])
inactive = [p for p in people if p['uid'] and p['status'] != '1']
for p in rnd.sample(inactive, min(25, len(inactive))):
    cases.append(('ORACLE_NOT_IN_SERVICE', p['uid'], f'Oracle status «{p["status_desc"]}»; the directory account works'))
# the commander of each unit holds its DIRECTOR_POS_ID: the first 74 people generated (PRS_ID 600001…600074)
commanders = [p for p in people if p['prs_id'] and int(p['prs_id']) <= 600074 and p['uid']]
for p in sorted(commanders, key=lambda p: p['unit']):
    cases.append(('UNIT_COMMANDER', p['uid'], f'commander of {p["unit"]} «{p["unit_name"]}», {p["rank"]}'))
for p in rnd.sample([p for p in active if p['uid'] and p not in commanders and p not in picked], 40):
    cases.append(('ORDINARY_IN_SERVICE', p['uid'], f'{p["unit"]} «{p["unit_name"]}», {p["rank"]}, {p["position"]}'))
for p in rnd.sample([p for p in people if not p['uid']], 25):
    cases.append(('ORACLE_ONLY', '', f'number {p["empno"]}, {p["full"]}, unit {p["unit"]} «{p["unit_name"]}» — no directory account'))

with open(out_cases, 'w', encoding='utf-8-sig', newline='') as f:
    w = csv.writer(f)
    w.writerow(['case', 'username', 'details'])
    w.writerows(cases)
print(f'people {len(people)}, directory accounts {with_account} + {len(extra)} directory-only, cases {len(cases)}')
