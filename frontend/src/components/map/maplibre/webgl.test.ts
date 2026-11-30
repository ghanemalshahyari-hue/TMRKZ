import { describe, expect, it } from 'vitest';
import { NO_WEBGL2, mapFailureReason, supportsWebGL2 } from './webgl';

describe('WebGL2 check', () => {
  it('is true when a WebGL2 context is created, and releases the probe', () => {
    let released = false;
    const canvas = { getContext: (k: string) => (k === 'webgl2' ? { getExtension: () => ({ loseContext: () => (released = true) }) } : null) };
    expect(supportsWebGL2(() => canvas, true)).toBe(true);
    expect(released).toBe(true);
  });

  it('is false without a context, without a canvas, or when the browser throws', () => {
    expect(supportsWebGL2(() => ({ getContext: () => null }), true)).toBe(false);
    expect(supportsWebGL2(() => null, true)).toBe(false);
    expect(
      supportsWebGL2(() => ({
        getContext: () => {
          throw new Error('blocked');
        },
      }), true),
    ).toBe(false);
  });

  it('defaults to false where there is no document (tests, workers)', () => {
    expect(supportsWebGL2(undefined, true)).toBe(false);
  });
});

describe('map failure reason', () => {
  it('names WebGL2 when it is missing or the error is about the GPU', () => {
    expect(mapFailureReason(null, false)).toBe(NO_WEBGL2);
    const gpu = Object.assign(new Error('WebGL2 is required to display this map.'), { name: 'GPUInitializationError' });
    expect(mapFailureReason(gpu, true)).toBe(NO_WEBGL2);
  });

  it("gives any other error's own message, shortened", () => {
    expect(mapFailureReason(new Error('Failed to fetch dynamically imported module'), true)).toBe('تعذر تشغيل الخريطة: Failed to fetch dynamically imported module');
    expect(mapFailureReason(new Error('x'.repeat(500)), true).length).toBeLessThan(270);
    expect(mapFailureReason(undefined, true)).toBe('تعذر تشغيل الخريطة لسبب غير معروف.');
  });
});
