package ae.mover.access;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import ae.mover.stationing.OrgHierarchy;
import ae.mover.stationing.OrgUnit;

/**
 * Who approves at one station of a hierarchy chain, as the movement programme decides it (TNQL
 * {@code _unit_chain_approvers_all}; owner, 11 Nov 2026; ADR-058):
 * <ol>
 * <li>the station's own approvers first: a grant of the role at the unit itself, a unit it names, or a level it names
 * that reaches the unit, a position seat there, and their delegates;</li>
 * <li>only when the station has none, the nearest unit above it, up to and including the main unit, whose approver's grant
 * covers its branch («هذا المستوى ومع جميع الوحدات التابعة») signs it — so an approver can approve down to the lowest level
 * that has nobody of its own. The main unit is still never a station: it covers, and nothing above it does (the movement
 * programme's rule of 10 Dec 2026; ADR-132). Own and inherited approvers are never mixed, so a higher approver cannot sign
 * early where a lower station has its own;</li>
 * </ol>
 * Who HR marks away (leave, absence; ADR-059, as TNQL) still counts as appointed — nothing is inherited past them — but the
 * station goes only to its available people, and only they may act on it; a station whose appointed approvers are all away
 * waits (for a delegate, or for the access managers).
 * A grant is held at its home unit whatever the reach of its role, as a step going to a unit has always read it (ADR-041).
 * A station nobody approves, not even from above, keeps TMRKZ's existing outcomes: refused before sending, skipped when the
 * flow says so, or open to the role. The holder who inherits a vacant station signs it in his own name and then signs his own
 * station separately.
 */
@Component
public class Stations {

    public enum Via { EXPLICIT, INHERITED, NONE }

    /**
     * {@code appointed}: who approves the station; {@code people}: those of them available now, whom it goes to;
     * {@code from}: the unit above whose approver inherits it.
     */
    public record Station(UUID unit, Set<UUID> people, Set<UUID> appointed, Via via, UUID from, String fromName) {

        /** Nobody approves it, not even from above. */
        public boolean empty() {
            return appointed.isEmpty();
        }

        /** Appointed, but every one of them away now. */
        public boolean away() {
            return !appointed.isEmpty() && people.isEmpty();
        }

        /** Whether this person may act at the station. */
        public boolean allows(UUID person) {
            return people.contains(person);
        }
    }

    private final GrantSource grants;
    private final OrgHierarchy hierarchy;
    private final Clock clock;
    private final JdbcClient jdbc;

    public Stations(GrantSource grants, OrgHierarchy hierarchy, Clock clock, JdbcClient jdbc) {
        this.grants = grants;
        this.hierarchy = hierarchy;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** The station of a role, as a flow's step going to a unit finds it. */
    public Station of(String role, UUID unit) {
        return resolve(grants.ofRole(role, clock.instant()), unit, false, false);
    }

    /**
     * The station of a re-stationing stage, decided by permission (ADR-034): the unit's own seat is a grant whose home is the
     * unit (or that names it); a grant over everything never sits a seat there.
     */
    public Station byPermission(Permission p, UUID unit) {
        return resolve(heldBy(p), unit, true, true);
    }

    /**
     * The platform's own roles never make their holder a decider of a request (owner, 29 Nov 2026: «developer or admin, if given
     * the final approval, yes; if not among the final approval, the request does not reach them»): only grants of the approval
     * roles themselves route and decide a stage — a platform account with such a grant decides like anyone else.
     */
    static final java.util.Set<String> PLATFORM_ROLES = java.util.Set.of("DEVELOPER", "SYSTEM_ADMIN");

    /** Every grant that decides with this right, wherever it is held (who benefits from «اعتماد مقدّم الطلب لطلبه», ADR-171). */
    public List<RawGrant> held(Permission p) {
        return heldBy(p);
    }

    private List<RawGrant> heldBy(Permission p) {
        List<RawGrant> held = new ArrayList<>();
        for (String code : jdbc.sql("select code from role_def where :p = any(permissions) and not (code = any(:platform))")
                .param("p", p.name()).param("platform", PLATFORM_ROLES.toArray(new String[0])).query(String.class).list()) {
            grants.ofRole(code, clock.instant()).stream().filter(g -> g.permissions().contains(p)).forEach(held::add);
        }
        return held;
    }

    /**
     * The grants that decide a stage with no unit of its own — «اعتماد عمليات الوحدة», «الاعتماد النهائي» — for a requesting unit
     * (owner, 16 Nov 2026: «nearest scope wins»). Of every grant holding the permission and covering the unit, only those named
     * nearest it: the unit itself, then the nearest unit above; at the same unit a list of levels before the whole branch; a
     * grant over everything last. People who may not decide this request (its requester, someone who decided another stage)
     * are left out first, so the next nearest decides instead of nobody. Empty when nobody covers the unit.
     */
    public Set<UUID> nearestGrants(Permission p, UUID unit, Set<UUID> excludedPeople) {
        Set<UUID> out = new LinkedHashSet<>();
        nearest(p, unit, excludedPeople).forEach(g -> out.add(g.grantId()));
        return out;
    }

    /** The people who would decide such a stage for the unit (the route simulator's count). */
    public Set<UUID> nearestPeople(Permission p, UUID unit) {
        return nearestPeople(p, unit, Set.of());
    }

    /** The same, passing over the people who may not decide this request. */
    public Set<UUID> nearestPeople(Permission p, UUID unit, Set<UUID> excludedPeople) {
        Set<UUID> out = new LinkedHashSet<>();
        nearest(p, unit, excludedPeople).forEach(g -> out.add(g.personId()));
        return out;
    }

    /**
     * The units whose holders decide such a stage for the unit, nearest first and each once (owner, 29 Nov 2026: the approval
     * route names the place that decides, not the stage): a grant's home unit, or none for a grant over everything.
     */
    public Map<UUID, String> nearestPlaces(Permission p, UUID unit) {
        Map<UUID, String> out = new LinkedHashMap<>();
        for (RawGrant g : nearest(p, unit, Set.of())) {
            if (g.orgId() != null) {
                out.putIfAbsent(g.orgId(), g.orgName());
            }
        }
        return out;
    }

    private List<RawGrant> nearest(Permission p, UUID unit, Set<UUID> excludedPeople) {
        List<UUID> path = new ArrayList<>(hierarchy.path(unit).stream().map(OrgUnit::id).toList());
        if (path.isEmpty()) {
            path.add(unit);
        }
        int[] best = null;
        List<RawGrant> out = new ArrayList<>();
        for (RawGrant g : heldBy(p)) {
            int[] n = excludedPeople.contains(g.personId()) ? null : g.nearness(path);
            if (n == null || (best != null && RawGrant.compare(n, best) > 0)) {
                continue;
            }
            if (best == null || RawGrant.compare(n, best) < 0) {
                out.clear();
                best = n;
            }
            out.add(g);
        }
        return out;
    }

    Station resolve(List<RawGrant> held, UUID unit, boolean homeAlso, boolean noAll) {
        // re-stationing seats were never sat by a grant over everything (ADR-034)
        List<RawGrant> usable = noAll ? held.stream().filter(g -> !g.spec().all()).toList() : held;
        Set<UUID> explicit = new LinkedHashSet<>();
        for (RawGrant g : usable) {
            if (anchoredAt(g, unit, homeAlso)) {
                explicit.add(g.personId());
            }
        }
        if (!explicit.isEmpty()) {
            return new Station(unit, available(explicit), explicit, Via.EXPLICIT, unit, null);
        }
        List<OrgUnit> path = hierarchy.path(unit);
        // a main unit only groups its units and is never a station, but its approver with all its units covers the levels below
        // that have nobody; nothing above it is inherited, so a grant on one main unit never reaches another's (ADR-132)
        if (!path.isEmpty() && !path.get(0).main()) {
            for (int i = 1; i < path.size(); i++) {
                OrgUnit above = path.get(i);
                Set<UUID> people = new LinkedHashSet<>();
                for (RawGrant g : usable) {
                    if (branchFrom(g, above.id())) {
                        people.add(g.personId());
                    }
                }
                if (!people.isEmpty()) {
                    return new Station(unit, available(people), people, Via.INHERITED, above.id(), above.name());
                }
                if (above.main()) {
                    break;
                }
            }
        }
        return new Station(unit, Set.of(), Set.of(), Via.NONE, null, null);
    }

    /** Those not marked away by HR now. */
    private Set<UUID> available(Set<UUID> people) {
        if (people.isEmpty()) {
            return people;
        }
        Set<UUID> away = new java.util.HashSet<>(jdbc.sql("select id from person where hr_unavailable is not null and id = any(string_to_array(:ids, ',')::uuid[])")
                .param("ids", ae.mover.common.Db.ids(people)).query(UUID.class).list());
        if (away.isEmpty()) {
            return people;
        }
        Set<UUID> out = new LinkedHashSet<>(people);
        out.removeAll(away);
        return out;
    }

    private static List<GrantTarget> namedUnits(RawGrant g) {
        return g.targets().stream().filter(t -> GrantTarget.ORGANIZATION.equals(t.kind())).toList();
    }

    /** The grant is held at this very unit: its home when it names no unit, a unit it names, or a level it names reaching it. */
    static boolean anchoredAt(RawGrant g, UUID unit, boolean homeAlso) {
        List<GrantTarget> units = namedUnits(g);
        boolean home = unit.equals(g.orgId());
        if (units.isEmpty()) {
            return home;
        }
        return (homeAlso && home) || units.stream().anyMatch(t -> t.id().equals(unit) || t.reached().contains(unit));
    }

    /** The grant is held at {@code anchor} with all its branch («هذا المستوى ومع أبنائه»). */
    static boolean branchFrom(RawGrant g, UUID anchor) {
        List<GrantTarget> units = namedUnits(g);
        if (units.isEmpty()) {
            return anchor.equals(g.orgId()) && g.spec().orgs().stream().anyMatch(t -> t.id().equals(anchor) && t.includeDescendants() && !t.limited());
        }
        return units.stream().anyMatch(t -> t.id().equals(anchor) && t.includeDescendants() && !t.limited());
    }
}
