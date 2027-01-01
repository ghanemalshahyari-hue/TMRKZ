// Runs scenario scripts side by side and keeps each one's words: node run.mjs <at once> "<env> file.mjs" …
import { spawn } from 'node:child_process'; import { createWriteStream, mkdirSync, appendFileSync } from 'node:fs';
import { readFileSync } from 'node:fs';
// @file.json: [{ name, file, env }]
const [n, ...given] = process.argv.slice(2), jobs = given[0]?.startsWith('@') ? JSON.parse(readFileSync(given[0].slice(1), 'utf8')) : given, D = 'docs/evidence/full-ui-20270101/runs/'; mkdirSync(D, { recursive: true });
const one = (job) => new Promise((done) => { if (typeof job === 'object') { Object.assign(process.env, {}); return launch(job.file ?? 'full-press.mjs', [], { ...process.env, MOVER_URL: 'http://localhost:8096', ...job.env }, job.name, done); } const w = job.split(' '), env = { ...process.env, MOVER_URL: 'http://localhost:8096' }; while (w[0].includes('=')) { const [k, ...v] = w.shift().split('='); env[k] = v.join('='); } const name = job.replace(/\.mjs/g, '').replace(/[^\w.=#-]+/g, '_').slice(0, 90); launch(w[0], w.slice(1), env, name, done); });
const launch = (file, args, env, name, done) => { const job = name; env.COVER = name.replace(/[=#]/g, '-');
  const t = Date.now(), out = createWriteStream(D + name + '.log'); const c = spawn('node', ['tests/acceptance/scenario/' + file, ...args], { env }); c.stdout.pipe(out); c.stderr.pipe(out); const k = setTimeout(() => c.kill(), 420000); c.on('exit', (code) => { clearTimeout(k); const l = `${code === 0 ? 'ok  ' : 'FAIL'} ${Math.round((Date.now() - t) / 1000)}s ${job}`; console.log(l); appendFileSync(D + 'summary.txt', l + '\n'); done(); }); };
await Promise.all(Array.from({ length: Number(n) }, async () => { while (jobs.length) await one(jobs.shift()); }));
