package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** «سجل الإجراءات» of a request (owner, 29 Nov 2026): what the table shows from the audit of the request. */
class ActionLogRowsTest {

    private static Map<String, Object> row(String action, String actor) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action);
        m.put("actor", actor);
        return m;
    }

    private static List<String> actions(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> (String) r.get("action")).toList();
    }

    @Test
    @DisplayName("creating and sending are one row; after a return, the correction is one row and the resending another")
    void oneRowEach() {
        List<Map<String, Object>> log = new ArrayList<>(List.of(row("RESTATIONING_CREATED", "علي"), row("RESTATIONING_EDITED", "علي"),
                row("RESTATIONING_SUBMITTED", "علي"), row("RESTATIONING_RETURNED", "أحمد"), row("RESTATIONING_EDITED", "علي"),
                row("RESTATIONING_EDITED", "علي"), row("RESTATIONING_EDITED", "علي"), row("RESTATIONING_RESUBMITTED", "علي")));
        assertThat(actions(RestationingService.oneEditRow(RestationingService.foldDraft(log)))).containsExactly(
                "RESTATIONING_SUBMITTED", "RESTATIONING_RETURNED", "RESTATIONING_EDITED", "RESTATIONING_RESUBMITTED");
    }

    @Test
    @DisplayName("a draft not sent keeps its rows; edits by two people stay two rows")
    void draftsAndPeople() {
        List<Map<String, Object>> draft = List.of(row("RESTATIONING_CREATED", "علي"), row("RESTATIONING_EDITED", "علي"));
        assertThat(actions(RestationingService.foldDraft(draft))).containsExactly("RESTATIONING_CREATED", "RESTATIONING_EDITED");
        List<Map<String, Object>> two = List.of(row("RESTATIONING_EDITED", "علي"), row("RESTATIONING_EDITED", "سالم"));
        assertThat(RestationingService.oneEditRow(two)).hasSize(2);
    }

    @Test
    @DisplayName("levels passed at once are one row per level, each under its own stage")
    void levels() {
        Map<String, Object> skip = row("HIERARCHY_LEVEL_SKIPPED", "النظام");
        skip.put("levels", List.of(Map.of("stage", "اعتماد المستوى 8", "unit", "مجموعة التخطيط (المستوى 8)"),
                Map.of("stage", "اعتماد المستوى 7", "unit", "فصيل المياه (المستوى 7)")));
        List<Map<String, Object>> rows = RestationingService.oneRowPerLevel(new ArrayList<>(List.of(skip)));
        assertThat(rows).extracting(r -> r.get("stage")).containsExactly("اعتماد المستوى 8", "اعتماد المستوى 7");
        assertThat(rows).allSatisfy(r -> assertThat(r).doesNotContainKey("levels"));
        // passed again by a resending: shown once
        Map<String, Object> again = new LinkedHashMap<>(rows.get(0));
        List<Map<String, Object>> twice = new ArrayList<>(rows);
        twice.add(row("RESTATIONING_RESUBMITTED", "علي"));
        twice.add(again);
        assertThat(actions(RestationingService.passedOnce(twice))).containsExactly("HIERARCHY_LEVEL_SKIPPED", "HIERARCHY_LEVEL_SKIPPED",
                "RESTATIONING_RESUBMITTED");
    }
}
