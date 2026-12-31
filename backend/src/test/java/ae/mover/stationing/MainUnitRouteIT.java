package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The main unit (MAIN_UNIT_ID = ID in HR) in a stationing request, as in the movement programme (owner, 16 Dec 2026; ADR-132):
 * the hierarchy ends below it at whatever level it stands, its «معتمد السلسلة الهرمية» with all its units signs the levels
 * below that have nobody of their own — each one its own decision — and the stamps name it or nothing.
 * Fictional tree: TOP (L6) → DEPT (L7) → SEC (L8, the requesting unit) → TEAM (L10); OTHER (L7) beside DEPT.
 */
class MainUnitRouteIT extends RestationingTestBase {

    @org.springframework.beans.factory.annotation.Autowired
    OrgHierarchy places;
    @org.springframework.beans.factory.annotation.Autowired
    ae.mover.access.GrantSource grantSource;

    String chain;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void stagesAfterTheHierarchy() {
        chain = role("MUCHAIN", "ORGANIZATION", "APPROVE_HIERARCHY", "VIEW");
        person("ops", role("MUOPS", "ORGANIZATION", "VIEW", "DECIDE_UNIT_OPERATIONS"), top);
        person("fin", role("MUFIN", "ORGANIZATION", "VIEW", "FINAL_APPROVE_STATIONING"), top);
        Map<String, Object> values = new LinkedHashMap<>(JSON.convertValue(
                login("sysadmin").get("/stationing/policy").body().path("inForce").path("values"), Map.class));
        values.put("approvalStages", Map.of("unitOperations", true, "finalByPermission", true, "fyiBeforeActivation", false));
        Res published = login("sysadmin").post("/stationing/policy/versions", Map.of("values", values, "reason", "مراحل للاختبار", "reference", "اختبار الوحدة الرئيسية"));
        assertThat(published.status()).as(published.toString()).isEqualTo(200);
    }

    private void main(UUID unit) {
        jdbc.sql("""
                update hr_unit set is_main = true, main_external_id = external_id
                 where external_id = (select source_external_id from organization where id = :o)
                   and snapshot_id = (select id from hr_snapshot where status = 'PUBLISHED')""").param("o", unit).update();
    }

    /** Nobody approves at the unit any more. */
    private void vacate(String... who) {
        for (String w : who) {
            jdbc.sql("update membership set valid_to = now() where person_id = :p").param("p", personId(w)).update();
        }
    }

    /** «معتمد السلسلة الهرمية» named on one unit, alone or with every unit below it. */
    private void chainApprover(String who, UUID unit, boolean withAllBelow) {
        UUID person = person(who, chain, unit);
        UUID grant = jdbc.sql("select id from membership where person_id = :p").param("p", person).query(UUID.class).single();
        jdbc.sql("update membership set scope_mode = 'CUSTOM' where id = :m").param("m", grant).update();
        jdbc.sql("insert into membership_scope_target(membership_id, kind, target_id, include_descendants) values (:m, 'ORGANIZATION', :t, :d)")
                .param("m", grant).param("t", unit).param("d", withAllBelow).update();
    }

    private JsonNode sent(String id) {
        Res s = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(s.status()).as(s.toString()).isEqualTo(200);
        return s.body();
    }

    private String waitingAt(String id) {
        for (JsonNode s : login("sysadmin").get("/system/request-health/" + id).body().path("stages")) {
            if (!s.path("decided").asBoolean() && !"SKIPPED".equals(s.path("mark").asText())) {
                return s.path("stageKey").asText();
            }
        }
        return "";
    }

    @Test
    @DisplayName("MU-1 the hierarchy ends below the main unit, though the policy's last level is the main unit's own")
    void endsBelowTheMainUnit() {
        main(top);
        JsonNode r = sent(create("req", permanent(List.of(sec))));
        assertThat(keys(r.path("route"))).containsExactly("H:" + sec, "H:" + dept, "O:operations", "F:final");
    }

    @Test
    @DisplayName("MU-2 a main unit may stand at any level: the same policy ends one level earlier in a branch whose main unit is lower")
    void atAnyLevel() {
        main(dept);
        String id = create("req", permanent(List.of(sec)));
        assertThat(keys(sent(id).path("route"))).containsExactly("H:" + sec, "O:operations", "F:final");
        assertThat(decide("apSec", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("apDept", id, "APPROVE").status()).as("the main unit is never a station").isEqualTo(403);
        assertThat(decide("ops", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("fin", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("MU-3 the main unit's own request has its own level as the first one: nothing above it is asked")
    void theMainUnitsOwnRequest() {
        main(sec);
        assertThat(keys(sent(create("req", permanent(List.of(sec)))).path("route"))).containsExactly("H:" + sec, "O:operations", "F:final");
    }

    @Test
    @DisplayName("MU-4 the main unit's approver with all its units signs each empty level below it, one decision a level; never the unit operations after them")
    void theMainUnitCoversTheEmptyLevels() {
        main(top);
        vacate("apSec", "apDept", "apTop");
        chainApprover("mainCover", top, true);
        String id = create("req", permanent(List.of(sec)));
        JsonNode r = sent(id);
        assertThat(marks(r.path("route"))).as("no level is passed: both are covered").containsExactly("null", "null", "null", "null");
        JsonNode health = login("sysadmin").get("/system/request-health/" + id).body();
        assertThat(health.path("health").asText()).as("a covered level is waiting, not stuck: " + health).isEqualTo("HEALTHY");

        assertThat(decide("mainCover", id, "APPROVE").status()).as("the section's level").isEqualTo(200);
        assertThat(waitingAt(id)).as("one decision signs one level").isEqualTo("H:" + dept);
        Res second = decide("mainCover", id, "APPROVE");
        assertThat(second.status()).as("then the department's: " + second).isEqualTo(200);
        assertThat(waitingAt(id)).isEqualTo("O:operations");

        person("both", role("MUBOTH", "ORGANIZATION", "VIEW", "DECIDE_UNIT_OPERATIONS"), sec);
        membership(personId("mainCover"), role("MUOPS3", "ORGANIZATION", "VIEW", "DECIDE_UNIT_OPERATIONS"), sec, null);
        assertThat(decide("mainCover", id, "APPROVE").code()).as("whoever signed the hierarchy signs nothing after it").isEqualTo("SEPARATION_OF_DUTIES");
        assertThat(decide("both", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("fin", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("MU-5 a level's own approver comes first; «هذا المستوى فقط» on a level covers nothing below it")
    void theLevelsOwnApproverFirst() {
        main(top);
        vacate("apDept", "apTop");
        chainApprover("mainCover", top, true);
        chainApprover("deptOnly", dept, false);
        String id = create("req", permanent(List.of(sec)));
        sent(id);
        assertThat(decide("mainCover", id, "APPROVE").status()).as("the section has its own approver").isEqualTo(403);
        assertThat(decide("apSec", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("mainCover", id, "APPROVE").status()).as("and so has the department").isEqualTo(403);
        assertThat(decide("deptOnly", id, "APPROVE").status()).isEqualTo(200);
        assertThat(waitingAt(id)).isEqualTo("O:operations");
    }

    @Test
    @DisplayName("MU-6 nothing above the main unit covers, nor another main unit: an empty level nobody covers is passed and recorded, as before")
    void theMainUnitIsTheLimit() {
        main(dept);
        main(other);
        vacate("apSec", "apDept", "apTop", "apOther");
        chainApprover("above", top, true);
        chainApprover("beside", other, true);
        JsonNode r = sent(create("req", permanent(List.of(sec))));
        assertThat(keys(r.path("route"))).containsExactly("H:" + sec, "O:operations", "F:final");
        assertThat(marks(r.path("route"))).containsExactly("SKIPPED", "null", "null");
    }

    @Test
    @DisplayName("MU-7 two empty levels covered by one approver above them: he signs both, then his own (the second was refused, and the request stopped there)")
    void twoEmptyLevelsInARow() {
        vacate("apSec", "apDept"); // no main unit in this branch: the top's approver covers both
        String id = create("req", permanent(List.of(sec)));
        assertThat(keys(sent(id).path("route"))).containsExactly("H:" + sec, "H:" + dept, "H:" + top, "O:operations", "F:final");
        for (String level : List.of("H:" + sec, "H:" + dept, "H:" + top)) {
            assertThat(waitingAt(id)).isEqualTo(level);
            Res d = decide("apTop", id, "APPROVE");
            assertThat(d.status()).as(level + " " + d).isEqualTo(200);
        }
        assertThat(waitingAt(id)).isEqualTo("O:operations");
    }

    @Test
    @DisplayName("MU-10 an empty level covered only by the requester is passed and recorded, never left waiting for him")
    void coveredOnlyByTheRequester() {
        main(top);
        vacate("apSec", "apDept", "apTop");
        UUID grant = membership(personId("req"), chain, top, null);
        jdbc.sql("update membership set scope_mode = 'CUSTOM' where id = :m").param("m", grant).update();
        jdbc.sql("insert into membership_scope_target(membership_id, kind, target_id, include_descendants) values (:m, 'ORGANIZATION', :t, true)")
                .param("m", grant).param("t", top).update();
        JsonNode r = sent(create("req", permanent(List.of(sec))));
        assertThat(marks(r.path("route"))).containsExactly("SKIPPED", "SKIPPED", "null", "null");
    }

    @Test
    @DisplayName("MU-8 the stamps name the main unit HR names, or nothing — never the unit under the root")
    void theStampsNameTheMainUnit() {
        String id = create("req", permanent(List.of(sec)));
        assertThat(login("req").get("/restationing-requests/" + id + "/stamps").body().path("mainUnit").isNull()).as("no main unit in HR").isTrue();
        main(top);
        assertThat(login("req").get("/restationing-requests/" + id + "/stamps").body().path("mainUnit").asText()).isEqualTo("وحدة TOP");
    }

    @Test
    @DisplayName("MU-9 the trial of a path says where it ends, and a path whose levels are all above the main unit still asks the level below it")
    void theTrialSaysSo() {
        main(top);
        Map<String, Object> routing = Map.of("startAt", "SELF", "levels", List.of(
                Map.of("level", 6, "approves", true, "label", "اعتماد المستوى 6", "finalStage", true, "dependsOn", List.of())));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("routing", routing);
        body.put("stages", Map.of("unitOperations", true, "finalByPermission", true, "fyiBeforeActivation", false));
        body.put("orgId", sec.toString());
        JsonNode tried = login("sysadmin").post("/stationing/routes/RESTATIONING/simulate", body).body();
        assertThat(tried.path("complete").asBoolean()).as(tried.toString()).isTrue();
        assertThat(tried.path("mainUnit").asText()).isEqualTo("وحدة TOP");
        assertThat(keys(tried.path("stages"))).containsExactly("H:" + dept, "O:operations", "F:final");
    }

    @Test
    @DisplayName("LEVELS-1 without HR the levels offered are those the units stand on, the same the route is built from; no other")
    void levelsWithoutHr() {
        jdbc.sql("delete from hr_unit").update();
        java.util.Set<Integer> offered = new java.util.TreeSet<>();
        login("sysadmin").get("/stationing/hierarchy-levels").body().forEach(l -> offered.add(l.path("level").asInt()));
        java.util.Set<Integer> stood = new java.util.TreeSet<>();
        for (UUID u : jdbc.sql("select id from organization where status = 'ACTIVE'").query(UUID.class).list()) {
            int level = places.unit(u).orElseThrow().level();
            stood.add(level);
            assertThat(jdbc.sql("select level from unit_level where organization_id = :u").param("u", u).query(Integer.class).single()).isEqualTo(level);
        }
        assertThat(offered).isEqualTo(stood).contains(1, 2, 3).doesNotContain(10);
        int below = places.unit(sec).orElseThrow().level();
        assertThat(grantSource.reach(top, java.util.List.of(below))).as("a right for one level reaches the units on it").contains(sec).doesNotContain(top, dept);
    }

    private JsonNode tried(String startAt, UUID unit, boolean finalByPermission) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("routing", Map.of("startAt", startAt, "levels", List.of(), "toMain", true));
        body.put("stages", Map.of("unitOperations", true, "finalByPermission", finalByPermission, "fyiBeforeActivation", false));
        body.put("orgId", unit.toString());
        return login("sysadmin").post("/stationing/routes/RESTATIONING/simulate", body).body();
    }

    @Test
    @DisplayName("TOMAIN-1 «حتى الوحدة الرئيسية» needs no level: every unit below the main unit approves, wherever the main unit stands (ADR-163)")
    void toTheMainUnitWithoutLevels() {
        assertThat(keys(tried("SELF", team, true).path("stages"))).as("no main unit known: to the top")
                .containsExactly("H:" + team, "H:" + sec, "H:" + dept, "H:" + top, "O:operations", "F:final");
        main(top);
        assertThat(keys(tried("SELF", team, true).path("stages"))).containsExactly("H:" + team, "H:" + sec, "H:" + dept, "O:operations", "F:final");
        assertThat(keys(tried("PARENT", team, true).path("stages"))).containsExactly("H:" + sec, "H:" + dept, "O:operations", "F:final");
        main(dept);
        assertThat(keys(tried("PARENT", team, true).path("stages"))).containsExactly("H:" + sec, "O:operations", "F:final");
        assertThat(keys(tried("PARENT", dept, true).path("stages"))).as("the main unit's own request").containsExactly("H:" + dept, "O:operations", "F:final");
        JsonNode open = tried("SELF", team, false);
        assertThat(open.path("complete").asBoolean()).isFalse();
        assertThat(open.path("problems").toString()).contains("الاعتماد النهائي");
    }

    @Test
    @DisplayName("TOMAIN-2 published for a type, a request takes that route to the end")
    void aRequestTakesIt() {
        main(top);
        Api admin = login("sysadmin");
        Map<String, Object> route = Map.of("routing", Map.of("startAt", "SELF", "levels", List.of(), "toMain", true),
                "stages", Map.of("unitOperations", true, "finalByPermission", true, "fyiBeforeActivation", false));
        try {
            assertThat(admin.put("/stationing/routes/RESTATIONING/draft", route).status()).isEqualTo(200);
            assertThat(admin.post("/stationing/routes/RESTATIONING/publish", Map.of("reason", "حتى الوحدة الرئيسية")).status()).isEqualTo(200);
            String id = create("req", permanent(List.of(sec)));
            assertThat(keys(sent(id).path("route"))).containsExactly("H:" + sec, "H:" + dept, "O:operations", "F:final");
            for (String who : List.of("apSec", "apDept", "ops")) {
                assertThat(decide(who, id, "APPROVE").status()).as(who).isEqualTo(200);
            }
            assertThat(decide("fin", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
        } finally {
            jdbc.sql("update restationing_request set route_version_id = null where route_version_id is not null").update();
            jdbc.sql("delete from stationing_route_version where purpose = 'RESTATIONING'").update();
        }
    }

    @Test
    @DisplayName("TRIAL-1 a request tried says who decides each step and where it stops; the requester never decides their own; a unit is taken for the main one without being written (ADR-164)")
    void triedRequest() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("routing", Map.of("startAt", "SELF", "levels", List.of(), "toMain", true));
        body.put("stages", Map.of("unitOperations", true, "finalByPermission", true, "fyiBeforeActivation", false));
        body.put("orgId", sec.toString());
        body.put("mainId", dept.toString());
        String path = "/stationing/routes/RESTATIONING/simulate";
        long mains = jdbc.sql("select count(*) from main_unit").query(Long.class).single();
        JsonNode r = login("sysadmin").post(path, body).body();
        assertThat(keys(r.path("stages"))).containsExactly("H:" + sec, "O:operations", "F:final");
        assertThat(r.path("mainUnit").asText()).isEqualTo("وحدة DEPT");
        assertThat(r.path("stages").toString()).doesNotContain("stopsHere");
        assertThat(jdbc.sql("select count(*) from main_unit").query(Long.class).single()).as("nothing is written").isEqualTo(mains);

        vacate("ops");
        JsonNode stops = login("sysadmin").post(path, body).body().path("stages");
        assertThat(stops.get(1).path("stopsHere").asText()).isEqualTo("NO_HOLDER");
        assertThat(stops.get(2).has("stopsHere")).as("only where it stops first").isFalse();
        membership(personId("sysadmin"), role("TRIALOPS", "ORGANIZATION", "VIEW", "DECIDE_UNIT_OPERATIONS"), sec, null);
        assertThat(login("sysadmin").post(path, body).body().path("stages").toString()).doesNotContain("stopsHere");
        body.put("mine", true);
        assertThat(login("sysadmin").post(path, body).body().path("stages").get(1).path("stopsHere").asText()).isEqualTo("ONLY_ME");
        assertThat(login("req").post(path, body).status()).isEqualTo(403);
    }
}
