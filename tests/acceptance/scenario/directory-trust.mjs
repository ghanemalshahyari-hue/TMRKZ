// «تعذر تأمين الاتصال» made and repaired from the screen (ADR-144), on the fictional environment only: its own test CA is put aside,
// the sign-in is refused, the settings say why, the shown certificate is trusted, the sign-in works; then all is as before.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { renameSync } from 'node:fs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const CA = 'ops/test-env/.generated/truststore/tmrkz-test-ca.pem'; const OUT = 'docs/evidence/access-20261229/trust-';
const b = await launch(); let failed = 0;
const ok = (c, w, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + w + (c ? '' : ' — ' + got)), c || failed++);
const p = await (await newContext(b, { viewport: { width: 1440, height: 900 } })).newPage(); p.setDefaultTimeout(12000);
const T = (i) => p.getByTestId(i);
const signIn = async () => { const q = await (await newContext(b)).newPage(); q.setDefaultTimeout(9000); try { await signInManual(q, 'p13.other'); return 'IN'; } catch { return (await q.locator('body').innerText()).replace(/\s+/g, ' '); } finally { await q.context().close(); } };
await signInManual(p, 'p14.admin');
await p.goto(BASE + '/#settings'); await p.waitForTimeout(1000); await T('settings-nav-identity').click();
renameSync(CA, CA + '.aside'); let session;
try {
  const refused = await signIn(); ok(/تعذر تأمين الاتصال/.test(refused), 'the sign-in is refused as the owner saw it', refused.slice(0, 200));
  await T('directory-probe').click(); await T('directory-offer').waitFor(); await T('directory-doctor').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '1-why.png' });
  console.log('        ' + (await T('directory-probe-result').innerText()).replace(/\s+/g, ' ').slice(0, 500));
  ok(await T('directory-trust').isDisabled(), 'nothing is trusted before the person confirms the fingerprint');
  p.on('response', async (r) => { if (/\/apply$/.test(r.url())) session = (await r.json().catch(() => ({}))).id; });
  await T('directory-sure').check(); await T('directory-trust').click(); await p.locator('[data-testid=directory-probe-result][data-ok=true]').waitFor(); ok(true, 'trusted, and the check is good at once'); await p.screenshot({ path: OUT + '2-good.png' });
  const back = await signIn(); ok(back === 'IN', 'the sign-in works again, with no restart', back.slice(0, 200));
} catch (e) { ok(false, 'trust', e.message.split('\n')[0] + ' ' + (await T('directory-probe-error').allInnerTexts()).join()); await p.screenshot({ path: OUT + 'x.png' }); } finally { renameSync(CA + '.aside', CA); }
if (session) { const s = await p.evaluate(async (id) => { const r = await fetch(`/api/v1/settings/certificates/sessions/${id}/restore`, { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: '{"reason":"نهاية التجربة"}' }); return r.status + ' ' + (await r.json()).state; }, session); ok(/RESTORED/.test(s), 'the list is as before', s); }
await b.close(); process.exitCode = failed ? 1 : 0;
