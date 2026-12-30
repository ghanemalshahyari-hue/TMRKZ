package ae.mover.maplibrary;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** Small uncompressed TIFF files for the tests: left half red, right half blue, with or without a place in them. */
final class TestTiff {

    private TestTiff() {
    }

    static byte[] make(int w, int h, double west, double north, double metres, int epsg, int bits) {
        TreeMap<Integer, Object[]> tags = new TreeMap<>();
        int bytes = bits / 8;
        tags.put(256, new Object[] {4, new long[] {w}});
        tags.put(257, new Object[] {4, new long[] {h}});
        tags.put(258, new Object[] {3, bits == 8 ? new long[] {8, 8, 8} : new long[] {bits}});
        tags.put(259, new Object[] {3, new long[] {1}});
        tags.put(262, new Object[] {3, new long[] {bits == 8 ? 2 : 1}});
        tags.put(277, new Object[] {3, new long[] {bits == 8 ? 3 : 1}});
        int row = w * (bits == 8 ? 3 : bytes);
        int strips = (h + 15) / 16;
        long[] at = new long[strips];
        long[] size = new long[strips];
        for (int i = 0; i < strips; i++) {
            size[i] = (long) row * Math.min(16, h - i * 16);
            at[i] = 8 + (long) i * 16 * row;
        }
        tags.put(273, new Object[] {4, at});
        tags.put(278, new Object[] {4, new long[] {16}});
        tags.put(279, new Object[] {4, size});
        if (metres > 0) {
            tags.put(33_550, new Object[] {12, new double[] {metres, metres, 0}});
            tags.put(33_922, new Object[] {12, new double[] {0, 0, 0, west, north, 0}});
        }
        if (epsg > 0) {
            tags.put(34_735, new Object[] {3, new long[] {1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, epsg}});
        }
        int pixels = row * h;
        ByteBuffer b = ByteBuffer.allocate(8 + pixels + 6 + tags.size() * 12 + 4096).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8 + pixels + pixels % 2);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (bits == 8) {
                    b.put((byte) (x < w / 2 ? 230 : 20)).put((byte) 30).put((byte) (x < w / 2 ? 20 : 230));
                } else {
                    b.putShort((short) (x + y));
                }
            }
        }
        b.position(8 + pixels + pixels % 2);
        int extra = b.position() + 2 + tags.size() * 12 + 4;
        List<Integer> keys = new ArrayList<>(tags.keySet());
        b.putShort((short) keys.size());
        for (int k : keys) {
            int type = (Integer) tags.get(k)[0];
            Object v = tags.get(k)[1];
            int n = v instanceof long[] l ? l.length : ((double[]) v).length;
            int each = type == 3 ? 2 : type == 4 ? 4 : 8;
            b.putShort((short) k).putShort((short) type).putInt(n);
            int here = b.position();
            int to = n * each <= 4 ? here : extra;
            for (int i = 0; i < n; i++) {
                switch (type) {
                    case 3 -> b.putShort(to + i * 2, (short) ((long[]) v)[i]);
                    case 4 -> b.putInt(to + i * 4, (int) ((long[]) v)[i]);
                    default -> b.putDouble(to + i * 8, ((double[]) v)[i]);
                }
            }
            if (to == extra) {
                b.putInt(here, extra);
                extra += n * each + n * each % 2;
            }
            b.position(here + 4);
        }
        b.putInt(0);
        byte[] out = new byte[extra];
        b.get(0, out);
        return out;
    }
}
