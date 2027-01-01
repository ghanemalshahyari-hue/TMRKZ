package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «مسافة الأمان» and reserved ground (owner, 29 Dec 2026; ADR-149): the distance to other units' ground is measured edge to
 * edge and always shown; the policy may refuse a nearer one and warn about the next; a sent request holds its ground.
 * team asks for a place about 2.1 km from the camp of «الجهة الأخرى»; its own section's camp, 1 km away, is its own camp.
 */
class SeparationIT extends RestationingTestBase {

    private JsonNode checks(String who, String id) {
        Res r = login(who).get("/restationing-requests/" + id + "/checks");
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private static JsonNode near(JsonNode checks, String part, String name) {
        // a camp is shown by the digits of its code (ADR-169)
        String shown = RestationingChecks.occupiedLabel(name);
        for (JsonNode n : checks.path("near")) {
            if (n.path("part").asText().equals(part) && n.path("name").asText().endsWith(shown)) {
                return n;
            }
        }
        return null;
    }

    private Res publish(Double block, Double warn) throws Exception {
        String now = jdbc.sql("select policy_values::text from stationing_policy_version order by version desc limit 1").query(String.class).single();
        @SuppressWarnings("unchecked")
        Map<String, Object> values = JSON.readValue(now, LinkedHashMap.class);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("blockM", block);
        s.put("warnM", warn);
        values.put("separation", s);
        return login("sysadmin").post("/stationing/policy/versions", Map.of("values", values, "reason", "ضبط مسافة الأمان", "reference", "اختبار الأمان"));
    }

    private Res submit(String who, String id) {
        return login(who).post("/restationing-requests/" + id + "/submit", Map.of());
    }

    @Test
    @DisplayName("SP-1 the distance is shown without any limit, edge to edge; the unit's name only to who may see it; its own camp is left out")
    void shownWithoutLimits() {
        String id = create("req", permanent(List.of(team)));
        JsonNode c = checks("req", id);
        JsonNode n = near(c, "site", "SOTH-" + sfx);
        assertThat(n).as(c.toString()).isNotNull();
        assertThat(n.path("distanceM").asInt()).as("edge to edge, not centre to centre").isBetween(2050, 2250);
        assertThat(n.path("level").asText()).isEqualTo("OK");
        assertThat(n.path("unit").isNull()).as("the requester may not see that unit").isTrue();
        assertThat(n.has("units")).as("no unit id leaves the server").isFalse();
        String shown = RestationingChecks.occupiedLabel("SSEC-" + sfx); // both camps of a test share these digits: one line, the other's
        assertThat(java.util.stream.StreamSupport.stream(c.path("near").spliterator(), false)
                .filter(x -> "site".equals(x.path("part").asText()) && shown.equals(x.path("name").asText())).count()).as("its own camp is left out").isEqualTo(1);
        assertThat(near(c, "primary", "SOTH-" + sfx)).isNotNull();
        assertThat(submit("req", id).status()).isEqualTo(200);
        assertThat(near(checks("apTop", id), "site", "SOTH-" + sfx).path("unit").asText()).isEqualTo("وحدة OSEC");
    }

    @Test
    @DisplayName("SP-2 nearer than the first limit is not sent; between the two it is sent with a warning")
    void blockAndWarn() throws Exception {
        assertThat(publish(3000.0, 4000.0).status()).isEqualTo(200);
        String id = create("req", permanent(List.of(team)));
        assertThat(problems(id)).anyMatch(p -> p.contains("موقع إعادة التمركز أقرب من مسافة الأمان") && p.contains(RestationingChecks.occupiedLabel("SOTH-" + sfx)) && p.contains("3000"));
        assertThat(submit("req", id).status()).isBetween(400, 422);

        assertThat(publish(1000.0, 3000.0).status()).isEqualTo(200);
        JsonNode c = checks("req", id);
        assertThat(near(c, "site", "SOTH-" + sfx).path("level").asText()).isEqualTo("WARN");
        assertThat(texts(c.path("problems"))).noneMatch(p -> p.contains("مسافة الأمان"));
        Res sent = submit("req", id);
        assertThat(sent.status()).as(sent.toString()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from audit_event where entity_id = :i and detail::text like '%رقم%' and detail::text like '%distanceM%'")
                .param("i", id).query(Long.class).single()).as("the warning is on the record").isPositive();

        Res wrong = publish(3000.0, 2000.0);
        assertThat(wrong.status()).as("the warning distance is the larger of the two").isBetween(400, 422);
    }

    @Test
    @DisplayName("SP-3 a sent request holds its ground against others, never against itself, and is decided to its end as before")
    void reserved() {
        String first = create("req", permanent(List.of(team)));
        person("reqOther", role("RSREQ2", "ORGANIZATION", "CREATE_RESTATIONING", "VIEW"), other);
        Res made = login("reqOther").post("/restationing-requests", Map.of("requestingUnitId", otherSec.toString(), "content", permanent(List.of(otherSec))));
        assertThat(made.status()).as(made.toString()).isEqualTo(200);
        String second = made.body().path("id").asText();
        assertThat(texts(checks("reqOther", second).path("problems"))).as("a draft holds nothing").noneMatch(p -> p.contains("قيد الاعتماد"));

        assertThat(submit("req", first).status()).isEqualTo(200);
        String number = login("req").get("/restationing-requests/" + first).body().path("number").asText();
        List<String> held = texts(checks("reqOther", second).path("problems"));
        assertThat(held).as(held.toString()).anyMatch(p -> p.contains("الموقع المقترح") && p.contains(number) && p.contains("قيد الاعتماد"))
                .anyMatch(p -> p.contains("منطقة الانتشار الرئيسية في الطلب " + number)).noneMatch(p -> p.contains("TEAM"));
        assertThat(submit("reqOther", second).status()).isBetween(400, 422);
        assertThat(texts(checks("req", first).path("problems"))).as("not against itself").isEmpty();

        JsonNode ground = login("reqOther").get("/restationing-requests/occupied-ground?moving=" + otherSec).body();
        assertThat(ground.toString()).contains("\"pending\":\"PENDING\"");
        assertThat(login("req").get("/restationing-requests/occupied-ground?moving=" + team).body().toString()).doesNotContain(number);

        // the first is decided to its end as before, and then its ground is simply occupied
        decide("apSec", first, "APPROVE");
        decide("apDept", first, "APPROVE");
        assertThat(decide("apTop", first, "APPROVE").body().path("state").asText()).isEqualTo("ACTIVATED_PERMANENT");
        assertThat(texts(checks("reqOther", second).path("problems"))).noneMatch(p -> p.contains("قيد الاعتماد"))
                .anyMatch(p -> p.contains("يتداخل مع"));
    }
}
