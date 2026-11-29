// Used during the 29 Nov 2026 session (record of how it was done). Paths are relative to the repository; the developer
// password comes from TMRKZ_DEV_PW, working files from SCN_WORK.
// Drives the ONE Chrome window we keep (remote debugging on 9333): connects, runs the steps file on the open tab, takes a
// screenshot, and disconnects without closing anything.
import { chromium } from new URL('../../../../../tests/acceptance/node_modules/playwright-core/index.mjs', import.meta.url).href;
import { readFileSync } from 'node:fs';
const [stepsFile, shot] = process.argv.slice(2);
const b = await chromium.connectOverCDP('http://127.0.0.1:9333');
const ctx = b.contexts()[0];
const p = ctx.pages().find((x) => x.url().startsWith('http://127.0.0.1:8088')) ?? ctx.pages()[0];
await p.bringToFront();
const steps = (await import(stepsFile + '?t=' + Date.now())).default;
const out = await steps(p, { pw: readFileSync(new URL('../../../../../ops/local/.generated/directory-test-password', import.meta.url), 'utf8').trim() });
if (shot) await p.screenshot({ path: shot });
console.log('url', p.url());
if (out) console.log(typeof out === 'string' ? out : JSON.stringify(out));
process.exit(0);
