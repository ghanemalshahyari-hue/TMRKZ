// «PKIX path building failed» of the model server, explained and repaired from the screen (ADR-174), on the fictional environment only:
// an https server of this script with a certificate nobody trusts; refused, trusted by its fingerprint, answers; then all is as before.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { createServer } from 'node:https';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const W = 'ops/test-env/.generated/ai-tls', OUT = 'docs/evidence/assistant-trust/'; mkdirSync(W, { recursive: true }); mkdirSync(OUT, { recursive: true });
execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '2', '-subj', '/CN=host.docker.internal', '-addext', 'subjectAltName=DNS:host.docker.internal', '-keyout', W + '/k.txt', '-out', W + '/c.txt'], { stdio: 'ignore', env: { ...process.env, MSYS_NO_PATHCONV: '1' } });
const srv = createServer({ key: readFileSync(W + '/k.txt'), cert: readFileSync(W + '/c.txt') }, (q, r) => { r.setHeader('Content-Type', 'application/json'); r.end('{"data":[{"id":"m1"}]}'); });
await new Promise((r) => srv.listen(0, r)); const URL_ = `https://host.docker.internal:${srv.address().port}/v1`;
const b = await launch(); let failed = 0, session;
const ok = (c, w, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + w + (c ? '' : ' — ' + got)), c || failed++);
const p = await (await newContext(b, { viewport: { width: 1440, height: 900 } })).newPage(); p.setDefaultTimeout(15000);
const T = (i) => p.getByTestId(i);
const call = (m, u, body) => p.evaluate(async ([m, u, body]) => { const r = await fetch('/api/v1' + u, { method: m, headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: body && JSON.stringify(body) }); return { s: r.status, b: await r.json().catch(() => null) }; }, [m, u, body]);
await signInManual(p, 'p14.admin');
const before = (await call('GET', '/settings/integration/assistant')).b;
try {
  await p.goto(BASE + '/#settings'); await p.waitForTimeout(1000); await T('settings-nav-identity').click();
  const card = T('integration-assistant'); await card.scrollIntoViewIfNeeded();
  await card.getByLabel('تفعيل المساعد').check(); await card.getByLabel('عنوان خادم النموذج').fill(URL_); await card.getByLabel('اسم النموذج').fill('m1');
  await card.getByRole('button', { name: 'حفظ', exact: true }).click(); await p.waitForTimeout(800);
  await card.getByRole('button', { name: 'اختبار الاتصال' }).click(); await card.getByTestId('directory-offer').waitFor();
  const said = await card.innerText(); ok(!/PKIX|Exception/.test(said) && /شهادته غير مقبولة/.test(said), 'the refusal is said in Arabic', said.slice(0, 300));
  ok(await card.getByTestId('directory-trust').isDisabled(), 'nothing is trusted before the fingerprint is confirmed');
  await card.getByTestId('assistant-doctor').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '1-refused.png' });
  p.on('response', async (r) => { if (/\/apply$/.test(r.url())) session = (await r.json().catch(() => ({}))).id; });
  await card.getByTestId('directory-sure').check(); await card.getByTestId('directory-trust').click();
  await card.getByText('خادم النموذج يستجيب', { exact: false }).waitFor(); ok(true, 'trusted, and the test is good at once');
  await p.waitForTimeout(600); await card.getByTestId('assistant-test-result').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '2-good.png' });
} catch (e) { ok(false, 'trust', e.message.split('\n')[0]); await p.screenshot({ path: OUT + 'x.png' }); }
if (session) { const r = await call('POST', `/settings/certificates/sessions/${session}/restore`, { reason: 'نهاية التجربة' }); ok(r.s === 200 && r.b.state === 'RESTORED', 'the trust is as before', JSON.stringify(r)); }
const v = before.saved; // the stored key is not in the answer; saving without one keeps it
const back = v ? await call('PUT', '/settings/integration/assistant', { enabled: v.enabled, baseUrl: v.baseUrl, model: v.model, timeoutSeconds: v.timeoutSeconds, readFiles: v.readFiles }) : await call('DELETE', '/settings/integration/assistant');
ok(back.s === 200 && JSON.stringify(back.b.saved) === JSON.stringify(v), 'the settings are as before', JSON.stringify(back.b.saved));
await b.close(); srv.close(); srv.closeAllConnections(); rmSync(W, { recursive: true, force: true }); console.log(failed ? 'FAILED ' + failed : 'ALL PASSED'); process.exitCode = failed ? 1 : 0;
