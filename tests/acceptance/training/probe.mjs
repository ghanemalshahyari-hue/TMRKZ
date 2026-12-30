// node probe.mjs <user> <hash> <out> : a picture and the numbered parts of a page, to write a scene
import { film } from './film.mjs'; const [, , u, h, o] = process.argv; const { open, go, done } = await film('zz');
const p = await open(u); await go(p, h, 3500); await p.screenshot({ path: `../../../docs/evidence/training-20261228/v4/${o}.png` });
console.log(await p.evaluate(() => [...document.querySelectorAll('main [data-testid], main section, main article, main aside, main details, main h2, main h3, main button, main .rs-actions')].map((e) => { const r = e.getBoundingClientRect(); return r.width ? `${e.tagName.toLowerCase()} ${e.className} ${e.dataset.testid ?? ''} [${[r.x, r.y, r.width, r.height].map(Math.round)}] ${e.children.length < 3 ? e.textContent.trim().slice(0, 40) : ''}` : ''; }).filter(Boolean).slice(0, 110).join('\n')));
await done();
