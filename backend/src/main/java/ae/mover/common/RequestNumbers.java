package ae.mover.common;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The numbers people read. A stationing request is numbered as in the movement programme (ADR-173): TMRKZ, the local year, the
 * number of the requesting unit in seven digits, and that unit's serial in that year — «TMRKZ-2026-0300102-022». The others keep
 * the form of ADR-141: kind, local year and a serial of the year — «ص-2026/0014» — for a facility request may be read in summary by
 * someone its unit is not named to. The register's row stays locked until the caller's transaction ends, so a sending that is
 * refused leaves no gap and two sent at once never share a number.
 */
public final class RequestNumbers {

    public enum Series {
        ACCESS("ص"), FACILITY("م"), SUPPORT("ب");

        private final String letter;

        Series(String letter) {
            this.letter = letter;
        }
    }

    private static final String DRAFT = "مسودة ";

    private RequestNumbers() {
    }

    /** The next number of a stationing request of this unit; call it inside the transaction that sends the request. */
    public static String stationing(JdbcClient jdbc, UUID unit, Instant now) {
        int year = now.atZone(Times.DISPLAY_ZONE).getYear();
        String no = unitNumber(jdbc, unit);
        return format(year, no, next(jdbc, "TMRKZ-" + no, year));
    }

    static String format(int year, String unit, int n) {
        return String.format(java.util.Locale.ROOT, "TMRKZ-%d-%s-%03d", year, "0".repeat(Math.max(0, 7 - unit.length())) + unit, n);
    }

    /** The unit's own number, without zeros in front; one that has none in the source is given one from 9000001 on, once. */
    private static String unitNumber(JdbcClient jdbc, UUID unit) {
        String own = jdbc.sql("select source_external_id from organization where id = :u").param("u", unit).query(String.class).optional().orElse(null);
        if (own != null && own.matches("[0-9]{1,15}") && !own.matches("0+")) {
            return own.replaceFirst("^0+", "");
        }
        // one at a time, and never a number a unit of the source has
        jdbc.sql("select pg_advisory_xact_lock(hashtext('unit_request_number'))").query().listOfRows();
        jdbc.sql("""
                insert into unit_request_number(organization_id, number)
                select :u, n from (select greatest(9000000, (select max(number) from unit_request_number),
                         (select max(source_external_id::bigint) from organization where source_external_id ~ '^9[0-9]{6}$')) + 1 as n) x
                on conflict (organization_id) do nothing""").param("u", unit).update();
        return String.valueOf(jdbc.sql("select number from unit_request_number where organization_id = :u").param("u", unit).query(Long.class).single());
    }

    private static int next(JdbcClient jdbc, String series, int year) {
        return jdbc.sql("""
                insert into number_register(series, year, last) values (:s, :y, 1)
                on conflict (series, year) do update set last = number_register.last + 1 returning last""")
                .param("s", series).param("y", year).query(Integer.class).single();
    }

    /** The next official number of the other kinds; call it inside the transaction that sends the request. */
    public static String official(JdbcClient jdbc, Series series, Instant now) {
        int year = now.atZone(Times.DISPLAY_ZONE).getYear();
        return format(series, year, next(jdbc, series.name(), year));
    }

    static String format(Series series, int year, int n) {
        return series.letter + "-" + year + "/" + String.format(java.util.Locale.ROOT, "%04d", n);
    }

    /** What an unsent request is called: a plain serial, never an official number. */
    public static String draft(JdbcClient jdbc, boolean stationing) {
        return DRAFT + jdbc.sql("select nextval(cast(:s as regclass))").param("s", stationing ? "restationing_request_no" : "request_number_seq")
                .query(Long.class).single();
    }

    /** A request numbered before ADR-141 keeps its number when it is sent. */
    public static boolean isDraft(String number) {
        return number != null && number.startsWith(DRAFT);
    }
}
