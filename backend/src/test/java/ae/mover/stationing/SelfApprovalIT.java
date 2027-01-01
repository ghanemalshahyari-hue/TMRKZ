package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/** «اعتماد مقدّم الطلب لطلبه» (owner, 31 Dec 2026; ADR-171). */
class SelfApprovalIT extends RestationingTestBase {

    @BeforeEach
    void noRules() {
        jdbc.sql("delete from self_approval_unit").update();
    }

    private static Map<String, Object> rule(UUID unit, boolean below, boolean chain, boolean ops) {
        return Map.of("unitId", unit.toString(), "below", below, "chain", chain, "unitOperations", ops);
    }

    private String sent(String who) {
        String id = create(who, permanent(List.of(team)));
        Res r = login(who).post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return id;
    }

    @Test
    @DisplayName("SA-1: nobody approves their own request; in a unit the administrator named they approve the stages they hold the right of, never the final one")
    void namedUnits() {
        String both = role("SABOTH", "ORGANIZATION", "VIEW", "CREATE_RESTATIONING", "APPROVE_HIERARCHY");
        // holds the seats of the section, the department and the top unit, the last of which is the final approval
        UUID me = person("both", both, sec);
        for (UUID u : List.of(dept, top)) {
            jdbc.sql("insert into membership(id, person_id, role_code, organization_id, valid_from) select gen_random_uuid(), :p, role_code, :o, valid_from from membership where person_id = :p limit 1")
                    .param("p", me).param("o", u).update();
        }
        String id = sent("both");
        Res no = decide("both", id, "APPROVE");
        assertThat(no.status()).isEqualTo(403);
        assertThat(no.code()).isEqualTo("SEPARATION_OF_DUTIES");

        assertThat(login("both").put("/stationing/self-approval", rule(dept, true, true, false)).status()).as("the system administrator only").isEqualTo(403);
        assertThat(login("sysadmin").put("/stationing/self-approval", rule(dept, true, false, false)).status()).as("no stage chosen").isEqualTo(400);
        assertThat(login("sysadmin").post("/stationing/self-approval/people", rule(dept, true, true, false)).body()).as("who benefits, before saving").hasSize(1);
        // the department alone does not reach the section under it
        assertThat(login("sysadmin").put("/stationing/self-approval", rule(dept, false, true, false)).status()).isEqualTo(200);
        assertThat(decide("both", id, "APPROVE").status()).isEqualTo(403);
        // unit operations only: the hierarchy stays with somebody else
        assertThat(login("sysadmin").put("/stationing/self-approval", rule(dept, true, false, true)).status()).isEqualTo(200);
        assertThat(decide("both", id, "APPROVE").status()).isEqualTo(403);

        JsonNode list = login("sysadmin").put("/stationing/self-approval", rule(dept, true, true, false)).body();
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("under").asInt()).as("the section and the team").isEqualTo(2);
        assertThat(list.get(0).path("people")).hasSize(1);
        Res first = decide("both", id, "APPROVE");
        assertThat(first.status()).as(first.toString()).isEqualTo(200);
        assertThat(first.body().path("route").get(0).path("ownRequest").asBoolean()).as("written as their own approval").isTrue();
        assertThat(decide("both", id, "APPROVE").status()).as("the next stage they hold").isEqualTo(200);
        assertThat(decide("both", id, "APPROVE").status()).as("the final approval stays with somebody else").isEqualTo(403);
        assertThat(decide("apTop", id, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
    }

    @Test
    @DisplayName("SA-2: the rule gives nobody a right, and once removed the request needs another approver")
    void noRightAndRemoval() {
        assertThat(login("sysadmin").put("/stationing/self-approval", rule(sec, true, true, true)).status()).isEqualTo(200);
        String id = sent("req");
        assertThat(decide("req", id, "APPROVE").status()).as("the requester holds no approver's right").isEqualTo(403);
        person("both2", role("SABOTH2", "ORGANIZATION", "VIEW", "CREATE_RESTATIONING", "APPROVE_HIERARCHY"), sec);
        login("req").post("/restationing-requests/" + id + "/cancellation", Map.of("reason", "طلب آخر بدلاً منه"));
        String mine = sent("both2");
        assertThat(login("sysadmin").delete("/stationing/self-approval/" + sec).body()).isEmpty();
        assertThat(decide("both2", mine, "APPROVE").code()).isEqualTo("SEPARATION_OF_DUTIES");
        assertThat(decide("apSec", mine, "APPROVE").status()).isEqualTo(200);
    }
}
