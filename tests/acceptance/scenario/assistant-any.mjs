// «يقبل أي نموذج» (ADR-176): the assistant's card on the fictional environment, with the real models of this machine; then a real question.
import { done, ok, open, scene, T, pic, flat, tap, go } from './full-scenes.mjs'; 
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
await scene('ai-any', async () => {
  const p = await open('p14.admin'); await p.evaluate(() => localStorage.setItem('tmrkz.settings.group', 'identity')); await go(p, '#settings'); await p.waitForTimeout(1500);
  const card = T(p, 'integration-assistant'), url = card.getByLabel('عنوان خادم النموذج'), model = card.getByLabel('اسم النموذج (اختياري)');
  await card.getByLabel('تفعيل المساعد').check(); await card.getByLabel('مهلة الاستجابة (ثانية)').fill('280');
  const H = 'host.docker.internal:11434', test = async (u, m) => { await url.fill(u); await model.fill(m); await card.getByRole('button', { name: 'اختبار الاتصال' }).click(); const r = T(p, 'assistant-test-result'); await p.waitForTimeout(300); await card.getByRole('button', { name: 'اختبار الاتصال' }).and(p.locator(':enabled')).waitFor({ timeout: 290000 }); return flat(await r.innerText()); };
  for (const [u, m] of [[H, 'qwen2.5:14b'], [H, ''], ['http://' + H + '/v1', 'QWEN2.5:14B'], ['http://' + H + '/api/chat', 'qwen2.5:14b'], ['localhost:11434', 'qwen2.5:14b'], ['http://' + H + '/v1/chat/completions/', 'qwen2.5']]) { const t = await test(u, m); ok(/يستجيب/.test(t) && /qwen2\.5/i.test(t), `${u} + ${m}`, t); console.log('   ', t); }
  await pic(p, 'ai-any-ok');
  const none = await test(H, 'not-there'); ok(/اختر من نماذجه/.test(none) && !/bge/.test(none), 'اسم غير موجود: تظهر أسماء النماذج', none); await pic(p, 'ai-any-names');
  await tap(p, T(p, 'assistant-test-result').getByRole('button', { name: 'qwen2.5:14b' })); ok((await model.inputValue()) === 'qwen2.5:14b', 'اختيار الاسم بضغطة');
  const bad = await test('host.docker.internal:1', ''); ok(/تعذّر الوصول/.test(bad), 'عنوان لا خادم عليه', bad);
  await url.fill(H); await model.fill('qwen2.5:14b'); await tap(p, card.getByRole('button', { name: 'حفظ', exact: true }), 2000);
  const a = await p.evaluate(async () => { const r = await fetch('/api/v1/assistant/ask', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ question: 'كيف أضيف مستخدماً إلى الوحدة؟', screen: 'permissions' }) }); return { s: r.status, b: await r.json() }; });
  ok(a.b.answer, 'إجابة حقيقية من النموذج بعد الحفظ', JSON.stringify(a).slice(0, 300)); console.log('   ', flat(a.b.answer ?? '').slice(0, 260)); await pic(p, 'ai-any-saved');
  await url.fill('http://host.docker.internal:11434/v1'); await card.getByLabel('مهلة الاستجابة (ثانية)').fill('110'); await tap(p, card.getByRole('button', { name: 'حفظ', exact: true }), 1500); p.trouble.length = 0; // as it was
});
await done();
