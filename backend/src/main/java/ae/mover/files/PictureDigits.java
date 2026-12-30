package ae.mover.files;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/**
 * Which of the digits ٠–٩ one piece of ink is, and how sure that is (ADR-151). Tesseract does not know these digits. A small
 * network trained by ops/tools/picture-digits/train.py on invented numbers; its weights are digits.bin and nothing else is needed.
 */
final class PictureDigits {

    /** Answers beside 0–9: a point or comma, a mark above the line (° ' "), and what is none of these. */
    static final int POINT = 10, ABOVE = 11, OTHER = 12;
    private static final int SIDE = 24, FULL = 20, C1 = 12, C2 = 24, HIDDEN = 64, OUT = 13;

    private static final float[][] W = load();

    private PictureDigits() {
    }

    record Guess(int is, double sure) {
    }

    private static float[][] load() {
        int[] sizes = {C1 * 9, C1, C1 * C2 * 9, C2, (C2 * 36 + 3) * HIDDEN, HIDDEN, HIDDEN * OUT, OUT};
        try (InputStream raw = PictureDigits.class.getResourceAsStream("/ocr/digits.bin"); DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw))) {
            float[][] w = new float[sizes.length][];
            for (int i = 0; i < sizes.length; i++) {
                w[i] = new float[sizes[i]];
                float k = in.readFloat();
                for (int j = 0; j < sizes[i]; j++) {
                    w[i][j] = in.readShort() * k;
                }
            }
            return w;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * {@code page}: grey, 0 ink to 255 paper. The box is one piece of ink. {@code tall}, {@code wide}: its size against the
     * tallest digit; {@code at}: where its middle stands between the top (0) and the foot (1) of the digits.
     */
    static Guess guess(int[] page, int w, int h, int x0, int y0, int x1, int y1, double tall, double wide, double at) {
        float[] a = conv(shape(page, w, h, x0, y0, x1, y1), 1, SIDE, W[0], W[1], C1);
        float[] b = conv(a, C1, SIDE / 2, W[2], W[3], C2);
        float[] in = java.util.Arrays.copyOf(b, b.length + 3);
        in[b.length] = (float) tall;
        in[b.length + 1] = (float) Math.min(wide, 3);
        in[b.length + 2] = (float) Math.max(-1, Math.min(2, at));
        float[] hidden = full(in, W[4], W[5], true), out = full(hidden, W[6], W[7], false);
        int best = 0;
        double sum = 0;
        for (int i = 0; i < OUT; i++) {
            best = out[i] > out[best] ? i : best;
        }
        for (float v : out) {
            sum += Math.exp(v - out[best]);
        }
        return new Guess(best, 1 / sum);
    }

    /** The ink of the box in a square of 24, its proportions kept. */
    private static float[] shape(int[] g, int w, int h, int x0, int y0, int x1, int y1) {
        double k = (double) FULL / Math.max(x1 - x0 + 1, y1 - y0 + 1);
        float[] o = new float[SIDE * SIDE];
        for (int i = 0; i < SIDE * 3; i++) {
            double sy = ((i + .5) / 3 - SIDE / 2.0) / k + (y0 + y1 + 1) / 2.0 - .5;
            for (int j = 0; j < SIDE * 3; j++) {
                double sx = ((j + .5) / 3 - SIDE / 2.0) / k + (x0 + x1 + 1) / 2.0 - .5;
                if (sy < y0 - 1.5 || sy > y1 + 1.5 || sx < x0 - 1.5 || sx > x1 + 1.5) {
                    continue;
                }
                int ix = Math.max(0, Math.min(w - 2, (int) Math.floor(sx))), iy = Math.max(0, Math.min(h - 2, (int) Math.floor(sy))), p = iy * w + ix;
                double ax = Math.max(0, Math.min(1, sx - ix)), ay = Math.max(0, Math.min(1, sy - iy));
                double v = (g[p] * (1 - ax) + g[p + 1] * ax) * (1 - ay) + (g[p + w] * (1 - ax) + g[p + w + 1] * ax) * ay;
                o[i / 3 * SIDE + j / 3] += (float) ((1 - v / 255) / 9);
            }
        }
        return o;
    }

    /** 3 × 3 windows, negatives dropped, then the largest of every 2 × 2. */
    private static float[] conv(float[] in, int from, int side, float[] w, float[] bias, int to) {
        int half = side / 2;
        float[] o = new float[to * half * half];
        for (int c = 0; c < to; c++) {
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    float v = bias[c];
                    for (int f = 0; f < from; f++) {
                        for (int j = -1; j <= 1; j++) {
                            for (int i = -1; i <= 1; i++) {
                                if (y + j >= 0 && y + j < side && x + i >= 0 && x + i < side) {
                                    v += w[((c * from + f) * 3 + j + 1) * 3 + i + 1] * in[(f * side + y + j) * side + x + i];
                                }
                            }
                        }
                    }
                    int at = (c * half + y / 2) * half + x / 2;
                    o[at] = Math.max(o[at], v);
                }
            }
        }
        return o;
    }

    private static float[] full(float[] in, float[] w, float[] bias, boolean cut) {
        float[] o = bias.clone();
        for (int i = 0; i < o.length; i++) {
            for (int j = 0; j < in.length; j++) {
                o[i] += w[i * in.length + j] * in[j];
            }
            o[i] = cut ? Math.max(0, o[i]) : o[i];
        }
        return o;
    }
}
