package ae.mover.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** What becomes of a picture's words, and what does not (ADR-147, ADR-151). */
class PlaceReaderTest {

    private static PlaceReader.Sheet picture(String text) {
        return new PlaceReader.Sheet("a.png", "الصورة", text, List.of(), Set.of("23.؟17"));
    }

    @Test
    @DisplayName("PR-1: a line of a picture whose number could not be read whole is a row that stops, not silence")
    void unread() {
        List<Row> rows = PlaceReader.unread(picture("الموقع | خط العرض | خط الطول\nمخيم الريم | 23.؟17 | 54.2700\nموقع الغاف | ؟ | ؟\nمخيم الواحة | 23.5120 | 54.7340"), List.of("مخيم الواحة | 23.5120 | 54.7340"));
        assertThat(rows).extracting(r -> r.name).containsExactly("مخيم الريم", "موقع الغاف");
        assertThat(rows).allMatch(r -> r.fromPicture && r.points.size() == 1 && "UNREAD".equals(r.points.get(0).problem) && r.doubts.size() == 1);
    }

    @Test
    @DisplayName("PR-2: a file's own words are never treated as a picture's")
    void own() {
        assertThat(PlaceReader.unread(new PlaceReader.Sheet("a.txt", "النص", "مخيم الريم | ؟ | ؟", List.of()), List.of())).isEmpty();
    }

    @Test
    @DisplayName("PR-3: the mark of an unread name is no name; a picture's row says it is a picture's")
    void mark() throws Exception {
        Row r = PlaceReader.row(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"name\":\"؟\"}"), picture("؟ | 23.5120 | 54.7340"));
        assertThat(r.name).isEmpty();
        assertThat(r.fromPicture).isTrue();
    }
}
