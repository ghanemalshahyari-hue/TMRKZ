package ae.mover.maplibrary;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.offset;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.IntegrationTest;

/** ADR-155: «إدارة الخرائط» over HTTP — uploading in parts, converting with real coordinates, publishing, and who sees what. */
class MapLibraryIT extends IntegrationTest {

    @Value("${mover.storage.root}")
    private String storage;

    @AfterEach
    void clean() {
        jdbc.sql("delete from map_library").update();
        jdbc.sql("delete from map_upload").update();
    }

    private static Res is(int status, Res r) {
        assertThat(r.status()).as(r.toString()).isEqualTo(status);
        return r;
    }

    private Res put(Api c, String path, byte[] body) {
        return c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path)).header("X-Requested-With", "mover")
                .header("Content-Type", "application/octet-stream").PUT(HttpRequest.BodyPublishers.ofByteArray(body)));
    }

    private Res range(Api c, String url, String range) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + url));
        if (range != null) {
            b.header("Range", range);
        }
        return c.send(b.GET());
    }

    private JsonNode send(Api c, String name, String replaces, Object... nameAndBytes) throws Exception {
        List<Map<String, Object>> files = new ArrayList<>();
        for (int i = 0; i < nameAndBytes.length; i += 2) {
            files.add(Map.of("path", nameAndBytes[i], "size", ((byte[]) nameAndBytes[i + 1]).length));
        }
        Map<String, Object> in = new java.util.LinkedHashMap<>(Map.of("name", name, "files", files, "signature", UUID.randomUUID().toString()));
        in.put("replaces", replaces);
        JsonNode u = is(200, c.post("/map/library/uploads", in)).body();
        for (int i = 0; i < nameAndBytes.length; i += 2) {
            assertThat(put(c, "/map/library/uploads/" + u.path("id").asText() + "/files/" + i / 2 + "?offset=0", (byte[]) nameAndBytes[i + 1]).status()).isEqualTo(200);
        }
        String id = is(200, c.post("/map/library/uploads/" + u.path("id").asText() + "/finish", Map.of())).body().path("id").asText();
        return done(c, id);
    }

    private JsonNode item(Api c, String id) throws Exception {
        for (JsonNode i : is(200, c.get("/map/library")).body().path("items")) {
            if (i.path("id").asText().equals(id)) {
                return i;
            }
        }
        return null;
    }

    private JsonNode done(Api c, String id) throws Exception {
        for (int i = 0; i < 300; i++) {
            JsonNode n = item(c, id);
            if (!n.path("state").asText().equals("WORKING")) {
                return n;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("the conversion did not end");
    }

    private Path file(JsonNode item, int part) {
        String url = item.path("parts").get(part).path("url").asText();
        return Path.of(storage).resolve("map-library/items").resolve(item.path("id").asText()).resolve(url.substring(url.lastIndexOf('/') + 1));
    }

    @Test
    void aSheetInUtmLandsWhereItLiesAndIsPublishedInTwoSteps() throws Exception {
        UUID org = org("MAP", null);
        person("mapadmin", "SYSTEM_ADMIN", org);
        person("mapuser", "REQUESTER", org);
        Api admin = login("mapadmin");
        Api user = login("mapuser");
        // 10 km × 5 km in UTM 40, its middle at 305000, 2697500
        JsonNode m = send(admin, "لوحة تجريبية", null, "sheet.tif", TestTiff.make(1000, 500, 300_000, 2_700_000, 10, 32_640, 8));
        assertThat(m.path("state").asText()).as(m.toString()).isEqualTo("READY");
        double[] p = jdbc.sql("select st_x(g) x, st_y(g) y from (select st_transform(st_setsrid(st_point(304000, 2698000), 32640), 4326) g) q")
                .query((rs, n) -> new double[] {rs.getDouble(1), rs.getDouble(2)}).single();
        double[] q = jdbc.sql("select st_x(g) x, st_y(g) y from (select st_transform(st_setsrid(st_point(305060, 2695100), 32640), 4326) g) q")
                .query((rs, n) -> new double[] {rs.getDouble(1), rs.getDouble(2)}).single();
        int z = m.path("report").path("maxZoom").asInt();
        try (Pmtiles.Reader r = new Pmtiles.Reader(file(m, 0))) {
            assertThat(MapFilesTest.red(r, z, p[0], p[1])).isTrue();
            // 60 metres past the middle is blue already: within a few pixels of 10 metres
            assertThat(MapFilesTest.colour(r, z, q[0], q[1]) & 255).isGreaterThan(150);
            assertThat(MapFilesTest.red(r, 8, p[0], p[1]) || MapFilesTest.colour(r, 8, p[0], p[1]) != 0).isTrue();
        }
        String id = m.path("id").asText();
        String url = m.path("parts").get(0).path("url").asText();
        assertThat(is(200, user.get("/map/library/published")).body()).isEmpty();
        assertThat(range(user, url, null).status()).isEqualTo(404);
        is(403, user.get("/map/library"));
        is(403, user.post("/map/library/" + id + "/publish", Map.of()));
        assertThat(range(admin, url, "bytes=0-6").raw()).isEqualTo("PMTiles".getBytes());

        is(200, admin.post("/map/library/" + id + "/publish", Map.of()));
        JsonNode seen = is(200, user.get("/map/library/published")).body();
        assertThat(seen).hasSize(1);
        Res part = range(user, url, "bytes=0-126");
        assertThat(part.status()).isEqualTo(206);
        assertThat(part.raw()).hasSize(127);
        assertThat(part.header("Content-Range")).startsWith("bytes 0-126/");
        assertThat(range(user, "/api/v1/map/library/" + id + "/files/../../x.pmtiles", null).status()).isIn(400, 404);
        // the uploaded originals go once the map is published
        assertThat(Files.exists(file(m, 0).resolveSibling("source"))).isFalse();

        is(200, admin.post("/map/library/" + id + "/default", Map.of("on", true)));
        // a new version takes the place, the settings and the default mark of the old one
        is(200, admin.post("/map/library/" + id + "/settings", Map.of("name", "لوحة تجريبية", "opacity", 0.8, "sort", 5)));
        JsonNode v2 = send(admin, "x", id, "sheet2.tif", TestTiff.make(400, 200, 300_000, 2_700_000, 25, 32_640, 8));
        assertThat(v2.path("version").asInt()).isEqualTo(2);
        assertThat(v2.path("name").asText()).isEqualTo("لوحة تجريبية");
        assertThat(user.get("/map/library/published").body().get(0).path("id").asText()).isEqualTo(id);
        is(200, admin.post("/map/library/" + v2.path("id").asText() + "/publish", Map.of()));
        JsonNode now = user.get("/map/library/published").body();
        assertThat(now).hasSize(1);
        assertThat(now.get(0).path("id").asText()).isEqualTo(v2.path("id").asText());
        assertThat(now.get(0).path("isDefault").asBoolean()).isTrue();
        assertThat(now.get(0).path("opacity").asDouble()).isEqualTo(0.8);
        assertThat(item(admin, id).path("state").asText()).isEqualTo("ARCHIVED");
        assertThat(admin.get("/map/library/" + id + "/history").body().toString()).contains("رفع خريطة", "نشر خريطة");
        assertThat(admin.post("/map/library/" + id + "/check", Map.of()).body().path("ok").asBoolean()).isTrue();
        Files.write(file(m, 0), new byte[10]);
        assertThat(admin.post("/map/library/" + id + "/check", Map.of()).body().path("ok").asBoolean()).isFalse();
        is(200, admin.delete("/map/library/" + id));
        assertThat(Files.exists(file(m, 0).getParent())).isFalse();
    }

    @Test
    void anUploadGoesOnAfterACutAndChecksWhoSendsIt() throws Exception {
        UUID org = org("MAP2", null);
        person("mapadmin", "SYSTEM_ADMIN", org);
        person("otheradmin", "SYSTEM_ADMIN", org);
        Api admin = login("mapadmin");
        byte[] all = "{\"type\":\"Point\",\"coordinates\":[54.5,24.5]}".getBytes();
        Map<String, Object> in = Map.of("name", "نقاط", "signature", "1", "files", List.of(Map.of("path", "a/../../b.geojson", "size", all.length)));
        String id = is(200, admin.post("/map/library/uploads", in)).body().path("id").asText();
        String files = "/map/library/uploads/" + id + "/files/0?offset=";
        put(admin, files + 0, java.util.Arrays.copyOf(all, 10));
        // the same part again, and one from a place that has not come yet: both change nothing
        assertThat(put(admin, files + 0, java.util.Arrays.copyOf(all, 10)).body().path("received").asInt()).isEqualTo(10);
        assertThat(put(admin, files + 20, new byte[3]).body().path("received").asInt()).isEqualTo(10);
        assertThat(put(admin, files + 10, new byte[9 << 20]).status()).isEqualTo(400);
        assertThat(put(login("otheradmin"), files + 10, new byte[3]).status()).isEqualTo(404);
        is(400, admin.post("/map/library/uploads/" + id + "/finish", Map.of()));
        // the same files chosen again: the same upload, from where it stopped
        JsonNode again = is(200, admin.post("/map/library/uploads", in)).body();
        assertThat(again.path("id").asText()).isEqualTo(id);
        assertThat(again.path("received").get(0).asInt()).isEqualTo(10);
        put(admin, files + 10, java.util.Arrays.copyOfRange(all, 10, all.length));
        JsonNode m = done(admin, is(200, admin.post("/map/library/uploads/" + id + "/finish", Map.of())).body().path("id").asText());
        assertThat(m.path("kind").asText()).isEqualTo("FEATURES");
        assertThat(m.path("role").asText()).isEqualTo("OVERLAY");
        is(400, admin.post("/map/library/" + m.path("id").asText() + "/settings", Map.of("role", "BASE")));
        is(400, admin.post("/map/library/uploads", Map.of("name", "x", "files", List.of(Map.of("path", "a.exe", "size", 5)))));
        is(400, admin.post("/map/library/uploads", Map.of("name", "x", "files", List.of(Map.of("path", "a.pmtiles", "size", 1L << 50)))));
    }

    @Test
    void aMapIsShownToTheChosenUnitsAndThoseBelowThem() throws Exception {
        UUID one = org("ONE", null);
        UUID below = org("BELOW", one);
        UUID two = org("TWO", null);
        person("mapadmin", "SYSTEM_ADMIN", two);
        person("inside", "REQUESTER", below);
        person("outside", "REQUESTER", two);
        Api admin = login("mapadmin");
        JsonNode m = send(admin, "نقاط", null, "places.gpkg", Files.readAllBytes(MapFilesTest.fixture("layers.gpkg")));
        assertThat(m.path("state").asText()).as(m.toString()).isEqualTo("READY");
        String id = m.path("id").asText();
        JsonNode g = JSON.readTree(file(m, 0).toFile());
        assertThat(g.path("features")).hasSize(3);
        assertThat(g.path("features").get(0).path("geometry").path("coordinates").get(0).get(0).asDouble()).isEqualTo(55.0277504, offset(1e-6));
        is(200, admin.post("/map/library/" + id + "/settings", Map.of("audience", List.of(one))));
        is(200, admin.post("/map/library/" + id + "/publish", Map.of()));
        String url = m.path("parts").get(0).path("url").asText();
        assertThat(login("inside").get("/map/library/published").body()).hasSize(1);
        assertThat(range(login("inside"), url, null).status()).isEqualTo(200);
        assertThat(login("outside").get("/map/library/published").body()).isEmpty();
        assertThat(range(login("outside"), url, null).status()).isEqualTo(404);
    }

    @Test
    void whatTheFileDoesNotSayIsAskedAndConvertedAgain() throws Exception {
        UUID org = org("MAP3", null);
        person("mapadmin", "SYSTEM_ADMIN", org);
        Api admin = login("mapadmin");
        // in the older local datum, without saying so
        JsonNode m = send(admin, "بلا نظام", null, "old.tif", TestTiff.make(200, 200, 300_000, 2_700_000, 50, 0, 8));
        assertThat(m.path("state").asText()).isEqualTo("NEEDS_PLACE");
        assertThat(m.path("needs").asText()).isEqualTo("SRS");
        String id = m.path("id").asText();
        is(400, admin.post("/map/library/" + id + "/convert", Map.of("srs", "EPSG:99999")));
        is(200, admin.post("/map/library/" + id + "/convert", Map.of("srs", "EPSG:27040")));
        JsonNode r = done(admin, id);
        assertThat(r.path("state").asText()).as(r.toString()).isEqualTo("READY");
        double west = jdbc.sql("select st_x(st_transform(st_setsrid(st_point(300000, 2700000), 27040), 4326))").query(Double.class).single();
        assertThat(r.path("bounds").get(0).asDouble()).isEqualTo(west, offset(0.002));

        // a folder of two scales and one bad sheet: two parts, the coarse one below, the bad one said
        JsonNode f = send(admin, "مجلد", null, "maps/250k/a.tif", TestTiff.make(300, 300, 250_000, 2_750_000, 200, 32_640, 8), "maps/50k/b.tif",
                TestTiff.make(300, 300, 270_000, 2_730_000, 20, 32_640, 8), "maps/50k/c.tif", new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});
        assertThat(f.path("state").asText()).as(f.toString()).isEqualTo("READY");
        assertThat(f.path("parts")).hasSize(2);
        assertThat(f.path("parts").get(0).path("scale").asInt()).isEqualTo(250);
        assertThat(f.path("parts").get(1).path("showFrom").asDouble()).isPositive();
        assertThat(f.path("report").path("sheets").get(2).path("problem").asText()).isNotBlank();

        // a Shapefile with a hole, Arabic Windows names and its own coordinate system, in one ZIP
        String wkt = jdbc.sql("select srtext from spatial_ref_sys where srid = 32640").query(String.class).single();
        JsonNode s = send(admin, "أشكال", null, "shapes.zip", MapFilesTest.zip("areas.shp", shp(), "areas.dbf", dbf("منطقة"), "areas.prj", wkt));
        assertThat(s.path("state").asText()).as(s.toString()).isEqualTo("READY");
        JsonNode g = JSON.readTree(file(s, 0).toFile()).path("features").get(0);
        assertThat(g.path("geometry").path("coordinates").get(0)).hasSize(2);
        assertThat(g.path("properties").path("_name").asText()).isEqualTo("منطقة");
    }

    private static byte[] shp() {
        double[][] p = {{300000, 2700000}, {300000, 2710000}, {310000, 2710000}, {310000, 2700000}, {300000, 2700000}, {302000, 2702000}, {304000, 2702000}, {304000, 2704000}, {302000, 2702000}};
        int content = 4 + 32 + 8 + 8 + p.length * 16;
        ByteBuffer b = ByteBuffer.allocate(100 + 8 + content);
        b.putInt(9994).putInt(24, b.capacity() / 2).putInt(100, 1).putInt(104, content / 2);
        b.order(ByteOrder.LITTLE_ENDIAN).putInt(28, 1000).putInt(32, 5).putInt(108, 5).putInt(144, 2).putInt(148, p.length).putInt(152, 0).putInt(156, 5);
        for (int i = 0; i < p.length; i++) {
            b.putDouble(160 + i * 16, p[i][0]).putDouble(168 + i * 16, p[i][1]);
        }
        return b.array();
    }

    private static byte[] dbf(String name) {
        byte[] n = name.getBytes(Charset.forName("windows-1256"));
        ByteBuffer b = ByteBuffer.allocate(32 + 32 + 1 + 21).order(ByteOrder.LITTLE_ENDIAN);
        b.put(0, (byte) 3).putInt(4, 1).putShort(8, (short) 65).putShort(10, (short) 21);
        b.put(32, "NAME".getBytes()).put(43, (byte) 'C').put(48, (byte) 20).put(64, (byte) 13);
        for (int i = 65; i < 86; i++) {
            b.put(i, (byte) ' ');
        }
        return b.put(66, n).array();
    }
}
