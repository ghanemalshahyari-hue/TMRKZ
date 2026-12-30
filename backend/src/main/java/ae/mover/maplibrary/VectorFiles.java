package ae.mover.maplibrary;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;

/**
 * Points, lines and areas from GeoJSON, KML, GPX, Shapefile and GeoPackage, written as one plain GeoJSON in WGS84. Names and
 * attributes are kept as text only: no style, link, picture or script of the file goes further.
 */
final class VectorFiles {

    static final int MAX_POINTS = 3_000_000;
    static final int MAX_FEATURES = 200_000;
    static final long MAX_OUTPUT = 60L << 20;
    private static final int MAX_PROPERTIES = 30;
    private static final List<String> NAMES = List.of("name:ar", "name_ar", "الاسم", "اسم", "name", "title", "label", "namn", "naam");

    /** {@code parts}: for areas the rings of each polygon, for lines and points one list; each {first, end} counts points. */
    private record Shape(char type, List<List<int[]>> parts, Map<String, String> properties) {
    }

    private final List<Shape> shapes = new ArrayList<>();
    private double[] xy = new double[4096];
    private int points;
    String srs = MapProjector.WGS84;
    final List<String> notes = new ArrayList<>();

    // ---- collecting -----------------------------------------------------------------------------------------------------

    private void point(double x, double y) {
        if (points == MAX_POINTS) {
            throw new MapFileException("في الملف أكثر من 3 ملايين نقطة. قسّمه، أو احفظه بصيغة MBTiles أو PMTiles.");
        }
        if (points * 2 == xy.length) {
            xy = Arrays.copyOf(xy, xy.length * 2);
        }
        xy[points * 2] = x;
        xy[points++ * 2 + 1] = y;
    }

    private void add(char type, List<List<int[]>> parts, Map<String, String> properties) {
        int least = type == 'P' ? 1 : type == 'L' ? 2 : 4;
        List<List<int[]>> kept = new ArrayList<>();
        for (List<int[]> p : parts) {
            List<int[]> rings = new ArrayList<>();
            for (int[] r : p) {
                if (r[1] - r[0] >= least) {
                    rings.add(r);
                } else if (rings.isEmpty() && type == 'A') {
                    break;
                }
            }
            if (!rings.isEmpty()) {
                kept.add(rings);
            }
        }
        if (kept.isEmpty()) {
            return;
        }
        if (shapes.size() == MAX_FEATURES) {
            throw new MapFileException("في الملف أكثر من 200 ألف عنصر. قسّمه، أو احفظه بصيغة MBTiles أو PMTiles.");
        }
        shapes.add(new Shape(type, kept, properties));
    }

    private static void property(Map<String, String> into, String key, String value) {
        if (value == null || value.isBlank() || key == null || into.size() >= MAX_PROPERTIES) {
            return;
        }
        String v = value.replaceAll("<[^>]*>", " ").replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        if (!v.isEmpty()) {
            into.put(key.length() > 60 ? key.substring(0, 60) : key, v.length() > 200 ? v.substring(0, 200) : v);
        }
    }

    // ---- GeoJSON --------------------------------------------------------------------------------------------------------

    void geojson(Path file) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file)); JsonParser p = new JsonFactory().createParser(in)) {
            if (p.nextToken() != JsonToken.START_OBJECT) {
                throw new MapFileException("الملف ليس GeoJSON.");
            }
            object(p, new LinkedHashMap<>(), 0);
        } catch (JsonProcessingException e) {
            throw new MapFileException("ملف GeoJSON تالف أو غير مكتمل.");
        }
    }

    /** One object of any kind: the collection, a feature or a geometry. */
    private void object(JsonParser p, Map<String, String> inherited, int depth) throws IOException {
        if (depth > 12) {
            throw new MapFileException("ملف GeoJSON متداخل أكثر من المعقول.");
        }
        String type = null;
        List<Object> coordinates = null;
        int begin = shapes.size();
        while (p.nextToken() == JsonToken.FIELD_NAME) {
            String name = p.currentName();
            JsonToken t = p.nextToken();
            switch (name) {
                case "type" -> type = p.getValueAsString();
                case "crs" -> {
                    Matcher m = Pattern.compile("EPSG\\W+(?:[\\d.]*:)?(\\d{4,6})|CRS84").matcher(text(p));
                    if (m.find() && m.group(1) != null) {
                        srs = "EPSG:" + m.group(1);
                    }
                }
                case "properties" -> {
                    if (t == JsonToken.START_OBJECT) {
                        while (p.nextToken() == JsonToken.FIELD_NAME) {
                            String key = p.currentName();
                            if (p.nextToken().isScalarValue()) {
                                property(inherited, key, p.getValueAsString());
                            } else {
                                p.skipChildren();
                            }
                        }
                    }
                }
                case "coordinates" -> coordinates = t == JsonToken.START_ARRAY ? array(p, 0) : null;
                case "features", "geometries" -> {
                    if (t == JsonToken.START_ARRAY) {
                        while (p.nextToken() == JsonToken.START_OBJECT) {
                            object(p, name.equals("features") ? new LinkedHashMap<>() : inherited, depth + 1);
                        }
                    }
                }
                case "geometry" -> {
                    if (t == JsonToken.START_OBJECT) {
                        object(p, inherited, depth + 1);
                    }
                }
                default -> p.skipChildren();
            }
        }
        if (p.currentToken() != JsonToken.END_OBJECT) {
            throw new MapFileException("ملف GeoJSON تالف أو غير مكتمل.");
        }
        if ("Topology".equals(type)) {
            throw new MapFileException("الملف TopoJSON وليس GeoJSON. احفظه بصيغة GeoJSON.");
        }
        if (coordinates != null && type != null && begin == shapes.size()) {
            geometry(type, coordinates, inherited);
        }
    }

    private static String text(JsonParser p) throws IOException {
        StringBuilder s = new StringBuilder();
        int depth = 0;
        do {
            JsonToken t = p.currentToken();
            depth += t.isStructStart() ? 1 : t.isStructEnd() ? -1 : 0;
            if (t.isScalarValue()) {
                s.append(' ').append(p.getValueAsString());
            }
        } while (depth > 0 && p.nextToken() != null);
        return s.toString();
    }

    /** Nested coordinate lists; a position becomes the index of its point. */
    private List<Object> array(JsonParser p, int depth) throws IOException {
        if (depth > 5) {
            throw new MapFileException("إحداثيات ملف GeoJSON غير صحيحة.");
        }
        List<Object> out = new ArrayList<>();
        double[] position = new double[2];
        int n = 0;
        for (JsonToken t = p.nextToken(); t != JsonToken.END_ARRAY; t = p.nextToken()) {
            if (t == null) {
                throw new MapFileException("ملف GeoJSON غير مكتمل.");
            }
            if (t == JsonToken.START_ARRAY) {
                List<Object> inner = array(p, depth + 1);
                if (inner.size() == 1 && inner.get(0) instanceof Integer i) {
                    out.add(new int[] {i});
                } else {
                    out.add(inner);
                }
            } else if (t.isNumeric() && n < 2) {
                position[n++] = p.getDoubleValue();
            }
        }
        if (n == 2) {
            point(position[0], position[1]);
            return List.of((Object) (points - 1));
        }
        return out;
    }

    private void geometry(String type, List<Object> c, Map<String, String> properties) {
        switch (type) {
            case "Point" -> {
                if (c.size() == 1 && c.get(0) instanceof Integer i) {
                    add('P', List.of(List.of(new int[] {i, i + 1})), properties);
                }
            }
            case "MultiPoint" -> add('P', List.of(singles(c)), properties);
            case "LineString" -> add('L', List.of(range(c)), properties);
            case "MultiLineString" -> add('L', List.of(ranges(c)), properties);
            case "Polygon" -> add('A', List.of(ranges(c)), properties);
            case "MultiPolygon" -> {
                List<List<int[]>> all = new ArrayList<>();
                for (Object o : c) {
                    if (o instanceof List<?> l) {
                        all.add(ranges(l));
                    }
                }
                add('A', all, properties);
            }
            default -> {
                // an unknown kind of geometry is left out
            }
        }
    }

    private static List<int[]> singles(List<?> c) {
        List<int[]> out = new ArrayList<>();
        for (Object o : c) {
            if (o instanceof int[] i) {
                out.add(new int[] {i[0], i[0] + 1});
            }
        }
        return out;
    }

    private static List<int[]> range(List<?> c) {
        if (c.isEmpty() || !(c.get(0) instanceof int[] a) || !(c.get(c.size() - 1) instanceof int[] b)) {
            return List.of();
        }
        return List.of(new int[] {a[0], b[0] + 1});
    }

    private static List<int[]> ranges(List<?> c) {
        List<int[]> out = new ArrayList<>();
        for (Object o : c) {
            if (o instanceof List<?> l) {
                out.addAll(range(l));
            }
        }
        return out;
    }

    // ---- KML and GPX ----------------------------------------------------------------------------------------------------

    private static XMLStreamReader xml(InputStream in) throws XMLStreamException {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f.createXMLStreamReader(in);
    }

    void kml(InputStream in) {
        try {
            XMLStreamReader r = xml(in);
            boolean overlay = false;
            while (r.hasNext()) {
                if (r.next() == XMLStreamConstants.START_ELEMENT) {
                    overlay |= r.getLocalName().equals("GroundOverlay");
                    if (r.getLocalName().equals("Placemark")) {
                        placemark(r);
                    }
                }
            }
            if (overlay) {
                notes.add("في ملف KML صور لم تُضف: أُضيفت النقاط والخطوط والمساحات فقط.");
            }
        } catch (XMLStreamException e) {
            throw new MapFileException("ملف KML تالف أو غير مكتمل.");
        }
    }

    private void placemark(XMLStreamReader r) throws XMLStreamException {
        Map<String, String> properties = new LinkedHashMap<>();
        List<List<int[]>> areas = new ArrayList<>();
        List<int[]> lines = new ArrayList<>();
        List<int[]> dots = new ArrayList<>();
        List<int[]> rings = null;
        String kind = "";
        String data = null;
        int trackFrom = -1;
        for (int depth = 1; depth > 0;) {
            int e = r.next();
            if (e == XMLStreamConstants.END_ELEMENT) {
                depth--;
                String n = r.getLocalName();
                if (n.equals("Polygon") && rings != null) {
                    areas.add(rings);
                    rings = null;
                } else if (n.equals("Track") && trackFrom >= 0) {
                    lines.add(new int[] {trackFrom, points});
                    trackFrom = -1;
                }
                continue;
            }
            if (e != XMLStreamConstants.START_ELEMENT) {
                continue;
            }
            String n = r.getLocalName();
            switch (n) {
                case "name", "description" -> property(properties, n, r.getElementText());
                case "SimpleData" -> property(properties, r.getAttributeValue(null, "name"), r.getElementText());
                case "value" -> property(properties, data, r.getElementText());
                case "coord" -> {
                    String[] p = r.getElementText().strip().split("\\s+");
                    if (trackFrom >= 0 && p.length >= 2) {
                        point(number(p[0]), number(p[1]));
                    }
                }
                case "coordinates" -> {
                    int from = points;
                    for (String t : r.getElementText().strip().split("\\s+")) {
                        String[] p = t.split(",");
                        if (p.length >= 2) {
                            point(number(p[0]), number(p[1]));
                        }
                    }
                    int[] range = {from, points};
                    if (kind.equals("Point")) {
                        dots.add(new int[] {from, Math.min(points, from + 1)});
                    } else if (rings != null) {
                        rings.add(range);
                    } else {
                        lines.add(range);
                    }
                }
                default -> {
                    depth++;
                    switch (n) {
                        case "Point", "LineString" -> kind = n;
                        case "LinearRing" -> kind = n;
                        case "Polygon" -> rings = new ArrayList<>();
                        case "Track" -> trackFrom = points;
                        case "Data" -> data = r.getAttributeValue(null, "name");
                        default -> {
                            // styles, links and views are not read
                        }
                    }
                }
            }
        }
        add('A', areas, properties);
        add('L', List.of(lines), properties);
        add('P', List.of(dots), properties);
    }

    private static double number(String s) {
        try {
            return Double.parseDouble(s.strip());
        } catch (NumberFormatException e) {
            throw new MapFileException("في الملف إحداثيات غير صحيحة.");
        }
    }

    void gpx(InputStream in) {
        try {
            XMLStreamReader r = xml(in);
            Map<String, String> properties = new LinkedHashMap<>();
            Map<String, String> track = properties;
            List<int[]> lines = new ArrayList<>();
            int from = points;
            boolean waypoint = false;
            while (r.hasNext()) {
                int e = r.next();
                if (e == XMLStreamConstants.START_ELEMENT) {
                    switch (r.getLocalName()) {
                        case "wpt" -> {
                            waypoint = true;
                            properties = new LinkedHashMap<>();
                            point(number(String.valueOf(r.getAttributeValue(null, "lon"))), number(String.valueOf(r.getAttributeValue(null, "lat"))));
                        }
                        case "trk", "rte" -> {
                            track = new LinkedHashMap<>();
                            properties = track;
                            lines = new ArrayList<>();
                            from = points;
                        }
                        case "trkseg" -> from = points;
                        case "trkpt", "rtept" -> {
                            properties = new LinkedHashMap<>();
                            point(number(String.valueOf(r.getAttributeValue(null, "lon"))), number(String.valueOf(r.getAttributeValue(null, "lat"))));
                        }
                        case "name", "desc" -> property(properties, r.getLocalName(), r.getElementText());
                        default -> {
                            // times, heights and extensions are not read
                        }
                    }
                } else if (e == XMLStreamConstants.END_ELEMENT) {
                    switch (r.getLocalName()) {
                        case "wpt" -> {
                            if (waypoint) {
                                add('P', List.of(List.of(new int[] {points - 1, points})), properties);
                            }
                            waypoint = false;
                        }
                        case "trkpt", "rtept" -> properties = track;
                        case "trkseg" -> {
                            lines.add(new int[] {from, points});
                            from = points;
                        }
                        case "rte" -> add('L', List.of(List.of(new int[] {from, points})), track);
                        case "trk" -> add('L', List.of(lines), track);
                        default -> {
                            // nothing ends here
                        }
                    }
                }
            }
        } catch (XMLStreamException e) {
            throw new MapFileException("ملف GPX تالف أو غير مكتمل.");
        }
    }

    // ---- Shapefile ------------------------------------------------------------------------------------------------------

    void shapefile(Path shp, Path dbf, Path prj, Path cpg) throws IOException {
        if (prj != null) {
            srs = Files.readString(prj, StandardCharsets.ISO_8859_1).strip();
        } else {
            srs = null;
        }
        List<Map<String, String>> rows = dbf == null ? List.of() : dbf(dbf, cpg);
        try (FileChannel in = FileChannel.open(shp, StandardOpenOption.READ)) {
            ByteBuffer h = read(in, 0, 100);
            if (h.getInt(0) != 9994) {
                throw new MapFileException("الملف ليس Shapefile صحيحاً.");
            }
            long at = 100;
            for (int n = 0; at + 8 <= in.size(); n++) {
                int length = read(in, at, 8).getInt(4) * 2;
                if (length < 4 || length > 256 << 20) {
                    throw new MapFileException("ملف Shapefile تالف.");
                }
                ByteBuffer b = read(in, at + 8, length).order(ByteOrder.LITTLE_ENDIAN);
                at += 8 + length;
                Map<String, String> p = n < rows.size() ? rows.get(n) : new LinkedHashMap<>();
                record(b, p);
            }
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException e) {
            throw new MapFileException("ملف Shapefile تالف أو غير مكتمل.");
        }
    }

    private static ByteBuffer read(FileChannel in, long at, int length) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(length);
        while (b.hasRemaining()) {
            if (in.read(b, at + b.position()) < 0) {
                throw new MapFileException("ملف Shapefile غير مكتمل.");
            }
        }
        return b.flip();
    }

    private void record(ByteBuffer b, Map<String, String> properties) {
        int type = b.getInt() % 10;
        if (type == 1) {
            point(b.getDouble(), b.getDouble());
            add('P', List.of(List.of(new int[] {points - 1, points})), properties);
        } else if (type == 8) {
            b.position(b.position() + 32);
            int n = b.getInt();
            List<int[]> dots = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                point(b.getDouble(), b.getDouble());
                dots.add(new int[] {points - 1, points});
            }
            add('P', List.of(dots), properties);
        } else if (type == 3 || type == 5) {
            b.position(b.position() + 32);
            int parts = b.getInt();
            int n = b.getInt();
            if (parts < 0 || n < 0 || parts > n) {
                throw new MapFileException("ملف Shapefile تالف.");
            }
            int[] starts = new int[parts + 1];
            for (int i = 0; i < parts; i++) {
                starts[i] = b.getInt();
            }
            starts[parts] = n;
            int from = points;
            for (int i = 0; i < n; i++) {
                point(b.getDouble(), b.getDouble());
            }
            List<int[]> rings = new ArrayList<>();
            for (int i = 0; i < parts; i++) {
                if (starts[i] < 0 || starts[i] > starts[i + 1]) {
                    throw new MapFileException("ملف Shapefile تالف.");
                }
                rings.add(new int[] {from + starts[i], from + starts[i + 1]});
            }
            if (type == 3) {
                add('L', List.of(rings), properties);
            } else {
                add('A', polygons(rings), properties);
            }
        }
    }

    /** A Shapefile lists outer rings (clockwise) and holes in one row: each hole goes to the outer ring around it. */
    private List<List<int[]>> polygons(List<int[]> rings) {
        List<List<int[]>> out = new ArrayList<>();
        List<int[]> holes = new ArrayList<>();
        for (int[] r : rings) {
            if (area(r) <= 0) {
                out.add(new ArrayList<>(List.of(r)));
            } else {
                holes.add(r);
            }
        }
        for (int[] h : holes) {
            out.stream().filter(o -> inside(o.get(0), h[0])).findFirst().ifPresentOrElse(o -> o.add(h), () -> out.add(new ArrayList<>(List.of(h))));
        }
        return out;
    }

    private double area(int[] r) {
        double a = 0;
        for (int i = r[0], j = r[1] - 1; i < r[1]; j = i++) {
            a += (xy[j * 2] - xy[r[0] * 2]) * (xy[i * 2 + 1] - xy[r[0] * 2 + 1]) - (xy[i * 2] - xy[r[0] * 2]) * (xy[j * 2 + 1] - xy[r[0] * 2 + 1]);
        }
        return a;
    }

    private boolean inside(int[] r, int p) {
        boolean in = false;
        double x = xy[p * 2];
        double y = xy[p * 2 + 1];
        for (int i = r[0], j = r[1] - 1; i < r[1]; j = i++) {
            double yi = xy[i * 2 + 1];
            double yj = xy[j * 2 + 1];
            if (yi > y != yj > y && x < (xy[j * 2] - xy[i * 2]) * (y - yi) / (yj - yi) + xy[i * 2]) {
                in = !in;
            }
        }
        return in;
    }

    private static List<Map<String, String>> dbf(Path file, Path cpg) throws IOException {
        byte[] b = Files.readAllBytes(file);
        List<Map<String, String>> out = new ArrayList<>();
        if (b.length < 32) {
            return out;
        }
        ByteBuffer h = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int n = Math.min(h.getInt(4), MAX_FEATURES);
        int header = h.getShort(8) & 0xffff;
        int size = h.getShort(10) & 0xffff;
        Charset named = null;
        if (cpg != null) {
            try {
                String c = Files.readString(cpg, StandardCharsets.ISO_8859_1).strip();
                named = Charset.forName(c.matches("\\d{4}") ? "windows-" + c : c);
            } catch (IllegalArgumentException e) {
                named = null;
            }
        }
        List<int[]> fields = new ArrayList<>();
        List<String> names = new ArrayList<>();
        int at = 1;
        for (int i = 32; i + 32 <= Math.min(header, b.length) && b[i] != 13; i += 32) {
            int end = i;
            while (end < i + 11 && b[end] != 0) {
                end++;
            }
            names.add(decode(b, i, end - i, named));
            fields.add(new int[] {at, b[i + 16] & 255});
            at += b[i + 16] & 255;
        }
        for (int r = 0; r < n && header + (long) (r + 1) * size <= b.length; r++) {
            Map<String, String> p = new LinkedHashMap<>();
            for (int f = 0; f < fields.size(); f++) {
                int from = header + r * size + fields.get(f)[0];
                if (from + fields.get(f)[1] <= b.length) {
                    property(p, names.get(f), decode(b, from, fields.get(f)[1], named));
                }
            }
            out.add(p);
        }
        return out;
    }

    /** The encoding the file names; otherwise UTF-8 when it is valid UTF-8, and Arabic Windows when it is not. */
    private static String decode(byte[] b, int at, int length, Charset named) {
        if (named != null) {
            return new String(b, at, length, named).strip();
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b, at, length)).toString().strip();
        } catch (CharacterCodingException e) {
            return new String(b, at, length, Charset.forName("windows-1256")).strip();
        }
    }

    // ---- GeoPackage -----------------------------------------------------------------------------------------------------

    /** The layers with points, lines and areas in a GeoPackage: table name to its title. */
    static Map<String, String> layers(Sqlite db) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        Sqlite.Table t = db.tables.get("gpkg_contents");
        int name = t.column("table_name");
        int type = t.column("data_type");
        int title = t.column("identifier");
        db.scan("gpkg_contents", v -> {
            if (type >= 0 && type < v.length && "features".equals(v[type])) {
                out.put(String.valueOf(v[name]), title >= 0 && title < v.length && v[title] instanceof String s && !s.isBlank() ? s : String.valueOf(v[name]));
            }
        });
        return out;
    }

    void geopackage(Sqlite db, String layer) throws IOException {
        Object[] geometry = new Object[2];
        Sqlite.Table g = db.tables.get("gpkg_geometry_columns");
        db.scan("gpkg_geometry_columns", v -> {
            if (layer.equalsIgnoreCase(String.valueOf(v[g.column("table_name")]))) {
                geometry[0] = v[g.column("column_name")];
                geometry[1] = v[g.column("srs_id")];
            }
        });
        if (geometry[0] == null) {
            throw new MapFileException("ملف GeoPackage ناقص.");
        }
        Sqlite.Table s = db.tables.get("gpkg_spatial_ref_sys");
        srs = null;
        db.scan("gpkg_spatial_ref_sys", v -> {
            if (geometry[1].equals(v[s.column("srs_id")])) {
                boolean epsg = "EPSG".equalsIgnoreCase(String.valueOf(v[s.column("organization")]));
                srs = epsg ? "EPSG:" + v[s.column("organization_coordsys_id")] : String.valueOf(v[s.column("definition")]);
            }
        });
        Sqlite.Table t = db.tables.get(layer.toLowerCase(Locale.ROOT));
        if (t == null) {
            throw new MapFileException("ملف GeoPackage ناقص.");
        }
        int at = t.column(String.valueOf(geometry[0]).toLowerCase(Locale.ROOT));
        db.scan(layer.toLowerCase(Locale.ROOT), v -> {
            if (at < 0 || at >= v.length || !(v[at] instanceof byte[] b) || b.length < 8 || b[0] != 'G' || b[1] != 'P') {
                return;
            }
            Map<String, String> p = new LinkedHashMap<>();
            for (int i = 0; i < v.length && i < t.columns().size(); i++) {
                if (v[i] != null && !(v[i] instanceof byte[])) {
                    property(p, t.columns().get(i), String.valueOf(v[i]));
                }
            }
            int envelope = new int[] {0, 32, 48, 48, 64, 0, 0, 0}[b[3] >> 1 & 7];
            try {
                ByteBuffer w = ByteBuffer.wrap(b);
                w.position(8 + envelope);
                wkb(w, p, 0);
            } catch (java.nio.BufferUnderflowException | IllegalArgumentException e) {
                throw new MapFileException("ملف GeoPackage تالف.");
            }
        });
    }

    private void wkb(ByteBuffer b, Map<String, String> properties, int depth) {
        b.order(b.get() == 0 ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
        int code = b.getInt();
        int type = (code & 0xffff) % 1000;
        int dimensions = 2 + switch ((code & 0xffff) / 1000) {
            case 1, 2 -> 1;
            case 3 -> 2;
            default -> 0;
        };
        switch (type) {
            case 1 -> {
                double x = b.getDouble();
                double y = b.getDouble();
                b.position(b.position() + (dimensions - 2) * 8);
                if (Double.isFinite(x) && Double.isFinite(y)) {
                    point(x, y);
                    add('P', List.of(List.of(new int[] {points - 1, points})), properties);
                }
            }
            case 2 -> add('L', List.of(List.of(line(b, dimensions))), properties);
            case 3 -> {
                List<int[]> rings = new ArrayList<>();
                for (int n = b.getInt(); n > 0; n--) {
                    rings.add(line(b, dimensions));
                }
                add('A', List.of(rings), properties);
            }
            case 4, 5, 6, 7 -> {
                if (depth > 8) {
                    throw new MapFileException("ملف GeoPackage تالف.");
                }
                for (int n = b.getInt(); n > 0; n--) {
                    wkb(b, properties, depth + 1);
                }
            }
            default -> throw new MapFileException("في ملف GeoPackage منحنيات غير مدعومة. احفظه بصيغة GeoJSON.");
        }
    }

    private int[] line(ByteBuffer b, int dimensions) {
        int from = points;
        for (int n = b.getInt(); n > 0; n--) {
            point(b.getDouble(), b.getDouble());
            b.position(b.position() + (dimensions - 2) * 8);
        }
        return new int[] {from, points};
    }

    // ---- writing --------------------------------------------------------------------------------------------------------

    int count() {
        return shapes.size();
    }

    /** Turns everything to WGS84 and writes it. Returns the bounds: west, south, east, north. */
    double[] write(Path out, String chosen, MapProjector projector) throws IOException {
        if (shapes.isEmpty()) {
            throw new MapFileException("لا توجد نقاط ولا خطوط ولا مساحات في الملف.");
        }
        xy = Arrays.copyOf(xy, points * 2);
        String from = chosen != null ? chosen : srs;
        boolean degrees = true;
        for (int i = 0; i < xy.length && degrees; i += 2) {
            degrees = Math.abs(xy[i]) <= 180 && Math.abs(xy[i + 1]) <= 90;
        }
        if (from == null) {
            if (!degrees) {
                throw new MapFileException("الملف لا يذكر نظام إحداثياته (ينقصه ملف ‎.prj). اختر النظام.", "SRS");
            }
            from = MapProjector.WGS84;
            notes.add("الملف لا يذكر نظام إحداثياته. قُرئت الأرقام درجات WGS84.");
        } else if (from.equals(MapProjector.WGS84) && !degrees) {
            throw new MapFileException("إحداثيات الملف ليست درجات. اختر نظام الإحداثيات الصحيح.", "SRS");
        }
        projector.transform(from, MapProjector.WGS84, xy);
        double[] box = {180, 90, -180, -90};
        long[] written = {0};
        try (OutputStream file = new BufferedOutputStream(Files.newOutputStream(out)); OutputStream counted = new java.io.FilterOutputStream(file) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                written[0] += len;
                if (written[0] > MAX_OUTPUT) {
                    throw new MapFileException("الملف أكبر من أن يُعرض دفعة واحدة على الخريطة. قسّمه، أو احفظه بصيغة MBTiles أو PMTiles.");
                }
                out.write(b, off, len);
            }
        }; JsonGenerator g = new JsonFactory().createGenerator(counted)) {
            g.writeStartObject();
            g.writeStringField("type", "FeatureCollection");
            g.writeArrayFieldStart("features");
            for (Shape s : shapes) {
                g.writeStartObject();
                g.writeStringField("type", "Feature");
                g.writeObjectFieldStart("properties");
                String name = s.properties.entrySet().stream().filter(e -> NAMES.contains(e.getKey().toLowerCase(Locale.ROOT)))
                        .min(java.util.Comparator.comparingInt(e -> NAMES.indexOf(e.getKey().toLowerCase(Locale.ROOT)))).map(Map.Entry::getValue).orElse(null);
                if (name != null) {
                    g.writeStringField("_name", name);
                }
                for (Map.Entry<String, String> e : s.properties.entrySet()) {
                    g.writeStringField(e.getKey(), e.getValue());
                }
                g.writeEndObject();
                g.writeObjectFieldStart("geometry");
                g.writeStringField("type", s.type == 'P' ? "MultiPoint" : s.type == 'L' ? "MultiLineString" : "MultiPolygon");
                g.writeArrayFieldStart("coordinates");
                for (List<int[]> part : s.parts) {
                    if (s.type == 'A') {
                        g.writeStartArray();
                    }
                    for (int[] r : part) {
                        if (s.type != 'P') {
                            g.writeStartArray();
                        }
                        for (int i = r[0]; i < r[1]; i++) {
                            double x = xy[i * 2];
                            double y = xy[i * 2 + 1];
                            box[0] = Math.min(box[0], x);
                            box[1] = Math.min(box[1], y);
                            box[2] = Math.max(box[2], x);
                            box[3] = Math.max(box[3], y);
                            g.writeStartArray();
                            g.writeNumber(Math.round(x * 1e7) / 1e7);
                            g.writeNumber(Math.round(y * 1e7) / 1e7);
                            g.writeEndArray();
                        }
                        if (s.type != 'P') {
                            g.writeEndArray();
                        }
                    }
                    if (s.type == 'A') {
                        g.writeEndArray();
                    }
                }
                g.writeEndArray();
                g.writeEndObject();
                g.writeEndObject();
            }
            g.writeEndArray();
            g.writeEndObject();
        }
        return box;
    }

    static VectorFiles ofKml(byte[] bytes) {
        VectorFiles v = new VectorFiles();
        v.kml(new ByteArrayInputStream(bytes));
        return v;
    }
}
