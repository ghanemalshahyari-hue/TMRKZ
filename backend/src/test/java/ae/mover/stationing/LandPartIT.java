package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;

/** «تقسيم المنطقة إلى أجزاء» and the approval of whoever's land a request is on (owner, 29 Dec 2026; ADR-148). Invented places only. */
class LandPartIT extends RestationingTestBase {

    @Autowired
    LandParts parts;
    UUID fresh, freshSub, guest;

    @BeforeEach
    void land() {
        UUID snapshot = publishedSnapshot();
        fresh = hrOrg("FRESH", sec, 9, snapshot);
        freshSub = hrOrg("FRSUB", fresh, 10, snapshot);
        guest = hrOrg("GUEST", other, 8, snapshot);
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order)
                values ('UNIT_OPERATIONS_APPROVER', 'معتمد عمليات الوحدة', '{VIEW,REVIEW}', 'ORGANIZATION', false, 9) on conflict (code) do nothing""").update();
        person("ops", "UNIT_OPERATIONS_APPROVER", sec);
        person("opsFresh", "UNIT_OPERATIONS_APPROVER", fresh);
        person("opsOther", "UNIT_OPERATIONS_APPROVER", other);
        person("reqOther", role("LPREQ", "ORGANIZATION", "CREATE_RESTATIONING", "VIEW"), other);
    }

    private Map<String, Object> part(Map<String, Object> ground, UUID unit, Object geometry) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ground", ground);
        m.put("unitId", unit.toString());
        m.put("geometry", geometry);
        m.put("shape", "SQUARE");
        return m;
    }

    private Map<String, Object> camp() {
        return Map.of("siteId", sSec.toString());
    }

    private Res give(String who, Map<String, Object> in) {
        return login(who).post("/land-parts", in);
    }

    private static JsonNode ok(Res r) {
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private void attach(UUID unit, UUID host) {
        jdbc.sql("insert into unit_attachment(id, unit_id, host_id, include_descendants) values (gen_random_uuid(), :u, :h, false)").param("u", unit).param("h", host).update();
    }

    @Test
    @DisplayName("LP-1: a corner of the camp becomes the official stationing of a unit that has none; outside, over another part and closer than the gap are refused")
    void corner() {
        // the north-east corner, not a slice from the centre
        Map<String, Object> corner = square(lat0 + 0.0003, lng0 + 0.0004, 0.00015);
        assertThat(login("stranger").get("/land-parts?site=" + sSec).status()).isEqualTo(404);
        JsonNode v = ok(login("ops").get("/land-parts?site=" + sSec));
        assertThat(v.path("units").toString()).contains(fresh.toString(), freshSub.toString()).doesNotContain(guest.toString());
        assertThat(give("ops", part(camp(), fresh, square(lat0 + 0.0005, lng0 + 0.0004, 0.00015))).toString()).contains("خارج");
        assertThat(give("ops", part(camp(), guest, corner)).toString()).contains("ألحقها أولاً");
        JsonNode made = ok(give("ops", part(camp(), fresh, corner)));
        assertThat(made.path("result").asText()).isEqualTo("STATIONED");
        UUID site = jdbc.sql("select site_id from org_stationing where organization_id = :u and valid_to is null").param("u", fresh).query(UUID.class).single();
        assertThat(jdbc.sql("select parent_id from site where id = :s").param("s", site).query(UUID.class).single()).as("a site inside the camp").isEqualTo(sSec);
        assertThat(give("ops", part(camp(), freshSub, square(lat0 + 0.0002, lng0 + 0.0003, 0.0001))).toString()).contains("يتداخل مع جزء");
        ok(login("ops").put("/land-parts/gap/" + sSec, Map.of("metres", 40)));
        assertThat(give("ops", part(camp(), freshSub, square(lat0 + 0.0003, lng0 + 0.0001, 0.0001))).toString()).contains("والمحدد لهذه المنطقة 40 م");
        Map<String, Object> none = new HashMap<>();
        none.put("metres", null);
        ok(login("ops").put("/land-parts/gap/" + sSec, none));
        assertThat(ok(login("ops").post("/land-parts/check", part(camp(), freshSub, square(lat0 + 0.0003, lng0 + 0.0001, 0.0001)))).path("problems")).isEmpty();
        // the unit is told, and its stationing holds the part
        assertThat(ok(login("opsFresh").get("/notifications")).toString()).contains("خُصص لوحدتكم جزء");
        assertThat(login("ops").post("/land-parts/" + made.path("id").asText() + "/end", Map.of("reason", "لم يعد مطلوباً")).toString()).contains("متمركزة رسمياً");
        // the receiver divides its own among its sub-units only
        Map<String, Object> own = Map.of("partId", made.path("id").asText());
        assertThat(ok(login("opsFresh").get("/land-parts?part=" + made.path("id").asText())).path("units")).hasSize(1);
        assertThat(ok(give("opsFresh", part(own, freshSub, square(lat0 + 0.00035, lng0 + 0.00045, 0.00005)))).path("result").asText()).isEqualTo("STATIONED");
        assertThat(ok(login("ops").get("/land-parts?site=" + sSec)).path("parts")).hasSize(2);
    }

    @Test
    @DisplayName("LP-2: a unit attached and stationed elsewhere gets the part, and starts its request from it; the ground is free for it alone; the attachment ending is said once and the part stays")
    void attachedUnit() {
        UUID far = siteWithBoundary("SGST", lat0 + 0.03, lng0, other);
        stationed(guest, far);
        attach(guest, sec);
        Map<String, Object> corner = square(lat0 - 0.0002, lng0 - 0.0003, 0.0002);
        JsonNode made = ok(give("ops", part(camp(), guest, corner)));
        assertThat(made.path("result").asText()).isEqualTo("REQUEST_NEEDED");
        String id = made.path("id").asText();
        assertThat(login("req").post("/land-parts/" + id + "/request", null).status()).as("only for the unit itself").isEqualTo(403);
        String request = ok(login("reqOther").post("/land-parts/" + id + "/request", null)).path("id").asText();
        assertThat(ok(login("reqOther").post("/land-parts/" + id + "/request", null)).path("id").asText()).as("asked twice, the same draft").isEqualTo(request);
        JsonNode checks = ok(login("reqOther").get("/restationing-requests/" + request + "/checks"));
        assertThat(checks.path("problems").toString()).as("its own part is free for it").doesNotContain("يتداخل");
        assertThat(keys(checks.path("route"))).as("already given: the owner is not asked again").noneMatch(k -> k.startsWith("L:"));
        // for the unit whose land it is, that corner is now taken
        assertThat(ok(login("req").get("/restationing-requests/occupied-ground?moving=" + sec + "&moving=" + team)).toString()).contains("SSEC-");
        jdbc.sql("update unit_attachment set ended_at = now(), end_reason = 'انتهى' where unit_id = :u").param("u", guest).update();
        parts.tick();
        parts.tick();
        assertThat(ok(login("ops").get("/land-parts?site=" + sSec)).path("parts").path(0).path("loose").asBoolean()).isTrue();
        assertThat(jdbc.sql("select count(*) from notification where kind = 'LAND_PART' and title = 'جزء ينتظر قراركم' and person_id = :p").param("p", personId("ops")).query(Long.class).single()).isEqualTo(1);
        ok(login("ops").post("/land-parts/" + id + "/end", Map.of("reason", "انتهى الإلحاق")));
        assertThat(ok(login("ops").get("/land-parts?site=" + sSec)).path("parts")).isEmpty();
    }

    @Test
    @DisplayName("LP-3: a request on the land of the unit it is attached to is not blocked: that unit approves it, after the requester's own chain; without the attachment it is blocked as before")
    void hostApproves() {
        UUID far = siteWithBoundary("SGST", lat0 + 0.03, lng0, other);
        stationed(guest, far);
        Map<String, Object> c = permanent(List.of(guest));
        c.put("site", Map.of("geometry", square(lat0, lng0 - 0.0003, 0.0002), "shape", "DRAWN"));
        c.put("primary", square(lat0, lng0 + offsetLng(6_000), 0.002));
        c.put("alternative", square(lat0 + offsetLat(4_000), lng0 + offsetLng(6_000), 0.002));
        Res made = login("reqOther").post("/restationing-requests", Map.of("requestingUnitId", guest.toString(), "content", c));
        String id = ok(made).path("id").asText();
        assertThat(ok(login("reqOther").get("/restationing-requests/" + id + "/checks")).path("problems").toString()).contains("يتداخل مع");
        attach(guest, sec);
        JsonNode checks = ok(login("reqOther").get("/restationing-requests/" + id + "/checks"));
        assertThat(checks.path("problems").toString()).doesNotContain("يتداخل");
        List<String> route = keys(checks.path("route"));
        assertThat(route).contains("L:" + sec);
        assertThat(route.indexOf("L:" + sec)).as("after its own chain, before the final approval").isEqualTo(route.size() - 2);
        ok(login("reqOther").post("/restationing-requests/" + id + "/submit", Map.of()));
        person("apGuest", seatRole(), guest);
        ok(decide("apGuest", id, "APPROVE"));
        ok(decide("apOther", id, "APPROVE"));
        assertThat(decide("apTop", id, "APPROVE").status()).as("the owner of the land has not answered yet").isNotEqualTo(200);
        ok(decide("apSec", id, "APPROVE"));
        assertThat(ok(decide("apTop", id, "APPROVE")).path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
        JsonNode p = ok(login("ops").get("/land-parts?site=" + sSec)).path("parts");
        assertThat(p).as("the approval gave it the piece").hasSize(1);
        assertThat(p.path(0).path("stationed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("LP-4: a part of a deployment area becomes the receiver's own area when it is stationed and has none of that kind")
    void ofAnArea() {
        String id = approvedPermanent(List.of(sec, team));
        assertThat(id).isNotBlank();
        stationed(fresh, siteWithBoundary("SFRS", lat0 + 0.03, lng0, sec));
        String area = jdbc.sql("select id from deployment_area where organization_id = :u and role = 'PRIMARY' and state = 'ACTIVE'").param("u", sec).query(String.class).single();
        Map<String, Object> ground = Map.of("areaId", area);
        double lat = lat0 - 0.01, lng = lng0 + offsetLng(6_000);
        assertThat(ok(give("ops", part(ground, fresh, square(lat + 0.0015, lng + 0.0015, 0.0004)))).path("result").asText()).isEqualTo("AREA");
        assertThat(jdbc.sql("select count(*) from deployment_area where organization_id = :u and role = 'PRIMARY' and state = 'ACTIVE'").param("u", fresh).query(Long.class).single()).isEqualTo(1);
        assertThat(ok(login("ops").get("/land-parts/unit/" + sec)).path("given")).hasSize(1);
        assertThat(ok(login("opsFresh").get("/land-parts/unit/" + fresh)).path("received")).hasSize(1);
    }

    private JsonNode cut(Object... more) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ground", camp());
        for (int i = 0; i < more.length; i += 2) {
            m.put((String) more[i], more[i + 1]);
        }
        return ok(login("ops").post("/land-parts/cut", m)).path("pieces");
    }

    private static List<JsonNode> shapes(JsonNode pieces) {
        return pieces.findValues("geometry");
    }

    private static double total(JsonNode pieces) {
        double t = 0;
        for (JsonNode p : pieces) {
            t += p.path("areaM2").asDouble();
        }
        return t;
    }

    @Test
    @DisplayName("LP-5: a drawn line cuts the land, a number divides it equally, a shape is cut out of it, with the camp's gap between; every piece is saved with one press, or none is")
    void cutting() {
        assertThat(login("stranger").post("/land-parts/cut", Map.of("ground", camp())).status()).isEqualTo(404);
        JsonNode whole = cut();
        assertThat(whole).hasSize(1);
        double all = total(whole);
        // drawn short of both edges: it is carried on to them
        JsonNode two = cut("pieces", shapes(whole), "line", List.of(List.of(lng0 - 0.0003, lat0), List.of(lng0 + 0.0003, lat0)));
        assertThat(two).hasSize(2);
        assertThat(total(two)).isCloseTo(all, org.assertj.core.data.Offset.offset(3.0));
        // a second line that only touches the upper piece leaves the lower one whole
        JsonNode three = cut("pieces", shapes(two), "line", List.of(List.of(lng0, lat0 - 0.00002), List.of(lng0, lat0 + 0.0006)));
        assertThat(three).hasSize(3);
        for (int n : new int[] { 2, 3, 4, 5, 7 }) {
            JsonNode equal = cut("pieces", shapes(whole), "equal", n, "target", 0);
            assertThat(equal).hasSize(n);
            for (JsonNode p : equal) {
                assertThat(p.path("areaM2").asDouble()).as("equal in " + n).isCloseTo(all / n, org.assertj.core.data.Percentage.withPercentage(1));
            }
        }
        JsonNode out = cut("pieces", shapes(whole), "shape", square(lat0, lng0, 0.0001));
        assertThat(out).as("the shape, and the land around it").hasSize(2);
        assertThat(total(out)).isCloseTo(all, org.assertj.core.data.Offset.offset(3.0));
        assertThat(login("ops").post("/land-parts/cut", Map.of("ground", camp(), "pieces", shapes(whole), "line", List.of(List.of(lng0 + 1, lat0), List.of(lng0 + 1.1, lat0)))).toString()).contains("لا يقطع");
        // the gap of the camp is left between the pieces, and they are accepted as they are
        ok(login("ops").put("/land-parts/gap/" + sSec, Map.of("metres", 20)));
        JsonNode apart = cut("pieces", shapes(cut()), "equal", 2, "target", 0);
        assertThat(total(apart)).isLessThan(all - 1000);
        Map<String, Object> a = part(camp(), fresh, apart.path(0).path("geometry")), b = part(camp(), freshSub, apart.path(1).path("geometry"));
        Map<String, Object> no = part(camp(), guest, apart.path(1).path("geometry"));
        Res refused = login("ops").post("/land-parts/many", Map.of("ground", camp(), "parts", List.of(a, no)));
        assertThat(refused.status()).isNotEqualTo(200);
        assertThat(refused.toString()).contains("ألحقها أولاً");
        assertThat(ok(login("ops").get("/land-parts?site=" + sSec)).path("parts")).as("all or none").isEmpty();
        assertThat(ok(login("ops").post("/land-parts/many", Map.of("ground", camp(), "parts", List.of(a, b)))).path("parts")).hasSize(2);
        assertThat(ok(login("ops").get("/land-parts?site=" + sSec)).path("parts").findValuesAsText("stationed")).containsOnly("true");
        assertThat(cut()).as("all of it is given").isEmpty();
    }

    @Test
    @DisplayName("LP-6: the land around a piece, with a hole in it, can be given too")
    void around() {
        JsonNode out = cut("pieces", shapes(cut()), "shape", square(lat0, lng0, 0.0001));
        ok(login("ops").post("/land-parts/many", Map.of("ground", camp(), "parts", List.of(part(camp(), fresh, out.path(0).path("geometry")), part(camp(), freshSub, out.path(1).path("geometry"))))));
    }
}
