package ae.mover.files;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.attachments.ContentInspector;
import ae.mover.attachments.FileStore;
import ae.mover.audit.AuditService;
import ae.mover.common.ApiException;
import ae.mover.common.Db;
import ae.mover.common.Hashing;
import ae.mover.common.Json;
import ae.mover.facilities.BoundaryService;
import ae.mover.facilities.SiteService;
import ae.mover.files.PlaceReader.Names;
import ae.mover.files.PlaceReader.Sheet;
import ae.mover.security.Actor;
import ae.mover.stationing.SiteSetupAccess;
import ae.mover.stationing.SiteSetupService;

/**
 * «قراءة الملفات» (owner, 29 Dec 2026; ADR-147): whoever may set up a site adds any file; what is in it is read in the
 * background and proposed as rows; the person corrects them by hand or in words; and saves the ones they accept. The save is
 * the one of «موقع جديد» ({@link SiteSetupService#setup}), with every right and rule it checks: reading a file gives nobody
 * anything. A reading is its author's own; nothing in it is a registered site until that save.
 */
@Service
public class FileReadings {

    private static final Logger log = LoggerFactory.getLogger(FileReadings.class);
    static final int MAX_FILE = 24 * 1024 * 1024, MAX_FILES = 300, MAX_ROWS = 3_000, MAX_SAID = 2_000, MAX_TALK_ROWS = 300, MAX_TRIES = 3;

    /** A page as the browser read it (a PDF, a photograph): {@code pictures} is how many of the sent pictures are its own. */
    public record SentPage(String label, String text, int pictures) {
    }

    /** What the page lists of a stored page. */
    record Listed(String label, int words, int pictures) {
    }

    record StoredPage(String label, String text, List<String> pictures) {
    }

    public record Download(String fileName, byte[] content) {
    }

    /** The person's own edit of a row; null leaves a field as it is. {@code points}: as typed, any form. */
    public record RowEdit(String name, String type, String siteKind, String parent, List<String> unitIds, List<String> points, String shape,
                          Double width, Double length, Double radius, String notes, Boolean checked, Boolean excluded) {
    }

    private record Reading(UUID id, String title, String state, String progress, String problem, String server, String model, List<Row> rows, int next, int version,
                           Instant createdAt, Instant updatedAt, String owner, Double pointRadius) {
    }

    private final JdbcClient jdbc;
    private final Json json;
    private final Clock clock;
    private final FileStore store;
    private final ContentInspector inspector;
    private final AuditService audit;
    private final SiteSetupAccess access;
    private final AccessService people;
    private final SiteSetupService setup;
    private final PlaceReader reader;
    private final SiteService sites;
    private final ModelClient model;
    private final ae.mover.stationing.StationingPolicyStore policies;
    private final TransactionTemplate tx;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    /** Two readings at once at most: one person's long file does not take the model server from everyone. */
    private final Semaphore slots = new Semaphore(2);
    /** Readings the person asked to stop; each stops before its next piece. */
    private final Set<UUID> stops = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean closing;

    /** Leaves a file in the middle, as if it had not been begun. */
    private static class Halt extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Halt() {
            super(null, null, false, false);
        }
    }

    @jakarta.annotation.PreDestroy
    void close() {
        closing = true;
    }

    public FileReadings(JdbcClient jdbc, Json json, Clock clock, FileStore store, ContentInspector inspector, AuditService audit, SiteSetupAccess access, AccessService people,
                        SiteSetupService setup, SiteService sites, PlaceReader reader, ModelClient model, ae.mover.stationing.StationingPolicyStore policies, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.store = store;
        this.inspector = inspector;
        this.audit = audit;
        this.access = access;
        this.people = people;
        this.setup = setup;
        this.sites = sites;
        this.reader = reader;
        this.model = model;
        this.policies = policies;
        this.tx = tx;
    }

    /** A restart in the middle of a reading (an update, a power cut): it goes on by itself from the file it had reached. */
    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        jdbc.sql("select id, created_by from file_reading where state = 'READING'").query().listOfRows()
                .forEach(r -> pool.submit(() -> run((UUID) r.get("id"), (UUID) r.get("created_by"))));
    }

    private void require(AccessContext ctx) {
        if (!access.anywhere(ctx)) {
            throw ApiException.forbidden("قراءة الملفات لمن يملك تهيئة المواقع.");
        }
    }

    /** What the page says before a file is chosen: who will read it. */
    public Map<String, Object> status(AccessContext ctx) {
        require(ctx);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ready", model.ready());
        m.put("switchedOff", model.switchedOff());
        m.put("server", model.ready() ? model.server() : null);
        m.put("admin", SiteSetupService.admin(ctx));
        return m;
    }

    public List<Map<String, Object>> list(AccessContext ctx) {
        require(ctx);
        return jdbc.sql("""
                select r.id, r.title, r.state, r.updated_at,
                       (select count(*) from jsonb_array_elements(r.read_rows) x where x->>'state' = 'OPEN') as open,
                       (select count(*) from jsonb_array_elements(r.read_rows) x where x->>'state' = 'SAVED') as saved
                  from file_reading r where r.created_by = :me order by r.updated_at desc limit 50""")
                .param("me", ctx.personId()).query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("title", rs.getString("title"));
                    m.put("state", rs.getString("state"));
                    m.put("updatedAt", Db.iso(rs, "updated_at"));
                    m.put("open", rs.getInt("open"));
                    m.put("saved", rs.getInt("saved"));
                    return m;
                }).list();
    }

    // ---- files ----------------------------------------------------------------------------------------------------------

    /** Adds a file to a reading, or begins one with it. The original is kept as it came. */
    @Transactional
    public Map<String, Object> addFile(AccessContext ctx, UUID reading, String fileName, byte[] bytes, String pagesJson, List<byte[]> pictures) {
        require(ctx);
        String name = fileName == null ? "ملف" : fileName.replace('\\', '/').replaceAll("^.*/", "").replaceAll("[\\p{Cntrl}\"<>|:*?]", "_").strip();
        name = name.length() > 150 ? name.substring(name.length() - 150) : name;
        if (bytes.length == 0) {
            throw ApiException.validation("«" + name + "» فارغ.");
        }
        if (bytes.length > MAX_FILE) {
            throw ApiException.validation("«" + name + "» أكبر من 24 ميغابايت. قسّمه أو صغّر صوره.");
        }
        if (inspector.knownBad(bytes)) {
            throw ApiException.validation("رُفض «" + name + "»: رُصد فيه توقيع برمجية خبيثة.");
        }
        List<StoredPage> pages = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String kind;
        if (FileText.openedInBrowser(name)) {
            kind = FileText.extension(name).equals("pdf") ? "PDF" : "PICTURE";
            List<SentPage> sent;
            try {
                sent = pagesJson == null ? List.of() : json.mapper().readValue(pagesJson, new TypeReference<List<SentPage>>() {
                });
            } catch (JsonProcessingException e) {
                throw ApiException.validation("تعذرت قراءة «" + name + "».");
            }
            if (sent.isEmpty()) {
                throw ApiException.validation("لم يُقرأ شيء من «" + name + "»: قد يكون تالفاً أو محمياً بكلمة مرور.");
            }
            int at = 0;
            for (SentPage p : sent) {
                List<String> keys = new ArrayList<>();
                for (int i = 0; i < p.pictures() && at < pictures.size(); i++) {
                    byte[] jpeg = FileText.jpeg(pictures.get(at++));
                    if (jpeg != null) {
                        keys.add(store.putAttachment(jpeg, Hashing.sha256(jpeg)));
                    }
                }
                String text = p.text() == null ? "" : p.text();
                pages.add(new StoredPage(p.label() == null ? "صفحة" : p.label(), text.length() > 200_000 ? text.substring(0, 200_000) : text, keys));
            }
        } else {
            FileText.Extracted x = FileText.read(name, bytes);
            kind = x.type();
            notes.addAll(new LinkedHashSet<>(x.notes()));
            for (FileText.Page p : x.pages()) {
                pages.add(new StoredPage(p.label(), p.text(), p.pictures().stream().map(j -> store.putAttachment(j, Hashing.sha256(j))).toList()));
            }
        }
        if (pages.stream().allMatch(p -> p.text().isBlank() && p.pictures().isEmpty())) {
            throw ApiException.validation("«" + name + "» لا يحوي نصاً ولا صورة تُقرأ.");
        }
        Instant now = clock.instant();
        UUID id = reading;
        if (id == null) {
            id = UUID.randomUUID();
            jdbc.sql("insert into file_reading(id, title, created_by, created_at, updated_at, state) values (:id, :t, :me, :now, :now, 'OPEN')")
                    .param("id", id).param("t", name).param("me", ctx.personId()).param("now", Db.ts(now)).update();
        } else {
            Reading r = lock(ctx, id);
            if (jdbc.sql("select count(*) from file_reading_file where reading_id = :r").param("r", r.id()).query(Integer.class).single() >= MAX_FILES) {
                throw ApiException.validation("في القراءة الواحدة " + MAX_FILES + " ملفاً على الأكثر.");
            }
        }
        String sha = Hashing.sha256(bytes);
        // the same file, read before: said with what came of it, never refused
        jdbc.sql("""
                select f.added_at, (select count(*) from site_source_file s where s.file_id = f.id) as saved
                  from file_reading_file f join file_reading r on r.id = f.reading_id
                 where f.sha256 = :sha and r.created_by = :me order by saved desc, f.added_at desc limit 1""")
                .param("sha", sha).param("me", ctx.personId()).query((rs, n) -> {
                    java.time.LocalDate d = Db.instant(rs, "added_at").atZone(java.time.ZoneId.of("Asia/Dubai")).toLocalDate();
                    notes.add("أضفت هذا الملف نفسه من قبل في " + d.getDayOfMonth() + "/" + d.getMonthValue() + "/" + d.getYear()
                            + (rs.getInt("saved") > 0 ? " وحُفظ منه " + rs.getInt("saved") + " من المواقع." : " ولم يُحفظ منه شيء."));
                    return 1;
                }).list();
        jdbc.sql("""
                insert into file_reading_file(id, reading_id, file_name, file_kind, size_bytes, sha256, storage_key, pages, contents, steps, notes, added_at)
                values (:id, :r, :n, :k, :size, :sha, :key, cast(:p as jsonb), cast(:contents as jsonb), :steps, cast(:notes as jsonb), :now)""")
                .param("contents", json.write(pages.stream().map(p -> new Listed(p.label(), p.text().isBlank() ? 0 : p.text().trim().split("\\s+").length, p.pictures().size())).toList()))
                .param("steps", PlaceReader.steps(pages.stream().map(p -> new Sheet("", p.label(), p.text(), p.pictures().stream().map(k -> new byte[0]).toList())).toList()))
                .param("id", UUID.randomUUID()).param("r", id).param("n", name).param("k", kind).param("size", (long) bytes.length).param("sha", sha)
                .param("key", store.putAttachment(bytes, sha)).param("p", json.write(pages).replace("\\u0000", " ")).param("notes", json.write(notes)).param("now", Db.ts(now)).update();
        touch(id, now);
        audit.recordAs(ctx.actor(), "FILE_READING_FILE_ADDED", "FILE_READING", id.toString(), name, Map.of("sha256", sha, "size", bytes.length, "kind", kind), null);
        return view(ctx, id);
    }

    @Transactional
    public Map<String, Object> removeFile(AccessContext ctx, UUID reading, UUID file) {
        lock(ctx, reading);
        if (jdbc.sql("select count(*) from site_source_file where file_id = :f").param("f", file).query(Integer.class).single() > 0) {
            throw ApiException.validation("حُفظت مواقع من هذا الملف؛ يبقى مرجعاً لها.");
        }
        List<String> keys = keys("f.id = :id and f.reading_id = :r", file, reading);
        if (jdbc.sql("delete from file_reading_file where id = :f and reading_id = :r and read_at is null and reading_since is null").param("f", file).param("r", reading).update() == 0) {
            throw ApiException.validation("قُرئ هذا الملف؛ استبعد صفوفه، أو احذف القراءة كلها.");
        }
        forget(keys);
        touch(reading, clock.instant());
        return view(ctx, reading);
    }

    /** A reading nothing was saved from can go, with its files. */
    @Transactional
    public void delete(AccessContext ctx, UUID reading) {
        Reading r = idle(lock(ctx, reading));
        if (r.rows().stream().anyMatch(x -> "SAVED".equals(x.state)) || jdbc.sql("select count(*) from site_source_file s join file_reading_file f on f.id = s.file_id where f.reading_id = :r")
                .param("r", reading).query(Integer.class).single() > 0) {
            throw ApiException.validation("حُفظت مواقع من هذه القراءة؛ تبقى مرجعاً لها.");
        }
        List<String> keys = keys("f.reading_id = :r and :id = f.reading_id", reading, reading);
        jdbc.sql("delete from file_reading where id = :r").param("r", reading).update();
        forget(keys);
        audit.recordAs(ctx.actor(), "FILE_READING_DELETED", "FILE_READING", reading.toString(), r.title(), Map.of("rows", r.rows().size()), null);
    }

    private List<String> keys(String where, UUID id, UUID reading) {
        List<String> out = new ArrayList<>();
        jdbc.sql("select f.storage_key, f.pages::text as pages from file_reading_file f where " + where).param("id", id).param("r", reading).query((rs, n) -> {
            out.add(rs.getString("storage_key"));
            pages(rs.getString("pages")).forEach(p -> out.addAll(p.pictures()));
            return 1;
        }).list();
        return out;
    }

    /** Removes stored files that nothing else names (they are kept by content, so another record may hold the same one). */
    private void forget(List<String> keys) {
        for (String k : new HashSet<>(keys)) {
            boolean used = jdbc.sql("""
                    select exists (select 1 from attachment where storage_key = :k) or exists (select 1 from file_reading_file where storage_key = :k
                           or pages @> jsonb_build_array(jsonb_build_object('pictures', jsonb_build_array(cast(:k as text)))))""")
                    .param("k", k).query(Boolean.class).single();
            if (!used) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        store.delete(k);
                    }
                });
            }
        }
    }

    // ---- reading --------------------------------------------------------------------------------------------------------

    /**
     * «اقرأ»: the files not read yet, in the background, one after another. {@code again}: files that failed, to be read anew.
     * Already reading: the files added since are taken when their turn comes.
     */
    public Map<String, Object> start(AccessContext ctx, UUID reading, List<UUID> again) {
        boolean begin = Boolean.TRUE.equals(tx.execute(s -> {
            Reading r = lock(ctx, reading);
            if (again != null && !again.isEmpty()) {
                jdbc.sql("""
                        update file_reading_file set read_at = null, error = null, done = 0, tries = 0, reading_since = null
                         where reading_id = :r and error is not null and id = any(string_to_array(:f, ',')::uuid[])""").param("r", reading).param("f", Db.ids(again)).update();
            }
            int files = jdbc.sql("select count(*) from file_reading_file where reading_id = :r and read_at is null").param("r", reading).query(Integer.class).single();
            if (files == 0) {
                throw ApiException.validation("أضف ملفاً لم يُقرأ بعد.");
            }
            stops.remove(reading);
            if ("READING".equals(r.state())) {
                return false;
            }
            jdbc.sql("update file_reading set state = 'READING', progress = 'ينتظر دوره', problem = null, server = :s, model = :m, started_at = now(), updated_at = now() where id = :r")
                    .param("s", model.ready() ? model.server() : null).param("m", model.ready() ? model.model() : null).param("r", reading).update();
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("files", files);
            d.put("server", model.ready() ? model.server() : null);
            d.put("model", model.ready() ? model.model() : null);
            audit.recordAs(ctx.actor(), "FILE_READING_STARTED", "FILE_READING", reading.toString(), r.title(), d, null);
            return true;
        }));
        if (begin) {
            pool.submit(() -> run(reading, ctx.personId()));
        }
        return view(ctx, reading);
    }

    /** «أوقف القراءة»: what is read stays; the rest waits for «أكمل القراءة». */
    public Map<String, Object> stop(AccessContext ctx, UUID reading) {
        if ("READING".equals(mine(ctx, reading).state())) {
            stops.add(reading);
        }
        return progress(ctx, reading);
    }

    private record Waiting(UUID id, String name, int tries) {
    }

    private void run(UUID reading, UUID person) {
        boolean slot = false;
        try {
            slots.acquire();
            slot = true;
            String halt = null;
            List<String> questions = new ArrayList<>();
            do {
                while (halt == null && !stops.contains(reading)) {
                    Waiting f = jdbc.sql("select id, file_name, tries from file_reading_file where reading_id = :r and read_at is null order by added_at, id limit 1").param("r", reading)
                            .query((rs, n) -> new Waiting(rs.getObject("id", UUID.class), rs.getString("file_name"), rs.getInt("tries"))).optional().orElse(null);
                    if (f == null) {
                        break;
                    }
                    halt = one(reading, person, f, questions);
                }
            } while (!finish(reading, person, halt, questions));
        } catch (Halt e) {
            // the server is closing: the reading stays marked as going on, and the next start takes it up
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            if (closing) {
                return;
            }
            log.error("file reading {} failed", reading, e);
            jdbc.sql("update file_reading set state = 'READY', progress = null, problem = 'توقفت القراءة لخطأ في الخادم. ما قُرئ محفوظ؛ اضغط «أكمل القراءة».' where id = :r").param("r", reading).update();
            jdbc.sql("update file_reading_file set reading_since = null, done = 0 where reading_id = :r and read_at is null").param("r", reading).update();
        } finally {
            if (slot) {
                slots.release();
            }
        }
    }

    /** One file, whole: its rows are the person's to work on as soon as it is done. Returns why the next one would fail too, or null. */
    private String one(UUID reading, UUID person, Waiting f, List<String> questions) throws InterruptedException {
        if (f.tries() >= MAX_TRIES) {
            failed(f.id(), "توقف الخادم أثناء قراءة هذا الملف أكثر من مرة، فتُرك. قسّمه أو احفظه بصيغة أخرى ثم أعد المحاولة.");
            return null;
        }
        jdbc.sql("update file_reading_file set reading_since = now(), tries = tries + 1, done = 0 where id = :f").param("f", f.id()).update();
        try {
            List<Sheet> sheets = new ArrayList<>();
            jdbc.sql("select pages::text as pages from file_reading_file where id = :f").param("f", f.id()).query((rs, n) -> {
                for (StoredPage p : pages(rs.getString("pages"))) {
                    sheets.add(new Sheet(f.name(), p.label(), p.text(), p.pictures().stream().map(store::read).toList()));
                }
                return 1;
            }).list();
            List<String> before = load(reading, false).rows().stream().filter(r -> Row.MAIN.equals(r.type) && !"EXCLUDED".equals(r.state) && !r.name.isBlank()).map(r -> r.name).distinct().toList();
            int[] step = {0};
            PlaceReader.Result got = reader.read(sheets, before.subList(Math.max(0, before.size() - 30), before.size()), t -> {
                if (closing || stops.contains(reading)) {
                    throw new Halt();
                }
                jdbc.sql("update file_reading_file set done = least(:d, steps) where id = :f").param("d", step[0]++).param("f", f.id()).update();
                jdbc.sql("update file_reading set progress = :p, updated_at = now() where id = :r").param("p", "«" + f.name() + "»: " + t).param("r", reading).update();
            });
            AccessContext ctx = people.load(new Actor(person, null, null, null), clock.instant());
            tx.executeWithoutResult(s -> take(ctx, reading, f, got));
            if (questions.size() < 8) {
                got.questions().stream().limit(8L - questions.size()).forEach(q -> questions.add(q + " (" + f.name() + ")"));
            }
            return got.halt();
        } catch (Halt e) {
            if (closing) {
                throw e;
            }
            jdbc.sql("update file_reading_file set reading_since = null, done = 0, tries = greatest(tries - 1, 0) where id = :f").param("f", f.id()).update();
            return null;
        } catch (RuntimeException e) {
            if (closing) {
                throw e;
            }
            log.error("file {} of reading {} failed", f.id(), reading, e);
            failed(f.id(), "تعذرت قراءة هذا الملف لخطأ في الخادم. أعد المحاولة، وإن تكرر فأرسل اسم الملف ووقت الخطأ إلى الدعم.");
            return null;
        }
    }

    private void failed(UUID file, String why) {
        jdbc.sql("update file_reading_file set error = :e, read_at = now(), reading_since = null, done = steps where id = :f").param("e", why).param("f", file).update();
    }

    /** What one file gave, added to the rows as the person has them now. */
    private void take(AccessContext ctx, UUID reading, Waiting f, PlaceReader.Result got) {
        Reading r = load(reading, true);
        List<Row> rows = new ArrayList<>(r.rows());
        String file = f.id().toString();
        // read a second time after a failure: its first rows give way, except those the person worked on
        rows.removeIf(x -> file.equals(x.fileId) && "OPEN".equals(x.state) && !x.touched && rows.stream().noneMatch(y -> x.ref.equals(y.parentRef) && y.touched));
        Map<String, String> gone = new HashMap<>();
        r.rows().forEach(x -> gone.put(x.ref, x.name));
        rows.forEach(x -> gone.remove(x.ref));
        rows.stream().filter(x -> x.parentRef != null && gone.containsKey(x.parentRef)).forEach(x -> {
            x.parentText = gone.get(x.parentRef); // found again by its name below
            x.parentRef = null;
        });
        Map<String, List<Row>> known = new HashMap<>();
        rows.stream().filter(x -> "OPEN".equals(x.state) && !x.name.isBlank()).forEach(x -> known.computeIfAbsent(Names.level(x.name), k -> new ArrayList<>()).add(x));
        int next = r.next(), added = 0, over = 0;
        for (Row x : got.rows()) {
            // the same place in two files, at the same position: one row that names both
            Row same = known.getOrDefault(Names.level(x.name), List.of()).stream()
                    .filter(o -> o.type.equals(x.type) && !x.points.isEmpty() && o.points.size() == x.points.size() && PlaceReader.together(o, x)).findFirst().orElse(null);
            if (same != null) {
                if (!file.equals(same.fileId) && !same.also.contains(file)) {
                    same.also.add(file);
                }
                added++;
                continue;
            }
            if (rows.size() >= MAX_ROWS) {
                over++;
                continue;
            }
            x.ref = "R" + next++;
            x.fileId = file;
            if (r.pointRadius() != null) {
                circle(x, r.pointRadius());
            }
            rows.add(x);
            added++;
        }
        match(ctx, rows);
        write(reading, rows, next);
        List<String> notes = new ArrayList<>(got.problems());
        if (over > 0) {
            notes.add("بلغت القراءة " + MAX_ROWS + " صف، فلم يُعرض من هذا الملف " + over + ". أضفه في قراءة أخرى.");
        }
        jdbc.sql("""
                update file_reading_file set read_at = now(), reading_since = null, done = steps, found = :n, error = :e, notes = notes || cast(:notes as jsonb) where id = :f""")
                .param("n", added).param("e", got.failed().isEmpty() ? null : String.join("\n", got.failed())).param("notes", json.write(notes)).param("f", f.id()).update();
    }

    private static void circle(Row x, Double radius) {
        if (!x.shapeSet && x.points.size() == 1 && ("POINT".equals(x.shape) || "CIRCLE".equals(x.shape))) {
            x.shape = radius == null ? "POINT" : "CIRCLE";
            x.radius = radius;
        }
    }

    /** Ends the reading and tells its author; false when a file was added while the last one was being read. */
    private boolean finish(UUID reading, UUID person, String halt, List<String> questions) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            Reading r = load(reading, true);
            Map<String, Object> n = jdbc.sql("""
                    select count(*) filter (where f.read_at is null) as waiting, count(*) filter (where f.read_at >= r.started_at) as read,
                           count(*) filter (where f.read_at >= r.started_at and f.error is not null) as failed,
                           coalesce(sum(f.found) filter (where f.read_at >= r.started_at), 0) as found, coalesce(now() - max(r.started_at) > interval '60 seconds', false) as long
                      from file_reading r left join file_reading_file f on f.reading_id = r.id where r.id = :r""").param("r", reading).query().listOfRows().get(0);
            int waiting = number(n, "waiting"), read = number(n, "read"), failed = number(n, "failed"), found = number(n, "found");
            boolean stopped = stops.remove(reading);
            if (waiting > 0 && halt == null && !stopped) {
                return false;
            }
            List<String> problems = new ArrayList<>();
            if (!model.ready()) {
                problems.add(model.switchedOff() ? "قراءة الملفات بالذكاء الاصطناعي موقوفة في «إعدادات التكامل». الصفوف من البحث المباشر عن الإحداثيات في النص والصور."
                        : "المساعد الذكي غير مفعّل. الصفوف من البحث المباشر عن الإحداثيات في النص والصور.");
            }
            if (halt != null) {
                problems.add("توقفت القراءة: " + halt + (waiting > 0 ? " بقي " + waiting + " من الملفات ينتظر: بعد إصلاح السبب اضغط «أكمل القراءة»." : ""));
            } else if (stopped && waiting > 0) {
                problems.add("أوقفت القراءة، وبقي " + waiting + " من الملفات ينتظر.");
            }
            jdbc.sql("update file_reading set state = 'READY', progress = null, problem = :p, updated_at = now() where id = :r")
                    .param("p", problems.isEmpty() ? null : String.join("\n", problems)).param("r", reading).update();
            if (read > 0) {
                Set<String> files = new HashSet<>(jdbc.sql("select f.id::text from file_reading_file f join file_reading r on r.id = f.reading_id where r.id = :r and f.read_at >= r.started_at").param("r", reading).query(String.class).list());
                say(reading, "ASSISTANT", summary(r.rows().stream().filter(x -> files.contains(x.fileId)).toList(), read, failed, questions), List.of(), null);
            }
            if (halt != null || failed > 0 || read > 1 || Boolean.TRUE.equals(n.get("long"))) {
                tell(person, failed > 0 || halt != null ? "قراءة الملفات تحتاج مراجعتك" : "انتهت قراءة الملفات", "«" + r.title() + "»: قُرئ " + (read - failed) + " من الملفات ووُجد " + found + " من المواقع."
                        + (failed > 0 ? " تعذر " + failed + "، والسبب بجانب كل ملف." : "") + (halt != null ? " " + halt : ""), "#siteSetup/files/" + reading);
            }
            if (halt != null) {
                // the ones who can mend it, wherever the reading was
                jdbc.sql("""
                        select distinct m.person_id from membership m join role_def d on d.code = m.role_code and 'CONFIGURE' = any(d.permissions)
                          join person p on p.id = m.person_id and p.status = 'ACTIVE'
                         where m.valid_from <= now() and (m.valid_to is null or m.valid_to > now()) and m.person_id <> :me""").param("me", person).query(UUID.class).list()
                        .forEach(a -> tell(a, "توقفت قراءة الملفات عند أحد المستخدمين", halt + " راجع «المساعد الذكي» في إدارة النظام ← الهوية والدخول.", "#settings/identity"));
            }
            return true;
        }));
    }

    private static int number(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).intValue();
    }

    private void tell(UUID person, String title, String body, String link) {
        jdbc.sql("insert into notification(id, person_id, kind, title, body, created_at, link) values (:id, :p, 'FILE_READING', :t, :b, :now, :l)")
                .param("id", UUID.randomUUID()).param("p", person).param("t", title).param("b", body).param("now", Db.ts(clock.instant())).param("l", link).update();
    }

    /** How far it is: small enough to ask every two seconds while a hundred files are read. */
    public Map<String, Object> progress(AccessContext ctx, UUID reading) {
        require(ctx);
        Map<String, Object> r = jdbc.sql("""
                select state, progress, problem, version, greatest(0, extract(epoch from now() - started_at))::int as elapsed from file_reading where id = :r and created_by = :me""")
                .param("r", reading).param("me", ctx.personId()).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        Map<String, Object> m = new LinkedHashMap<>(r);
        m.put("stopping", stops.contains(reading));
        Map<String, Object> n = jdbc.sql("""
                select coalesce(sum(f.steps), 0)::int as total, coalesce(sum(case when f.read_at is null then f.done else f.steps end), 0)::int as done
                  from file_reading_file f join file_reading r on r.id = f.reading_id where r.id = :r and (f.read_at is null or f.read_at >= r.started_at)""").param("r", reading).query().listOfRows().get(0);
        m.putAll(n);
        m.put("files", jdbc.sql("select id, found, error, read_at, reading_since from file_reading_file where reading_id = :r order by added_at, id").param("r", reading).query((rs, i) -> {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("id", rs.getString("id"));
            state(rs, f);
            return f;
        }).list());
        return m;
    }

    private static void state(java.sql.ResultSet rs, Map<String, Object> f) throws java.sql.SQLException {
        String error = rs.getString("error");
        f.put("state", rs.getObject("read_at") != null ? error != null ? "FAILED" : "READ" : rs.getObject("reading_since") != null ? "READING" : "WAITING");
        f.put("found", rs.getInt("found"));
        f.put("error", error);
    }

    /** What was found, counted by the program; then the model's questions. */
    private static String summary(List<Row> rows, int files, int failed, List<String> questions) {
        if (rows.isEmpty()) {
            return "لم أجد في " + (files > 1 ? "الملفات" : "الملف") + " مواقع." + (failed > 0 ? " تعذرت قراءة " + failed + "، والسبب بجانب كل ملف." : "") + " إن كان فيه موقع لم يُقرأ فأضفه بزر «＋ صف»، أو اكتب لي اسمه وإحداثيه.";
        }
        long main = rows.stream().filter(r -> Row.MAIN.equals(r.type)).count(), sub = rows.stream().filter(r -> Row.SUB.equals(r.type)).count(), dep = rows.size() - main - sub;
        long none = rows.stream().filter(r -> r.points.isEmpty()).count();
        StringBuilder b = new StringBuilder((files > 1 ? "من " + files + " ملفات: " : "") + "وجدت " + rows.size() + " من المواقع: " + main + " رئيسي، " + sub + " تابع، " + dep + " منطقة انتشار.");
        if (none > 0) {
            b.append(" منها ").append(none).append(" بلا إحداثي مكتوب.");
        }
        if (failed > 0) {
            b.append("\nتعذرت قراءة ").append(failed).append(" من الملفات كاملة، والسبب بجانب كل ملف.");
        }
        if (questions.isEmpty()) {
            b.append("\nإن كان بينها ما هو موقع رئيسي والباقي توابع له فاكتب لي ذلك، مثل: «الأول هو الموقع الرئيسي والباقي توابع له».");
        } else {
            b.append("\nأحتاج إلى معرفة:");
            questions.forEach(q -> b.append("\n- ").append(q));
        }
        return b.toString();
    }

    // ---- the conversation -------------------------------------------------------------------------------------------------

    /** What the person explains, carried out on the open rows. Waits for the model: the answer is the changed reading. */
    public Map<String, Object> talk(AccessContext ctx, UUID reading, String text, List<String> about) {
        String said = text == null ? "" : text.strip();
        if (said.isEmpty() || said.length() > MAX_SAID) {
            throw ApiException.validation("اكتب ما تريد في " + MAX_SAID + " حرف على الأكثر.");
        }
        Reading r = mine(ctx, reading);
        idle(r);
        if (!model.ready()) {
            throw ApiException.validation("المساعد الذكي غير متاح الآن. عدّل الصفوف بيدك؛ كل ما في هذه الصفحة عدا المحادثة يعمل دونه.");
        }
        List<Row> rows = r.rows();
        Set<String> chosen = new HashSet<>(about == null ? List.of() : about);
        List<Row> scope = rows.stream().filter(x -> !"EXCLUDED".equals(x.state) && (chosen.isEmpty() || chosen.contains(x.ref))).toList();
        if (scope.size() > MAX_TALK_ROWS) {
            throw ApiException.validation("الصفوف " + scope.size() + "، وتتسع الرسالة الواحدة لـ" + MAX_TALK_ROWS + ". ابحث أو صفِّ القائمة ثم حدد ما تقصده، وتخص رسالتك المحدد وحده.");
        }
        List<ModelClient.Turn> history = new ArrayList<>();
        jdbc.sql("select who, body from (select id, who, body from file_reading_message where reading_id = :r and undone_at is null order by id desc limit 6) x order by id")
                .param("r", reading).query((rs, n) -> history.add(new ModelClient.Turn("PERSON".equals(rs.getString("who")) ? "user" : "assistant", rs.getString("body")))).list();
        StringBuilder source = new StringBuilder();
        jdbc.sql("select id, pages::text as pages from file_reading_file where reading_id = :r order by added_at, id").param("r", reading).query((rs, n) -> {
            // the pages the rows spoken of came from
            String fid = rs.getString("id");
            if (scope.stream().anyMatch(x -> fid.equals(x.fileId)) || chosen.isEmpty()) {
                for (StoredPage p : pages(rs.getString("pages"))) {
                    if (source.length() < 6_000 && (chosen.isEmpty() || scope.stream().anyMatch(x -> p.label().equals(x.page)))) {
                        source.append(p.label()).append(":\n").append(p.text()).append('\n');
                    }
                }
            }
            return 1;
        }).list();
        String before = json.write(rows);
        int[] next = {r.next()};
        PlaceReader.Talk t;
        try {
            t = reader.talk(rows, scope, history, said, source.toString(), () -> "R" + next[0]++);
        } catch (ModelClient.ModelException e) {
            throw ApiException.validation(e.getMessage() + " لم يتغير شيء.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiException.validation("انقطع الرد. لم يتغير شيء.");
        }
        tx.executeWithoutResult(s -> {
            Reading now = lock(ctx, reading);
            if (now.version() != r.version()) {
                throw ApiException.staleRevision();
            }
            match(ctx, rows);
            say(reading, "PERSON", said, List.of(), null);
            say(reading, "ASSISTANT", t.reply(), t.changes(), t.changes().isEmpty() ? null : before);
            write(reading, rows, next[0]);
        });
        return view(ctx, reading);
    }

    /** «تراجع» of the last change made by conversation; rows saved since then stay saved. */
    @Transactional
    public Map<String, Object> undo(AccessContext ctx, UUID reading, long message) {
        Reading r = idle(lock(ctx, reading));
        Map<String, Object> m = jdbc.sql("select rows_before::text as b from file_reading_message where id = :m and reading_id = :r and undone_at is null and rows_before is not null")
                .param("m", message).param("r", reading).query().listOfRows().stream().findFirst().orElseThrow(() -> ApiException.validation("لا تغيير يُتراجع عنه."));
        if (jdbc.sql("select count(*) from file_reading_message where reading_id = :r and id > :m and rows_before is not null and undone_at is null")
                .param("r", reading).param("m", message).query(Integer.class).single() > 0) {
            throw ApiException.validation("تراجع عن الأحدث أولاً.");
        }
        Map<String, Row> now = new HashMap<>();
        r.rows().forEach(x -> now.put(x.ref, x));
        List<Row> back = new ArrayList<>(rows((String) m.get("b")).stream().map(x -> now.containsKey(x.ref) && "SAVED".equals(now.get(x.ref).state) ? now.get(x.ref) : x).toList());
        r.rows().stream().filter(x -> "SAVED".equals(x.state) && back.stream().noneMatch(y -> y.ref.equals(x.ref))).forEach(back::add);
        // with the sentence that asked for it: the assistant is not told again what the person took back
        jdbc.sql("update file_reading_message set undone_at = now() where reading_id = :r and (id = :m or id = (select max(id) from file_reading_message where reading_id = :r and id < :m and who = 'PERSON'))")
                .param("r", reading).param("m", message).update();
        match(ctx, back);
        write(reading, back, r.next());
        return view(ctx, reading);
    }

    /** After a change by hand, going back to the rows before the conversation would lose it: that way back is closed. */
    private void byHand(UUID reading) {
        jdbc.sql("update file_reading_message set rows_before = null where reading_id = :r and rows_before is not null").param("r", reading).update();
    }

    // ---- the person's own edits ---------------------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> edit(AccessContext ctx, UUID reading, String ref, RowEdit in) {
        Reading r = lock(ctx, reading);
        List<Row> rows = r.rows();
        apply(ctx, row(rows, ref), in, rows);
        match(ctx, rows);
        write(reading, rows, r.next());
        byHand(reading);
        return view(ctx, reading);
    }

    /** One change to many rows: the kind, the shape, the upper site, left out or brought back. A saved row stays as it is. */
    @Transactional
    public Map<String, Object> editMany(AccessContext ctx, UUID reading, List<String> refs, RowEdit in) {
        Reading r = lock(ctx, reading);
        List<Row> rows = r.rows();
        Set<String> chosen = new HashSet<>(refs == null ? List.of() : refs);
        List<Row> on = rows.stream().filter(x -> chosen.contains(x.ref) && !"SAVED".equals(x.state)).toList();
        if (on.isEmpty() || in == null || in.name() != null || in.points() != null) {
            throw ApiException.validation("حدد صفوفاً لم تُحفظ.");
        }
        for (Row x : on) {
            // an upper site named for all of them is not put under itself, nor a drawn boundary turned into a circle
            if (x.ref.equals(in.parent()) || in.shape() != null && x.points.size() > 1) {
                continue;
            }
            apply(ctx, x, in, rows);
        }
        match(ctx, rows);
        write(reading, rows, r.next());
        byHand(reading);
        return view(ctx, reading);
    }

    /** What a place given as one point becomes: the point alone, or a circle of this radius round it. Rows with a shape of their own keep it. */
    @Transactional
    public Map<String, Object> pointShape(AccessContext ctx, UUID reading, Double radius) {
        Reading r = lock(ctx, reading);
        Double m = radius == null ? null : radius(radius);
        Integer most = largestCircle();
        if (m != null && most != null && m > most) {
            throw ApiException.validation("أكبر دائرة تسمح بها سياسة التمركز لحدود الموقع نصف قطرها " + most + " متر.");
        }
        List<Row> rows = r.rows();
        rows.stream().filter(x -> "OPEN".equals(x.state)).forEach(x -> circle(x, m));
        jdbc.sql("update file_reading set point_radius = :m where id = :r").param("m", m, java.sql.Types.DOUBLE).param("r", reading).update();
        write(reading, rows, r.next());
        byHand(reading);
        return view(ctx, reading);
    }

    /** The radius whose circle is as large as the policy lets a site be; null without a policy, or when the ground may allow more. */
    private Integer largestCircle() {
        return policies.inForce(clock.instant()).map(p -> p.values()).filter(p -> p.footprintTerrainExtra() == null)
                .map(p -> (int) Math.min(25_000, Math.floor(Math.sqrt(p.maxFootprintAreaM2() / Math.PI)))).orElse(null);
    }

    private static double radius(double v) {
        if (!(v >= 10 && v <= 25_000)) {
            throw ApiException.validation("نصف القطر بين 10 و25000 متر.");
        }
        return v;
    }

    @Transactional
    public Map<String, Object> add(AccessContext ctx, UUID reading, RowEdit in) {
        Reading r = lock(ctx, reading);
        List<Row> rows = r.rows();
        if (rows.size() >= MAX_ROWS) {
            throw ApiException.validation("بلغت القراءة " + MAX_ROWS + " صف.");
        }
        Row x = new Row();
        x.ref = "R" + r.next();
        x.evidence = "أضافه المستخدم";
        rows.add(x);
        apply(ctx, x, in, rows);
        match(ctx, rows);
        write(reading, rows, r.next() + 1);
        byHand(reading);
        return view(ctx, reading);
    }

    /** «افصل النقاط»: each point of the row becomes its own row, for places the file listed together. */
    @Transactional
    public Map<String, Object> split(AccessContext ctx, UUID reading, String ref) {
        Reading r = lock(ctx, reading);
        List<Row> rows = r.rows();
        Row x = row(rows, ref);
        if (x.points.size() < 2) {
            throw ApiException.validation("في هذا الصف نقطة واحدة.");
        }
        int next = r.next(), at = rows.indexOf(x), n = 1;
        List<Row.Spot> points = x.points;
        for (Row.Spot p : points) {
            Row y = n == 1 ? x : json.read(json.write(x), Row.class);
            if (n > 1) {
                y.ref = "R" + next++;
                rows.add(at + n - 1, y);
            }
            y.points = new ArrayList<>(List.of(p));
            y.shape = "POINT";
            n++;
        }
        String base = x.name;
        for (int i = 0; i < points.size() && !base.isBlank(); i++) {
            rows.get(at + i).name = base + " " + (i + 1);
        }
        write(reading, rows, next);
        byHand(reading);
        return view(ctx, reading);
    }

    private static Row row(List<Row> rows, String ref) {
        Row x = rows.stream().filter(y -> y.ref.equals(ref)).findFirst().orElseThrow(ApiException::notFound);
        if ("SAVED".equals(x.state)) {
            throw ApiException.validation("حُفظ هذا الموقع؛ يُعدّل من شاشة المواقع.");
        }
        return x;
    }

    private void apply(AccessContext ctx, Row x, RowEdit in, List<Row> rows) {
        if (in == null) {
            return;
        }
        x.touched = true;
        if (in.name() != null) {
            x.name = cut(in.name(), 160);
        }
        if (in.siteKind() != null) {
            x.siteKind = cut(in.siteKind(), 60);
        }
        if (in.notes() != null) {
            x.notes = in.notes().isBlank() ? null : cut(in.notes(), 500);
        }
        if (in.parent() != null) {
            x.parentText = null;
            x.parentRef = null;
            x.parentSiteId = null;
            x.parentName = null;
            String p = in.parent().strip();
            if (p.matches("R\\d+")) {
                if (p.equals(x.ref)) {
                    throw ApiException.validation("لا يتبع الموقع نفسه.");
                }
                x.parentRef = rows.stream().filter(y -> y.ref.equals(p)).findFirst().orElseThrow(ApiException::notFound).ref;
            } else if (!p.isEmpty()) {
                x.parentSiteId = uuid(p).toString();
                x.parentName = sites.list(ctx).stream().filter(y -> y.id().equals(p)).map(SiteService.SiteView::name).findFirst().orElseThrow(ApiException::notFound);
            }
        }
        if (in.type() != null) {
            x.type = PlaceReader.type(in.type());
            if (Row.MAIN.equals(x.type)) {
                x.parentText = null;
                x.parentRef = null;
                x.parentSiteId = null;
                x.parentName = null;
            }
        }
        if (in.unitIds() != null) {
            List<Row.Unit> units = new ArrayList<>();
            for (String id : new LinkedHashSet<>(in.unitIds())) {
                Row.Unit u = x.units.stream().filter(y -> id.equals(y.id)).findFirst().orElseGet(Row.Unit::new);
                u.id = uuid(id).toString();
                u.name = jdbc.sql("select name from organization where id = :id and status = 'ACTIVE'").param("id", UUID.fromString(u.id)).query(String.class).optional()
                        .orElseThrow(ApiException::notFound);
                u.options = new ArrayList<>();
                units.add(u);
            }
            x.units = units;
        }
        if (in.points() != null) {
            List<Row.Spot> old = x.points, now = new ArrayList<>();
            for (String raw : in.points()) {
                if (raw != null && !raw.isBlank()) {
                    now.add(old.stream().filter(p -> raw.strip().equals(p.raw)).findFirst().orElseGet(() -> Row.Spot.read(cut(raw, 200), "PERSON")));
                }
            }
            if (now.size() > 200) {
                throw ApiException.validation("في الموقع 200 نقطة على الأكثر.");
            }
            if (old.size() != now.size() && in.shape() == null && (now.size() >= 3 || !Set.of("RECT", "CIRCLE").contains(x.shape))) {
                x.shape = now.size() >= 3 ? "POLYGON" : "POINT";
            }
            x.points = now;
        }
        if (in.shape() != null && Set.of("POINT", "POLYGON", "RECT", "CIRCLE").contains(in.shape())) {
            x.shape = in.shape();
            x.shapeSet = true;
        }
        if (in.width() != null) {
            x.width = size(in.width());
        }
        if (in.length() != null) {
            x.length = size(in.length());
        }
        if (in.radius() != null) {
            x.radius = radius(in.radius());
        }
        if (in.checked() != null) {
            x.checked = in.checked();
        }
        if (in.excluded() != null) {
            x.state = in.excluded() ? "EXCLUDED" : "OPEN";
        }
    }

    private static Double size(double v) {
        if (!(v >= 1 && v <= 50_000)) {
            throw ApiException.validation("الطول والعرض بين 1 و50000 متر.");
        }
        return v;
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("معرف غير صالح.");
        }
    }

    private static String cut(String s, int max) {
        String t = s.replaceAll("\\s+", " ").strip();
        return t.length() > max ? t.substring(0, max) : t;
    }

    /**
     * Ties what the file calls things to what is registered: a name that is one unit's or one site's exactly is matched; any
     * other shows the closest names to choose from. Nothing is created and nothing is chosen on a likeness.
     */
    private void match(AccessContext ctx, List<Row> rows) {
        List<Row.Option> units = null;
        Map<String, List<Row.Option>> byName = new HashMap<>(), sites = new HashMap<>(), found = new HashMap<>();
        Map<String, List<Row>> up = null;
        for (Row r : rows) {
            for (Row.Unit u : r.units) {
                if (u.id != null || u.text == null || u.looked) {
                    continue;
                }
                if (units == null) {
                    units = jdbc.sql("select o.id, o.name, p.name as under from organization o left join organization p on p.id = o.parent_id where o.status = 'ACTIVE' order by o.name")
                            .query((rs, n) -> new Row.Option(rs.getString("id"), rs.getString("name"), rs.getString("under"))).list();
                    units.forEach(o -> byName.computeIfAbsent(Names.level(o.name()), k -> new ArrayList<>()).add(o));
                }
                u.looked = true;
                List<Row.Option> same = byName.getOrDefault(Names.level(u.text), List.of()), all = units;
                if (same.size() == 1) {
                    u.id = same.get(0).id();
                    u.name = same.get(0).name();
                } else {
                    // only units this person may set up a site for: a likeness must not list what they do not see
                    u.options = new ArrayList<>(found.computeIfAbsent(Names.level(u.text), k -> (same.isEmpty() ? Names.closest(u.text, all, 40) : same).stream()
                            .filter(o -> access.allows(ctx, UUID.fromString(o.id()))).limit(5).toList()));
                }
            }
            if (!Row.SUB.equals(r.type) || r.parentRef != null || r.parentSiteId != null || r.parentText == null) {
                continue;
            }
            if (up == null) {
                Map<String, List<Row>> m = new HashMap<>();
                rows.stream().filter(x -> x.site() && !"EXCLUDED".equals(x.state) && !x.name.isBlank()).forEach(x -> m.computeIfAbsent(Names.level(x.name), k -> new ArrayList<>()).add(x));
                this.sites.list(ctx).forEach(x -> sites.computeIfAbsent(Names.level(x.name()), k -> new ArrayList<>()).add(new Row.Option(x.id(), x.name(), null)));
                up = m;
            }
            String want = Names.level(r.parentText);
            List<Row> above = up.getOrDefault(want, List.of()).stream().filter(x -> x != r).toList();
            List<Row.Option> known = sites.getOrDefault(want, List.of());
            // two files may each have their own «المعسكر الرئيسي»: the one of the same file is meant
            List<Row> own = above.stream().filter(x -> r.fileId != null && r.fileId.equals(x.fileId)).toList();
            if (above.size() == 1 || own.size() == 1) {
                r.parentRef = (own.size() == 1 ? own : above).get(0).ref;
            } else if (above.isEmpty() && known.size() == 1) {
                r.parentSiteId = known.get(0).id();
                r.parentName = known.get(0).name();
            }
        }
    }

    // ---- saving -------------------------------------------------------------------------------------------------------------

    /**
     * The chosen rows, each through the save of «موقع جديد» and in a transaction of its own: an upper site before the ones
     * under it, a unit's two deployment areas with the site it is stationed in. One refused row does not undo the others.
     */
    public Map<String, Object> save(AccessContext ctx, UUID reading, List<String> refs, String why) {
        String reason = why == null ? "" : why.strip();
        if (reason.length() < 5) {
            throw ApiException.validation("اكتب سبب التسجيل (5 أحرف على الأقل).");
        }
        Reading r = tx.execute(s -> lock(ctx, reading));
        Set<String> chosen = new LinkedHashSet<>(refs == null ? List.of() : refs);
        List<Row> todo = new ArrayList<>(r.rows().stream().filter(x -> chosen.contains(x.ref) && "OPEN".equals(x.state)).toList());
        if (todo.isEmpty()) {
            throw ApiException.validation("اختر صفاً واحداً على الأقل.");
        }
        Map<String, String> refused = new LinkedHashMap<>();
        Map<String, List<String>> done = new LinkedHashMap<>();
        boolean admin = SiteSetupService.admin(ctx);
        Map<String, Row> all = new HashMap<>();
        r.rows().forEach(x -> all.put(x.ref, x));
        for (Row x : todo) {
            List<String> p = problems(x, all, admin);
            if (!p.isEmpty()) {
                refused.put(x.ref, p.get(0));
            }
        }
        List<Row> sites = new ArrayList<>(todo.stream().filter(x -> x.site() && !refused.containsKey(x.ref)).toList());
        List<Row> areas = todo.stream().filter(x -> !x.site() && !refused.containsKey(x.ref)).toList();
        Set<String> taken = new HashSet<>();
        for (boolean moved = true; moved && !sites.isEmpty();) {
            moved = false;
            for (Row x : List.copyOf(sites)) {
                Row up = x.parentRef == null ? null : all.get(x.parentRef);
                if (up != null && !"SAVED".equals(up.state)) {
                    if (!sites.contains(up)) {
                        refused.put(x.ref, "يتبع «" + up.name + "» ولم يُحفظ بعد؛ اختره معه أو احفظه قبله.");
                        sites.remove(x);
                        moved = true;
                    }
                    continue;
                }
                sites.remove(x);
                moved = true;
                List<Row> mine = areas.stream().filter(a -> x.units.stream().anyMatch(u -> u.id.equals(a.units.get(0).id))).toList();
                try {
                    Map<String, Object> made = setup.setup(ctx, input(x, up, mine, reason), "file-" + reading + "-" + x.ref);
                    SiteService.SiteView site = (SiteService.SiteView) made.get("site");
                    x.siteId = site.id();
                    x.siteCode = site.code();
                    x.state = "SAVED";
                    done.put(x.ref, List.of(site.id()));
                    mine.forEach(a -> {
                        a.state = "SAVED";
                        a.siteId = site.id();
                        a.siteCode = site.code();
                        taken.add(a.ref);
                        done.put(a.ref, List.of(site.id()));
                    });
                    // written at once: a later row's failure, or a lost connection, never forgets what was registered
                    keep(ctx, reading, List.copyOf(concat(x, mine)), UUID.fromString(site.id()));
                } catch (ApiException e) {
                    refused.put(x.ref, e.getMessage());
                    mine.forEach(a -> refused.put(a.ref, "لم يُحفظ موقع وحدتها «" + x.name + "»."));
                    mine.forEach(a -> taken.add(a.ref));
                }
            }
        }
        sites.forEach(x -> refused.put(x.ref, "المواقع يتبع بعضها بعضاً في حلقة؛ اجعل أحدها رئيسياً."));
        areas.stream().filter(a -> !taken.contains(a.ref) && !refused.containsKey(a.ref))
                .forEach(a -> refused.put(a.ref, "تُحفظ منطقة الانتشار مع الموقع الذي تتمركز فيه وحدتها: اختره معها. إن كانت الوحدة متمركزة من قبل فاطلب المنطقة من «طلب مناطق انتشار»."));
        Map<String, Object> m = view(ctx, reading);
        m.put("saved", done.size());
        m.put("refused", refused);
        return m;
    }

    private static List<Row> concat(Row x, List<Row> more) {
        List<Row> out = new ArrayList<>(List.of(x));
        out.addAll(more);
        return out;
    }

    private void keep(AccessContext ctx, UUID reading, List<Row> saved, UUID site) {
        tx.executeWithoutResult(s -> {
            Reading r = load(reading, true);
            List<Row> rows = r.rows();
            Map<String, Row> by = new HashMap<>();
            saved.forEach(x -> by.put(x.ref, x));
            rows.replaceAll(x -> by.getOrDefault(x.ref, x));
            write(reading, rows, r.next());
            Set<String> ids = new LinkedHashSet<>(), names = new LinkedHashSet<>();
            saved.forEach(x -> {
                if (x.fileId != null) {
                    ids.add(x.fileId);
                    names.add(x.file);
                }
                ids.addAll(x.also);
            });
            ids.forEach(f -> jdbc.sql("""
                    insert into site_source_file(site_id, file_id, saved_by, saved_at)
                    select :s, id, :me, :now from file_reading_file where id = :f and reading_id = :r on conflict do nothing""")
                    .param("s", site).param("f", UUID.fromString(f)).param("r", reading).param("me", ctx.personId()).param("now", Db.ts(clock.instant())).update());
            audit.recordAs(ctx.actor(), "FILE_READING_SAVED", "SITE", site.toString(), saved.get(0).name,
                    Map.of("reading", reading.toString(), "rows", saved.stream().map(x -> x.ref).toList(), "files", List.copyOf(names)), null);
        });
    }

    private SiteSetupService.SetupInput input(Row x, Row up, List<Row> areas, String reason) {
        Map<String, Object> shape = polygon(x);
        double lat, lng;
        if ("POLYGON".equals(x.shape)) {
            double[] c = centre(x.points);
            lat = c[0];
            lng = c[1];
        } else {
            lat = x.points.get(0).lat;
            lng = x.points.get(0).lng;
        }
        List<SiteSetupService.UnitInput> units = new ArrayList<>();
        for (Row.Unit u : x.units) {
            units.add(new SiteSetupService.UnitInput(UUID.fromString(u.id), area(areas, u.id, Row.PRIMARY), area(areas, u.id, Row.ALTERNATIVE)));
        }
        String parent = up != null ? up.siteId : x.parentSiteId;
        SiteService.SiteInput site = new SiteService.SiteInput("", x.name, x.siteKind.isBlank() ? "موقع" : x.siteKind, parent,
                x.units.isEmpty() ? null : x.units.get(0).id, null, new SiteService.Location(lat, lng), notes(x), reason, null);
        BoundaryService.SaveInput boundary = shape == null ? null : new BoundaryService.SaveInput(shape, "EPSG:4326", 0, reason, "COORDINATES");
        return new SiteSetupService.SetupInput(site, boundary, units, reason, x.file == null ? null : "من ملف: " + x.file, null);
    }

    /** A circle is a size somebody chose round a point: the site says so, and nobody takes it for a surveyed boundary. */
    private static String notes(Row x) {
        if (!"CIRCLE".equals(x.shape)) {
            return x.notes;
        }
        String c = "الحدود دائرة نصف قطرها " + Math.round(x.radius) + " متر حول النقطة، وليست حدوداً مرسومة.";
        return x.notes == null ? c : x.notes + "\n" + c;
    }

    private static Map<String, Object> area(List<Row> areas, String unit, String type) {
        return areas.stream().filter(a -> a.type.equals(type) && a.units.get(0).id.equals(unit)).findFirst().map(FileReadings::polygon).orElse(null);
    }

    /** The outline the row describes, longitude first and closed; null for a single point. */
    static Map<String, Object> polygon(Row x) {
        List<List<Double>> ring = new ArrayList<>();
        if ("RECT".equals(x.shape) && x.width != null && x.length != null) {
            double lat = x.points.get(0).lat, lng = x.points.get(0).lng;
            double dy = x.length / 2 / 111_132.0, dx = x.width / 2 / (111_320.0 * Math.cos(Math.toRadians(lat)));
            for (int[] c : new int[][]{{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}) {
                ring.add(List.of(lng + c[0] * dx, lat + c[1] * dy));
            }
        } else if ("CIRCLE".equals(x.shape) && x.radius != null) {
            double lat = x.points.get(0).lat, lng = x.points.get(0).lng, k = 111_320.0 * Math.cos(Math.toRadians(lat));
            for (int i = 0; i < 48; i++) {
                double a = 2 * Math.PI * i / 48;
                ring.add(List.of(lng + x.radius * Math.cos(a) / k, lat + x.radius * Math.sin(a) / 111_132.0));
            }
        } else if ("POLYGON".equals(x.shape) && x.points.size() >= 3) {
            x.points.forEach(p -> ring.add(List.of(p.lng, p.lat)));
            if (ring.get(0).equals(ring.get(ring.size() - 1))) {
                ring.remove(ring.size() - 1);
            }
        } else {
            return null;
        }
        ring.add(ring.get(0));
        return Map.of("type", "Polygon", "coordinates", List.of(ring));
    }

    /** The outline's own centre of area; the average of its corners when it encloses none. */
    static double[] centre(List<Row.Spot> p) {
        double a = 0, x = 0, y = 0, x0 = p.get(0).lng, y0 = p.get(0).lat;
        for (int i = 0; i < p.size(); i++) {
            Row.Spot q = p.get(i), n = p.get((i + 1) % p.size());
            double c = (q.lng - x0) * (n.lat - y0) - (n.lng - x0) * (q.lat - y0);
            a += c;
            x += (q.lng - x0 + n.lng - x0) * c;
            y += (q.lat - y0 + n.lat - y0) * c;
        }
        if (Math.abs(a) < 1e-14) {
            return new double[]{p.stream().mapToDouble(q -> q.lat).average().orElse(0), p.stream().mapToDouble(q -> q.lng).average().orElse(0)};
        }
        return new double[]{y0 + y / (3 * a), x0 + x / (3 * a)};
    }

    /** Why a row cannot be saved yet, in the order to solve it. The save itself then checks the ground, the unit and the rights. */
    static List<String> problems(Row x, Map<String, Row> all, boolean admin) {
        List<String> out = new ArrayList<>();
        if (x.name.isBlank()) {
            out.add("اكتب اسم الموقع.");
        }
        if (x.points.isEmpty()) {
            out.add("لا إحداثي لهذا الموقع في الملف: اكتبه، أو حدده على الخريطة أو على صورته.");
        }
        for (Row.Spot p : x.points) {
            if (p.problem == null) {
                continue;
            }
            out.add(switch (p.problem) {
                case "SWAPPED" -> "«" + p.raw + "»: خارج الدولة كما كُتب، ويبدو أن خط الطول كُتب قبل خط العرض. اختر المقصود.";
                case "NO_ZONE" -> "«" + p.raw + "»: إحداثي UTM بلا رقم النطاق. اختر النطاق 39 أو 40.";
                case "OUTSIDE" -> "«" + p.raw + "»: خارج حدود الدولة. صحّحه.";
                default -> "«" + p.raw + "»: لم يُفهم هذا الإحداثي. اكتبه من جديد.";
            });
        }
        if ("CIRCLE".equals(x.shape) && x.radius == null) {
            out.add("اكتب نصف قطر الدائرة بالمتر.");
        }
        if (x.points.size() > 1 && Set.of("RECT", "CIRCLE").contains(x.shape)) {
            out.add("الدائرة والمستطيل حول نقطة واحدة، وفي الصف " + x.points.size() + ". أبقِ المركز وحده أو اجعلها حدوداً.");
        }
        if (x.points.size() == 2 && !Set.of("RECT", "CIRCLE").contains(x.shape)) {
            out.add("نقطتان في صف واحد: احذف إحداهما، أو افصلهما في صفين.");
        }
        if ("POLYGON".equals(x.shape) && x.points.size() < 3 && x.points.size() != 2) {
            out.add("الحدود تحتاج إلى ثلاث نقاط على الأقل.");
        }
        if ("RECT".equals(x.shape) && (x.width == null || x.length == null)) {
            out.add("اكتب طول المنطقة وعرضها بالمتر.");
        }
        if (Row.SUB.equals(x.type)) {
            if (x.parentRef == null && x.parentSiteId == null) {
                out.add(x.parentText == null ? "اختر الموقع الذي يتبعه." : "يتبع «" + x.parentText + "» ولم يُعرف بين الصفوف ولا المواقع المسجلة. اختره.");
            } else if (x.parentRef != null && (!all.containsKey(x.parentRef) || "EXCLUDED".equals(all.get(x.parentRef).state))) {
                out.add("الموقع الذي يتبعه مستبعد. اختر غيره.");
            }
        }
        for (Row.Unit u : x.units) {
            if (u.id == null) {
                boolean many = u.options.stream().filter(o -> Names.level(o.name()).equals(Names.level(u.text))).count() > 1;
                out.add("الوحدة «" + u.text + "» " + (many ? "اسم لأكثر من وحدة. اختر المقصودة." : "لم تُعرف بهذا الاسم. اختر المقصودة أو احذفها."));
            }
        }
        if (!x.site()) {
            if (x.units.size() != 1) {
                out.add("اختر الوحدة صاحبة منطقة الانتشار.");
            }
            if ("POINT".equals(x.shape) && !x.points.isEmpty()) {
                out.add("لمنطقة الانتشار نقطة فقط: اختر لها دائرة أو مستطيلاً، أو اكتب نقاط حدودها.");
            }
        } else if (x.units.isEmpty() && !admin) {
            out.add("اختر الوحدة التي تتمركز في الموقع.");
        }
        if (x.fromPicture && !x.checked) {
            out.add("قُرئ من صورة: قارنه بالصورة ثم أكّد أنك راجعته.");
        }
        return out;
    }

    // ---- what is shown --------------------------------------------------------------------------------------------------------

    public Map<String, Object> view(AccessContext ctx, UUID reading) {
        Reading r = mine(ctx, reading);
        boolean admin = SiteSetupService.admin(ctx);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id().toString());
        m.put("title", r.title());
        m.put("state", r.state());
        m.put("progress", r.progress());
        m.put("problem", r.problem());
        m.put("server", r.server());
        m.put("version", r.version());
        m.put("pointRadius", r.pointRadius());
        m.put("largestCircle", largestCircle());
        m.put("updatedAt", r.updatedAt().toString());
        m.put("files", jdbc.sql("select id, file_name, file_kind, size_bytes, contents::text as contents, notes::text as notes, read_at, reading_since, error, found from file_reading_file where reading_id = :r order by added_at, id")
                .param("r", reading).query((rs, n) -> {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("id", rs.getString("id"));
                    f.put("name", rs.getString("file_name"));
                    f.put("kind", rs.getString("file_kind"));
                    f.put("size", rs.getLong("size_bytes"));
                    state(rs, f);
                    f.put("notes", json.list(json.read(rs.getString("notes"), List.class)));
                    f.put("pages", Arrays.asList(json.read(rs.getString("contents"), Listed[].class)));
                    return f;
                }).list());
        Map<String, Row> all = new HashMap<>();
        r.rows().forEach(x -> all.put(x.ref, x));
        Set<String> registered = new HashSet<>();
        if (r.rows().stream().anyMatch(x -> "OPEN".equals(x.state) && x.site())) {
            jdbc.sql("select name from site where status = 'ACTIVE'").query(String.class).list().forEach(n -> registered.add(Names.level(n)));
        }
        m.put("rows", r.rows().stream().map(x -> {
            Map<String, Object> v = json.map((Object) x);
            boolean open = "OPEN".equals(x.state);
            v.put("problems", open ? problems(x, all, admin) : List.of());
            // yes or no only: the other site may be outside this person's reach
            v.put("sameName", open && x.site() && registered.contains(Names.level(x.name)));
            v.put("outline", x.points.stream().allMatch(Row.Spot::sound) && !x.points.isEmpty() ? polygon(x) : null);
            return v;
        }).toList());
        m.put("messages", jdbc.sql("select id, who, body, changes::text as changes, rows_before is not null and undone_at is null as undo, undone_at, at from file_reading_message where reading_id = :r order by id")
                .param("r", reading).query((rs, n) -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("id", rs.getLong("id"));
                    x.put("who", rs.getString("who"));
                    x.put("body", rs.getString("body"));
                    x.put("changes", json.list(json.read(rs.getString("changes"), List.class)));
                    x.put("canUndo", rs.getBoolean("undo"));
                    x.put("undone", rs.getObject("undone_at") != null);
                    x.put("at", Db.iso(rs, "at"));
                    return x;
                }).list());
        return m;
    }

    /** The words of one page, to read beside the rows. */
    public Map<String, Object> page(AccessContext ctx, UUID reading, UUID file, int page) {
        return Map.of("text", stored(ctx, reading, file, page).text());
    }

    public byte[] picture(AccessContext ctx, UUID reading, UUID file, int page, int n) {
        StoredPage p = stored(ctx, reading, file, page);
        if (n < 0 || n >= p.pictures().size()) {
            throw ApiException.notFound();
        }
        return store.read(p.pictures().get(n));
    }

    private StoredPage stored(AccessContext ctx, UUID reading, UUID file, int page) {
        mine(ctx, reading);
        List<StoredPage> p = pages(jdbc.sql("select pages::text from file_reading_file where id = :f and reading_id = :r").param("f", file).param("r", reading)
                .query(String.class).optional().orElseThrow(ApiException::notFound));
        if (page < 0 || page >= p.size()) {
            throw ApiException.notFound();
        }
        return p.get(page);
    }

    /** The files a registered site came from: for their author and the setup administrator, since a file may name other places. */
    public List<Map<String, Object>> sources(AccessContext ctx, UUID site) {
        return jdbc.sql("""
                select f.id, f.file_name, f.size_bytes, s.saved_at, p.display_name
                  from site_source_file s join file_reading_file f on f.id = s.file_id join file_reading r on r.id = f.reading_id join person p on p.id = s.saved_by
                 where s.site_id = :s and (:admin or r.created_by = :me) order by s.saved_at""")
                .param("s", site).param("admin", SiteSetupService.admin(ctx)).param("me", ctx.personId()).query((rs, n) -> {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("id", rs.getString("id"));
                    f.put("name", rs.getString("file_name"));
                    f.put("size", rs.getLong("size_bytes"));
                    f.put("savedAt", Db.iso(rs, "saved_at"));
                    f.put("savedBy", rs.getString("display_name"));
                    return f;
                }).list();
    }

    @Transactional
    public Download original(AccessContext ctx, UUID file) {
        Map<String, Object> f = jdbc.sql("select f.file_name, f.storage_key, f.reading_id, r.created_by from file_reading_file f join file_reading r on r.id = f.reading_id where f.id = :f")
                .param("f", file).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
        boolean admin = SiteSetupService.admin(ctx)
                && jdbc.sql("select count(*) from site_source_file where file_id = :f").param("f", file).query(Integer.class).single() > 0;
        if (!ctx.personId().equals(f.get("created_by")) && !admin) {
            throw ApiException.notFound();
        }
        audit.recordAs(ctx.actor(), "FILE_READING_FILE_DOWNLOADED", "FILE_READING", f.get("reading_id").toString(), (String) f.get("file_name"), Map.of("file", file.toString()), null);
        return new Download((String) f.get("file_name"), store.read((String) f.get("storage_key")));
    }

    // ---- storage ----------------------------------------------------------------------------------------------------------------

    private Reading mine(AccessContext ctx, UUID id) {
        require(ctx);
        Reading r = load(id, false);
        if (!ctx.personId().toString().equals(r.owner())) {
            throw ApiException.notFound();
        }
        return r;
    }

    private Reading lock(AccessContext ctx, UUID id) {
        require(ctx);
        Reading r = load(id, true);
        if (!ctx.personId().toString().equals(r.owner())) {
            throw ApiException.notFound();
        }
        return r;
    }

    /** The conversation, its undo and a deletion wait for the end; the rows themselves are open while other files are read. */
    private static Reading idle(Reading r) {
        if ("READING".equals(r.state())) {
            throw ApiException.validation("القراءة جارية؛ انتظر انتهاءها أو أوقفها.");
        }
        return r;
    }

    private Reading load(UUID id, boolean lock) {
        return jdbc.sql("select *, read_rows::text as rows_text from file_reading where id = :id" + (lock ? " for update" : "")).param("id", id)
                .query((rs, n) -> new Reading(id, rs.getString("title"), rs.getString("state"), rs.getString("progress"), rs.getString("problem"), rs.getString("server"),
                        rs.getString("model"), rows(rs.getString("rows_text")), rs.getInt("next_row"), rs.getInt("version"), Db.instant(rs, "created_at"),
                        Db.instant(rs, "updated_at"), rs.getString("created_by"), rs.getObject("point_radius", Double.class)))
                .optional().orElseThrow(ApiException::notFound);
    }

    private List<Row> rows(String s) {
        return new ArrayList<>(Arrays.asList(json.read(s, Row[].class)));
    }

    private List<StoredPage> pages(String s) {
        return Arrays.asList(json.read(s, StoredPage[].class));
    }

    private void write(UUID id, List<Row> rows, int next) {
        jdbc.sql("update file_reading set read_rows = cast(:rows as jsonb), next_row = :n, version = version + 1, updated_at = :now, state = case when state = 'READING' then state else 'READY' end where id = :id")
                .param("rows", json.write(rows)).param("n", next).param("now", Db.ts(clock.instant())).param("id", id).update();
    }

    private void touch(UUID id, Instant now) {
        jdbc.sql("update file_reading set updated_at = :now where id = :id").param("now", Db.ts(now)).param("id", id).update();
    }

    private void say(UUID reading, String who, String body, List<String> changes, String before) {
        jdbc.sql("insert into file_reading_message(reading_id, who, body, changes, rows_before, at) values (:r, :w, :b, cast(:c as jsonb), cast(:before as jsonb), now())")
                .param("r", reading).param("w", who).param("b", body).param("c", json.write(changes)).param("before", before).update();
    }

    /** Reads what a multipart part holds, with the failure in words. */
    static byte[] bytes(org.springframework.web.multipart.MultipartFile f) {
        try {
            return f.getBytes();
        } catch (IOException e) {
            throw ApiException.validation("انقطع رفع الملف؛ أعد المحاولة.");
        }
    }
}
