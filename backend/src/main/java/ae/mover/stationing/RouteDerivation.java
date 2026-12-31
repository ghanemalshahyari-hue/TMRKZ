package ae.mover.stationing;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import ae.mover.stationing.StationingPolicy.CrossAuthority;
import ae.mover.stationing.StationingPolicy.CrossBranch;
import ae.mover.stationing.StationingPolicy.Routing;
import ae.mover.stationing.StationingPolicy.RoutingLevel;
import ae.mover.stationing.StationingPolicy.StartAt;

/**
 * Approval route of a re-stationing request (owner decisions O-07, O-09, O-03, O-03b): from the REQUESTING UNIT upward
 * through its Oracle ancestors; a unit whose level the configuration marks as approving gets a stage decided by that
 * unit's approver seat; the configured final level closes the route; no level number is named in code.
 *
 * <p>Including a unit of another branch adds one requirement per configured authority. By default a stage already on
 * the route for the same authority satisfies it as well and records every requirement it satisfies; when the policy
 * requires independence, a separate stage is added and must be decided by a different human
 * ({@link #mayDecide}).
 */
public final class RouteDerivation {

    private RouteDerivation() {
    }

    /**
     * The kinds of stage a route is built from. A distance exception has no stage of its own since ADR-078: a request beyond the
     * policy's range is flagged and its final stage decides it (an old request may still show an {@code EXCEPTION} stage).
     */
    public enum Kind { HIERARCHY, CROSS_BRANCH, UNIT_OPERATIONS, FINAL }

    /** One approval condition a stage's decision satisfies (written to the decision record). */
    public record Requirement(String code, String label) {
    }

    /**
     * @param unit        the approver seat's unit, or null for a stage decided by permission (unit operations, final approval)
     * @param independentOf the key of the stage whose human may not decide this one (independent approvals), or null
     */
    public record RouteStage(String key, UUID unit, Kind kind, String label, List<Requirement> satisfies,
                             boolean finalStage, Set<Fact> dependsOn, String independentOf) {
    }

    /** An included unit of another branch, with the units its configured authorities resolve to. */
    public record CrossBranchInclusion(UUID unit, String unitName, UUID parent, UUID siteResponsible) {

        UUID authority(CrossAuthority a) {
            return switch (a) {
                case OTHER_UNIT -> unit;
                case OTHER_UNIT_PARENT -> parent;
                case SITE_RESPONSIBLE -> siteResponsible;
            };
        }
    }

    /**
     * @param path the requesting unit and its ancestors, nearest first (current hierarchy, {@link OrgHierarchy#path})
     */
    public static List<RouteStage> derive(List<OrgUnit> path, Routing routing, CrossBranch crossBranch,
                                          List<CrossBranchInclusion> inclusions) {
        return withInclusions(climb(path, routing), crossBranch, inclusions);
    }

    /**
     * The whole route of a request, the one entry of every check, submission and trial: the hierarchy, the units added from
     * another branch, then the configured stages.
     *
     * <p>The MAIN unit of the branch (MAIN_UNIT_ID = ID in HR, at whatever level it stands) only groups its units, as in the
     * movement programme (owner, 16 Dec 2026; ADR-132): the climb ends below it, so it is never a station of a lower unit's
     * request and nothing above it is asked. The policy's last level still ends the climb where it comes first; where none of
     * the levels below the main unit is marked as approving, the highest of them signs, so no request passes without a
     * hierarchy level. A unit with nothing above it in its own chain — the main unit itself, or the unit just below it when
     * the route starts at the parent — is its own first level.
     *
     * <p>Only where «الاعتماد النهائي» is a stage of its own ({@link StationingPolicy.ApprovalStages#finalByPermission}): in an
     * older policy the last level itself gives the final approval, and it stays where the administrator put it.
     */
    public static List<RouteStage> route(List<OrgUnit> path, Routing routing, CrossBranch crossBranch,
                                         List<CrossBranchInclusion> inclusions, StationingPolicy.ApprovalStages stages) {
        int main = 0;
        while (main < path.size() && !path.get(main).main()) {
            main++;
        }
        if (routing.climbsToMain() && stages != null && stages.finalByPermission() && !path.isEmpty()) {
            return closed(withInclusions(everyUnit(path.subList(0, Math.max(main, 1)), routing.startAt()), crossBranch, inclusions), stages);
        }
        if (stages == null || !stages.finalByPermission() || main == path.size()) {
            return withConfiguredStages(derive(path, routing, crossBranch, inclusions), stages);
        }
        List<OrgUnit> below = path.subList(0, Math.max(main, 1));
        List<RouteStage> levels = climb(below, below.size() == 1 ? new Routing(StartAt.SELF, routing.levels()) : routing);
        if (levels.isEmpty()) {
            OrgUnit last = below.get(below.size() - 1);
            levels.add(signs(last, last.level() == null ? "اعتماد " + last.name() : "اعتماد المستوى " + last.level()));
        }
        return closed(withInclusions(levels, crossBranch, inclusions), stages);
    }

    /**
     * «حتى الوحدة الرئيسية» (ADR-163): every unit of the climb approves, no level is named. In a branch whose main unit is not known
     * it goes to the top, as «تنقل»; a unit with nobody to approve is passed and recorded like any other (ADR-062).
     */
    private static List<RouteStage> everyUnit(List<OrgUnit> below, StartAt startAt) {
        List<RouteStage> stages = new ArrayList<>();
        for (OrgUnit u : startAt == StartAt.PARENT && below.size() > 1 ? below.subList(1, below.size()) : below) {
            stages.add(signs(u, "اعتماد " + u.name()));
        }
        return stages;
    }

    private static RouteStage signs(OrgUnit u, String label) {
        return new RouteStage("H:" + u.id(), u.id(), Kind.HIERARCHY, label,
                new ArrayList<>(List.of(new Requirement("HIERARCHY", "اعتماد هرمي"))), false, EnumSet.allOf(Fact.class), null);
    }

    /** The hierarchy's own stages: each approving level from the requesting unit (or its parent) up to the configured last one. */
    private static List<RouteStage> climb(List<OrgUnit> path, Routing routing) {
        List<OrgUnit> walk = routing.startAt() == StartAt.PARENT && !path.isEmpty() ? path.subList(1, path.size()) : path;
        List<RouteStage> stages = new ArrayList<>();
        for (OrgUnit u : walk) {
            RoutingLevel cfg = u.level() == null ? null
                    : routing.levels().stream().filter(l -> l.level() == u.level()).findFirst().orElse(null);
            if (cfg != null && cfg.approves()) {
                stages.add(new RouteStage("H:" + u.id(), u.id(), Kind.HIERARCHY, cfg.label(),
                        new ArrayList<>(List.of(new Requirement("HIERARCHY", "اعتماد هرمي"))), cfg.finalStage(),
                        cfg.finalStage() ? EnumSet.allOf(Fact.class) : copy(cfg.dependsOn()), null));
            }
            if (cfg != null && cfg.finalStage()) {
                break;
            }
        }
        return stages;
    }

    private static List<RouteStage> withInclusions(List<RouteStage> stages, CrossBranch crossBranch, List<CrossBranchInclusion> inclusions) {
        List<RouteStage> extra = new ArrayList<>();
        for (CrossBranchInclusion inc : inclusions) {
            for (CrossAuthority a : crossBranch.authorities()) {
                UUID unit = inc.authority(a);
                if (unit == null) {
                    continue;
                }
                Requirement req = new Requirement("CROSS_BRANCH:" + a + ":" + inc.unit(), what(a) + " (ضم " + inc.unitName() + ")");
                RouteStage existing = find(stages, extra, unit);
                if (existing != null && !crossBranch.independent()) {
                    existing.satisfies().add(req);
                } else {
                    extra.add(new RouteStage("C:" + a + ":" + unit + ":" + inc.unit(), unit, Kind.CROSS_BRANCH, what(a),
                            new ArrayList<>(List.of(req)), false, EnumSet.of(Fact.SCOPE, Fact.SITE),
                            existing == null ? null : existing.key()));
                }
            }
        }
        // additional requirements are decided before the final stage
        int at = stages.isEmpty() || !stages.get(stages.size() - 1).finalStage() ? stages.size() : stages.size() - 1;
        stages.addAll(at, extra);
        return stages;
    }

    /**
     * The stages the policy adds after the hierarchy (ADR-045): «اعتماد عمليات الوحدة», then «الاعتماد النهائي», each decided
     * through its own permission for the requesting unit. Who holds them is configuration, never named here. A route the
     * hierarchy did not complete stays incomplete, so the request cannot be submitted.
     */
    public static List<RouteStage> withConfiguredStages(List<RouteStage> route, StationingPolicy.ApprovalStages a) {
        return a == null || !complete(route) ? route : closed(route, a);
    }

    /** The configured stages after a hierarchy that has ended; its last level no longer closes the route once the final approval does. */
    private static List<RouteStage> closed(List<RouteStage> route, StationingPolicy.ApprovalStages a) {
        List<RouteStage> out = new ArrayList<>(route);
        if (a.finalByPermission()) {
            out.replaceAll(s -> !s.finalStage() ? s
                    : new RouteStage(s.key(), s.unit(), s.kind(), s.label(), s.satisfies(), false, s.dependsOn(), s.independentOf()));
            out.add(new RouteStage("F:final", null, Kind.FINAL, "الاعتماد النهائي",
                    new ArrayList<>(List.of(new Requirement("FINAL", "الاعتماد النهائي"))), true, EnumSet.allOf(Fact.class), null));
        }
        if (a.unitOperations()) {
            out.add(out.size() - 1, new RouteStage("O:operations", null, Kind.UNIT_OPERATIONS, "اعتماد عمليات الوحدة",
                    new ArrayList<>(List.of(new Requirement("UNIT_OPERATIONS", "اعتماد عمليات الوحدة"))), false, EnumSet.allOf(Fact.class), null));
        }
        return out;
    }

    /**
     * The approval of the units whose land the request is on (owner, 29 Dec 2026; ADR-148): after the requester's own hierarchy, before
     * unit operations and the final approval. A unit already on the route approves once, for both.
     */
    public static List<RouteStage> withLand(List<RouteStage> route, List<OrgUnit> owners) {
        List<RouteStage> out = new ArrayList<>(route);
        for (OrgUnit o : owners) {
            Requirement req = new Requirement("LAND:" + o.id(), "موافقة صاحب الأرض (" + o.name() + ")");
            RouteStage existing = find(out, List.of(), o.id());
            if (existing != null) {
                existing.satisfies().add(req);
                continue;
            }
            int at = 0;
            while (at < out.size() && !out.get(at).finalStage() && out.get(at).kind() != Kind.UNIT_OPERATIONS && out.get(at).kind() != Kind.FINAL) {
                at++;
            }
            out.add(at, new RouteStage("L:" + o.id(), o.id(), Kind.CROSS_BRANCH, "موافقة صاحب الأرض", new ArrayList<>(List.of(req)), false,
                    EnumSet.of(Fact.SCOPE, Fact.SITE, Fact.DEPLOYMENT), null));
        }
        return out;
    }

    /** True when the route ends with the configured final stage (otherwise the request cannot be submitted). */
    public static boolean complete(List<RouteStage> stages) {
        return !stages.isEmpty() && stages.get(stages.size() - 1).finalStage();
    }

    /**
     * Independence (O-03b): the human who decided a stage may not decide a stage declared independent of it, and the
     * reverse. {@code decidedBy} maps stage keys to the stable human identity that decided them.
     */
    public static boolean mayDecide(RouteStage stage, String human, List<RouteStage> route, Map<String, String> decidedBy) {
        if (stage.independentOf() != null && human.equals(decidedBy.get(stage.independentOf()))) {
            return false;
        }
        return route.stream().filter(s -> stage.key().equals(s.independentOf()))
                .noneMatch(s -> human.equals(decidedBy.get(s.key())));
    }

    private static RouteStage find(List<RouteStage> a, List<RouteStage> b, UUID unit) {
        for (List<RouteStage> l : List.of(a, b)) {
            for (RouteStage s : l) {
                if (Objects.equals(s.unit(), unit)) {
                    return s;
                }
            }
        }
        return null;
    }

    private static String what(CrossAuthority a) {
        return switch (a) {
            case OTHER_UNIT -> "موافقة الوحدة المضافة";
            case OTHER_UNIT_PARENT -> "موافقة الجهة الأعلى للوحدة المضافة";
            case SITE_RESPONSIBLE -> "موافقة المسؤول عن موقع الوحدة المضافة";
        };
    }

    private static Set<Fact> copy(Set<Fact> facts) {
        return facts.isEmpty() ? EnumSet.noneOf(Fact.class) : EnumSet.copyOf(facts);
    }
}
