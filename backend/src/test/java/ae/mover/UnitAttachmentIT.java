package ae.mover;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.org.UnitAttachments;

/** «إلحاق الوحدات» (owner, 29 Dec 2026; ADR-146): who attaches, what each side sees, what it never changes, and its end. */
class UnitAttachmentIT extends IntegrationTest {

    @Autowired
    UnitAttachments attachments;

    UUID root, orgA, orgA1, orgA1x, orgB, orgB1, orgC;
    String access, viewer;

    @BeforeEach
    void fixtures() {
        root = org("ROOT", null);
        orgA = org("A", root);
        orgA1 = org("A1", orgA);
        orgA1x = org("A1X", orgA1);
        orgB = org("B", root);
        orgB1 = org("B1", orgB);
        orgC = org("C", root);
        access = role("ATMGR", "ORGANIZATION", "MANAGE_ACCESS", "VIEW");
        viewer = role("ATVIEW", "ORGANIZATION", "VIEW");
        person("ma", access, orgA);
        person("mb", access, orgB);
        person("vb", viewer, orgB);
        // the alerts go to the unit's operations approver
        jdbc.sql("""
                insert into role_def(code, name, permissions, scope, summary_only, sort_order)
                values ('UNIT_OPERATIONS_APPROVER', 'معتمد عمليات الوحدة', '{VIEW,REVIEW}', 'ORGANIZATION', false, 9) on conflict (code) do nothing""").update();
        person("opa", "UNIT_OPERATIONS_APPROVER", orgA);
        person("opb", "UNIT_OPERATIONS_APPROVER", orgB);
    }

    private static Map<String, Object> to(UUID host, Boolean subs, LocalDate ends) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hostId", host == null ? null : host.toString());
        m.put("includeDescendants", subs);
        m.put("endsOn", ends == null ? null : ends.toString());
        m.put("note", "أمر إداري");
        return m;
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Dubai"));
    }

    private UUID attached(UUID unit, UUID host, boolean subs, LocalDate ends) {
        Res r = login("ma").post("/organizations/" + unit + "/attachments", to(host, subs, ends));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        return UUID.fromString(r.body().path("id").asText());
    }

    private JsonNode page(String who, UUID org) {
        Res r = login(who).get("/organizations/" + org + "/attachments");
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        return r.body();
    }

    private long told(String who, String text) {
        return jdbc.sql("select count(*) from notification n join person p on p.id = n.person_id where p.username = :u and n.kind = 'UNIT_ATTACHMENT' and position(:t in n.title || n.body) > 0")
                .param("u", who + "-" + sfx).param("t", text).query(Long.class).single();
    }

    @Test
    @DisplayName("AT-1: the unit's own manager attaches it at once; both sides and the main unit see it, and nothing else changes")
    void attach() {
        long grants = jdbc.sql("select count(*) from membership").query(Long.class).single();
        UUID id = attached(orgA1, orgB, true, null);

        JsonNode own = page("ma", orgA1).path("out").path(0);
        assertThat(own.path("host").path("id").asText()).isEqualTo(orgB.toString());
        assertThat(own.path("subUnits").asInt()).isEqualTo(1);
        assertThat(own.path("canChange").asBoolean()).isTrue();
        assertThat(page("ma", orgA1x).path("out").path(0).path("unit").path("id").asText()).as("a sub-unit is with its unit").isEqualTo(orgA1.toString());
        assertThat(page("ma", orgA).path("below").path(0).path("id").asText()).as("the main unit knows where its unit is").isEqualTo(id.toString());

        JsonNode host = page("vb", orgB);
        assertThat(host.path("canAttach").asBoolean()).isFalse();
        JsonNode in = host.path("in").path(0);
        assertThat(in.path("unit").path("id").asText()).isEqualTo(orgA1.toString());
        assertThat(in.path("canChange").asBoolean()).isFalse();
        assertThat(in.path("by").isNull()).as("the other side's people are not named").isTrue();
        assertThat(told("opb", "أُلحقت بكم وحدة")).isEqualTo(1);
        assertThat(told("opa", "أُلحقت وحدتكم")).isEqualTo(1);

        assertThat(jdbc.sql("select parent_id from organization where id = :i").param("i", orgA1).query(UUID.class).single()).isEqualTo(orgA);
        assertThat(jdbc.sql("select count(*) from membership").query(Long.class).single()).isEqualTo(grants);
        assertThat(login("vb").get("/organizations/" + orgA1).status()).as("the attachment opens nothing of the unit").isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'UNIT_ATTACHED' and entity_id = :e").param("e", orgA1.toString()).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("AT-2: refused without the right over the unit, inside one chain, twice to the same host, without choosing the sub-units; several hosts are allowed")
    void refusals() {
        String url = "/organizations/" + orgA1 + "/attachments";
        assertThat(login("mb").post(url, to(orgB, true, null)).status()).as("the host does not take a unit").isEqualTo(403);
        assertThat(login("vb").post("/organizations/" + orgB1 + "/attachments", to(orgA, true, null)).status()).isEqualTo(403);
        Api a = login("ma");
        assertThat(a.post(url, to(orgA, true, null)).status()).as("its own chain").isEqualTo(400);
        assertThat(a.post(url, to(orgA1x, true, null)).status()).isEqualTo(400);
        assertThat(a.post(url, to(orgA1, true, null)).status()).isEqualTo(400);
        assertThat(a.post(url, to(orgB, null, null)).status()).isEqualTo(400);
        assertThat(a.post(url, to(null, true, null)).status()).isEqualTo(400);
        assertThat(a.post(url, to(orgB, true, today().minusDays(1))).status()).isEqualTo(400);
        attached(orgA1, orgB, false, today());
        Res again = a.post(url, to(orgB, true, null));
        assertThat(again.status()).isEqualTo(400);
        assertThat(String.valueOf(again.body())).contains("ملحقة");
        Res nobody = a.post(url, to(orgC, false, null));
        assertThat(nobody.body().path("hostTold").asBoolean(true)).as("a host nobody answers for: said, not passed over").isFalse();
        assertThat(page("ma", orgA1).path("out")).hasSize(2);
        assertThat(page("ma", orgA1x).path("out")).as("the unit alone: its sub-unit is not attached").isEmpty();

        UUID id = UUID.fromString(page("ma", orgA1).path("out").path(0).path("id").asText());
        assertThat(login("mb").post("/unit-attachments/" + id + "/end", Map.of("reason", "لا نريدها")).status()).isEqualTo(403);
        assertThat(login("mb").put("/unit-attachments/" + id, to(null, true, null)).status()).isEqualTo(403);
    }

    private JsonNode hostsFor(String who, UUID unit, String query) {
        Res r = login(who).get("/organizations/" + unit + "/attachment-hosts" + query);
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(200);
        return r.body();
    }

    @Test
    @DisplayName("AT-3: the host is found by name or from the tree, outside the manager's own units; its own chain is marked; only for the unit's access manager")
    void hosts() {
        assertThat(login("vb").get("/organizations/" + orgA1 + "/attachment-hosts").status()).isEqualTo(403);
        assertThat(login("mb").get("/organizations/" + orgA1 + "/attachment-hosts").status()).isEqualTo(403);
        jdbc.sql("update organization set name = 'مستضيفة ' || :s where id in (:a, :b)").param("s", sfx).param("a", orgB1).param("b", orgA).update();
        JsonNode found = hostsFor("ma", orgA1, "?q=" + java.net.URLEncoder.encode("مستضيفة " + sfx, java.nio.charset.StandardCharsets.UTF_8));
        assertThat(found).hasSize(2);
        for (JsonNode h : found) {
            assertThat(h.path("own").asBoolean()).isEqualTo(h.path("id").asText().equals(orgA.toString()));
        }
        assertThat(hostsFor("ma", orgA1, "?q=x")).isEmpty();
        assertThat(hostsFor("ma", orgA1, "")).as("the tree starts somewhere").isNotEmpty();
        assertThat(hostsFor("ma", orgA1, "?parent=" + orgB).findValuesAsText("id")).containsExactly(orgB1.toString());
        assertThat(hostsFor("ma", orgA1, "?parent=" + root).findValuesAsText("id")).contains(orgA.toString(), orgB.toString(), orgC.toString());
    }

    @Test
    @DisplayName("AT-6: «مدير صلاحيات الوحدة» is enough, whatever separate rights his grant carries")
    void managerIsEnough() {
        jdbc.sql("update membership set access_rights = '{LOOKUP}' where person_id = (select id from person where username = :u)").param("u", "ma-" + sfx).update();
        attached(orgA1, orgB, false, null);
        assertThat(page("ma", orgA1).path("canAttach").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("AT-4: changed and ended by the unit's side with a reason; the record stays")
    void changeAndEnd() {
        UUID id = attached(orgA1, orgB, false, null);
        Api a = login("ma");
        assertThat(a.put("/unit-attachments/" + id, to(null, true, today().plusDays(30))).status()).isEqualTo(204);
        assertThat(page("vb", orgB).path("in").path(0).path("daysLeft").asInt()).isEqualTo(30);
        assertThat(told("opb", "عُدّل إلحاق")).isEqualTo(1);
        assertThat(a.post("/unit-attachments/" + id + "/end", Map.of("reason", "انتهت المهمة")).status()).isEqualTo(204);
        assertThat(a.post("/unit-attachments/" + id + "/end", Map.of("reason", "مرة ثانية")).status()).isEqualTo(400);
        assertThat(page("vb", orgB).path("in")).isEmpty();
        JsonNode was = page("ma", orgA1).path("ended").path(0);
        assertThat(was.path("endReason").asText()).isEqualTo("انتهت المهمة");
        assertThat(was.path("endedBy").asText()).isEqualTo("شخص ma");
        UUID again = attached(orgA1, orgB, true, null);
        assertThat(a.post("/unit-attachments/" + again + "/end", Map.of()).status()).as("no reason is asked for").isEqualTo(204);
    }

    @Test
    @DisplayName("AT-5: the coming end is announced once; past its last day, or with a stopped unit, it ends by itself")
    void time() {
        UUID near = attached(orgA1, orgB, false, today().plusDays(7));
        UUID far = attached(orgA1, orgC, false, today().plusDays(8));
        attachments.tick();
        assertThat(told("opb", "يقترب من نهايته")).as("a week-long one, on its first day").isZero();
        jdbc.sql("update unit_attachment set created_at = created_at - interval '40 days' where id in (:a, :b)").param("a", near).param("b", far).update();
        attachments.tick();
        attachments.tick();
        assertThat(told("opb", "يقترب من نهايته")).isEqualTo(1);
        assertThat(told("opa", "يقترب من نهايته")).as("the one with eight days left waits").isEqualTo(1);

        assertThat(login("ma").put("/unit-attachments/" + near, to(null, false, today().plusDays(5))).status()).isEqualTo(204);
        attachments.tick();
        assertThat(told("opb", "يقترب من نهايته")).as("a new end is announced again").isEqualTo(2);

        jdbc.sql("update unit_attachment set ends_on = :d where id = :i").param("d", today()).param("i", near).update();
        attachments.tick();
        assertThat(page("vb", orgB).path("in")).as("its last day still counts").hasSize(1);
        jdbc.sql("update unit_attachment set ends_on = :d where id = :i").param("d", today().minusDays(1)).param("i", near).update();
        assertThat(page("vb", orgB).path("in")).as("over before the tick reaches it").isEmpty();
        attached(orgA1, orgB, false, null);
        assertThat(jdbc.sql("select end_reason from unit_attachment where id = :i").param("i", near).query(String.class).single()).isEqualTo("انتهت المدة المحددة");

        jdbc.sql("update organization set status = 'RETIRED' where id = :o").param("o", orgC).update();
        attachments.tick();
        assertThat(jdbc.sql("select end_reason from unit_attachment where id = :i").param("i", far).query(String.class).single()).isEqualTo("أُوقفت إحدى الوحدتين");
        assertThat(List.of(jdbc.sql("select count(*) from unit_attachment where unit_id = :u").param("u", orgA1).query(Long.class).single())).containsExactly(3L);
    }
}
