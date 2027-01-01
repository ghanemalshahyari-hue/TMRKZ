package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.IntegrationTest;

/**
 * The re-stationing request workflow of Model V3 (ADR-033, migration V19) on the disposable PostgreSQL + PostGIS with
 * OpenFGA in the loop, with fictional HR-shaped units (levels L6–L10 in the published snapshot) and the server API:
 * route from the requesting unit, seat-exact decisions with separation of duties by the human, return with selective
 * re-approval, hierarchy-change pause and rebuild, independent activation (site, stationing, deployment areas,
 * outbox, links untouched), the temporary lifecycle, the occupied-geography and deployment checks, and visibility.
 */
class RestationingWorkflowIT extends RestationingTestBase {

    // ---- permanent journey ---------------------------------------------------------------------------------

    @Test
    @DisplayName("ADR-058 (as TNQL): a level with no seat of its own is decided by the nearest approver above covering it, who then decides his own")
    void inheritedSeat() {
        jdbc.sql("update membership set valid_to = now() where person_id = :p").param("p", personId("apSec")).update();
        String id = create("req", permanent(List.of(sec, team)));
        Res s = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(s.status()).as(s.toString()).isEqualTo(200);
        assertThat(keys(s.body().path("route"))).containsExactly("H:" + sec, "H:" + dept, "H:" + top);
        assertThat(decide("apTop", id, "APPROVE").status()).as("the nearest covering approver, not any above").isEqualTo(403);
        assertThat(decide("apDept", id, "APPROVE").status()).as("the section has nobody: the department's approver decides it").isEqualTo(200);
        assertThat(decide("apDept", id, "APPROVE").status()).as("and then his own level").isEqualTo(200);
        // ADR-095: the final approver's APPROVE activates in the same transaction
        assertThat(decide("apTop", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("ADR-141: a draft has no official number; the number is given at the first accepted sending, in order and without gaps; the editor's own saves are one audit row and never overwrite another's")
    void numbersAndAutomaticSaves() {
        Map<String, Object> c = permanent(List.of(sec));
        String id = create("req", c);
        JsonNode draft = login("req").get("/restationing-requests/" + id).body();
        assertThat(draft.path("number").asText()).startsWith("مسودة ");
        int version = draft.path("version").asInt();
        for (int i = 1; i <= 3; i++) {
            Map<String, Object> next = new LinkedHashMap<>(c);
            next.put("reason", "سبب يكتبه المستخدم " + i);
            Res saved = login("req").put("/restationing-requests/" + id + "/content?auto=true&version=" + version, next);
            assertThat(saved.status()).as(saved.toString()).isEqualTo(200);
            assertThat(saved.body().path("version").asInt()).isGreaterThan(version);
            version = saved.body().path("version").asInt();
        }
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :id and action = 'RESTATIONING_EDITED'").param("id", id).query(Long.class).single()).isEqualTo(1);
        assertThat(login("req").put("/restationing-requests/" + id + "/content?auto=true&version=" + (version - 1), c).code()).isEqualTo("STALE_REVISION");

        Map<String, Object> incomplete = new LinkedHashMap<>(c);
        incomplete.put("primary", null);
        String bad = create("req", incomplete);
        String first = login("req").post("/restationing-requests/" + id + "/submit", Map.of()).body().path("number").asText();
        assertThat(first).matches("TMRKZ-\\d{4}-\\d{7}-\\d{3}");
        assertThat(login("req").post("/restationing-requests/" + bad + "/submit", Map.of()).status()).isEqualTo(400);
        assertThat(login("req").get("/restationing-requests/" + bad).body().path("number").asText()).as("a refused sending takes no number").startsWith("مسودة ");
        int n = Integer.parseInt(first.substring(first.lastIndexOf('-') + 1));
        assertThat(jdbc.sql("select max(last) from number_register where series = 'TMRKZ-' || :u").param("u", first.substring(11, 18)).query(Integer.class).single()).isEqualTo(n);
        assertThat(jdbc.sql("select entity_label from audit_event where entity_id = :id and action = 'RESTATIONING_SUBMITTED'").param("id", id).query(String.class).single()).isEqualTo(first);
    }

    @Test
    @DisplayName("Permanent: route from the requesting unit, seat decisions, separation of duties, independent activation")
    void permanentJourney() {
        UUID link = UUID.randomUUID();
        jdbc.sql("insert into site_link(id, site_id, organization_id, valid_from, reason, created_by) values (:id, :s, :o, now(), 'ربط قائم للاختبار', :by)")
                .param("id", link).param("s", sOther).param("o", sec).param("by", personId("sysadmin")).update();
        String id = create("req", permanent(List.of(sec, team)));
        Res checks = login("req").get("/restationing-requests/" + id + "/checks");
        assertThat(checks.body().path("ok").asBoolean()).as(checks.toString()).isTrue();
        Res s = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(s.status()).as(s.toString()).isEqualTo(200);
        assertThat(keys(s.body().path("route"))).containsExactly("H:" + sec, "H:" + dept, "H:" + top);
        assertThat(s.body().path("policyVersion").asInt()).isPositive();

        assertThat(decide("req", id, "APPROVE").code()).isEqualTo("SEPARATION_OF_DUTIES");
        assertThat(decide("apDept", id, "APPROVE").status()).as("not the current stage's seat").isEqualTo(403);
        assertThat(decide("apSec", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("apSec", id, "APPROVE").code()).as("one human decides one stage").isEqualTo("SEPARATION_OF_DUTIES");
        UUID alias = secondRecordOf("apSec", seatRole(), dept);
        assertThat(alias).isNotNull();
        assertThat(decide("aliasApSec", id, "APPROVE").code()).as("the same human's second record").isEqualTo("SEPARATION_OF_DUTIES");
        assertThat(decide("apDept", id, "APPROVE").status()).isEqualTo(200);
        // ADR-095: activation is the final approver's own act, inside the same transaction as the final APPROVE; the
        // retired D1 rule («the final approver cannot activate») and the separate «مفعل التمركز» are gone by construction
        Res fin = decide("apTop", id, "APPROVE");
        assertThat(fin.status()).as(fin.toString()).isEqualTo(200);
        assertThat(fin.body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
        assertThat(fin.body().path("finalApprover").path("id").asText()).isEqualTo(personId("apTop").toString());
        assertThat(fin.body().path("activation").path("by").path("id").asText()).as("activated by the final approver").isEqualTo(personId("apTop").toString());
        assertThat(fin.body().path("can").path("activate").asBoolean()).as("no separate activation action").isFalse();
        UUID site = UUID.fromString(fin.body().path("activation").path("site").path("id").asText());

        // the retained /activate endpoint is an idempotent no-op for anyone (ADR-095 API compatibility): nothing moves
        long stationingBefore = jdbc.sql("select count(*) from org_stationing where request_id = :r").param("r", UUID.fromString(id)).query(Long.class).single();
        long auditBefore = jdbc.sql("select count(*) from audit_event where entity_id = :id").param("id", id).query(Long.class).single();
        for (String who : List.of("apTop", "req", "activator")) {
            Res again = login(who).post("/restationing-requests/" + id + "/activate", Map.of("reason", "محاولة تفعيل ثانية"));
            assertThat(again.status()).as(who + " " + again).isEqualTo(200);
            assertThat(again.body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
        }
        assertThat(login("stranger").post("/restationing-requests/" + id + "/activate", Map.of()).status()).as("not visible to it").isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from org_stationing where request_id = :r").param("r", UUID.fromString(id)).query(Long.class).single())
                .as("no second activation").isEqualTo(stationingBefore);
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :id").param("id", id).query(Long.class).single())
                .as("the no-op writes nothing").isEqualTo(auditBefore);

        for (UUID unit : List.of(sec, team)) {
            List<Map<String, Object>> rows = jdbc.sql("""
                    select site_id, origin, request_id, end_reason, valid_to is null as open from org_stationing
                     where organization_id = :o order by valid_from""").param("o", unit).query().listOfRows();
            assertThat(rows).hasSize(2);
            assertThat(rows.get(0).get("end_reason")).isEqualTo("SUPERSEDED");
            assertThat(rows.get(1).get("site_id")).isEqualTo(site);
            assertThat(rows.get(1).get("origin")).isEqualTo("REQUEST");
            assertThat(rows.get(1).get("open")).isEqualTo(true);
            List<Map<String, Object>> events = jdbc.sql("select event_type, payload::text as p from stationing_outbox where organization_id = :o")
                    .param("o", unit).query().listOfRows();
            assertThat(events).extracting(e -> e.get("event_type")).containsExactly("STATIONING_ACTIVATED");
            assertThat(events.get(0).get("p").toString()).contains("policy-").contains("/rev-1").contains("restationing:TMRKZ-");
        }
        assertThat(jdbc.sql("select count(*) from site_geometry_version where site_id = :s and version = 1").param("s", site).query(Long.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from deployment_area where site_id = :s and state = 'ACTIVE'").param("s", site).query(Long.class).single())
                .as("both areas, once for each of the two units (ADR-045)").isEqualTo(4);
        assertThat(jdbc.sql("select valid_to is null from site_link where id = :id").param("id", link).query(Boolean.class).single())
                .as("activation never touches site links (O-14)").isTrue();
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :id and action like 'RESTATIONING_%'").param("id", id)
                .query(Long.class).single()).isGreaterThanOrEqualTo(6);
    }

    // ---- return for changes ---------------------------------------------------------------------------------

    @Test
    @DisplayName("Return (ADR-118): corrected, the request goes straight back to the stage that returned it; the earlier stages stay decided and are told what changed")
    void returnGoesStraightBack() {
        Instant start = Instant.now().plus(Duration.ofDays(3));
        Map<String, Object> c = temporary(List.of(sec), start, start.plus(Duration.ofDays(20)));
        String id = create("req", c);
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).isEqualTo(200);
        decide("apSec", id, "APPROVE");
        decide("apDept", id, "APPROVE");
        Res ret = login("apTop").post("/restationing-requests/" + id + "/decision", Map.of("decision", "RETURN", "reason", "عدّل نهاية المدة"));
        assertThat(ret.body().path("state").asText()).isEqualTo("RETURNED_FOR_CHANGES");
        assertThat(ret.body().path("returned").path("reason").asText()).isEqualTo("عدّل نهاية المدة");
        // the requester and the two earlier deciders are told it went back for changes
        assertThat(notes("req", id)).anyMatch(t -> t.contains("أُعيد طلبك"));
        assertThat(notes("apSec", id)).anyMatch(t -> t.contains("للتعديل"));
        assertThat(notes("apDept", id)).anyMatch(t -> t.contains("للتعديل"));

        Map<String, Object> changed = new LinkedHashMap<>(c);
        changed.put("end", start.plus(Duration.ofDays(15)).toString());
        assertThat(login("req").put("/restationing-requests/" + id + "/content", changed).status()).isEqualTo(200);
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).as("resubmission needs a reason").isEqualTo(400);
        Res re = login("req").post("/restationing-requests/" + id + "/submit", Map.of("reason", "قصّرت المدة كما طُلب"));
        assertThat(re.status()).as(re.toString()).isEqualTo(200);
        // «سجل الإجراءات» (owner, 29 Nov 2026): creating and sending are one row; after the return the change and the resending
        // keep rows of their own
        List<String> log = new java.util.ArrayList<>();
        login("req").get("/restationing-requests/" + id).body().path("actionLog").forEach(x -> log.add(x.path("action").asText()));
        assertThat(log).startsWith("RESTATIONING_SUBMITTED").doesNotContain("RESTATIONING_CREATED")
                .containsSubsequence("RESTATIONING_RETURNED", "RESTATIONING_RESUBMITTED");
        JsonNode route = re.body().path("route");
        // the duration changed, yet both earlier stages stay decided: the request is back at the stage that returned it
        assertThat(marks(route)).containsExactly("CARRIED", "CARRIED", "null");
        JsonNode rev = re.body().path("revisions").get(1);
        assertThat(texts(rev.path("changed"))).containsExactly("DURATION", "AVAILABILITY");
        assertThat(rev.path("invalidated")).isEmpty();
        assertThat(texts(rev.path("carried"))).containsExactly("H:" + sec, "H:" + dept);
        assertThat(decide("apSec", id, "APPROVE").status()).as("not theirs to decide again").isEqualTo(403);
        assertThat(notes("apSec", id)).anyMatch(t -> t.contains("عُدّل الطلب"));
        Res done = decide("apTop", id, "APPROVE");
        // ADR-095: the final APPROVE activates; a temporary starting in three days is scheduled
        assertThat(done.body().path("state").asText()).isEqualTo("TEMPORARY_SCHEDULED");
        assertThat(marks(done.body().path("route"))).containsExactly("CARRIED", "CARRIED", "APPROVED");
    }

    /** The titles of a person's notifications about one request. */
    private List<String> notes(String who, String id) {
        return jdbc.sql("""
                select n.title from notification n join person p on p.id = n.person_id
                 where p.username = :u and n.link = :l order by n.created_at""")
                .param("u", who + "-" + sfx).param("l", "#restationing/" + id).query(String.class).list();
    }

    // ---- «الاعتماد الجزئي» (owner brief §6, phase 8; ADR-090) -------------------------------------------------

    private static Map<String, String> states(JsonNode parts, String field) {
        Map<String, String> out = new LinkedHashMap<>();
        parts.forEach(p -> out.put(p.path("part").asText(), field.equals("current") ? p.path("current").asText() : p.path("last").path("state").asText()));
        return out;
    }

    @Test
    @DisplayName("PART-01 a stage approves the new site and the main area and returns the sub-area; back at that stage the approved parts are kept, an approved part changed since is reopened, and only those are decided")
    void partialApproval() {
        Map<String, Object> c = permanent(List.of(sec));
        String id = create("req", c);
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).isEqualTo(200);
        decide("apSec", id, "APPROVE");
        decide("apDept", id, "APPROVE");
        String path = "/restationing-requests/" + id + "/decision";
        JsonNode atTop = login("apTop").get("/restationing-requests/" + id).body();
        assertThat(states(atTop.path("parts"), "current")).containsExactly(entry("SITE", "PENDING"), entry("PRIMARY", "PENDING"), entry("ALTERNATIVE", "PENDING"));
        // every part needs a decision
        assertThat(login("apTop").post(path, Map.of("parts", Map.of("SITE", "APPROVE"))).status()).isEqualTo(400);
        Res ret = login("apTop").post(path, Map.of("parts", Map.of("SITE", "APPROVE", "PRIMARY", "APPROVE", "ALTERNATIVE", "CHANGES"),
                "partNotes", Map.of("ALTERNATIVE", "أبعدها عن الطريق")));
        assertThat(ret.status()).as(ret.toString()).isEqualTo(200);
        assertThat(ret.body().path("state").asText()).isEqualTo("RETURNED_FOR_CHANGES");
        assertThat(texts(ret.body().path("returned").path("parts"))).containsExactly("ALTERNATIVE");
        assertThat(ret.body().path("returned").path("reason").asText()).contains("منطقة الانتشار الفرعية").contains("أبعدها عن الطريق");
        assertThat(states(login("req").get("/restationing-requests/" + id).body().path("parts"), "last"))
                .containsExactly(entry("SITE", "APPROVED"), entry("PRIMARY", "APPROVED"), entry("ALTERNATIVE", "CHANGES_REQUESTED"));

        // the requester changes the sub-area — and the main area, approved already: that approval is reopened
        Map<String, Object> changed = new LinkedHashMap<>(c);
        changed.put("alternative", square(lat0 - 0.01 + offsetLat(4_300), lng0 + offsetLng(6_000), 0.002));
        changed.put("primary", square(lat0 - 0.01, lng0 + offsetLng(6_200), 0.002));
        assertThat(login("req").put("/restationing-requests/" + id + "/content", changed).status()).isEqualTo(200);
        Res re = login("req").post("/restationing-requests/" + id + "/submit", Map.of("reason", "عدّلت المنطقتين كما طُلب"));
        assertThat(re.status()).as(re.toString()).isEqualTo(200);
        // the stages before the final one decide as they always do (carried or taken again)
        for (int i = 0; i < 4; i++) {
            JsonNode route = login("req").get("/restationing-requests/" + id).body().path("route");
            if (route.get(route.size() - 1).path("current").asBoolean() || marks(route).indexOf("null") == route.size() - 1) {
                break;
            }
            for (String who : List.of("apSec", "apDept")) {
                if (decide(who, id, "APPROVE").status() == 200) {
                    break;
                }
            }
        }
        JsonNode again = login("apTop").get("/restationing-requests/" + id).body();
        assertThat(states(again.path("parts"), "current"))
                .as("the site stays approved; the main area approved then changed is reopened; the sub-area changed after its return")
                .containsExactly(entry("SITE", "APPROVED"), entry("PRIMARY", "REOPENED"), entry("ALTERNATIVE", "EDITED"));
        // a kept approval is not decided again; a reopened part must be
        assertThat(login("apTop").post(path, Map.of("parts", Map.of("SITE", "CHANGES", "PRIMARY", "APPROVE", "ALTERNATIVE", "APPROVE"))).status()).isEqualTo(400);
        assertThat(login("apTop").post(path, Map.of("parts", Map.of("ALTERNATIVE", "APPROVE"))).status()).isEqualTo(400);
        Res done = login("apTop").post(path, Map.of("parts", Map.of("PRIMARY", "APPROVE", "ALTERNATIVE", "APPROVE")));
        assertThat(done.status()).as(done.toString()).isEqualTo(200);
        assertThat(done.body().path("state").asText()).as("ADR-095: the final approval activates").isEqualTo("ACTIVATED_PERMANENT");
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :id and action = 'RESTATIONING_STAGE_APPROVED' and jsonb_exists(detail, 'parts')")
                .param("id", id).query(Long.class).single()).isPositive();
    }

    // ---- hierarchy change -----------------------------------------------------------------------------------

    @Test
    @DisplayName("Hierarchy change: paused, decisions refused, confirmation rebuilds the route and restarts every stage")
    void hierarchyChangePausesAndRebuilds() {
        String id = create("req", permanent(List.of(sec)));
        login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        decide("apSec", id, "APPROVE");
        moveUnder(sec, other);
        Res refused = decide("apDept", id, "APPROVE");
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.body().path("message").asText()).contains(HierarchyDrift.MESSAGE);
        Res view = login("req").get("/restationing-requests/" + id);
        assertThat(view.body().path("state").asText()).isEqualTo("PAUSED_HIERARCHY_CHANGED");
        assertThat(view.body().path("paused").path("reason").asText()).isEqualTo(HierarchyDrift.MESSAGE);
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).as("confirmation needs a reason").isEqualTo(400);
        Res rebuilt = login("req").post("/restationing-requests/" + id + "/submit", Map.of("reason", "أؤكد الطلب بالهيكل الجديد"));
        assertThat(rebuilt.status()).as(rebuilt.toString()).isEqualTo(200);
        assertThat(rebuilt.body().path("routeNo").asInt()).isEqualTo(2);
        assertThat(keys(rebuilt.body().path("route"))).containsExactly("H:" + sec, "H:" + other, "H:" + top);
        assertThat(marks(rebuilt.body().path("route"))).containsOnly("null");
        JsonNode previous = rebuilt.body().path("previousRoutes").get(0).path("stages");
        assertThat(previous.get(0).path("mark").asText()).as("the earlier route keeps its decisions").isEqualTo("APPROVED");
        assertThat(decide("apSec", id, "APPROVE").status()).as("every stage is decided again (O-10b)").isEqualTo(200);
        assertThat(decide("apOther", id, "APPROVE").status()).isEqualTo(200);
    }

    /** Submitted and approved by every stage but the final one (ADR-095: the final APPROVE is the activation). */
    private String awaitingFinal(List<UUID> scope) {
        String id = create("req", permanent(scope));
        Res submitted = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(submitted.status()).as(submitted.toString()).isEqualTo(200);
        assertThat(decide("apSec", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("apDept", id, "APPROVE").status()).isEqualTo(200);
        assertThat(login("apTop").get("/restationing-requests/" + id).body().path("can").path("decide").asBoolean()).as("the final stage is next").isTrue();
        return id;
    }

    @Test
    @DisplayName("Activation on a drifted hierarchy is refused and the request paused (O-16): since ADR-095 the refusal is of the final approval that activates")
    void activationRefusedOnDrift() {
        String id = awaitingFinal(List.of(team));
        moveUnder(sec, other);
        Res act = decide("apTop", id, "APPROVE");
        assertThat(act.status()).isEqualTo(400);
        assertThat(act.body().path("message").asText()).contains(HierarchyDrift.MESSAGE);
        assertThat(login("req").get("/restationing-requests/" + id).body().path("state").asText()).isEqualTo("PAUSED_HIERARCHY_CHANGED");
        assertThat(jdbc.sql("select count(*) from org_stationing where organization_id = :o and origin = 'REQUEST'").param("o", team)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select activated_at is null from restationing_request where id = cast(:id as uuid)").param("id", id)
                .query(Boolean.class).single()).as("never activated").isTrue();
    }

    @Test
    @DisplayName("Activation re-checks the geography: ground occupied since the earlier approvals refuses the final approval that activates (ADR-095), and nothing is recorded")
    void activationRefusedWhenGroundTakenSinceApproval() {
        String id = awaitingFinal(List.of(sec, team));
        // after the earlier approvals another unit is stationed on a site lying under the proposed site
        UUID late = siteWithBoundary("LATE", lat0 - 0.01, lng0, other);
        stationed(otherSec, late, true);
        Res act = decide("apTop", id, "APPROVE");
        assertThat(act.status()).as(act.toString()).isEqualTo(400);
        assertThat(act.body().path("message").asText()).contains("تغيّر إشغال الأرض");
        // the final decision and its activation are one transaction: both are refused together
        JsonNode view = login("req").get("/restationing-requests/" + id).body();
        assertThat(view.path("state").asText()).isEqualTo("UNDER_REVIEW");
        assertThat(view.path("activation").isMissingNode()).isTrue();
        assertThat(jdbc.sql("select count(*) from restationing_stage where request_id = cast(:id as uuid) and mark = 'APPROVED' and decided_by = :p")
                .param("id", id).param("p", personId("apTop")).query(Long.class).single()).as("the final stage stays undecided").isZero();
        for (UUID unit : List.of(sec, team)) {
            assertThat(jdbc.sql("select count(*) from org_stationing where organization_id = :o and origin = 'REQUEST'").param("o", unit)
                    .query(Long.class).single()).isZero();
        }
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :id and action in ('RESTATIONING_ACTIVATED', 'RESTATIONING_FINAL_APPROVAL')")
                .param("id", id).query(Long.class).single()).isZero();
    }

    // ---- temporary --------------------------------------------------------------------------------------------

    @Test
    @DisplayName("Temporary: scheduled on activation, starts at its start, returns automatically to the preserved base")
    void temporaryLifecycle() {
        Instant start = Instant.now().plus(Duration.ofHours(1));
        Instant end = start.plus(Duration.ofHours(2));
        String id = create("req", temporary(List.of(team), start, end));
        login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        decide("apSec", id, "APPROVE");
        decide("apDept", id, "APPROVE");
        decide("apTop", id, "APPROVE");
        Res act = login("activator").post("/restationing-requests/" + id + "/activate", Map.of());
        assertThat(act.body().path("state").asText()).as(act.toString()).isEqualTo("TEMPORARY_SCHEDULED");
        UUID base = jdbc.sql("select id from org_stationing where organization_id = :o and kind = 'PERMANENT' and valid_to is null")
                .param("o", team).query(UUID.class).single();
        assertThat(jdbc.sql("select base_id from org_stationing where organization_id = :o and kind = 'TEMPORARY'").param("o", team)
                .query(UUID.class).single()).isEqualTo(base);
        assertThat(service.runTemporaryLifecycle(start.plus(Duration.ofMinutes(5)))[0]).isGreaterThanOrEqualTo(1);
        assertThat(login("req").get("/restationing-requests/" + id).body().path("state").asText()).isEqualTo("ACTIVE_TEMPORARY");
        assertThat(service.runTemporaryLifecycle(end.plus(Duration.ofMinutes(5)))[1]).isGreaterThanOrEqualTo(1);
        assertThat(login("req").get("/restationing-requests/" + id).body().path("state").asText()).isEqualTo("TEMPORARY_RETURNED");
        Map<String, Object> temp = jdbc.sql("select end_reason, valid_to from org_stationing where organization_id = :o and kind = 'TEMPORARY'")
                .param("o", team).query().singleRow();
        assertThat(temp.get("end_reason")).isEqualTo("RETURNED");
        assertThat(jdbc.sql("select valid_to is null from org_stationing where id = :id").param("id", base).query(Boolean.class).single())
                .as("the permanent base is preserved").isTrue();
        assertThat(jdbc.sql("select event_type from stationing_outbox where organization_id = :o order by seq").param("o", team).query(String.class).list())
                .containsExactly("TEMPORARY_STATIONING_SCHEDULED", "TEMPORARY_STATIONING_STARTED", "TEMPORARY_STATIONING_ENDED");
        assertThat(jdbc.sql("select count(*) from deployment_area where request_id = cast(:id as uuid) and state = 'RETIRED'").param("id", id)
                .query(Long.class).single()).isEqualTo(2);
    }

    // ---- checks -----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("Checks: occupied ground blocks, a vacated site does not, footprint, deployment pair, range; beyond the range is flagged on every stage and decided by the final approver (ADR-078)")
    void checks() {
        // the proposed site over the other branch's site: occupied ground
        Map<String, Object> onOther = permanent(List.of(sec, team));
        onOther.put("site", Map.of("geometry", square(lat0, lng0 + 0.02, 0.0008), "shape", "COPY"));
        assertThat(problems(create("req", onOther))).anyMatch(p -> p.contains("يتداخل"));
        // over the requesting units' own site when every unit there moves: vacated, not a conflict
        Map<String, Object> onOwn = permanent(List.of(sec, team));
        onOwn.put("site", Map.of("geometry", square(lat0, lng0 + 0.0003, 0.0008), "shape", "COPY"));
        assertThat(problems(create("req", onOwn))).noneMatch(p -> p.contains("يتداخل"));
        // …but if a unit stays there, the site is occupied
        Map<String, Object> partial = new LinkedHashMap<>(onOwn);
        partial.put("scope", List.of(team.toString()));
        assertThat(problems(create("req", partial))).anyMatch(p -> p.contains("يتداخل"));
        // footprint beyond the policy maximum: not a refusal, a flag the approvers decide (ADR-087)
        Map<String, Object> big = permanent(List.of(sec));
        big.put("site", Map.of("geometry", square(lat0 - 0.03, lng0, 0.004), "shape", "DRAWN"));
        String bigId = create("req", big);
        JsonNode bigChecks = login("req").get("/restationing-requests/" + bigId + "/checks").body();
        assertThat(texts(bigChecks.path("problems"))).noneMatch(p -> p.contains("الحد الأقصى"));
        assertThat(bigChecks.path("areaOverMax").asBoolean()).isTrue();
        // one deployment area alone, with the policy requiring both
        Map<String, Object> one = permanent(List.of(sec));
        one.put("alternative", null);
        assertThat(problems(create("req", one))).anyMatch(p -> p.contains("مطلوبتان"));
        // a main area farther than its maximum is drawn and sent with a warning (owner, 28 Nov 2026): flagged, never refused,
        // and no written reason is asked — past the exception margin too
        Map<String, Object> far = permanent(List.of(sec));
        far.put("primary", square(lat0 - 0.01, lng0 + offsetLng(12_000), 0.002));
        far.put("alternative", square(lat0 - 0.01 + offsetLat(4_000), lng0 + offsetLng(12_000), 0.002));
        String farId = create("req", far);
        assertThat(problems(farId)).as("the main area 12 km away: a warning, not a refusal").isEmpty();
        JsonNode farLeg = login("req").get("/restationing-requests/" + farId + "/checks").body().path("legs").get(0);
        assertThat(farLeg.path("leg").asText()).isEqualTo("primary");
        assertThat(farLeg.path("status").asText()).isEqualTo("NEEDS_EXCEPTION");
        // nearer than its minimum still blocks a main area
        Map<String, Object> near = permanent(List.of(sec));
        near.put("primary", square(lat0 - 0.01, lng0 + offsetLng(3_000), 0.002));
        near.put("alternative", square(lat0 - 0.01 + offsetLat(4_000), lng0 + offsetLng(3_000), 0.002));
        assertThat(problems(create("req", near))).anyMatch(p -> p.contains("منطقة الانتشار الرئيسية خارج النطاق"));
        // the sub-area keeps its range: within the exception margin a written reason is needed (ADR-078), past it refused
        Map<String, Object> subMargin = permanent(List.of(sec));
        subMargin.put("alternative", square(lat0 - 0.01 + offsetLat(5_500), lng0 + offsetLng(6_000), 0.002));
        String subId = create("req", subMargin);
        assertThat(problems(subId)).anyMatch(p -> p.contains("منطقة الانتشار الفرعية تتجاوز المسموح"));
        subMargin.put("exceptions", Map.of("alternative", "الأرض الخالية الوحيدة للفرعية"));
        login("req").put("/restationing-requests/" + subId + "/content", subMargin);
        assertThat(problems(subId)).isEmpty();
        Map<String, Object> subFar = permanent(List.of(sec));
        subFar.put("alternative", square(lat0 - 0.01 + offsetLat(7_000), lng0 + offsetLng(6_000), 0.002));
        assertThat(problems(create("req", subFar))).anyMatch(p -> p.contains("منطقة الانتشار الفرعية خارج النطاق"));
        // a main area just past its maximum: no reason needed; one written is carried with the flag
        Map<String, Object> margin = permanent(List.of(sec));
        margin.put("primary", square(lat0 - 0.01, lng0 + offsetLng(8_500), 0.002));
        margin.put("alternative", square(lat0 - 0.01 + offsetLat(4_000), lng0 + offsetLng(8_500), 0.002));
        String mid = create("req", margin);
        assertThat(problems(mid)).as("past its maximum a main area needs no written reason").isEmpty();
        margin.put("exceptions", Map.of("primary", "طريق الوصول الوحيد يمر من هناك"));
        login("req").put("/restationing-requests/" + mid + "/content", margin);
        assertThat(problems(mid)).isEmpty();
        assertThat(login("req").get("/restationing-requests/" + mid).body().path("exceedsPolicy")).as("a draft is not flagged yet").isEmpty();
        Res s = login("req").post("/restationing-requests/" + mid + "/submit", Map.of());
        assertThat(keys(s.body().path("route"))).as("no exception stage: the final stage decides it").containsExactly("H:" + sec, "H:" + dept, "H:" + top);
        assertThat(jdbc.sql("select detail::text from audit_event where entity_id = :id and action = 'RESTATIONING_SUBMITTED'").param("id", mid)
                .query(String.class).single()).as("O-17: the written reason is audited with the submission").contains("طريق الوصول الوحيد");
        // flagged on every stage, with the excess
        for (String who : List.of("apSec", "req")) {
            JsonNode flag = login(who).get("/restationing-requests/" + mid).body().path("exceedsPolicy");
            assertThat(flag).as(who).hasSize(1);
            assertThat(flag.get(0).path("leg").asText()).isEqualTo("primary");
            assertThat(flag.get(0).path("excessM").asLong()).as("about 500 m beyond the 8,000 m maximum").isBetween(300L, 700L);
            assertThat(flag.get(0).path("allowedMaxM").asLong()).isEqualTo(8000L);
            assertThat(flag.get(0).path("reason").asText()).isEqualTo("طريق الوصول الوحيد يمر من هناك");
        }
        assertThat(login("apSec").get("/restationing-requests").body().findValues("exceedsPolicy").stream().anyMatch(JsonNode::asBoolean))
                .as("the list marks it too").isTrue();
        decide("apSec", mid, "APPROVE");
        decide("apDept", mid, "APPROVE");
        assertThat(login("apTop").get("/restationing-requests/" + mid).body().path("can").path("decide").asBoolean())
                .as("the final approver decides the excess with the request").isTrue();
        // the final approver's normal decisions: a return for changes …
        Res back = login("apTop").post("/restationing-requests/" + mid + "/decision", Map.of("decision", "RETURN", "reason", "قرّب منطقة الانتشار"));
        assertThat(back.body().path("state").asText()).isEqualTo("RETURNED_FOR_CHANGES");
        assertThat(jdbc.sql("select detail::text from audit_event where entity_id = :id and action = 'RESTATIONING_RETURNED'").param("id", mid)
                .query(String.class).single()).as("the decision records the excess it covered").contains("exceedsPolicy").contains("excessM");
        // … then, sent again unchanged, approval
        Res again = login("req").post("/restationing-requests/" + mid + "/submit", Map.of("reason", "الطريق الوحيد؛ أبقيت المنطقة"));
        assertThat(again.status()).as(again.toString()).isEqualTo(200);
        assertThat(decide("apTop", mid, "APPROVE").body().path("state").asText()).as("ADR-095: the final approval activates").isEqualTo("ACTIVATED_PERMANENT");
        assertThat(jdbc.sql("select detail::text from audit_event where entity_id = :id and action = 'RESTATIONING_STAGE_APPROVED' and detail->>'stage' = :st")
                .param("id", mid).param("st", "H:" + top).query(String.class).single()).contains("exceedsPolicy");

        // and a rejection by the final approver ends it
        String far2 = create("req", margin);
        assertThat(login("req").post("/restationing-requests/" + far2 + "/submit", Map.of()).status()).isEqualTo(200);
        decide("apSec", far2, "APPROVE");
        decide("apDept", far2, "APPROVE");
        Res no = login("apTop").post("/restationing-requests/" + far2 + "/decision", Map.of("decision", "REJECT", "reason", "التجاوز غير مبرر"));
        assertThat(no.body().path("state").asText()).isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("ADR-139: the list says the stage and its number, a rejected request says who refused it and why, and is asked for again without building it anew")
    void rejectedIsSentAgain() {
        String id = create("req", permanent(List.of(sec, team)));
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).isEqualTo(200);
        assertThat(login("req").post("/restationing-requests/" + id + "/resend", Map.of()).status()).as("only a rejected one").isEqualTo(400);
        assertThat(decide("apSec", id, "APPROVE").status()).isEqualTo(200);
        JsonNode waiting = row("apDept", id);
        assertThat(waiting.path("stageNo").asInt()).isEqualTo(2);
        assertThat(waiting.path("stageCount").asInt()).isEqualTo(3);
        assertThat(waiting.path("myTurn").asBoolean()).isTrue();
        assertThat(texts(waiting.path("waitingAt"))).containsExactly("وحدة DEPT");
        assertThat(waiting.path("since").asText()).isNotBlank();

        Res no = login("apDept").post("/restationing-requests/" + id + "/decision", Map.of("decision", "REJECT", "reason", "الموقع غير مناسب"));
        assertThat(no.body().path("state").asText()).as(no.toString()).isEqualTo("REJECTED");
        assertThat(no.body().path("can").path("resend").asBoolean()).as("not the approver's to ask for").isFalse();
        JsonNode refused = row("req", id);
        assertThat(refused.has("currentStage")).as("it waits for nobody").isFalse();
        assertThat(refused.path("rejected").path("reason").asText()).isEqualTo("الموقع غير مناسب");
        assertThat(refused.path("rejected").path("stage").asText()).isEqualTo("اعتماد الإدارة");
        assertThat(refused.path("rejected").path("by").asText()).isNotBlank();
        assertThat(refused.path("resend").asBoolean()).isTrue();

        assertThat(login("apDept").post("/restationing-requests/" + id + "/resend", Map.of()).status()).isEqualTo(403);
        assertThat(login("stranger").post("/restationing-requests/" + id + "/resend", Map.of()).status()).isEqualTo(404);
        Res again = login("req").post("/restationing-requests/" + id + "/resend", Map.of());
        assertThat(again.status()).as(again.toString()).isEqualTo(200);
        String copy = again.body().path("id").asText();
        assertThat(copy).isNotEqualTo(id);
        assertThat(again.body().path("state").asText()).isEqualTo("DRAFT");
        assertThat(again.body().path("copiedFrom").path("id").asText()).isEqualTo(id);
        assertThat(again.body().path("content")).as("nothing to draw again").isEqualTo(no.body().path("content"));
        assertThat(login("req").post("/restationing-requests/" + id + "/resend", Map.of()).body().path("id").asText()).as("asked twice: the same draft").isEqualTo(copy);
        Res old = login("req").get("/restationing-requests/" + id);
        assertThat(old.body().path("state").asText()).as("the rejected one stays in the record").isEqualTo("REJECTED");
        assertThat(old.body().path("resentAs").path("id").asText()).isEqualTo(copy);
        Res sent = login("req").post("/restationing-requests/" + copy + "/submit", Map.of());
        assertThat(sent.body().path("state").asText()).as(sent.toString()).isEqualTo("UNDER_REVIEW");
    }

    private JsonNode row(String who, String id) {
        for (JsonNode n : login(who).get("/restationing-requests").body()) {
            if (id.equals(n.path("id").asText())) {
                return n;
            }
        }
        throw new AssertionError("not in the list: " + id);
    }

    @Test
    @DisplayName("Cross-branch (O-03, O-03b): never moved implicitly; an explicit inclusion adds the other unit's approval")
    void crossBranchInclusion() {
        person("apOsec", seatRole(), otherSec);
        Map<String, Object> c = permanent(List.of(sec, otherSec));
        String id = create("req", c);
        assertThat(problems(id)).as("another branch's unit is never in scope without a decision").anyMatch(p -> p.contains("خارج فرع"));
        c.put("occupants", Map.of(otherSec.toString(), "INCLUDED"));
        login("req").put("/restationing-requests/" + id + "/content", c);
        assertThat(problems(id)).isEmpty();
        Res s = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        JsonNode route = s.body().path("route");
        assertThat(keys(route)).as("the inclusion is decided before the final stage").containsExactly("H:" + sec, "H:" + dept,
                "C:OTHER_UNIT:" + otherSec + ":" + otherSec, "H:" + top);
        assertThat(texts(route.get(2).path("satisfies"))).anyMatch(t -> t.contains("وحدة OSEC"));
        decide("apSec", id, "APPROVE");
        decide("apDept", id, "APPROVE");
        assertThat(decide("apTop", id, "APPROVE").status()).as("the other unit decides first").isEqualTo(403);
        assertThat(decide("apOsec", id, "APPROVE").status()).isEqualTo(200);
        assertThat(decide("apTop", id, "APPROVE").body().path("state").asText()).as("ADR-095: the final approval activates").isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("Policy version locking: a submitted request keeps the version it was submitted under")
    void policyVersionLocked() {
        String id = create("req", permanent(List.of(sec)));
        int pinned = login("req").post("/restationing-requests/" + id + "/submit", Map.of()).body().path("policyVersion").asInt();
        // a later version with a smaller footprint maximum does not reach the submitted request
        Map<String, Object> body = new LinkedHashMap<>();
        Map<String, Object> values = new LinkedHashMap<>(json(pinned));
        values.put("maxFootprintAreaM2", 1000);
        body.put("values", values);
        body.put("reason", "تشديد حد المساحة");
        body.put("reference", "اختبار 2");
        assertThat(login("sysadmin").post("/stationing/policy/versions", body).status()).isEqualTo(200);
        JsonNode checks = login("req").get("/restationing-requests/" + id + "/checks").body();
        assertThat(checks.path("policyVersion").asInt()).isEqualTo(pinned);
        assertThat(checks.path("ok").asBoolean()).isTrue();
        String fresh = create("req", permanent(List.of(sec)));
        JsonNode draft = login("req").get("/restationing-requests/" + fresh + "/checks").body();
        assertThat(draft.path("policyVersion").asInt()).as("a draft is checked against the version in force").isGreaterThan(pinned);
        assertThat(draft.path("areaOverMax").asBoolean()).as("the new, smaller maximum flags the draft (ADR-087)").isTrue();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> json(int version) {
        try {
            return JSON.readValue(jdbc.sql("select policy_values::text from stationing_policy_version where version = :v").param("v", version)
                    .query(String.class).single(), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("Policy studio: dry-run validation for the System Administrator only; the levels Oracle sends")
    void policyStudioEndpoints() {
        Map<String, Object> values = new LinkedHashMap<>(json(latestVersion()));
        assertThat(login("sysadmin").post("/stationing/policy/validate", Map.of("values", values)).body().path("ok").asBoolean()).isTrue();
        values.put("terrainClassPriority", List.of("UNKNOWN_CLASS"));
        JsonNode bad = login("sysadmin").post("/stationing/policy/validate", Map.of("values", values)).body();
        assertThat(bad.path("ok").asBoolean()).isFalse();
        assertThat(texts(bad.path("problems"))).anyMatch(p -> p.contains("UNKNOWN_CLASS"));
        assertThat(login("req").post("/stationing/policy/validate", Map.of("values", values)).status()).isEqualTo(403);
        int versions = jdbc.sql("select count(*) from stationing_policy_version").query(Integer.class).single();
        assertThat(versions).as("a dry run writes nothing").isEqualTo(latestVersion());
        JsonNode levels = login("sysadmin").get("/stationing/hierarchy-levels").body();
        List<Integer> seen = new ArrayList<>();
        levels.forEach(l -> seen.add(l.path("level").asInt()));
        assertThat(seen).contains(6, 7, 8, 10);
    }

    int latestVersion() {
        return jdbc.sql("select max(version) from stationing_policy_version").query(Integer.class).single();
    }

    @Test
    @DisplayName("Requestable units: exactly where «طلب إعادة التمركز» acts, depth-ordered; enough to create without a view right")
    void requestableUnits() {
        person("reqOnly", role("RSONLY", "ORGANIZATION", "CREATE_RESTATIONING"), sec);
        JsonNode units = login("reqOnly").get("/restationing-requests/units").body();
        assertThat(units.size()).isEqualTo(2);
        assertThat(units.get(0).path("id").asText()).isEqualTo(sec.toString());
        assertThat(units.get(0).path("depth").asInt()).isZero();
        assertThat(units.get(1).path("id").asText()).isEqualTo(team.toString());
        assertThat(units.get(1).path("depth").asInt()).isEqualTo(1);
        assertThat(login("apSec").get("/restationing-requests/units").body().size()).as("a seat alone requests nothing").isZero();
        assertThat(login("reqOnly").get("/organizations/tree").status()).as("the general tree stays a view right").isEqualTo(403);
        Res created = login("reqOnly").post("/restationing-requests", Map.of("requestingUnitId", sec.toString(), "content", permanent(List.of(team))));
        assertThat(created.status()).as(created.toString()).isEqualTo(200);
    }

    @Test
    @DisplayName("«حذف المسودة» (ADR-125): a draft never sent is removed by its unit's requester and audited; a sent request is not")
    void deleteDraft() {
        String draft = create("req", permanent(List.of(team)));
        assertThat(login("req").get("/restationing-requests/" + draft).body().path("can").path("deleteDraft").asBoolean()).isTrue();
        assertThat(login("apSec").delete("/restationing-requests/" + draft).status()).as("an approver does not delete it").isEqualTo(403);
        Res gone = login("req").delete("/restationing-requests/" + draft);
        assertThat(gone.status()).as(gone.toString()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from restationing_request where id = cast(:id as uuid)").param("id", draft).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from audit_event where action = 'RESTATIONING_DRAFT_DELETED' and entity_id = :id")
                .param("id", draft).query(Integer.class).single()).isEqualTo(1);
        // the unit may ask again at once
        String sent = create("req", permanent(List.of(team)));
        assertThat(login("req").post("/restationing-requests/" + sent + "/submit", Map.of()).status()).isEqualTo(200);
        assertThat(login("req").get("/restationing-requests/" + sent).body().path("can").path("deleteDraft").asBoolean()).isFalse();
        assertThat(login("req").delete("/restationing-requests/" + sent).status()).as("a sent request is cancelled, never deleted").isEqualTo(400);
    }

    // ---- the proposed site geometry (owner, 4 Nov 2026) -----------------------------------------------------

    @Autowired
    RestationingChecks checks;

    @Test
    @DisplayName("Site geometry parity: PostGIS gives the client's verdict on every shared case (siteGeometryCases.json)")
    void siteGeometryParity() throws Exception {
        JsonNode cases = JSON.readTree(java.nio.file.Files.readString(java.nio.file.Path.of("..", "frontend", "src", "lib", "siteGeometryCases.json")))
                .path("cases");
        assertThat(cases.size()).isGreaterThanOrEqualTo(10);
        for (JsonNode c : cases) {
            String problem = checks.siteProblem(JSON.writeValueAsString(c.path("geometry")));
            assertThat(problem == null).as(c.path("name").asText() + ": " + problem).isEqualTo(c.path("valid").asBoolean());
            if (c.has("serverAreaM2")) {
                double area = jdbc.sql("select ST_Area(ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326)::geography)").param("g", JSON.writeValueAsString(c.path("geometry")))
                        .query(Double.class).single();
                assertThat(area).as("the area the client is held to: " + c.path("name").asText()).isCloseTo(c.path("serverAreaM2").asDouble(), org.assertj.core.data.Offset.offset(0.01));
            }
        }
    }

    @Test
    @DisplayName("A site of several parts: submitted, approved and activated as the same MultiPolygon; audited with its parts and area")
    void multiPolygonSite() throws Exception {
        Map<String, Object> c = permanent(List.of(team));
        double lat = lat0 - 0.01;
        c.put("site", Map.of("geometry", multi(lat, lng0), "shape", "COPY"));
        String id = create("req", c);
        Res sub = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(sub.status()).as(sub.toString()).isEqualTo(200);
        assertThat(sub.body().path("content").path("site").path("geometry").path("coordinates").size()).isEqualTo(3);
        decide("apSec", id, "APPROVE");
        decide("apDept", id, "APPROVE");
        decide("apTop", id, "APPROVE");
        Res act = login("activator").post("/restationing-requests/" + id + "/activate", Map.of());
        assertThat(act.status()).as(act.toString()).isEqualTo(200);
        Map<String, Object> g = jdbc.sql("""
                select v.geometry_type, ST_NumGeometries(v.geom) as parts, ST_Area(v.geom::geography) as area
                  from restationing_request r join site_geometry_version v on v.site_id = r.site_id where r.id = cast(:id as uuid)""")
                .param("id", id).query().singleRow();
        assertThat(g.get("geometry_type")).as("the activated site is the submitted geometry, not a regenerated one").isEqualTo("MultiPolygon");
        assertThat(((Number) g.get("parts")).intValue()).isEqualTo(3);
        JsonNode submitted = JSON.readTree(jdbc.sql("select detail::text from audit_event where entity_id = :id and action = 'RESTATIONING_SUBMITTED'")
                .param("id", id).query(String.class).single()).path("site");
        assertThat(submitted.path("type").asText()).isEqualTo("MultiPolygon");
        assertThat(submitted.path("parts").asInt()).isEqualTo(3);
        assertThat(submitted.path("sha256").asText()).hasSize(64);
        assertThat(Math.abs(submitted.path("areaM2").asDouble() - ((Number) g.get("area")).doubleValue())).isLessThan(2.0);
        assertThat(jdbc.sql("select content -> 'site' -> 'geometry' ->> 'type' from restationing_revision where request_id = cast(:id as uuid)")
                .param("id", id).query(String.class).single()).as("the submitted revision keeps the geometry").isEqualTo("MultiPolygon");
    }

    @Test
    @DisplayName("An invalid site of several parts (two overlapping parts) is refused by the checks and at submission")
    void invalidMultiPolygonSite() {
        Map<String, Object> c = permanent(List.of(team));
        double lat = lat0 - 0.01;
        c.put("site", Map.of("geometry", Map.of("type", "MultiPolygon", "coordinates", List.of(
                List.of(ring(lat, lng0, 0.0008)), List.of(ring(lat + 0.0004, lng0 + 0.0004, 0.0008)))), "shape", "EDITED"));
        String id = create("req", c);
        assertThat(problems(id)).anyMatch(x -> x.startsWith("حدود الموقع المقترح"));
        assertThat(login("req").post("/restationing-requests/" + id + "/submit", Map.of()).status()).isEqualTo(400);
    }

    /** Three square parts around (lat, lng), far enough apart to be one valid MultiPolygon. */
    static Map<String, Object> multi(double lat, double lng) {
        return Map.of("type", "MultiPolygon", "coordinates", List.of(List.of(ring(lat, lng, 0.0006)), List.of(ring(lat, lng + 0.003, 0.0004)),
                List.of(ring(lat + 0.003, lng, 0.0004))));
    }

    static List<List<Double>> ring(double lat, double lng, double h) {
        return List.of(List.of(lng - h, lat - h), List.of(lng + h, lat - h), List.of(lng + h, lat + h), List.of(lng - h, lat + h), List.of(lng - h, lat - h));
    }

    @Test
    @DisplayName("Visibility: the requester, viewers of the units and the deciders see a request; others get 404")
    void visibility() {
        String id = create("req", permanent(List.of(sec)));
        login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(login("apSec").get("/restationing-requests/" + id).status()).isEqualTo(200);
        assertThat(login("stranger").get("/restationing-requests/" + id).status()).isEqualTo(404);
        assertThat(login("stranger").get("/restationing-requests").body().findValuesAsText("id")).doesNotContain(id);
        assertThat(login("apOther").post("/restationing-requests/" + id + "/decision", Map.of("decision", "APPROVE")).status()).isEqualTo(404);
    }

}
