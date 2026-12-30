package ae.mover.maplibrary;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongConsumer;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Cuts georeferenced pictures into map tiles with the JDK alone. Each sheet is turned to the web map's projection through a grid of
 * points computed exactly by PROJ (one every two kilometres or closer) and straight lines between them; the pixels are read a block
 * at a time, so a sheet larger than the memory is no problem as long as its file is cut into tiles or strips.
 */
final class RasterTiler implements Closeable {

    static final int TILE = 256;
    static final int MAX_ZOOM = 18;
    private static final int OPEN_FILES = 24;

    /** One picture and its place. */
    static final class Sheet {
        final String path;
        final Path file;
        final boolean tiff;
        final int width;
        final int height;
        final int blockWidth;
        final int blockHeight;
        final Integer nothing;
        double minX;
        double minY;
        double maxX;
        double maxY;
        int cells;
        float[] gridX;
        float[] gridY;
        /** The part of the picture that is drawn: the printed margin is left out. */
        double left;
        double top;
        double right;
        double bottom;
        int zoom;

        private Sheet(String path, Path file, boolean tiff, int width, int height, int blockWidth, int blockHeight, Integer nothing) {
            this.path = path;
            this.file = file;
            this.tiff = tiff;
            this.width = width;
            this.height = height;
            this.blockWidth = blockWidth;
            this.blockHeight = blockHeight;
            this.nothing = nothing;
        }

        double metresPerPixel() {
            double lat = MapProjector.lat((minY + maxY) / 2);
            return (maxX - minX) * 40_075_016.7 * Math.cos(Math.toRadians(lat)) / width;
        }

        double groundHeightKm() {
            double lat = MapProjector.lat((minY + maxY) / 2);
            return (maxY - minY) * 40_075.0167 * Math.cos(Math.toRadians(lat));
        }

        double[] bounds() {
            return new double[] {MapProjector.lng(minX), MapProjector.lat(maxY), MapProjector.lng(maxX), MapProjector.lat(minY)};
        }
    }

    private record Key(Sheet sheet, int bx, int by) {
    }

    private record Open(ImageReader reader, ImageInputStream in) {
        void close() {
            reader.dispose();
            try {
                in.close();
            } catch (IOException e) {
                // only reading
            }
        }
    }

    private final long budget;
    private long held;
    private final LinkedHashMap<Key, int[]> blocks = new LinkedHashMap<>(64, 0.75f, true);
    private final LinkedHashMap<Path, Open> open = new LinkedHashMap<>(16, 0.75f, true);
    private Key lastKey;
    private int[] lastBlock;

    RasterTiler(long budget) {
        this.budget = budget;
    }

    static long defaultBudget() {
        return Math.max(256L << 20, Math.min(1L << 30, Runtime.getRuntime().maxMemory() / 6));
    }

    // ---- a sheet --------------------------------------------------------------------------------------------------------

    /** The picture's size and how it is read; refuses what cannot be drawn, with the reason. */
    Sheet sheet(String path, Path file, TiffTags tiff) throws IOException {
        Open o = reader(file, extension(path));
        int w = o.reader.getWidth(0);
        int h = o.reader.getHeight(0);
        int bw = w;
        int bh = h;
        Integer nothing = null;
        if (tiff != null) {
            tiff.requirePicture();
            nothing = tiff.nothing();
            int tw = tiff.number(322, 0);
            int th = tiff.number(323, 0);
            if (tw > 0 && th > 0) {
                bw = Math.max(tw, 1024 / tw * tw);
                bh = Math.max(th, 1024 / th * th);
            } else {
                int rows = (int) Math.min(h, Math.max(1, list(tiff, 278, h)));
                bh = Math.max(rows, 256 / rows * rows);
            }
        }
        if (w < 16 || h < 16) {
            throw new MapFileException("الصورة أصغر من أن تكون خريطة.");
        }
        if (4L * Math.min(bw, w) * Math.min(bh, h) > budget) {
            throw new MapFileException("الصورة كبيرة (" + w + "×" + h + ") ومحفوظة قطعة واحدة لا تُقرأ على أجزاء. احفظها GeoTIFF مقسّماً إلى مربّعات (tiled)، أو بصيغة MBTiles.");
        }
        return new Sheet(path, file, tiff != null, w, h, bw, bh, nothing);
    }

    private static double list(TiffTags t, int tag, double otherwise) {
        double[] v = t.list(tag);
        return v == null || v.length == 0 ? otherwise : v[0];
    }

    /** Places a sheet by its own coordinate system. {@code a}: pixel to ground as in {@link TiffTags#affine()}. */
    static void place(Sheet s, double[] a, String srs, double margin, MapProjector projector) {
        double det = a[0] * a[4] - a[1] * a[3];
        if (!(Math.abs(det) > 0) || !Double.isFinite(det)) {
            throw new MapFileException("إحداثيات الصورة غير صحيحة.");
        }
        crop(s, margin);
        int edge = 16;
        double[] ring = new double[edge * 8];
        for (int i = 0; i < edge; i++) {
            double t = (double) i / edge;
            double[][] p = {{s.left + t * (s.right - s.left), s.top}, {s.right, s.top + t * (s.bottom - s.top)}, {s.right - t * (s.right - s.left), s.bottom},
                    {s.left, s.bottom - t * (s.bottom - s.top)}};
            for (int k = 0; k < 4; k++) {
                ring[(i * 4 + k) * 2] = a[0] * p[k][0] + a[1] * p[k][1] + a[2];
                ring[(i * 4 + k) * 2 + 1] = a[3] * p[k][0] + a[4] * p[k][1] + a[5];
            }
        }
        if (srs.equals(MapProjector.WGS84)) {
            degrees(ring);
        }
        projector.transform(srs, MapProjector.WGS84, ring);
        degrees(ring);
        bounds(s, ring);
        double[] g = grid(s);
        projector.transform(MapProjector.WGS84, srs, g);
        for (int i = 0; i < s.gridX.length; i++) {
            double x = g[i * 2] - a[2];
            double y = g[i * 2 + 1] - a[5];
            s.gridX[i] = (float) ((a[4] * x - a[1] * y) / det);
            s.gridY[i] = (float) ((a[0] * y - a[3] * x) / det);
        }
    }

    /** Places a picture without coordinates by its four corners (latitude, longitude): top left, top right, bottom right, bottom left. */
    static void place(Sheet s, double[][] corners, double margin) {
        crop(s, margin);
        double[] ring = new double[8];
        double[][] m = new double[4][];
        for (int i = 0; i < 4; i++) {
            ring[i * 2] = corners[i][1];
            ring[i * 2 + 1] = corners[i][0];
            m[i] = new double[] {MapProjector.mx(corners[i][1]), MapProjector.my(corners[i][0])};
        }
        degrees(ring);
        double area = 0;
        for (int i = 0; i < 4; i++) {
            double[] p = m[i];
            double[] q = m[(i + 1) % 4];
            double[] r = m[(i + 2) % 4];
            double turn = (q[0] - p[0]) * (r[1] - q[1]) - (q[1] - p[1]) * (r[0] - q[0]);
            if (!(turn > 0)) {
                throw new MapFileException("ترتيب الزوايا غير صحيح. ابدأ بالعليا اليسرى، ثم العليا اليمنى، ثم السفلى اليمنى، ثم السفلى اليسرى.", "CORNERS");
            }
            area += turn;
        }
        if (area < 1e-14) {
            throw new MapFileException("الزوايا الأربع متقاربة جداً.", "CORNERS");
        }
        double[] h = homography(m, new double[][] {{0, 0}, {s.width, 0}, {s.width, s.height}, {0, s.height}});
        bounds(s, ring);
        double[] g = grid(s);
        for (int i = 0; i < s.gridX.length; i++) {
            double x = MapProjector.mx(g[i * 2]);
            double y = MapProjector.my(g[i * 2 + 1]);
            double w = h[6] * x + h[7] * y + 1;
            s.gridX[i] = (float) ((h[0] * x + h[1] * y + h[2]) / w);
            s.gridY[i] = (float) ((h[3] * x + h[4] * y + h[5]) / w);
        }
    }

    private static void crop(Sheet s, double margin) {
        s.left = s.width * margin;
        s.right = s.width * (1 - margin);
        s.top = s.height * margin;
        s.bottom = s.height * (1 - margin);
    }

    private static void degrees(double[] lngLat) {
        for (int i = 0; i < lngLat.length; i += 2) {
            if (!(Math.abs(lngLat[i]) <= 180.0001) || !(Math.abs(lngLat[i + 1]) <= 85.06)) {
                throw new MapFileException("إحداثيات الملف ليست درجات. اختر نظام الإحداثيات الصحيح.", "SRS");
            }
        }
    }

    private static void bounds(Sheet s, double[] ring) {
        s.minX = s.minY = 2;
        s.maxX = s.maxY = -1;
        for (int i = 0; i < ring.length; i += 2) {
            double x = MapProjector.mx(ring[i]);
            double y = MapProjector.my(ring[i + 1]);
            s.minX = Math.min(s.minX, x);
            s.maxX = Math.max(s.maxX, x);
            s.minY = Math.min(s.minY, y);
            s.maxY = Math.max(s.maxY, y);
        }
        double perPixel = Math.sqrt((s.maxX - s.minX) * (s.maxY - s.minY) / ((double) s.width * s.height));
        s.zoom = Math.max(0, Math.min(MAX_ZOOM, (int) Math.ceil(Math.log(1 / (perPixel * TILE)) / Math.log(2) - 0.4)));
    }

    private static double[] grid(Sheet s) {
        double metres = Math.max(s.maxX - s.minX, s.maxY - s.minY) * 40_000_000;
        s.cells = (int) Math.max(8, Math.min(256, Math.ceil(metres / 2000)));
        int n = s.cells + 1;
        s.gridX = new float[n * n];
        s.gridY = new float[n * n];
        double[] g = new double[n * n * 2];
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                g[(r * n + c) * 2] = MapProjector.lng(s.minX + (s.maxX - s.minX) * c / s.cells);
                g[(r * n + c) * 2 + 1] = MapProjector.lat(s.minY + (s.maxY - s.minY) * r / s.cells);
            }
        }
        return g;
    }

    /** The eight numbers of the projective map that takes four points to four others. */
    private static double[] homography(double[][] from, double[][] to) {
        double[][] m = new double[8][9];
        for (int i = 0; i < 4; i++) {
            double x = from[i][0];
            double y = from[i][1];
            m[i * 2] = new double[] {x, y, 1, 0, 0, 0, -x * to[i][0], -y * to[i][0], to[i][0]};
            m[i * 2 + 1] = new double[] {0, 0, 0, x, y, 1, -x * to[i][1], -y * to[i][1], to[i][1]};
        }
        for (int c = 0; c < 8; c++) {
            int best = c;
            for (int r = c + 1; r < 8; r++) {
                best = Math.abs(m[r][c]) > Math.abs(m[best][c]) ? r : best;
            }
            double[] t = m[c];
            m[c] = m[best];
            m[best] = t;
            if (Math.abs(m[c][c]) < 1e-18) {
                throw new MapFileException("الزوايا الأربع لا تصنع شكلاً رباعياً.", "CORNERS");
            }
            for (int r = 0; r < 8; r++) {
                if (r != c) {
                    double f = m[r][c] / m[c][c];
                    for (int k = c; k < 9; k++) {
                        m[r][k] -= f * m[c][k];
                    }
                }
            }
        }
        double[] out = new double[8];
        for (int i = 0; i < 8; i++) {
            out[i] = m[i][8] / m[i][i];
        }
        return out;
    }

    // ---- pixels ---------------------------------------------------------------------------------------------------------

    private static String extension(String path) {
        String e = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return e.equals("tiff") ? "tif" : e.equals("jpeg") ? "jpg" : e;
    }

    private Open reader(Path file, String ext) throws IOException {
        Open o = open.get(file);
        if (o != null) {
            return o;
        }
        Iterator<ImageReader> readers = ImageIO.getImageReadersBySuffix(ext);
        if (!readers.hasNext()) {
            throw new MapFileException("صيغة الصورة غير مدعومة.");
        }
        ImageInputStream in = new javax.imageio.stream.FileImageInputStream(file.toFile());
        ImageReader r = readers.next();
        r.setInput(in, false, true);
        o = new Open(r, in);
        open.put(file, o);
        if (open.size() > OPEN_FILES) {
            Iterator<Open> i = open.values().iterator();
            i.next().close();
            i.remove();
        }
        return o;
    }

    private int[] block(Sheet s, int bx, int by) throws IOException {
        if (lastKey != null && lastKey.sheet == s && lastKey.bx == bx && lastKey.by == by) {
            return lastBlock;
        }
        Key k = new Key(s, bx, by);
        int[] b = blocks.get(k);
        if (b == null) {
            Rectangle r = new Rectangle(bx * s.blockWidth, by * s.blockHeight, Math.min(s.blockWidth, s.width - bx * s.blockWidth),
                    Math.min(s.blockHeight, s.height - by * s.blockHeight));
            b = pixels(s, r);
            held += 4L * b.length;
            Iterator<Map.Entry<Key, int[]>> i = blocks.entrySet().iterator();
            while (held > budget && i.hasNext()) {
                held -= 4L * i.next().getValue().length;
                i.remove();
            }
            blocks.put(k, b);
        }
        lastKey = k;
        lastBlock = b;
        return b;
    }

    private int[] pixels(Sheet s, Rectangle r) throws IOException {
        BufferedImage image;
        try {
            ImageReader reader = reader(s.file, extension(s.path)).reader;
            ImageReadParam p = reader.getDefaultReadParam();
            p.setSourceRegion(r);
            image = reader.read(0, p);
        } catch (IOException | RuntimeException e) {
            throw new MapFileException("تعذرت قراءة الصورة «" + name(s.path) + "»: الملف تالف أو ضغطه غير مدعوم. احفظها GeoTIFF عادياً ثم ارفعها.");
        }
        int[] out = image.getRGB(0, 0, r.width, r.height, null, 0, r.width);
        if (s.nothing != null && image.getRaster().getTransferType() == java.awt.image.DataBuffer.TYPE_BYTE) {
            Raster raster = image.getRaster();
            int bands = Math.min(3, raster.getNumBands());
            int[] line = new int[r.width * raster.getNumBands()];
            for (int y = 0; y < r.height; y++) {
                raster.getPixels(0, y, r.width, 1, line);
                for (int x = 0; x < r.width; x++) {
                    boolean nothing = true;
                    for (int b = 0; b < bands && nothing; b++) {
                        nothing = line[x * raster.getNumBands() + b] == s.nothing;
                    }
                    if (nothing) {
                        out[y * r.width + x] = 0;
                    }
                }
            }
        }
        return out;
    }

    static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private int pixel(Sheet s, int x, int y) throws IOException {
        x = Math.max(0, Math.min(s.width - 1, x));
        y = Math.max(0, Math.min(s.height - 1, y));
        int bx = x / s.blockWidth;
        int by = y / s.blockHeight;
        int w = Math.min(s.blockWidth, s.width - bx * s.blockWidth);
        return block(s, bx, by)[(y - by * s.blockHeight) * w + x - bx * s.blockWidth];
    }

    /** Draws a sheet into the empty pixels of a tile. */
    private void draw(Sheet s, int z, long tx, long ty, int[] out) throws IOException {
        double size = 1.0 / (1L << z);
        for (int j = 0; j < TILE; j++) {
            double v = ((ty + (j + 0.5) / TILE) * size - s.minY) / (s.maxY - s.minY) * s.cells;
            if (v < 0 || v > s.cells) {
                continue;
            }
            int row = Math.min(s.cells - 1, (int) v);
            double fv = v - row;
            for (int i = 0; i < TILE; i++) {
                int at = j * TILE + i;
                if (out[at] >>> 24 == 255) {
                    continue;
                }
                double u = ((tx + (i + 0.5) / TILE) * size - s.minX) / (s.maxX - s.minX) * s.cells;
                if (u < 0 || u > s.cells) {
                    continue;
                }
                int col = Math.min(s.cells - 1, (int) u);
                double fu = u - col;
                int g = row * (s.cells + 1) + col;
                int h = g + s.cells + 1;
                double px = (s.gridX[g] * (1 - fu) + s.gridX[g + 1] * fu) * (1 - fv) + (s.gridX[h] * (1 - fu) + s.gridX[h + 1] * fu) * fv;
                double py = (s.gridY[g] * (1 - fu) + s.gridY[g + 1] * fu) * (1 - fv) + (s.gridY[h] * (1 - fu) + s.gridY[h + 1] * fu) * fv;
                if (px < s.left || py < s.top || px >= s.right || py >= s.bottom) {
                    continue;
                }
                int x0 = (int) Math.floor(px - 0.5);
                int y0 = (int) Math.floor(py - 0.5);
                int c = mix(pixel(s, x0, y0), pixel(s, x0 + 1, y0), pixel(s, x0, y0 + 1), pixel(s, x0 + 1, y0 + 1), px - 0.5 - x0, py - 0.5 - y0);
                if (c >>> 24 > out[at] >>> 24) {
                    out[at] = c;
                }
            }
        }
    }

    private static int mix(int a, int b, int c, int d, double fx, double fy) {
        if (a == b && b == c && c == d) {
            return a;
        }
        int[] p = {a, b, c, d};
        double[] w = {(1 - fx) * (1 - fy), fx * (1 - fy), (1 - fx) * fy, fx * fy};
        return weigh(p, w);
    }

    private static int weigh(int[] p, double[] w) {
        double al = 0;
        double r = 0;
        double g = 0;
        double b = 0;
        for (int i = 0; i < 4; i++) {
            double k = w[i] * (p[i] >>> 24);
            al += k;
            r += k * (p[i] >> 16 & 255);
            g += k * (p[i] >> 8 & 255);
            b += k * (p[i] & 255);
        }
        if (al < 1) {
            return 0;
        }
        return (int) (al + 0.5) << 24 | (int) (r / al + 0.5) << 16 | (int) (g / al + 0.5) << 8 | (int) (b / al + 0.5);
    }

    // ---- the pyramid ----------------------------------------------------------------------------------------------------

    /** How many tiles of the finest zoom the sheets touch at most: for the progress, and to refuse what would never end. */
    static long estimate(List<Sheet> sheets, int zoom) {
        long n = 0;
        for (Sheet s : sheets) {
            double f = 1L << zoom;
            n += ((long) (s.maxX * f) - (long) (s.minX * f) + 1) * ((long) (s.maxY * f) - (long) (s.minY * f) + 1);
        }
        return n;
    }

    /** Every tile from the finest zoom up to {@code minZoom}: the finest from the sheets, each coarser one from the four below it. */
    void pyramid(List<Sheet> sheets, int minZoom, int maxZoom, Pmtiles.Writer out, LongConsumer done) throws IOException {
        double f = 1L << minZoom;
        double minX = 1;
        double minY = 1;
        double maxX = 0;
        double maxY = 0;
        for (Sheet s : sheets) {
            minX = Math.min(minX, s.minX);
            minY = Math.min(minY, s.minY);
            maxX = Math.max(maxX, s.maxX);
            maxY = Math.max(maxY, s.maxY);
        }
        long[] n = {0};
        for (long x = (long) (minX * f); x <= (long) Math.min(f - 1, maxX * f); x++) {
            for (long y = (long) (minY * f); y <= (long) Math.min(f - 1, maxY * f); y++) {
                build(sheets, minZoom, x, y, maxZoom, out, n, done);
            }
        }
    }

    private int[] build(List<Sheet> sheets, int z, long x, long y, int maxZoom, Pmtiles.Writer out, long[] n, LongConsumer done) throws IOException {
        double f = 1L << z;
        List<Sheet> here = new ArrayList<>();
        for (Sheet s : sheets) {
            if (s.maxX * f > x && s.minX * f < x + 1 && s.maxY * f > y && s.minY * f < y + 1) {
                here.add(s);
            }
        }
        if (here.isEmpty()) {
            return null;
        }
        int[] tile = null;
        if (z == maxZoom) {
            tile = new int[TILE * TILE];
            for (Sheet s : here) {
                draw(s, z, x, y, tile);
            }
            done.accept(++n[0]);
        } else {
            for (int k = 0; k < 4; k++) {
                int[] child = build(here, z + 1, x * 2 + k % 2, y * 2 + k / 2, maxZoom, out, n, done);
                if (child != null) {
                    tile = tile == null ? new int[TILE * TILE] : tile;
                    half(child, tile, k % 2 * TILE / 2, k / 2 * TILE / 2);
                }
            }
        }
        if (tile == null) {
            return null;
        }
        byte[] b = encode(tile);
        if (b == null) {
            return null;
        }
        out.add(z, x, y, b);
        return tile;
    }

    private static final double[] QUARTER = {0.25, 0.25, 0.25, 0.25};

    private static void half(int[] from, int[] to, int ox, int oy) {
        int[] p = new int[4];
        for (int y = 0; y < TILE / 2; y++) {
            for (int x = 0; x < TILE / 2; x++) {
                int a = y * 2 * TILE + x * 2;
                p[0] = from[a];
                p[1] = from[a + 1];
                p[2] = from[a + TILE];
                p[3] = from[a + TILE + 1];
                to[(oy + y) * TILE + ox + x] = p[0] == p[1] && p[1] == p[2] && p[2] == p[3] ? p[0] : weigh(p, QUARTER);
            }
        }
    }

    /** JPEG for a full tile, PNG where part of it is empty, nothing for an empty one. */
    private static byte[] encode(int[] argb) throws IOException {
        int all = 255;
        int any = 0;
        for (int c : argb) {
            all &= c >>> 24;
            any |= c >>> 24;
        }
        if (any == 0) {
            return null;
        }
        boolean full = all == 255;
        BufferedImage i = new BufferedImage(TILE, TILE, full ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        i.setRGB(0, 0, TILE, TILE, argb, 0, TILE);
        ByteArrayOutputStream o = new ByteArrayOutputStream(32_768);
        ImageWriter w = ImageIO.getImageWritersByFormatName(full ? "jpeg" : "png").next();
        try (MemoryCacheImageOutputStream m = new MemoryCacheImageOutputStream(o)) {
            ImageWriteParam p = w.getDefaultWriteParam();
            if (full) {
                p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                p.setCompressionQuality(0.88f);
            }
            w.setOutput(m);
            w.write(null, new IIOImage(i, null, null), p);
        } finally {
            w.dispose();
        }
        return o.toByteArray();
    }

    /** A small picture of the whole sheet, for the page that asks for its corners. */
    static byte[] thumbnail(Path file, String path, int most) throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReadersBySuffix(extension(path));
        if (!readers.hasNext()) {
            throw new MapFileException("صيغة الصورة غير مدعومة.");
        }
        ImageReader r = readers.next();
        try (ImageInputStream in = new javax.imageio.stream.FileImageInputStream(file.toFile())) {
            r.setInput(in, false, true);
            int step = Math.max(1, Math.max(r.getWidth(0), r.getHeight(0)) / most);
            ImageReadParam p = r.getDefaultReadParam();
            p.setSourceSubsampling(step, step, 0, 0);
            BufferedImage i = r.read(0, p);
            BufferedImage rgb = new BufferedImage(i.getWidth(), i.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.drawImage(i, 0, 0, java.awt.Color.WHITE, null);
            g.dispose();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            ImageIO.write(rgb, "jpeg", o);
            return o.toByteArray();
        } finally {
            r.dispose();
        }
    }

    @Override
    public void close() {
        open.values().forEach(Open::close);
        open.clear();
        blocks.clear();
    }
}
