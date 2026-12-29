package ae.mover.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestNumbersTest {

    @Test
    void readsKindYearSerial() {
        assertThat(RequestNumbers.format(RequestNumbers.Series.STATIONING, 2026, 14)).isEqualTo("ت-2026/0014");
        assertThat(RequestNumbers.format(RequestNumbers.Series.ACCESS, 2027, 12345)).isEqualTo("ص-2027/12345");
        assertThat(RequestNumbers.isDraft("مسودة 12")).isTrue();
        assertThat(RequestNumbers.isDraft("RS-2026-0001")).isFalse();
    }
}
