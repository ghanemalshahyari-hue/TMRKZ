package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.common.ApiException;
import ae.mover.security.DirectoryProfile;
import ae.mover.security.IdentityService;
import ae.mover.security.OidcClient;

/**
 * «إضافة مستخدم» in one step (owner, 16 Dec 2026; ADR-133): the same way for an ordinary user, an access manager and a system
 * administrator; nothing is given that the older paths would refuse, and a refusal leaves nobody half added.
 */
class NewUserIT extends IntegrationTest {

    private static final String REALM = "http://idp.test/realms/tmrkz";
    private static final String DIRECTORY = "urn:tmrkz:directory";

    @Autowired
    IdentityService identities;

    UUID root, orgA, orgA1, orgB;
    String viewer;
    Api admin, mgr;

    @BeforeEach
    void fixtures() {
        jdbc.sql("update hr_source set enabled = false").update();
        root = org("ROOT", null);
        orgA = org("A", root);
        orgA1 = org("A1", orgA);
        orgB = org("B", root);
        viewer = role("VIEWER", "ORGANIZATION", "VIEW");
        String mgrRole = role("ACCMGR", "ORGANIZATION", "MANAGE_ACCESS", "VIEW");
        jdbc.sql("update role_def set grantable_roles = string_to_array(:g, ',') where code = :c").param("g", viewer).param("c", mgrRole).update();
        person("admin", "SYSTEM_ADMIN", root);
        person("mgr", mgrRole, orgA);
        admin = login("admin");
        mgr = login("mgr");
    }

    private Res add(Api a, String userId, String role, UUID org, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", userId);
        m.put("displayName", "مستخدم " + userId);
        m.put("roleCode", role);
        m.put("organizationId", org == null ? null : org.toString());
        m.put("reason", reason);
        return a.post("/access/new-user", m);
    }

    private long people(String login) {
        return jdbc.sql("select count(*) from person where username = :l").param("l", login).query(Long.class).single();
    }

    private long current(UUID person, String role) {
        return jdbc.sql("""
                select count(*) from membership where person_id = :p and role_code = :r
                  and valid_from <= now() and (valid_to is null or valid_to > now())""").param("p", person).param("r", role).query(Long.class).single();
    }

    private UUID signIn(String issuer, String subject, String login, String number) {
        return identities.resolve(new OidcClient.Identity(issuer, subject, login, "دخول " + login, login, Instant.now(), null, "LOGIN", "/", null,
                false, new DirectoryProfile(number, null, null, null, null, null, true)));
    }

    @Test
    @DisplayName("NU-1: an access manager adds a person who never signed in, with the role and the unit, in one call")
    void managerAddsUser() {
        String login = "nu1" + sfx;
        Res r = add(mgr, "CORP\\" + login.toUpperCase(), viewer, orgA, null);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        UUID person = UUID.fromString(r.body().path("personId").asText());
        assertThat(r.body().path("roleCode").asText()).isEqualTo(viewer);
        assertThat(r.body().path("key").asText()).as("what the matrix finds the row by").isEqualTo(login);
        assertThat(current(person, viewer)).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from unit_member where person_id = :p and organization_id = :o and ended_at is null").param("p", person)
                .param("o", orgA).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                select t.include_descendants from membership m join membership_scope_target t on t.membership_id = m.id
                where m.person_id = :p and m.role_code = :r""").param("p", person).param("r", viewer).query(Boolean.class).single())
                .as("the units below are included unless said otherwise").isTrue();

        // the same role again in the same unit says so and changes nothing
        Res again = add(mgr, login, viewer, orgA, null);
        assertThat(again.status()).isEqualTo(400);
        assertThat(again.body().path("message").asText()).contains("بالفعل");
        assertThat(current(person, viewer)).isEqualTo(1);

        // no role: an account in the unit, with nothing granted
        Res bare = add(mgr, "nu1b" + sfx, null, orgA, null);
        assertThat(bare.status()).as(bare.toString()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from membership where person_id = cast(:p as uuid)").param("p", bare.body().path("personId").asText())
                .query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("NU-2: what a manager may not give is refused and leaves nobody behind; the screen's lock says the same")
    void refusalLeavesNobody() {
        assertThat(add(mgr, "nu2a" + sfx, "SYSTEM_ADMIN", orgA, "أحتاجه").status()).isEqualTo(403);
        assertThat(add(mgr, "nu2b" + sfx, viewer, orgB, null).status()).as("another branch").isIn(403, 404);
        assertThat(add(mgr, "nu2c" + sfx, "FINAL_APPROVER", orgA, null).status()).as("a final role is the global manager's").isIn(400, 403);
        assertThat(add(mgr, "nu2d" + sfx, viewer, null, null).status()).as("no unit").isEqualTo(400);
        assertThat(add(admin, "nu2e" + sfx, "SYSTEM_ADMIN", null, " ").status()).as("an administrator needs a reason").isEqualTo(400);
        for (String l : new String[] {"nu2a", "nu2b", "nu2c", "nu2d", "nu2e"}) {
            assertThat(people(l + sfx)).as(l).isZero();
        }
        JsonNode roles = mgr.get("/access/new-user/options?organizationId=" + orgA).body().path("roles");
        for (JsonNode r : roles) {
            if (r.path("code").asText().equals("SYSTEM_ADMIN")) {
                assertThat(r.path("lock").asText()).as("locked with its reason").isNotBlank();
            }
            if (r.path("code").asText().equals(viewer)) {
                assertThat(r.path("lock").isNull()).as("may be given").isTrue();
            }
        }
        assertThat(mgr.get("/access/new-user/options?organizationId=" + orgB).status()).isEqualTo(404);
        person("plain", viewer, orgA);
        assertThat(login("plain").get("/access/new-user/search?q=ab").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("NU-3: a system administrator is added the same way, before the first sign-in, with a reason; the first sign-in under that User ID is theirs")
    void administratorLikeAnyUser() {
        String login = "nu3" + sfx;
        Res r = add(admin, login, "SYSTEM_ADMIN", null, "مدير نظام ثانٍ");
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        UUID person = UUID.fromString(r.body().path("personId").asText());
        assertThat(current(person, "SYSTEM_ADMIN")).isEqualTo(1);
        Map<String, Object> seen = jdbc.sql("""
                select reason, detail::text as detail from audit_event where action = 'ADMIN_GRANTED' and entity_id = :p""")
                .param("p", person.toString()).query().singleRow();
        assertThat(seen.get("reason")).isEqualTo("مدير نظام ثانٍ");
        assertThat((String) seen.get("detail")).as("says that nobody could be asked about the User ID").contains("ADD_USER").contains("FIRST_SIGN_IN");
        assertThat(add(admin, login, "SYSTEM_ADMIN", null, "مرة ثانية").status()).as("already one").isIn(400, 409);

        assertThat(signIn(DIRECTORY, "dir-" + login, login, "N" + sfx)).isEqualTo(person);
        JsonNode list = admin.get("/administrators").body();
        assertThat(list.toString()).contains(person.toString());
    }

    @Test
    @DisplayName("NU-4: after the first manual sign-in the automatic one reaches the same person; a second account of the same source does not")
    void bothWaysIn() {
        String login = "nu4" + sfx;
        UUID person = UUID.fromString(add(mgr, login, viewer, orgA, null).body().path("personId").asText());
        assertThat(signIn(DIRECTORY, "dir-" + login, login, "M" + sfx)).isEqualTo(person);
        assertThat(jdbc.sql("select employee_no from person where id = :p").param("p", person).query(String.class).single())
                .as("the directory's number replaced USER-login").isEqualTo("M" + sfx);
        assertThat(signIn(REALM, "kc-" + login, login, "M" + sfx)).as("the identity provider reaches the same person").isEqualTo(person);
        assertThat(people(login)).isEqualTo(1);
        // the login given later to somebody else in the same directory is not let into this account
        assertThatThrownBy(() -> signIn(DIRECTORY, "dir-other-" + login, login, "X" + sfx)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> signIn(REALM, "kc-other-" + login, login, "X" + sfx)).isInstanceOf(ApiException.class);
    }

    @Test
    @DisplayName("NU-5: a new access manager can do the job its name says: find, add and grant in their unit, and not beyond it")
    void newAccessManagerWorks() {
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order, grantable_roles)
                values ('UNIT_ACCESS_MANAGER', 'مدير صلاحيات الوحدة', array['MANAGE_ACCESS','REVIEW'], 'ORGANIZATION', false, 980, array[:g])
                on conflict (code) do update set permissions = excluded.permissions, grantable_roles = excluded.grantable_roles""")
                .param("g", viewer).update();
        String login = "nu5-" + sfx;
        Res r = add(admin, login, "UNIT_ACCESS_MANAGER", orgA, null);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        UUID person = UUID.fromString(r.body().path("personId").asText());
        assertThat(jdbc.sql("select array_to_string(access_rights, ',') from membership where person_id = :p and valid_to is null").param("p", person)
                .query(String.class).single()).contains("LOOKUP").contains("GRANT").contains("ANNEXED").contains("REVIEW").doesNotContain("DELEGATE");
        UUID signed = signIn(DIRECTORY, "dir-" + login, login, "P" + sfx);
        assertThat(signed).isEqualTo(person);

        Api fresh = login("nu5");
        JsonNode may = fresh.get("/access/new-user/options?organizationId=" + orgA).body();
        assertThat(may.path("canAdd").asBoolean()).as(may.toString()).isTrue();
        assertThat(may.path("canSearch").asBoolean()).isTrue();
        Res below = add(fresh, "nu5b" + sfx, viewer, orgA1, null);
        assertThat(below.status()).as(below.toString()).isEqualTo(200);
        assertThat(current(UUID.fromString(below.body().path("personId").asText()), viewer)).isEqualTo(1);
        assertThat(add(fresh, "nu5c" + sfx, viewer, orgB, null).status()).as("another branch").isIn(403, 404);
        assertThat(add(fresh, "nu5d" + sfx, "UNIT_ACCESS_MANAGER", orgA1, null).status()).as("may not make another manager").isEqualTo(403);
        assertThat(people("nu5c" + sfx) + people("nu5d" + sfx)).isZero();
    }

    @Test
    @DisplayName("NU-6: «مشغّل أحداث التمركز» and its permission are gone: not offered, not stored, not accepted (ADR-134)")
    void eventsOperatorIsDeleted() {
        Res options = admin.get("/access/new-user/options?organizationId=" + orgA);
        assertThat(options.status()).as(options.toString()).isEqualTo(200);
        assertThat(options.body().path("roles").toString()).contains("SYSTEM_ADMIN").doesNotContain("STATIONING_EVENTS_OPERATOR", "أحداث");
        assertThat(jdbc.sql("select count(*) from role_def where code = 'STATIONING_EVENTS_OPERATOR' or 'REPLAY_STATIONING_EVENTS' = any(permissions)")
                .query(Long.class).single()).as("no role carries it, «مدير النظام» and «مطور النظام» included").isZero();
        assertThat(jdbc.sql("select count(*) from access_policy_version where roles::text like '%STATIONING_EVENTS%'").query(Long.class).single())
                .as("no policy version can bring it back").isZero();
        assertThat(add(admin, "nu6" + sfx, "STATIONING_EVENTS_OPERATOR", orgA, "تجربة").status()).isEqualTo(400);
        assertThat(people("nu6" + sfx)).isZero();
        assertThat(ae.mover.access.Permission.parse("REPLAY_STATIONING_EVENTS")).isEmpty();
    }

    @Test
    @DisplayName("NU-7: a title and dates go with a role in a unit, as the units page gave them; not with an administrator or without a role (ADR-136)")
    void titleAndDates() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", "nu7" + sfx);
        m.put("roleCode", viewer);
        m.put("organizationId", orgA.toString());
        m.put("positionTitle", " ضابط مناوب ");
        m.put("validFrom", "2026-01-01T00:00:00Z");
        m.put("validTo", "2099-01-01T00:00:00Z");
        Res r = admin.post("/access/new-user", m);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        Map<String, Object> held = jdbc.sql("select position_title, valid_from::date::text as f, valid_to::date::text as t from membership where person_id = cast(:p as uuid)")
                .param("p", r.body().path("personId").asText()).query().singleRow();
        assertThat(held).containsEntry("position_title", "ضابط مناوب").containsEntry("f", "2026-01-01").containsEntry("t", "2099-01-01");

        m.put("userId", "nu7b" + sfx);
        m.put("validTo", "2025-01-01T00:00:00Z");
        assertThat(admin.post("/access/new-user", m).status()).as("the end is before the start").isEqualTo(400);
        m.put("validTo", "2099-01-01T00:00:00Z");
        m.put("roleCode", null);
        assertThat(admin.post("/access/new-user", m).status()).as("dates of no role").isEqualTo(400);
        m.put("roleCode", "SYSTEM_ADMIN");
        m.put("reason", "مدير نظام للاختبار");
        assertThat(admin.post("/access/new-user", m).status()).isEqualTo(400);
        assertThat(people("nu7b" + sfx)).as("nobody half added").isZero();
    }

    @Test
    @DisplayName("NU-8: an HR source that is switched on and does not answer keeps nobody from being added (ADR-136)")
    void hrDoesNotAnswer() {
        UUID source = jdbc.sql("select id from hr_source order by created_at limit 1").query(UUID.class).optional().orElse(null);
        boolean made = source == null;
        if (made) {
            source = UUID.randomUUID();
            jdbc.sql("insert into hr_source(id, name) values (:id, :n)").param("id", source).param("n", "مصدر متوقف " + sfx).update();
        }
        Map<String, Object> before = jdbc.sql("select enabled, settings_ciphertext, settings_key_id from hr_source where id = :id").param("id", source).query().singleRow();
        UUID mapping = jdbc.sql("select id from hr_mapping_version where source_id = :s and status = 'PUBLISHED'").param("s", source).query(UUID.class).optional().orElse(null);
        UUID added = mapping == null ? UUID.randomUUID() : null;
        if (added != null) {
            jdbc.sql("insert into hr_mapping_version(id, source_id, version, status, fields, active_rules) values (:id, :s, 9901, 'PUBLISHED', '{}', '{}')")
                    .param("id", added).param("s", source).update();
        }
        jdbc.sql("update hr_source set enabled = true, settings_ciphertext = 'not-readable', settings_key_id = 'other' where id = :id").param("id", source).update();
        try {
            Res found = admin.get("/access/new-user/search?deep=true&q=nu8" + sfx);
            assertThat(found.body().path("login").path("userId").asText()).as(found.toString()).isEqualTo("nu8" + sfx);
            Res r = add(admin, "nu8" + sfx, viewer, orgA, null);
            assertThat(r.status()).as(r.toString()).isEqualTo(200);
            assertThat(people("nu8" + sfx)).isEqualTo(1);
        } finally {
            jdbc.sql("update hr_source set enabled = :e, settings_ciphertext = :c, settings_key_id = :k where id = :id").param("e", before.get("enabled"))
                    .param("c", before.get("settings_ciphertext")).param("k", before.get("settings_key_id")).param("id", source).update();
            if (added != null) jdbc.sql("delete from hr_mapping_version where id = :id").param("id", added).update();
            if (made) jdbc.sql("delete from hr_source where id = :id").param("id", source).update();
        }
    }
}
