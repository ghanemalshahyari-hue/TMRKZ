package ae.mover.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestNumbersTest {

    @Test
    void readsKindYearSerial() {
        assertThat(RequestNumbers.format(2026, "300102", 22)).isEqualTo("TMRKZ-2026-0300102-022");
        assertThat(RequestNumbers.format(2026, "9000001", 1234)).isEqualTo("TMRKZ-2026-9000001-1234");
        assertThat(RequestNumbers.format(RequestNumbers.Series.ACCESS, 2027, 12345)).isEqualTo("ص-2027/12345");
        assertThat(RequestNumbers.isDraft("مسودة 12")).isTrue();
        assertThat(RequestNumbers.isDraft("RS-2026-0001")).isFalse();
    }
}
