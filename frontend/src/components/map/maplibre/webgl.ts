/**
 * Whether this browser can draw the MapLibre maps, and what to say when it cannot (30 Nov 2026: on a browser without WebGL2
 * MapLibre threw from the map's effect and the screen-wide ScreenBoundary replaced the WHOLE home page with «تعذر عرض هذه
 * الشاشة»; a map failure now stays inside the map's own box and the rest of the page keeps working).
 */

type ProbeCanvas = { getContext(kind: string): unknown };

let cached: boolean | undefined;

/**
 * True when a WebGL2 context can be created. The probe context is released at once (browsers cap live contexts). The result
 * is kept for the page's life; `make` and `fresh` exist for tests.
 */
export function supportsWebGL2(
  make: () => ProbeCanvas | null = () => (typeof document === 'undefined' ? null : document.createElement('canvas')),
  fresh = false,
): boolean {
  if (cached !== undefined && !fresh) return cached;
  let ok = false;
  try {
    const canvas = make();
    const gl = canvas?.getContext('webgl2') as { getExtension?: (n: string) => { loseContext?: () => void } | null } | null | undefined;
    if (gl) {
      ok = true;
      try {
        gl.getExtension?.('WEBGL_lose_context')?.loseContext?.();
      } catch {
        /* releasing the probe is best effort */
      }
    }
  } catch {
    ok = false;
  }
  if (!fresh) cached = ok;
  return ok;
}

export const MAP_UNAVAILABLE_TITLE = 'تعذر عرض الخريطة في هذا المتصفح';

export const NO_WEBGL2 =
  'المتصفح على هذا الجهاز لا يدعم WebGL2 (تسريع الرسوميات)، فلا تُرسم الخريطة. بقية الصفحة تعمل كالمعتاد. ' +
  'فعّل «استخدام تسريع الرسوميات» في إعدادات المتصفح أو افتح الصفحة في متصفح أحدث.';

/** The reason shown in the map's box: no WebGL2, a WebGL error, or the error's own message. */
export function mapFailureReason(error: unknown, webgl2: boolean): string {
  if (!webgl2) return NO_WEBGL2;
  const message = error instanceof Error ? error.message : typeof error === 'string' ? error : '';
  if (/webgl|gpu/i.test(message) || (error instanceof Error && /GPUInitialization/i.test(error.name))) return NO_WEBGL2;
  const text = message.trim();
  return text ? 'تعذر تشغيل الخريطة: ' + (text.length > 240 ? text.slice(0, 240) + '…' : text) : 'تعذر تشغيل الخريطة لسبب غير معروف.';
}
