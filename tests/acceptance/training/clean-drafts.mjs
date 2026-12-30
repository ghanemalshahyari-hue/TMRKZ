// the drafts of one person in the filming environment: node clean-drafts.mjs p01.new
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('training environment only');
const { apiSession } = await import('../lib/browser.mjs'); const s = await apiSession(process.argv[2]);
const l = (await s.get('/restationing-requests')).body; for (const r of (l.items ?? l)) { const n = r.displayState ?? r.state; if (/DRAFT/.test(n + r.state)) { const x = await fetch(`http://localhost:8096/api/v1/restationing-requests/${r.id}`, { method: 'DELETE', headers: { Cookie: s.cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' } }); console.log(r.number, n, x.status); } else console.log(r.number, n, r.id); }
