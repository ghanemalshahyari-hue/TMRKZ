package ae.mover.maplibrary;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * PMTiles version 3 (public-domain specification of Protomaps): the one tile file the map reads with range requests. A writer for
 * converted maps and a reader that checks an uploaded archive before it is accepted.
 */
final class Pmtiles {

    static final int MVT = 1;
    static final int PNG = 2;
    static final int JPEG = 3;
    static final int WEBP = 4;
    static final int AVIF = 5;
    static final int NONE = 1;
    static final int GZIP = 2;
    private static final int HEADER = 127;
    private static final int ROOT_MAX = 16_384 - HEADER;
    static final int MAX_TILES = 8_000_000;
    private static final int MAX_DIRECTORY = 64 * 1024 * 1024;

    private Pmtiles() {
    }

    record Header(long rootOffset, long rootLength, long metaOffset, long metaLength, long leafOffset, long leafLength, long dataOffset, long dataLength,
                  int internalCompression, int tileCompression, int tileType, int minZoom, int maxZoom, double west, double south, double east, double north) {
    }

    record Entry(long id, long offset, int length, int run) {
    }

    /** The number of a tile along the Hilbert curve, all zooms in one row. */
    static long id(int z, long x, long y) {
        long d = ((1L << (2 * z)) - 1) / 3;
        for (long s = (1L << z) / 2; s > 0; s /= 2) {
            long rx = (x & s) > 0 ? 1 : 0;
            long ry = (y & s) > 0 ? 1 : 0;
            d += s * s * ((3 * rx) ^ ry);
            if (ry == 0) {
                if (rx == 1) {
                    x = s - 1 - x;
                    y = s - 1 - y;
                }
                long t = x;
                x = y;
                y = t;
            }
        }
        return d;
    }

    // ---- writing --------------------------------------------------------------------------------------------------------

    /** Collects the tiles in any order in a file beside the result, then puts the archive together. */
    static final class Writer implements Closeable {
        private final Path dataFile;
        private final OutputStream data;
        private final Map<ByteBuffer, long[]> same = new HashMap<>();
        private long[] ids = new long[1024];
        private long[] offsets = new long[1024];
        private int[] lengths = new int[1024];
        private int count;
        private long written;
        private int minZoom = 99;
        private int maxZoom;

        Writer(Path dataFile) throws IOException {
            this.dataFile = dataFile;
            this.data = new BufferedOutputStream(Files.newOutputStream(dataFile), 1 << 20);
        }

        int count() {
            return count;
        }

        int minZoom() {
            return minZoom;
        }

        int maxZoom() {
            return maxZoom;
        }

        /** Keeps the bytes of a tile once: empty sea is the same small tile thousands of times. */
        long[] store(byte[] tile) throws IOException {
            ByteBuffer key = null;
            if (tile.length <= 8192 && same.size() < 200_000) {
                key = ByteBuffer.wrap(md5(tile));
                long[] known = same.get(key);
                if (known != null) {
                    return known;
                }
            }
            long[] at = {written, tile.length};
            data.write(tile);
            written += tile.length;
            if (key != null) {
                same.put(key, at);
            }
            return at;
        }

        void add(int z, long x, long y, byte[] tile) throws IOException {
            if (tile.length > 0) {
                add(z, x, y, store(tile));
            }
        }

        void add(int z, long x, long y, long[] stored) {
            if (z < 0 || z > 24 || x < 0 || y < 0 || x >= 1L << z || y >= 1L << z || stored[1] == 0) {
                return;
            }
            if (count == MAX_TILES) {
                throw new MapFileException("في الخريطة أكثر من 8 ملايين مربّع. قسّمها إلى مناطق أو قلّل درجات التكبير.");
            }
            if (count == ids.length) {
                ids = Arrays.copyOf(ids, count * 2);
                offsets = Arrays.copyOf(offsets, count * 2);
                lengths = Arrays.copyOf(lengths, count * 2);
            }
            ids[count] = id(z, x, y);
            offsets[count] = stored[0];
            lengths[count++] = (int) stored[1];
            minZoom = Math.min(minZoom, z);
            maxZoom = Math.max(maxZoom, z);
        }

        void finish(Path out, int tileType, int tileCompression, double[] bounds, byte[] metadata) throws IOException {
            data.close();
            if (count == 0) {
                throw new MapFileException("لا توجد مربّعات خريطة في الملف.");
            }
            sort(0, count - 1);
            int n = 0;
            int[] runs = new int[count];
            for (int i = 0; i < count; i++) {
                if (n > 0 && ids[i] < ids[n - 1] + runs[n - 1]) {
                    continue;
                }
                if (n > 0 && ids[i] == ids[n - 1] + runs[n - 1] && offsets[i] == offsets[n - 1] && lengths[i] == lengths[n - 1]) {
                    runs[n - 1]++;
                    continue;
                }
                ids[n] = ids[i];
                offsets[n] = offsets[i];
                lengths[n] = lengths[i];
                runs[n++] = 1;
            }
            byte[] root = gzip(directory(ids, offsets, lengths, runs, 0, n));
            ByteArrayOutputStream leaves = new ByteArrayOutputStream();
            for (int size = 4096; root.length > ROOT_MAX; size *= 2) {
                leaves.reset();
                int blocks = (n + size - 1) / size;
                long[] li = new long[blocks];
                long[] lo = new long[blocks];
                int[] ll = new int[blocks];
                for (int b = 0; b < blocks; b++) {
                    byte[] leaf = gzip(directory(ids, offsets, lengths, runs, b * size, Math.min(n, (b + 1) * size)));
                    li[b] = ids[b * size];
                    lo[b] = leaves.size();
                    ll[b] = leaf.length;
                    leaves.writeBytes(leaf);
                }
                root = gzip(directory(li, lo, ll, new int[blocks], 0, blocks));
            }
            byte[] meta = gzip(metadata);
            long metaAt = HEADER + root.length;
            long leafAt = metaAt + meta.length;
            long dataAt = leafAt + leaves.size();
            ByteBuffer h = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
            h.put("PMTiles".getBytes(StandardCharsets.US_ASCII)).put((byte) 3);
            h.putLong(HEADER).putLong(root.length).putLong(metaAt).putLong(meta.length).putLong(leafAt).putLong(leaves.size()).putLong(dataAt).putLong(written);
            h.putLong(count).putLong(n).putLong(0);
            h.put((byte) 0).put((byte) GZIP).put((byte) tileCompression).put((byte) tileType).put((byte) minZoom).put((byte) maxZoom);
            for (double b : bounds) {
                h.putInt((int) Math.round(b * 1e7));
            }
            h.put((byte) minZoom).putInt((int) Math.round((bounds[0] + bounds[2]) / 2 * 1e7)).putInt((int) Math.round((bounds[1] + bounds[3]) / 2 * 1e7));
            try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(out), 1 << 20)) {
                o.write(h.array());
                o.write(root);
                o.write(meta);
                leaves.writeTo(o);
                Files.copy(dataFile, o);
            }
        }

        private void sort(int lo, int hi) {
            while (lo < hi) {
                long pivot = ids[ThreadLocalRandom.current().nextInt(lo, hi + 1)];
                int i = lo;
                int j = hi;
                while (i <= j) {
                    while (ids[i] < pivot) {
                        i++;
                    }
                    while (ids[j] > pivot) {
                        j--;
                    }
                    if (i <= j) {
                        long a = ids[i];
                        ids[i] = ids[j];
                        ids[j] = a;
                        a = offsets[i];
                        offsets[i] = offsets[j];
                        offsets[j] = a;
                        int l = lengths[i];
                        lengths[i++] = lengths[j];
                        lengths[j--] = l;
                    }
                }
                if (j - lo < hi - i) {
                    sort(lo, j);
                    lo = i;
                } else {
                    sort(i, hi);
                    hi = j;
                }
            }
        }

        @Override
        public void close() throws IOException {
            data.close();
            Files.deleteIfExists(dataFile);
        }
    }

    private static byte[] directory(long[] ids, long[] offsets, int[] lengths, int[] runs, int from, int to) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, to - from);
        long last = 0;
        for (int i = from; i < to; i++) {
            varint(o, ids[i] - last);
            last = ids[i];
        }
        for (int i = from; i < to; i++) {
            varint(o, runs[i]);
        }
        for (int i = from; i < to; i++) {
            varint(o, lengths[i]);
        }
        for (int i = from; i < to; i++) {
            varint(o, i > from && offsets[i] == offsets[i - 1] + lengths[i - 1] ? 0 : offsets[i] + 1);
        }
        return o.toByteArray();
    }

    private static void varint(ByteArrayOutputStream o, long v) {
        while (v > 127) {
            o.write((int) (v & 127) | 128);
            v >>>= 7;
        }
        o.write((int) v);
    }

    static byte[] gzip(byte[] b) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(o)) {
            g.write(b);
        }
        return o.toByteArray();
    }

    private static byte[] md5(byte[] b) {
        try {
            return MessageDigest.getInstance("MD5").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- reading --------------------------------------------------------------------------------------------------------

    static final class Reader implements Closeable {
        private final FileChannel in;
        final Header header;

        Reader(Path file) throws IOException {
            in = FileChannel.open(file, StandardOpenOption.READ);
            try {
                header = header();
            } catch (IOException | RuntimeException e) {
                in.close();
                throw e;
            }
        }

        private Header header() throws IOException {
            long size = in.size();
            if (size < HEADER) {
                throw new MapFileException("ملف PMTiles ناقص أو تالف.");
            }
            ByteBuffer b = ByteBuffer.wrap(read(0, HEADER)).order(ByteOrder.LITTLE_ENDIAN);
            if (!new String(b.array(), 0, 7, StandardCharsets.US_ASCII).equals("PMTiles")) {
                throw new MapFileException("الملف ليس PMTiles.");
            }
            if (b.get(7) != 3) {
                throw new MapFileException("إصدار PMTiles في الملف قديم (" + b.get(7) + "). المدعوم الإصدار 3.");
            }
            Header h = new Header(b.getLong(8), b.getLong(16), b.getLong(24), b.getLong(32), b.getLong(40), b.getLong(48), b.getLong(56), b.getLong(64),
                    b.get(97), b.get(98), b.get(99), b.get(100), b.get(101), b.getInt(102) / 1e7, b.getInt(106) / 1e7, b.getInt(110) / 1e7, b.getInt(114) / 1e7);
            long[][] sections = {{h.rootOffset, h.rootLength}, {h.metaOffset, h.metaLength}, {h.leafOffset, h.leafLength}, {h.dataOffset, h.dataLength}};
            for (long[] s : sections) {
                if (s[0] < 0 || s[1] < 0 || s[0] > size || s[1] > size - s[0]) {
                    throw new MapFileException("ملف PMTiles غير مكتمل: ينقصه جزء من نهايته. انسخه من جديد ثم أعد رفعه.");
                }
            }
            if (h.minZoom > h.maxZoom || h.maxZoom > 24 || !(h.west < h.east) || !(h.south < h.north)) {
                throw new MapFileException("بيانات ملف PMTiles غير صحيحة (التكبير أو الحدود).");
            }
            return h;
        }

        private byte[] read(long at, long length) throws IOException {
            if (length > MAX_DIRECTORY) {
                throw new MapFileException("ملف PMTiles تالف.");
            }
            ByteBuffer b = ByteBuffer.allocate((int) length);
            while (b.hasRemaining()) {
                if (in.read(b, at + b.position()) < 0) {
                    throw new MapFileException("ملف PMTiles غير مكتمل.");
                }
            }
            return b.array();
        }

        private byte[] unpack(byte[] b, int compression) throws IOException {
            if (compression == NONE) {
                return b;
            }
            if (compression != GZIP) {
                throw new MapFileException("ضغط ملف PMTiles غير مدعوم في المتصفح. المدعوم gzip.");
            }
            try (InputStream g = new GZIPInputStream(new ByteArrayInputStream(b))) {
                byte[] out = g.readNBytes(MAX_DIRECTORY);
                if (out.length == MAX_DIRECTORY) {
                    throw new MapFileException("ملف PMTiles تالف.");
                }
                return out;
            }
        }

        String metadata() throws IOException {
            return header.metaLength == 0 ? "{}" : new String(unpack(read(header.metaOffset, header.metaLength), header.internalCompression), StandardCharsets.UTF_8);
        }

        private Entry[] directory(long at, long length) throws IOException {
            ByteBuffer b = ByteBuffer.wrap(unpack(read(at, length), header.internalCompression));
            try {
                long n = varint(b);
                if (n < 0 || n > b.remaining()) {
                    throw new MapFileException("ملف PMTiles تالف.");
                }
                long[] ids = new long[(int) n];
                int[] runs = new int[(int) n];
                int[] lengths = new int[(int) n];
                Entry[] out = new Entry[(int) n];
                long last = 0;
                for (int i = 0; i < n; i++) {
                    ids[i] = last += varint(b);
                }
                for (int i = 0; i < n; i++) {
                    runs[i] = (int) varint(b);
                }
                for (int i = 0; i < n; i++) {
                    lengths[i] = (int) varint(b);
                }
                for (int i = 0; i < n; i++) {
                    long v = varint(b);
                    out[i] = new Entry(ids[i], v == 0 && i > 0 ? out[i - 1].offset + out[i - 1].length : v - 1, lengths[i], runs[i]);
                }
                return out;
            } catch (java.nio.BufferUnderflowException e) {
                throw new MapFileException("ملف PMTiles تالف.");
            }
        }

        private static long varint(ByteBuffer b) {
            long v = 0;
            for (int s = 0; s < 64; s += 7) {
                byte c = b.get();
                v |= (long) (c & 127) << s;
                if (c >= 0) {
                    return v;
                }
            }
            return v;
        }

        byte[] tile(int z, long x, long y) throws IOException {
            long id = id(z, x, y);
            long at = header.rootOffset;
            long length = header.rootLength;
            for (int depth = 0; depth < 4; depth++) {
                Entry found = null;
                for (Entry e : directory(at, length)) {
                    if (e.id > id) {
                        break;
                    }
                    found = e;
                }
                if (found == null) {
                    return null;
                }
                if (found.run > 0) {
                    return id < found.id + found.run ? data(found) : null;
                }
                at = header.leafOffset + found.offset;
                length = found.length;
            }
            return null;
        }

        private byte[] data(Entry e) throws IOException {
            if (e.offset < 0 || e.length <= 0 || e.offset + e.length > header.dataLength) {
                throw new MapFileException("ملف PMTiles غير مكتمل: فيه مربّعات خارج الملف.");
            }
            return read(header.dataOffset + e.offset, e.length);
        }

        /** Reads every directory and a few tiles: a damaged or cut file is refused here, not on somebody's map. Returns the number of tiles. */
        long check() throws IOException {
            long tiles = 0;
            long worst = 0;
            Entry sample = null;
            for (Entry e : directory(header.rootOffset, header.rootLength)) {
                Entry[] list = {e};
                if (e.run == 0) {
                    if (e.offset < 0 || e.offset + e.length > header.leafLength) {
                        throw new MapFileException("ملف PMTiles غير مكتمل: فهرسه ناقص.");
                    }
                    list = directory(header.leafOffset + e.offset, e.length);
                }
                for (Entry t : list) {
                    tiles += Math.max(1, t.run);
                    worst = Math.max(worst, t.offset + t.length);
                    sample = sample == null ? t : sample;
                }
            }
            if (sample == null) {
                throw new MapFileException("لا توجد مربّعات خريطة في الملف.");
            }
            if (worst > header.dataLength) {
                throw new MapFileException("ملف PMTiles غير مكتمل: فيه مربّعات خارج الملف.");
            }
            data(sample);
            return tiles;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
