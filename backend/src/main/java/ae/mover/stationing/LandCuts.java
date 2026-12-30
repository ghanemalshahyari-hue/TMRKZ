package ae.mover.stationing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import ae.mover.common.ApiException;
import ae.mover.common.Json;

/**
 * The geometry of cutting a piece of land (ADR-150): along a line the person draws, into a number of equal pieces the person
 * chooses, or along the edge of a shape the person puts on it. Nothing is stored here and no place is proposed: every cut is the
 * person's own press, and what they give away is checked again when it is saved.
 */
@Component
class LandCuts {

    /** Below this a piece cannot be given (LandParts), so a cut leaving one is refused or the sliver is dropped. */
    static final double SMALLEST_M2 = 100;
    private static final String G = "ST_SetSRID(ST_GeomFromGeoJSON(%s), 4326)";
    /** Larger than any land: how far a drawn line is carried on, in multiples of its own length and of the land's size. */
    private static final double FAR = 3;

    private final JdbcClient jdbc;
    private final Json json;

    LandCuts(JdbcClient jdbc, Json json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** {@code from}: the piece it came from, by its place in the list; {@code at}: where its name stands, inside it. */
    record Piece(int from, String geo, double areaM2, String at) {
    }

    Map<String, Object> view(Piece p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", p.from());
        m.put("geometry", json.map(p.geo()));
        m.put("areaM2", Math.round(p.areaM2()));
        m.put("at", json.map(p.at()).get("coordinates"));
        return m;
    }

    private static final String PIECES = """
             select ST_AsGeoJSON(d.geom) as g, ST_Area(d.geom::geography) as m2, ST_AsGeoJSON((ST_MaximumInscribedCircle(d.geom)).center) as c
               from x, lateral ST_Dump(ST_CollectionExtract(x.g, 3)) d where ST_Area(d.geom::geography) >= 1 order by m2 desc""";

    /** The land without what was already given, keeping the camp's gap around it. */
    List<Piece> free(String land, List<String> given, double gap) {
        return jdbc.sql("with p as (select " + G.formatted("value") + " as g from jsonb_array_elements_text(cast(:p as jsonb))), x as (select ST_Difference(" + G.formatted(":l")
                        + ", coalesce((select ST_Union(case when :gap > 0 then ST_Buffer(g::geography, :gap)::geometry else g end) from p), ST_GeomFromText('POLYGON EMPTY', 4326))) as g)" + PIECES)
                .param("p", json.write(given)).param("l", land).param("gap", gap).query((rs, n) -> new Piece(0, rs.getString("g"), rs.getDouble("m2"), rs.getString("c"))).list().stream()
                .filter(p -> p.areaM2() >= SMALLEST_M2).toList();
    }

    /** Along a line. It is carried on to the edges of each piece it mostly crosses, so it need not be drawn exactly from edge to edge. */
    List<Piece> line(List<String> pieces, double[] a, double[] b, double gap) {
        double far = FAR * size(pieces);
        String full = lineOf(a, b, far), drawn = lineOf(a, b, 0);
        List<double[]> met = new ArrayList<>();
        for (String p : pieces) {
            met.add(jdbc.sql("select ST_Length(ST_Intersection(p, " + G.formatted(":d") + ")::geography) as drawn, ST_Length(ST_Intersection(p, " + G.formatted(":f") + ")::geography) as whole from (select "
                    + G.formatted(":p") + " as p) x").param("p", p).param("d", drawn).param("f", full).query((rs, n) -> new double[] { rs.getDouble("drawn"), rs.getDouble("whole") }).single());
        }
        boolean across = met.stream().anyMatch(m -> m[0] > 0 && m[0] >= m[1] / 2);
        int longest = 0;
        for (int i = 1; i < met.size(); i++) {
            longest = met.get(i)[0] > met.get(longest)[0] ? i : longest;
        }
        List<Piece> out = new ArrayList<>();
        boolean cut = false;
        for (int i = 0; i < pieces.size(); i++) {
            double[] m = met.get(i);
            boolean here = m[0] > 0 && (across ? m[0] >= m[1] / 2 : i == longest);
            List<Piece> made = here ? along(i, pieces.get(i), full, gap) : List.of();
            if (made.size() > 1) {
                cut = true;
                out.addAll(made);
            } else {
                out.add(whole(i, pieces.get(i)));
            }
        }
        if (!cut) {
            throw ApiException.validation("الخط لا يقطع المنطقة إلى جزأين. اسحبه من جهة إلى الجهة المقابلة.");
        }
        return out;
    }

    /** Into equal areas: across the longer side, again and again, so the pieces stay close to square. */
    List<Piece> equal(List<String> pieces, int target, int count, double gap) {
        List<Piece> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            if (i == target) {
                halves(i, pieces.get(i), count, gap, out);
            } else {
                out.add(whole(i, pieces.get(i)));
            }
        }
        if (out.stream().anyMatch(p -> p.from() == target && p.areaM2() < SMALLEST_M2)) {
            throw ApiException.validation("المنطقة أصغر من أن تُقسَّم إلى " + count + "؛ أصغر جزء 100 م².");
        }
        return out;
    }

    /** The shape becomes a piece of its own; what lies outside the piece it is on is left out. */
    List<Piece> shape(List<String> pieces, String shape, double gap) {
        int on = -1;
        double most = 0;
        for (int i = 0; i < pieces.size(); i++) {
            double m = jdbc.sql("select ST_Area(ST_Intersection(" + G.formatted(":p") + ", " + G.formatted(":s") + ")::geography)").param("p", pieces.get(i)).param("s", shape).query(Double.class).single();
            if (m > most) {
                most = m;
                on = i;
            }
        }
        if (most < SMALLEST_M2) {
            throw ApiException.validation("ارسم الشكل داخل أرض لم تُخصص بعد، بمساحة 100 م² على الأقل.");
        }
        List<Piece> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            if (i != on) {
                out.add(whole(i, pieces.get(i)));
                continue;
            }
            int at = i;
            out.add(pieces("ST_Intersection(" + G.formatted(":p") + ", " + G.formatted(":b") + ")", at, pieces.get(i), shape, 0).get(0));
            out.addAll(pieces("ST_Difference(" + G.formatted(":p") + ", case when :gap > 0 then ST_Buffer(" + G.formatted(":b") + "::geography, :gap)::geometry else " + G.formatted(":b") + " end)", at,
                    pieces.get(i), shape, gap).stream().filter(p -> p.areaM2() >= SMALLEST_M2).toList());
        }
        return out;
    }

    private List<Piece> along(int from, String piece, String full, double gap) {
        String how = gap > 0 ? "ST_Difference(" + G.formatted(":p") + ", ST_Buffer(" + G.formatted(":b") + "::geography, :gap / 2.0)::geometry)" : "ST_Split(" + G.formatted(":p") + ", " + G.formatted(":b") + ")";
        return pieces(how, from, piece, full, gap).stream().filter(p -> p.areaM2() >= SMALLEST_M2).toList();
    }

    private List<Piece> pieces(String how, int from, String p, String by, double gap) {
        return jdbc.sql("with x as (select " + how + " as g, cast(:gap as double precision) as gap)" + PIECES).param("p", p).param("b", by).param("gap", gap)
                .query((rs, n) -> new Piece(from, rs.getString("g"), rs.getDouble("m2"), rs.getString("c"))).list();
    }

    Piece whole(int from, String p) {
        return pieces("case when cast(:b as text) is null then " + G.formatted(":p") + " end", from, p, null, 0).get(0);
    }

    private void halves(int from, String piece, int count, double gap, List<Piece> out) {
        if (count <= 1) {
            out.add(whole(from, piece));
            return;
        }
        int first = count <= 3 ? 1 : count / 2;
        Flat f = new Flat(rings(piece));
        double[][] line = f.cutAt((double) first / count);
        List<Piece> made = along(from, piece, lineOf(line[0], line[1], 0), gap);
        if (made.size() < 2) {
            throw ApiException.validation("المنطقة أصغر من أن تُقسَّم إلى هذا العدد.");
        }
        // the two sides of the line; a land with a bay may leave a third piece, which stands on its own
        List<Piece> a = made.stream().filter(p -> f.before(rings(p.geo()).get(0))).toList(), b = made.stream().filter(p -> !a.contains(p)).toList();
        if (a.isEmpty() || b.isEmpty()) {
            throw ApiException.validation("شكل المنطقة لا يسمح بتقسيم متساوٍ. قصّها بخط.");
        }
        halves(from, a.get(0).geo(), first, gap, out);
        halves(from, b.get(0).geo(), count - first, gap, out);
        out.addAll(a.subList(1, a.size()));
        out.addAll(b.subList(1, b.size()));
    }

    // ---- plane geometry -----------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private List<List<List<Number>>> rings(String geo) {
        return (List<List<List<Number>>>) json.map(geo).get("coordinates");
    }

    /** The larger side of the box around all the pieces, in degrees. */
    private double size(List<String> pieces) {
        double x0 = 180, x1 = -180, y0 = 90, y1 = -90;
        for (String p : pieces) {
            for (List<Number> c : rings(p).get(0)) {
                x0 = Math.min(x0, c.get(0).doubleValue());
                x1 = Math.max(x1, c.get(0).doubleValue());
                y0 = Math.min(y0, c.get(1).doubleValue());
                y1 = Math.max(y1, c.get(1).doubleValue());
            }
        }
        return Math.max(x1 - x0, y1 - y0);
    }

    private String lineOf(double[] a, double[] b, double beyond) {
        double dx = b[0] - a[0], dy = b[1] - a[1], k = beyond / Math.hypot(dx, dy);
        return json.write(Map.of("type", "LineString", "coordinates", List.of(List.of(a[0] - dx * k, a[1] - dy * k), List.of(b[0] + dx * k, b[1] + dy * k))));
    }

    /** A polygon on a plane in metres, turned so that its longer side lies along x. */
    private static final class Flat {
        private final List<double[][]> rings = new ArrayList<>();
        private final double lng0, lat0, kx, ky = 111_132, cos, sin;
        private double min = Double.MAX_VALUE, max = -Double.MAX_VALUE, low = Double.MAX_VALUE, high = -Double.MAX_VALUE, at;

        Flat(List<List<List<Number>>> geo) {
            lng0 = geo.get(0).get(0).get(0).doubleValue();
            lat0 = geo.get(0).get(0).get(1).doubleValue();
            kx = 111_320 * Math.cos(Math.toRadians(lat0));
            List<double[][]> plain = geo.stream().map(r -> r.stream().map(c -> new double[] { (c.get(0).doubleValue() - lng0) * kx, (c.get(1).doubleValue() - lat0) * ky }).toArray(double[][]::new)).toList();
            // the smallest box around it stands on one of its sides
            double[][] outer = plain.get(0);
            double best = Double.MAX_VALUE, turn = 0;
            for (int i = 0; i + 1 < outer.length; i++) {
                double t = Math.atan2(outer[i + 1][1] - outer[i][1], outer[i + 1][0] - outer[i][0]);
                double[] box = box(outer, t);
                double w = box[1] - box[0], h = box[3] - box[2];
                if (w * h < best * 0.999) {
                    best = w * h;
                    turn = w >= h ? t : t + Math.PI / 2;
                }
            }
            cos = Math.cos(turn);
            sin = Math.sin(turn);
            for (double[][] r : plain) {
                double[][] q = new double[r.length][];
                for (int i = 0; i < r.length; i++) {
                    q[i] = new double[] { r[i][0] * cos + r[i][1] * sin, -r[i][0] * sin + r[i][1] * cos };
                    min = Math.min(min, q[i][0]);
                    max = Math.max(max, q[i][0]);
                    low = Math.min(low, q[i][1]);
                    high = Math.max(high, q[i][1]);
                }
                rings.add(q);
            }
        }

        private static double[] box(double[][] r, double t) {
            double c = Math.cos(t), s = Math.sin(t);
            double[] b = { Double.MAX_VALUE, -Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE };
            for (double[] p : r) {
                double x = p[0] * c + p[1] * s, y = -p[0] * s + p[1] * c;
                b[0] = Math.min(b[0], x);
                b[1] = Math.max(b[1], x);
                b[2] = Math.min(b[2], y);
                b[3] = Math.max(b[3], y);
            }
            return b;
        }

        /** The line across it that leaves this share of its area on one side, carried past both edges. */
        double[][] cutAt(double share) {
            double total = area(max + 1), a = min, b = max;
            for (int i = 0; i < 60; i++) {
                at = (a + b) / 2;
                if (area(at) < total * share) {
                    a = at;
                } else {
                    b = at;
                }
            }
            double over = high - low + 10;
            return new double[][] { back(at, low - over), back(at, high + over) };
        }

        /** The side of the line a piece lies on, by the vertex that stands farthest from it. */
        boolean before(List<List<Number>> ring) {
            double far = 0;
            for (List<Number> c : ring) {
                double x = (c.get(0).doubleValue() - lng0) * kx * cos + (c.get(1).doubleValue() - lat0) * ky * sin - at;
                far = Math.abs(x) > Math.abs(far) ? x : far;
            }
            return far < 0;
        }

        private double[] back(double x, double y) {
            return new double[] { lng0 + (x * cos - y * sin) / kx, lat0 + (x * sin + y * cos) / ky };
        }

        /** The area at or before x = t: the outer ring less its holes. */
        private double area(double t) {
            double sum = 0;
            for (int k = 0; k < rings.size(); k++) {
                double[][] r = rings.get(k);
                double twice = 0;
                double[] first = null, last = null;
                for (int i = 0; i + 1 < r.length; i++) {
                    double[] p = r[i], q = r[i + 1];
                    List<double[]> add = new ArrayList<>(2);
                    if (p[0] <= t) {
                        add.add(p);
                    }
                    if ((p[0] <= t) != (q[0] <= t)) {
                        add.add(new double[] { t, p[1] + (q[1] - p[1]) * (t - p[0]) / (q[0] - p[0]) });
                    }
                    for (double[] v : add) {
                        if (last != null) {
                            twice += last[0] * v[1] - v[0] * last[1];
                        }
                        first = first == null ? v : first;
                        last = v;
                    }
                }
                if (first != null) {
                    twice += last[0] * first[1] - first[0] * last[1];
                }
                sum += (k == 0 ? 1 : -1) * Math.abs(twice) / 2;
            }
            return sum;
        }
    }
}
