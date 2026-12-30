package ae.mover.maplibrary;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Turns what was uploaded into what the map draws: PMTiles for pictures and vector tiles, GeoJSON for points, lines and areas. It looks
 * at everything first, converts what it can and says in the report what it left out and why. No program of the file is ever run.
 */
final class MapConverter {

    /** A file on the disk with the name the person knows it by. */
    record Source(String path, Path file) {
        String ext() {
            return MapConverter.ext(path);
        }
    }

    record Part(String file, String type, int minZoom, int maxZoom, double showFrom, double[] bounds, Integer scale, List<String> layers, boolean streets, long bytes) {
    }

    record Product(String name, String kind, String role, List<Part> parts, double[] bounds, String attribution, Map<String, Object> report) {
    }

    /** {@code srs}: the coordinate system the person chose; {@code corners}: latitude and longitude of the four corners; {@code margin}: the printed margin left out, 0…0.25. */
    record Options(String srs, double[][] corners, double margin) {
    }

    interface Progress {
        /** Throws when the person deleted the map meanwhile. */
        void say(String text, int percent);
    }

    private static final Pattern TILE = Pattern.compile("(?:^|/)(\\d{1,2})/(\\d{1,8})/(\\d{1,8})\\.(png|jpe?g|webp|pbf|mvt)$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> PICTURES = Set.of("tif", "tiff", "png", "jpg", "jpeg");
    private static final Set<String> SHAPES = Set.of("geojson", "json", "kml", "kmz", "gpx", "shp");
    private static final Set<String> BESIDE = Set.of("dbf", "prj", "cpg", "tfw", "tifw", "jgw", "jpgw", "pgw", "pngw", "wld");
    private static final Set<String> READY = Set.of("pmtiles", "mbtiles", "gpkg");
    private static final Set<String> STREET_LAYERS = Set.of("roads", "water", "places");
    private static final int MAX_PRODUCTS = 20;
    private static final int MAX_TILE = 8 * 1024 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final MapProjector projector;
    private final Path work;
    private final Path out;
    private final Options options;
    private final long mostUnpacked;
    private final Progress progress;
    private final List<String> notes = new ArrayList<>();
    private final List<Product> products = new ArrayList<>();
    private int extracted;

    MapConverter(MapProjector projector, Path work, Path out, Options options, long mostUnpacked, Progress progress) {
        this.projector = projector;
        this.work = work;
        this.out = out;
        this.options = options;
        this.mostUnpacked = mostUnpacked;
        this.progress = progress;
    }

    static String ext(String path) {
        String n = RasterTiler.name(path);
        int dot = n.lastIndexOf('.');
        return dot < 0 ? "" : n.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String base(String path) {
        int dot = path.lastIndexOf('.');
        return (dot > path.lastIndexOf('/') ? path.substring(0, dot) : path).toLowerCase(Locale.ROOT);
    }

    private static String title(String path) {
        String n = RasterTiler.name(path);
        int dot = n.lastIndexOf('.');
        String t = (dot > 0 ? n.substring(0, dot) : n).replace('_', ' ').strip();
        return t.isEmpty() ? "خريطة" : t.length() > 120 ? t.substring(0, 120) : t;
    }

    /** Whether a file is of any use here: for the upload page, so that a folder's other files are not sent at all. */
    static boolean useful(String path) {
        String e = ext(path);
        return PICTURES.contains(e) || SHAPES.contains(e) || BESIDE.contains(e) || READY.contains(e) || ArchiveFiles.is(path) || TILE.matcher(path).find()
                || RasterTiler.name(path).equalsIgnoreCase("tilemapresource.xml");
    }

    // ---- the whole ------------------------------------------------------------------------------------------------------

    List<Product> convert(String name, List<Source> uploaded) throws IOException {
        progress.say("فحص الملفات", 1);
        List<Source> files = new ArrayList<>();
        List<Source> loose = new ArrayList<>();
        for (Source s : uploaded) {
            if (ArchiveFiles.is(s.path)) {
                unpack(s, files);
            } else if (TILE.matcher(s.path).find() && !hasPlace(s, uploaded)) {
                loose.add(s);
            } else {
                files.add(s);
            }
        }
        if (!loose.isEmpty()) {
            boolean south = uploaded.stream().anyMatch(u -> RasterTiler.name(u.path).equalsIgnoreCase("tilemapresource.xml"));
            tiles(name, loose.size(), south, v -> {
                for (Source s : loose) {
                    v.accept(s.path, Files.readAllBytes(s.file));
                }
            });
        }
        List<Source> pictures = new ArrayList<>();
        for (Source s : files) {
            String e = s.ext();
            if (products.size() >= MAX_PRODUCTS) {
                notes.add("أُخذت أول " + MAX_PRODUCTS + " خريطة. ارفع الباقي وحده.");
                break;
            }
            switch (e) {
                case "pmtiles", "mbtiles", "gpkg" -> {
                    try {
                        if (e.equals("pmtiles")) {
                            pmtiles(s);
                        } else if (e.equals("mbtiles")) {
                            mbtiles(s);
                        } else {
                            geopackage(s);
                        }
                    } catch (MapFileException x) {
                        leave(s, x, files);
                    }
                }
                case "tif", "tiff", "png", "jpg", "jpeg" -> pictures.add(s);
                case "geojson", "json", "kml", "kmz", "gpx", "shp" -> shapes(s, files);
                default -> {
                    if (!BESIDE.contains(e) && !e.equals("xml")) {
                        notes.add("«" + RasterTiler.name(s.path) + "»: نوع غير مدعوم، تُرك.");
                    }
                }
            }
        }
        if (!pictures.isEmpty()) {
            pictures(name, pictures, files);
        }
        if (products.isEmpty()) {
            throw new MapFileException(notes.isEmpty() ? "لا توجد خريطة في الملفات المرفوعة. المدعوم: PMTiles وMBTiles وGeoTIFF وGeoJSON وKML وKMZ وGPX وShapefile وGeoPackage، وصورة مع ملف إحداثياتها، ومجلد مربّعات مضغوط."
                    : String.join(" ", notes.subList(0, Math.min(3, notes.size()))));
        }
        products.get(0).report.put("notes", List.copyOf(notes));
        return products;
    }

    private static boolean hasPlace(Source s, List<Source> all) {
        return beside(s, all, "pgw", "pngw", "jgw", "jpgw", "wld") != null;
    }

    private static Source beside(Source s, List<Source> all, String... ext) {
        String b = base(s.path);
        for (Source o : all) {
            if (Arrays.asList(ext).contains(o.ext()) && base(o.path).equals(b)) {
                return o;
            }
        }
        return null;
    }

    private void unpack(Source archive, List<Source> into) throws IOException {
        long[] seen = new long[2];
        boolean[] south = {false};
        ArchiveFiles.walk(archive.path, archive.file, mostUnpacked, (path, in) -> {
            seen[TILE.matcher(path).find() ? 0 : 1]++;
            south[0] |= RasterTiler.name(path).equalsIgnoreCase("tilemapresource.xml");
        });
        boolean cut = seen[0] > 20 || seen[0] > 0 && seen[0] >= seen[1];
        if (cut) {
            tiles(title(archive.path.replaceAll("(?i)\\.tar\\.gz$", "")), seen[0], south[0], v -> ArchiveFiles.walk(archive.path, archive.file, mostUnpacked, (path, in) -> {
                if (TILE.matcher(path).find()) {
                    byte[] b = in.readNBytes(MAX_TILE);
                    v.accept(path, b);
                }
            }));
            return;
        }
        ArchiveFiles.walk(archive.path, archive.file, mostUnpacked, (path, in) -> {
            String e = ext(path);
            if (path.contains("__MACOSX/") || !(PICTURES.contains(e) || SHAPES.contains(e) || BESIDE.contains(e) || READY.contains(e))) {
                if (ArchiveFiles.is(path)) {
                    notes.add("«" + RasterTiler.name(path) + "» ملف مضغوط داخل ملف مضغوط: تُرك. فكّه ثم ارفعه.");
                }
                return;
            }
            if (extracted > 20_000) {
                throw new MapFileException("في الملف المضغوط أكثر من 20 ألف ملف. قسّمه.");
            }
            Path f = work.resolve("x" + extracted++);
            Files.copy(in, f);
            into.add(new Source(title(archive.path) + "/" + path, f));
            if (extracted % 50 == 0) {
                progress.say("فك الضغط: " + extracted + " ملفاً", 2);
            }
        });
    }

    private static Map<String, Object> report() {
        return new LinkedHashMap<>();
    }

    private String file(String ext) {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16) + "." + ext;
    }

    private Pmtiles.Writer writer() throws IOException {
        return new Pmtiles.Writer(work.resolve("t" + UUID.randomUUID()));
    }

    /** A source's own credit line, as plain text. */
    private static String credit(String s) {
        String t = s == null ? "" : s.replaceAll("<[^>]*>", " ").replaceAll("&copy;", "©").replaceAll("[<>\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
        return t.isEmpty() ? null : t.length() > 300 ? t.substring(0, 300) : t;
    }

    // ---- ready tiles ----------------------------------------------------------------------------------------------------

    private void pmtiles(Source s) throws IOException {
        progress.say("فحص «" + RasterTiler.name(s.path) + "»", 10);
        String file = file("pmtiles");
        Path to = out.resolve(file);
        long tiles;
        try (Pmtiles.Reader r = new Pmtiles.Reader(s.file)) {
            tiles = r.check();
            Pmtiles.Header h = r.header;
            if (h.tileType() == Pmtiles.AVIF) {
                throw new MapFileException("مربّعات الملف بصيغة AVIF ولا تعرضها كل المتصفحات. المدعوم PNG وJPEG وWebP.");
            }
            if (h.tileType() < Pmtiles.MVT || h.tileType() > Pmtiles.WEBP || h.tileCompression() > Pmtiles.GZIP) {
                throw new MapFileException("نوع مربّعات ملف PMTiles غير مدعوم.");
            }
            try {
                Files.createLink(to, s.file);
            } catch (IOException | UnsupportedOperationException e) {
                Files.copy(s.file, to);
            }
            JsonNode meta = json(r.metadata());
            add(title(s.path), file, h, meta, tiles);
        }
    }

    private static JsonNode json(String s) {
        try {
            JsonNode n = MAPPER.readTree(s == null || s.isBlank() ? "{}" : s);
            return n.isObject() ? n : MAPPER.createObjectNode();
        } catch (JsonProcessingException e) {
            return MAPPER.createObjectNode();
        }
    }

    private void add(String name, String file, Pmtiles.Header h, JsonNode meta, long tiles) throws IOException {
        double[] bounds = {h.west(), h.south(), h.east(), h.north()};
        boolean vector = h.tileType() == Pmtiles.MVT;
        List<String> layers = new ArrayList<>();
        meta.path("vector_layers").forEach(l -> {
            if (layers.size() < 60 && !l.path("id").asText().isBlank()) {
                layers.add(l.path("id").asText());
            }
        });
        if (vector && layers.isEmpty()) {
            throw new MapFileException("ملف المربّعات المتجهة لا يذكر أسماء طبقاته، فلا يمكن رسمه.");
        }
        Map<String, Object> r = report();
        r.put("format", switch (h.tileType()) {
            case Pmtiles.MVT -> "مربّعات متجهة";
            case Pmtiles.PNG -> "صور PNG";
            case Pmtiles.JPEG -> "صور JPEG";
            default -> "صور WebP";
        });
        r.put("tiles", tiles);
        r.put("minZoom", h.minZoom());
        r.put("maxZoom", h.maxZoom());
        if (vector) {
            r.put("layers", layers);
        }
        Part p = new Part(file, vector ? "VECTOR" : "TILES", h.minZoom(), h.maxZoom(), 0, bounds, null, layers, vector && layers.containsAll(STREET_LAYERS), Files.size(out.resolve(file)));
        products.add(new Product(name, vector ? "VECTOR" : "TILES", "BASE", List.of(p), bounds, credit(meta.path("attribution").asText()), r));
    }

    private static int type(byte[] b) {
        if (b.length > 12) {
            if ((b[0] & 255) == 0x89 && b[1] == 'P') {
                return Pmtiles.PNG;
            }
            if ((b[0] & 255) == 0xff && (b[1] & 255) == 0xd8) {
                return Pmtiles.JPEG;
            }
            if (b[0] == 'R' && b[1] == 'I' && b[8] == 'W') {
                return Pmtiles.WEBP;
            }
        }
        return Pmtiles.MVT;
    }

    private static boolean packed(byte[] b) {
        return b.length > 2 && (b[0] & 255) == 0x1f && (b[1] & 255) == 0x8b;
    }

    /** Writes the collected tiles and adds the map. {@code box}: declared bounds or null. */
    private void finish(String name, Pmtiles.Writer w, byte[] sample, double[] box, JsonNode meta) throws IOException {
        if (sample == null) {
            throw new MapFileException("لا توجد مربّعات خريطة في الملف.");
        }
        String file = file("pmtiles");
        w.finish(out.resolve(file), type(sample), packed(sample) ? Pmtiles.GZIP : Pmtiles.NONE, box, meta.toString().getBytes(StandardCharsets.UTF_8));
        try (Pmtiles.Reader r = new Pmtiles.Reader(out.resolve(file))) {
            add(name, file, r.header, meta, r.check());
        }
    }

    /** Follows the tiles of the finest zoom, for a file that does not say where it lies. */
    private static final class Extent {
        private final long[][] byZoom = new long[25][];

        void add(int z, long x, long y) {
            if (z > 24) {
                return;
            }
            long[] b = byZoom[z];
            if (b == null) {
                byZoom[z] = new long[] {x, y, x, y};
            } else {
                b[0] = Math.min(b[0], x);
                b[1] = Math.min(b[1], y);
                b[2] = Math.max(b[2], x);
                b[3] = Math.max(b[3], y);
            }
        }

        double[] bounds() {
            for (int z = 24; z >= 0; z--) {
                long[] b = byZoom[z];
                if (b != null) {
                    double f = 1L << z;
                    return new double[] {MapProjector.lng(b[0] / f), MapProjector.lat((b[3] + 1) / f), MapProjector.lng((b[2] + 1) / f), MapProjector.lat(b[1] / f)};
                }
            }
            return new double[] {-180, -85, 180, 85};
        }
    }

    private interface Tiles {
        void each(Taker taker) throws IOException;
    }

    private interface Taker {
        void accept(String path, byte[] tile) throws IOException;
    }

    /** A folder of tiles named zoom/column/row. */
    private void tiles(String name, long total, boolean south, Tiles source) throws IOException {
        byte[][] sample = new byte[1][];
        Extent extent = new Extent();
        long[] n = {0};
        try (Pmtiles.Writer w = writer()) {
            source.each((path, b) -> {
                Matcher m = TILE.matcher(path);
                if (!m.find() || b.length == 0 || b.length >= MAX_TILE) {
                    return;
                }
                int z = Integer.parseInt(m.group(1));
                long x = Long.parseLong(m.group(2));
                long y = Long.parseLong(m.group(3));
                if (z > 24 || x >= 1L << z || y >= 1L << z) {
                    return;
                }
                y = south ? (1L << z) - 1 - y : y;
                if (sample[0] == null) {
                    sample[0] = b;
                }
                extent.add(z, x, y);
                w.add(z, x, y, b);
                if (++n[0] % 2000 == 0) {
                    progress.say("جمع المربّعات: " + n[0] + " من " + total, (int) Math.min(95, 5 + n[0] * 90 / total));
                }
            });
            if (sample[0] != null && type(sample[0]) == Pmtiles.MVT) {
                throw new MapFileException("مجلد المربّعات المتجهة لا يذكر أسماء طبقاته. ارفعه بصيغة PMTiles أو MBTiles.");
            }
            finish(name, w, sample[0], extent.bounds(), MAPPER.createObjectNode());
        }
    }

    private void mbtiles(Source s) throws IOException {
        String label = RasterTiler.name(s.path);
        progress.say("قراءة «" + label + "»", 5);
        try (Sqlite db = new Sqlite(s.file); Pmtiles.Writer w = writer()) {
            Map<String, String> meta = new HashMap<>();
            if (db.hasTable("metadata")) {
                db.scan("metadata", v -> {
                    if (v.length >= 2 && v[0] != null && v[1] != null) {
                        meta.put(String.valueOf(v[0]).toLowerCase(Locale.ROOT), String.valueOf(v[1]));
                    }
                });
            }
            byte[][] sample = new byte[1][];
            Extent extent = new Extent();
            long[] n = {0};
            if (db.hasTable("tiles")) {
                int[] c = columns(db, "tiles", "zoom_level", "tile_column", "tile_row", "tile_data");
                db.scan("tiles", v -> {
                    if (v[c[3]] instanceof byte[] b && b.length > 0) {
                        sample[0] = sample[0] == null ? b : sample[0];
                        tile(w, extent, v[c[0]], v[c[1]], v[c[2]], w.store(b));
                        say(label, ++n[0]);
                    }
                });
            } else if (db.hasTable("map") && db.hasTable("images")) {
                Map<Object, long[]> stored = new HashMap<>();
                int[] i = columns(db, "images", "tile_id", "tile_data");
                db.scan("images", v -> {
                    if (v[i[1]] instanceof byte[] b && b.length > 0) {
                        sample[0] = sample[0] == null ? b : sample[0];
                        stored.put(v[i[0]], w.store(b));
                        say(label, ++n[0]);
                    }
                });
                int[] c = columns(db, "map", "zoom_level", "tile_column", "tile_row", "tile_id");
                db.scan("map", v -> {
                    long[] at = stored.get(v[c[3]]);
                    if (at != null) {
                        tile(w, extent, v[c[0]], v[c[1]], v[c[2]], at);
                    }
                });
            } else {
                throw new MapFileException("«" + label + "» ليس ملف MBTiles: لا توجد فيه مربّعات خريطة.");
            }
            com.fasterxml.jackson.databind.node.ObjectNode m = MAPPER.createObjectNode();
            JsonNode layers = json(meta.get("json")).path("vector_layers");
            if (layers.isArray()) {
                m.set("vector_layers", layers);
            }
            if (meta.get("attribution") != null) {
                m.put("attribution", meta.get("attribution"));
            }
            double[] box = extent.bounds();
            double[] said = box(meta.get("bounds"));
            // the file's own bounds are finer than whole tiles, when they are plausible
            if (said != null && said[0] >= box[0] - 0.01 && said[1] >= box[1] - 0.01 && said[2] <= box[2] + 0.01 && said[3] <= box[3] + 0.01) {
                box = said;
            }
            finish(meta.getOrDefault("name", "").isBlank() ? title(s.path) : title(meta.get("name").replace('/', ' ') + ".x"), w, sample[0], box, m);
        } catch (ClassCastException | ArrayIndexOutOfBoundsException e) {
            throw new MapFileException("«" + label + "» تالف.");
        }
    }

    private void say(String label, long n) {
        if (n % 5000 == 0) {
            progress.say("قراءة «" + label + "»: " + n + " مربّعاً", 50);
        }
    }

    private static void tile(Pmtiles.Writer w, Extent extent, Object z, Object x, Object row, long[] at) {
        int zoom = (int) (long) (Long) z;
        if (zoom < 0 || zoom > 24) {
            return;
        }
        long y = (1L << zoom) - 1 - (Long) row;
        extent.add(zoom, (Long) x, y);
        w.add(zoom, (Long) x, y, at);
    }

    private static int[] columns(Sqlite db, String table, String... names) {
        int[] out = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            out[i] = db.tables.get(table).column(names[i]);
            if (out[i] < 0) {
                throw new MapFileException("ينقص الملف العمود «" + names[i] + "».");
            }
        }
        return out;
    }

    private static double[] box(String s) {
        try {
            double[] b = Arrays.stream(String.valueOf(s).split(",")).mapToDouble(v -> Double.parseDouble(v.strip())).toArray();
            return b.length == 4 && b[0] < b[2] && b[1] < b[3] && Math.abs(b[0]) <= 180 && Math.abs(b[2]) <= 180 && Math.abs(b[1]) <= 90 && Math.abs(b[3]) <= 90 ? b : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---- points, lines and areas ----------------------------------------------------------------------------------------

    private void shapes(Source s, List<Source> all) throws IOException {
        progress.say("قراءة «" + RasterTiler.name(s.path) + "»", 20);
        String e = s.ext();
        if (e.equals("json")) {
            try (InputStream in = Files.newInputStream(s.file)) {
                if (!new String(in.readNBytes(1 << 20), StandardCharsets.ISO_8859_1).contains("oordinates")) {
                    return;
                }
            }
        }
        VectorFiles v = new VectorFiles();
        try {
            switch (e) {
                case "geojson", "json" -> v.geojson(s.file);
                case "kml" -> {
                    try (InputStream in = Files.newInputStream(s.file)) {
                        v.kml(in);
                    }
                }
                case "gpx" -> {
                    try (InputStream in = Files.newInputStream(s.file)) {
                        v.gpx(in);
                    }
                }
                case "kmz" -> ArchiveFiles.walk("x.zip", s.file, 500L << 20, (path, in) -> {
                    if (ext(path).equals("kml")) {
                        v.kml(new java.io.ByteArrayInputStream(in.readAllBytes()));
                    }
                });
                default -> v.shapefile(s.file, file(s, all, "dbf"), file(s, all, "prj"), file(s, all, "cpg"));
            }
            features(title(s.path), v);
        } catch (MapFileException x) {
            leave(s, x, all);
        }
    }

    private static Path file(Source s, List<Source> all, String ext) {
        Source o = beside(s, all, ext);
        return o == null ? null : o.file;
    }

    /** One bad file among several is said in the report; a file alone is the whole answer. */
    private void leave(Source s, MapFileException x, List<Source> all) {
        long others = all.stream().filter(o -> o != s && !BESIDE.contains(o.ext())).count();
        if (others == 0) {
            throw x;
        }
        notes.add("«" + RasterTiler.name(s.path) + "» تُرك: " + x.getMessage());
    }

    private void features(String name, VectorFiles v) throws IOException {
        String file = file("geojson");
        double[] box = v.write(out.resolve(file), options.srs, projector);
        Map<String, Object> r = report();
        r.put("format", "نقاط وخطوط ومساحات");
        r.put("features", v.count());
        notes.addAll(v.notes);
        products.add(new Product(name, "FEATURES", "OVERLAY", List.of(new Part(file, "FEATURES", 0, 24, 0, box, null, List.of(), false, Files.size(out.resolve(file)))), box, null, r));
    }

    private void geopackage(Source s) throws IOException {
        String label = RasterTiler.name(s.path);
        progress.say("قراءة «" + label + "»", 10);
        try (Sqlite db = new Sqlite(s.file)) {
            if (!db.hasTable("gpkg_contents")) {
                throw new MapFileException("«" + label + "» ليس ملف GeoPackage.");
            }
            Map<String, String> layers = VectorFiles.layers(db);
            if (layers.isEmpty()) {
                throw new MapFileException("لا توجد في «" + label + "» نقاط أو خطوط أو مساحات. إن كان فيه صور خريطة فاحفظها بصيغة MBTiles أو GeoTIFF.");
            }
            for (Map.Entry<String, String> l : layers.entrySet()) {
                VectorFiles v = new VectorFiles();
                try {
                    v.geopackage(db, l.getKey());
                    if (v.count() > 0 && products.size() < MAX_PRODUCTS) {
                        features(title(l.getValue().replace('/', ' ') + ".x"), v);
                    }
                } catch (MapFileException x) {
                    if (layers.size() == 1) {
                        throw x;
                    }
                    notes.add("الطبقة «" + l.getValue() + "» تُركت: " + x.getMessage());
                }
            }
        } catch (ArrayIndexOutOfBoundsException | NullPointerException e) {
            throw new MapFileException("«" + label + "» ناقص أو تالف.");
        }
    }

    // ---- pictures -------------------------------------------------------------------------------------------------------

    private static final Pattern THOUSANDS = Pattern.compile("(?<![\\d.])(\\d{2,4})\\s?[kK](?![a-zA-Z0-9])");
    private static final Pattern RATIO = Pattern.compile("(?<!\\d)1\\s?[:_-]\\s?(\\d{1,3})[,._ ]?000(?!\\d)");
    private static final Pattern PLAIN = Pattern.compile("(?<!\\d)(10|20|25|50|100|200|250|500|1000)[,.]?000(?!\\d)");

    /** The scale written in the name of the file or of a folder above it (50 for 1:50,000), or null. */
    static Integer scale(String path) {
        String[] names = path.split("/");
        for (int i = names.length - 1; i >= 0; i--) {
            for (Pattern p : List.of(THOUSANDS, RATIO, PLAIN)) {
                Matcher m = p.matcher(names[i]);
                if (m.find()) {
                    int s = Integer.parseInt(m.group(1));
                    if (s >= 5 && s <= 5000) {
                        return s;
                    }
                }
            }
        }
        return null;
    }

    /** The usual scale of a sheet that covers this much ground from south to north. */
    private static int usualScale(double km) {
        return km < 9 ? 10 : km < 20 ? 25 : km < 40 ? 50 : km < 80 ? 100 : km < 200 ? 250 : km < 400 ? 500 : 1000;
    }

    private void pictures(String name, List<Source> pictures, List<Source> all) throws IOException {
        List<Map<String, Object>> rows = new ArrayList<>();
        TreeMap<Integer, List<RasterTiler.Sheet>> groups = new TreeMap<>(java.util.Comparator.reverseOrder());
        MapFileException last = null;
        int placed = 0;
        try (RasterTiler tiler = new RasterTiler(RasterTiler.defaultBudget())) {
            int n = 0;
            for (Source s : pictures) {
                progress.say(pictures.size() == 1 ? "فحص الصورة" : "فحص اللوحات: " + ++n + " من " + pictures.size(), 3);
                Map<String, Object> row = report();
                row.put("name", RasterTiler.name(s.path));
                try {
                    TiffTags t = s.ext().startsWith("tif") ? TiffTags.read(s.file) : null;
                    RasterTiler.Sheet sheet = tiler.sheet(s.path, s.file, t);
                    row.put("size", sheet.width + "×" + sheet.height);
                    row.put("srs", place(sheet, s, t, all, pictures.size() == 1));
                    row.put("metres", Math.round(sheet.metresPerPixel() * 100) / 100.0);
                    Integer scale = scale(s.path);
                    boolean guess = scale == null && pictures.size() > 1;
                    if (guess) {
                        scale = usualScale(sheet.groundHeightKm());
                    }
                    if (scale != null) {
                        row.put("scale", scale);
                        row.put("guessed", guess);
                    }
                    groups.computeIfAbsent(scale == null ? 0 : scale, k -> new ArrayList<>()).add(sheet);
                    placed++;
                } catch (MapFileException e) {
                    row.put("problem", e.getMessage());
                    last = e;
                }
                rows.add(row);
            }
            if (placed == 0) {
                if (!products.isEmpty()) {
                    notes.add("تُركت " + pictures.size() + " صورة: " + last.getMessage());
                    return;
                }
                throw pictures.size() > 1 && "CORNERS".equals(last.needs)
                        ? new MapFileException("الصور بلا إحداثيات. ارفع كل صورة وحدها لتحدد زواياها، أو أضف ملف الإحداثيات بجانب كل صورة.") : last;
            }
            List<Part> parts = new ArrayList<>();
            double[] box = {180, 90, -180, -90};
            long tiles = 0;
            long total = 0;
            Map<Integer, Integer> zooms = new HashMap<>();
            for (Map.Entry<Integer, List<RasterTiler.Sheet>> g : groups.entrySet()) {
                int[] z = g.getValue().stream().mapToInt(s -> s.zoom).sorted().toArray();
                zooms.put(g.getKey(), z[(int) (z.length * 0.75)]);
                total += RasterTiler.estimate(g.getValue(), zooms.get(g.getKey()));
            }
            if (total > 3_000_000) {
                throw new MapFileException("الصور أدق من أن تُحوَّل دفعة واحدة (أكثر من 3 ملايين مربّع). ارفعها على دفعات أصغر.");
            }
            long before = 0;
            for (Map.Entry<Integer, List<RasterTiler.Sheet>> g : groups.entrySet()) {
                int max = zooms.get(g.getKey());
                int min = Math.min(5, max);
                String file = file("pmtiles");
                double[] b = {180, 90, -180, -90};
                for (RasterTiler.Sheet s : g.getValue()) {
                    grow(b, s.bounds());
                }
                grow(box, b);
                try (Pmtiles.Writer w = writer()) {
                    long base = before;
                    long all1 = total;
                    long[] at = {0};
                    tiler.pyramid(g.getValue(), min, max, w, done -> {
                        at[0] = done;
                        if (done % 100 == 1) {
                            progress.say("تحويل الصور إلى خريطة" + (g.getKey() > 0 ? " (1:" + g.getKey() + ",000)" : ""), (int) Math.min(98, 5 + (base + done) * 93 / all1));
                        }
                    });
                    before += RasterTiler.estimate(g.getValue(), max);
                    tiles += w.count();
                    w.finish(out.resolve(file), Pmtiles.PNG, Pmtiles.NONE, b, "{}".getBytes(StandardCharsets.UTF_8));
                }
                // a finer scale appears where it can be read; the coarser one stays below it
                parts.add(new Part(file, "TILES", min, max, parts.isEmpty() ? 0 : Math.max(0, max - 4), b, g.getKey() == 0 ? null : g.getKey(), List.of(), false, Files.size(out.resolve(file))));
            }
            Map<String, Object> r = report();
            r.put("format", pictures.size() == 1 ? "صورة خريطة" : "لوحات خريطة");
            r.put("tiles", tiles);
            r.put("minZoom", parts.stream().mapToInt(Part::minZoom).min().orElse(0));
            r.put("maxZoom", parts.stream().mapToInt(Part::maxZoom).max().orElse(0));
            r.put("placed", placed);
            r.put("sheets", rows.size() > 2000 ? rows.subList(0, 2000) : rows);
            products.add(new Product(pictures.size() == 1 ? title(pictures.get(0).path) : name, "TILES", "BASE", parts, box, null, r));
        }
    }

    private static void grow(double[] a, double[] b) {
        a[0] = Math.min(a[0], b[0]);
        a[1] = Math.min(a[1], b[1]);
        a[2] = Math.max(a[2], b[2]);
        a[3] = Math.max(a[3], b[3]);
    }

    /** Finds where a picture lies: in the file, in the files beside it, or as the person said. Returns the name of the coordinate system. */
    private String place(RasterTiler.Sheet sheet, Source s, TiffTags tiff, List<Source> all, boolean alone) throws IOException {
        if (alone && options.corners != null) {
            RasterTiler.place(sheet, options.corners, options.margin);
            return "أربع زوايا";
        }
        double[] a = tiff == null ? null : tiff.affine();
        String srs = tiff == null ? null : tiff.srs();
        if (a == null) {
            String[] ext = tiff != null ? new String[] {"tfw", "tifw", "wld"} : s.ext().equals("png") ? new String[] {"pgw", "pngw", "wld"} : new String[] {"jgw", "jpgw", "wld"};
            Source w = beside(s, all, ext);
            if (w == null) {
                throw new MapFileException("الصورة بلا إحداثيات: لا في داخلها ولا في ملف بجانبها. حدّد زواياها الأربع.", "CORNERS");
            }
            double[] v;
            try {
                v = Arrays.stream(Files.readString(w.file, StandardCharsets.ISO_8859_1).strip().split("\\s+")).mapToDouble(x -> Double.parseDouble(x.replace(',', '.'))).toArray();
            } catch (NumberFormatException e) {
                v = new double[0];
            }
            if (v.length < 6) {
                throw new MapFileException("ملف الإحداثيات «" + RasterTiler.name(w.path) + "» غير صحيح.", "CORNERS");
            }
            a = new double[] {v[0], v[2], v[4] - (v[0] + v[2]) / 2, v[1], v[3], v[5] - (v[1] + v[3]) / 2};
        }
        if (srs == null) {
            Source prj = beside(s, all, "prj");
            srs = prj == null ? null : Files.readString(prj.file, StandardCharsets.ISO_8859_1).strip();
        }
        boolean own = srs != null;
        if (!own) {
            srs = options.srs;
        }
        if (srs == null && Math.abs(a[2]) <= 180 && Math.abs(a[5]) <= 90 && Math.abs(a[0]) < 0.1) {
            srs = MapProjector.WGS84;
        }
        if (srs == null) {
            throw new MapFileException("الصورة لا تذكر نظام إحداثياتها. اختر النظام.", "SRS");
        }
        try {
            RasterTiler.place(sheet, a, srs, options.margin, projector);
        } catch (MapFileException e) {
            if (!own || options.srs == null) {
                throw e;
            }
            srs = options.srs;
            RasterTiler.place(sheet, a, srs, options.margin, projector);
        }
        return MapProjector.label(srs);
    }
}
