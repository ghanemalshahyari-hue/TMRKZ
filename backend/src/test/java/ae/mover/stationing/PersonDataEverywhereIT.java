package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * ADR-152 (owner, 30 Dec 2026): what the directory states about a person — number, rank, position, main unit and unit — is the
 * same on every screen that shows them: their own session, the request and its list, the stamps, the account card, the search.
 */
class PersonDataEverywhereIT extends RestationingTestBase {

    private String mainNumber;

    private UUID id(String who) {
        return UUID.fromString(login(who).get("/me").body().path("id").asText());
    }

    private void states(UUID person, String number, String rank, String position, String unit) {
        jdbc.sql("""
                insert into person_directory_profile(person_id, issuer, employee_number, rank, position, unit_name, main_unit_external_id,
                                                     main_unit_name, observed_at)
                values (:p, 'urn:test', :n, :r, :pos, :u, :m, 'اسم الرئيسية في الدليل', now())""")
                .param("p", person).param("n", number).param("r", rank).param("pos", position).param("u", unit).param("m", mainNumber).update();
    }

    private static void same(JsonNode n, String rank, String position, String mainUnit, String unit) {
        assertThat(n.path("rank").asText()).as(n.toString()).isEqualTo(rank);
        assertThat(n.path("position").asText()).isEqualTo(position);
        assertThat(n.path("mainUnit").asText()).isEqualTo(mainUnit);
        assertThat(n.path("unit").asText()).isEqualTo(unit);
    }

    @Test
    @DisplayName("WHO-1 one person, the directory's data, the same on every screen; none of it gives a permission")
    void everywhere() {
        jdbc.sql("update hr_source set enabled = false").update();
        UUID main = jdbc.sql("select parent_id from organization where id = :t").param("t", team).query(UUID.class).single();
        mainNumber = jdbc.sql("select source_external_id from organization where id = :o").param("o", main).query(String.class).single();
        String mainName = jdbc.sql("select name from organization where id = :o").param("o", main).query(String.class).single();
        String teamName = jdbc.sql("select name from organization where id = :o").param("o", team).query(String.class).single();
        person("am", role("WHOAM", "ALL", "MANAGE_ACCESS", "VIEW"), top);
        UUID req = id("req");
        UUID approver = id("apTop");
        JsonNode before = login("req").get("/me").body().path("permissions");
        states(req, "N-" + sfx, "نقيب", "ضابط عمليات", teamName);
        states(approver, "A-" + sfx, "عقيد", "قائد", null);

        same(login("req").get("/me").body().path("who"), "نقيب", "ضابط عمليات", mainName, teamName);
        assertThat(login("req").get("/me").body().path("permissions")).isEqualTo(before);

        String request = create("req", permanent(List.of(team)));
        assertThat(login("req").post("/restationing-requests/" + request + "/submit", java.util.Map.of()).status()).isEqualTo(200);
        same(login("apTop").get("/restationing-requests/" + request).body().path("requester"), "نقيب", "ضابط عمليات", mainName, teamName);
        JsonNode listed = null;
        for (JsonNode r : login("req").get("/restationing-requests").body()) {
            listed = r.path("id").asText().equals(request) ? r : listed;
        }
        assertThat(listed).isNotNull();
        assertThat(listed.path("requester").path("rank").asText()).isEqualTo("نقيب");
        assertThat(listed.path("requester").has("employeeNo")).as("the list names, the request tells").isFalse();
        for (String a : List.of("apSec", "apDept", "apTop")) {
            decide(a, request, "APPROVE");
        }
        JsonNode done = login("req").get("/restationing-requests/" + request).body();
        assertThat(done.path("route").findValues("rank").toString()).contains("عقيد");
        // the stamps are drawn for a final-approval stage; this policy ends with a level of the hierarchy
        jdbc.sql("update restationing_stage set kind = 'FINAL', unit_id = null where request_id = :r and decided_by = :p").param("r", UUID.fromString(request))
                .param("p", approver).update();
        JsonNode stamp = login("req").get("/restationing-requests/" + request + "/stamps").body().path("final");
        assertThat(stamp.path("rank").asText()).as(stamp.toString()).isEqualTo("عقيد");
        assertThat(stamp.path("position").asText()).isEqualTo("قائد");

        same(login("am").get("/access/workspace/people/" + req).body(), "نقيب", "ضابط عمليات", mainName, teamName);
        String number = jdbc.sql("select employee_no from person where id = :p").param("p", req).query(String.class).single();
        JsonNode found = login("am").get("/access/new-user/search?q=" + number).body().path("people").path(0);
        assertThat(found.path("rank").asText()).as(found.toString()).isEqualTo("نقيب");
        assertThat(found.path("unitName").asText()).isEqualTo(teamName);
    }
}
