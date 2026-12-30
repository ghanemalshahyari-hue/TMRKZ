package ae.mover.files;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every coordinate written in a text, found by rules and never by the model (ADR-147): decimal degrees, degrees and minutes,
 * degrees minutes seconds, UTM and MGRS, with Arabic or Western digits, on one line, under each other or in two columns of a
 * table. The grid arithmetic is the frontend's {@code coordFormats.ts}, checked against the same golden vectors.
 *
 * <p>What looks wrong is said and never corrected here: a longitude written before its latitude, a grid reference without its
 * zone, a place outside the country. {@link Hit#alternative} is what the person may then choose.
 */
public final class Coordinates {

    /** Null: a usable position. */
    public enum Problem {
        /** The first number is a longitude and nothing in the text says so; the alternative is the exchanged pair. */
        SWAPPED,
        /** UTM without its zone: read in zone 40, the alternative is zone 39. */
        NO_ZONE,
        /** Neither order puts it in the country. */
        OUTSIDE,
        /** Written as a military grid reference of the country's zones, but no such square exists; it has no position. */
        UNREAD
    }

    public record Point(double lat, double lng) {
    }

    /** {@code start}/{@code end}: where it stands in the text; {@code raw}: exactly as written there. */
    public record Hit(int start, int end, String raw, String kind, double lat, double lng, Problem problem, Point alternative) {
        public Point point() {
            return new Point(lat, lng);
        }
    }

    // the country and its waters, generously
    static final double LAT_MIN = 22.0, LAT_MAX = 27.0, LNG_MIN = 51.0, LNG_MAX = 57.5;

    private static final double A = 6378137.0, F = 1 / 298.257223563, K0 = 0.9996, N = F / (2 - F);
    private static final double BIG_A = (A / (1 + N)) * (1 + (N * N) / 4 + Math.pow(N, 4) / 64);
    private static final double[] BETA = {N / 2 - (2.0 / 3) * N * N + (37.0 / 96) * N * N * N, (1.0 / 48) * N * N + (1.0 / 15) * N * N * N,
            (17.0 / 480) * N * N * N};
    private static final double[] DELTA = {2 * N - (2.0 / 3) * N * N - 2 * N * N * N, (7.0 / 3) * N * N - (8.0 / 5) * N * N * N,
            (56.0 / 15) * N * N * N};
    private static final String BANDS = "CDEFGHJKLMNPQRSTUVWX";
    private static final String[] COL_SETS = {"ABCDEFGH", "JKLMNPQR", "STUVWXYZ"};
    private static final String ROWS = "ABCDEFGHJKLMNPQRSTUV";

    private static final String LAT_WORD = "(?:خط\\s*ال?عرض|دائرة\\s*ال?عرض|ال?عرض|latitude|lat\\b|شمال\\w*|northing)";
    private static final String LNG_WORD = "(?:خط\\s*ال?طول|ال?طول|longitude|long?\\b|lng\\b|شرق\\w*|easting)";
    private static final Pattern LAT = Pattern.compile(LAT_WORD, flags());
    private static final Pattern LNG = Pattern.compile(LNG_WORD, flags());

    private static final Pattern MGRS = Pattern.compile(
            "(?<![\\w.])(\\d{1,2})\\s?([C-HJ-NP-X])\\s?([A-HJ-NP-Z][A-HJ-NP-V])\\s?(\\d{5}\\s\\d{5}|\\d{4}\\s\\d{4}|\\d{3}\\s\\d{3}|\\d{10}|\\d{8}|\\d{6})(?![\\w.]*\\d)",
            Pattern.CASE_INSENSITIVE);
    private static final String GAP = "(?:\\s*m?[EN]?\\b)?[\\s|,;:/=-]{1,8}(?:(?:" + LAT_WORD + "|" + LNG_WORD + "|[EN])[\\s|,;:/=-]{0,6})?";
    private static final Pattern UTM = Pattern.compile("(?<![\\w.])(?:zone\\s*|نطاق\\s*)?(\\d{2})\\s?([C-HJ-NP-X])[\\s|,;:/-]{1,6}(?:(?:" + LNG_WORD
            + "|E)[\\s:=]{0,4})?(\\d{6}(?:\\.\\d+)?)" + GAP + "(\\d{7}(?:\\.\\d+)?)(?![\\d.]*\\d)", flags());
    private static final Pattern UTM_BARE = Pattern.compile("(?<![\\w.])(\\d{6}(?:\\.\\d+)?)" + GAP + "(\\d{7}(?:\\.\\d+)?)(?![\\d.]*\\d)", flags());
    private static final Pattern UTM_BARE_NE = Pattern.compile("(?<![\\w.])(\\d{7}(?:\\.\\d+)?)" + GAP + "(\\d{6}(?:\\.\\d+)?)(?![\\d.]*\\d)", flags());
    private static final Pattern ZONE = Pattern.compile("(?:zone|نطاق|المنطقة|utm)\\s*[:=(]?\\s*(39|40)|(?<!\\d)(39|40)\\s?(?:N|Q|R)\\b", flags());
    private static final Pattern COMPACT = Pattern.compile(
            "(?<![\\w.])(\\d{2})(\\d{2})(\\d{2}(?:\\.\\d+)?)?\\s?N[\\s,;|/-]*(\\d{3}|\\d{2})(\\d{2})(\\d{2}(?:\\.\\d+)?)?\\s?E(?!\\w)", Pattern.CASE_INSENSITIVE);

    private static final String HEM = "[NSEW](?![A-Za-z])|north|south|east|west|شمالا?ً?|جنوبا?ً?|شرقا?ً?|غربا?ً?";
    // one angle: marked with degrees; or three/two bare groups closed by a hemisphere; or a plain decimal
    private static final Pattern ANGLE = Pattern.compile(
            "(?<![\\w.])(?:(?<h0>[NSEW])\\s*)?(?:"
                    + "(?<d1>-?\\d{1,3}(?:\\.\\d+)?)\\s*(?:°|درجة|deg)\\s*(?:(?<m1>\\d{1,2}(?:\\.\\d+)?)\\s*(?:'(?!')|دقيقة|min)\\s*(?:(?<s1>\\d{1,2}(?:\\.\\d+)?)\\s*(?:\"|''|ثانية|sec)?)?)?"
                    + "|(?<d2>\\d{1,3})[\\s:-](?<m2>\\d{1,2}(?:\\.\\d+)?)(?:[\\s:-](?<s2>\\d{1,2}(?:\\.\\d+)?))?(?=\\s?(?:" + HEM + "))"
                    + "|(?<=[NSEW]\\s{0,3})(?<d4>\\d{1,3})[\\s:-](?<m4>\\d{1,2}(?:\\.\\d+)?)(?:[\\s:-](?<s4>\\d{1,2}(?:\\.\\d+)?))?(?![\\d.])"
                    + "|(?<d3>-?\\d{1,3}\\.\\d{2,})(?![\\d.])"
                    + ")(?:\\s?(?<h1>" + HEM + "))?", flags());

    private Coordinates() {
    }

    private static int flags() {
        return Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    }

    /** The same length, so a place in it is the same place in the original: Arabic digits, marks and commas as Western ones. */
    static String level(String text) {
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '٠' && c <= '٩') {
                b.append((char) ('0' + c - '٠'));
            } else if (c >= '۰' && c <= '۹') {
                b.append((char) ('0' + c - '۰'));
            } else {
                b.append(switch (c) {
                    case '٫' -> '.';
                    case '،', '؛' -> ',';
                    case '′', 'ʹ', '’', '‘', '`', '´' -> '\'';
                    case '″', 'ʺ', '”', '“' -> '"';
                    case 'º', '˚' -> '°';
                    case '−', '–' -> '-';
                    case '\u00a0', '\u202f', '\u2009', '\t', '\u200e', '\u200f', '\u202a', '\u202b', '\u202c', '\u2066', '\u2067', '\u2069' -> ' ';
                    default -> c;
                });
            }
        }
        return b.toString();
    }

    public static boolean inCountry(double lat, double lng) {
        return lat >= LAT_MIN && lat <= LAT_MAX && lng >= LNG_MIN && lng <= LNG_MAX;
    }

    private record Angle(int start, int end, double value, char axis, boolean marked) {
    }

    /** Every coordinate of the text, in order. */
    public static List<Hit> find(String original) {
        if (original == null || original.isBlank()) {
            return List.of();
        }
        String text = level(original);
        StringBuilder rest = new StringBuilder(text);
        List<Hit> out = new ArrayList<>();
        Matcher m = MGRS.matcher(rest.toString());
        while (m.find()) {
            Point p = fromMgrs(m.group().replaceAll("\\s+", ""));
            if (p != null) {
                out.add(hit(original, m.start(), m.end(), "MGRS", p, null, null));
                blank(rest, m.start(), m.end());
            } else if (m.group(1).equals("39") || m.group(1).equals("40")) {
                out.add(new Hit(m.start(), m.end(), original.substring(m.start(), m.end()), "MGRS", Double.NaN, Double.NaN, Problem.UNREAD, null));
                blank(rest, m.start(), m.end());
            }
        }
        m = UTM.matcher(rest.toString());
        while (m.find()) {
            char band = Character.toUpperCase(m.group(2).charAt(0));
            Point p = utm(Integer.parseInt(m.group(1)), band >= 'N', Double.parseDouble(m.group(3)), Double.parseDouble(m.group(4)));
            if (p != null) {
                out.add(hit(original, m.start(), m.end(), "UTM", p, null, null));
                blank(rest, m.start(), m.end());
            }
        }
        Integer zone = declaredZone(text);
        bare(UTM_BARE, original, rest, out, zone, 1, 2);
        bare(UTM_BARE_NE, original, rest, out, zone, 2, 1);
        m = COMPACT.matcher(rest.toString());
        while (m.find()) {
            double la = dms(m.group(1), m.group(2), m.group(3)), ln = dms(m.group(4), m.group(5), m.group(6));
            if (!Double.isNaN(la) && !Double.isNaN(ln)) {
                out.add(hit(original, m.start(), m.end(), "DMS", new Point(la, ln), null, null));
                blank(rest, m.start(), m.end());
            }
        }
        angles(original, rest.toString(), out);
        out.sort(Comparator.comparingInt(Hit::start));
        return out;
    }

    /** One coordinate typed or read by itself; null when the text holds none, or more than one. */
    public static Hit one(String text) {
        List<Hit> all = find(text);
        return all.size() == 1 ? all.get(0) : null;
    }

    private static void bare(Pattern p, String original, StringBuilder rest, List<Hit> out, Integer zone, int east, int north) {
        Matcher m = p.matcher(rest.toString());
        while (m.find()) {
            double e = Double.parseDouble(m.group(east)), n = Double.parseDouble(m.group(north));
            // the country's own grid numbers only: any six digits beside seven are not a place
            if (e < 160_000 || e > 840_000 || n < 2_400_000 || n > 3_000_000) {
                continue;
            }
            Point forty = utm(40, true, e, n), other = utm(39, true, e, n);
            if (zone != null) {
                out.add(hit(original, m.start(), m.end(), "UTM", zone == 40 ? forty : other, null, null));
            } else {
                out.add(hit(original, m.start(), m.end(), "UTM", forty, Problem.NO_ZONE, other));
            }
            blank(rest, m.start(), m.end());
        }
    }

    /** The one zone the text names; null when it names none, or both. */
    private static Integer declaredZone(String text) {
        Matcher m = ZONE.matcher(text);
        Integer z = null;
        while (m.find()) {
            int v = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
            if (z != null && z != v) {
                return null;
            }
            z = v;
        }
        return z;
    }

    private static void angles(String original, String text, List<Hit> out) {
        List<Angle> all = new ArrayList<>();
        Matcher m = ANGLE.matcher(text);
        for (int from = 0; from <= text.length() && m.find(from);) {
            Angle a = angle(m);
            if (a != null) {
                all.add(a);
            }
            // «N 24.45 E 54.37»: the letter after the number belongs to the next one
            from = Math.max(m.start() + 1, m.group("h0") != null && m.group("h1") != null ? m.start("h1") : m.end());
        }
        boolean[] used = new boolean[all.size()];
        // two on the same line first (a table row, or «lat, lng»), then one under the other
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i + 1 < all.size(); i++) {
                if (used[i] || used[i + 1]) {
                    continue;
                }
                Angle a = all.get(i), b = all.get(i + 1);
                String gap = text.substring(a.end(), b.start());
                long lines = gap.chars().filter(c -> c == '\n').count();
                if (gap.length() > 70 || gap.chars().anyMatch(Character::isDigit) || lines != pass) {
                    continue;
                }
                if (pass == 1 && !(a.axis() != 0 && b.axis() != 0 || labelled(text, a) != 0 && labelled(text, b) != 0)) {
                    continue; // one under the other only when each says which it is
                }
                Hit h = pair(original, text, a, b);
                if (h != null) {
                    out.add(h);
                    used[i] = used[i + 1] = true;
                }
            }
        }
    }

    private static Angle angle(Matcher m) {
        String h0 = m.group("h0"), h1 = m.group("h1");
        char hem = axisLetter(h0 != null ? h0 : h1);
        double v;
        boolean marked = true;
        if (m.group("d1") != null) {
            v = dms(m.group("d1"), m.group("m1"), m.group("s1"));
        } else if (m.group("d2") != null) {
            v = dms(m.group("d2"), m.group("m2"), m.group("s2"));
        } else if (m.group("d4") != null) {
            v = dms(m.group("d4"), m.group("m4"), m.group("s4"));
        } else {
            v = Double.parseDouble(m.group("d3"));
            marked = hem != 0;
            int dp = m.group("d3").length() - m.group("d3").indexOf('.') - 1;
            // «12.50» beside «99.75» is money or a measure: two decimals count only where the country is
            boolean here = v >= LAT_MIN && v <= LAT_MAX || v >= LNG_MIN && v <= LNG_MAX;
            if (dp < 3 && !marked && !here) {
                return null;
            }
        }
        if (Double.isNaN(v) || Math.abs(v) > 180) {
            return null;
        }
        if (hem == 'S' || hem == 'W') {
            v = -Math.abs(v);
        }
        char axis = hem == 'N' || hem == 'S' ? 'y' : hem == 'E' || hem == 'W' ? 'x' : 0;
        return new Angle(m.start(), h0 != null && h1 != null ? m.start("h1") : m.end(), v, axis, marked);
    }

    private static char axisLetter(String h) {
        if (h == null) {
            return 0;
        }
        String s = h.toUpperCase(Locale.ROOT);
        return s.startsWith("N") || s.startsWith("ش") && s.contains("م") ? 'N' : s.startsWith("S") || s.startsWith("ج") ? 'S'
                : s.startsWith("E") || s.startsWith("ش") ? 'E' : 'W';
    }

    private static Hit pair(String original, String text, Angle a, Angle b) {
        char ax = a.axis(), bx = b.axis();
        if (ax != 0 && ax == bx) {
            return null;
        }
        char first = ax != 0 ? ax : bx != 0 ? (bx == 'x' ? 'y' : 'x') : 0;
        if (first == 0) {
            char la = labelled(text, a), lb = labelled(text, b);
            first = la != 0 && la != lb ? la : la == 0 && lb != 0 ? (lb == 'x' ? 'y' : 'x') : 0;
        }
        if (first == 0) {
            first = header(text, a);
        }
        boolean said = first != 0;
        double lat = first == 'x' ? b.value() : a.value(), lng = first == 'x' ? a.value() : b.value();
        if (!said && !a.marked() && !b.marked() && !inCountry(lat, lng) && !inCountry(lng, lat)
                && (decimals(original, a) < 4 || decimals(original, b) < 4)) {
            return null; // two unrelated decimals (a price, a distance), not a place
        }
        if (Math.abs(lat) > 90 && Math.abs(lng) > 90) {
            return null;
        }
        String kind = a.marked() && original.substring(a.start(), a.end()).chars().filter(c -> c >= '0' && c <= '9' || c >= '٠' && c <= '٩').count() > 0
                && level(original.substring(a.start(), a.end())).contains("'") ? "DMS" : "DD";
        Problem problem = null;
        Point other = null;
        if (!inCountry(lat, lng)) {
            if (inCountry(lng, lat)) {
                problem = Problem.SWAPPED;
                other = new Point(lng, lat);
            } else {
                problem = Problem.OUTSIDE;
            }
        }
        return hit(original, a.start(), b.end(), kind, new Point(lat, lng), problem, other);
    }

    private static int decimals(String text, Angle a) {
        String s = level(text.substring(a.start(), a.end()));
        int dot = s.indexOf('.');
        return dot < 0 ? 0 : (int) s.substring(dot + 1).chars().takeWhile(Character::isDigit).count();
    }

    /** «خط العرض: 24.45»: the word just before this number on its own line; 'y' for latitude, 'x' for longitude. */
    private static char labelled(String text, Angle a) {
        int from = Math.max(text.lastIndexOf('\n', Math.max(0, a.start() - 1)) + 1, a.start() - 40);
        String before = text.substring(Math.min(from, a.start()), a.start());
        int digit = -1;
        for (int i = 0; i < before.length(); i++) {
            if (Character.isDigit(before.charAt(i))) {
                digit = i;
            }
        }
        before = before.substring(digit + 1);
        int y = last(LAT, before), x = last(LNG, before);
        return y < 0 && x < 0 ? 0 : y > x ? 'y' : 'x';
    }

    /** The table's own header above this row: which of the two columns comes first there. */
    private static char header(String text, Angle a) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, a.start() - 1)) + 1;
        int lineEnd = text.indexOf('\n', a.start());
        if (!text.substring(lineStart, lineEnd < 0 ? text.length() : lineEnd).contains("|")) {
            return 0;
        }
        int end = lineStart - 1;
        for (int k = 0; k < 2000 && end > 0; k++) {
            int start = text.lastIndexOf('\n', end - 1) + 1;
            String line = text.substring(start, end);
            if (!line.contains("|")) {
                return 0;
            }
            Matcher y = LAT.matcher(line), x = LNG.matcher(line);
            if (y.find() && x.find()) {
                return y.start() < x.start() ? 'y' : 'x';
            }
            end = start - 1;
        }
        return 0;
    }

    private static int last(Pattern p, String s) {
        Matcher m = p.matcher(s);
        int at = -1;
        while (m.find()) {
            at = m.start();
        }
        return at;
    }

    private static double dms(String d, String m, String s) {
        double deg = Double.parseDouble(d), min = m == null ? 0 : Double.parseDouble(m), sec = s == null ? 0 : Double.parseDouble(s);
        if (min >= 60 || sec >= 60 || (m != null && deg != Math.rint(deg)) || (s != null && min != Math.rint(min))) {
            return Double.NaN;
        }
        double v = Math.abs(deg) + min / 60 + sec / 3600;
        return d.startsWith("-") ? -v : v;
    }

    private static void blank(StringBuilder b, int from, int to) {
        for (int i = from; i < to; i++) {
            b.setCharAt(i, '\u0001');
        }
    }

    private static Hit hit(String original, int start, int end, String kind, Point p, Problem problem, Point other) {
        Problem q = problem == null && !inCountry(p.lat(), p.lng()) ? Problem.OUTSIDE : problem;
        return new Hit(start, end, original.substring(start, end).trim(), kind, round(p.lat()), round(p.lng()), q,
                other == null ? null : new Point(round(other.lat()), round(other.lng())));
    }

    private static double round(double v) {
        return Math.round(v * 1e8) / 1e8;
    }

    // ---- the grid -------------------------------------------------------------------------------------------------------

    static Point utm(int zone, boolean north, double easting, double northing) {
        if (zone < 1 || zone > 60 || easting < 100_000 || easting > 900_000 || northing < 0 || northing > 10_000_000) {
            return null;
        }
        double xi = (northing - (north ? 0 : 10_000_000)) / (K0 * BIG_A), eta = (easting - 500_000) / (K0 * BIG_A);
        double xi1 = xi, eta1 = eta;
        for (int i = 0; i < 3; i++) {
            int j = 2 * (i + 1);
            xi1 -= BETA[i] * Math.sin(j * xi) * Math.cosh(j * eta);
            eta1 -= BETA[i] * Math.cos(j * xi) * Math.sinh(j * eta);
        }
        double chi = Math.asin(Math.sin(xi1) / Math.cosh(eta1)), phi = chi;
        for (int i = 0; i < 3; i++) {
            phi += DELTA[i] * Math.sin(2 * (i + 1) * chi);
        }
        double lng = (zone - 1) * 6 - 180 + 3 + Math.toDegrees(Math.atan2(Math.sinh(eta1), Math.cos(xi1)));
        double lat = Math.toDegrees(phi);
        return Math.abs(lat) > 84 ? null : new Point(lat, lng);
    }

    /** The south-west corner of the named cell; null when the reference is impossible. */
    static Point fromMgrs(String text) {
        Matcher m = Pattern.compile("^(\\d{1,2})([C-HJ-NP-X])([A-HJ-NP-Z])([A-HJ-NP-V])(\\d{0,10})$").matcher(text.toUpperCase(Locale.ROOT));
        if (!m.matches() || m.group(5).length() % 2 != 0) {
            return null;
        }
        int zone = Integer.parseInt(m.group(1));
        if (zone < 1 || zone > 60) {
            return null;
        }
        int col = COL_SETS[(zone - 1) % 3].indexOf(m.group(3));
        if (col < 0) {
            return null;
        }
        int half = m.group(5).length() / 2;
        double scale = half > 0 ? Math.pow(10, 5 - half) : 1e5;
        double e = (col + 1) * 100_000 + (half > 0 ? Integer.parseInt(m.group(5).substring(0, half)) * scale : 0);
        int row = ROWS.indexOf(m.group(4));
        double n100 = Math.floorMod(row - (zone % 2 == 0 ? 5 : 0), 20) * 100_000.0 + (half > 0 ? Integer.parseInt(m.group(5).substring(half)) * scale : 0);
        char band = m.group(2).charAt(0);
        double south = BANDS.indexOf(band) * 8 - 80, top = band == 'X' ? 84 : south + 8;
        double slack = (half > 0 ? scale : 100_000) / 110_574 + 1e-6;
        for (int k = 0; k < 5; k++) {
            Point p = utm(zone, band >= 'N', e, n100 + k * 2_000_000);
            if (p != null && p.lat() >= south - slack && p.lat() <= top + slack) {
                return p;
            }
        }
        return null;
    }
}
