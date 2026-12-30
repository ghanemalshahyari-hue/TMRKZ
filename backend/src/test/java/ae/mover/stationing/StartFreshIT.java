package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flowable.engine.HistoryService;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * «البدء من جديد» (owner, 30 Nov 2026; ADR-126): the system administrator deletes a branch of units that may go (added in
 * TMRKZ, or retired by the HR sync because HR no longer has it) with its people, grants, stationing and the requests that
 * involve it; deletes every request (what they put in force stays, re-labelled); deletes one request from its page. The
 * root of the first setup, HR units still in HR and units holding the administrator's own grants are refused; a preview
 * counts exactly and writes nothing; the guards stay closed outside a purge. Fictional data only.
 */
class StartFreshIT extends RestationingTestBase {

    private static final String CONFIRM = "حذف نهائي";

    @Autowired
    RuntimeService runtime;
    @Autowired
    HistoryService history;

    @Autowired
    javax.sql.DataSource dataSource;

    UUID admin;

    @BeforeEach
    void freshFixtures() {
        admin = person("fresh", role("SFADM", "ALL", "VIEW", "CONFIGURE", "MANAGE_ACCESS"), top);
    }

    private long count(String sql, Object... params) {
        var q = jdbc.sql(sql);
        for (int i = 0; i < params.length; i++) {
            q = q.param("p" + i, params[i]);
        }
        return q.query(Long.class).single();
    }

    /** The HR sync retired these units because the HR source no longer has them. */
    private void goneFromHr(UUID... units) {
        for (UUID u : units) {
            tx.executeWithoutResult(s -> {
                jdbc.sql("select set_config('tmrkz.hr_projection', 'on', true)").query().singleRow();
                jdbc.sql("update organization set status = 'RETIRED' where id = :id").param("id", u).update();
            });
            jdbc.sql("delete from hr_unit where external_id = (select source_external_id from organization where id = :id)").param("id", u).update();
        }
    }

    private Map<String, Object> units(UUID... ids) {
        return Map.of("unitIds", java.util.Arrays.stream(ids).map(UUID::toString).toList());
    }

    private Map<String, Object> deleting(Map<String, Object> body, String reason, String confirm) {
        Map<String, Object> m = new java.util.LinkedHashMap<>(body);
        m.put("reason", reason);
        m.put("confirm", confirm);
        return m;
    }

    @Test
    @DisplayName("SF-01 a branch gone from HR goes with its people, grants, stationing and requests; a person linked elsewhere stays; one audit line")
    void deletesBranch() {
        String rq = approvedPermanent(List.of(sec));
        String rqNumber = jdbc.sql("select number from restationing_request where id = cast(:id as uuid)").param("id", rq).query(String.class).single();
        UUID onlyHere = personId("req");
        UUID alsoElsewhere = person("twoUnits", role("SFTWO", "ORGANIZATION", "VIEW"), team);
        membership(alsoElsewhere, role("SFTWO2", "ORGANIZATION", "VIEW"), other, null);
        goneFromHr(sec, team);

        Res list = login("fresh").get("/start-fresh/units");
        assertThat(list.status()).as(list.toString()).isEqualTo(200);
        assertThat(list.body().path("units").findValuesAsText("id")).contains(sec.toString(), team.toString());

        // an attachment goes with its unit (ADR-146)
        jdbc.sql("insert into unit_attachment(id, unit_id, host_id, include_descendants) values (gen_random_uuid(), :u, :h, true), (gen_random_uuid(), :h, :u, false)").param("u", sec).param("h", org("ATHOST", null)).update();
        Res preview = login("fresh").post("/start-fresh/units/preview", units(sec));
        assertThat(preview.status()).as(preview.toString()).isEqualTo(200);
        assertThat(preview.body().path("units").asInt()).isEqualTo(2);
        assertThat(preview.body().path("requests").path("restationing").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(preview.body().path("people").path("deleted").asInt() + preview.body().path("people").path("keptAsNames").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(count("select count(*) from organization where id in (:p0, :p1)", sec, team)).as("a preview writes nothing").isEqualTo(2);
        assertThat(count("select count(*) from restationing_request where id = cast(:p0 as uuid)", rq)).isEqualTo(1);

        assertThat(login("fresh").post("/start-fresh/units/delete", deleting(units(sec), "وحدات تجريبية", "نعم")).status()).as("the words must be typed").isEqualTo(400);
        assertThat(login("fresh").post("/start-fresh/units/delete", deleting(units(sec), "قص", CONFIRM)).status()).as("a reason is required").isEqualTo(400);
        assertThat(login("req").post("/start-fresh/units/delete", deleting(units(sec), "وحدات تجريبية", CONFIRM)).status()).as("only the system administrator").isEqualTo(403);

        Res done = login("fresh").post("/start-fresh/units/delete", deleting(units(sec), "وحدات تجريبية انتهى الاختبار عليها", CONFIRM));
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from unit_attachment where unit_id = :u or host_id = :u").param("u", sec).query(Long.class).single()).isZero();
        assertThat(done.body().path("units").asInt()).isEqualTo(2);
        assertThat(count("select count(*) from organization where id in (:p0, :p1)", sec, team)).as("both units are gone").isZero();
        assertThat(count("select count(*) from restationing_request where id = cast(:p0 as uuid)", rq)).as("their request is gone").isZero();
        assertThat(count("select count(*) from org_stationing where organization_id in (:p0, :p1)", sec, team)).isZero();
        assertThat(count("select count(*) from membership where organization_id in (:p0, :p1)", sec, team)).isZero();
        assertThat(count("select count(*) from person where id = :p0", onlyHere)).as("a person who belonged only there is deleted").isZero();
        assertThat(count("select count(*) from person where id = :p0", alsoElsewhere)).as("a person linked elsewhere stays").isEqualTo(1);
        assertThat(count("select count(*) from membership where person_id = :p0", alsoElsewhere)).as("with the grant elsewhere only").isEqualTo(1);
        assertThat(count("select count(*) from site where id = :p0", sSec)).as("the site stays").isEqualTo(1);
        assertThat(count("select count(*) from site_responsibility where site_id = :p0", sSec)).isZero();
        assertThat(count("select count(*) from audit_event where action = 'UNITS_DELETED' and reason = 'وحدات تجريبية انتهى الاختبار عليها'")).isEqualTo(1);
        assertThat(rqNumber).isNotBlank();
        assertThat(count("select count(*) from authz_change where source = 'start-fresh:structure'")).as("OpenFGA follows").isPositive();
        // the HR units the sync still has may not go, nor the setup root, nor a unit holding the administrator's own grant
        Res live = login("fresh").post("/start-fresh/units/preview", units(dept));
        assertThat(live.status()).as(live.toString()).isEqualTo(400);
        assertThat(live.body().toString()).contains("الموارد البشرية");
        UUID root = jdbc.sql("select id from organization where code = 'LOCAL-ROOT'").query(UUID.class).optional().orElse(null);
        if (root != null) {
            assertThat(login("fresh").post("/start-fresh/units/preview", units(root)).status()).isEqualTo(400);
        }
        // a unit added in TMRKZ where the administrator holds a grant of his own
        UUID mine = org("SFMINE", null);
        membership(admin, role("SFMINE", "ORGANIZATION", "VIEW"), mine, null);
        Res own = login("fresh").post("/start-fresh/units/preview", units(mine));
        assertThat(own.status()).as("the administrator's own grant is there").isEqualTo(400);
        assertThat(own.body().toString()).contains("صلاحياتك");
        UUID loose = org("SFFREE", null);
        Res free = login("fresh").post("/start-fresh/units/preview", units(loose));
        assertThat(free.status()).as("a unit added in TMRKZ may go").isEqualTo(200);
    }

    @Test
    @DisplayName("SF-02 «حذف جميع الطلبات»: every request goes; the stationing and areas they put in force stay as a correction and setup areas; the workflow run goes")
    void deletesEveryRequest() {
        String rq = approvedPermanent(List.of(team));
        String number = jdbc.sql("select number from restationing_request where id = cast(:id as uuid)").param("id", rq).query(String.class).single();
        long areas = count("select count(*) from deployment_area where request_id = cast(:p0 as uuid) and state = 'ACTIVE'", rq);
        String draft = create("req", permanent(List.of(sec)));
        UUID res = resource("SFR", sSec, null, 0);
        person("booker", role("SFBOOK", "ALL", "VIEW", "CREATE", "EDIT"), sec);
        String type = requestType("NEW_RESERVATION", finalOnly(), null);
        UUID generic = login("booker").submitted(type, sec, List.of(res), day("2029-03-01"), day("2029-03-02"));
        String pi = jdbc.sql("select process_instance_id from request where id = :id").param("id", generic).query(String.class).single();
        assertThat(runtime.createProcessInstanceQuery().processInstanceId(pi).count()).isEqualTo(1);

        Res preview = login("fresh").get("/start-fresh/requests/preview");
        assertThat(preview.status()).as(preview.toString()).isEqualTo(200);
        assertThat(preview.body().path("restationing").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(preview.body().path("other").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(count("select count(*) from request where id = :p0", generic)).as("a preview writes nothing").isEqualTo(1);

        assertThat(login("fresh").post("/start-fresh/requests/delete", Map.of("reason", "بداية جديدة للطلبات")).status()).as("confirm").isEqualTo(400);
        Res done = login("fresh").post("/start-fresh/requests/delete", Map.of("reason", "بداية جديدة للطلبات", "confirm", CONFIRM));
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(count("select count(*) from restationing_request")).isZero();
        assertThat(count("select count(*) from request")).isZero();
        assertThat(count("select count(*) from decision")).isZero();
        assertThat(count("select count(*) from task_assignment")).isZero();
        assertThat(runtime.createProcessInstanceQuery().processInstanceId(pi).count()).as("the workflow run is gone").isZero();
        assertThat(history.createHistoricProcessInstanceQuery().processInstanceId(pi).count()).isZero();
        assertThat(count("""
                select count(*) from org_stationing where organization_id = :p0 and origin = 'CORRECTION' and request_id is null
                   and reference like :p1 and (valid_to is null or valid_to > now())""", team, "%" + number + "%"))
                .as("the stationing in force stays, naming the deleted request").isEqualTo(1);
        assertThat(count("select count(*) from deployment_area where organization_id = :p0 and origin = 'SETUP' and state = 'ACTIVE'", team))
                .as("the areas in force stay").isEqualTo(areas);
        assertThat(count("select count(*) from restationing_request where id = cast(:p0 as uuid)", draft)).isZero();
        assertThat(count("select count(*) from audit_event where action = 'REQUESTS_DELETED'")).isEqualTo(1);
        // the history guards hold again outside a purge
        UUID loose = org("SFLOOSE", null);
        assertThatThrownBy(() -> jdbc.sql("delete from organization where id = :id").param("id", loose).update())
                .as("units refuse a delete outside a purge").hasStackTraceContaining("organization rows cannot be deleted");
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            jdbc.sql("select set_config('tmrkz.purge', 'on', true)").query().singleRow();
            jdbc.sql("update audit_event set reason = 'x' where action = 'REQUESTS_DELETED'").update();
        })).as("the audit trail stays append-only even in a purge").isNotNull();
    }

    @Test
    @DisplayName("SF-03 «حذف الطلب» from its page: the system administrator deletes a re-stationing or another request in any state; others are refused")
    void deletesOneRequest() {
        String rq = approvedPermanent(List.of(team));
        assertThat(login("req").post("/restationing-requests/" + rq + "/purge", Map.of("reason", "طلب تجريبي")).status()).isEqualTo(403);
        Res done = login("fresh").post("/restationing-requests/" + rq + "/purge", Map.of("reason", "طلب تجريبي للحذف"));
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(count("select count(*) from restationing_request where id = cast(:p0 as uuid)", rq)).isZero();
        assertThat(count("select count(*) from org_stationing where organization_id = :p0 and origin = 'CORRECTION' and (valid_to is null or valid_to > now())", team))
                .as("what it put in force stays").isEqualTo(1);

        UUID res = resource("SFR3", sSec, null, 0);
        person("booker3", role("SFBOOK3", "ALL", "VIEW", "CREATE", "EDIT"), sec);
        String type = requestType("NEW_RESERVATION", finalOnly(), null);
        UUID generic = login("booker3").submitted(type, sec, List.of(res), day("2029-04-01"), day("2029-04-02"));
        assertThat(login("booker3").post("/requests/" + generic + "/purge", Map.of("reason", "طلب تجريبي")).status()).isEqualTo(403);
        Res gone = login("fresh").post("/requests/" + generic + "/purge", Map.of("reason", "طلب تجريبي للحذف"));
        assertThat(gone.status()).as(gone.toString()).isEqualTo(200);
        assertThat(count("select count(*) from request where id = :p0", generic)).isZero();
        assertThat(count("select count(*) from audit_event where action in ('REQUEST_DELETED', 'RESTATIONING_REQUEST_DELETED') and reason = 'طلب تجريبي للحذف'")).isEqualTo(2);
        assertThat(login("fresh").get("/me").body().path("startFresh").asBoolean()).isTrue();
        assertThat(login("req").get("/me").body().path("startFresh").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("SF-04 units HR still has go only when the HR source is switched off with them; the rest of HR stays; never beside a running synchronisation (ADR-136)")
    void deletesHrBranchWithItsSource() throws Exception {
        String rq = approvedPermanent(List.of(sec));
        jdbc.sql("update hr_source set enabled = true, auto_sync = true where id = (select id from hr_source order by created_at limit 1)").update();
        try {
            Res list = login("fresh").get("/start-fresh/units");
            var row = java.util.stream.StreamSupport.stream(list.body().path("units").spliterator(), false)
                    .filter(u -> u.path("id").asText().equals(dept.toString())).findFirst().orElseThrow();
            assertThat(row.path("branchDeletable").asBoolean()).as("HR would bring it back").isFalse();
            assertThat(row.path("branchDeletableWithHr").asBoolean()).isTrue();
            assertThat(list.body().path("hrSource").path("enabled").asBoolean()).isTrue();
            assertThat(java.util.stream.StreamSupport.stream(list.body().path("units").spliterator(), false)
                    .filter(u -> u.path("id").asText().equals(top.toString())).findFirst().orElseThrow().path("branchDeletableWithHr").asBoolean())
                    .as("the administrator's own grant is in the unit above").isFalse();
            Res refused = login("fresh").post("/start-fresh/units/delete", deleting(units(dept), "وحدات تجريبية", CONFIRM));
            assertThat(refused.status()).as("not without saying so").isEqualTo(400);
            assertThat(refused.body().toString()).contains("إيقاف مصدر الموارد البشرية");

            Map<String, Object> withHr = new java.util.LinkedHashMap<>(units(dept));
            withHr.put("stopHr", true);
            try (var c = dataSource.getConnection(); var st = c.createStatement()) {
                st.execute("select pg_advisory_lock(" + 0x544D524B5A4852L + ")"); // a synchronisation holds this while it runs
                try {
                    Res beside = login("fresh").post("/start-fresh/units/delete", deleting(withHr, "وحدات تجريبية", CONFIRM));
                    assertThat(beside.status()).isEqualTo(400);
                    assertThat(beside.body().path("message").asText()).contains("مزامنة الموارد البشرية الآن");
                } finally {
                    st.execute("select pg_advisory_unlock(" + 0x544D524B5A4852L + ")");
                }
            }
            Res preview = login("fresh").post("/start-fresh/units/preview", withHr);
            assertThat(preview.status()).as(preview.toString()).isEqualTo(200);
            assertThat(preview.body().path("units").asInt()).isEqualTo(3);
            assertThat(preview.body().path("hr").path("stopped").asBoolean()).isTrue();
            assertThat(preview.body().path("hr").path("all").asBoolean()).as("another HR unit stays").isFalse();
            assertThat(count("select count(*) from hr_source where enabled")).as("a preview switches nothing off").isEqualTo(1);
            assertThat(count("select count(*) from organization where id = :p0", dept)).isEqualTo(1);

            Res done = login("fresh").post("/start-fresh/units/delete", deleting(withHr, "وحدات تجريبية من المصدر التجريبي", CONFIRM));
            assertThat(done.status()).as(done.toString()).isEqualTo(200);
            assertThat(count("select count(*) from organization where id in (:p0, :p1, :p2)", dept, sec, team)).isZero();
            assertThat(count("select count(*) from hr_unit where external_id like :p0", "%-" + sfx)).as("out of the published copy, but for the units that stay").isEqualTo(3);
            assertThat(count("select count(*) from organization where id in (:p0, :p1, :p2)", top, other, otherSec)).isEqualTo(3);
            assertThat(count("select count(*) from hr_snapshot where status = 'PUBLISHED'")).isEqualTo(1);
            assertThat(count("select count(*) from hr_source where enabled or auto_sync")).as("nothing brings them back").isZero();
            assertThat(count("select count(*) from restationing_request where id = cast(:p0 as uuid)", rq)).isZero();
            assertThat(count("select count(*) from audit_event where action = 'UNITS_DELETED' and reason = 'وحدات تجريبية من المصدر التجريبي' and detail::text like '%stopped%'")).isEqualTo(1);
        } finally {
            jdbc.sql("update hr_source set enabled = false, auto_sync = false").update();
        }
    }

    @Test
    @DisplayName("SF-05 thousands of people go with their unit in one step; someone a record still names stays as a name, with no access (ADR-136)")
    void deletesThousands() {
        UUID unit = org("SFMANY", null);
        jdbc.sql("""
                insert into person(id, employee_no, display_name, source, source_external_id)
                select gen_random_uuid(), 'M-' || :s || '-' || g, 'شخص ' || g, 'HR', 'M-' || :s || '-' || g from generate_series(1, 2500) g""").param("s", sfx).update();
        jdbc.sql("""
                insert into affiliation(id, person_id, organization_id, valid_from)
                select gen_random_uuid(), id, :o, now() - interval '1 day' from person where employee_no like :l""").param("o", unit).param("l", "M-" + sfx + "-%").update();
        UUID named = jdbc.sql("select id from person where employee_no = :e").param("e", "M-" + sfx + "-7").query(UUID.class).single();
        jdbc.sql("insert into hr_sync_run(id, trigger, requested_by, status, started_at) values (gen_random_uuid(), 'MANUAL', :p, 'SKIPPED', now())").param("p", named).update();

        Res done = login("fresh").post("/start-fresh/units/delete", deleting(units(unit), "أشخاص كثيرون للاختبار", CONFIRM));
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(done.body().path("people").path("deleted").asInt()).isEqualTo(2499);
        assertThat(done.body().path("people").path("keptAsNames").asInt()).isEqualTo(1);
        assertThat(count("select count(*) from person where employee_no like :p0", "M-" + sfx + "-%")).isEqualTo(1);
        assertThat(count("select count(*) from person where id = :p0 and access_disabled", named)).as("the one a record names").isEqualTo(1);
        assertThat(count("select count(*) from affiliation where organization_id = :p0", unit)).isZero();
        assertThatThrownBy(() -> jdbc.sql("delete from person where id = :p").param("p", named).update())
                .as("the database checks names again after the deletion").isNotNull();
    }
}
