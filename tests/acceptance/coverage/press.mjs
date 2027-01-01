// One full-press run for each page of each person, side by side: node press.mjs <at once> <seconds> "<user> <#a,#b>" …
import { spawn } from 'node:child_process';
const [n, secs, ...jobs] = process.argv.slice(2);
spawn('node', ['tests/acceptance/coverage/run.mjs', n, ...jobs.map((j) => { const [w, a, ...x] = j.split(' '); return `WHO=${w} ADDR=${a} SECS=${secs} ${x.join(' ')}${x.length ? ' ' : ''}full-press.mjs`; })], { stdio: 'inherit' });
