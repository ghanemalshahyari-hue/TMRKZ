package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «إدارة الطلبات» (owner, 28 Dec 2026; ADR-143): a request waits at a unit, never on a person; an approver added later receives
 * it; and the system administrator directs a stuck step to a unit of the hierarchy, where that unit's approvers decide it.
 */
class RequestDirectionIT extends RestationingTestBase {

    private String sent() {
        String id = create("req", permanent(List.of(sec)));
        Res submitted = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(submitted.status()).as(submitted.toString()).isEqualTo(200);
        return id;
    }

    private JsonNode seen(String id) {
        Res r = login("sysadmin").get("/system/request-health/" + id);
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private Res direct(String who, String id, String step, UUID unit, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("stepId", step);
        body.put("unitId", unit == null ? null : unit.toString());
        body.put("reason", reason);
        return login(who).post("/system/request-health/" + id + "/direct", body);
    }

    private void leave(String who) {
        jdbc.sql("update membership set valid_to = now() where person_id = (select id from person where username = :u)").param("u", who + "-" + sfx).update();
    }

    private boolean myTurn(String who, String id) {
        for (JsonNode r : login(who).get("/restationing-requests").body()) {
            if (r.path("id").asText().equals(id)) {
                return r.path("myTurn").asBoolean();
            }
        }
        return false;
    }

    @Test
    @DisplayName("DIR-1: the level's approver leaves, the request waits at the unit; whoever is appointed there later receives and decides it")
    void laterApproverReceives() {
        String id = sent();
        leave("apSec");
        leave("apDept");
        leave("apTop");
        JsonNode stuck = seen(id);
        assertThat(stuck.path("health").asText()).as(stuck.toString()).isEqualTo("STUCK");
        assertThat(stuck.path("reason").path("code").asText()).isEqualTo("NO_HOLDER");
        assertThat(stuck.path("steps").get(0).path("unit").path("id").asText()).isEqualTo(sec.toString());
        JsonNode listed = login("sysadmin").get("/system/request-health?health=STUCK&limit=200").body();
        assertThat(listed.toString()).as("found by the list too, not only when opened").contains(id);

        person("later", role("RSSEAT2", "ORGANIZATION", "APPROVE_HIERARCHY", "VIEW"), sec);
        assertThat(seen(id).path("health").asText()).isEqualTo("HEALTHY");
        assertThat(myTurn("later", id)).isTrue();
        assertThat(decide("later", id, "APPROVE").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("DIR-2: a stuck stage is directed to another branch's unit; its approver sees and decides it, the rest of the route goes on")
    void directedToAnotherUnit() {
        String id = sent();
        leave("apSec");
        leave("apTop");
        jdbc.sql("update membership set valid_to = now() where person_id = (select id from person where username = :u)").param("u", "apDept-" + sfx).update();
        assertThat(login("apOther").get("/restationing-requests/" + id).status()).as("another branch's request").isEqualTo(404);
        String step = seen(id).path("steps").get(0).path("id").asText();

        JsonNode nobody = login("sysadmin").get("/system/request-health/" + id + "/direction?step=" + step + "&unit=" + top).body();
        assertThat(nobody.path("ok").asBoolean()).as(nobody.toString()).isFalse();
        assertThat(nobody.path("message").asText()).contains("لا يوجد معتمد");
        assertThat(direct("sysadmin", id, step, top, "لا معتمد في القسم").status()).as("nobody there").isEqualTo(400);
        // a unit without an approver of its own is covered by the one above it, as on an ordinary route
        assertThat(login("sysadmin").get("/system/request-health/" + id + "/direction?step=" + step + "&unit=" + otherSec).body().path("ok").asBoolean()).isTrue();
        JsonNode there = login("sysadmin").get("/system/request-health/" + id + "/direction?step=" + step + "&unit=" + other).body();
        assertThat(there.path("ok").asBoolean()).as(there.toString()).isTrue();
        assertThat(there.path("people")).hasSize(1);

        assertThat(direct("req", id, step, other, "محاولة من غير مدير").status()).as("only the administrator").isEqualTo(403);
        assertThat(direct("sysadmin", id, step, other, "لا").status()).as("a reason").isEqualTo(400);
        Res done = direct("sysadmin", id, step, other, "لا معتمد في القسم حالياً");
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(done.body().path("health").asText()).isEqualTo("HEALTHY");
        assertThat(done.body().path("steps").get(0).path("directed").asBoolean()).isTrue();
        assertThat(direct("sysadmin", id, step, other, "مرة أخرى إلى نفسها").status()).isEqualTo(400);

        assertThat(jdbc.sql("select count(*) from notification where kind = 'RESTATIONING_DIRECTED' and link = :l").param("l", "#restationing/" + id)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'RESTATIONING_DIRECTED' and entity_id = :i").param("i", id)
                .query(Long.class).single()).isEqualTo(1);
        JsonNode log = login("apOther").get("/restationing-requests/" + id).body().path("actionLog");
        assertThat(log.toString()).as("the direction is in the request's log; the administrator's reading is not").contains("RESTATIONING_DIRECTED")
                .doesNotContain("SYSTEM_REQUEST_HEALTH_READ");
        assertThat(myTurn("apOther", id)).isTrue();
        assertThat(login("apOther").get("/restationing-requests/" + id).status()).isEqualTo(200);
        assertThat(decide("apOther", id, "APPROVE").status()).isEqualTo(200);
        // the next level stays where it was, and waits there
        JsonNode next = seen(id);
        assertThat(next.path("steps").get(0).path("unit").path("id").asText()).isEqualTo(dept.toString());
        assertThat(next.path("steps").get(0).path("directed").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("DIR-3: directed to the level above, its approver signs both; directed back, the stage is the unit's again; a return and resending keep the direction")
    void upAndBack() {
        String id = sent();
        String step = seen(id).path("steps").get(0).path("id").asText();
        assertThat(direct("sysadmin", id, step, dept, "المعتمد في مهمة خارجية").status()).isEqualTo(200);
        assertThat(myTurn("apSec", id)).as("no longer at the section").isFalse();
        assertThat(direct("sysadmin", id, step, null, "عاد المعتمد إلى عمله").status()).isEqualTo(200);
        assertThat(myTurn("apSec", id)).isTrue();
        assertThat(myTurn("apDept", id)).isFalse();

        assertThat(direct("sysadmin", id, step, dept, "المعتمد في مهمة خارجية").status()).isEqualTo(200);
        Res back = login("apDept").post("/restationing-requests/" + id + "/decision", Map.of("decision", "RETURN", "reason", "صحح سبب الطلب"));
        assertThat(back.status()).as(back.toString()).isEqualTo(200);
        assertThat(direct("sysadmin", id, step, other, "وهو عند مقدمه").status()).as("with its requester").isEqualTo(400);
        Res again = login("req").post("/restationing-requests/" + id + "/submit", Map.of("reason", "صُحح السبب"));
        assertThat(again.status()).as(again.toString()).isEqualTo(200);
        assertThat(seen(id).path("steps").get(0).path("unit").path("id").asText()).as("comes back to where it was directed").isEqualTo(dept.toString());
        assertThat(decide("apDept", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("apDept", id, "APPROVE").status()).as("his own level, a decision of its own").isEqualTo(200);
        assertThat(decide("apTop", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("DIR-4: whoever directs a request does not decide it, and nobody directs his own")
    void directorDoesNotDecide() {
        String id = sent();
        String step = seen(id).path("steps").get(0).path("id").asText();
        UUID admin = jdbc.sql("select id from person where username = :u").param("u", "sysadmin-" + sfx).query(UUID.class).single();
        membership(admin, role("RSSEAT3", "ORGANIZATION", "APPROVE_HIERARCHY", "VIEW"), otherSec, null);
        Res self = direct("sysadmin", id, step, otherSec, "إلى جهة أنا معتمدها");
        assertThat(self.status()).as("the only approver there is the one directing").isEqualTo(400);
        person("second", role("RSSEAT4", "ORGANIZATION", "APPROVE_HIERARCHY", "VIEW"), otherSec);
        assertThat(direct("sysadmin", id, step, otherSec, "إلى جهة فيها معتمد آخر").status()).isEqualTo(200);
        Res decided = decide("sysadmin", id, "APPROVE");
        assertThat(decided.status()).isEqualTo(403);
        assertThat(decided.code()).isEqualTo("SEPARATION_OF_DUTIES");
        assertThat(decide("second", id, "APPROVE").status()).isEqualTo(200);

        person("reqAdmin", role("RSREQ2", "ORGANIZATION", "CREATE_RESTATIONING", "VIEW"), sec);
        UUID both = jdbc.sql("select id from person where username = :u").param("u", "reqAdmin-" + sfx).query(UUID.class).single();
        membership(both, role("RSPOL2", "ALL", "CONFIGURE"), top, null);
        jdbc.sql("update restationing_request set state = 'REJECTED' where id = cast(:i as uuid)").param("i", id).update();
        String own = create("reqAdmin", permanent(List.of(sec)));
        assertThat(login("reqAdmin").post("/restationing-requests/" + own + "/submit", Map.of()).status()).isEqualTo(200);
        Res mine = direct("reqAdmin", own, seen(own).path("steps").get(0).path("id").asText(), dept, "أوجه طلبي بنفسي");
        assertThat(mine.status()).as(mine.toString()).isEqualTo(403);
        assertThat(mine.code()).isEqualTo("SEPARATION_OF_DUTIES");
    }

    @Test
    @DisplayName("DIR-5: a facility request is sent with nobody to approve it, waits, is directed to another unit and decided there; that unit gains reading and that step only")
    void facilityRequestDirected() {
        String reviewer = role("DIRREV", "ORGANIZATION", "VIEW", "REVIEW");
        String finalRole = role("DIRFIN", "ORGANIZATION", "VIEW", "REVIEW", "APPROVE");
        String type = requestType("NEW_RESERVATION", workflow(List.of(), stage("review", "ALL", false, reviewer + "|REQUEST_ORG"),
                stage("final", "ALL", true, finalRole + "|ANY")), null);
        UUID place = resource("DIRRES", sSec, null, 0);
        person("fReq", "REQUESTER", sec);
        UUID id = login("fReq").submitted(type, sec, List.of(place), day("2032-01-01"), day("2032-01-02"));
        JsonNode stuck = seen(id.toString());
        assertThat(stuck.path("family").asText()).isEqualTo("FACILITY");
        assertThat(stuck.path("health").asText()).as(stuck.toString()).isEqualTo("STUCK");
        String step = stuck.path("steps").get(0).path("id").asText();

        person("revOther", reviewer, other);
        person("finOther", finalRole, other);
        assertThat(login("revOther").taskFor(id)).isNull();
        Res done = direct("sysadmin", id.toString(), step, other, "لا مراجع في القسم");
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(login("revOther").taskFor(id)).isEqualTo(step);
        assertThat(login("revOther").get("/requests/" + id).status()).isEqualTo(200);
        assertThat(login("revOther").decide(step, "APPROVE", null, 1).status()).isEqualTo(200);
        // the final step was not directed: the other unit's final approver reads the request and has no hand in it
        assertThat(login("finOther").taskFor(id)).isNull();
        person("finSec", finalRole, sec);
        assertThat(login("finSec").taskFor(id)).as("added later, and it reached him").isNotNull();
    }
}
