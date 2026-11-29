// Used during the 29 Nov 2026 session (record of how it was done). Paths are relative to the repository; the developer
// password comes from TMRKZ_DEV_PW, working files from SCN_WORK.
import { readFileSync, writeFileSync } from 'node:fs';
const S = process.argv[2];
const skip = new Set(readFileSync(S + '/reset/cases.csv', 'utf8').split(/\r?\n/).map((l) => l.split(',')[1]).filter(Boolean));
['saqer.qubaisi23449', 'adel.dhaheri79908', 'eisa.shamsi40024'].forEach((u) => skip.add(u));
const byUnit = new Map();
for (const line of readFileSync(S + '/reset/people-export.psv', 'utf8').split('\n').slice(1)) {
  const c = line.split('|');
  if (c.length < 15 || c[13].trim() !== '1' || !c[1] || skip.has(c[1])) continue;
  const unit = c[7];
  if (!byUnit.has(unit)) byUnit.set(unit, []);
  byUnit.get(unit).push({ uid: c[1], rank: c[10], pos: c[11] });
}
const plan = [], short = [];
for (const line of readFileSync(S + '/mains.psv', 'utf8').split('\n').filter(Boolean)) {
  const [orgId, ext, name] = line.split('|');
  const people = byUnit.get(ext) ?? [];
  const cmd = people.find((p) => p.pos === 'قائد الوحدة');
  const uam = cmd ?? people[0];
  const ops = people.find((p) => p !== uam);
  if (!uam || !ops) { short.push({ ext, name, people: people.length }); continue; }
  plan.push({ orgId, ext, name, uam: uam.uid, ops: ops.uid, uamIsCommander: !!cmd });
}
writeFileSync(S + '/mains-plan.json', JSON.stringify({ plan, short }, null, 1));
console.log('main units', plan.length + short.length, '| planned', plan.length, '| with commander as access manager', plan.filter((p) => p.uamIsCommander).length, '| fewer than 2 people in the unit itself', short.length);
// main units with fewer than two people of their own: complete from the units under them, nearest first
const desc = readFileSync(S + '/short-desc.psv', 'utf8').split('\n').filter(Boolean).map((l) => l.split('|'));
const used = new Set(plan.flatMap((p) => [p.uam, p.ops]));
const still = [];
for (const s of short) {
  const own = (byUnit.get(s.ext) ?? []).filter((p) => !used.has(p.uid));
  const below = desc.filter((d) => d[0] === s.ext).flatMap((d) => byUnit.get(d[1]) ?? []).filter((p) => !used.has(p.uid));
  const pool = [...own, ...below];
  const uam = pool.find((p) => p.pos === 'قائد الوحدة' && own.includes(p)) ?? pool[0];
  const ops = pool.find((p) => p !== uam);
  const orgId = readFileSync(S + '/mains.psv', 'utf8').split('\n').find((l) => l.split('|')[1] === s.ext)?.split('|')[0];
  if (!uam || !ops) { still.push(s); continue; }
  used.add(uam.uid); used.add(ops.uid);
  plan.push({ orgId, ext: s.ext, name: s.name, uam: uam.uid, ops: ops.uid, uamIsCommander: uam.pos === 'قائد الوحدة', fromBelow: true });
}
writeFileSync(S + '/mains-plan.json', JSON.stringify({ plan, short: still }, null, 1));
console.log('after completing from sub-units: planned', plan.length, '| still short', still.length, still.map((x) => x.name + ' (' + x.ext + ')').join('، '));
