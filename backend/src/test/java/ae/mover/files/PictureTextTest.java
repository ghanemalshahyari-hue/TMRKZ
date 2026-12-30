package ae.mover.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Reading the words of a picture on the server itself (ADR-151). The pictures are invented. */
class PictureTextTest {

    @BeforeEach
    void installed() {
        assumeTrue(PictureText.ready(), "tesseract is not in this image");
    }

    private static PictureText.Read read(String name) throws Exception {
        return PictureText.read(ImageIO.read(PictureTextTest.class.getResource("/pictures/" + name)));
    }

    @Test
    @DisplayName("PT-1: a table in the digits ٠–٩ comes out row by row, every number right")
    void east() throws Exception {
        assertThat(read("east.png").text().lines()).contains("مخيم الريم | 23.1750 | 54.2700", "موقع الشروق | 23.2469 | 54.3313", "نقطة الرمال | 23.3188 | 54.3926",
                "معسكر الواحة | 23.3907 | 54.4539", "موقع الغاف | 23.4626 | 54.5152", "مخزن الهلال | 23.5345 | 54.5765", "ورشة السدر | 23.6064 | 54.6378");
    }

    @Test
    @DisplayName("PT-2: a page photographed from the side, shaded and turned, keeps each name beside its own numbers")
    void photo() throws Exception {
        PictureText.Read r = read("photo.jpg");
        assertThat(r.text().lines()).contains("مخيم الريم | 23.1750 | 54.2700", "معسكر الواحة | 23.3907 | 54.4539", "ورشة السدر | 23.6064 | 54.6378")
                .anyMatch(l -> l.endsWith("| 23.5345 | 54.5765"));
    }

    @Test
    @DisplayName("PT-3: a number like handwriting that is not read right is never given as if it were")
    void hand() throws Exception {
        PictureText.Read r = read("hand.jpg");
        for (String right : new String[] {"23.5120, 54.7340", "23.5485, 54.7902", "23.5777, 54.8216"}) {
            assertThat(r.text().contains(right) || !r.unsure().isEmpty()).isTrue();
        }
        r.text().lines().flatMap(l -> java.util.Arrays.stream(l.split(" \\| "))).filter(c -> c.matches("[\\d., ;]{12,}"))
                .filter(c -> !c.matches("23\\.5120,? 54\\.7340|23\\.5485,? 54\\.7902|23\\.5777,? 54\\.8216")).forEach(c -> assertThat(r.unsure()).contains(c));
    }

    @Test
    @DisplayName("PT-4: an empty page and a drawing without words give nothing")
    void nothing() throws Exception {
        BufferedImage b = new BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 800, 600);
        assertThat(PictureText.read(b).text()).isEmpty();
        g.setColor(Color.DARK_GRAY);
        g.drawOval(200, 150, 300, 300);
        g.fillRect(0, 300, 800, 9);
        g.dispose();
        assertThat(PictureText.read(b).text()).doesNotContainPattern("\\d");
    }
}
