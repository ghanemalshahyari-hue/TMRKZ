package ae.mover.files;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import ae.mover.common.ApiException;

/**
 * The words, tables and pictures of a file, page by page (ADR-147). Word, Excel and PowerPoint are archives of XML and are
 * read with the JDK alone — no new library, so nothing new to install where there is no network. A PDF and a photograph are
 * opened in the person's browser, which sends each page's words and its picture beside the original.
 *
 * <p>A table row is one line, its cells separated by « | », empty cells kept, so a column stays a column.
 */
final class FileText {

    static final long MAX_UNPACKED = 200L * 1024 * 1024;
    static final int MAX_ENTRY = 60 * 1024 * 1024;
    static final int MAX_PICTURES = 30;
    static final int PICTURE_SIDE = 2400;
    private static final int MIN_W = 160, MIN_H = 110;

    /** {@code pictures}: JPEG bytes, already a size the reader of pictures works with. */
    record Page(String label, String text, List<byte[]> pictures) {
    }

    record Extracted(String type, List<Page> pages, List<String> notes) {
    }

    private static final Set<String> TEXT = Set.of("txt", "csv", "tsv", "md", "log", "xml", "html", "htm", "rtf");

    private FileText() {
    }

    static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** Files the browser opens and sends the pages of. */
    static boolean openedInBrowser(String name) {
        return Set.of("pdf", "png", "jpg", "jpeg", "webp", "gif", "bmp").contains(extension(name));
    }

    static Extracted read(String name, byte[] bytes) {
        String ext = extension(name);
        try {
            if (bytes.length > 8 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF) {
                throw ApiException.validation("«" + name + "» بصيغة أوفيس القديمة أو محمي بكلمة مرور. افتحه واحفظه بصيغة docx أو xlsx أو pptx دون كلمة مرور ثم أضفه.");
            }
            if (bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K') {
                Map<String, byte[]> zip = unzip(bytes);
                if (zip.containsKey("word/document.xml")) {
                    return word(zip);
                }
                if (zip.containsKey("xl/workbook.xml")) {
                    return excel(zip);
                }
                if (zip.containsKey("ppt/presentation.xml")) {
                    return powerpoint(zip);
                }
                for (Map.Entry<String, byte[]> e : zip.entrySet()) {
                    if (e.getKey().toLowerCase(Locale.ROOT).endsWith(".kml")) {
                        return new Extracted("KMZ", List.of(new Page("الخريطة", kml(e.getValue()), List.of())), List.of());
                    }
                }
                throw ApiException.validation("«" + name + "» ملف مضغوط لا يحوي مستنداً معروفاً. أضف المستند نفسه.");
            }
            if (ext.equals("kml")) {
                return new Extracted("KML", List.of(new Page("الخريطة", kml(bytes), List.of())), List.of());
            }
            if (ext.equals("gpx")) {
                return new Extracted("GPX", List.of(new Page("الخريطة", gpx(bytes), List.of())), List.of());
            }
            if (ext.equals("geojson") || ext.equals("json")) {
                String g = geojson(bytes);
                return new Extracted("GEOJSON", List.of(new Page("الخريطة", g != null ? g : decode(bytes), List.of())), List.of());
            }
            if (TEXT.contains(ext) || looksLikeText(bytes)) {
                String t = decode(bytes);
                if (ext.equals("csv") || ext.equals("tsv")) {
                    t = delimited(t, ext.equals("tsv") ? '\t' : 0);
                } else if (ext.equals("html") || ext.equals("htm")) {
                    t = t.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ").replaceAll("(?i)</t[dh]>", " | ").replaceAll("(?i)<br\\s*/?>|</(p|div|tr|li|h\\d)>", "\n")
                            .replaceAll("<[^>]+>", " ").replace("&nbsp;", " ").replace("&amp;", "&");
                } else if (ext.equals("rtf")) {
                    throw ApiException.validation("احفظ «" + name + "» بصيغة docx أو pdf ثم أضفه.");
                }
                return new Extracted("TEXT", List.of(new Page("النص", t, List.of())), List.of());
            }
        } catch (XMLStreamException | IOException e) {
            throw ApiException.validation("تعذرت قراءة «" + name + "»: الملف تالف أو غير مكتمل.");
        }
        throw ApiException.validation("نوع «" + name + "» غير مدعوم. المدعوم: PDF وWord وExcel وPowerPoint والصور والنصوص وملفات الخرائط (kml وkmz وgpx وgeojson).");
    }

    // ---- archives -----------------------------------------------------------------------------------------------------

    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        int entries = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String n = e.getName();
                if (++entries > 5000) {
                    throw ApiException.validation("بنية الملف غير اعتيادية.");
                }
                if (n.toLowerCase(Locale.ROOT).contains("vbaproject")) {
                    throw ApiException.validation("الملف يحوي وحدات ماكرو. احفظه دونها ثم أضفه.");
                }
                if (e.isDirectory() || !(n.endsWith(".xml") || n.endsWith(".rels") || n.endsWith(".kml") || n.contains("/media/"))) {
                    continue;
                }
                byte[] b = z.readNBytes(MAX_ENTRY + 1);
                total += b.length;
                if (b.length > MAX_ENTRY || total > MAX_UNPACKED) {
                    throw ApiException.validation("محتوى الملف بعد فك ضغطه أكبر من المسموح.");
                }
                out.put(n, b);
            }
        }
        return out;
    }

    private static XMLStreamReader xml(byte[] b) throws XMLStreamException {
        XMLInputFactory f = XMLInputFactory.newDefaultFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_COALESCING, true);
        return f.createXMLStreamReader(new ByteArrayInputStream(b));
    }

    private static String attr(XMLStreamReader r, String local) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            if (r.getAttributeLocalName(i).equals(local)) {
                return r.getAttributeValue(i);
            }
        }
        return null;
    }

    /** The relationship id: r:id or r:embed, not the plain id attribute beside it. */
    private static String rel(XMLStreamReader r, String local) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            String ns = r.getAttributeNamespace(i);
            if (r.getAttributeLocalName(i).equals(local) && ns != null && ns.contains("relationships")) {
                return r.getAttributeValue(i);
            }
        }
        return null;
    }

    private static Map<String, String> rels(Map<String, byte[]> zip, String part) throws XMLStreamException {
        int slash = part.lastIndexOf('/');
        String dir = part.substring(0, slash + 1);
        byte[] b = zip.get(dir + "_rels/" + part.substring(slash + 1) + ".rels");
        Map<String, String> out = new LinkedHashMap<>();
        if (b == null) {
            return out;
        }
        XMLStreamReader r = xml(b);
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("Relationship") && !"External".equals(attr(r, "TargetMode"))) {
                String t = attr(r, "Target");
                out.put(attr(r, "Id"), t.startsWith("/") ? t.substring(1) : normal(dir + t));
            }
        }
        return out;
    }

    private static String normal(String path) {
        Deque<String> d = new ArrayDeque<>();
        for (String s : path.split("/")) {
            if (s.equals("..")) {
                d.pollLast();
            } else if (!s.isEmpty() && !s.equals(".")) {
                d.addLast(s);
            }
        }
        return String.join("/", d);
    }

    /** Paragraphs and tables of a Word or PowerPoint part (both name them p, t, tbl, tr, tc), and the pictures it shows. */
    private static String prose(byte[] part, List<String> embeds) throws XMLStreamException {
        XMLStreamReader r = xml(part);
        StringBuilder out = new StringBuilder();
        StringBuilder para = new StringBuilder();
        Deque<List<String>> rows = new ArrayDeque<>();
        Deque<StringBuilder> cells = new ArrayDeque<>();
        int skip = 0;
        boolean inText = false;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                String n = r.getLocalName();
                if (skip > 0 || n.equals("Fallback")) {
                    skip++;
                    continue;
                }
                switch (n) {
                    case "t" -> inText = true;
                    case "tab" -> para.append(' ');
                    case "br", "cr" -> para.append(cells.isEmpty() ? '\n' : ' ');
                    case "tr" -> rows.push(new ArrayList<>());
                    case "tc" -> cells.push(new StringBuilder());
                    case "blip" -> {
                        String id = rel(r, "embed");
                        if (id != null) {
                            embeds.add(id);
                        }
                    }
                    default -> {
                    }
                }
            } else if (ev == XMLStreamConstants.CHARACTERS) {
                if (skip == 0 && inText) {
                    para.append(r.getText());
                }
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                if (skip > 0) {
                    skip--;
                    continue;
                }
                switch (r.getLocalName()) {
                    case "t" -> inText = false;
                    case "p" -> {
                        String p = para.toString().strip();
                        para.setLength(0);
                        if (!p.isEmpty()) {
                            if (cells.isEmpty()) {
                                out.append(p).append('\n');
                            } else {
                                cells.peek().append(cells.peek().isEmpty() ? "" : " ").append(p);
                            }
                        }
                    }
                    case "tc" -> {
                        String c = cells.pop().toString();
                        if (!rows.isEmpty()) {
                            rows.peek().add(c);
                        }
                    }
                    case "tr" -> {
                        String line = row(rows.pop());
                        if (cells.isEmpty()) {
                            out.append(line.isEmpty() ? "" : line + "\n");
                        } else {
                            cells.peek().append(' ').append(line);
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        return out.toString();
    }

    private static String row(List<String> cells) {
        int end = cells.size();
        while (end > 0 && cells.get(end - 1).isBlank()) {
            end--;
        }
        return end == 0 ? "" : String.join(" | ", cells.subList(0, end));
    }

    private static Extracted word(Map<String, byte[]> zip) throws XMLStreamException {
        List<String> embeds = new ArrayList<>();
        StringBuilder text = new StringBuilder(prose(zip.get("word/document.xml"), embeds));
        for (String p : List.of("word/footnotes.xml", "word/endnotes.xml")) {
            if (zip.containsKey(p)) {
                text.append(prose(zip.get(p), new ArrayList<>()));
            }
        }
        List<String> notes = new ArrayList<>();
        return new Extracted("WORD", List.of(new Page("المستند", text.toString(), pictures(zip, rels(zip, "word/document.xml"), embeds, new HashSet<>(), notes))), notes);
    }

    private static Extracted powerpoint(Map<String, byte[]> zip) throws XMLStreamException {
        Map<String, String> rels = rels(zip, "ppt/presentation.xml");
        List<String> slides = new ArrayList<>();
        XMLStreamReader r = xml(zip.get("ppt/presentation.xml"));
        while (r.hasNext()) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("sldId")) {
                slides.add(rels.get(rel(r, "id")));
            }
        }
        List<Page> pages = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int n = 0;
        for (String s : slides) {
            n++;
            if (s == null || !zip.containsKey(s)) {
                continue;
            }
            List<String> embeds = new ArrayList<>();
            String text = prose(zip.get(s), embeds);
            Map<String, String> own = rels(zip, s);
            for (String target : own.values()) {
                if (target.startsWith("ppt/notesSlides/") && zip.containsKey(target)) {
                    // the notes page repeats the slide's number as its own text
                    String note = prose(zip.get(target), new ArrayList<>()).replaceAll("(?m)^\\d{1,3}$\\R?", "").strip();
                    if (!note.isEmpty()) {
                        text += "ملاحظات الشريحة: " + note + "\n";
                    }
                }
            }
            pages.add(new Page("الشريحة " + n, text, pictures(zip, own, embeds, seen, notes)));
        }
        return new Extracted("POWERPOINT", pages, notes);
    }

    private static Extracted excel(Map<String, byte[]> zip) throws XMLStreamException {
        List<String> shared = new ArrayList<>();
        if (zip.containsKey("xl/sharedStrings.xml")) {
            XMLStreamReader r = xml(zip.get("xl/sharedStrings.xml"));
            StringBuilder b = new StringBuilder();
            boolean t = false;
            int phonetic = 0;
            while (r.hasNext()) {
                int ev = r.next();
                if (ev == XMLStreamConstants.START_ELEMENT) {
                    switch (r.getLocalName()) {
                        case "si" -> b.setLength(0);
                        case "rPh" -> phonetic++;
                        case "t" -> t = phonetic == 0;
                        default -> {
                        }
                    }
                } else if (ev == XMLStreamConstants.CHARACTERS && t) {
                    b.append(r.getText());
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    switch (r.getLocalName()) {
                        case "t" -> t = false;
                        case "rPh" -> phonetic--;
                        case "si" -> shared.add(b.toString());
                        default -> {
                        }
                    }
                }
            }
        }
        Map<String, String> rels = rels(zip, "xl/workbook.xml");
        List<Page> pages = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        XMLStreamReader r = xml(zip.get("xl/workbook.xml"));
        while (r.hasNext()) {
            if (r.next() != XMLStreamConstants.START_ELEMENT || !r.getLocalName().equals("sheet")) {
                continue;
            }
            String part = rels.get(rel(r, "id"));
            if (part == null || !zip.containsKey(part)) {
                continue;
            }
            List<byte[]> pics = new ArrayList<>();
            for (String target : rels(zip, part).values()) {
                if (target.startsWith("xl/drawings/") && zip.containsKey(target)) {
                    List<String> embeds = new ArrayList<>();
                    prose(zip.get(target), embeds);
                    pics.addAll(pictures(zip, rels(zip, target), embeds, seen, notes));
                }
            }
            String name = attr(r, "name");
            String hidden = attr(r, "state") == null || attr(r, "state").equals("visible") ? "" : " (مخفية)";
            pages.add(new Page("ورقة «" + name + "»" + hidden, sheet(zip.get(part), shared), pics));
        }
        return new Extracted("EXCEL", pages, notes);
    }

    private static String sheet(byte[] part, List<String> shared) throws XMLStreamException {
        XMLStreamReader r = xml(part);
        StringBuilder out = new StringBuilder();
        TreeMap<Integer, String> cells = new TreeMap<>();
        StringBuilder v = new StringBuilder();
        String type = null;
        int col = -1;
        boolean on = false;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "row" -> {
                        cells.clear();
                        col = -1;
                    }
                    case "c" -> {
                        type = attr(r, "t");
                        String ref = attr(r, "r");
                        col = ref == null ? col + 1 : column(ref);
                        v.setLength(0);
                    }
                    case "v", "t" -> on = true;
                    default -> {
                    }
                }
            } else if (ev == XMLStreamConstants.CHARACTERS && on) {
                v.append(r.getText());
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                switch (r.getLocalName()) {
                    case "v", "t" -> on = false;
                    case "c" -> {
                        String s = v.toString();
                        if ("s".equals(type)) {
                            int i = s.isBlank() ? -1 : Integer.parseInt(s.trim());
                            s = i >= 0 && i < shared.size() ? shared.get(i) : "";
                        } else if (type == null || type.equals("n")) {
                            s = number(s);
                        } else if (type.equals("e")) {
                            s = "";
                        }
                        if (!s.isBlank() && col < 200) {
                            cells.put(col, s.replaceAll("\\s*\\R\\s*", " ").strip());
                        }
                    }
                    case "row" -> {
                        if (!cells.isEmpty()) {
                            List<String> line = new ArrayList<>();
                            for (int i = cells.firstKey(); i <= cells.lastKey(); i++) {
                                line.add(cells.getOrDefault(i, ""));
                            }
                            out.append(row(line)).append('\n');
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        return out.toString();
    }

    private static int column(String ref) {
        int c = 0;
        for (int i = 0; i < ref.length() && Character.isLetter(ref.charAt(i)); i++) {
            c = c * 26 + Character.toUpperCase(ref.charAt(i)) - 'A' + 1;
        }
        return c - 1;
    }

    /** «24.453900000000001», as Excel stores 24.4539, is written as people typed it. */
    private static String number(String s) {
        try {
            BigDecimal d = new BigDecimal(s.trim());
            if (d.precision() > 14) {
                d = d.round(new java.math.MathContext(14, RoundingMode.HALF_UP));
            }
            return (d.scale() > 0 ? d.stripTrailingZeros() : d).toPlainString();
        } catch (NumberFormatException e) {
            return s;
        }
    }

    // ---- pictures -----------------------------------------------------------------------------------------------------

    private static List<byte[]> pictures(Map<String, byte[]> zip, Map<String, String> rels, List<String> embeds, Set<String> seen, List<String> notes) {
        List<byte[]> out = new ArrayList<>();
        for (String id : embeds) {
            String target = rels.get(id);
            if (target == null || !zip.containsKey(target) || !seen.add(target)) {
                continue; // a logo on every slide is read once
            }
            String ext = extension(target);
            if (!Set.of("png", "jpg", "jpeg", "gif", "bmp").contains(ext)) {
                notes.add("صورة بصيغة " + ext + " داخل الملف لا تُقرأ؛ أضفها ملفاً مستقلاً بصيغة png أو jpg إن كانت تحمل مواقع.");
                continue;
            }
            byte[] jpeg = jpeg(zip.get(target));
            if (jpeg != null) {
                out.add(jpeg);
            }
        }
        return out;
    }

    /** A picture as a JPEG no larger than the reader needs; null when it is too small to hold a place, or cannot be opened. */
    static byte[] jpeg(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader rd = readers.next();
            BufferedImage img;
            try {
                rd.setInput(in);
                int w = rd.getWidth(0), h = rd.getHeight(0);
                if (w < MIN_W || h < MIN_H || (long) w * h > 120_000_000L) {
                    return null;
                }
                var p = rd.getDefaultReadParam();
                int step = Math.max(1, Math.max(w, h) / (PICTURE_SIDE * 2));
                p.setSourceSubsampling(step, step, 0, 0);
                img = rd.read(0, p);
            } finally {
                rd.dispose();
            }
            double k = Math.min(1, (double) PICTURE_SIDE / Math.max(img.getWidth(), img.getHeight()));
            int w = (int) Math.round(img.getWidth() * k), h = (int) Math.round(img.getHeight() * k);
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(img, 0, 0, w, h, null);
            g.dispose();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            ImageIO.write(out, "jpg", b);
            return b.toByteArray();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- text and map files -------------------------------------------------------------------------------------------

    static String decode(byte[] b) {
        if (b.length > 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        }
        if (b.length > 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b)).toString();
            return s.startsWith("\uFEFF") ? s.substring(1) : s;
        } catch (CharacterCodingException e) {
            // Excel's own «CSV» on an Arabic Windows
            return new String(b, Charset.forName("windows-1256"));
        }
    }

    private static boolean looksLikeText(byte[] b) {
        for (int i = 0; i < Math.min(b.length, 8192); i++) {
            if (b[i] == 0) {
                return false;
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b));
            return b.length > 0;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static String delimited(String t, char given) {
        String head = t.lines().findFirst().orElse("");
        char d = given;
        if (d == 0) {
            long semi = head.chars().filter(c -> c == ';').count(), comma = head.chars().filter(c -> c == ',').count(), tab = head.chars().filter(c -> c == '\t').count();
            d = tab > semi && tab > comma ? '\t' : semi > comma ? ';' : ',';
        }
        StringBuilder out = new StringBuilder(), cell = new StringBuilder();
        List<String> cells = new ArrayList<>();
        boolean quoted = false;
        for (int i = 0; i <= t.length(); i++) {
            char c = i == t.length() ? '\n' : t.charAt(i);
            if (quoted && i < t.length()) {
                if (c == '"' && i + 1 < t.length() && t.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    cell.append(c == '\n' || c == '\r' ? ' ' : c);
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == d || c == '\n') {
                cells.add(cell.toString().strip());
                cell.setLength(0);
                if (c == '\n') {
                    String line = row(cells);
                    out.append(line.isEmpty() ? "" : line + "\n");
                    cells.clear();
                }
            } else if (c != '\r') {
                cell.append(c);
            }
        }
        return out.toString();
    }

    /** Map files put the longitude first; written here latitude first, one place a line, as the rest is read. */
    private static String kml(byte[] b) throws XMLStreamException {
        XMLStreamReader r = xml(b);
        StringBuilder out = new StringBuilder(), text = new StringBuilder();
        String name = "", desc = "", folder = "";
        List<String> shapes = new ArrayList<>();
        boolean mark = false;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                text.setLength(0);
                if (r.getLocalName().equals("Placemark")) {
                    mark = true;
                    name = "";
                    desc = "";
                    shapes.clear();
                }
            } else if (ev == XMLStreamConstants.CHARACTERS) {
                text.append(r.getText());
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                String t = text.toString().strip();
                switch (r.getLocalName()) {
                    case "name" -> {
                        if (mark) {
                            name = t;
                        } else if (!t.equals(folder) && !t.isEmpty()) {
                            folder = t;
                            out.append("المجلد: ").append(t).append('\n');
                        }
                    }
                    case "description" -> desc = t.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").strip();
                    case "coordinates" -> shapes.add(t);
                    case "Placemark" -> {
                        for (String s : shapes) {
                            out.append(place(name, desc, s));
                        }
                        mark = false;
                    }
                    default -> {
                    }
                }
                text.setLength(0);
            }
        }
        return out.toString();
    }

    private static String place(String name, String desc, String coordinates) {
        List<double[]> pts = new ArrayList<>();
        for (String t : coordinates.trim().split("\\s+")) {
            String[] p = t.split(",");
            if (p.length >= 2) {
                try {
                    pts.add(new double[]{Double.parseDouble(p[0]), Double.parseDouble(p[1])});
                } catch (NumberFormatException e) {
                    return "";
                }
            }
        }
        return line(name, desc, pts);
    }

    private static String line(String name, String desc, List<double[]> pts) {
        if (pts.size() > 1 && pts.get(0)[0] == pts.get(pts.size() - 1)[0] && pts.get(0)[1] == pts.get(pts.size() - 1)[1]) {
            pts = pts.subList(0, pts.size() - 1);
        }
        StringBuilder b = new StringBuilder((name.isBlank() ? "موقع" : name.replace('\n', ' ')) + " | ");
        for (double[] p : pts) {
            b.append(String.format(Locale.ROOT, "(%.6f, %.6f) ; ", p[1], p[0]));
        }
        return b.append(desc.isBlank() ? "" : "| " + (desc.length() > 300 ? desc.substring(0, 300) : desc)).append('\n').toString();
    }

    private static String gpx(byte[] b) throws XMLStreamException {
        XMLStreamReader r = xml(b);
        StringBuilder out = new StringBuilder(), text = new StringBuilder();
        double[] at = null;
        String name = "";
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                text.setLength(0);
                if (r.getLocalName().equals("wpt") && attr(r, "lat") != null && attr(r, "lon") != null) {
                    try {
                        at = new double[]{Double.parseDouble(attr(r, "lon")), Double.parseDouble(attr(r, "lat"))};
                    } catch (NumberFormatException e) {
                        at = null;
                    }
                    name = "";
                }
            } else if (ev == XMLStreamConstants.CHARACTERS) {
                text.append(r.getText());
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                if (r.getLocalName().equals("name") && at != null) {
                    name = text.toString().strip();
                } else if (r.getLocalName().equals("wpt") && at != null) {
                    out.append(line(name, "", List.of(at)));
                    at = null;
                }
            }
        }
        return out.toString();
    }

    private static String geojson(byte[] b) throws IOException {
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(decode(b));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
        if (root == null || !root.has("type") || !(root.has("features") || root.has("geometry") || root.has("coordinates"))) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        Iterable<JsonNode> features = root.has("features") ? root.get("features") : List.of(root);
        for (JsonNode f : features) {
            JsonNode props = f.path("properties");
            String name = "";
            StringBuilder more = new StringBuilder();
            for (Map.Entry<String, JsonNode> e : props.properties()) {
                if (!e.getValue().isValueNode() || e.getValue().asText().isBlank()) {
                    continue;
                }
                if (name.isEmpty() && Set.of("name", "title", "label", "الاسم", "اسم").contains(e.getKey().toLowerCase(Locale.ROOT))) {
                    name = e.getValue().asText();
                } else {
                    more.append(e.getKey()).append(": ").append(e.getValue().asText()).append("، ");
                }
            }
            JsonNode g = f.has("geometry") ? f.get("geometry") : f;
            List<List<double[]>> shapes = new ArrayList<>();
            rings(g.path("coordinates"), g.path("type").asText(), shapes);
            for (List<double[]> s : shapes) {
                out.append(line(name, more.toString(), s));
            }
        }
        return out.toString();
    }

    private static void rings(JsonNode c, String type, List<List<double[]>> out) {
        switch (type) {
            case "Point" -> out.add(points(List.of(c)));
            case "LineString", "MultiPoint" -> out.add(points(c));
            case "Polygon" -> out.add(points(c.path(0)));
            case "MultiPolygon" -> c.forEach(p -> out.add(points(p.path(0))));
            default -> {
            }
        }
    }

    private static List<double[]> points(Iterable<JsonNode> c) {
        List<double[]> out = new ArrayList<>();
        c.forEach(p -> out.add(new double[]{p.path(0).asDouble(), p.path(1).asDouble()}));
        return out;
    }
}
