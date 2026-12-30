package ae.mover.files;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

/**
 * The words written in a picture, read on this server with Tesseract (ADR-151): the picture goes nowhere. The page is
 * cleaned, straightened and cut into its cells; every cell is read by the Arabic model, the Latin model and both, and its
 * digits ٠–٩, which those do not know, by {@link PictureDigits}. A table row comes out as one line, its cells separated by
 * « | », like every other file. Numbers are read twice, from two renderings: when the two differ the number is «unsure».
 */
final class PictureText {

    /** {@code unsure}: numbers of the text the two readings did not agree on, as they stand in it. */
    record Read(String text, Set<String> unsure) {
    }

    private record Box(int x0, int y0, int x1, int y1) {
        int w() {
            return x1 - x0 + 1;
        }

        int h() {
            return y1 - y0 + 1;
        }

        Box with(Box o) {
            return new Box(Math.min(x0, o.x0), Math.min(y0, o.y0), Math.max(x1, o.x1), Math.max(y1, o.y1));
        }
    }

    /** One connected piece of ink: its box, how much ink, and its number in the label map. */
    private record Piece(Box box, int ink, int id) {
    }

    private record Word(String text, double conf, Box box) {
    }

    private record Cell(Box box, String text, Set<String> unsure) {
        Cell {
            // a scrap of a line beside a name is not a part of it
            text = letters(List.of(new Word(text, 0, null))) >= 3 ? text.replaceAll("^['\"`.,_\\-—\\s]+|['\"`,_\\-—\\s]+$", "") : text;
        }
    }

    private static final class Gray {
        final int w, h;
        final int[] p;

        Gray(int w, int h) {
            this.w = w;
            this.h = h;
            p = new int[w * h];
        }
    }

    private static final int SIDE = 2600, PAD = 14, MAX_CELLS = 600, SECONDS = 120;
    private static final Pattern NUMERIC = Pattern.compile("[\\d\\s.,:;°º'\"’”“‘*/()\\-+NSEWA-HJ-NP-Z]*"), DECIMAL = Pattern.compile("\\d{1,3}\\.\\d{3,}");
    /** A number as numbers are: no letter among its digits except a hemisphere or a zone. */
    private static final Pattern PLAIN = Pattern.compile("[\\d\\s.,;°º'\"’”NSEW]+|\\d{1,2}[C-X] ?[A-Z]{2}[\\d ]+");
    private static final String EDGES = "[«»|_\\[\\]{}؛;،,:.‎‏]+";

    /** Stands where something is written that could not be read. */
    static final String UNREAD = "؟";

    private static volatile Boolean ready;

    private PictureText() {
    }

    /** Whether the reader and its languages are installed on this server. */
    static boolean ready() {
        if (ready == null) {
            try {
                Process p = new ProcessBuilder("tesseract", "--list-langs").redirectErrorStream(true).start();
                List<String> said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip).toList();
                ready = p.waitFor() == 0 && said.contains("ara") && said.contains("eng");
            } catch (IOException e) {
                ready = false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return ready;
    }

    static Read read(BufferedImage in) throws IOException, InterruptedException {
        Page page = new Page(in);
        if (page.cells.isEmpty()) {
            return new Read("", Set.of());
        }
        Path dir = Files.createTempDirectory("tmrkz-picture");
        try {
            List<BufferedImage> cuts = new ArrayList<>();
            for (Box b : page.cells) {
                cuts.add(page.cut(page.clean, b, 44));
                cuts.add(page.cut(page.raw, b, 34));
            }
            Map<String, List<List<Word>>> said = run(dir, cuts, 7, "ara", "eng", "ara+eng");
            List<Cell> cells = new ArrayList<>();
            List<Box> silent = new ArrayList<>();
            for (int i = 0; i < page.cells.size(); i++) {
                Box b = page.cells.get(i);
                List<Word> ara = surer(said.get("ara"), i), both = said.get("ara+eng").get(2 * i);
                Word n1 = numeric(said.get("eng").get(2 * i)), n2 = numeric(said.get("eng").get(2 * i + 1));
                Word n = better(n1, n2);
                boolean plain = n != null && n.conf >= 80 && PLAIN.matcher(n.text).matches() && !n.text.matches("\\d{2} \\d{3,}");
                Digits d = plain || letters(ara) >= 3 && conf(ara) >= 85 ? null : page.digits(b);
                if (n != null && n.text.matches("\\d{2} \\d{3,}") && d != null && d.pointAfterTwo) {
                    n = new Word(n.text.replace(' ', '.'), n.conf, null); // a faint point, seen in the ink
                }
                boolean words = letters(ara) >= 3 && conf(ara) >= 60, latin = n != null && n.conf >= 60;
                if (d != null && d.number && !(latin && PLAIN.matcher(n.text).matches() && (n.conf >= 80 || !d.sure))) {
                    cells.add(new Cell(b, d.text, d.sure ? Set.of() : Set.of(d.text)));
                } else if (latin && !(words && conf(ara) > n.conf)) {
                    boolean same = n1 != null && n2 != null && digitsOf(n1.text).equals(digitsOf(n2.text));
                    cells.add(new Cell(b, n.text, same ? Set.of() : Set.of(n.text)));
                } else if (words && ara.stream().allMatch(w -> w.conf >= 60 && w.text.codePoints().noneMatch(Character::isDigit))) {
                    cells.add(new Cell(b, text(ara), Set.of()));
                } else if (words || letters(both) >= 3 && conf(both) >= 60) {
                    cells.add(line(page, b, order(digitsOf(text(both)).isEmpty() ? ara : both)));
                } else if (n != null && n.conf >= 25 && digitsOf(n.text).length() >= 4) {
                    cells.add(new Cell(b, n.text, Set.of(n.text)));
                } else if (letters(ara) >= 3 && conf(ara) >= 20) {
                    cells.add(new Cell(b, text(ara), Set.of(text(ara)))); // not sure of it, and it says so
                } else if (b.w() > 2 * page.size) {
                    silent.add(b);
                }
            }
            if (!silent.isEmpty()) {
                List<List<Word>> again = run(dir, silent.stream().map(b -> page.cut(page.clean, b, 60)).toList(), 6, "ara").get("ara");
                for (int i = 0; i < silent.size(); i++) {
                    List<Word> w = again.get(i);
                    boolean good = letters(w) >= 3 && conf(w) >= 40;
                    cells.add(new Cell(silent.get(i), good ? text(w) : UNREAD, good && conf(w) >= 75 ? Set.of() : Set.of(good ? text(w) : UNREAD)));
                }
            }
            return page.rows(cells);
        } finally {
            try (Stream<Path> all = Files.walk(dir)) {
                all.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** A line of words with numbers in it: the words the models are not sure of may be ٠–٩; if not they stay, marked. */
    private static Cell line(Page page, Box b, List<Word> w) {
        List<String> line = new ArrayList<>();
        Set<String> unsure = new LinkedHashSet<>();
        for (int j = 0; j < w.size(); j++) {
            int from = j;
            Box weak = null;
            for (; j < w.size() && w.get(j).conf < 60; j++) {
                weak = weak == null ? w.get(j).box : weak.with(w.get(j).box);
            }
            Digits d = weak == null ? null : page.digits(page.back(weak, b, 44));
            if (d != null && d.number) {
                line.add(d.text);
                if (!d.sure) {
                    unsure.add(d.text);
                }
            } else {
                for (Word x : w.subList(from, j)) {
                    if (x.conf >= 15) {
                        line.add(x.text);
                        unsure.add(x.text);
                    }
                }
            }
            if (j < w.size()) {
                line.add(w.get(j).text);
            }
        }
        return new Cell(b, String.join(" ", line), unsure);
    }

    // ---- what the models said -----------------------------------------------------------------------------------------

    private static double conf(List<Word> ws) {
        return ws.isEmpty() ? 0 : ws.stream().mapToDouble(w -> w.conf * w.text.length()).sum() / ws.stream().mapToInt(w -> w.text.length()).sum();
    }

    /** The words of the rendering the model was surer of. */
    private static List<Word> surer(List<List<Word>> said, int i) {
        List<Word> a = said.get(2 * i), b = said.get(2 * i + 1);
        return conf(b) > conf(a) + (letters(a) >= letters(b) ? 10 : 0) ? b : a;
    }

    private static int letters(List<Word> ws) {
        return (int) text(ws).codePoints().filter(c -> c >= 0x0621 && c <= 0x064A).count();
    }

    private static String text(List<Word> ws) {
        return String.join(" ", ws.stream().map(Word::text).toList());
    }

    private static String digitsOf(String s) {
        return s.replaceAll("\\D", "");
    }

    /** What the Latin model read, when it is a number and nothing else. */
    private static Word numeric(List<Word> ws) {
        String t = text(ws).replaceAll("^" + EDGES + "|" + EDGES + "$", "").strip();
        return digitsOf(t).isEmpty() || digitsOf(t).length() * 2 < t.replace(" ", "").length() || !NUMERIC.matcher(t).matches() ? null : new Word(t, conf(ws), null);
    }

    private static Word better(Word a, Word b) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        boolean da = DECIMAL.matcher(a.text).find(), db = DECIMAL.matcher(b.text).find();
        return da != db && Math.min(a.conf, b.conf) > 20 ? (da ? a : b) : a.conf >= b.conf ? a : b;
    }

    /** Tesseract gives an Arabic line in reading order, and turns «23.1, 54.2» inside it round: numbers side by side go back to left to right. */
    private static List<Word> order(List<Word> in) {
        List<Word> out = new ArrayList<>(in);
        for (int i = 0; i < out.size(); i++) {
            int j = i;
            while (j < out.size() && out.get(j).conf >= 60 && !digitsOf(out.get(j).text).isEmpty() && letters(List.of(out.get(j))) == 0) {
                j++;
            }
            if (j - i > 1) {
                out.subList(i, j).sort(Comparator.comparingInt(w -> w.box.x0));
            }
            for (int k = i; k < j; k++) {
                // the comma of a number belongs after it, whichever side the line's direction put it
                Word w = out.get(k);
                String bare = w.text.replaceAll("^" + EDGES + "|" + EDGES + "$", "");
                out.set(k, new Word(bare + (k + 1 < j ? "," : ""), w.conf, w.box));
            }
            i = Math.max(i, j - 1);
        }
        return out;
    }

    /** Every picture read by every model: model → picture → words. One process a model, side by side. */
    private static Map<String, List<List<Word>>> run(Path dir, List<BufferedImage> cuts, int layout, String... models) throws IOException, InterruptedException {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < cuts.size(); i++) {
            Path f = dir.resolve(models[0] + i + ".png");
            ImageIO.write(cuts.get(i), "png", f.toFile());
            list.append(f).append('\n');
        }
        Path names = Files.writeString(dir.resolve(models[0] + ".list"), list);
        List<Process> all = new ArrayList<>();
        Map<String, List<List<Word>>> out = new TreeMap<>();
        try {
            for (String m : models) {
                List<String> cmd = List.of("tesseract", names.toString(), dir.resolve(m).toString(), "-l", m, "--psm", String.valueOf(layout), "-c", "tessedit_create_tsv=1");
                ProcessBuilder b = new ProcessBuilder(cmd).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
                b.environment().put("OMP_THREAD_LIMIT", "1");
                all.add(b.start());
            }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS);
            for (int i = 0; i < models.length; i++) {
                if (!all.get(i).waitFor(end - System.nanoTime(), TimeUnit.NANOSECONDS) || all.get(i).exitValue() != 0) {
                    throw new IOException("tesseract " + models[i]);
                }
                out.put(models[i], words(dir.resolve(models[i] + ".tsv"), cuts.size()));
            }
            return out;
        } finally {
            all.forEach(Process::destroyForcibly);
        }
    }

    private static List<List<Word>> words(Path tsv, int n) throws IOException {
        List<List<Word>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new ArrayList<>());
        }
        for (String l : Files.readAllLines(tsv, StandardCharsets.UTF_8)) {
            String[] c = l.split("\t", -1);
            if (c.length == 12 && c[0].equals("5")) {
                String t = c[11].replaceAll("[|\\u200E\\u200F\\u202A-\\u202E]", "").strip();
                int x = Integer.parseInt(c[6]), y = Integer.parseInt(c[7]), page = Integer.parseInt(c[1]) - 1;
                if (!t.isEmpty() && page < n) {
                    out.get(page).add(new Word(t, Double.parseDouble(c[10]), new Box(x, y, x + Integer.parseInt(c[8]) - 1, y + Integer.parseInt(c[9]) - 1)));
                }
            }
        }
        return out;
    }

    /**
     * The ink of a cell looked at as digits ٠–٩. {@code number}: it is one; {@code sure}: every digit of it is.
     * {@code pointAfterTwo}: two tall pieces, then a point, whatever the digits are.
     */
    private record Digits(String text, boolean number, boolean sure, boolean pointAfterTwo) {
    }

    // ---- the page -----------------------------------------------------------------------------------------------------

    private static final class Page {
        final Gray raw, clean;
        final List<Box> cells;
        private final int w, h;
        private final int[] label;
        private final List<Piece> pieces = new ArrayList<>();
        private int size;

        Page(BufferedImage in) {
            double k = Math.max(1, Math.min(3, (double) SIDE / Math.max(in.getWidth(), in.getHeight())));
            Gray first = draw(in, k, 0);
            double turn = skew(flat(first));
            raw = Math.abs(turn) > 0.002 ? draw(in, k, turn) : first;
            clean = flat(raw);
            w = raw.w;
            h = raw.h;
            int t = otsu(clean);
            boolean[] ink = new boolean[w * h];
            for (int i = 0; i < ink.length; i++) {
                ink[i] = clean.p[i] <= t;
            }
            boolean[] rule = rules(ink, w, h, 110);
            for (int i = 0; i < ink.length; i++) {
                ink[i] &= !rule[i];
            }
            label = new int[w * h];
            List<Piece> all = label(ink, w, h, label);
            int[] hs = all.stream().mapToInt(p -> p.box.h()).filter(v -> v >= 12 && v < h / 6).sorted().toArray();
            size = hs.length == 0 ? 0 : Math.max(16, hs[hs.length * 6 / 10]);
            // what is far too long or tall for a word: a slanted table line or a piece of one, a frame, the edge of the sheet
            boolean[] out = new boolean[all.size() + 1];
            for (Piece p : all) {
                out[p.id] = size == 0 || p.box.w() > 11 * size || p.box.h() > 5 * size
                        || p.box.h() > 1.5 * size && p.box.w() < 0.35 * size || p.box.w() > 2.5 * size && p.box.h() < 0.25 * size;
                if (!out[p.id] && p.ink >= 6) {
                    pieces.add(p);
                }
            }
            for (int i = 0; i < rule.length; i++) {
                rule[i] |= out[label[i]];
            }
            rule = grow(rule, w, h, 3);
            for (int i = 0; i < rule.length; i++) {
                if (rule[i]) {
                    clean.p[i] = 255;
                }
            }
            cells = size == 0 ? List.of() : cells(rule);
        }

        private List<Box> cells(boolean[] rule) {
            boolean[] keep = new boolean[w * h], known = new boolean[label.length == 0 ? 0 : Arrays.stream(label).max().orElse(0) + 1];
            pieces.forEach(p -> known[p.id] = true);
            int gap = (int) (size * 1.1);
            for (int y = 0; y < h; y++) {
                int last = -1;
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (rule[i]) {
                        last = -1; // never across a line of the table
                    } else if (label[i] > 0 && known[label[i]]) {
                        for (int j = last >= 0 && x - last <= gap ? last + 1 : x; j <= x; j++) {
                            keep[y * w + j] = true;
                        }
                        last = x;
                    }
                }
            }
            List<Box> c = new ArrayList<>();
            label(keep, w, h, new int[w * h]).forEach(p -> parted(p.box, c));
            if (c.size() > 4000) {
                return List.of(); // a photograph of something else, not of a page
            }
            // dots, marks and pieces of one row come together; two rows never do
            for (int i = 0; i < c.size(); i++) {
                for (int j = 0; j < c.size(); j++) {
                    Box p = c.get(i), q = c.get(j);
                    if (i == j || p.h() >= size * 0.6 && q.h() >= size * 0.6 && (Math.min(p.y1, q.y1) - Math.max(p.y0, q.y0)) <= 0.5 * Math.min(p.h(), q.h())) {
                        continue;
                    }
                    int ox = Math.min(p.x1, q.x1) - Math.max(p.x0, q.x0), oy = Math.min(p.y1, q.y1) - Math.max(p.y0, q.y0);
                    boolean mark = Math.min(p.h(), q.h()) < size * 0.6 && ox > -gap * 0.5 && oy > -size * 0.3, row = oy > 0.5 * Math.min(p.h(), q.h()) && ox > -gap && Math.abs(p.y0 + p.y1 - q.y0 - q.y1) < 1.1 * size;
                    // one line of writing is not much taller than its letters
                    if ((mark || row) && p.with(q).h() < Math.max(size * 2.3, 1.15 * Math.max(p.h(), q.h())) && !barred(rule, p, q)) {
                        c.set(i, p.with(q));
                        c.remove(j);
                        i = -1;
                        break;
                    }
                }
            }
            c.removeIf(b -> b.h() < size * 0.45 || b.w() < size * 0.4);
            c.sort(Comparator.comparingInt(Box::y0));
            return c.size() > MAX_CELLS ? c.subList(0, MAX_CELLS) : c;
        }

        /** Two rows held together by a scrap of a table line: parted where hardly any ink is left between them. */
        private void parted(Box b, List<Box> out) {
            if (b.h() < size * 1.9 || b.w() < size * 1.5) {
                out.add(b);
                return;
            }
            int[] ink = new int[b.h()];
            for (int y = 0; y < ink.length; y++) {
                for (int x = b.x0; x <= b.x1; x++) {
                    ink[y] += label[(b.y0 + y) * w + x] > 0 ? 1 : 0;
                }
            }
            int most = Arrays.stream(ink).max().orElse(0), at = ink.length / 2;
            for (int y = (int) (ink.length * 0.3); y < ink.length * 0.7; y++) {
                at = ink[y] < ink[at] ? y : at;
            }
            if (ink[at] > most * 0.12) {
                out.add(b);
            } else {
                parted(new Box(b.x0, b.y0, b.x1, b.y0 + at - 1), out);
                parted(new Box(b.x0, b.y0 + at + 1, b.x1, b.y1), out);
            }
        }

        private boolean barred(boolean[] rule, Box p, Box q) {
            int y = (Math.max(p.y0, q.y0) + Math.min(p.y1, q.y1)) / 2;
            for (int x = Math.min(p.x1, q.x1); x <= Math.max(p.x0, q.x0); x++) {
                if (rule[y * w + x]) {
                    return true;
                }
            }
            return false;
        }

        BufferedImage cut(Gray g, Box b, double tall) {
            double k = scale(tall);
            int cw = (int) (b.w() * k), ch = (int) (b.h() * k);
            BufferedImage part = new BufferedImage(b.w(), b.h(), BufferedImage.TYPE_BYTE_GRAY), o = new BufferedImage(cw + 2 * PAD, ch + 2 * PAD, BufferedImage.TYPE_BYTE_GRAY);
            int[] row = new int[b.w()];
            int paper = 0;
            for (int y = 0; y < b.h(); y++) {
                System.arraycopy(g.p, (b.y0 + y) * w + b.x0, row, 0, row.length);
                part.getRaster().setSamples(0, y, row.length, 1, 0, row);
                for (int v : row) {
                    paper = Math.max(paper, v);
                }
            }
            Graphics2D d = o.createGraphics();
            d.setColor(new Color(paper, paper, paper));
            d.fillRect(0, 0, o.getWidth(), o.getHeight());
            d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            d.drawImage(part, PAD, PAD, cw, ch, null);
            d.dispose();
            return o;
        }

        private double scale(double tall) {
            return Math.max(0.5, Math.min(3, tall / size));
        }

        /** A box inside a cut, back on the page. */
        Box back(Box in, Box cell, double tall) {
            double k = scale(tall);
            return new Box((int) Math.max(cell.x0, cell.x0 + (in.x0 - PAD) / k - 2), cell.y0, (int) Math.min(cell.x1, cell.x0 + (in.x1 - PAD) / k + 2), cell.y1);
        }

        /** A part of a piece of ink: the ink between two columns, and the box it fills. */
        private record Slice(Box box, int ink) {
        }

        /** A glyph the parts may form together, and what it is. */
        private record Glyph(Box box, PictureDigits.Guess guess) {
        }

        /**
         * The ink of a box as digits ٠–٩ and the marks between them; null when it cannot be a number. Digits that touch each
         * other and digits broken in two are both met: every way of parting and joining the ink is tried and the surest kept.
         */
        Digits digits(Box b) {
            List<Piece> in = pieces.stream().filter(p -> (p.box.x0 + p.box.x1) / 2 >= b.x0 && (p.box.x0 + p.box.x1) / 2 <= b.x1 && p.box.y0 >= b.y0 - 2 && p.box.y1 <= b.y1 + 2)
                    .sorted(Comparator.comparingInt(p -> p.box.x0)).toList();
            int tall = in.stream().mapToInt(p -> p.box.h()).max().orElse(0);
            List<Box> full = in.stream().map(Piece::box).filter(p -> p.h() > tall * 0.6).toList();
            if (in.size() > 40 || tall < size * 0.4 || b.w() < tall * 1.5) {
                return null;
            }
            double top = full.stream().mapToInt(Box::y0).sorted().skip(full.size() / 2).findFirst().orElse(0), base = full.stream().mapToInt(Box::y1).sorted().skip(full.size() / 2).findFirst().orElse(0);
            List<Slice> parts = new ArrayList<>();
            for (Piece p : in) {
                if (p.box.h() >= tall * 0.1) {
                    slices(p, tall, parts);
                }
            }
            parts.sort(Comparator.comparingInt(p -> p.box.x0));
            int n = parts.size();
            if (n < 4 || n > 90) {
                return null;
            }
            double[] best = new double[n + 1];
            Glyph[] last = new Glyph[n + 1];
            int[] from = new int[n + 1];
            for (int i = 1; i <= n; i++) {
                best[i] = Double.NEGATIVE_INFINITY;
                Box g = null;
                for (int k = i - 1; k >= Math.max(0, i - 5); k--) {
                    if (g != null && g.x0 - parts.get(k).box.x1 > Math.max(2, tall * 0.12)) {
                        break;
                    }
                    g = g == null ? parts.get(k).box : g.with(parts.get(k).box);
                    if (g.w() > tall * 1.1 && k < i - 1) {
                        break;
                    }
                    PictureDigits.Guess is = PictureDigits.guess(clean.p, w, h, g.x0, g.y0, g.x1, g.y1, (double) g.h() / tall, (double) g.w() / tall, ((g.y0 + g.y1) / 2.0 - top) / Math.max(1, base - top));
                    double cost = Math.log(is.is() == PictureDigits.OTHER ? 0.05 : Math.max(0.02, is.sure())) * (g.w() + tall * 0.15) / tall - 0.03;
                    if (best[k] + cost > best[i]) {
                        best[i] = best[k] + cost;
                        from[i] = k;
                        last[i] = new Glyph(g, is);
                    }
                }
            }
            List<Glyph> glyphs = new ArrayList<>();
            for (int i = n; i > 0; i = from[i]) {
                glyphs.add(0, last[i]);
            }
            return number(glyphs, tall);
        }

        /** A piece as it is, or parted where its ink is thinnest when it is wide enough to be two digits. */
        private void slices(Piece p, int tall, List<Slice> out) {
            Box b = p.box;
            List<Integer> cuts = new ArrayList<>();
            if (b.w() > tall * 0.5) {
                int[] ink = new int[b.w()];
                for (int y = b.y0; y <= b.y1; y++) {
                    for (int x = b.x0; x <= b.x1; x++) {
                        ink[x - b.x0] += label[y * w + x] == p.id ? 1 : 0;
                    }
                }
                List<Integer> low = new ArrayList<>();
                int edge = Math.max(2, (int) (tall * 0.1));
                for (int x = edge; x < ink.length - edge; x++) {
                    if (ink[x] <= tall * 0.4) {
                        low.add(x);
                    }
                }
                low.sort(Comparator.comparingInt(x -> ink[x]));
                for (int x : low) {
                    if (cuts.size() < 2 + 2 * b.w() / tall && cuts.stream().allMatch(c -> Math.abs(c - x) >= edge)) {
                        cuts.add(x);
                    }
                }
                cuts.sort(null);
            }
            int at = b.x0;
            for (int i = 0; i <= cuts.size(); i++) {
                int to = i < cuts.size() ? b.x0 + cuts.get(i) : b.x1, y0 = b.y1, y1 = b.y0, ink = 0;
                for (int y = b.y0; y <= b.y1; y++) {
                    for (int x = at; x <= to; x++) {
                        if (label[y * w + x] == p.id) {
                            ink++;
                            y0 = Math.min(y0, y);
                            y1 = Math.max(y1, y);
                        }
                    }
                }
                if (ink > 0) {
                    out.add(new Slice(new Box(at, y0, to, y1), ink));
                }
                at = to + 1;
            }
        }

        private static Digits number(List<Glyph> glyphs, int tall) {
            StringBuilder t = new StringBuilder();
            int digits = 0, marks = 0, before = 0;
            boolean sure = true, point = false;
            Box last = null;
            for (Glyph g : glyphs) {
                Box p = g.box;
                if (last != null && p.x0 - last.x1 > tall * 0.75 && !t.isEmpty() && t.charAt(t.length() - 1) != ' ') {
                    if (t.charAt(t.length() - 1) == '.') {
                        t.setLength(t.length() - 1); // a comma between two numbers
                    }
                    t.append(' ');
                    marks = marks >= 3 ? 0 : marks;
                }
                double s = g.guess.sure();
                switch (g.guess.is()) {
                    case PictureDigits.POINT -> {
                        point |= before == 2;
                        sure &= s >= 0.7;
                        t.append('.');
                    }
                    case PictureDigits.ABOVE -> {
                        if (!t.isEmpty() && t.charAt(t.length() - 1) == '\'' && p.x0 - last.x1 < tall * 0.35) {
                            t.setCharAt(t.length() - 1, '"'); // the second stroke of «″»
                            marks = 3;
                        } else {
                            t.append(new String[] {"°", "'", "\""}[Math.min(2, marks++)]);
                        }
                    }
                    case PictureDigits.OTHER -> {
                        before++;
                        t.append(UNREAD);
                    }
                    default -> {
                        before++;
                        digits++;
                        t.append(s >= 0.6 ? String.valueOf(g.guess.is()) : UNREAD);
                        sure &= s >= 0.93;
                    }
                }
                last = p;
            }
            String s = t.toString().strip().replaceAll("\\.+$", "");
            long lost = s.chars().filter(c -> c == '؟').count();
            boolean shape = s.matches("[\\d؟]{2}\\.[\\d؟]{2,}( [\\d؟]{2}\\.[\\d؟]{2,})?") || s.matches("[\\d؟]{2}°[\\d؟ ]{1,3}'.*") || s.matches("[\\d؟ ]{4,}");
            return new Digits(s, digits >= 3 && lost * 3 <= digits && shape, sure && lost == 0, point);
        }

        /** The cells as lines: each beside its own row, although a photographed row climbs a little. */
        Read rows(List<Cell> in) {
            List<Cell> c = new ArrayList<>(in);
            boolean rtl = c.stream().mapToLong(x -> x.text.codePoints().filter(v -> v >= 0x0621 && v <= 0x064A).count()).sum() > 5;
            int n = c.size();
            int[] right = new int[n], left = new int[n];
            Arrays.fill(right, -1);
            Arrays.fill(left, -1);
            List<double[]> pairs = new ArrayList<>();
            // what is left of the page's turn (a photograph taken from the side): the slope on which most cells meet a neighbour
            double slope = 0, least = Double.MAX_VALUE;
            for (double m = -0.09; m <= 0.0901; m += 0.005) {
                double sum = Math.abs(m) * size;
                for (Cell p : c) {
                    double near = size;
                    for (Cell q : c) {
                        if (q.box.x0 > p.box.x1 - 4) {
                            near = Math.min(near, Math.abs((q.box.y0 + q.box.y1 - p.box.y0 - p.box.y1) / 2.0 - m * (q.box.x0 + q.box.x1 - p.box.x0 - p.box.x1) / 2.0));
                        }
                    }
                    sum += near;
                }
                if (sum < least) {
                    least = sum;
                    slope = m;
                }
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    Box p = c.get(i).box, q = c.get(j).box;
                    double dy = Math.abs(q.y0 + q.y1 - p.y0 - p.y1 - slope * (q.x0 + q.x1 - p.x0 - p.x1)) / 2.0;
                    if (i != j && q.x0 > p.x1 - 4 && dy < size * 0.9) {
                        // nothing else between the two on that row
                        pairs.add(new double[] {dy + (q.x0 - p.x1) * 0.02, i, j});
                    }
                }
            }
            pairs.sort(Comparator.comparingDouble(p -> p[0]));
            for (double[] p : pairs) {
                int i = (int) p[1], j = (int) p[2];
                if (right[i] < 0 && left[j] < 0) {
                    right[i] = j;
                    left[j] = i;
                }
            }
            List<List<Cell>> rows = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (left[i] < 0) {
                    List<Cell> r = new ArrayList<>();
                    for (int j = i; j >= 0; j = right[j]) {
                        r.add(c.get(j));
                    }
                    rows.add(rtl ? r.reversed() : r);
                }
            }
            rows.sort(Comparator.comparingDouble(r -> r.stream().mapToInt(x -> x.box.y0 + x.box.y1).average().orElse(0)));
            rows.removeIf(r -> r.stream().allMatch(x -> x.text.equals(UNREAD)));
            Set<String> unsure = new LinkedHashSet<>();
            rows.stream().flatMap(List::stream).forEach(x -> unsure.addAll(x.unsure));
            return new Read(String.join("\n", rows.stream().map(r -> String.join(" | ", r.stream().map(Cell::text).toList())).toList()), unsure);
        }
    }

    // ---- ink ----------------------------------------------------------------------------------------------------------

    private static Gray draw(BufferedImage in, double k, double turn) {
        int w = (int) Math.round(in.getWidth() * k), h = (int) Math.round(in.getHeight() * k);
        BufferedImage g = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D d = g.createGraphics();
        d.setColor(Color.WHITE);
        d.fillRect(0, 0, w, h);
        d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        d.rotate(turn, w / 2.0, h / 2.0);
        d.drawImage(in, 0, 0, w, h, null);
        d.dispose();
        Gray o = new Gray(w, h);
        g.getRaster().getSamples(0, 0, w, h, 0, o.p);
        return o;
    }

    /** The paper's own shade taken away: the brightest of each neighbourhood is the paper there. */
    private static Gray flat(Gray g) {
        int s = 16, cw = (g.w + s - 1) / s, ch = (g.h + s - 1) / s;
        double[] c = new double[cw * ch], m = new double[cw * ch];
        for (int y = 0; y < ch; y++) {
            for (int x = 0; x < cw; x++) {
                int[] seen = new int[256];
                int n = 0;
                for (int j = Math.max(0, y * s - s); j < Math.min(g.h, y * s + 2 * s); j++) {
                    for (int i = Math.max(0, x * s - s); i < Math.min(g.w, x * s + 2 * s); i++, n++) {
                        seen[g.p[j * g.w + i]]++;
                    }
                }
                int v = 255;
                for (int a = seen[255]; v > 0 && a < n / 5; a += seen[v]) {
                    v--;
                }
                c[y * cw + x] = v;
            }
        }
        for (int y = 0; y < ch; y++) {
            for (int x = 0; x < cw; x++) {
                double t = 0;
                int n = 0;
                for (int j = Math.max(0, y - 1); j <= Math.min(ch - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(cw - 1, x + 1); i++, n++) {
                        t += c[j * cw + i];
                    }
                }
                m[y * cw + x] = t / n;
            }
        }
        Gray o = new Gray(g.w, g.h);
        int[] seen = new int[256];
        for (int y = 0; y < g.h; y++) {
            double fy = Math.max(0, Math.min(ch - 1, (y + .5) / s - .5));
            int y0 = (int) fy, y1 = Math.min(ch - 1, y0 + 1);
            for (int x = 0; x < g.w; x++) {
                double fx = Math.max(0, Math.min(cw - 1, (x + .5) / s - .5));
                int x0 = (int) fx, x1 = Math.min(cw - 1, x0 + 1);
                double ax = fx - x0, ay = fy - y0;
                double paper = (m[y0 * cw + x0] * (1 - ax) + m[y0 * cw + x1] * ax) * (1 - ay) + (m[y1 * cw + x0] * (1 - ax) + m[y1 * cw + x1] * ax) * ay;
                int v = (int) Math.min(255, 255 * (g.p[y * g.w + x] + 1) / (paper + 1));
                o.p[y * g.w + x] = v;
                seen[v]++;
            }
        }
        int dark = 0;
        for (int a = seen[0]; dark < 200 && a < o.p.length / 2000; a += seen[dark]) {
            dark++;
        }
        for (int i = 0; i < o.p.length; i++) {
            o.p[i] = Math.max(0, (o.p[i] - dark) * 255 / (255 - dark));
        }
        return o;
    }

    /** Where ink ends and paper begins (Otsu). */
    private static int otsu(Gray g) {
        long[] seen = new long[256];
        for (int v : g.p) {
            seen[v]++;
        }
        double sum = 0, sb = 0, wb = 0, best = -1, n = g.p.length;
        for (int i = 0; i < 256; i++) {
            sum += (double) i * seen[i];
        }
        int t = 128;
        for (int i = 0; i < 256; i++) {
            wb += seen[i];
            sb += (double) i * seen[i];
            if (wb > 0 && wb < n) {
                double d = sb / wb - (sum - sb) / (n - wb), v = wb * (n - wb) * d * d;
                if (v > best) {
                    best = v;
                    t = i;
                }
            }
        }
        return Math.min(200, t);
    }

    /** The turn, within six degrees, that makes the rows of ink sharpest. */
    private static double skew(Gray g) {
        int t = otsu(g), s = 3, n = 0;
        int[] xs = new int[g.p.length / 9 + g.w + g.h], ys = new int[xs.length];
        for (int y = 0; y < g.h; y += s) {
            for (int x = 0; x < g.w; x += s) {
                if (g.p[y * g.w + x] <= t && n < xs.length) {
                    xs[n] = x;
                    ys[n++] = y;
                }
            }
        }
        if (n < 200) {
            return 0;
        }
        double at = 0, best = -1, from = -6, to = 6;
        for (double step = 0.5; step > 0.05; step /= 5) {
            for (double a = from; a <= to + 1e-9; a += step) {
                double sin = Math.sin(Math.toRadians(a)), cos = Math.cos(Math.toRadians(a)), v = 0;
                int[] rows = new int[(g.h + g.w) / s * 2 + 4];
                for (int i = 0; i < n; i++) {
                    rows[(int) ((ys[i] * cos + xs[i] * sin + g.w * 0.2) / s) + 2]++;
                }
                for (int r : rows) {
                    v += (double) r * r;
                }
                if (v > best) {
                    best = v;
                    at = a;
                }
            }
            from = at - step;
            to = at + step;
        }
        return Math.toRadians(at);
    }

    /** Long straight runs are the lines of a table, not letters. */
    private static boolean[] rules(boolean[] ink, int w, int h, int len) {
        boolean[] m = new boolean[ink.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0, from = 0; x <= w; x++) {
                if (x == w || !ink[y * w + x]) {
                    if (x - from >= len) {
                        Arrays.fill(m, y * w + from, y * w + x, true);
                    }
                    from = x + 1;
                }
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0, from = 0; y <= h; y++) {
                if (y == h || !ink[y * w + x]) {
                    for (int i = y - from >= len ? from : y; i < y; i++) {
                        m[i * w + x] = true;
                    }
                    from = y + 1;
                }
            }
        }
        return grow(m, w, h, 3);
    }

    private static boolean[] grow(boolean[] m, int w, int h, int by) {
        boolean[] o = new boolean[m.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (m[y * w + x]) {
                    for (int j = Math.max(0, y - by); j <= Math.min(h - 1, y + by); j++) {
                        Arrays.fill(o, j * w + Math.max(0, x - by), j * w + Math.min(w - 1, x + by) + 1, true);
                    }
                }
            }
        }
        return o;
    }

    private static List<Piece> label(boolean[] m, int w, int h, int[] label) {
        int[] open = new int[m.length];
        List<Piece> out = new ArrayList<>();
        for (int s = 0; s < m.length; s++) {
            if (!m[s] || label[s] > 0) {
                continue;
            }
            int id = out.size() + 1, n = 0, ink = 0, x0 = w, x1 = 0, y0 = h, y1 = 0;
            open[n++] = s;
            label[s] = id;
            while (n > 0) {
                int q = open[--n], x = q % w, y = q / w;
                ink++;
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                y0 = Math.min(y0, y);
                y1 = Math.max(y1, y);
                for (int j = Math.max(0, y - 1); j <= Math.min(h - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(w - 1, x + 1); i++) {
                        int k = j * w + i;
                        if (m[k] && label[k] == 0) {
                            label[k] = id;
                            open[n++] = k;
                        }
                    }
                }
            }
            out.add(new Piece(new Box(x0, y0, x1, y1), ink, id));
        }
        return out;
    }
}
