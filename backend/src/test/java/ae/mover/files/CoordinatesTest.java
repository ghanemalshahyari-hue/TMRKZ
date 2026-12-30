package ae.mover.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What a file may hold, in every way people write a place (ADR-147). Invented places only. */
class CoordinatesTest {

    private static void same(String text, double lat, double lng) {
        List<Coordinates.Hit> h = Coordinates.find(text);
        assertThat(h).as(text).hasSize(1);
        assertThat(h.get(0).lat()).as(text).isCloseTo(lat, within(2e-5));
        assertThat(h.get(0).lng()).as(text).isCloseTo(lng, within(2e-5));
        assertThat(h.get(0).problem()).as(text).isNull();
    }

    @Test
    @DisplayName("FC-1: the grid agrees with the golden vectors the browser is checked against")
    void golden() throws Exception {
        JsonNode g = new ObjectMapper().readTree(getClass().getResourceAsStream("/coordFormats.golden.json"));
        int n = 0;
        for (JsonNode v : g.path("forward")) {
            Coordinates.Point p = Coordinates.utm(v.path("zone").asInt(), v.path("lat").asDouble() >= 0, v.path("easting").asDouble(), v.path("northing").asDouble());
            assertThat(p.lat()).isCloseTo(v.path("lat").asDouble(), within(1e-6));
            assertThat(p.lng()).isCloseTo(v.path("lon").asDouble(), within(1e-6));
            Coordinates.Point q = Coordinates.fromMgrs(v.path("mgrs").asText());
            assertThat(q.lat()).isCloseTo(v.path("lat").asDouble(), within(3e-5));
            n++;
        }
        assertThat(n).isGreaterThan(5);
    }

    @Test
    @DisplayName("FC-2: decimal, minutes, seconds, UTM and MGRS, in Western and Arabic digits")
    void forms() {
        double la = 24.4539, ln = 54.3773;
        same("24.4539, 54.3773", la, ln);
        same("الموقع ٢٤٫٤٥٣٩ ، ٥٤٫٣٧٧٣ تقريباً", la, ln);
        same("N 24.4539 E 54.3773", la, ln);
        same("54.3773E 24.4539N", la, ln);
        same("البئر N 24 27 14.04 E 54 22 38.28 والثاني بعده", la, ln);
        same("N 24 27.234, E 54 22.638", la, ln);
        same("24°27'14.04\"N 54°22'38.28\"E", la, ln);
        same("24° 27′ 14.04″ شمالاً، 54° 22′ 38.28″ شرقاً", la, ln);
        same("24 27 14.04 N, 54 22 38.28 E", la, ln);
        same("24°27.234'N 54°22.638'E", la, ln);
        same("242714.04N 0542238.28E", la, ln);
        same("40R 234125 2707001", la, ln);
        same("40N 234125 2707001", la, ln);
        same("40R E 234125 N 2707001", la, ln);
        same("40RBN3412407001", la, ln);
        same("40R BN 34124 07001", la, ln);
        same("خط العرض: 24.4539\nخط الطول: 54.3773", la, ln);
        same("Longitude: 54.3773\nLatitude: 24.4539", la, ln);
        same("https://maps.example/@24.4539,54.3773,15z", la, ln);
    }

    @Test
    @DisplayName("FC-3: several places are separated, each with its own text")
    void several() {
        List<Coordinates.Hit> h = Coordinates.find("الأول | 24.4539 | 54.3773\nالثاني | 24.5000 | 54.4000\nالثالث 40R BN 34124 07001");
        assertThat(h).hasSize(3);
        assertThat(h.get(1).raw()).isEqualTo("24.5000 | 54.4000");
        assertThat(h.get(1).lat()).isEqualTo(24.5);
    }

    @Test
    @DisplayName("FC-4: a table that says longitude first is read that way; one that does not is stopped, not corrected")
    void order() {
        List<Coordinates.Hit> said = Coordinates.find("الاسم | خط الطول | خط العرض\nأ | 54.3773 | 24.4539\nب | 54.4000 | 24.5000");
        assertThat(said).hasSize(2).allMatch(h -> h.problem() == null && h.lat() < 25);
        Coordinates.Hit not = Coordinates.one("54.3773, 24.4539");
        assertThat(not.problem()).isEqualTo(Coordinates.Problem.SWAPPED);
        assertThat(not.lat()).isEqualTo(54.3773);
        // a square that does not exist is pointed out, with no position made for it
        Coordinates.Hit none = Coordinates.one("40R BM 62000 00000");
        assertThat(none.problem()).isEqualTo(Coordinates.Problem.UNREAD);
        assertThat(none.lat()).isNaN();
        assertThat(not.alternative().lat()).isEqualTo(24.4539);
        // a header that says the wrong order is not believed silently either
        assertThat(Coordinates.find("الاسم | خط العرض | خط الطول\nأ | 54.3773 | 24.4539").get(0).problem()).isEqualTo(Coordinates.Problem.SWAPPED);
    }

    @Test
    @DisplayName("FC-5: a grid without its zone asks, unless the document names one; outside the country is said")
    void doubts() {
        Coordinates.Hit h = Coordinates.one("234125 2707001");
        assertThat(h.problem()).isEqualTo(Coordinates.Problem.NO_ZONE);
        assertThat(h.alternative().lng()).isLessThan(h.lng());
        assertThat(Coordinates.find("UTM Zone 40\nموقع | 234125 | 2707001").get(0).problem()).isNull();
        same("المنطقة 40\nموقع | 2707001 | 234125", 24.4539, 54.3773);
        assertThat(Coordinates.one("51.5007, -0.1246").problem()).isEqualTo(Coordinates.Problem.OUTSIDE);
    }

    @Test
    @DisplayName("FC-6: dates, prices, phone numbers and distances are not places")
    void notPlaces() {
        for (String t : List.of("12.50 | 99.75", "بتاريخ 29/12/2026 الساعة 14:30", "هاتف 050 1234567", "المسافة 5.25 كم والمساحة 12.75", "2026-12-29", "1.234 و 5.678",
                "رقم 123456 1234567")) {
            assertThat(Coordinates.find(t)).as(t).isEmpty();
        }
    }
}
