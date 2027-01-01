package ae.mover.security;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import ae.mover.audit.AuditService;
import ae.mover.common.Db;

/**
 * One employment context for a person (ADR-068; LDAP first-login specification §2-5, 25, 26): who they are and where they work,
 * from ONE source at a time. The rule lives here and nowhere else.
 *
 * <ul>
 *   <li><b>Oracle</b> (Mode B) while an HR source is enabled and has a published snapshot: rank, position and the unit come from
 *       the published HR record and the HR posting (affiliation). The directory still proves who signs in; where it disagrees
 *       on the Unit ID, Oracle wins and the disagreement is audited once per change ({@code IDENTITY_ORG_SOURCE_MISMATCH}).
 *       A temporarily unreachable or stale Oracle never hands the decision back to the directory: the sign-in rules of
 *       ADR-065 refuse instead (fail closed).</li>
 *   <li><b>The directory</b> (Mode A) otherwise: what the directory stated at the latest sign-in ({@code person_directory_profile}).
 *       Its Unit ID is joined to the ONE active TMRKZ unit whose {@code source_external_id} equals it — never by name, and no
 *       unit is ever created. A Unit ID TMRKZ does not hold leaves the person signed in with no unit and the page says
 *       «تم التحقق من هويتك، لكن وحدتك التنظيمية غير مهيأة في النظام» (an access request is refused until the unit exists).</li>
 * </ul>
 * The main unit is known by HR's number for it, or by its NAME as the directory states it; the directory's two units, main and
 * sub, are what is compared, and nobody types a number for that (ADR-160). A directory that states the main unit and only the
 * NAME of the person's own unit (ADR-152, owner 30 Dec 2026) places the person in the one active unit of that name inside that main unit; when no single unit there has the name, in the main unit itself,
 * unless an earlier posting or a unit they were added to is known. A name is never looked for outside the main unit.
 * With either source, a person with no unit from it keeps the unit an access manager added them to («إضافة مستخدم», ADR-061);
 * with the directory and no Unit ID stated at all (attribute not configured), a posting kept from an earlier Oracle period
 * counts before that, as before this decision. A unit is structure, never a permission: nothing here grants anything.
 */
@Service
public class EmploymentContextResolver {

    /** The organisational source in force. */
    public enum Source { LDAP, ORACLE }

    /** Where the unit of a context comes from. */
    public enum UnitOrigin {
        /** the source in force: Oracle's posting, or the directory's Unit ID matched to an active TMRKZ unit */
        SOURCE,
        /** the directory states no Unit ID: an open posting kept from an earlier Oracle period */
        EARLIER_HR,
        /** the unit an access manager added the person to (ADR-061) */
        ADDED,
        NONE
    }

    /**
     * The normalised context. {@code unitExternalId}/{@code statedUnitName}: the Unit ID (and name) exactly as the source in
     * force states it; {@code unitOrgId}/{@code unitName}: the TMRKZ unit the person asks and is routed for, or null;
     * {@code unitConfigured} false: the source names a Unit ID that no active TMRKZ unit holds. {@code observedAt}: when the
     * source said it (the published snapshot, or the latest directory sign-in).
     */
    public record Context(UUID personId, String username, String employeeNo, String displayName, String rank, String position,
                          String unitExternalId, String statedUnitName, UUID unitOrgId, String unitName, boolean unitConfigured,
                          UnitOrigin unitOrigin, String mainUnitExternalId, String mainUnitName, Source source, Instant observedAt) {
    }

    /** Placeholder employee number of a directory person whose directory entry carries none (person.employee_no is required). */
    public static final String DIRECTORY_NUMBER_PREFIX = "DIR-";

    /** A number of our own making, never one a person carries: a first sign-in without one, a User ID, the first administrator. */
    public static boolean placeholder(String number) {
        return number != null && (number.startsWith(DIRECTORY_NUMBER_PREFIX) || number.startsWith("USER-") || number.startsWith("BOOTSTRAP-"));
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AuditService audit;
    private final org.springframework.beans.factory.ObjectProvider<ae.mover.hr.SeatRelease> seats;

    public EmploymentContextResolver(JdbcClient jdbc, Clock clock, AuditService audit,
                                     org.springframework.beans.factory.ObjectProvider<ae.mover.hr.SeatRelease> seats) {
        this.seats = seats;
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
    }

    /** ORACLE while an enabled HR source has a published snapshot; the directory before (and while HR is switched off). */
    public Source mode() {
        Boolean oracle = jdbc.sql("""
                select exists (select 1 from hr_source where enabled)
                   and exists (select 1 from hr_snapshot where status = 'PUBLISHED')""").query(Boolean.class).single();
        return Boolean.TRUE.equals(oracle) ? Source.ORACLE : Source.LDAP;
    }

    /** The ONE active TMRKZ unit holding this Unit ID, or null (none, or more than one): never by name, never created. */
    public UUID unitById(String unitId) {
        if (unitId == null || unitId.isBlank()) {
            return null;
        }
        List<UUID> ids = jdbc.sql("select id from organization where status = 'ACTIVE' and source_external_id = :x limit 2")
                .param("x", unitId.trim()).query(UUID.class).list();
        return ids.size() == 1 ? ids.get(0) : null;
    }

    /** {@link #normalizeArabic} in the database: the same letters folded, the same marks dropped. */
    private static final String NAME_KEY = "lower(btrim(regexp_replace(translate(%s, :from, :to), '\\s+', ' ', 'g')))";
    private static final String FOLD_TO = "\u0627\u0627\u0627\u0627\u064A\u0647";
    private static final String FOLD_FROM = "\u0623\u0625\u0622\u0671\u0649\u0629"
            + "\u064B\u064C\u064D\u064E\u064F\u0650\u0651\u0652\u0670\u0640\u200C\u200D\u200E\u200F";

    /** The active units of this name, wherever they are. */
    private List<UUID> named(String name) {
        if (normalizeArabic(name).isEmpty()) {
            return List.of();
        }
        return jdbc.sql("select id from organization where status = 'ACTIVE' and " + NAME_KEY.formatted("name") + " = " + NAME_KEY.formatted(":x"))
                .param("from", FOLD_FROM).param("to", FOLD_TO).param("x", name).query(UUID.class).list();
    }

    /**
     * The main unit the directory states (ADR-160): by the number HR gave it, otherwise by its name among the units marked main
     * (view {@code main_unit}: pulled with MAIN_UNIT_ID = ID, or marked here, as «تنقل»). Only when no main unit carries the name is
     * a unit not yet marked taken. Of several: the one the others lie under, or the only one that holds the stated sub-unit;
     * otherwise null, never a guess. A name no unit has as written is looked for among the marked ones within the margin of
     * {@link NearName}, and taken when only one is that near.
     */
    public UUID mainUnit(String number, String name, String subName) {
        UUID byNumber = unitById(number);
        if (byNumber != null) {
            return byNumber;
        }
        List<UUID> all = named(name);
        List<UUID> marked = all.stream().filter(this::isMain).toList();
        List<UUID> found = marked.isEmpty() ? all : marked;
        if (found.isEmpty()) {
            UUID near = normalizeArabic(name).isEmpty() ? null
                    : onlyNear(jdbc.sql("select o.id, o.name from organization o join main_unit mu on mu.organization_id = o.id where o.status = 'ACTIVE'")
                            .query().listOfRows(), name);
            return near != null ? near : knownByNumber(number);
        }
        if (found.size() == 1) {
            return found.get(0);
        }
        List<UUID> tops = found.stream().filter(u -> under(u).containsAll(found)).toList();
        if (tops.isEmpty()) {
            tops = found.stream().filter(u -> unitInMain(u, subName) != null).toList();
        }
        return tops.size() == 1 ? tops.get(0) : null;
    }

    /** The one unit this number was already stated with, when the name says nothing. */
    private UUID knownByNumber(String number) {
        if (number == null || number.isBlank()) {
            return null;
        }
        List<UUID> ids = jdbc.sql("select d.organization_id from unit_main_directory d join organization o on o.id = d.organization_id"
                + " where d.main_number = :n and o.status = 'ACTIVE' limit 2").param("n", number.trim()).query(UUID.class).list();
        return ids.size() == 1 ? ids.get(0) : null;
    }

    /**
     * The unit the directory states as this person's main unit is a main unit (owner, 31 Dec 2026; ADR-163): nobody marks it. It
     * is the unit of that number, or of that name as written; HR's word, where it has one, comes first (view {@code main_unit}).
     */
    private void learnMain(Map<String, Object> d) {
        UUID main = mainUnit(d);
        if (main == null) {
            return;
        }
        String number = text(d, "main_unit_external_id");
        String name = text(d, "main_unit_name");
        boolean marked = isMain(main);
        boolean sure = unitById(number) != null || normalizeArabic(orgName(main)).equals(normalizeArabic(name));
        if (!sure) {
            return; // only near, or by a number learned before: nothing new is learned from it
        }
        int changed = jdbc.sql("""
                insert into unit_main_directory(organization_id, main_number, main_name, seen_at) values (:o, :n, :name, :now)
                on conflict (organization_id) do update set main_number = coalesce(excluded.main_number, unit_main_directory.main_number),
                  main_name = coalesce(excluded.main_name, unit_main_directory.main_name), seen_at = excluded.seen_at
                where unit_main_directory.main_number is distinct from coalesce(excluded.main_number, unit_main_directory.main_number)
                   or unit_main_directory.main_name is distinct from coalesce(excluded.main_name, unit_main_directory.main_name)""")
                .param("o", main).param("n", number).param("name", name).param("now", Db.ts(clock.instant())).update();
        if (changed > 0 && !marked && isMain(main)) {
            audit.system("MAIN_UNIT_FROM_DIRECTORY", "ORGANIZATION", main.toString(), orgName(main), Map.of());
        }
    }

    private static UUID onlyNear(List<Map<String, Object>> units, String name) {
        List<UUID> near = units.stream().filter(o -> NearName.near((String) o.get("name"), name)).map(o -> (UUID) o.get("id")).toList();
        return near.size() == 1 ? near.get(0) : null;
    }

    /**
     * The directory's own words for the person's units when one of them was matched within the margin of error, not as written; null
     * otherwise. Shown to whoever reviews their request, and never a reason to end what they hold.
     */
    public String nearNames(UUID person) {
        if (mode() == Source.ORACLE && hrRow(person) != null) {
            return null;
        }
        return nearNames(profile(person));
    }

    private String nearNames(Map<String, Object> d) {
        if (d == null || unitById(text(d, "unit_external_id")) != null) {
            return null;
        }
        UUID main = mainUnit(d);
        if (main == null) {
            return null;
        }
        String mainName = unitById(text(d, "main_unit_external_id")) == null ? otherwise(main, text(d, "main_unit_name")) : null;
        UUID own = unitInMain(main, text(d, "unit_name"));
        String ownName = own == null ? null : otherwise(own, text(d, "unit_name"));
        return mainName == null ? ownName : ownName == null ? mainName : mainName + " — " + ownName;
    }

    /** The stated name when the unit's is written otherwise. */
    private String otherwise(UUID unit, String stated) {
        return normalizeArabic(orgName(unit)).equals(normalizeArabic(stated)) ? null : stated;
    }

    /** A unit of TMRKZ a stated value leads to, and by what: {@code NUMBER}, {@code NAME} as written, or {@code NEAR} (within the margin). */
    public record Matched(UUID id, String name, String by) {
    }

    /** One unit of the line above a person; {@code main}: the main unit, already known or as these values would make it. */
    public record Step(UUID id, String name, boolean main) {
    }

    /** @param line the unit the person would be placed in, then each one above it */
    public record Explained(Matched main, Matched unit, UUID placed, List<Step> line) {
    }

    /** Where values of the directory would place whoever carries them (ADR-164): the same rules as a sign-in; it writes nothing. */
    public Explained explain(String unitId, String unitName, String mainId, String mainName) {
        UUID main = mainUnit(mainId, mainName, unitName);
        UUID byId = unitById(unitId);
        UUID own = byId != null ? byId : unitInMain(main, unitName);
        UUID placed = own != null ? own : main;
        List<Step> line = placed == null ? List.of() : jdbc.sql("""
                with recursive up as (
                  select id, parent_id, name, 0 as depth from organization where id = :u
                  union all
                  select p.id, p.parent_id, p.name, up.depth + 1 from organization p join up on p.id = up.parent_id where up.depth < 64)
                select up.id, up.name, exists (select 1 from main_unit mu where mu.organization_id = up.id) as main from up order by up.depth""")
                .param("u", placed).query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    return new Step(id, rs.getString("name"), rs.getBoolean("main") || id.equals(main));
                }).list();
        return new Explained(matched(main, unitById(mainId) != null, mainName), matched(own, byId != null, unitName), placed, line);
    }

    private Matched matched(UUID unit, boolean byNumber, String stated) {
        return unit == null ? null : new Matched(unit, orgName(unit), byNumber ? "NUMBER" : otherwise(unit, stated) == null ? "NAME" : "NEAR");
    }

    private boolean isMain(UUID unit) {
        return jdbc.sql("select exists (select 1 from main_unit where organization_id = :u)").param("u", unit).query(Boolean.class).single();
    }

    private UUID mainUnit(Map<String, Object> d) {
        return mainUnit(text(d, "main_unit_external_id"), text(d, "main_unit_name"), text(d, "unit_name"));
    }

    /**
     * Whether the person serves in this unit «بالإنابة» (ADR-160): HR's posting for a person HR knows; otherwise the two units the
     * directory states are compared with this one. It is theirs when it is their sub-unit (or under it) or their main unit; when
     * the sub-unit is not found here, anything inside the main unit is. Null when the directory states nothing to compare: nobody
     * is said to be acting on a guess, and the unit they were added to is their unit.
     */
    public Boolean actingAt(UUID person, UUID org) {
        Source mode = mode();
        Map<String, Object> h = mode == Source.ORACLE ? hrRow(person) : null;
        if (h == null) {
            Map<String, Object> d = profile(person);
            UUID main = mainUnit(d);
            UUID own = unitById(text(d, "unit_external_id"));
            if (own == null) {
                own = unitInMain(main, text(d, "unit_name"));
            }
            if (own != null) {
                return !org.equals(main) && !branch(own).contains(org);
            }
            if (main != null) {
                return !branch(main).contains(org);
            }
            String mainName = text(d, "main_unit_name");
            if (mainName != null) {
                // their main unit is not held here (or several carry its name): the unit itself may still carry one of the two names
                return !named(text(d, "unit_name")).contains(org) && named(mainName).stream().noneMatch(u -> branch(u).contains(org));
            }
        }
        List<UUID> posted = jdbc.sql("select organization_id from affiliation where person_id = :p and valid_to is null")
                .param("p", person).query(UUID.class).list();
        return posted.isEmpty() ? null : !posted.contains(org);
    }

    /** «بالإنابة» on the units a person was added to, as their own unit is known now. A person HR knows is kept by the HR synchronisation. */
    private void markActing(UUID person) {
        if (mode() == Source.ORACLE && hrRow(person) != null) {
            return;
        }
        for (UUID org : jdbc.sql("select organization_id from unit_member where person_id = :p and ended_at is null").param("p", person)
                .query(UUID.class).list()) {
            Boolean acting = actingAt(person, org);
            if (acting != null) {
                jdbc.sql("update unit_member set acting = :a where person_id = :p and organization_id = :o and ended_at is null and acting <> :a")
                        .param("a", acting).param("p", person).param("o", org).update();
            }
        }
    }

    /** How a unit name matched: the ONE active unit (Arabic-normalized), or null, and how many names matched (0, 1, or 2+ ambiguous). */
    public record UnitNameMatch(UUID org, int count) {
    }

    /**
     * Units matched by NAME, Arabic-normalized (owner, 26 Nov 2026). Used only for an explicit connect, and only when no Unit ID is
     * stated or it matches no unit — sign-in placement stays Unit-ID only ({@link #unitById}). Never creates a unit; a name that
     * matches more than one active unit is ambiguous (count &gt; 1) and places none.
     */
    public UnitNameMatch matchUnitByName(String name) {
        String norm = normalizeArabic(name);
        if (norm.isEmpty()) {
            return new UnitNameMatch(null, 0);
        }
        UUID match = null;
        int count = 0;
        for (Map<String, Object> o : jdbc.sql("select id, name from organization where status = 'ACTIVE' and name is not null")
                .query().listOfRows()) {
            if (normalizeArabic((String) o.get("name")).equals(norm)) {
                count++;
                if (match == null) {
                    match = (UUID) o.get("id");
                }
            }
        }
        return new UnitNameMatch(count == 1 ? match : null, count);
    }

    /** Arabic name key: tashkeel, superscript alef and tatweel dropped; alef/yaa/taa-marbuta folded; bidi marks dropped; spaces collapsed; lower-cased. */
    static String normalizeArabic(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'ً' && c <= 'ْ') || c == 'ٰ' || c == 'ـ') {
                continue; // diacritics, superscript alef, tatweel
            }
            switch (c) {
                case 'أ', 'إ', 'آ', 'ٱ' -> b.append('ا'); // أ إ آ ٱ -> ا
                case 'ى' -> b.append('ي');                                // ى -> ي
                case 'ة' -> b.append('ه');                                // ة -> ه
                case '‌', '‍', '‎', '‏' -> { }                  // zero-width / bidi marks
                default -> b.append(Character.toLowerCase(c));
            }
        }
        return b.toString().replaceAll("\\s+", " ").trim();
    }

    /** The unit the person asks for and is routed by (access requests), or null. */
    public UUID unitOf(UUID person) {
        Source mode = mode();
        Map<String, Object> h = mode == Source.ORACLE ? hrRow(person) : null;
        // ADR-094: a person the directory admitted before HR confirmed them has no HR row yet; the directory's own attributes place them
        Map<String, Object> d = mode == Source.LDAP || h == null ? profile(person) : null;
        return placement(person, mode, d, h).org();
    }

    /**
     * Who a person is, in the words every screen shows (owner, 30 Dec 2026: the same data everywhere, requests included): number,
     * rank, position, main unit and unit, from the source in force. For display: it grants nothing and widens nobody's reach.
     */
    public Map<String, Object> who(UUID person) {
        Context c = of(person);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeNo", c.employeeNo());
        m.put("rank", c.rank());
        m.put("position", c.position());
        m.put("mainUnit", c.mainUnitName());
        m.put("unit", c.unitName() != null ? c.unitName() : c.statedUnitName());
        return m;
    }

    /** The whole context of a person, for the identity card and the access-request page. */
    public Context of(UUID person) {
        Map<String, Object> p = jdbc.sql("select display_name, employee_no, username from person where id = :p")
                .param("p", person).query().singleRow();
        Source mode = mode();
        Map<String, Object> d = profile(person);
        Map<String, Object> h = hrRow(person);
        Placement pl = placement(person, mode, mode == Source.LDAP || h == null ? d : null, mode == Source.ORACLE ? h : null);
        String rank;
        String position;
        Instant observed;
        String mainId = null;
        String mainName = null;
        if (mode == Source.ORACLE && h != null) {
            // HR first; what its record leaves empty is shown as the directory states it (ADR-159)
            rank = first(text(h, "rank_name"), text(d, "rank"));
            position = first(text(h, "position_title"), text(d, "position"));
            observed = jdbc.sql("select published_at from hr_snapshot where status = 'PUBLISHED'").query().listOfRows().stream()
                    .findFirst().map(r -> Db.toInstant(r.get("published_at"))).orElse(null);
        } else {
            // the directory in force, or a person HR has no record of; what it does not state (attribute not configured) is read from an earlier Oracle record
            rank = first(text(d, "rank"), text(h, "rank_name"));
            position = first(text(d, "position"), text(h, "position_title"));
            observed = d == null ? null : Db.toInstant(d.get("observed_at"));
            mainId = text(d, "main_unit_external_id");
            UUID main = mainUnit(d);
            mainName = main != null ? orgName(main) : text(d, "main_unit_name");
        }
        if (mainId == null && mainName == null && pl.org() != null) {
            // the nearest main unit above (MAIN_UNIT_ID = ID, ADR-064; or declared here, V73)
            Map<String, Object> main = jdbc.sql("""
                    with recursive up(id, parent_id, depth) as (
                      select id, parent_id, 0 from organization where id = :u
                      union all select o.id, o.parent_id, up.depth + 1 from organization o join up on o.id = up.parent_id where up.depth < 50)
                    select o.name, o.source_external_id from up join organization o on o.id = up.id
                    join main_unit mu on mu.organization_id = up.id
                    order by up.depth limit 1""").param("u", pl.org()).query().listOfRows().stream().findFirst().orElse(null);
            if (main != null) {
                mainId = (String) main.get("source_external_id");
                mainName = (String) main.get("name");
            }
        }
        String number = (String) p.get("employee_no");
        if (placeholder(number)) {
            number = mode == Source.LDAP || h == null ? text(d, "employee_number") : null; // a placeholder, never shown as a number
        }
        String username = first(text(h, "domain_account"), first((String) p.get("username"), text(d, "username")));
        return new Context(person, username, number, (String) p.get("display_name"), rank, position, pl.statedId(), pl.statedName(),
                pl.org(), pl.org() == null ? null : orgName(pl.org()), pl.configured(), pl.origin(), mainId, mainName, mode, observed);
    }

    /**
     * At every sign-in: records what the directory stated (never a password or token). A path that reads no employment
     * attribute keeps what an earlier sign-in recorded. With Oracle in force, a Unit ID that differs from Oracle's is audited
     * once per change ({@code IDENTITY_ORG_SOURCE_MISMATCH}) and changes nothing: Oracle decides the placement.
     */
    public void observe(UUID person, OidcClient.Identity id) {
        DirectoryProfile pr = id.profile();
        Source mode = mode();
        // the directory in force (Mode A): the unit it placed the person in before this sign-in, to see a move (owner §23)
        Placement was = mode == Source.LDAP ? placement(person, Source.LDAP, profile(person), null) : null;
        boolean near = was != null && nearNames(profile(person)) != null;
        record(person, id);
        if (mode == Source.ORACLE) {
            checkAgreement(person);
        } else if (was != null && was.origin() == UnitOrigin.SOURCE && pr.employment()
                && !near && nearNames(profile(person)) == null) { // a name matched within the margin of error ends nothing
            Placement now = placement(person, Source.LDAP, profile(person), null);
            if (now.origin() == UnitOrigin.SOURCE && now.org() != null && !now.org().equals(was.org())
                    && (was.byId() && now.byId() || !sameLine(was.org(), now.org()))) {
                seats.getObject().directoryMove(person, was.org(), now.org(), clock.instant());
                place(person);
            }
        }
        markActing(person); // after the move: what was their own unit is not «acting» while it is being left
    }

    /** What the directory stated at a sign-in, kept as it is; no seat or permission follows from it. */
    public void record(UUID person, OidcClient.Identity id) {
        DirectoryProfile pr = id.profile();
        jdbc.sql("""
                insert into person_directory_profile(person_id, issuer, username, employee_number, display_name, rank, position,
                                                     unit_external_id, unit_name, main_unit_external_id, main_unit_name, observed_at)
                values (:p, :i, :u, :e, :n, :r, :pos, :unit, :uname, :main, :mname, :now)
                on conflict (person_id) do update set issuer = excluded.issuer, username = excluded.username,
                  employee_number = coalesce(excluded.employee_number, person_directory_profile.employee_number),
                  display_name = excluded.display_name, observed_at = excluded.observed_at, signed_in = true""")
                .param("p", person).param("i", id.issuer()).param("u", ae.mover.authz.UnitMemberService.normalLogin(id.username()))
                .param("e", pr.employeeNumber()).param("n", DirectoryProfile.clean(id.displayName())).param("r", pr.rank())
                .param("pos", pr.position()).param("unit", pr.unitId()).param("uname", pr.unitName()).param("main", pr.mainUnitId())
                .param("mname", pr.mainUnitName()).param("now", Db.ts(clock.instant())).update();
        if (pr.employment()) {
            jdbc.sql("""
                    update person_directory_profile set rank = :r, position = :pos, unit_external_id = :unit, unit_name = :uname,
                           main_unit_external_id = :main, main_unit_name = :mname where person_id = :p""")
                    .param("r", pr.rank()).param("pos", pr.position()).param("unit", pr.unitId()).param("uname", pr.unitName())
                    .param("main", pr.mainUnitId()).param("mname", pr.mainUnitName()).param("p", person).update();
        }
        place(person);
    }

    /**
     * The same person's data read again without their sign-in (ADR-159): number, name, rank and position. Their unit is taken only when
     * none was ever stated: a change of unit ends what was held for the old one, and that is decided at their own sign-in.
     */
    public void refresh(UUID person, OidcClient.Identity id) {
        DirectoryProfile pr = id.profile();
        jdbc.sql("""
                insert into person_directory_profile(person_id, issuer, username, employee_number, display_name, rank, position, observed_at, signed_in)
                values (:p, :i, :u, :e, :n, :r, :pos, :now, false)
                on conflict (person_id) do update set rank = excluded.rank, position = excluded.position,
                  employee_number = coalesce(excluded.employee_number, person_directory_profile.employee_number),
                  display_name = coalesce(excluded.display_name, person_directory_profile.display_name)""")
                .param("p", person).param("i", id.issuer()).param("u", ae.mover.authz.UnitMemberService.normalLogin(id.username()))
                .param("e", pr.employeeNumber()).param("n", DirectoryProfile.clean(id.displayName())).param("r", pr.rank())
                .param("pos", pr.position()).param("now", Db.ts(clock.instant())).update();
        jdbc.sql("""
                update person_directory_profile set unit_external_id = :unit, unit_name = :uname, main_unit_external_id = :main, main_unit_name = :mname
                where person_id = :p and unit_external_id is null and unit_name is null and main_unit_external_id is null and main_unit_name is null""")
                .param("unit", pr.unitId()).param("uname", pr.unitName()).param("main", pr.mainUnitId()).param("mname", pr.mainUnitName())
                .param("p", person).update();
        // the same main unit by its number, recorded before the variable of its name was chosen: the name is completed, nothing moves
        jdbc.sql("""
                update person_directory_profile set main_unit_name = :mname
                where person_id = :p and main_unit_name is null and main_unit_external_id = :main""")
                .param("mname", pr.mainUnitName()).param("main", pr.mainUnitId()).param("p", person).update();
        place(person);
        markActing(person);
    }

    /**
     * The unit whoever signed in is found in (ADR-153, as «تنقل»): kept beside the profile so a unit's manager sees them there from
     * their first sign-in, before anyone adds them or they ask. It lists; it grants nothing.
     */
    private void place(UUID person) {
        Map<String, Object> stated = profile(person);
        if (stated != null) {
            learnMain(stated);
        }
        jdbc.sql("update person_directory_profile set placed_org_id = :o where person_id = :p and placed_org_id is distinct from cast(:o as uuid)")
                .param("o", unitOf(person)).param("p", person).update();
    }

    /** The same for everyone who ever signed in: units and HR postings change between two sign-ins. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${tmrkz.people.place-ms:900000}", initialDelay = 45000)
    public void placeAll() {
        List<UUID> people = jdbc.sql("select person_id from person_directory_profile").query(UUID.class).list();
        people.forEach(this::place);
        people.forEach(this::markActing); // after every main unit is known
    }

    /** Those who signed in and have no unit, placed again first: a unit made since then takes its people at once. */
    public List<UUID> withoutUnit() {
        String sql = """
                select d.person_id from person_directory_profile d join person p on p.id = d.person_id and p.status = 'ACTIVE' and not coalesce(p.bootstrap, false)
                where d.placed_org_id is null and d.signed_in and not p.access_disabled
                  and not exists (select 1 from identity_link l where l.person_id = p.id and l.method = 'PLATFORM')
                  and not exists (select 1 from membership m where m.person_id = p.id and (m.valid_to is null or m.valid_to > now()))
                order by d.observed_at desc limit 200""";
        jdbc.sql(sql).query(UUID.class).list().forEach(this::place);
        return jdbc.sql(sql).query(UUID.class).list();
    }

    /** The rank before the name, as every screen writes a person. */
    public String rankedName(UUID person) {
        return jdbc.sql("select name from person_ranked where id = :p").param("p", person).query(String.class).optional().orElse(null);
    }

    /** Oracle in force: the directory's Unit ID against Oracle's, audited once per change of the pair. */
    private void checkAgreement(UUID person) {
        Map<String, Object> d = profile(person);
        String directoryUnit = text(d, "unit_external_id");
        String oracleUnit = text(hrRow(person), "unit_external_id");
        if (directoryUnit == null || oracleUnit == null) {
            return;
        }
        String pair = directoryUnit.equals(oracleUnit) ? null : directoryUnit + " -> " + oracleUnit;
        if (Objects.equals(pair, text(d, "org_mismatch"))) {
            return;
        }
        jdbc.sql("update person_directory_profile set org_mismatch = :m where person_id = :p").param("m", pair).param("p", person).update();
        if (pair != null) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("directoryUnitId", directoryUnit);
            detail.put("oracleUnitId", oracleUnit);
            detail.put("decidedBy", "ORACLE");
            audit.system("IDENTITY_ORG_SOURCE_MISMATCH", "PERSON", person.toString(), null, detail);
        }
    }

    // ---- reading -------------------------------------------------------------------------------------------------

    /** {@code byId}: placed by the unit's own number; otherwise by its name, or only as near as the main unit. */
    private record Placement(UUID org, UnitOrigin origin, String statedId, String statedName, boolean configured, boolean byId) {

        Placement(UUID org, UnitOrigin origin, String statedId, String statedName, boolean configured) {
            this(org, origin, statedId, statedName, configured, true);
        }
    }

    /** One of the two lies under the other: with a name that matched nothing, that is a nearer or a farther answer, not a move. */
    private boolean sameLine(UUID a, UUID b) {
        return under(a).contains(b) || under(b).contains(a);
    }

    /** The unit and all under it. */
    private java.util.Set<UUID> under(UUID unit) {
        return new java.util.HashSet<>(jdbc.sql("""
                with recursive t(id) as (select cast(:u as uuid) union select o.id from organization o join t on o.parent_id = t.id)
                select id from t""").param("u", unit).query(UUID.class).list());
    }

    /** The unit and its sub-units at every level, without the other main units inside it and what is theirs. */
    private static final String BRANCH = """
            with recursive t(id) as (select cast(:u as uuid) union select o.id from organization o join t on o.parent_id = t.id
              where not exists (select 1 from main_unit mu where mu.organization_id = o.id))
            """;

    private java.util.Set<UUID> branch(UUID unit) {
        return new java.util.HashSet<>(jdbc.sql(BRANCH + "select id from t").param("u", unit).query(UUID.class).list());
    }

    /**
     * The one active unit of this name inside the main unit (Arabic-normalized), or null when none or several carry it. Another
     * main unit inside it is the limit. When none has it as written, the only one within the margin of {@link NearName}.
     */
    public UUID unitInMain(UUID main, String name) {
        String norm = normalizeArabic(name);
        if (main == null || norm.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> units = jdbc.sql(BRANCH + """
                select o.id, o.name from organization o join t on t.id = o.id where o.status = 'ACTIVE' and o.name is not null""")
                .param("u", main).query().listOfRows();
        List<UUID> found = units.stream().filter(o -> normalizeArabic((String) o.get("name")).equals(norm)).map(o -> (UUID) o.get("id")).toList();
        return found.isEmpty() ? onlyNear(units, name) : found.size() == 1 ? found.get(0) : null;
    }

    /** The unit by the rule of the source in force (class comment). */
    private Placement placement(UUID person, Source mode, Map<String, Object> directory, Map<String, Object> oracle) {
        // Oracle in force and this person known to it; a person without an HR row (admitted from the directory, ADR-094) is placed
        // by the directory's attributes below, exactly as in the directory mode
        if (mode == Source.ORACLE && (oracle != null || directory == null)) {
            String stated = text(oracle, "unit_external_id");
            UUID posted = affiliation(person);
            if (posted != null) {
                return new Placement(posted, UnitOrigin.SOURCE, stated, null, true);
            }
            return added(person, stated, null, stated == null);
        }
        String stated = text(directory, "unit_external_id");
        String statedName = text(directory, "unit_name");
        if (stated != null) {
            UUID unit = unitById(stated);
            return unit != null ? new Placement(unit, UnitOrigin.SOURCE, stated, statedName, true) : added(person, stated, statedName, false);
        }
        String main = text(directory, "main_unit_external_id");
        String mainName = text(directory, "main_unit_name");
        UUID mainUnit = directory == null ? null : mainUnit(directory);
        UUID own = unitInMain(mainUnit, statedName);
        if (own != null) {
            return new Placement(own, UnitOrigin.SOURCE, null, statedName, true, false);
        }
        UUID earlier = affiliation(person);
        if (earlier != null) {
            return new Placement(earlier, UnitOrigin.EARLIER_HR, null, null, true);
        }
        // inside the main unit the directory states; a unit outside it is one they are acting in, not theirs (ADR-160)
        Placement added = added(person, null, null, true, mainUnit);
        if (added.org() != null || main == null && mainName == null) {
            return added;
        }
        if (mainUnit != null) {
            return new Placement(mainUnit, UnitOrigin.SOURCE, null, statedName, true, false);
        }
        // neither unit is held here: the person's own unit is said as the directory states it, its main unit beside it (ADR-175);
        // the number is the main unit's, so it goes only with the main unit's name
        boolean both = statedName != null && mainName != null;
        return new Placement(null, UnitOrigin.NONE, both ? null : main, first(statedName, mainName), false);
    }

    private Placement added(UUID person, String stated, String statedName, boolean configured) {
        return added(person, stated, statedName, configured, null);
    }

    private Placement added(UUID person, String stated, String statedName, boolean configured, UUID within) {
        java.util.Set<UUID> inside = within == null ? null : branch(within);
        UUID unit = jdbc.sql("""
                select u.organization_id from unit_member u join organization o on o.id = u.organization_id and o.status = 'ACTIVE'
                where u.person_id = :p and u.ended_at is null order by u.added_at desc""")
                .param("p", person).query(UUID.class).list().stream().filter(o -> inside == null || inside.contains(o)).findFirst().orElse(null);
        return new Placement(unit, unit == null ? UnitOrigin.NONE : UnitOrigin.ADDED, stated, statedName, configured);
    }

    private UUID affiliation(UUID person) {
        return jdbc.sql("""
                select a.organization_id from affiliation a join organization o on o.id = a.organization_id and o.status = 'ACTIVE'
                where a.person_id = :p and a.valid_to is null order by a.valid_from desc limit 1""")
                .param("p", person).query(UUID.class).optional().orElse(null);
    }

    private Map<String, Object> profile(UUID person) {
        return jdbc.sql("select * from person_directory_profile where person_id = :p").param("p", person).query().listOfRows()
                .stream().findFirst().orElse(null);
    }

    /** The published HR record of an HR person, or null. */
    private Map<String, Object> hrRow(UUID person) {
        return jdbc.sql("""
                select h.unit_external_id, h.rank_name, h.position_title, h.domain_account
                from person p join hr_person h on h.external_id = p.source_external_id
                  and h.snapshot_id = (select id from hr_snapshot where status = 'PUBLISHED')
                where p.id = :p and p.source = 'HR'""").param("p", person).query().listOfRows().stream().findFirst().orElse(null);
    }

    private String orgName(UUID id) {
        return jdbc.sql("select name from organization where id = :id").param("id", id).query(String.class).optional().orElse(null);
    }

    private static String text(Map<String, Object> row, String column) {
        Object v = row == null ? null : row.get(column);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }
}
