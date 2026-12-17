package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «تعديل الصلاحيات» (owner, 17 Dec 2026; ADR-136): one permission of a person becomes another, moves to another unit, gets an end or is
 * taken back, from the units page and from «مديرو النظام», by the rules every grant follows. Fictional data only.
 */
class PersonRolesIT extends IntegrationTest {

    UUID root, orgA, orgA1, orgB, ali;
    String viewer, editor;
    Api admin, mgr;

    @BeforeEach
    void fixtures() {
        jdbc.sql("update hr_source set enabled = false").update();
        root = org("ROOT", null);
        orgA = org("A", root);
        orgA1 = org("A1", orgA);
        orgB = org("B", root);
        viewer = role("VIEWER", "ORGANIZATION", "VIEW");
        editor = role("EDITOR", "ORGANIZATION", "VIEW", "EDIT");
        String mgrRole = role("ACCMGR", "ORGANIZATION", "MANAGE_ACCESS", "VIEW");
        jdbc.sql("update role_def set grantable_roles = string_to_array(:g, ',') where code = :c").param("g", viewer).param("c", mgrRole).update();
        person("admin", "SYSTEM_ADMIN", root);
        person("mgr", mgrRole, orgA);
        ali = person("ali", viewer, orgA);
        admin = login("admin");
        mgr = login("mgr");
    }

    private JsonNode grants(Api a, UUID person, UUID org) {
        Res r = a.get("/access/people/" + person + "/roles" + (org == null ? "" : "?organizationId=" + org));
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body().path("grants");
    }

    private Map<String, Object> to(String role, UUID org, String validTo) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("roleCode", role);
        m.put("organizationId", org == null ? null : org.toString());
        m.put("validTo", validTo);
        m.put("reason", "تعديل للاختبار");
        return m;
    }

    private long current(UUID person, String role, UUID org) {
        return jdbc.sql("""
                select count(*) from membership where person_id = :p and role_code = :r and (cast(:o as uuid) is null or organization_id = :o)
                  and valid_from <= clock_timestamp() and (valid_to is null or valid_to > clock_timestamp())""")
                .param("p", person).param("r", role).param("o", org).query(Long.class).single();
    }

    @Test
    @DisplayName("PR-1: another role, another unit and another end, each in one step; the old one ends and both are in the audit log")
    void changesRoleUnitAndEnd() {
        JsonNode held = grants(admin, ali, null);
        assertThat(held).hasSize(1);
        assertThat(held.get(0).path("lock").isNull()).isTrue();
        String id = held.get(0).path("id").asText();

        assertThat(admin.post("/access/grants/" + id + "/change", to(viewer, null, null)).status()).as("nothing changed").isEqualTo(400);
        Map<String, Object> silent = to(editor, null, null);
        silent.put("reason", "");
        assertThat(admin.post("/access/grants/" + id + "/change", silent).status()).as("a reason is asked").isEqualTo(400);

        Res r = admin.post("/access/grants/" + id + "/change", to(editor, null, "2099-01-01T00:00:00Z"));
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        assertThat(current(ali, viewer, null)).isZero();
        assertThat(current(ali, editor, orgA)).as("over the same unit").isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :p and action in ('MEMBERSHIP_ENDED', 'MEMBERSHIP_CREATED')").param("p", ali.toString())
                .query(Long.class).single()).isGreaterThanOrEqualTo(2);

        JsonNode now = grants(admin, ali, null);
        assertThat(now).hasSize(1);
        assertThat(now.get(0).path("validTo").asText()).startsWith("2099-01-01");
        Res moved = admin.post("/access/grants/" + now.get(0).path("id").asText() + "/change", to(editor, orgB, null));
        assertThat(moved.status()).as(moved.toString()).isEqualTo(200);
        assertThat(current(ali, editor, orgA)).isZero();
        assertThat(current(ali, editor, orgB)).isEqualTo(1);

        Map<String, Object> out = new LinkedHashMap<>(Map.of("remove", true, "reason", "انتهت الحاجة"));
        assertThat(admin.post("/access/grants/" + grants(admin, ali, null).get(0).path("id").asText() + "/change", out).status()).isEqualTo(200);
        assertThat(grants(admin, ali, null)).isEmpty();
        assertThat(admin.post("/access/grants/" + id + "/change", out).status()).as("already ended").isEqualTo(400);
    }

    @Test
    @DisplayName("PR-2: an administrator becomes an ordinary user and back; not oneself, not a platform account's lasting role")
    void administrators() {
        UUID second = person("second", "SYSTEM_ADMIN", root);
        String id = grants(admin, second, null).get(0).path("id").asText();
        assertThat(admin.post("/access/grants/" + id + "/change", to(viewer, null, null)).status()).as("a unit is needed now").isEqualTo(400);
        assertThat(current(second, "SYSTEM_ADMIN", null)).as("nothing half done").isEqualTo(1);
        assertThat(admin.post("/access/grants/" + id + "/change", to(viewer, orgA, null)).status()).isEqualTo(200);
        assertThat(current(second, "SYSTEM_ADMIN", null)).isZero();
        assertThat(current(second, viewer, orgA)).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'ADMIN_REVOKED' and entity_id = :p").param("p", second.toString()).query(Long.class).single()).isEqualTo(1);

        String back = grants(admin, second, null).get(0).path("id").asText();
        assertThat(admin.post("/access/grants/" + back + "/change", to("SYSTEM_ADMIN", null, null)).status()).isEqualTo(200);
        assertThat(current(second, "SYSTEM_ADMIN", null)).isEqualTo(1);
        assertThat(current(second, viewer, null)).isZero();
        String dev = grants(admin, second, null).get(0).path("id").asText();
        assertThat(admin.post("/access/grants/" + dev + "/change", to("DEVELOPER", null, null)).status()).as("only a developer makes a developer").isEqualTo(403);
        assertThat(current(second, "SYSTEM_ADMIN", null)).isEqualTo(1);

        UUID me = jdbc.sql("select id from person where username = :u").param("u", "admin-" + sfx).query(UUID.class).optional()
                .orElseGet(() -> UUID.fromString(admin.get("/me").body().path("person").path("id").asText(admin.get("/me").body().path("id").asText())));
        JsonNode own = grants(admin, me, null).get(0);
        assertThat(own.path("lock").asText()).contains("حسابك");
        assertThat(admin.post("/access/grants/" + own.path("id").asText() + "/change", to(viewer, orgA, null)).status()).isEqualTo(403);

        UUID platform = UUID.randomUUID();
        jdbc.sql("insert into person(id, employee_no, display_name, source) values (:id, :e, 'حساب منصة', 'LOCAL')").param("id", platform).param("e", "PLATFORM-x" + sfx).update();
        membership(platform, "SYSTEM_ADMIN", root, null);
        JsonNode fixed = grants(admin, platform, null).get(0);
        assertThat(fixed.path("lock").asText()).contains("ثابتة");
        assertThat(admin.post("/access/grants/" + fixed.path("id").asText() + "/change", Map.of("remove", true, "reason", "تجربة")).status()).isEqualTo(403);
        assertThat(current(platform, "SYSTEM_ADMIN", null)).isEqualTo(1);
        jdbc.sql("update membership set valid_to = now() where person_id = :p").param("p", platform).update();
    }

    @Test
    @DisplayName("PR-3: an access manager changes what they could have given, in their own units, and nothing else")
    void scopedManager() {
        JsonNode held = grants(mgr, ali, orgA);
        assertThat(held).hasSize(1);
        String id = held.get(0).path("id").asText();
        assertThat(mgr.post("/access/grants/" + id + "/change", to(editor, null, null)).status()).as("a role they may not give").isEqualTo(403);
        assertThat(mgr.post("/access/grants/" + id + "/change", to(viewer, orgB, null)).status()).as("a unit outside theirs").isIn(403, 404);
        assertThat(mgr.post("/access/grants/" + id + "/change", to("SYSTEM_ADMIN", null, null)).status()).isEqualTo(403);
        assertThat(current(ali, viewer, orgA)).as("nothing lost on a refusal").isEqualTo(1);
        assertThat(mgr.post("/access/grants/" + id + "/change", to(viewer, orgA1, null)).status()).isEqualTo(200);
        assertThat(current(ali, viewer, orgA1)).isEqualTo(1);
        UUID far = person("far", viewer, orgB);
        assertThat(mgr.get("/access/people/" + far + "/roles?organizationId=" + orgB).status()).isEqualTo(404);
        String theirs = grants(admin, far, null).get(0).path("id").asText();
        assertThat(mgr.post("/access/grants/" + theirs + "/change", Map.of("remove", true, "reason", "تجربة")).status()).isEqualTo(404);
    }
}
