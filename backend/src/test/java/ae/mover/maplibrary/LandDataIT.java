package ae.mover.maplibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.IntegrationTest;

/** ADR-157: buildings and roads from one file, and what is inside an area. All shapes here are invented. */
class LandDataIT extends IntegrationTest {

    private static final String COVER = "{\"type\":\"Polygon\",\"coordinates\":[[[54,24],[55,24],[55,25],[54,25],[54,24]]]}";
    /** 0.001° × 0.001° at 24.5° north: about 101.4 m × 110.8 m. */
    private static final double CELL = 11_226;

    @Value("${mover.storage.root}")
    private String storage;

    @Autowired
    private LandDataService land;

    @AfterEach
    void clean() {
        jdbc.sql("delete from land_dataset").update();
        jdbc.sql("delete from land_building").update();
        jdbc.sql("delete from land_road").update();
        jdbc.sql("delete from land_shipped").update();
        jdbc.sql("delete from map_upload").update();
    }

    private static Res is(int status, Res r) {
        assertThat(r.status()).as(r.toString()).isEqualTo(status);
        return r;
    }

    /** A square building of 0.001° with its lower left corner at x, y in millionths. */
    private static String square(int x, int y) {
        return x + " " + y + " 1000 0 0 1000 -1000 0";
    }

    private static byte[] file(int buildings, int roads, String... lines) throws Exception {
        String head = "{\"format\":\"tmrkz-land\",\"version\":1,\"region\":\"منطقة تجريبية\",\"source\":\"تجربة\",\"release\":\"2026-01\",\"licence\":\"-\",\"attribution\":\"-\",\"buildings\":"
                + buildings + ",\"roads\":" + roads + ",\"coverage\":" + COVER + "}";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(o)) {
            z.write((head + "\n" + String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return o.toByteArray();
    }

    private static byte[] sample() throws Exception {
        return file(4, 3,
                "B\t" + square(54_500_000, 24_500_000),
                "B\t" + square(54_502_000, 24_500_000),
                // with a yard of a quarter of it, and a second wing far away in the same building
                "B\t54504000 24500000 1000 0 0 1000 -1000 0;54504250 24500250 500 0 0 500 -500 0|" + square(54_600_000, 24_600_000),
                // crosses itself (a bow tie): repaired, not refused
                "B\t54506000 24500000 1000 1000 0 -1000 -1000 1000",
                "R\tM\tشارع التجربة\tT1\t54490000 24499500 30000 0",
                "R\tS\t\t\t54500500 24490000 0 20000",
                "R\tT\t\t\t54700000 24700000 1000 1000");
    }

    private JsonNode send(Api c, String name, byte[] body) throws Exception {
        JsonNode u = is(200, c.post("/map/library/uploads", Map.of("name", "x", "files", List.of(Map.of("path", name, "size", body.length)), "signature", UUID.randomUUID().toString()))).body();
        String at = "/map/library/uploads/" + u.path("id").asText();
        is(200, c.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + at + "/files/0?offset=0")).header("X-Requested-With", "mover")
                .header("Content-Type", "application/octet-stream").PUT(HttpRequest.BodyPublishers.ofByteArray(body))));
        is(200, c.post(at + "/finish", Map.of()));
        return settled(c);
    }

    private JsonNode settled(Api c) throws Exception {
        for (int i = 0; i < 300; i++) {
            JsonNode l = is(200, c.get("/map/library")).body().path("land");
            if (!l.isEmpty() && !l.get(0).path("state").asText().equals("WORKING")) {
                return l;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("the loading did not end");
    }

    private static Map<String, Object> box(double x1, double y1, double x2, double y2) {
        return area(new double[][] {{x1, y1}, {x2, y1}, {x2, y2}, {x1, y2}, {x1, y1}});
    }

    private static Map<String, Object> area(double[][] ring) {
        return Map.of("geometry", Map.of("type", "Polygon", "coordinates", List.of(Arrays.stream(ring).map(p -> List.of(p[0], p[1])).toList())));
    }

    @Test
    void countsWhatIsInsideAnArea() throws Exception {
        UUID org = org("LND", null);
        person("landadmin", "SYSTEM_ADMIN", org);
        person("landuser", "REQUESTER", org);
        Api admin = login("landadmin");
        Api user = login("landuser");
        assertThat(is(200, user.get("/map/land")).body().path("available").asBoolean()).isFalse();
        assertThat(user.post("/map/land/inside", box(54.4, 24.4, 54.51, 24.51)).status()).isEqualTo(400);
        is(403, user.post("/map/library/uploads", Map.of("name", "x", "files", List.of(Map.of("path", "a.landdata", "size", 5)))));

        JsonNode d = send(admin, "uae.landdata", sample()).get(0);
        assertThat(d.path("state").asText()).as(d.toString()).isEqualTo("READY");
        assertThat(d.path("buildings").asInt()).isEqualTo(4);
        assertThat(d.path("roads").asInt()).isEqualTo(3);
        assertThat(is(200, user.get("/map/land")).body().path("region").asText()).isEqualTo("منطقة تجريبية");

        // the whole row: two squares, one with a yard, the bow tie (half a square) — the second wing lies outside
        JsonNode r = is(200, user.post("/map/land/inside", box(54.499, 24.499, 54.508, 24.502))).body();
        assertThat(r.path("buildings").asInt()).isEqualTo(4);
        assertThat(r.path("partly").asInt()).isEqualTo(1);
        assertThat(r.path("builtM2").asDouble()).isCloseTo(CELL * 3.25, within(CELL * 0.01));
        assertThat(r.path("coveredPct").asDouble()).isCloseTo(100, within(0.001));
        assertThat(r.path("roads")).hasSize(2);
        assertThat(r.path("roads").get(0).path("kind").asText()).isEqualTo("M");
        // the road is longer than the area: only its part inside counts (0.009° at 24.4995° north)
        assertThat(r.path("roads").get(0).path("metres").asDouble()).isCloseTo(912, within(2.0));
        assertThat(r.path("names").toString()).isEqualTo("[\"شارع التجربة\"]");
        assertThat(r.path("shapes").path("features")).hasSize(3);

        // half of the first square
        r = is(200, user.post("/map/land/inside", box(54.4995, 24.5001, 54.5005, 24.5009))).body();
        assertThat(r.path("buildings").asInt()).isEqualTo(1);
        assertThat(r.path("partly").asInt()).isEqualTo(1);
        assertThat(r.path("builtM2").asDouble()).isCloseTo(CELL * 0.4, within(CELL * 0.01));

        // inside the yard: nothing is recorded there
        r = is(200, user.post("/map/land/inside", box(54.5043, 24.5003, 54.5047, 24.5007))).body();
        assertThat(r.path("buildings").asInt()).isZero();
        assertThat(r.path("roads")).isEmpty();

        // an area drawn by hand that crosses itself; and one half outside where data was collected
        r = is(200, user.post("/map/land/inside", area(new double[][] {{54.499, 24.499}, {54.508, 24.502}, {54.508, 24.499}, {54.499, 24.502}, {54.499, 24.499}}))).body();
        assertThat(r.path("areaM2").asDouble()).isGreaterThan(0);
        r = is(200, user.post("/map/land/inside", box(54.99, 24.5, 55.01, 24.51))).body();
        assertThat(r.path("coveredPct").asDouble()).isCloseTo(50, within(0.1));

        assertThat(user.post("/map/land/inside", box(54, 24, 55, 25)).toString()).contains("3000");
        assertThat(user.post("/map/land/inside", Map.of("geometry", Map.of("type", "Point", "coordinates", List.of(54, 24)))).status()).isEqualTo(400);
        assertThat(user.post("/map/land/inside", Map.of("geometry", Map.of("type", "Polygon", "coordinates", List.of("x")))).status()).isEqualTo(400);
        assertThat(user.post("/map/land/inside", Map.of()).status()).isEqualTo(400);
        is(403, user.send(delete("/map/land/" + d.path("no").asInt())));
    }

    private HttpRequest.Builder delete(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1" + path)).header("X-Requested-With", "mover").DELETE();
    }

    @Test
    void theFileThatComesWithTheProgramLoadsOnceByItself(@TempDir Path dir) throws Exception {
        UUID org = org("LNS", null);
        person("landadmin", "SYSTEM_ADMIN", org);
        Api admin = login("landadmin");
        land.takeShipped(dir.resolve("missing"));
        land.takeShipped(dir);
        assertThat(is(200, admin.get("/map/library")).body().path("land")).isEmpty();
        // in two parts, as the browser update carries it: nothing happens until both are there
        byte[] whole = sample();
        Files.write(dir.resolve("uae-2026-01.landdata.part-2-of-2"), Arrays.copyOfRange(whole, 100, whole.length));
        land.takeShipped(dir);
        assertThat(is(200, admin.get("/map/library")).body().path("land")).isEmpty();
        Files.write(dir.resolve("uae-2026-01.landdata.part-1-of-2"), Arrays.copyOf(whole, 100));
        land.takeShipped(dir);
        JsonNode l = settled(admin);
        assertThat(l.get(0).path("state").asText()).as(l.toString()).isEqualTo("READY");
        assertThat(Files.exists(dir.resolve("uae-2026-01.landdata.part-1-of-2"))).isTrue();
        // deleted by a person: it stays deleted at the next start
        is(200, admin.send(delete("/map/land/" + l.get(0).path("no").asInt())));
        land.takeShipped(dir);
        assertThat(is(200, admin.get("/map/library")).body().path("land")).isEmpty();
        // a person's data of the same date is not replaced by a file of another name
        int mine = send(admin, "mine.landdata", sample()).get(0).path("no").asInt();
        Files.write(dir.resolve("uae-2026-02.landdata"), sample());
        land.takeShipped(dir);
        l = is(200, admin.get("/map/library")).body().path("land");
        assertThat(l).hasSize(1);
        assertThat(l.get(0).path("no").asInt()).isEqualTo(mine);
        // a broken file changes nothing
        Files.write(dir.resolve("uae-2026-03.landdata"), "not gzip".getBytes(StandardCharsets.UTF_8));
        land.takeShipped(dir);
        assertThat(is(200, admin.get("/map/land")).body().path("available").asBoolean()).isTrue();
    }

    @Test
    void theDatabaseGoingAwayIsNotTheFilesFault() {
        assertThat(LandDataService.databaseAway(new RuntimeException(new java.sql.SQLException("could not write", "XX000")))).isTrue();
        assertThat(LandDataService.databaseAway(new RuntimeException(new java.sql.SQLException("terminating connection", "57P01")))).isTrue();
        assertThat(LandDataService.databaseAway(new RuntimeException(new java.sql.SQLException("closed", "08006")))).isTrue();
        assertThat(LandDataService.databaseAway(new RuntimeException(new java.sql.SQLException("bad value", "22P02")))).isFalse();
        assertThat(LandDataService.databaseAway(new IllegalStateException("stopped"))).isFalse();
    }

    @Test
    void aNewFileTakesThePlaceAndABadOneChangesNothing() throws Exception {
        UUID org = org("LNE", null);
        person("landadmin", "SYSTEM_ADMIN", org);
        Api admin = login("landadmin");
        int first = send(admin, "a.landdata", sample()).get(0).path("no").asInt();
        byte[] good = sample();
        for (byte[] bad : List.of(Arrays.copyOf(good, good.length - 30), "not gzip".getBytes(StandardCharsets.UTF_8), file(9, 0, "B\t" + square(54_500_000, 24_500_000)),
                file(1, 0, "B\t1 2 x 4 5 6"), file(1, 0, "B\t54500000 24500000 999999999 0 0 1000"), file(1, 0, "Z\t1"))) {
            JsonNode l = send(admin, "bad.landdata", bad);
            assertThat(l.get(0).path("state").asText()).isEqualTo("FAILED");
            assertThat(l.get(0).path("problem").asText()).contains("المباني والطرق");
            JsonNode r = is(200, admin.post("/map/land/inside", box(54.499, 24.499, 54.508, 24.502))).body();
            assertThat(r.path("buildings").asInt()).isEqualTo(4);
        }
        JsonNode l = send(admin, "b.landdata", file(1, 0, "B\t" + square(54_500_000, 24_500_000)));
        assertThat(l).hasSize(1);
        assertThat(jdbc.sql("select count(*) from land_building").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from land_road").query(Integer.class).single()).isZero();
        assertThat(Files.exists(Path.of(storage).resolve("map-library/land/" + first + ".landdata"))).isFalse();

        // a restored backup carries the file, not the rows: they come back by themselves at the start
        jdbc.sql("delete from land_building").update();
        land.resume();
        assertThat(settled(admin).get(0).path("state").asText()).isEqualTo("READY");
        assertThat(jdbc.sql("select count(*) from land_building").query(Integer.class).single()).isEqualTo(1);

        is(200, admin.send(delete("/map/land/" + l.get(0).path("no").asInt())));
        assertThat(is(200, admin.get("/map/land")).body().path("available").asBoolean()).isFalse();
        assertThat(jdbc.sql("select count(*) from land_building").query(Integer.class).single()).isZero();
    }
}
