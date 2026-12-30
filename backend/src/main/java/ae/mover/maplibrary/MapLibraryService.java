package ae.mover.maplibrary;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Hashing;
import ae.mover.common.Json;
import ae.mover.security.Actor;

/**
 * «إدارة الخرائط» (owner, 30 Dec 2026, as in «تنقل»; ADR-155). A system administrator uploads a map file or a whole folder in parts that
 * go on after a cut, the server checks and converts it by itself, and the administrator looks at it and publishes it. Every page's map
 * then offers it. Managing is for the system administrator only, checked here on every call; people see published maps only, and of those
 * only the ones shown to their unit. The maps are pictures to look at: no check of a site or an area reads them.
 */
@Service
public class MapLibraryService {

    private static final Logger log = LoggerFactory.getLogger(MapLibraryService.class);
    static final int MAX_FILES = 5_000;
    static final int PART = 8 * 1024 * 1024;
    private static final Duration STALE = Duration.ofDays(7);
    private static final Duration KEPT = Duration.ofSeconds(20);
    private static final Pattern FILE = Pattern.compile("[0-9a-f]{16}\\.(pmtiles|geojson)");
    private static final Pattern SRS = Pattern.compile("EPSG:\\d{4,6}");

    public record UploadFile(String path, long size) {
    }

    public record NewUpload(String name, List<UploadFile> files, String signature, UUID replaces) {
    }

    public record SettingsInput(String name, String role, Boolean labels, Boolean shownFirst, Double opacity, String colour, Integer sort, Double minZoom, Double maxZoom,
                                String attribution, List<UUID> audience) {
    }

    /** {@code corners}: latitude and longitude, from the top left clockwise. */
    public record PlaceInput(String srs, double[][] corners, Double margin) {
    }

    private record Shown(UUID id, Set<UUID> audience, Set<String> files, Map<String, Object> view) {
    }

    private record Known(Instant until, Set<UUID> units, boolean manager) {
    }

    private static final class Deleted extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Deleted() {
            super(null, null, false, false);
        }
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final AuditService audit;
    private final AccessService access;
    private final MapProjector projector;
    private final LandDataService land;
    private final TransactionTemplate tx;
    private final Path root;
    private final long maxUpload;
    /** One conversion at a time: it may use a whole processor and much of the disk. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "map-library");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();
    private final Map<UUID, Known> people = new ConcurrentHashMap<>();
    private volatile List<Shown> shown;
    private volatile Instant shownUntil = Instant.EPOCH;

    public MapLibraryService(JdbcClient jdbc, Json json, Clock clock, AuditService audit, AccessService access, MapProjector projector, LandDataService land, TransactionTemplate tx,
                             @Value("${mover.storage.root}") String storage, @Value("${tmrkz.map-library.max-upload-gb:20}") long maxGb) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.access = access;
        this.projector = projector;
        this.land = land;
        this.tx = tx;
        this.root = Path.of(storage).toAbsolutePath().normalize().resolve("map-library");
        this.maxUpload = maxGb << 30;
    }

    @jakarta.annotation.PreDestroy
    void close() {
        worker.shutdownNow();
    }

    /** A restart in the middle of a conversion (an update, a power cut): it begins again by itself, twice at most. */
    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        jdbc.sql("select id from map_library where state = 'WORKING' order by created_at").query(UUID.class).list().forEach(id -> worker.execute(() -> run(id)));
        worker.execute(this::sweep);
    }

    private static boolean manager(AccessContext ctx) {
        return ctx.canEverywhere(Permission.CONFIGURE);
    }

    private static void require(AccessContext ctx) {
        if (!manager(ctx)) {
            throw ApiException.forbidden("إدارة الخرائط لمدير النظام.");
        }
    }

    // ---- uploading ------------------------------------------------------------------------------------------------------

    private Path uploads(UUID id) {
        return root.resolve("uploads").resolve(id.toString());
    }

    private Path item(UUID id) {
        return root.resolve("items").resolve(id.toString());
    }

    private long free() {
        try {
            Files.createDirectories(root);
            return Files.getFileStore(root).getUsableSpace();
        } catch (IOException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "تعذر الوصول إلى مجلد الخرائط على الخادم.");
        }
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.1f غيغابايت", bytes / (double) (1L << 30));
    }

    private static String name(String s, String otherwise) {
        String n = s == null ? "" : s.replaceAll("[\\p{Cntrl}<>]", " ").replaceAll("\\s+", " ").strip();
        n = n.isEmpty() ? otherwise : n;
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    /** Begins an upload, or goes on with the one this person left open for the same files. */
    public Map<String, Object> begin(AccessContext ctx, NewUpload in) {
        require(ctx);
        if (in == null || in.files() == null || in.files().isEmpty()) {
            throw ApiException.validation("اختر ملف الخريطة.");
        }
        if (in.files().size() > MAX_FILES) {
            throw ApiException.validation("في المجلد أكثر من " + MAX_FILES + " ملف. اضغطه في ملف ZIP ثم ارفعه.");
        }
        long total = 0;
        List<Map<String, Object>> files = new ArrayList<>();
        for (UploadFile f : in.files()) {
            if (f == null || f.path() == null || f.path().isBlank() || f.size() < 0 || f.size() > maxUpload) {
                throw ApiException.validation("قائمة الملفات غير صحيحة، أو فيها ملف أكبر من " + gb(maxUpload) + ".");
            }
            String path = f.path().replace('\\', '/').replaceAll("\\p{Cntrl}", "");
            if (path.toLowerCase(Locale.ROOT).endsWith(LandFile.ENDING)) {
                if (in.files().size() > 1 || in.replaces() != null) {
                    throw ApiException.validation("ملف المباني والطرق يُرفع وحده، من «اختيار ملف».");
                }
            } else if (!MapConverter.useful(path)) {
                throw ApiException.validation("«" + RasterTiler.name(path) + "»: هذا النوع ليس خريطة. المدعوم: PMTiles وMBTiles وGeoTIFF وGeoJSON وKML وKMZ وGPX وShapefile وGeoPackage وZIP وTAR، والصور مع ملف إحداثياتها.");
            }
            total += f.size();
            files.add(Map.of("path", path.length() > 400 ? path.substring(path.length() - 400) : path, "size", f.size()));
        }
        if (total == 0) {
            throw ApiException.validation("الملف فارغ.");
        }
        if (total > maxUpload) {
            throw ApiException.validation("حجم الملفات " + gb(total) + "، والأقصى " + gb(maxUpload) + ".");
        }
        long needed = total * 5 / 2 + (1L << 30);
        if (free() < needed) {
            throw ApiException.validation("المساحة الفارغة على الخادم " + gb(free()) + "، والرفع والتحويل يحتاجان " + gb(needed) + ".");
        }
        String signature = Hashing.sha256(json.canonical(files) + "|" + (in.signature() == null ? "" : in.signature()) + "|" + in.replaces());
        if (in.replaces() != null) {
            row(in.replaces());
        }
        sweep();
        UUID fresh = UUID.randomUUID();
        jdbc.sql("""
                insert into map_upload(id, name, files, total_bytes, signature, replaces, created_by, created_at, updated_at)
                values (:id, :n, cast(:f as jsonb), :t, :s, :r, :by, :now, :now) on conflict (created_by, signature) do nothing""")
                .param("id", fresh).param("n", name(in.name(), "خريطة")).param("f", json.write(files)).param("t", total).param("s", signature)
                .param("r", in.replaces()).param("by", ctx.personId()).param("now", Db.ts(clock.instant())).update();
        UUID id = jdbc.sql("select id from map_upload where created_by = :by and signature = :s").param("by", ctx.personId()).param("s", signature).query(UUID.class).single();
        return upload(ctx, id);
    }

    private Map<String, Object> open(AccessContext ctx, UUID id) {
        return jdbc.sql("select id, name, files::text as files, total_bytes, replaces, updated_at from map_upload where id = :id and created_by = :me")
                .param("id", id).param("me", ctx.personId()).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    /** What has arrived of each file: the length on the disk is the truth. */
    private Map<String, Object> upload(AccessContext ctx, UUID id) {
        Map<String, Object> u = open(ctx, id);
        List<Long> received = new ArrayList<>();
        long done = 0;
        int n = 0;
        for (JsonNode f : json.tree((String) u.get("files"))) {
            long size = Math.min(f.path("size").asLong(), length(uploads(id).resolve(String.valueOf(n++))));
            received.add(size);
            done += size;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", u.get("name"));
        m.put("files", received.size());
        m.put("totalBytes", u.get("total_bytes"));
        m.put("doneBytes", done);
        m.put("received", received);
        m.put("partBytes", PART);
        m.put("replaces", u.get("replaces"));
        m.put("updatedAt", Db.toInstant(u.get("updated_at")).toString());
        return m;
    }

    private static long length(Path f) {
        try {
            return Files.size(f);
        } catch (IOException e) {
            return 0;
        }
    }

    /** Adds the next bytes of one file. A part sent twice, or out of turn, changes nothing: the answer says where to go on. */
    public Map<String, Object> part(AccessContext ctx, UUID id, int index, long offset, InputStream body) throws IOException {
        require(ctx);
        JsonNode files = json.tree((String) open(ctx, id).get("files"));
        if (index < 0 || index >= files.size()) {
            throw ApiException.notFound();
        }
        long size = files.get(index).path("size").asLong();
        Path dir = uploads(id);
        Path f = dir.resolve(String.valueOf(index));
        // read first, so that a slow sender holds no lock; a part is never more than PART bytes
        byte[] bytes = body.readNBytes(PART + 1);
        if (bytes.length > PART) {
            throw ApiException.validation("الجزء أكبر من المسموح.");
        }
        synchronized (locks.computeIfAbsent(id, k -> new Object())) {
            Files.createDirectories(dir);
            long at = length(f);
            if (offset == at && at + bytes.length <= size) {
                try (OutputStream o = Files.newOutputStream(f, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    o.write(bytes);
                }
                at += bytes.length;
                jdbc.sql("update map_upload set updated_at = :now where id = :id").param("now", Db.ts(clock.instant())).param("id", id).update();
            }
            return Map.of("received", at);
        }
    }

    public void cancel(AccessContext ctx, UUID id) {
        require(ctx);
        open(ctx, id);
        jdbc.sql("delete from map_upload where id = :id").param("id", id).update();
        locks.remove(id);
        delete(uploads(id));
    }

    /** All has arrived: the map is made and its conversion begins by itself. */
    public Map<String, Object> finish(AccessContext ctx, UUID id) {
        require(ctx);
        UUID made = UUID.randomUUID();
        synchronized (locks.computeIfAbsent(id, k -> new Object())) {
            Map<String, Object> u = open(ctx, id);
            JsonNode files = json.tree((String) u.get("files"));
            for (int i = 0; i < files.size(); i++) {
                if (length(uploads(id).resolve(String.valueOf(i))) != files.get(i).path("size").asLong()) {
                    throw ApiException.validation("لم يكتمل رفع «" + RasterTiler.name(files.get(i).path("path").asText()) + "». أكمل الرفع.");
                }
            }
            // buildings and roads are not a map to look at: they are loaded into the database (ADR-157)
            if (files.get(0).path("path").asText().toLowerCase(Locale.ROOT).endsWith(LandFile.ENDING)) {
                land.take(ctx, uploads(id).resolve("0"), files.get(0).path("size").asLong());
                cancel(ctx, id);
                return Map.of("id", id);
            }
            try {
                for (int i = 0; i < files.size(); i++) {
                    Path f = uploads(id).resolve(String.valueOf(i));
                    if (!Files.exists(f)) {
                        Files.createDirectories(uploads(id));
                        Files.createFile(f);
                    }
                }
                Files.createDirectories(item(made));
                Files.move(uploads(id), item(made).resolve("source"), StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                log.error("map library: {}", e.getMessage());
                throw new ApiException(ErrorCode.INTERNAL_ERROR, "تعذر حفظ الملفات على الخادم.");
            }
            UUID replaces = (UUID) u.get("replaces");
            tx.executeWithoutResult(s -> {
                Map<String, Object> old = replaces == null ? null
                        : jdbc.sql("select * from map_library where id = :id").param("id", replaces).query().listOfRows().stream().findFirst().orElse(null);
                jdbc.sql("""
                        insert into map_library(id, family_id, version, name, state, sources, replaces, created_by, created_at, updated_at, progress, percent)
                        values (:id, :fam, :v, :n, 'WORKING', cast(:src as jsonb), :r, :by, :now, :now, 'بانتظار الدور', 0)""")
                        .param("id", made).param("fam", old == null ? made : old.get("family_id"))
                        .param("v", old == null ? 1 : jdbc.sql("select max(version) + 1 from map_library where family_id = :f").param("f", old.get("family_id")).query(Integer.class).single())
                        .param("n", old == null ? u.get("name") : old.get("name")).param("src", u.get("files")).param("r", old == null ? null : replaces)
                        .param("by", ctx.personId()).param("now", Db.ts(clock.instant())).update();
                jdbc.sql("delete from map_upload where id = :id").param("id", id).update();
                audit.recordAs(ctx.actor(), "MAP_LIBRARY_UPLOADED", "MAP_LIBRARY", String.valueOf(old == null ? made : old.get("family_id")),
                        String.valueOf(old == null ? u.get("name") : old.get("name")), Map.of("files", files.size(), "bytes", u.get("total_bytes")), null);
            });
        }
        locks.remove(id);
        worker.execute(() -> run(made));
        return Map.of("id", made);
    }

    /** Uploads nobody went on with for a week are removed, and folders no row knows. */
    private void sweep() {
        try {
            jdbc.sql("delete from map_upload where updated_at < :t").param("t", Db.ts(clock.instant().minus(STALE))).update();
            sweep(root.resolve("uploads"), "select id::text from map_upload");
            sweep(root.resolve("items"), "select id::text from map_library");
        } catch (IOException | RuntimeException e) {
            log.warn("map library: cleaning up failed: {}", e.getMessage());
        }
    }

    private void sweep(Path dir, String sql) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> list = Files.list(dir)) {
            for (Path p : list.toList()) {
                boolean old = Files.getLastModifiedTime(p).toInstant().isBefore(Instant.now().minus(Duration.ofDays(1)));
                if (old && jdbc.sql(sql + " where id::text = :id").param("id", p.getFileName().toString()).query(String.class).optional().isEmpty()) {
                    delete(p);
                }
            }
        }
    }

    private static void delete(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> all = Files.walk(dir)) {
            for (Path p : all.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            log.warn("map library: {} not removed: {}", dir, e.getMessage());
        }
    }

    // ---- converting -----------------------------------------------------------------------------------------------------

    private void run(UUID id) {
        Map<String, Object> r = jdbc.sql("""
                update map_library set attempts = attempts + 1, progress = 'فحص الملفات', percent = 1 where id = :id and state = 'WORKING'
                returning attempts, name, sources::text as sources, options::text as options, replaces, family_id, created_by""")
                .param("id", id).query().listOfRows().stream().findFirst().orElse(null);
        if (r == null) {
            return;
        }
        if ((Integer) r.get("attempts") > 2) {
            fail(id, null, "توقف التحويل مرتين قبل أن يكتمل. ارفع ملفاً أصغر، أو حوّله إلى PMTiles ثم ارفعه.");
            return;
        }
        Path dir = item(id);
        Path work = dir.resolve("work");
        try {
            delete(work);
            Files.createDirectories(work);
            JsonNode files = json.tree((String) r.get("sources"));
            List<MapConverter.Source> sources = new ArrayList<>();
            long total = 0;
            for (int i = 0; i < files.size(); i++) {
                sources.add(new MapConverter.Source(files.get(i).path("path").asText(), dir.resolve("source").resolve(String.valueOf(i))));
                total += files.get(i).path("size").asLong();
            }
            Path out = work.resolve("out");
            Files.createDirectories(out);
            long[] said = {0};
            String[] last = {""};
            MapConverter c = new MapConverter(projector, work, out, options((String) r.get("options")), Math.min(maxUpload * 2, Math.max(2L << 30, total * 30)), (text, percent) -> {
                long now = System.nanoTime();
                if (now - said[0] < 700_000_000L && !text.equals(last[0] + "!")) {
                    return;
                }
                said[0] = now;
                last[0] = text;
                if (Thread.currentThread().isInterrupted() || jdbc.sql("update map_library set progress = :t, percent = :p where id = :id and state = 'WORKING'")
                        .param("t", text).param("p", percent).param("id", id).update() == 0) {
                    throw new Deleted();
                }
            });
            List<MapConverter.Product> made = c.convert((String) r.get("name"), sources);
            if (made.size() > 1 && r.get("replaces") != null) {
                throw new MapFileException("في الملفات " + made.size() + " خرائط. الإصدار الجديد خريطة واحدة: ارفعها وحدها.");
            }
            save(id, r, made, out);
        } catch (Deleted e) {
            // the row went with the person's own press, or the server is stopping: it begins again when the server is back
        } catch (MapFileException e) {
            fail(id, e.needs, e.getMessage());
        } catch (Exception | OutOfMemoryError | StackOverflowError e) {
            if (!Thread.currentThread().isInterrupted()) {
                log.error("map library: conversion of {} failed", id, e);
                boolean full = String.valueOf(e.getMessage()).contains("No space left");
                fail(id, null, full ? "امتلأت مساحة القرص في الخادم أثناء التحويل." : e instanceof OutOfMemoryError ? "الصورة أكبر من ذاكرة الخادم. قسّمها لوحات أصغر."
                        : "تعذر تحويل الملف. تأكد أنه يفتح في برنامجه الأصلي ثم أعد المحاولة.");
            }
        } finally {
            delete(work);
        }
    }

    private MapConverter.Options options(String s) {
        JsonNode o = json.tree(s);
        double[][] corners = null;
        if (o.path("corners").size() == 4) {
            corners = new double[4][];
            for (int i = 0; i < 4; i++) {
                corners[i] = new double[] {o.path("corners").get(i).path(0).asDouble(), o.path("corners").get(i).path(1).asDouble()};
            }
        }
        return new MapConverter.Options(o.path("srs").isTextual() ? o.path("srs").asText() : null, corners, Math.max(0, Math.min(0.25, o.path("margin").asDouble(0))));
    }

    private void fail(UUID id, String needs, String problem) {
        jdbc.sql("update map_library set state = :s, needs = :n, problem = :p, progress = null, percent = null, updated_at = :now where id = :id and state = 'WORKING'")
                .param("s", needs == null ? "FAILED" : "NEEDS_PLACE").param("n", needs).param("p", problem).param("now", Db.ts(clock.instant())).param("id", id).update();
    }

    private void save(UUID id, Map<String, Object> r, List<MapConverter.Product> made, Path out) throws IOException {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < made.size(); i++) {
            UUID to = i == 0 ? id : UUID.randomUUID();
            ids.add(to);
            Files.createDirectories(item(to));
            for (MapConverter.Part p : made.get(i).parts()) {
                Files.move(out.resolve(p.file()), item(to).resolve(p.file()), StandardCopyOption.ATOMIC_MOVE);
            }
        }
        boolean several = made.size() > 1;
        Set<String> before = new HashSet<>();
        Boolean there = tx.execute(s -> {
            Map<String, Object> now = jdbc.sql("select parts::text as parts from map_library where id = :id and state = 'WORKING' for update").param("id", id).query().listOfRows()
                    .stream().findFirst().orElse(null);
            if (now == null) {
                return false;
            }
            json.tree((String) now.get("parts")).forEach(p -> before.add(p.path("file").asText()));
            Map<String, Object> old = r.get("replaces") == null ? null
                    : jdbc.sql("select * from map_library where id = :id").param("id", r.get("replaces")).query().listOfRows().stream().findFirst().orElse(null);
            for (int i = 0; i < made.size(); i++) {
                MapConverter.Product p = made.get(i);
                if (i > 0) {
                    jdbc.sql("""
                            insert into map_library(id, family_id, name, state, created_by, created_at) values (:id, :id, :n, 'WORKING', :by, :now)""")
                            .param("id", ids.get(i)).param("n", p.name()).param("by", r.get("created_by")).param("now", Db.ts(clock.instant())).update();
                }
                // a new version keeps what the administrator had set for the map; the first conversion takes what the file says
                jdbc.sql("""
                        update map_library set state = 'READY', problem = null, needs = null, progress = null, percent = null, attempts = 0, kind = :k,
                               name = case when :several then :n else name end, role = :role, parts = cast(:parts as jsonb), bounds = cast(:b as jsonb),
                               bytes = :bytes, attribution = coalesce(attribution, :a), report = cast(:rep as jsonb), has_sources = :src, updated_at = :now where id = :id""")
                        .param("k", p.kind()).param("several", several).param("n", p.name()).param("role", old != null && !p.kind().equals("FEATURES") ? old.get("role") : p.role())
                        .param("parts", json.write(p.parts())).param("b", json.write(p.bounds())).param("bytes", p.parts().stream().mapToLong(MapConverter.Part::bytes).sum())
                        .param("a", p.attribution()).param("rep", json.write(p.report())).param("src", !several).param("now", Db.ts(clock.instant())).param("id", ids.get(i)).update();
                if (old != null) {
                    jdbc.sql("""
                            update map_library n set labels = o.labels, shown_first = o.shown_first, opacity = o.opacity, colour = o.colour, sort = o.sort, min_zoom = o.min_zoom,
                                   max_zoom = o.max_zoom, attribution = coalesce(n.attribution, o.attribution), audience = o.audience
                              from map_library o where n.id = :id and o.id = :old""").param("id", id).param("old", old.get("id")).update();
                }
            }
            return true;
        });
        if (!Boolean.TRUE.equals(there)) {
            ids.forEach(i -> delete(item(i)));
            return;
        }
        for (String f : before) {
            Files.deleteIfExists(item(id).resolve(f));
        }
        if (several) {
            delete(item(id).resolve("source"));
        }
    }

    // ---- managing -------------------------------------------------------------------------------------------------------

    private static final String COLUMNS = """
            select m.id, m.family_id, m.version, m.name, m.state, m.kind, m.role, m.is_default, m.shown_first, m.labels, m.opacity, m.colour, m.sort, m.min_zoom, m.max_zoom,
                   m.attribution, m.audience::text as audience, m.parts::text as parts, m.bounds::text as bounds, m.bytes, m.has_sources, m.options::text as options,
                   m.report::text as report, m.problem, m.needs, m.progress, m.percent, m.replaces, m.created_at, m.updated_at, m.published_at, m.sources::text as sources,
                   (select p.name from person_ranked p where p.id = m.created_by) as created_by
              from map_library m""";

    /** What a map page needs to draw a map. */
    private Map<String, Object> view(ResultSet rs) throws SQLException {
        String id = rs.getString("id");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", rs.getString("name"));
        m.put("kind", rs.getString("kind"));
        m.put("role", rs.getString("role"));
        m.put("isDefault", rs.getBoolean("is_default"));
        m.put("shownFirst", rs.getBoolean("shown_first"));
        m.put("labels", rs.getBoolean("labels"));
        m.put("opacity", rs.getDouble("opacity"));
        m.put("colour", rs.getString("colour"));
        m.put("minZoom", rs.getObject("min_zoom"));
        m.put("maxZoom", rs.getObject("max_zoom"));
        m.put("attribution", rs.getString("attribution"));
        m.put("bounds", rs.getString("bounds") == null ? null : json.tree(rs.getString("bounds")));
        List<Map<String, Object>> parts = new ArrayList<>();
        for (JsonNode p : json.tree(rs.getString("parts"))) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("url", "/api/v1/map/library/" + id + "/files/" + p.path("file").asText());
            x.put("type", p.path("type").asText());
            x.put("showFrom", p.path("showFrom").asDouble());
            x.put("scale", p.path("scale").isNumber() ? p.path("scale").asInt() : null);
            x.put("layers", p.path("layers"));
            x.put("streets", p.path("streets").asBoolean());
            parts.add(x);
        }
        m.put("parts", parts);
        return m;
    }

    private Map<String, Object> full(ResultSet rs) throws SQLException {
        Map<String, Object> m = view(rs);
        m.put("familyId", rs.getString("family_id"));
        m.put("version", rs.getInt("version"));
        m.put("state", rs.getString("state"));
        m.put("sort", rs.getInt("sort"));
        m.put("bytes", rs.getLong("bytes"));
        m.put("hasSources", rs.getBoolean("has_sources"));
        m.put("options", json.tree(rs.getString("options")));
        m.put("report", json.tree(rs.getString("report")));
        m.put("problem", rs.getString("problem"));
        m.put("needs", rs.getString("needs"));
        m.put("progress", rs.getString("progress"));
        m.put("percent", rs.getObject("percent"));
        m.put("replaces", rs.getString("replaces"));
        m.put("createdBy", rs.getString("created_by"));
        m.put("createdAt", Db.iso(rs, "created_at"));
        m.put("updatedAt", Db.iso(rs, "updated_at"));
        m.put("publishedAt", Db.iso(rs, "published_at"));
        List<UUID> units = new ArrayList<>();
        json.tree(rs.getString("audience")).forEach(o -> units.add(UUID.fromString(o.asText())));
        m.put("audience", units);
        List<String> files = new ArrayList<>();
        for (JsonNode f : json.tree(rs.getString("sources"))) {
            if (files.size() < 3) {
                files.add(RasterTiler.name(f.path("path").asText()));
            }
        }
        m.put("files", files);
        m.put("fileCount", json.tree(rs.getString("sources")).size());
        boolean there = true;
        for (JsonNode p : json.tree(rs.getString("parts"))) {
            there &= Files.exists(item(UUID.fromString(rs.getString("id"))).resolve(p.path("file").asText()));
        }
        m.put("missing", !there);
        return m;
    }

    public Map<String, Object> list(AccessContext ctx) {
        require(ctx);
        List<Map<String, Object>> items = jdbc.sql(COLUMNS + " order by m.sort, m.created_at desc").query((rs, n) -> full(rs)).list();
        Set<UUID> units = new HashSet<>();
        items.forEach(i -> ((List<?>) i.get("audience")).forEach(u -> units.add((UUID) u)));
        Map<UUID, String> names = new LinkedHashMap<>();
        if (!units.isEmpty()) {
            jdbc.sql("select id, name from organization where id = any(string_to_array(:ids, ',')::uuid[])").param("ids", Db.ids(units))
                    .query(rs -> {
                        names.put(rs.getObject("id", UUID.class), rs.getString("name"));
                    });
        }
        items.forEach(i -> i.put("audience", ((List<?>) i.get("audience")).stream().filter(names::containsKey).map(u -> Map.of("id", u, "name", names.get(u))).toList()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", items);
        m.put("uploads", jdbc.sql("select id from map_upload where created_by = :me order by updated_at desc").param("me", ctx.personId()).query(UUID.class).list().stream()
                .map(u -> upload(ctx, u)).toList());
        m.put("land", land.all());
        m.put("freeBytes", free());
        m.put("maxUploadBytes", maxUpload);
        return m;
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql("select * from map_library where id = :id for update").param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
    }

    private Map<String, Object> one(UUID id) {
        shown = null;
        return jdbc.sql(COLUMNS + " where m.id = :id").param("id", id).query((rs, n) -> full(rs)).single();
    }

    private void said(AccessContext ctx, String action, Map<String, Object> row, Map<String, ?> detail) {
        audit.recordAs(ctx.actor(), action, "MAP_LIBRARY", String.valueOf(row.get("family_id")), (String) row.get("name"), detail, null);
    }

    private interface Change {
        void apply(Map<String, Object> row);
    }

    private Map<String, Object> change(AccessContext ctx, UUID id, Set<String> from, Change c) {
        require(ctx);
        tx.executeWithoutResult(s -> {
            Map<String, Object> r = row(id);
            if (!from.contains((String) r.get("state"))) {
                throw ApiException.validation("تغيّرت حالة الخريطة. حدّث الصفحة.");
            }
            c.apply(r);
        });
        return one(id);
    }

    private void state(UUID id, String state) {
        jdbc.sql("update map_library set state = :s, is_default = is_default and :s = 'PUBLISHED', published_at = case when :s = 'PUBLISHED' then :now else published_at end, updated_at = :now where id = :id")
                .param("s", state).param("now", Db.ts(clock.instant())).param("id", id).update();
    }

    /** Shows the map to people. Another version of it steps back to the archive, and hands on being the default. */
    public Map<String, Object> publish(AccessContext ctx, UUID id) {
        Map<String, Object> m = change(ctx, id, Set.of("READY", "HIDDEN", "ARCHIVED"), r -> {
            json.tree(String.valueOf(r.get("parts"))).forEach(p -> {
                if (!Files.exists(item(id).resolve(p.path("file").asText()))) {
                    throw ApiException.validation("ملف الخريطة غير موجود على الخادم. ارفعه من جديد.");
                }
            });
            boolean first = false;
            for (Map<String, Object> o : jdbc.sql("select id, is_default from map_library where family_id = :f and id <> :id and state in ('PUBLISHED', 'HIDDEN') for update")
                    .param("f", r.get("family_id")).param("id", id).query().listOfRows()) {
                first |= (Boolean) o.get("is_default");
                state((UUID) o.get("id"), "ARCHIVED");
            }
            state(id, "PUBLISHED");
            if (first && "BASE".equals(r.get("role"))) {
                jdbc.sql("update map_library set is_default = true where id = :id").param("id", id).update();
            }
            jdbc.sql("update map_library set has_sources = false where id = :id").param("id", id).update();
            said(ctx, "MAP_LIBRARY_PUBLISHED", r, Map.of("version", r.get("version")));
        });
        delete(item(id).resolve("source"));
        return m;
    }

    public Map<String, Object> hide(AccessContext ctx, UUID id) {
        return change(ctx, id, Set.of("PUBLISHED"), r -> {
            state(id, "HIDDEN");
            said(ctx, "MAP_LIBRARY_HIDDEN", r, Map.of("version", r.get("version")));
        });
    }

    public Map<String, Object> archive(AccessContext ctx, UUID id) {
        return change(ctx, id, Set.of("PUBLISHED", "HIDDEN", "READY"), r -> {
            state(id, "ARCHIVED");
            said(ctx, "MAP_LIBRARY_ARCHIVED", r, Map.of("version", r.get("version")));
        });
    }

    public Map<String, Object> setDefault(AccessContext ctx, UUID id, boolean on) {
        return change(ctx, id, Set.of("PUBLISHED"), r -> {
            if (!"BASE".equals(r.get("role"))) {
                throw ApiException.validation("الافتراضية تكون خلفية، لا طبقة فوق الخلفية.");
            }
            jdbc.sql("update map_library set is_default = false where is_default").update();
            jdbc.sql("update map_library set is_default = :on, updated_at = :now where id = :id").param("on", on).param("now", Db.ts(clock.instant())).param("id", id).update();
            said(ctx, "MAP_LIBRARY_DEFAULT", r, Map.of("default", on));
        });
    }

    public Map<String, Object> settings(AccessContext ctx, UUID id, SettingsInput in) {
        if (in == null) {
            throw ApiException.validation("لا يوجد تغيير.");
        }
        return change(ctx, id, Set.of("READY", "PUBLISHED", "HIDDEN", "ARCHIVED"), r -> {
            String role = in.role() == null ? (String) r.get("role") : in.role();
            if (!Set.of("BASE", "OVERLAY").contains(role) || "FEATURES".equals(r.get("kind")) && role.equals("BASE")) {
                throw ApiException.validation("النقاط والخطوط والمساحات تُعرض فوق الخلفية فقط.");
            }
            if (in.opacity() != null && !(in.opacity() >= 0.1 && in.opacity() <= 1)) {
                throw ApiException.validation("الشفافية بين 10% و100%.");
            }
            if (in.colour() != null && !in.colour().matches("#[0-9a-f]{6}")) {
                throw ApiException.validation("اللون غير صحيح.");
            }
            for (Double z : new Double[] {in.minZoom(), in.maxZoom()}) {
                if (z != null && !(z >= 0 && z <= 24)) {
                    throw ApiException.validation("درجة التكبير بين 0 و24.");
                }
            }
            if (in.minZoom() != null && in.maxZoom() != null && in.minZoom() >= in.maxZoom()) {
                throw ApiException.validation("درجة التكبير الأولى أصغر من الأخيرة.");
            }
            List<UUID> audience = in.audience() == null ? List.of() : in.audience().stream().distinct().limit(200).toList();
            if (!audience.isEmpty() && jdbc.sql("select count(*) from organization where id = any(string_to_array(:ids, ',')::uuid[])").param("ids", Db.ids(audience))
                    .query(Integer.class).single() != audience.size()) {
                throw ApiException.validation("إحدى الوحدات المختارة غير موجودة.");
            }
            String credit = in.attribution() == null ? "" : in.attribution().replaceAll("[<>\\p{Cntrl}]", " ").strip();
            jdbc.sql("""
                    update map_library set name = :n, role = :role, is_default = is_default and :role = 'BASE', labels = coalesce(:l, labels), shown_first = coalesce(:sf, shown_first),
                           opacity = coalesce(:o, opacity), colour = coalesce(:c, colour), sort = coalesce(:s, sort), min_zoom = :z1, max_zoom = :z2, attribution = :a,
                           audience = cast(:aud as jsonb), updated_at = :now where id = :id""")
                    .param("n", name(in.name(), (String) r.get("name"))).param("role", role).param("l", in.labels()).param("sf", in.shownFirst()).param("o", in.opacity())
                    .param("c", in.colour()).param("s", in.sort()).param("z1", in.minZoom()).param("z2", in.maxZoom())
                    .param("a", credit.isEmpty() ? null : credit.substring(0, Math.min(300, credit.length()))).param("aud", json.write(audience))
                    .param("now", Db.ts(clock.instant())).param("id", id).update();
            said(ctx, "MAP_LIBRARY_SETTINGS", r, Map.of("name", name(in.name(), (String) r.get("name")), "role", role, "units", audience.size()));
        });
    }

    /** What the file does not say about itself, or a new conversion with another margin; it is converted again from the uploaded files. */
    public Map<String, Object> convertAgain(AccessContext ctx, UUID id, PlaceInput in) {
        Map<String, Object> m = change(ctx, id, Set.of("NEEDS_PLACE", "FAILED", "READY"), r -> {
            if (!(Boolean) r.get("has_sources") || !Files.isDirectory(item(id).resolve("source"))) {
                throw ApiException.validation("الملفات الأصلية لم تعد على الخادم. ارفعها من جديد.");
            }
            Map<String, Object> o = json.map(String.valueOf(r.get("options")));
            if (in != null && in.srs() != null) {
                if (!SRS.matcher(in.srs()).matches() || jdbc.sql("select count(*) from spatial_ref_sys where srid = :s").param("s", Integer.parseInt(in.srs().substring(5)))
                        .query(Integer.class).single() == 0) {
                    throw ApiException.validation("رقم نظام الإحداثيات غير معروف.");
                }
                o.put("srs", in.srs());
            }
            if (in != null && in.corners() != null) {
                boolean good = in.corners().length == 4;
                for (double[] c : in.corners()) {
                    good &= c != null && c.length == 2 && Math.abs(c[0]) <= 85 && Math.abs(c[1]) <= 180;
                }
                if (!good) {
                    throw ApiException.validation("اكتب إحداثيات الزوايا الأربع.");
                }
                o.put("corners", in.corners());
            }
            if (in != null && in.margin() != null) {
                if (!(in.margin() >= 0 && in.margin() <= 0.25)) {
                    throw ApiException.validation("الهامش بين 0 و25%.");
                }
                o.put("margin", in.margin());
            }
            jdbc.sql("""
                    update map_library set state = 'WORKING', attempts = 0, problem = null, needs = null, progress = 'بانتظار الدور', percent = 0, options = cast(:o as jsonb), updated_at = :now where id = :id""")
                    .param("o", json.write(o)).param("now", Db.ts(clock.instant())).param("id", id).update();
            said(ctx, "MAP_LIBRARY_CONVERTED_AGAIN", r, Map.of());
        });
        worker.execute(() -> run(id));
        return m;
    }

    /** «فحص الملف»: reads the stored files again, for a disk or a restored backup in doubt. */
    public Map<String, Object> check(AccessContext ctx, UUID id) {
        require(ctx);
        Map<String, Object> r = jdbc.sql("select parts::text as parts from map_library where id = :id").param("id", id).query().listOfRows().stream().findFirst()
                .orElseThrow(ApiException::notFound);
        String problem = null;
        try {
            for (JsonNode p : json.tree((String) r.get("parts"))) {
                Path f = item(id).resolve(p.path("file").asText());
                if (!Files.exists(f)) {
                    problem = "ملف الخريطة غير موجود على الخادم. ارفعه من جديد.";
                } else if (Files.size(f) != p.path("bytes").asLong()) {
                    problem = "تغيّر حجم ملف الخريطة على الخادم. ارفعه من جديد.";
                } else if (f.toString().endsWith(".pmtiles")) {
                    try (Pmtiles.Reader x = new Pmtiles.Reader(f)) {
                        x.check();
                    }
                }
            }
        } catch (MapFileException e) {
            problem = e.getMessage();
        } catch (IOException e) {
            problem = "تعذرت قراءة ملف الخريطة من القرص.";
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", problem == null);
        m.put("problem", problem);
        return m;
    }

    public void remove(AccessContext ctx, UUID id) {
        require(ctx);
        tx.executeWithoutResult(s -> {
            Map<String, Object> r = row(id);
            jdbc.sql("delete from map_library where id = :id").param("id", id).update();
            said(ctx, "MAP_LIBRARY_DELETED", r, Map.of("version", r.get("version"), "bytes", r.get("bytes")));
        });
        shown = null;
        delete(item(id));
    }

    public List<Map<String, Object>> history(AccessContext ctx, UUID id) {
        require(ctx);
        return jdbc.sql("""
                select e.occurred_at, e.actor_name, e.action, e.detail::text as detail from audit_event e
                 where e.entity_type = 'MAP_LIBRARY' and e.entity_id = (select family_id::text from map_library where id = :id) order by e.occurred_at desc limit 100""")
                .param("id", id).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("at", Db.iso(rs, "occurred_at"));
                    m.put("who", rs.getString("actor_name"));
                    m.put("what", AuditService.label(rs.getString("action")));
                    JsonNode d = json.tree(rs.getString("detail"));
                    m.put("version", d.path("version").isNumber() ? d.path("version").asInt() : null);
                    return m;
                }).list();
    }

    /** A small picture of the uploaded sheet while its corners are being typed. */
    public byte[] picture(AccessContext ctx, UUID id) throws IOException {
        require(ctx);
        JsonNode files = json.tree(jdbc.sql("select sources::text from map_library where id = :id and state = 'NEEDS_PLACE'").param("id", id).query(String.class).optional()
                .orElseThrow(ApiException::notFound));
        for (int i = 0; i < files.size(); i++) {
            String path = files.get(i).path("path").asText();
            if (Set.of("tif", "tiff", "png", "jpg", "jpeg").contains(MapConverter.ext(path))) {
                return RasterTiler.thumbnail(item(id).resolve("source").resolve(String.valueOf(i)), path, 900);
            }
        }
        throw ApiException.notFound();
    }

    // ---- the maps people see --------------------------------------------------------------------------------------------

    private List<Shown> shown() {
        List<Shown> s = shown;
        Instant now = Instant.now();
        if (s == null || now.isAfter(shownUntil)) {
            s = jdbc.sql(COLUMNS + " where m.state = 'PUBLISHED' order by m.sort, m.name").query((rs, n) -> {
                Set<UUID> units = new HashSet<>();
                json.tree(rs.getString("audience")).forEach(o -> units.add(UUID.fromString(o.asText())));
                Set<String> files = new HashSet<>();
                json.tree(rs.getString("parts")).forEach(p -> files.add(p.path("file").asText()));
                return new Shown(Db.uuid(rs, "id"), units, files, view(rs));
            }).list();
            shownUntil = now.plus(KEPT);
            shown = s;
        }
        return s;
    }

    /** The person's units and all above them, kept a few seconds: a map asks for hundreds of tiles. */
    private Known known(Actor actor) {
        Known k = people.get(actor.personId());
        Instant now = Instant.now();
        if (k == null || now.isAfter(k.until)) {
            if (people.size() > 5_000) {
                people.clear();
            }
            Set<UUID> units = new HashSet<>(jdbc.sql("""
                    with recursive mine(id) as (
                      select organization_id from affiliation where person_id = :p and valid_to is null
                      union select organization_id from membership where person_id = :p and (valid_to is null or valid_to > now())
                      union select organization_id from unit_member where person_id = :p and ended_at is null
                      union select organization_id from signed_in_unit where person_id = :p),
                    up(id, parent_id) as (
                      select o.id, o.parent_id from organization o where o.id in (select id from mine)
                      union select o.id, o.parent_id from organization o join up on o.id = up.parent_id)
                    select id from up""").param("p", actor.personId()).query(UUID.class).list());
            k = new Known(now.plus(KEPT), units, manager(access.context(actor)));
            people.put(actor.personId(), k);
        }
        return k;
    }

    private static boolean sees(Shown s, Known k) {
        return s.audience.isEmpty() || k.manager || s.audience.stream().anyMatch(k.units::contains);
    }

    public List<Map<String, Object>> published(Actor actor) {
        List<Shown> all = shown();
        if (all.isEmpty()) {
            return List.of();
        }
        Known k = known(actor);
        return all.stream().filter(s -> sees(s, k)).map(Shown::view).toList();
    }

    /** The file of a map: a published one for whoever sees it, any other for the administrator who previews it. */
    public Path file(Actor actor, UUID id, String name) {
        if (!FILE.matcher(name).matches()) {
            throw ApiException.notFound();
        }
        Known k = known(actor);
        boolean open = shown().stream().anyMatch(s -> s.id.equals(id) && s.files.contains(name) && sees(s, k));
        Path f = item(id).resolve(name);
        if (!open && !k.manager || !Files.isRegularFile(f)) {
            throw ApiException.notFound();
        }
        return f;
    }
}
