package ae.mover.maplibrary;

import java.util.regex.Pattern;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Coordinates from one system to another, computed by the database's PROJ (no network, the grids it is installed with). */
@Component
class MapProjector {

    static final String WGS84 = "EPSG:4326";
    private static final int CHUNK = 20_000;
    private static final Pattern CODE = Pattern.compile("EPSG:\\d{4,6}");
    private static final Pattern WKT = Pattern.compile("(?s)\\s*(PROJCS|GEOGCS|PROJCRS|GEOGCRS|BOUNDCRS|COMPD_CS|COMPOUNDCRS)\\s*\\[.{10,20000}\\]\\s*");

    private final JdbcClient jdbc;

    MapProjector(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** x1, y1, x2, y2 … in place. */
    void transform(String from, String to, double[] xy) {
        if (from.equals(to)) {
            return;
        }
        for (String s : new String[] {from, to}) {
            if (!CODE.matcher(s).matches() && !WKT.matcher(s).matches()) {
                throw new MapFileException("نظام الإحداثيات غير معروف. اختر النظام الصحيح للملف.", "SRS");
            }
        }
        for (int at = 0; at < xy.length; at += CHUNK * 2) {
            int end = Math.min(xy.length, at + CHUNK * 2);
            StringBuilder xs = new StringBuilder("{");
            StringBuilder ys = new StringBuilder("{");
            for (int i = at; i < end; i += 2) {
                if (!Double.isFinite(xy[i]) || !Double.isFinite(xy[i + 1])) {
                    throw new MapFileException("في الملف إحداثيات غير صحيحة.");
                }
                xs.append(i > at ? "," : "").append(xy[i]);
                ys.append(i > at ? "," : "").append(xy[i + 1]);
            }
            int[] n = {at};
            try {
                jdbc.sql("""
                        select st_x(p) as x, st_y(p) as y from (
                          select ord, st_transform(st_makepoint(x, y), cast(:from as text), cast(:to as text)) as p
                            from unnest(cast(:xs as float8[]), cast(:ys as float8[])) with ordinality as u(x, y, ord)) q order by ord""")
                        .param("from", from).param("to", to).param("xs", xs.append('}').toString()).param("ys", ys.append('}').toString())
                        .query(rs -> {
                            xy[n[0]++] = rs.getDouble(1);
                            xy[n[0]++] = rs.getDouble(2);
                        });
            } catch (DataAccessException e) {
                throw new MapFileException("إحداثيات الملف لا تناسب نظام الإحداثيات «" + label(from.equals(WGS84) ? to : from) + "». اختر النظام الصحيح.", "SRS");
            }
        }
        for (double v : xy) {
            if (!Double.isFinite(v)) {
                throw new MapFileException("إحداثيات الملف لا تناسب نظام الإحداثيات «" + label(from.equals(WGS84) ? to : from) + "». اختر النظام الصحيح.", "SRS");
            }
        }
    }

    /** What a coordinate system is called on the screen. */
    static String label(String srs) {
        return switch (srs) {
            case "EPSG:4326" -> "درجات WGS84";
            case "EPSG:3857" -> "خرائط الإنترنت (3857)";
            case "EPSG:32639" -> "UTM 39 شمال WGS84";
            case "EPSG:32640" -> "UTM 40 شمال WGS84";
            case "EPSG:27039" -> "UTM 39 شمال نهروان 1967";
            case "EPSG:27040" -> "UTM 40 شمال نهروان 1967";
            default -> srs.startsWith("EPSG:") ? srs : wktName(srs);
        };
    }

    private static String wktName(String wkt) {
        int a = wkt.indexOf('"');
        int b = wkt.indexOf('"', a + 1);
        return a < 0 || b < 0 ? "نظام من ملف prj" : wkt.substring(a + 1, Math.min(b, a + 80));
    }

    // ---- web mercator, 0…1 from the north-west --------------------------------------------------------------------------

    static double mx(double lng) {
        return (lng + 180) / 360;
    }

    static double my(double lat) {
        double s = Math.sin(Math.toRadians(Math.max(-85.0511, Math.min(85.0511, lat))));
        return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI);
    }

    static double lng(double mx) {
        return mx * 360 - 180;
    }

    static double lat(double my) {
        return Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * my))));
    }
}
