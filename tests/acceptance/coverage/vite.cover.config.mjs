// The application's pages built a second time with the place of every control in the source written on it (data-src="File.tsx:line"), so a
// test can say which controls of the program were really pressed. Used by lib/cover.mjs only; never delivered.
//   cd frontend && VITE_STATIONING_V3=true VITE_FLOW_STUDIO=false npx vite build --config ../tests/acceptance/coverage/vite.cover.config.mjs
import { createRequire } from 'node:module';
import { appendFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
const front = resolve(import.meta.dirname, '../../../frontend'), req = createRequire(front + '/package.json');
const ts = req('typescript'), { mergeConfig, loadConfigFromFile } = await import('file:///' + req.resolve('vite').replace(/\\/g, '/').replace(/index\.cjs$/, 'dist/node/index.js'));
const out = resolve(front, '../ops/test-env/.generated/cover-dist'), list = resolve(front, '../docs/evidence/full-ui-20270101/controls.txt');
const PRESS = new Set(['button', 'a', 'summary', 'input', 'select', 'textarea', 'form', 'dialog', 'label']), ON = /^on(Click|Change|Submit|KeyDown|Pointer|Mouse|Drag|Drop|Input|Toggle|DoubleClick)/;
const mark = { name: 'mark-controls', enforce: 'pre', buildStart() { mkdirSync(resolve(list, '..'), { recursive: true }); writeFileSync(list, ''); }, transform(code, id) {
  if (!/\/src\/.*\.tsx$/.test(id.replace(/\\/g, '/')) || id.includes('.test.')) return null;
  const file = id.replace(/\\/g, '/').split('/src/')[1], sf = ts.createSourceFile(id, code, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX), put = [], lines = [];
  const visit = (n) => { if (ts.isJsxOpeningElement(n) || ts.isJsxSelfClosingElement(n)) { const tag = n.tagName.getText(sf), at = n.attributes.properties.filter(ts.isJsxAttribute), names = at.map((a) => a.name.getText(sf));
    if (/^[a-z]/.test(tag) && ((PRESS.has(tag) && !['label', 'form', 'dialog'].includes(tag)) || names.some((x) => ON.test(x)))) { const ln = sf.getLineAndCharacterOfPosition(n.getStart(sf)).line + 1, col = sf.getLineAndCharacterOfPosition(n.getStart(sf)).character, key = `${file}:${ln}:${col}`;
      put.push([n.tagName.getEnd(), ` data-src="${key}"`]); const text = (ts.isJsxOpeningElement(n) ? n.parent.getText(sf) : n.getText(sf)).replace(/\s+/g, ' ').slice(0, 220); lines.push([key, tag, names.filter((x) => ON.test(x)).join('+'), text].join('\t')); } } ts.forEachChild(n, visit); };
  visit(sf); if (!put.length && !file.endsWith('OfflineMapLibre.tsx')) return null; if (lines.length) appendFileSync(list, lines.join('\n') + '\n'); let s = code; /* every map can be asked where a place stands on the screen */ for (const [i, t] of put.sort((a, b) => b[0] - a[0])) s = s.slice(0, i) + t + s.slice(i); if (file.endsWith('maplibre/OfflineMapLibre.tsx')) s = s.replace('mapRef.current = map;', 'mapRef.current = map; (host.current as any).tmrkzMap = map;'); return { code: s, map: null }; } };
const base = (await loadConfigFromFile({ command: 'build', mode: 'production' }, front + '/vite.config.ts', front)).config;
export default mergeConfig(base, { root: front, plugins: [mark], build: { outDir: out, emptyOutDir: true } });
