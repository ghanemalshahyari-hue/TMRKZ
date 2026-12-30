import { describe, expect, it } from 'vitest';
import { columns, dragged, MIN_MAIN, MIN_SIDE, sized } from './splits';

describe('panels side by side', () => {
  it('leaves the page as it is until a width is chosen', () => {
    expect(columns([300, 800, 320], 1, {})).toEqual([300, null, 320]);
  });
  it('gives a panel its chosen width, and folds one away', () => {
    expect(columns([300, 800, 320], 1, { '-1': 450 })).toEqual([450, null, 320]);
    expect(columns([300, 800, 320], 1, { '1': -320 })).toEqual([300, null, 0]);
  });
  it('keeps the width of a panel while the other is hidden', () => {
    expect(columns([1100, 320], 0, { '-1': 450, '1': 400 })).toEqual([null, 400]);
  });
  it('never squeezes the main column away in a smaller window', () => {
    const c = columns([300, 300, 300], 1, { '-1': 700, '1': 200 });
    expect(c[0]! + c[2]!).toBe(900 - MIN_MAIN);
  });
  it('leaves a column to the page while its own buttons decide', () => {
    expect(columns([46, 1000, 320], 1, { '-1': 450 }, { '-1': true })).toEqual([46, null, 320]);
  });
  it('folds when dragged very narrow and remembers the width before', () => {
    expect(dragged(40, 330, 900)).toBe(-330);
    expect(dragged(120, 330, 900)).toBe(MIN_SIDE);
    expect(dragged(2000, 330, 900)).toBe(900);
  });
  it('sizes the panel, not the map, on either side', () => {
    expect([sized(0, 1), sized(1, 1), sized(0, 0)]).toEqual([0, 2, 1]);
  });
});
