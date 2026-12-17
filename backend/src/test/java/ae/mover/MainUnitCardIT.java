package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «الوحدة الرئيسية» on «الوحدات» (owner-approved 16 Dec 2026; ADR-132): HR's word on a unit, at any level and any depth. Tree:
 * TOP → MAIN (its own MAIN_UNIT_ID) → A → B → C; another main unit INNER inside the branch, with X below it; CLOSED beside MAIN.
 */
class MainUnitCardIT extends IntegrationTest {

    UUID snapshot, top, main, a, b, c, inner, x, closed;

    @BeforeEach
    void fixtures() {
        snapshot = jdbc.sql("select id from hr_snapshot where status = 'PUBLISHED'").query(UUID.class).optional().orElseGet(this::newSnapshot);
        top = unit("TOP", null, 1, null, true);
        main = unit("MAIN", top, 4, "MAIN", true);
        a = unit("A", main, 5, "MAIN", true);
        b = unit("B", a, 6, "A", true); // HR wrote the unit just above, not the main one: the number is followed up
        c = unit("C", b, 7, "MAIN", true);
        inner = unit("INNER", a, 6, "INNER", true);
        x = unit("X", inner, 7, "INNER", true);
        closed = unit("CLOSED", top, 4, "CLOSED", false);
        person("mucadmin", "SYSTEM_ADMIN", top);
        person("mucviewer", role("MUCVIEW", "ORGANIZATION", "VIEW", "MANAGE_ACCESS"), top);
    }

    private UUID newSnapshot() {
        UUID source = UUID.randomUUID();
        UUID mapping = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        UUID s = UUID.randomUUID();
        jdbc.sql("insert into hr_source(id, name) values (:id, 'مصدر اختبار')").param("id", source).update();
        jdbc.sql("insert into hr_mapping_version(id, source_id, version, status, fields, active_rules) values (:id, :s, 1, 'DRAFT', '{}', '{}')")
                .param("id", mapping).param("s", source).update();
        jdbc.sql("insert into hr_sync_run(id, trigger, status, started_at) values (:id, 'MANUAL', 'SUCCEEDED', now())").param("id", run).update();
        jdbc.sql("insert into hr_snapshot(id, run_id, mapping_version_id, status, published_at) values (:id, :r, :m, 'PUBLISHED', now())")
                .param("id", s).param("r", run).param("m", mapping).update();
        return s;
    }

    private String ext(String code) {
        return code == null ? null : "MUC-" + code + "-" + sfx;
    }

    private UUID unit(String code, UUID parent, int level, String mainCode, boolean active) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into organization(id, code, name, parent_id, valid_from, source, source_external_id, status)
                values (:id, :c, :n, :p, '2026-01-01T00:00:00Z', 'HR', :e, 'ACTIVE')""")
                .param("id", id).param("c", ext(code)).param("n", "وحدة " + code).param("p", parent).param("e", ext(code)).update();
        jdbc.sql("""
                insert into hr_unit(snapshot_id, external_id, name, level, active, main_external_id, is_main)
                values (:s, :e, :n, :l, :a, :m, :is)""")
                .param("s", snapshot).param("e", ext(code)).param("n", "وحدة " + code).param("l", level).param("a", active)
                .param("m", ext(mainCode)).param("is", active && code.equals(mainCode)).update();
        return id;
    }

    private JsonNode card(UUID unit) {
        Res r = login("mucadmin").get("/organizations/" + unit + "/main-unit");
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private static List<String> names(JsonNode card) {
        List<String> out = new ArrayList<>();
        card.path("units").forEach(u -> out.add(u.path("name").asText()));
        return out;
    }

    @Test
    @DisplayName("MUC-1 a main unit: its identifier is right, and every unit below it at every level is its sub-unit, up to another main unit")
    void aMainUnit() {
        JsonNode r = card(main);
        assertThat(r.path("kind").asText()).isEqualTo("MAIN");
        assertThat(r.path("title").asText()).isEqualTo("هذه وحدة رئيسية — المعرّف صحيح");
        assertThat(r.path("main").isNull()).isTrue();
        assertThat(r.path("number").asText()).isEqualTo(r.path("mainNumber").asText()).isEqualTo(ext("MAIN"));
        assertThat(r.path("level").asInt()).isEqualTo(4);
        assertThat(r.path("hrState").asText()).isEqualTo("نشطة");
        assertThat(r.path("syncedAt").asText()).isNotBlank();
        assertThat(names(r)).as("each under its parent; the inner main unit and what is below it are its own").containsExactly("وحدة A", "وحدة B", "وحدة C");
        assertThat(r.path("below").asInt()).isEqualTo(3);
        assertThat(r.path("levels")).hasSize(3);
    }

    @Test
    @DisplayName("MUC-2 a sub-unit at any depth names its nearest main unit; a MAIN_UNIT_ID naming the unit above is followed to its end")
    void aSubUnit() {
        for (UUID u : List.of(a, b, c)) {
            JsonNode r = card(u);
            assertThat(r.path("kind").asText()).as(r.toString()).isEqualTo("SUB");
            assertThat(r.path("main").path("id").asText()).isEqualTo(main.toString());
            assertThat(r.path("title").asText()).isEqualTo("هذه وحدة فرعية — وحدتها الرئيسية «وحدة MAIN»");
        }
        assertThat(card(b).path("text").asText()).contains("ويصل إلى «وحدة MAIN»");
        assertThat(card(x).path("main").path("id").asText()).as("the nearest one").isEqualTo(inner.toString());
    }

    @Test
    @DisplayName("MUC-3 above the main units, a closed one, a local unit, and a unit HR ties to another main unit: each said as it is")
    void theOthers() {
        assertThat(card(top).path("title").asText()).isEqualTo("ليست رئيسية ولا فرعية: هي فوق الوحدات الرئيسية");
        JsonNode shut = card(closed);
        assertThat(shut.path("kind").asText()).isEqualTo("WARN");
        assertThat(shut.path("title").asText()).isEqualTo("كانت وحدة رئيسية، ولم تعد نشطة في الموارد البشرية");
        assertThat(shut.path("hrState").asText()).isEqualTo("مغلقة");
        UUID local = org("MUCLOCAL", b);
        JsonNode l = card(local);
        assertThat(l.path("kind").asText()).isEqualTo("SUB");
        assertThat(l.path("hrState").asText()).isEqualTo("محلية — لا رقم لها");
        UUID astray = unit("ASTRAY", a, 6, "INNER", true);
        JsonNode s = card(astray);
        assertThat(s.path("kind").asText()).isEqualTo("WARN");
        assertThat(s.path("title").asText()).isEqualTo("الهيكل يضعها تحت «وحدة MAIN»، والموارد البشرية تشير إلى غيرها");
    }

    @Test
    @DisplayName("MUC-4 the system administrator's only; an unknown unit is not found")
    void whoMaySeeIt() {
        assertThat(login("mucviewer").get("/organizations/" + main + "/main-unit").status()).isEqualTo(403);
        assertThat(login("mucadmin").get("/organizations/" + UUID.randomUUID() + "/main-unit").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("MUC-5 fifty rows first, every one when asked")
    void rows() {
        for (int i = 0; i < 60; i++) {
            unit("N" + i, c, 8, "MAIN", true);
        }
        JsonNode first = card(main);
        assertThat(first.path("below").asInt()).isEqualTo(63);
        assertThat(first.path("units")).hasSize(50);
        assertThat(login("mucadmin").get("/organizations/" + main + "/main-unit?all=true").body().path("units")).hasSize(63);
    }

    @Test
    @DisplayName("MUC-6 units are here and HR says nothing of them: a main unit is found by name or number, declared and taken back; HR's word wins (ADR-136)")
    void declaredHere() {
        UUID head = org("MUCHEAD", null);
        UUID part = org("MUCPART", head);
        UUID deep = org("MUCDEEP", part);
        Api admin = login("mucadmin");
        JsonNode before = card(part);
        assertThat(before.path("kind").asText()).isEqualTo("WARN");
        assertThat(before.path("canDeclare").asBoolean()).isTrue();

        String code = jdbc.sql("select code from organization where id = :id").param("id", part).query(String.class).single();
        JsonNode found = admin.get("/organizations/main-units?q=" + code).body();
        assertThat(found.path("found")).hasSize(1);
        assertThat(found.path("found").get(0).path("main").asBoolean()).as("it is here, and not a main unit").isFalse();
        assertThat(admin.get("/organizations/main-units?q=" + "no-such-" + sfx).body().path("found")).isEmpty();

        assertThat(admin.put("/organizations/" + part + "/main-unit", java.util.Map.of("main", true, "reason", "")).status()).as("a reason").isEqualTo(400);
        Res said = admin.put("/organizations/" + part + "/main-unit", java.util.Map.of("main", true, "reason", "وحدة رئيسية حسب الهيكل"));
        assertThat(said.status()).as(said.toString()).isEqualTo(200);
        assertThat(said.body().path("kind").asText()).isEqualTo("MAIN");
        assertThat(said.body().path("declared").asBoolean()).isTrue();
        assertThat(card(deep).path("main").path("id").asText()).as("what is below it belongs to it").isEqualTo(part.toString());
        assertThat(admin.get("/organizations/main-units").body().path("found").findValuesAsText("id")).contains(part.toString(), main.toString());
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'MAIN_UNIT_DECLARED' and entity_id = :id").param("id", part.toString()).query(Long.class).single()).isEqualTo(1);

        // where HR has spoken nothing is declared here; and once HR speaks, what was declared here no longer counts
        assertThat(admin.put("/organizations/" + a + "/main-unit", java.util.Map.of("main", true, "reason", "تجربة")).status()).isEqualTo(400);
        assertThat(card(a).path("canDeclare").asBoolean()).isFalse();
        UUID later = org("MUCLATER", main);
        assertThat(admin.put("/organizations/" + later + "/main-unit", java.util.Map.of("main", true, "reason", "تجربة")).status()).isEqualTo(200);
        tx.executeWithoutResult(t -> {
            jdbc.sql("select set_config('tmrkz.hr_projection', 'on', true)").query().singleRow();
            jdbc.sql("update organization set source = 'HR', source_external_id = :e where id = :id").param("e", ext("LATER")).param("id", later).update();
        });
        jdbc.sql("insert into hr_unit(snapshot_id, external_id, name, level, active, main_external_id, is_main) values (:s, :e, 'لاحقة', 5, true, :m, false)")
                .param("s", snapshot).param("e", ext("LATER")).param("m", ext("MAIN")).update();
        assertThat(card(later).path("kind").asText()).as("HR says it belongs to MAIN").isEqualTo("SUB");

        assertThat(admin.put("/organizations/" + part + "/main-unit", java.util.Map.of("main", false, "reason", "حُددت بالخطأ")).status()).isEqualTo(200);
        assertThat(card(deep).path("kind").asText()).isEqualTo("WARN");
        assertThat(login("mucviewer").put("/organizations/" + part + "/main-unit", java.util.Map.of("main", true, "reason", "تجربة")).status()).isEqualTo(403);
        assertThat(login("mucviewer").get("/organizations/main-units").status()).isEqualTo(403);
    }
}
