import { describe, expect, it } from 'vitest';
import { mapRoom } from './mapRoom';

const map = { left: 0, top: 100, right: 1440, bottom: 800 };
describe('mapRoom', () => {
  it('clears the list and the card beside it on one side, the layers on the other', () => {
    const r = mapRoom(map, [{ left: 1178, top: 116, right: 1428, bottom: 790 }, { left: 835, top: 116, right: 1158, bottom: 500 }, { left: 12, top: 116, right: 245, bottom: 445 }]);
    expect(r).toEqual({ left: 293, top: 48, right: 653, bottom: 48 });
  });
  it('takes from the bottom when a panel lies across a phone', () => {
    const r = mapRoom({ left: 0, top: 0, right: 390, bottom: 700 }, [{ left: 8, top: 450, right: 382, bottom: 692 }]);
    expect(r.bottom).toBe(298);
    expect(r.left).toBe(48);
  });
  it('always leaves a quarter of the map', () => {
    const r = mapRoom({ left: 0, top: 0, right: 1000, bottom: 600 }, [{ left: 0, top: 0, right: 490, bottom: 600 }, { left: 510, top: 0, right: 1000, bottom: 600 }]);
    expect(r.left + r.right).toBeLessThanOrEqual(751);
  });
});
