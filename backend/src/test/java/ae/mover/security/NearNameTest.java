package ae.mover.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class NearNameTest {

    @ParameterizedTest
    @DisplayName("NEAR-1 (ADR-160): a slip of writing is the same unit; another number, ordinal, direction or word is another unit")
    @CsvSource({
            "مديرية الخدمات العامة, مديرية الخدمات العامه, true",
            "مديرية الخدمات العامة, مديرية الخدامت العامة, true",
            "مديرية الخدمات العامة, مديرية الخدمة العامة, false",
            "مديرية الإمداد والتموين, مديرية الامداد والتمون, true",
            "شؤون الموظفين - الفرع 3, شؤون الموظفين الفرع ٣, true",
            "فرع التدريب الأول, الفرع التدريب اول, true",
            "شؤون الموظفين الفرع 3, شؤون الموظفين الفرع 4, false",
            "كتيبة الخدمات السابعة, كتيبة الخدمات الرابعة, false",
            "إدارة المنطقة الغربية, إدارة المنطقة العربية, false",
            "الخدمات البرية المركزية, الخدمات البحرية المركزية, false",
            "إدارة التدريب, إدارة التدريب والتأهيل, false",
            "رئيسية أ, رئيسية ب, false",
            "التدريب, التدريي, false"})
    void near(String a, String b, boolean same) {
        assertThat(NearName.near(a, b)).isEqualTo(same);
        assertThat(NearName.near(b, a)).isEqualTo(same);
    }
}
