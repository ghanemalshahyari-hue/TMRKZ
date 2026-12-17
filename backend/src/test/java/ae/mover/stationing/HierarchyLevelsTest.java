package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A unit made by hand stands at a level of the hierarchy, so an approval route can stop at it (owner, 17 Dec 2026). */
class HierarchyLevelsTest {

    private static OrgUnit unit(String name, Integer level) {
        return new OrgUnit(UUID.randomUUID(), null, null, level, name, name);
    }

    private static List<Integer> levels(Integer... fromTheUnitUp) {
        return OrganizationHierarchy.withLevels(java.util.Arrays.stream(fromTheUnitUp).map(l -> unit("u", l)).toList()).stream().map(OrgUnit::level).toList();
    }

    @Test
    @DisplayName("one below its parent; a hierarchy with no level at all counts from its top; a level HR states is never changed")
    void byPlace() {
        assertThat(levels(null, null, 5, 4)).containsExactly(7, 6, 5, 4);
        assertThat(levels(null, null, null)).containsExactly(3, 2, 1);
        assertThat(levels(9, null, 5)).as("HR's own level below a unit made by hand").containsExactly(9, 6, 5);
        assertThat(levels(7, 6, 5)).containsExactly(7, 6, 5);
        assertThat(OrganizationHierarchy.withLevels(List.of())).isEmpty();
    }
}
