package ae.mover.maplibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** ADR-155: the map files are read and written without a database (coordinates in degrees only). */
class MapFilesTest {

    @TempDir
    Path dir;

    static Path fixture(String name) throws Exception {
        return Path.of(MapFilesTest.class.getResource("/maplib/" + name).toURI());
    }

    private List<MapConverter.Product> convert(MapConverter.Options o, Object... nameAndBytes) throws Exception {
        List<MapConverter.Source> s = new ArrayList<>();
        for (int i = 0; i < nameAndBytes.length; i += 2) {
            Path f = dir.resolve("s" + i);
            if (nameAndBytes[i + 1] instanceof Path p) {
                f = p;
            } else {
                Files.write(f, nameAndBytes[i + 1] instanceof String t ? t.getBytes(StandardCharsets.UTF_8) : (byte[]) nameAndBytes[i + 1]);
            }
            s.add(new MapConverter.Source((String) nameAndBytes[i], f));
        }
        Files.createDirectories(dir.resolve("work"));
        Files.createDirectories(dir.resolve("out"));
        return new MapConverter(new MapProjector(null), dir.resolve("work"), dir.resolve("out"), o, 1L << 30, (t, p) -> {
        }).convert("خريطة", s);
    }

    private static final MapConverter.Options NONE = new MapConverter.Options(null, null, 0);

    static byte[] zip(Object... nameAndBytes) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            for (int i = 0; i < nameAndBytes.length; i += 2) {
                z.putNextEntry(new ZipEntry((String) nameAndBytes[i]));
                z.write(nameAndBytes[i + 1] instanceof String t ? t.getBytes(StandardCharsets.UTF_8) : (byte[]) nameAndBytes[i + 1]);
            }
        }
        return o.toByteArray();
    }

    private JsonNode geojson(MapConverter.Product p) throws Exception {
        return new ObjectMapper().readTree(dir.resolve("out").resolve(p.parts().get(0).file()).toFile());
    }

    @Test
    void aTileArchiveIsWrittenAndReadBackWithLeavesAndRuns() throws Exception {
        Path f = dir.resolve("a.pmtiles");
        // the published examples of the specification
        assertThat(Pmtiles.id(0, 0, 0)).isZero();
        assertThat(Pmtiles.id(1, 0, 0)).isEqualTo(1);
        assertThat(Pmtiles.id(1, 0, 1)).isEqualTo(2);
        assertThat(Pmtiles.id(1, 1, 1)).isEqualTo(3);
        assertThat(Pmtiles.id(1, 1, 0)).isEqualTo(4);
        assertThat(Pmtiles.id(2, 0, 0)).isEqualTo(5);
        assertThat(Pmtiles.id(12, 3423, 1763)).isEqualTo(19_078_479);
        try (Pmtiles.Writer w = new Pmtiles.Writer(dir.resolve("t"))) {
            for (int x = 255; x >= 0; x--) {
                for (int y = 0; y < 256; y++) {
                    w.add(8, x, y, x < 128 ? new byte[] {1, 2, 3} : ("t" + x + "/" + y).getBytes(StandardCharsets.UTF_8));
                }
            }
            w.finish(f, Pmtiles.PNG, Pmtiles.NONE, new double[] {-180, -85, 180, 85}, "{}".getBytes(StandardCharsets.UTF_8));
        }
        try (Pmtiles.Reader r = new Pmtiles.Reader(f)) {
            assertThat(r.header.leafLength()).isPositive();
            assertThat(r.check()).isEqualTo(65_536);
            assertThat(r.tile(8, 3, 200)).containsExactly(1, 2, 3);
            assertThat(new String(r.tile(8, 200, 17), StandardCharsets.UTF_8)).isEqualTo("t200/17");
            assertThat(r.tile(7, 0, 0)).isNull();
        }
        byte[] cut = Arrays.copyOf(Files.readAllBytes(f), (int) Files.size(f) - 500);
        assertThatThrownBy(() -> convert(NONE, "cut.pmtiles", cut)).isInstanceOf(MapFileException.class).hasMessageContaining("غير مكتمل");
    }

    @Test
    void mbtilesOfBothLayoutsBecomePmtiles() throws Exception {
        MapConverter.Product p = convert(NONE, "تجربة.mbtiles", fixture("plain.mbtiles")).get(0);
        assertThat(p.name()).isEqualTo("خريطة تجريبية");
        assertThat(p.attribution()).isEqualTo("جهة تجريبية");
        assertThat(p.kind()).isEqualTo("TILES");
        try (Pmtiles.Reader r = new Pmtiles.Reader(dir.resolve("out").resolve(p.parts().get(0).file()))) {
            assertThat(r.check()).isEqualTo(1 + 4 + 16);
            assertThat(r.header.minZoom()).isEqualTo(5);
            // rows of MBTiles are counted from the south; a tile longer than a page is read whole
            assertThat(r.tile(7, 80, 52).length).isGreaterThan(1500);
            assertThat(r.tile(5, 20, 13)).isNotNull();
        }
        MapConverter.Product q = convert(NONE, "shared.mbtiles", fixture("shared.mbtiles")).get(0);
        assertThat(q.report()).containsEntry("tiles", 16L);
        assertThat(q.bounds()[0]).isEqualTo(45.0, org.assertj.core.data.Offset.offset(1e-6));
        byte[] whole = Files.readAllBytes(fixture("plain.mbtiles"));
        assertThatThrownBy(() -> convert(NONE, "x.mbtiles", Arrays.copyOf(whole, whole.length / 2))).isInstanceOf(MapFileException.class);
        assertThatThrownBy(() -> convert(NONE, "x.mbtiles", "not a database, only text that is long enough to be read as a header of one hundred bytes, or so it seems to me"))
                .isInstanceOf(MapFileException.class);
    }

    @Test
    void linesAndAreasAreReadAsPlainTextFromEveryFormat() throws Exception {
        String kml = """
                <kml xmlns="http://www.opengis.net/kml/2.2"><Document><Placemark><name>طريق</name><description><![CDATA[<script>alert(1)</script>وصف]]></description>
                <MultiGeometry><LineString><coordinates>54.1,24.1,0 54.2,24.2,0</coordinates></LineString><Polygon><outerBoundaryIs><LinearRing><coordinates>
                54,24 54.5,24 54.5,24.5 54,24 </coordinates></LinearRing></outerBoundaryIs></Polygon></MultiGeometry></Placemark></Document></kml>""";
        for (Object[] f : new Object[][] {{"a.kml", kml}, {"a.kmz", zip("doc.kml", kml)}, {"a.zip", zip("../../../evil/a.kml", kml, "readme.exe", "x")}}) {
            MapConverter.Product p = convert(NONE, f).get(0);
            assertThat(p.kind()).isEqualTo("FEATURES");
            assertThat(p.role()).isEqualTo("OVERLAY");
            JsonNode g = geojson(p);
            assertThat(g.path("features")).hasSize(2);
            assertThat(g.path("features").get(0).path("properties").path("_name").asText()).isEqualTo("طريق");
            assertThat(g.toString()).doesNotContain("<script").doesNotContain("<");
        }
        MapConverter.Product gpx = convert(NONE, "a.gpx", """
                <gpx><wpt lat="24.3" lon="54.3"><name>نقطة</name></wpt><trk><name>مسار</name><trkseg><trkpt lat="24" lon="54"/><trkpt lat="24.1" lon="54.1"><time>x</time></trkpt></trkseg></trk></gpx>""").get(0);
        assertThat(geojson(gpx).path("features").get(1).path("properties").path("_name").asText()).isEqualTo("مسار");
        JsonNode j = geojson(convert(NONE, "a.geojson", """
                {"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"MultiPolygon","coordinates":[[[[54,24],[55,24],[55,25],[54,24]],[[54.5,24.2],[54.6,24.2],[54.6,24.3],[54.5,24.2]]]]},
                "properties":{"name":"مساحة","n":5,"deep":{"a":[1]}}},{"type":"Feature","properties":null,"geometry":{"type":"Point","coordinates":[54,24,3]}}]}""").get(0));
        assertThat(j.path("features").get(0).path("geometry").path("coordinates").get(0)).hasSize(2);
        assertThat(j.path("features").get(0).path("properties").has("deep")).isFalse();
        assertThatThrownBy(() -> convert(NONE, "m.geojson", "{\"type\":\"Point\",\"coordinates\":[300000,2700000]}")).isInstanceOfSatisfying(MapFileException.class, e -> assertThat(e.needs).isEqualTo("SRS"));
        assertThatThrownBy(() -> convert(NONE, "m.geojson", "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":")).isInstanceOf(MapFileException.class).hasMessageContaining("غير مكتمل");
        String bomb = "<!DOCTYPE k [<!ENTITY a SYSTEM \"file:///etc/passwd\">]><kml><Placemark><name>&a;</name><Point><coordinates>54,24</coordinates></Point></Placemark></kml>";
        assertThatThrownBy(() -> convert(NONE, "x.kml", bomb)).isInstanceOf(MapFileException.class);
    }

    @Test
    void aFolderOfTilesAndAPictureByItsCornersBecomeMaps() throws Exception {
        byte[] tiff = TestTiff.make(200, 100, 0, 0, 0, 0, 8);
        double[][] corners = {{25, 54}, {25, 54.2}, {24.9, 54.2}, {24.9, 54}};
        assertThatThrownBy(() -> convert(NONE, "sheet.tif", tiff)).isInstanceOfSatisfying(MapFileException.class, e -> assertThat(e.needs).isEqualTo("CORNERS"));
        MapConverter.Product p = convert(new MapConverter.Options(null, corners, 0), "sheet.tif", tiff).get(0);
        assertThat(p.bounds()[0]).isEqualTo(54, org.assertj.core.data.Offset.offset(1e-6));
        int z = p.parts().get(0).maxZoom();
        try (Pmtiles.Reader r = new Pmtiles.Reader(dir.resolve("out").resolve(p.parts().get(0).file()))) {
            assertThat(red(r, z, 54.04, 24.95)).isTrue();
            assertThat(red(r, z, 54.16, 24.95)).isFalse();
            assertThat(r.header.minZoom()).isEqualTo(5);
        }
        double[][] turned = {corners[1], corners[0], corners[2], corners[3]};
        assertThatThrownBy(() -> convert(new MapConverter.Options(null, turned, 0), "sheet.tif", tiff)).isInstanceOf(MapFileException.class).hasMessageContaining("ترتيب الزوايا");
        assertThatThrownBy(() -> convert(NONE, "heights.tif", TestTiff.make(40, 40, 0, 0, 0, 0, 16))).isInstanceOf(MapFileException.class).hasMessageContaining("ارتفاعات");

        Object[] tiles = new Object[64];
        for (int i = 0; i < 32; i++) {
            tiles[i * 2] = "map/6/" + (40 + i % 8) + "/" + (24 + i / 8) + ".png";
            tiles[i * 2 + 1] = png(i);
        }
        MapConverter.Product t = convert(NONE, "tiles.zip", zip(tiles)).get(0);
        assertThat(t.report()).containsEntry("tiles", 32L);
        assertThat(t.name()).isEqualTo("tiles");
    }

    @Test
    void theScaleIsReadFromTheNameOfTheSheetOrItsFolder() {
        assertThat(MapConverter.scale("maps/50k/NF39-12.tif")).isEqualTo(50);
        assertThat(MapConverter.scale("maps/1-100,000/a.tif")).isEqualTo(100);
        assertThat(MapConverter.scale("250000/a.tif")).isEqualTo(250);
        assertThat(MapConverter.scale("maps/sheet 4k.tif")).isNull();
        assertThat(MapConverter.scale("maps/sheet-1204.tif")).isNull();
    }

    static byte[] png(int seed) throws Exception {
        java.awt.image.BufferedImage i = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        i.setRGB(seed, seed, 0xffffff);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(i, "png", o);
        return o.toByteArray();
    }

    /** Whether the map is red at a place: the tile there is read and its pixel looked at. */
    static boolean red(Pmtiles.Reader r, int z, double lng, double lat) throws Exception {
        int c = colour(r, z, lng, lat);
        return (c >> 16 & 255) > 150 && (c & 255) < 100;
    }

    static int colour(Pmtiles.Reader r, int z, double lng, double lat) throws Exception {
        double x = MapProjector.mx(lng) * (1L << z);
        double y = MapProjector.my(lat) * (1L << z);
        byte[] t = r.tile(z, (long) x, (long) y);
        if (t == null) {
            return 0;
        }
        return javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(t)).getRGB((int) (x % 1 * 256), (int) (y % 1 * 256));
    }
}
