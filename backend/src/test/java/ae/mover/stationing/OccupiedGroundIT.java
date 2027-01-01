package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Occupied ground for a unit-level requester (owner, 29 Nov 2026; ADR-113): while placing a site or a deployment area, every
 * other unit's approved camp is drawn in red in its registered shape and named by its number only — also camps outside what
 * the requester may read. The requesting units' own camp is free for them; a unit the requester may not ask for does not
 * count as moving, so the list cannot be used to locate another unit.
 */
class OccupiedGroundIT extends RestationingTestBase {

    private JsonNode ground(String who, List<UUID> moving) {
        Res r = login(who).get("/restationing-requests/occupied-ground?moving=" + ids(moving));
        assertThat(r.status()).as(r.toString()).isEqualTo(200);
        return r.body();
    }

    private static JsonNode find(JsonNode list, UUID site) {
        for (JsonNode n : list) {
            if (n.path("siteId").asText().equals(site.toString())) {
                return n;
            }
        }
        return null;
    }

    @Test
    @DisplayName("Occupied ground: other units' camps in their shape, by number only; the requesting units' camp is free for them")
    void requesterSeesOtherCampsByNumber() {
        // the requester reads only his own branch, yet sees the other branch's camp as occupied ground
        assertThat(login("req").get("/stationing/current?siteId=" + sOther).body()).as("the register stays scoped").isEmpty();
        JsonNode moving = ground("req", List.of(sec, team));
        JsonNode otherCamp = find(moving, sOther);
        assertThat(otherCamp).as(moving.toString()).isNotNull();
        assertThat(otherCamp.path("number").asText()).startsWith("SOTH-");
        assertThat(otherCamp.path("geometry").path("type").asText()).as("the registered boundary, not a point").isEqualTo("Polygon");
        List<String> fields = new ArrayList<>();
        otherCamp.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).as("no unit and no site name").containsExactlyInAnyOrder("siteId", "number", "geometry", "kind", "role", "free", "host", "pending", "same");
        assertThat(otherCamp.path("kind").asText()).isEqualTo("SITE");
        assertThat(moving.toString()).doesNotContain("موقع SOTH");
        assertThat(find(moving, sSec)).as("every unit stationed there moves: not occupied for this request").isNull();

        // a unit staying behind keeps its camp occupied
        assertThat(find(ground("req", List.of(sec)), sSec)).as("team stays at SSEC").isNotNull();
        // a unit the requester may not ask for is not counted as moving
        assertThat(find(ground("req", List.of(otherSec)), sOther)).as("otherSec is outside the requester's reach").isNotNull();
    }

    @Test
    @DisplayName("Another unit's deployment area in force is occupied for a deployment area, by kind and camp number; not for a camp (ADR-125)")
    void otherUnitsAreasAreOccupiedForAreas() throws Exception {
        Map<String, Object> c = permanent(List.of(team));
        // otherSec's main area on the ground the request's main area takes, its sub-area over the request's new camp
        area(otherSec, sOther, "PRIMARY", c.get("primary"));
        area(otherSec, sOther, "ALTERNATIVE", ((Map<?, ?>) c.get("site")).get("geometry"));
        JsonNode ground = ground("req", List.of(team));
        List<String> kinds = new ArrayList<>();
        ground.forEach(n -> kinds.add(n.path("kind").asText() + ":" + n.path("role").asText("")));
        assertThat(kinds).as(ground.toString()).contains("AREA:PRIMARY", "AREA:ALTERNATIVE");

        String id = create("req", c);
        String all = String.join(" ", problems(id));
        assertThat(all).contains("منطقة الانتشار الرئيسية تتداخل مع أرض مشغولة").contains("منطقة الانتشار الرئيسية لمنطقة التمركز رقم ")
                .as("an area is named by its kind and camp number, never by a unit").doesNotContain("OSEC", "SOTH");
        assertThat(all).as("a camp is held to camps only").doesNotContain("الموقع المقترح يتداخل");
    }

    private void area(UUID org, UUID site, String role, Object geometry) throws Exception {
        jdbc.sql("""
                insert into deployment_area(id, site_id, role, geom, state, valid_from, organization_id, stationing_id, origin)
                values (gen_random_uuid(), :s, :r, ST_SetSRID(ST_GeomFromGeoJSON(:g), 4326), 'ACTIVE', now() - interval '1 day', :o,
                        (select id from org_stationing where organization_id = :o and valid_to is null limit 1), 'SETUP')""")
                .param("s", site).param("r", role).param("g", JSON.writeValueAsString(geometry)).param("o", org).update();
    }

    @Test
    @DisplayName("Occupied ground: refused to a person who neither asks for nor decides stationing requests")
    void viewerIsRefused() {
        Res r = login("stranger").get("/restationing-requests/occupied-ground");
        assertThat(r.status()).as(r.toString()).isEqualTo(403);
    }
}
