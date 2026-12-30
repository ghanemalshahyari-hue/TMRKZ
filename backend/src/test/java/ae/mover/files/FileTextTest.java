package ae.mover.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The words and tables of each kind of file (ADR-147). */
class FileTextTest {

    static byte[] zip(Map<String, Object> parts) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (var e : parts.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue() instanceof byte[] x ? x : ((String) e.getValue()).getBytes(StandardCharsets.UTF_8));
            }
        }
        return b.toByteArray();
    }

    static byte[] png(int w, int h) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), "png", b);
        return b.toByteArray();
    }

    private static final String R = "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"";

    @Test
    @DisplayName("FT-1: Word: paragraphs, a table row on one line with its empty cells, a picture; the fallback copy is not read twice")
    void word() throws Exception {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("word/document.xml", "<w:document xmlns:w=\"w\" xmlns:mc=\"mc\" xmlns:a=\"a\" " + R + "><w:body><w:p><w:r><w:t>مواقع </w:t></w:r><w:r><w:t>الاختبار</w:t></w:r></w:p>"
                + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>الموقع أ</w:t></w:r></w:p></w:tc><w:tc><w:p/></w:tc><w:tc><w:p><w:r><w:t>24.4539</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>54.3773</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"
                + "<mc:AlternateContent><mc:Choice><w:p><w:r><w:t>مربع نص</w:t></w:r></w:p></mc:Choice><mc:Fallback><w:p><w:r><w:t>مربع نص</w:t></w:r></w:p></mc:Fallback></mc:AlternateContent>"
                + "<w:p><a:blip r:embed=\"rId1\"/></w:p></w:body></w:document>");
        p.put("word/_rels/document.xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"media/image1.png\"/></Relationships>");
        p.put("word/media/image1.png", png(2400, 800));
        FileText.Extracted x = FileText.read("a.docx", zip(p));
        assertThat(x.type()).isEqualTo("WORD");
        assertThat(x.pages().get(0).text()).isEqualTo("مواقع الاختبار\nالموقع أ |  | 24.4539 | 54.3773\nمربع نص\n");
        assertThat(x.pages().get(0).pictures()).hasSize(1);
        BufferedImage img = ImageIO.read(new java.io.ByteArrayInputStream(x.pages().get(0).pictures().get(0)));
        assertThat(img.getWidth()).isEqualTo(2400);
        assertThat(Coordinates.find(x.pages().get(0).text())).hasSize(1);
    }

    @Test
    @DisplayName("FT-2: Excel: sheets by name, shared and inline text, numbers as typed, columns kept")
    void excel() throws Exception {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("xl/workbook.xml", "<workbook " + R + "><sheets><sheet name=\"المواقع\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
        p.put("xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>");
        p.put("xl/sharedStrings.xml", "<sst><si><t>الاسم</t></si><si><r><t>خط </t></r><r><t>الطول</t></r></si><si><t>خط العرض</t></si></sst>");
        p.put("xl/worksheets/sheet1.xml", "<worksheet><sheetData><row r=\"1\"><c r=\"B1\" t=\"s\"><v>0</v></c><c r=\"C1\" t=\"s\"><v>1</v></c><c r=\"D1\" t=\"s\"><v>2</v></c></row>"
                + "<row r=\"2\"><c r=\"B2\" t=\"inlineStr\"><is><t>موقع أ</t></is></c><c r=\"C2\"><v>54.377299999999998</v></c><c r=\"D2\"><v>24.453900000000001</v></c></row></sheetData></worksheet>");
        FileText.Extracted x = FileText.read("a.xlsx", zip(p));
        assertThat(x.pages().get(0).label()).isEqualTo("ورقة «المواقع»");
        assertThat(x.pages().get(0).text()).isEqualTo("الاسم | خط الطول | خط العرض\nموقع أ | 54.3773 | 24.4539\n");
        Coordinates.Hit h = Coordinates.find(x.pages().get(0).text()).get(0);
        assertThat(h.problem()).isNull();
        assertThat(h.lat()).isEqualTo(24.4539);
    }

    @Test
    @DisplayName("FT-3: PowerPoint: slides in their order, not the files' order; a repeated picture is read once")
    void powerpoint() throws Exception {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("ppt/presentation.xml", "<p:presentation xmlns:p=\"p\" " + R + "><p:sldIdLst><p:sldId id=\"256\" r:id=\"rId2\"/><p:sldId id=\"257\" r:id=\"rId1\"/></p:sldIdLst></p:presentation>");
        p.put("ppt/_rels/presentation.xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"slides/slide1.xml\"/><Relationship Id=\"rId2\" Target=\"slides/slide2.xml\"/></Relationships>");
        for (int i = 1; i <= 2; i++) {
            p.put("ppt/slides/slide" + i + ".xml", "<p:sld xmlns:p=\"p\" xmlns:a=\"a\" " + R + "><a:p><a:r><a:t>شريحة الملف " + i + "</a:t></a:r></a:p><a:blip r:embed=\"rId1\"/></p:sld>");
            p.put("ppt/slides/_rels/slide" + i + ".xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"../media/image1.png\"/></Relationships>");
        }
        p.put("ppt/media/image1.png", png(400, 300));
        FileText.Extracted x = FileText.read("a.pptx", zip(p));
        assertThat(x.pages()).extracting(FileText.Page::text).containsExactly("شريحة الملف 2\n", "شريحة الملف 1\n");
        assertThat(x.pages().get(0).pictures()).hasSize(1);
        assertThat(x.pages().get(1).pictures()).isEmpty();
    }

    @Test
    @DisplayName("FT-4: map files give latitude first; a closed outline is not counted twice; Arabic Windows text is read")
    void maps() {
        String kml = FileText.read("a.kml", ("<kml><Document><name>مواقع</name><Placemark><name>أ</name><Polygon><outerBoundaryIs><LinearRing><coordinates>54.1,24.1,0 54.2,24.1,0 54.2,24.2,0 54.1,24.1,0"
                + "</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark></Document></kml>").getBytes(StandardCharsets.UTF_8)).pages().get(0).text();
        assertThat(Coordinates.find(kml)).hasSize(3).allMatch(h -> h.problem() == null);
        String geo = FileText.read("a.geojson", "{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"name\":\"ب\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[54.3773,24.4539]}}]}"
                .getBytes(StandardCharsets.UTF_8)).pages().get(0).text();
        assertThat(geo).startsWith("ب | (24.453900, 54.377300)");
        String csv = FileText.read("a.csv", "الاسم;خط العرض;خط الطول\r\n\"موقع; أ\";24.4539;54.3773\r\n".getBytes(Charset.forName("windows-1256"))).pages().get(0).text();
        assertThat(csv).isEqualTo("الاسم | خط العرض | خط الطول\nموقع; أ | 24.4539 | 54.3773\n");
    }

    @Test
    @DisplayName("FT-5: an old Office file, a macro, an unknown kind and a broken file are refused with what to do")
    void refused() throws Exception {
        assertThatThrownBy(() -> FileText.read("a.doc", new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0, 0, 0})).hasMessageContaining("docx");
        byte[] macro = zip(Map.of("word/vbaProject.bin", "x"));
        assertThatThrownBy(() -> FileText.read("a.docm", macro)).hasMessageContaining("ماكرو");
        assertThatThrownBy(() -> FileText.read("a.bin", new byte[]{1, 0, 2, 0})).hasMessageContaining("غير مدعوم");
        byte[] broken = zip(Map.of("word/document.xml", "<w:document"));
        assertThatThrownBy(() -> FileText.read("a.docx", broken)).hasMessageContaining("تالف");
        // an entity that would open a file of the server is not resolved
        byte[] xxe = zip(Map.of("word/document.xml", "<!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><w:document xmlns:w=\"w\"><w:p><w:t>&x;</w:t></w:p></w:document>"));
        try {
            assertThat(FileText.read("a.docx", xxe).pages().get(0).text()).doesNotContain("root:");
        } catch (ae.mover.common.ApiException refused) {
            assertThat(refused.getMessage()).contains("تالف");
        }
    }
}
