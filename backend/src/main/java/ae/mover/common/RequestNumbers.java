package ae.mover.common;

import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The numbers people read (ADR-141): kind, local year and a serial that starts again each year — «ت-2026/0014». The year and the
 * serial are joined by «/», which keeps their order inside Arabic text. The register's row stays locked until the caller's
 * transaction ends, so a sending that is refused leaves no gap.
 */
public final class RequestNumbers {

    public enum Series {
        STATIONING("ت"), ACCESS("ص"), FACILITY("م"), SUPPORT("ب");

        private final String letter;

        Series(String letter) {
            this.letter = letter;
        }
    }

    private static final String DRAFT = "مسودة ";

    private RequestNumbers() {
    }

    /** The next official number; call it inside the transaction that sends the request. */
    public static String official(JdbcClient jdbc, Series series, Instant now) {
        int year = now.atZone(Times.DISPLAY_ZONE).getYear();
        int n = jdbc.sql("""
                insert into number_register(series, year, last) values (:s, :y, 1)
                on conflict (series, year) do update set last = number_register.last + 1 returning last""")
                .param("s", series.name()).param("y", year).query(Integer.class).single();
        return format(series, year, n);
    }

    static String format(Series series, int year, int n) {
        return series.letter + "-" + year + "/" + String.format(java.util.Locale.ROOT, "%04d", n);
    }

    /** What an unsent request is called: a plain serial, never an official number. */
    public static String draft(JdbcClient jdbc, Series series) {
        String sequence = series == Series.STATIONING ? "restationing_request_no" : "request_number_seq";
        return DRAFT + jdbc.sql("select nextval(cast(:s as regclass))").param("s", sequence).query(Long.class).single();
    }

    /** A request numbered before ADR-141 keeps its number when it is sent. */
    public static boolean isDraft(String number) {
        return number != null && number.startsWith(DRAFT);
    }
}
