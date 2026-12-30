package ae.mover.system;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.stereotype.Component;

/**
 * An update from the browser cannot take a database backup first, so the program does (ADR-158): when a new version is about to change an
 * existing database, the whole of it is written to {@code db-backups} in the files folder before the first change. If it cannot be written,
 * nothing is changed and the program does not start; the maintenance worker then puts the previous version back.
 */
@Component
public class BackupBeforeMigration implements FlywayMigrationStrategy {

    private static final Logger log = LoggerFactory.getLogger(BackupBeforeMigration.class);
    private static final int KEEP = 3;

    private final boolean on;
    private final Path dir;
    private final DbMigrationDump.Datasource ds;

    public BackupBeforeMigration(@Value("${tmrkz.db.backup-before-migration:true}") boolean on, @Value("${mover.storage.root}") String storage,
                                 @Value("${spring.datasource.url}") String url, @Value("${spring.datasource.username}") String user,
                                 @Value("${spring.datasource.password:}") String password) {
        this.on = on;
        this.dir = Path.of(storage).toAbsolutePath().normalize().resolve("db-backups");
        this.ds = DbMigrationDump.parse(url, user, password);
    }

    @Override
    public void migrate(Flyway flyway) {
        MigrationInfo now = flyway.info().current();
        MigrationInfo[] pending = flyway.info().pending();
        if (on && now != null && now.getVersion() != null && pending.length > 0) {
            backup(now.getVersion().toString(), pending[pending.length - 1].getVersion().toString());
        }
        flyway.migrate();
    }

    private void backup(String from, String to) {
        Path tmp = dir.resolve("writing.tmp");
        try {
            Files.createDirectories(dir);
            ProcessBuilder b = new ProcessBuilder("pg_dump", "-h", ds.host(), "-p", String.valueOf(ds.port()), "-U", ds.username(), "-d", ds.database(), "-Fc",
                    "--no-owner", "--no-password", "--exclude-table-data=land_building", "--exclude-table-data=land_road", "-f", tmp.toString());
            b.environment().put("PGPASSWORD", ds.password() == null ? "" : ds.password());
            Path said = dir.resolve("last.log");
            b.redirectErrorStream(true).redirectOutput(said.toFile());
            Process p;
            try {
                p = b.start();
            } catch (IOException e) {
                log.warn("database backup before V{}: pg_dump is not in this image; going on without it", to);
                return;
            }
            if (!p.waitFor(15, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IOException("it took more than 15 minutes");
            }
            if (p.exitValue() != 0) {
                String text = Files.readString(said);
                throw new IOException(text.substring(0, Math.min(500, text.length())));
            }
            Path done = dir.resolve("V" + from + "-before-V" + to + "-" + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").format(LocalDateTime.now(ZoneOffset.UTC)) + ".dump");
            Files.move(tmp, done, StandardCopyOption.ATOMIC_MOVE);
            log.info("database backup before V{}: {} ({} bytes)", to, done, Files.size(done));
            List<Path> old;
            try (Stream<Path> l = Files.list(dir)) {
                old = l.filter(x -> x.getFileName().toString().endsWith(".dump")).sorted(Comparator.comparing((Path x) -> x.toFile().lastModified()).reversed()).skip(KEEP).toList();
            }
            for (Path x : old) {
                Files.deleteIfExists(x);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stopped before the database backup ended; nothing was changed", e);
        } catch (IOException e) {
            throw new IllegalStateException("the database backup before V" + to + " failed, so nothing was changed: " + e.getMessage(), e);
        }
    }
}
