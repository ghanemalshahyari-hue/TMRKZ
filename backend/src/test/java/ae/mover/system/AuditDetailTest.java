package ae.mover.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** What the audit log says of an event: no code, no UTC time, no «null» (UI scenario, 28 Dec 2026). */
class AuditDetailTest {

    @Test
    void aBookingIsToldInWordsAndLocalTime() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", "NEW_RESERVATION");
        data.put("origin", "LIST");
        data.put("reasonCode", "INCOMPLETE_DATA");
        data.put("period", "2052-03-14T20:00:00Z → 2052-03-17T20:00:00Z");
        String said = SystemController.describe("طلب 7", data, Map.of());
        assertThat(said).contains("حجز جديد", "القائمة", "بيانات غير مكتملة", "15 مارس 2052، 00:00 إلى 18 مارس 2052، 00:00")
                .doesNotContainPattern("[A-Za-z]");
    }

    @Test
    void aRequestWithoutATimeSaysNoPeriod() {
        assertThat(SystemController.describe("طلب 8", Map.of("period", "null → مفتوحة"), Map.of())).isEqualTo("طلب 8");
        assertThat(SystemController.describe("", Map.of("role", "AGENT"), Map.of())).isEqualTo("الدور: موظف دعم");
    }
}
