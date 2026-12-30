// the map on the page: move it, and turn a place on the ground into a place on the screen
const find = `Array.from(document.querySelectorAll('div')).find((d) => d.tmrkzMap)`;
export const jump = async (p, lng, lat, zoom) => { await p.evaluate(`${find}.tmrkzMap.jumpTo({center:[${lng},${lat}],zoom:${zoom}})`); await p.waitForTimeout(1800); };
export const at = (p, lng, lat) => p.evaluate(`(()=>{const m=${find}.tmrkzMap;const q=m.project([${lng},${lat}]);const r=m.getCanvas().getBoundingClientRect();return {x:r.left+q.x,y:r.top+q.y}})()`);
export const spot = (q, r = 22) => [Math.round(q.x - r), Math.round(q.y - r), 2 * r, 2 * r];
export const click = async (p, q, wait = 700) => { await p.mouse.move(q.x - 25, q.y + 8); await p.mouse.move(q.x, q.y, { steps: 4 }); await p.mouse.click(q.x, q.y); await p.waitForTimeout(wait); };
/** «مسار الاعتماد» under the request's map at 1360 x 800 */
export const ROUTE = [314, 668, 706, 120];
