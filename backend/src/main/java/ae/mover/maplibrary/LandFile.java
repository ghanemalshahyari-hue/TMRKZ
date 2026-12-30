package ae.mover.maplibrary;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Reads a .landdata file (ADR-157; its form is described in ops/land/build_land_data.py): gzip text, a JSON header, then one building or
 * road on each line, handed on as EWKB. The file is not trusted: its lines, its whole size and every coordinate are limited.
 */
final class LandFile implements Closeable {

    static final String ENDING = ".landdata";
    private static final int MAX_LINE = 4 << 20;
    private static final long MAX_TEXT = 4L << 30;
    private static final int SRID_FLAG = 0x2000_0000;

    /** {@code kind} is null for a building; otherwise one of M, L, S, T. */
    record Feature(String kind, String name, String ref, byte[] ewkb) {
    }

    private final InputStream in;
    private final byte[] buffer = new byte[1 << 16];
    private int at;
    private int end;
    private long text;

    LandFile(Path file) throws IOException {
        this(Files.newInputStream(file));
    }

    LandFile(InputStream raw) throws IOException {
        try {
            in = new GZIPInputStream(new BufferedInputStream(raw, 1 << 16), 1 << 16);
        } catch (IOException e) {
            raw.close();
            throw broken();
        }
    }

    static MapFileException broken() {
        return new MapFileException("ملف المباني والطرق تالف أو غير مكتمل. انسخه من جديد ثم ارفعه.");
    }

    /** The next line, or null at the end. */
    String line() throws IOException {
        ByteArrayOutputStream long_ = null;
        while (true) {
            if (at == end) {
                try {
                    end = in.read(buffer);
                } catch (IOException e) {
                    throw broken();
                }
                at = 0;
                if (end < 0) {
                    end = 0;
                    return long_ == null ? null : long_.toString(StandardCharsets.UTF_8);
                }
                text += end;
                if (text > MAX_TEXT) {
                    throw broken();
                }
            }
            int from = at;
            while (at < end && buffer[at] != '\n') {
                at++;
            }
            if (at < end && long_ == null) {
                return new String(buffer, from, at++ - from, StandardCharsets.UTF_8);
            }
            long_ = long_ == null ? new ByteArrayOutputStream() : long_;
            long_.write(buffer, from, at - from);
            if (long_.size() > MAX_LINE) {
                throw broken();
            }
            if (at < end) {
                at++;
                return long_.toString(StandardCharsets.UTF_8);
            }
        }
    }

    /** The next building or road, or null at the end. */
    Feature next() throws IOException {
        String l = line();
        if (l == null) {
            return null;
        }
        String[] f = l.split("\t", -1);
        try {
            if (f[0].equals("B") && f.length == 2) {
                return new Feature(null, null, null, area(f[1]));
            }
            if (f[0].equals("R") && f.length == 5 && f[1].matches("[MLST]")) {
                double[] p = points(f[4], 2);
                ByteBuffer b = buffer(9 + 4 + p.length * 8).putInt(2 | SRID_FLAG).putInt(4326).putInt(p.length / 2);
                put(b, p);
                return new Feature(f[1], name(f[2]), name(f[3]), b.array());
            }
        } catch (NumberFormatException e) {
            throw broken();
        }
        throw broken();
    }

    private static String name(String s) {
        String n = s.replaceAll("[\\p{Cntrl}<>]", " ").strip();
        return n.isEmpty() ? null : n.length() > 120 ? n.substring(0, 120) : n;
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).put((byte) 1);
    }

    private static void put(ByteBuffer b, double[] p) {
        for (double v : p) {
            b.putDouble(v);
        }
    }

    private static byte[] area(String s) {
        List<List<double[]>> polygons = new ArrayList<>();
        int size = 13;
        for (String polygon : s.split("\\|", -1)) {
            List<double[]> rings = new ArrayList<>();
            size += 9;
            for (String ring : polygon.split(";", -1)) {
                double[] p = points(ring, 3);
                rings.add(p);
                size += 4 + p.length * 8 + 16;
            }
            polygons.add(rings);
        }
        ByteBuffer b = buffer(size).putInt(6 | SRID_FLAG).putInt(4326).putInt(polygons.size());
        for (List<double[]> rings : polygons) {
            b.put((byte) 1).putInt(3).putInt(rings.size());
            for (double[] p : rings) {
                b.putInt(p.length / 2 + 1);
                put(b, p);
                b.putDouble(p[0]).putDouble(p[1]);
            }
        }
        return b.array();
    }

    /** Whole millionths of a degree, each after the first as the difference from the one before. */
    private static double[] points(String s, int least) {
        String[] n = s.split(" ");
        if (n.length % 2 != 0 || n.length < least * 2) {
            throw broken();
        }
        double[] p = new double[n.length];
        long x = 0;
        long y = 0;
        for (int i = 0; i < n.length; i += 2) {
            x += Integer.parseInt(n[i]);
            y += Integer.parseInt(n[i + 1]);
            if (Math.abs(x) > 180_000_000L || Math.abs(y) > 90_000_000L) {
                throw broken();
            }
            p[i] = x / 1e6;
            p[i + 1] = y / 1e6;
        }
        return p;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
