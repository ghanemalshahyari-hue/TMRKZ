package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * «تعديل بنفسي» (owner, 29 Nov 2026; ADR-117): the person deciding the current stage corrects a deployment area during review;
 * nobody else may; the change is audited and shown on the request, and the request stays at his stage.
 */
class ApproverEditIT extends RestationingTestBase {

    @Test
    @DisplayName("ADR-117: the current stage's approver corrects the main area; the requester and another approver may not; it is shown")
    void approverCorrectsAnArea() {
        String id = create("req", permanent(List.of(sec)));
        Res sent = login("req").post("/restationing-requests/" + id + "/submit", Map.of());
        assertThat(sent.status()).as(sent.toString()).isEqualTo(200);
        Map<String, Object> moved = square(lat0 - 0.01, lng0 + offsetLng(6_500), 0.0015);

        Res byRequester = login("req").post("/restationing-requests/" + id + "/approver-edit", Map.of("part", "primary", "geometry", moved));
        assertThat(byRequester.status()).as("the requester is not deciding the stage").isIn(403, 404);
        Res byLater = login("apTop").post("/restationing-requests/" + id + "/approver-edit", Map.of("part", "primary", "geometry", moved));
        assertThat(byLater.status()).as("a later stage is not deciding yet").isIn(403, 404);

        Res edited = login("apSec").post("/restationing-requests/" + id + "/approver-edit",
                Map.of("part", "primary", "geometry", moved, "note", "نُقلت المنطقة ضمن المسافة"));
        assertThat(edited.status()).as(edited.toString()).isEqualTo(200);
        JsonNode v = edited.body();
        assertThat(v.path("state").asText()).as("still at the same stage").isEqualTo("UNDER_REVIEW");
        assertThat(v.path("content").path("primary").toString()).contains(String.valueOf(lng0 + offsetLng(6_500) - 0.0015).substring(0, 8));
        JsonNode e = v.path("approverEdits").get(0);
        assertThat(e.path("part").asText()).isEqualTo("primary");
        assertThat(e.path("note").asText()).isEqualTo("نُقلت المنطقة ضمن المسافة");
        assertThat(e.path("areaAfterM2").asLong()).isLessThan(e.path("areaBeforeM2").asLong());
        assertThat(login("req").get("/restationing-requests/" + id).body().path("approverEdits").size()).as("the requester sees it").isEqualTo(1);

        Res bad = login("apSec").post("/restationing-requests/" + id + "/approver-edit",
                Map.of("part", "primary", "geometry", Map.of("type", "Point", "coordinates", List.of(lng0, lat0))));
        assertThat(bad.status()).as("a point is not an area").isEqualTo(400);
        assertThat(decide("apSec", id, "APPROVE").status()).as("then he decides as usual").isEqualTo(200);

        // the next stage edits: the stage that approved before him decides again, and the request goes back to it
        Res byDept = login("apDept").post("/restationing-requests/" + id + "/approver-edit",
                Map.of("part", "alternative", "geometry", square(lat0 - 0.01 + offsetLat(4_200), lng0 + offsetLng(6_000), 0.0015)));
        assertThat(byDept.status()).as(byDept.toString()).isEqualTo(200);
        JsonNode after = byDept.body();
        assertThat(after.path("approverEdits").get(1).path("stagesReopened").size()).isEqualTo(1);
        assertThat(login("apDept").post("/restationing-requests/" + id + "/approver-edit", Map.of("part", "primary", "geometry", moved)).status())
                .as("no longer his stage: it went back to the earlier one").isIn(403, 404);
        assertThat(decide("apSec", id, "APPROVE").status()).as("the earlier stage approves again").isEqualTo(200);
        assertThat(decide("apDept", id, "APPROVE").status()).as("then it reaches him again").isEqualTo(200);

        // owner, 29 Nov 2026: the final approval is outside the unit — it returns the request, it does not draw on it
        assertThat(login("apTop").get("/restationing-requests/" + id).body().path("can").path("editAreas").asBoolean()).isFalse();
        Res byFinal = login("apTop").post("/restationing-requests/" + id + "/approver-edit", Map.of("part", "primary", "geometry", moved));
        assertThat(byFinal.status()).as(byFinal.toString()).isEqualTo(400);
        assertThat(byFinal.body().path("message").asText()).contains("أعد الطلب إلى مقدمه");
    }
}
