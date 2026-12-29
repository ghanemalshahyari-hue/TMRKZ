import { apiSession, BASE } from '../lib/browser.mjs';
import { spawnSync } from 'node:child_process';
const s = await apiSession(process.argv[2]);
const r = spawnSync('node', ['tests/acceptance/old-browser-colors.mjs'], { stdio: 'inherit', env: { ...process.env, BASE, SESSION: s.cookie.split('=').slice(1).join('='), CHROMIUM: 'ops/local/.generated/chromium105/x/chrome-win/chrome.exe', OUT: 'docs/evidence/requests-20261228/old105', TAG: 'c105' } });
process.exitCode = r.status;
