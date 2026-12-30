package ae.mover.maplibrary;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/** The first directory of a TIFF file: its shape and, for a GeoTIFF, where it lies on the ground. The pixels are read by the JDK. */
final class TiffTags {

    private static final int[] SIZES = {0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8};
    private final Map<Integer, double[]> numbers = new HashMap<>();
    private final Map<Integer, String> texts = new HashMap<>();

    static TiffTags read(Path file) throws IOException {
        TiffTags t = new TiffTags();
        try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer h = bytes(in, 0, 8);
            h.order(h.get(0) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
            int magic = h.getShort(2);
            if (magic == 43) {
                throw new MapFileException("الملف من نوع BigTIFF (أكبر من 4 غيغابايت) وهذا غير مدعوم. احفظه لوحات أصغر، أو بصيغة MBTiles أو PMTiles.");
            }
            if (h.get(0) != h.get(1) || h.get(0) != 'I' && h.get(0) != 'M' || magic != 42) {
                throw new MapFileException("الملف ليس صورة TIFF صحيحة.");
            }
            long at = h.getInt(4) & 0xffffffffL;
            int n = bytes(in, at, 2).order(h.order()).getShort(0) & 0xffff;
            ByteBuffer d = bytes(in, at + 2, n * 12).order(h.order());
            for (int i = 0; i < n; i++) {
                int tag = d.getShort(i * 12) & 0xffff;
                int type = d.getShort(i * 12 + 2) & 0xffff;
                long count = d.getInt(i * 12 + 4) & 0xffffffffL;
                boolean wanted = tag >= 256 && tag <= 258 || tag == 259 || tag == 277 || tag == 278 || tag == 322 || tag == 323 || tag == 339 || tag >= 33_550 && tag <= 34_737
                        || tag == 42_113;
                if (!wanted || type < 1 || type > 12 || count > 100_000) {
                    continue;
                }
                int size = (int) count * SIZES[type];
                ByteBuffer v = size <= 4 ? bytes(in, at + 2 + i * 12L + 8, size) : bytes(in, d.getInt(i * 12 + 8) & 0xffffffffL, size);
                v.order(h.order());
                if (type == 2) {
                    t.texts.put(tag, new String(v.array(), StandardCharsets.ISO_8859_1).replace("\0", "").strip());
                    continue;
                }
                double[] out = new double[(int) count];
                for (int k = 0; k < out.length; k++) {
                    out[k] = switch (type) {
                        case 3 -> v.getShort(k * 2) & 0xffff;
                        case 8 -> v.getShort(k * 2);
                        case 4 -> v.getInt(k * 4) & 0xffffffffL;
                        case 9 -> v.getInt(k * 4);
                        case 11 -> v.getFloat(k * 4);
                        case 12 -> v.getDouble(k * 8);
                        case 5, 10 -> v.getInt(k * 8) / (double) v.getInt(k * 8 + 4);
                        default -> v.get(k) & 255;
                    };
                }
                t.numbers.put(tag, out);
            }
        }
        return t;
    }

    private static ByteBuffer bytes(FileChannel in, long at, int length) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(length);
        while (b.hasRemaining()) {
            if (in.read(b, at + b.position()) < 0) {
                throw new MapFileException("ملف TIFF غير مكتمل: ينقصه جزء منه. انسخه من جديد ثم أعد رفعه.");
            }
        }
        return b.flip();
    }

    int number(int tag, int otherwise) {
        double[] v = numbers.get(tag);
        return v == null || v.length == 0 ? otherwise : (int) v[0];
    }

    double[] list(int tag) {
        return numbers.get(tag);
    }

    /** The colour value that means «nothing here» (GDAL writes it as text), or null. */
    Integer nothing() {
        try {
            String s = texts.get(42_113);
            return s == null ? null : (int) Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Heights and satellite measurements are numbers, not a picture: they are said, not drawn wrongly. */
    void requirePicture() {
        double[] bits = numbers.getOrDefault(258, new double[] {1});
        for (double b : bits) {
            if (b > 8) {
                throw new MapFileException("الملف قياسات (" + (int) b + " بت) وليس صورة خريطة، مثل ملفات الارتفاعات. المدعوم صور بعمق 8 بت.");
            }
        }
        if (number(339, 1) == 3) {
            throw new MapFileException("الملف قياسات عشرية وليس صورة خريطة، مثل ملفات الارتفاعات.");
        }
    }

    /** Pixel to ground: x = a·col + b·row + c, y = d·col + e·row + f, with the pixel's corner; null when the file has no place in it. */
    double[] affine() {
        double[] m = numbers.get(34_264);
        double[] scale = numbers.get(33_550);
        double[] tie = numbers.get(33_922);
        double[] a;
        if (m != null && m.length >= 8) {
            a = new double[] {m[0], m[1], m[3], m[4], m[5], m[7]};
        } else if (scale != null && scale.length >= 2 && tie != null && tie.length >= 6) {
            a = new double[] {scale[0], 0, tie[3] - tie[0] * scale[0], 0, -scale[1], tie[4] + tie[1] * scale[1]};
        } else {
            return null;
        }
        if (geoKey(1025) == 2) {
            a[2] -= (a[0] + a[1]) / 2;
            a[5] -= (a[3] + a[4]) / 2;
        }
        return a;
    }

    private int geoKey(int key) {
        double[] k = numbers.get(34_735);
        for (int i = 4; k != null && i + 3 < k.length; i += 4) {
            if (k[i] == key && k[i + 1] == 0) {
                return (int) k[i + 3];
            }
        }
        return 0;
    }

    /** The coordinate system the file names, or null when it names none this server knows for certain. */
    String srs() {
        int projected = geoKey(3072);
        int geographic = geoKey(2048);
        if (geoKey(1024) != 2 && projected > 1023 && projected < 32_767) {
            return "EPSG:" + projected;
        }
        if (geoKey(1024) == 2 && geographic > 1023 && geographic < 32_767) {
            return "EPSG:" + geographic;
        }
        int utm = geoKey(3074) - 16_000;
        if (utm >= 1 && utm <= 60 && geographic == 4326) {
            return "EPSG:" + (32_600 + utm);
        }
        if ((utm == 39 || utm == 40) && geographic == 4270) {
            return "EPSG:" + (27_000 + utm);
        }
        return null;
    }
}
