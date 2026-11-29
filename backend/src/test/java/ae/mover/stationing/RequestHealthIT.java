package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «صحة الطلبات» (owner, 20 Nov 2026) for the stages that have no unit of their own — unit operations and the final approval by
 * permission — which the nearest scope covering the requesting unit decides. Found in the owner's scenario run of 28 Nov 2026:
 * such a stage was always taken as held, so a request that nobody could decide showed «HEALTHY».
 */
class RequestHealthIT extends RestationingTestBase {

    @Test
    @DisplayName("Request health: a unit-operations stage no grant covers is STUCK / NO_HOLDER; once covered, it is only waiting")
    void unitOperationsWithoutHolder() throws Exception {
        int version = jdbc.sql("select max(version) from stationing_policy_version").query(Integer.class).single();
        @SuppressWarnings("unchecked")
        Map<String, Object> values = new LinkedHashMap<>(JSON.readValue(jdbc.sql("select policy_values::text from stationing_policy_version where version = :v")
                .param("v", version).query(String.class).single(), Map.class));
        values.put("approvalStages", Map.of("unitOperations", true, "finalByPermission", false, "fyiBeforeActivation", false));
        Res published = login("sysadmin").post("/stationing/policy/versions", Map.of("values", values, "reason", "خطوة عمليات الوحدة", "reference", "صحة الطلبات"));
        assertThat(published.status()).as(published.toString()).isEqualTo(200);

        String id = create("req", permanent(List.of(sec)));
        Res submitted = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(submitted.status()).as(submitted.toString()).isEqualTo(200);
        // the hierarchy decides as far as it can; the next open stage is the unit operations nobody covers
        for (String who : List.of("apSec", "apDept", "apTop")) {
            decide(who, id, "APPROVE");
        }
        JsonNode health = login("sysadmin").get("/system/request-health/" + id).body();
        JsonNode open = null;
        for (JsonNode s : health.path("stages")) {
            if (!s.path("decided").asBoolean()) {
                open = s;
                break;
            }
        }
        assertThat(open).as(health.toString()).isNotNull();
        assertThat(open.path("permission").asText()).isEqualTo("DECIDE_UNIT_OPERATIONS");
        assertThat(health.path("health").asText()).as(health.toString()).isEqualTo("STUCK");
        assertThat(health.path("reason").path("code").asText()).isEqualTo("NO_HOLDER");

        // a unit-operations approver over the branch: the same request is only waiting for that decision now
        person("opsTop", role("RSOPS", "ORGANIZATION", "DECIDE_UNIT_OPERATIONS", "VIEW"), top);
        JsonNode after = login("sysadmin").get("/system/request-health/" + id).body();
        assertThat(after.path("health").asText()).as(after.toString()).isEqualTo("HEALTHY");
        assertThat(after.path("reason").path("code").asText()).isEqualTo("WAITING_DECISION");
    }
}
