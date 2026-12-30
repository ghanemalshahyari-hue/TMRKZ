package ae.mover.maplibrary;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Array;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import ae.mover.access.AccessContext;
import ae.mover.access.Permission;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.ErrorCode;
import ae.mover.common.Json;

/**
 * «المباني والطرق» (owner, 30 Dec 2026; ADR-157): which buildings and roads the open map data records inside an area someone marks. The
 * data comes in one file from «إدارة الخرائط» and stays on the server. It is information: nothing is refused or approved by it, and
 * nothing found is said as «nothing recorded», never as «there is no building».
 */
@Service
public class LandDataService {

    private static final Logger log = LoggerFactory.getLogger(LandDataService.class);
    private static final int BATCH = 5000;
    private static final Pattern SHIPPED = Pattern.compile("(.+\\.landdata)(?:\\.part-(\\d)-of-(\\d))?");
    static final double MAX_AREA_M2 = 3_000e6;
    private static final int MAX_POINTS = 20_000;
    /** Above this many the shapes are left out of the answer: the numbers stay exact. */
    static final int MAX_SHAPES = 15_000;

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final Json json;
    private final Clock clock;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Path root;
    private final String shipped;
    private static final long RETRY_MS = 15_000;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "land-data");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    public LandDataService(JdbcClient jdbc, JdbcTemplate template, Json json, Clock clock, AuditService audit, TransactionTemplate tx,
                           @Value("${mover.storage.root}") String storage, @Value("${tmrkz.land.shipped-dir:${mover.map.root}/land}") String shipped) {
        this.jdbc = jdbc;
        this.template = template;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.tx = tx;
        this.root = Path.of(storage).toAbsolutePath().normalize().resolve("map-library").resolve("land");
        this.shipped = shipped;
    }

    @jakarta.annotation.PreDestroy
    void close() {
        worker.shutdownNow();
    }

    private Path file(int no) {
        return root.resolve(no + LandFile.ENDING);
    }

    /** Goes on with a loading that a restart cut, and loads again from the kept file when a restored backup came without the rows. */
    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        jdbc.sql("""
                update land_dataset d set state = 'WORKING', attempts = 0, percent = 0
                 where state = 'READY' and not exists (select 1 from land_building b where b.dataset = d.no)
                   and not exists (select 1 from land_road r where r.dataset = d.no)""").update();
        jdbc.sql("select no from land_dataset where state = 'WORKING' order by no").query(Integer.class).list().forEach(no -> worker.execute(() -> load(no)));
        if (!shipped.isBlank()) {
            worker.execute(() -> takeShipped(Path.of(shipped)));
        }
    }

    /** The newest file that came with the program is loaded once, by itself: not again after a person deletes it, and not over the same or newer data. */
    void takeShipped(Path dir) {
        try {
            if (!Files.isDirectory(dir)) {
                return;
            }
            // a large file comes in parts (name.landdata.part-1-of-2): the browser update takes files up to 24 MB
            TreeMap<String, TreeMap<Integer, Path>> found = new TreeMap<>();
            Map<String, Integer> of = new java.util.HashMap<>();
            try (Stream<Path> list = Files.list(dir)) {
                list.filter(Files::isRegularFile).forEach(p -> {
                    Matcher m = SHIPPED.matcher(p.getFileName().toString());
                    if (m.matches()) {
                        found.computeIfAbsent(m.group(1), k -> new TreeMap<>()).put(m.group(2) == null ? 1 : Integer.parseInt(m.group(2)), p);
                        of.put(m.group(1), m.group(3) == null ? 1 : Integer.parseInt(m.group(3)));
                    }
                });
            }
            String name = found.descendingKeySet().stream().filter(k -> found.get(k).size() == of.get(k)).findFirst().orElse(null);
            if (name == null || jdbc.sql("select count(*) from land_shipped where name = :n").param("n", name).query(Integer.class).single() > 0) {
                return;
            }
            Files.createDirectories(root);
            Path copy = root.resolve("shipped.tmp");
            try (var out = Files.newOutputStream(copy)) {
                for (Path p : found.get(name).values()) {
                    Files.copy(p, out);
                }
            }
            String release;
            try (LandFile f = new LandFile(copy)) {
                release = text(json.tree(f.line()), "release");
            }
            Map<String, Object> now = current();
            if (now != null && release.compareTo((String) now.get("release")) <= 0) {
                jdbc.sql("insert into land_shipped(name, taken_at) values (:n, :t) on conflict do nothing").param("n", name).param("t", Db.ts(clock.instant())).update();
                Files.deleteIfExists(copy);
                return;
            }
            long bytes = Files.size(copy);
            Integer no = tx.execute(s -> {
                if (jdbc.sql("insert into land_shipped(name, taken_at) values (:n, :t) on conflict do nothing").param("n", name).param("t", Db.ts(clock.instant())).update() == 0) {
                    return null;
                }
                int added = jdbc.sql("insert into land_dataset(state, bytes, created_at) values ('WORKING', :b, :now) returning no")
                        .param("b", bytes).param("now", Db.ts(clock.instant())).query(Integer.class).single();
                try {
                    Files.move(copy, file(added), StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                audit.system("LAND_DATA_UPLOADED", "LAND_DATA", String.valueOf(added), "المباني والطرق", Map.of("bytes", bytes, "file", name));
                return added;
            });
            if (no != null) {
                load(no);
            }
        } catch (Exception e) {
            // the program works without it, and tries again at its next start
            log.error("shipped land data: {}", e.toString());
        }
    }

    // ---- loading --------------------------------------------------------------------------------------------------------

    /** Takes an uploaded file over; the loading begins by itself. */
    void take(AccessContext ctx, Path uploaded, long bytes) {
        int no = jdbc.sql("insert into land_dataset(state, bytes, created_by, created_at) values ('WORKING', :b, :by, :now) returning no")
                .param("b", bytes).param("by", ctx.personId()).param("now", Db.ts(clock.instant())).query(Integer.class).single();
        try {
            Files.createDirectories(root);
            Files.move(uploaded, file(no), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            jdbc.sql("delete from land_dataset where no = :n").param("n", no).update();
            log.error("land data: {}", e.getMessage());
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "تعذر حفظ الملف على الخادم.");
        }
        audit.recordAs(ctx.actor(), "LAND_DATA_UPLOADED", "LAND_DATA", String.valueOf(no), "المباني والطرق", Map.of("bytes", bytes), null);
        worker.execute(() -> load(no));
    }

    /** Loads it; when the database went away in the middle, waits for it and begins again (three times in all). */
    private void load(int no) {
        for (int i = 0; i < 20; i++) {
            try {
                attempt(no);
                return;
            } catch (RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                log.warn("land data {}: the database did not answer; trying again shortly: {}", no, e.toString());
            }
            try {
                Thread.sleep(RETRY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** The database stopped, restarted or refused the connection: nothing is wrong with the file. */
    static boolean databaseAway(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLTransientConnectionException || t instanceof java.sql.SQLException q && q.getSQLState() != null
                    && q.getSQLState().matches("(08|57P|58|XX).*")) {
                return true;
            }
        }
        return false;
    }

    private void attempt(int no) {
        Integer attempts = jdbc.sql("update land_dataset set attempts = attempts + 1, percent = 0 where no = :n and state = 'WORKING' returning attempts")
                .param("n", no).query(Integer.class).optional().orElse(null);
        if (attempts == null) {
            return;
        }
        try {
            if (attempts > 3) {
                throw new MapFileException("توقف التحميل قبل أن يكتمل ثلاث مرات. ارفع الملف من جديد.");
            }
            if (!Files.isRegularFile(file(no))) {
                throw new MapFileException("ملف المباني والطرق غير موجود على الخادم. ارفعه من جديد.");
            }
            clear(no);
            read(no);
        } catch (MapFileException e) {
            fail(no, e.getMessage());
        } catch (Exception | OutOfMemoryError e) {
            if (e instanceof RuntimeException away && databaseAway(e)) {
                throw away;
            }
            // a server that is stopping leaves it WORKING: it begins again when the server is back
            if (!Thread.currentThread().isInterrupted()) {
                log.error("land data {}", no, e);
                fail(no, "تعذر تحميل المباني والطرق. ارفع الملف من جديد.");
            }
        }
    }

    private void clear(int no) {
        jdbc.sql("delete from land_building where dataset = :n").param("n", no).update();
        jdbc.sql("delete from land_road where dataset = :n").param("n", no).update();
    }

    private void fail(int no, String why) {
        clear(no);
        jdbc.sql("update land_dataset set state = 'FAILED', problem = :p where no = :n").param("p", why).param("n", no).update();
        try {
            Files.deleteIfExists(file(no));
        } catch (IOException e) {
            log.warn("land data: {}", e.getMessage());
        }
    }

    private void read(int no) throws IOException {
        try (LandFile f = new LandFile(file(no))) {
            String first = f.line();
            JsonNode h;
            try {
                h = json.tree(first == null ? "" : first);
            } catch (RuntimeException e) {
                throw LandFile.broken();
            }
            if (h == null || !h.path("format").asText().equals("tmrkz-land")) {
                throw new MapFileException("هذا الملف ليس ملف المباني والطرق.");
            }
            if (h.path("version").asInt() != 1) {
                throw new MapFileException("ملف المباني والطرق أحدث من هذا البرنامج. حدّث البرنامج أولاً.");
            }
            int buildings = h.path("buildings").asInt(-1);
            int roads = h.path("roads").asInt(-1);
            if (buildings < 0 || roads < 0 || buildings + (long) roads == 0 || buildings + (long) roads > 50_000_000L) {
                throw LandFile.broken();
            }
            try {
                jdbc.sql("""
                        update land_dataset set region = :r, source = :s, release = :v, licence = :l, attribution = :a, buildings = :b, roads = :w,
                               coverage = ST_MakeValid(ST_SetSRID(ST_GeomFromGeoJSON(:c), 4326)) where no = :n""")
                        .param("r", text(h, "region")).param("s", text(h, "source")).param("v", text(h, "release")).param("l", text(h, "licence"))
                        .param("a", text(h, "attribution")).param("b", buildings).param("w", roads).param("c", h.path("coverage").toString()).param("n", no).update();
            } catch (DataAccessException e) {
                throw LandFile.broken();
            }
            List<LandFile.Feature> areas = new ArrayList<>(BATCH);
            List<LandFile.Feature> lines = new ArrayList<>(BATCH);
            long seenAreas = 0;
            long seenLines = 0;
            long total = buildings + (long) roads;
            int said = 0;
            for (LandFile.Feature x = f.next(); x != null; x = f.next()) {
                if (x.kind() == null) {
                    areas.add(x);
                    seenAreas++;
                } else {
                    lines.add(x);
                    seenLines++;
                }
                if (areas.size() == BATCH) {
                    buildings(no, areas);
                }
                if (lines.size() == BATCH) {
                    roads(no, lines);
                }
                int percent = (int) Math.min(98, (seenAreas + seenLines) * 98 / total);
                if (percent > said) {
                    said = percent;
                    if (Thread.currentThread().isInterrupted()
                            || jdbc.sql("update land_dataset set percent = :p where no = :n and state = 'WORKING'").param("p", percent).param("n", no).update() == 0) {
                        throw new IllegalStateException("stopped");
                    }
                }
            }
            buildings(no, areas);
            roads(no, lines);
            if (seenAreas != buildings || seenLines != roads) {
                throw LandFile.broken();
            }
        }
        List<Integer> before = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            before.addAll(jdbc.sql("delete from land_dataset where no <> :n and state <> 'WORKING' returning no").param("n", no).query(Integer.class).list());
            jdbc.sql("""
                    update land_dataset set state = 'READY', percent = 100, problem = null, loaded_at = :now,
                           buildings = (select count(*) from land_building where dataset = :n), roads = (select count(*) from land_road where dataset = :n)
                     where no = :n""").param("now", Db.ts(clock.instant())).param("n", no).update();
        });
        for (int old : before) {
            clear(old);
            Files.deleteIfExists(file(old));
        }
        // the first questions are quick only once the planner knows the size of the tables
        template.execute("analyze land_building");
        template.execute("analyze land_road");
    }

    private static String text(JsonNode h, String key) {
        String s = h.path(key).asText("").replaceAll("[\\p{Cntrl}<>]", " ").strip();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    /** A shape that crosses itself is repaired; what is left of nothing (a line, a point) is not a building. */
    private void buildings(int no, List<LandFile.Feature> list) {
        insert("""
                with g as materialized (select ST_CollectionExtract(ST_MakeValid(ST_GeomFromEWKB(w)), 3) as geom from unnest(?::bytea[]) w)
                insert into land_building(dataset, area_m2, geom)
                select ?, ST_Area(geom::geography), case when ST_NumGeometries(geom) = 1 then ST_GeometryN(geom, 1) else geom end from g where not ST_IsEmpty(geom)""", no, list, false);
    }

    private void roads(int no, List<LandFile.Feature> list) {
        insert("""
                insert into land_road(dataset, kind, name, ref, geom)
                select ?, k, n, r, ST_GeomFromEWKB(w) from unnest(?::bytea[], ?::text[], ?::text[], ?::text[]) as t(w, k, n, r)""", no, list, true);
    }

    private void insert(String sql, int no, List<LandFile.Feature> list, boolean road) {
        if (list.isEmpty()) {
            return;
        }
        template.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) c -> {
            Array shapes = c.createArrayOf("bytea", list.stream().map(LandFile.Feature::ewkb).toArray(byte[][]::new));
            try (var s = c.prepareStatement(sql)) {
                if (road) {
                    s.setInt(1, no);
                    s.setArray(2, shapes);
                    s.setArray(3, c.createArrayOf("text", list.stream().map(LandFile.Feature::kind).toArray()));
                    s.setArray(4, c.createArrayOf("text", list.stream().map(LandFile.Feature::name).toArray()));
                    s.setArray(5, c.createArrayOf("text", list.stream().map(LandFile.Feature::ref).toArray()));
                } else {
                    s.setArray(1, shapes);
                    s.setInt(2, no);
                }
                s.executeUpdate();
            }
            return null;
        });
        list.clear();
    }

    // ---- for «إدارة الخرائط» --------------------------------------------------------------------------------------------

    /** The data in use, and a file being loaded or refused after it. */
    List<Map<String, Object>> all() {
        return jdbc.sql("""
                select no, state, region, source, release, licence, attribution, buildings, roads, bytes, percent, problem, loaded_at
                  from land_dataset order by no desc""").query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("no", rs.getInt("no"));
                    m.put("state", rs.getString("state"));
                    m.put("region", rs.getString("region"));
                    m.put("source", rs.getString("source"));
                    m.put("release", rs.getString("release"));
                    m.put("licence", rs.getString("licence"));
                    m.put("attribution", rs.getString("attribution"));
                    m.put("buildings", rs.getInt("buildings"));
                    m.put("roads", rs.getInt("roads"));
                    m.put("bytes", rs.getLong("bytes"));
                    m.put("percent", rs.getInt("percent"));
                    m.put("problem", rs.getString("problem"));
                    m.put("loadedAt", Db.instant(rs, "loaded_at"));
                    return m;
                }).list();
    }

    public void remove(AccessContext ctx, int no) {
        if (!ctx.canEverywhere(Permission.CONFIGURE)) {
            throw ApiException.forbidden("إدارة الخرائط لمدير النظام.");
        }
        String state = jdbc.sql("select state from land_dataset where no = :n").param("n", no).query(String.class).optional().orElseThrow(ApiException::notFound);
        if (state.equals("WORKING")) {
            throw ApiException.validation("التحميل جارٍ. انتظر حتى ينتهي.");
        }
        tx.executeWithoutResult(s -> {
            if (jdbc.sql("delete from land_dataset where no = :n and state <> 'WORKING'").param("n", no).update() == 0) {
                throw ApiException.notFound();
            }
            clear(no);
            audit.recordAs(ctx.actor(), "LAND_DATA_DELETED", "LAND_DATA", String.valueOf(no), "المباني والطرق", Map.of(), null);
        });
        try {
            Files.deleteIfExists(file(no));
        } catch (IOException e) {
            log.warn("land data: {}", e.getMessage());
        }
    }

    // ---- what is inside an area -----------------------------------------------------------------------------------------

    public record Road(String kind, double metres) {
    }

    /**
     * @param coveredPct  how much of the area lies where the data was collected
     * @param partly      buildings that the edge of the area cuts; they are counted, with only their inner part in {@code builtM2}
     * @param shapes      the buildings and the roads inside, for the map; null when there are too many
     */
    public record Inside(double areaM2, double coveredPct, long buildings, long partly, double builtM2, List<Road> roads, List<String> names,
                         JsonNode shapes, String source, String release) {
    }

    private Map<String, Object> current() {
        return jdbc.sql("select no, region, source, release, attribution, buildings, roads from land_dataset where state = 'READY' order by no desc limit 1")
                .query().listOfRows().stream().findFirst().orElse(null);
    }

    /** Whether the question can be asked at all: the map's button shows only then. */
    public Map<String, Object> about() {
        Map<String, Object> d = current();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("available", d != null);
        if (d != null) {
            d.forEach((k, v) -> {
                if (!k.equals("no")) {
                    m.put(k, v);
                }
            });
        }
        return m;
    }

    private static int points(JsonNode n) {
        int c = 0;
        if (n.isArray()) {
            if (!n.isEmpty() && n.get(0).isNumber()) {
                return 1;
            }
            for (JsonNode x : n) {
                c += points(x);
                if (c > MAX_POINTS) {
                    break;
                }
            }
        }
        return c;
    }

    public Inside inside(JsonNode geometry) {
        String type = geometry == null ? "" : geometry.path("type").asText();
        if (!type.equals("Polygon") && !type.equals("MultiPolygon") || points(geometry.path("coordinates")) > MAX_POINTS) {
            throw ApiException.validation("حدد منطقة على الخريطة.");
        }
        Map<String, Object> d = current();
        if (d == null) {
            throw ApiException.validation("لم تُحمَّل بيانات المباني والطرق بعد. يحمّلها مدير النظام من «إدارة الخرائط».");
        }
        int no = (Integer) d.get("no");
        try {
            return tx.execute(s -> {
                jdbc.sql("set local statement_timeout = '20s'").update();
                return ask(no, d, geometry.toString());
            });
        } catch (QueryTimeoutException e) {
            throw ApiException.validation("المنطقة كبيرة والحساب طال. اختر منطقة أصغر.");
        }
    }

    private Inside ask(int no, Map<String, Object> d, String geoJson) {
        Map<String, Object> g;
        try {
            // an area drawn by hand may cross itself: it is taken as it looks
            g = jdbc.sql("""
                    with q as materialized (select ST_CollectionExtract(ST_MakeValid(ST_SetSRID(ST_Force2D(ST_GeomFromGeoJSON(:g)), 4326)), 3) as geom)
                    select encode(ST_AsEWKB(geom), 'hex') as hex, ST_IsEmpty(geom) as nothing, ST_Area(geom::geography) as area,
                           (select ST_Area(ST_Intersection(q.geom, l.coverage)::geography) from land_dataset l where l.no = :n) as covered from q""")
                    .param("g", geoJson).param("n", no).query().singleRow();
        } catch (QueryTimeoutException e) {
            throw e;
        } catch (DataAccessException e) {
            throw ApiException.validation("حدد منطقة على الخريطة.");
        }
        double area = ((Number) g.get("area")).doubleValue();
        if (Boolean.TRUE.equals(g.get("nothing")) || !(area > 0)) {
            throw ApiException.validation("المنطقة بلا مساحة. ارسمها من جديد.");
        }
        if (area > MAX_AREA_M2) {
            throw ApiException.validation("المنطقة أكبر من 3000 كم². اختر منطقة أصغر.");
        }
        String hex = (String) g.get("hex");
        Map<String, Object> b = jdbc.sql("""
                with a as materialized (select ST_GeomFromEWKB(decode(:h, 'hex')) as geom),
                     f as materialized (select b.geom, b.area_m2, ST_CoveredBy(b.geom, a.geom) as whole from land_building b, a where b.dataset = :n and ST_Intersects(b.geom, a.geom))
                select count(*) as n, count(*) filter (where not whole) as partly,
                       coalesce(sum(case when whole then area_m2 else ST_Area(ST_Intersection(f.geom, a.geom)::geography) end), 0)::float8 as built,
                       case when count(*) <= :max then ST_AsGeoJSON(ST_CollectionExtract(ST_Collect(f.geom), 3), 6) end as shape
                  from f, a""").param("h", hex).param("n", no).param("max", MAX_SHAPES).query().singleRow();
        List<Map<String, Object>> r = jdbc.sql("""
                with a as materialized (select ST_GeomFromEWKB(decode(:h, 'hex')) as geom),
                     f as materialized (select r.kind, r.name, r.ref, ST_CollectionExtract(case when ST_CoveredBy(r.geom, a.geom) then r.geom else ST_Intersection(r.geom, a.geom) end, 2) as geom
                                          from land_road r, a where r.dataset = :n and ST_Intersects(r.geom, a.geom))
                select kind, coalesce(sum(ST_Length(geom::geography)), 0)::float8 as metres, count(*) as n,
                       case when count(*) <= :max then ST_AsGeoJSON(ST_CollectionExtract(ST_Collect(geom), 2), 6) end as shape
                  from f group by kind order by position(kind in 'MLST')""").param("h", hex).param("n", no).param("max", MAX_SHAPES).query().listOfRows();
        List<String> names = jdbc.sql("""
                with a as materialized (select ST_GeomFromEWKB(decode(:h, 'hex')) as geom)
                select case when r.name ~ '[ء-ي]' then r.name else r.ref end as name from land_road r, a
                 where r.dataset = :n and r.kind in ('M', 'L') and (r.name ~ '[ء-ي]' or r.ref is not null) and ST_Intersects(r.geom, a.geom)
                 group by 1 order by min(position(r.kind in 'ML')), sum(ST_Length(r.geom)) desc limit 6""").param("h", hex).param("n", no).query(String.class).list();
        long n = ((Number) b.get("n")).longValue();
        long roads = r.stream().mapToLong(x -> ((Number) x.get("n")).longValue()).sum();
        JsonNode shapes = null;
        if (n <= MAX_SHAPES && roads <= MAX_SHAPES) {
            var fc = json.object();
            fc.put("type", "FeatureCollection");
            var features = fc.putArray("features");
            if (n > 0) {
                feature(features, "B", (String) b.get("shape"));
            }
            r.forEach(x -> feature(features, (String) x.get("kind"), (String) x.get("shape")));
            shapes = fc;
        }
        double covered = g.get("covered") == null ? 0 : ((Number) g.get("covered")).doubleValue();
        return new Inside(area, Math.min(100, covered / area * 100), n, ((Number) b.get("partly")).longValue(), ((Number) b.get("built")).doubleValue(),
                r.stream().map(x -> new Road((String) x.get("kind"), ((Number) x.get("metres")).doubleValue())).toList(), names, shapes,
                (String) d.get("source"), (String) d.get("release"));
    }

    private void feature(com.fasterxml.jackson.databind.node.ArrayNode features, String kind, String geometry) {
        var f = features.addObject();
        f.put("type", "Feature");
        f.putObject("properties").put("kind", kind);
        f.set("geometry", json.tree(geometry));
    }
}
