package ae.mover.stationing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.node.ObjectNode;

import ae.mover.access.Permission;
import ae.mover.common.Json;
import ae.mover.stationing.DeploymentRules.LegStatus;
import ae.mover.stationing.OccupancyRule.Kind;
import ae.mover.stationing.OccupancyRule.Occupancy;
import ae.mover.stationing.RouteDerivation.CrossBranchInclusion;
import ae.mover.stationing.RouteDerivation.RouteStage;
import ae.mover.stationing.StationingEventSender.Delivery;
import ae.mover.stationing.StationingEventSender.Destination;
import ae.mover.stationing.StationingEventSender.State;
import ae.mover.stationing.StationingFixtures.FixtureHierarchy;
import ae.mover.stationing.StationingPolicy.CrossAuthority;
import ae.mover.stationing.StationingPolicy.CrossBranch;
import ae.mover.stationing.StationingPolicy.DeploymentAreaDefault;
import ae.mover.stationing.StationingPolicy.DeploymentRequirement;
import ae.mover.stationing.StationingPolicy.Routing;
import ae.mover.stationing.StationingPolicy.Shape;
import ae.mover.stationing.StationingPolicy.StartAt;
import ae.mover.stationing.StationingPolicy.TerrainAppliesTo;
import ae.mover.stationing.StationingReadAccess.StationingView;
import ae.mover.stationing.TerrainRule.TerrainDecision;
import ae.mover.stationing.TerrainRule.TerrainShare;

/** Stationing Model V3 rules in production code, against the owner decisions (docs/STATIONING_MODEL_V3_AR.md §13). */
class StationingRulesTest {

    final FixtureHierarchy h = new FixtureHierarchy(StationingFixtures.ORACLE_TEST_EXTRACT);
    final StationingPolicy policy = StationingFixtures.policy();

    static final Instant T0 = Instant.parse("2026-11-03T06:00:00Z");

    @Nested
    @DisplayName("routing from the requesting unit (O-07, O-09)")
    class Routes {

        @Test
        void startsAtTheRequestingUnitAndFollowsOracleUpward() {
            List<RouteStage> r = RouteDerivation.derive(h.path(h.id("900")), policy.routing(), policy.crossBranch(), List.of());
            assertThat(r).extracting(RouteStage::unit).containsExactly(h.id("900"), h.id("800"), h.id("700"), h.id("600"));
            assertThat(RouteDerivation.complete(r)).isTrue();
            assertThat(r.get(r.size() - 1).dependsOn()).containsExactlyInAnyOrder(Fact.values());
        }

        @Test
        void aLevelConfiguredNotToApproveHasNoStageAndNoLevelIsHardCoded() {
            // L10 does not approve: a request from u1000 starts at its L9 parent's stage
            List<RouteStage> r = RouteDerivation.derive(h.path(h.id("1000")), policy.routing(), policy.crossBranch(), List.of());
            assertThat(r).extracting(RouteStage::unit).containsExactly(h.id("900"), h.id("800"), h.id("700"), h.id("600"));
            var skip7 = new Routing(StartAt.SELF, policy.routing().levels().stream()
                    .map(l -> l.level() == 7 ? new StationingPolicy.RoutingLevel(7, false, l.label(), false, l.dependsOn()) : l).toList());
            assertThat(RouteDerivation.derive(h.path(h.id("900")), skip7, policy.crossBranch(), List.of()))
                    .extracting(RouteStage::unit).containsExactly(h.id("900"), h.id("800"), h.id("600"));
        }

        @Test
        void parentFirstIsConfigurable() {
            var parent = new Routing(StartAt.PARENT, policy.routing().levels());
            assertThat(RouteDerivation.derive(h.path(h.id("900")), parent, policy.crossBranch(), List.of()).get(0).unit())
                    .isEqualTo(h.id("800"));
        }

        @Test
        void aRouteWithoutTheFinalLevelIsIncomplete() {
            var noFinal = new Routing(StartAt.SELF, policy.routing().levels().stream().filter(l -> l.level() != 6).toList());
            assertThat(RouteDerivation.complete(RouteDerivation.derive(h.path(h.id("900")), noFinal, policy.crossBranch(), List.of()))).isFalse();
        }
    }

    @Nested
    @DisplayName("cross-branch units (O-03, O-03b)")
    class CrossBranchUnits {

        final CrossBranchInclusion networks = new CrossBranchInclusion(h.id("802"), "قسم الشبكات", h.id("701"), h.id("800"));

        @Test
        void eachConfiguredAuthorityIsARequirementBeforeTheFinalStage() {
            var cb = new CrossBranch(true, List.of(CrossAuthority.OTHER_UNIT, CrossAuthority.OTHER_UNIT_PARENT), false);
            var r = RouteDerivation.derive(h.path(h.id("800")), policy.routing(), cb, List.of(networks));
            assertThat(r).extracting(RouteStage::unit).containsExactly(h.id("800"), h.id("700"), h.id("802"), h.id("701"), h.id("600"));
        }

        @Test
        void anAuthorityAlreadyOnTheRouteSatisfiesTheRequirementAndRecordsIt() {
            var cb = new CrossBranch(true, List.of(CrossAuthority.OTHER_UNIT, CrossAuthority.SITE_RESPONSIBLE), false);
            var r = RouteDerivation.derive(h.path(h.id("800")), policy.routing(), cb, List.of(networks));
            assertThat(r).extracting(RouteStage::unit).containsExactly(h.id("800"), h.id("700"), h.id("802"), h.id("600"));
            assertThat(r.get(0).satisfies()).extracting(RouteDerivation.Requirement::label)
                    .containsExactly("اعتماد هرمي", "موافقة المسؤول عن موقع الوحدة المضافة (ضم قسم الشبكات)");
        }

        @Test
        void independenceAddsASeparateStageThatAnotherHumanMustDecide() {
            var cb = new CrossBranch(true, List.of(CrossAuthority.OTHER_UNIT, CrossAuthority.SITE_RESPONSIBLE), true);
            var r = RouteDerivation.derive(h.path(h.id("800")), policy.routing(), cb, List.of(networks));
            var hier = r.get(0);
            var independent = r.stream().filter(s -> s.kind() == RouteDerivation.Kind.CROSS_BRANCH && h.id("800").equals(s.unit())).findFirst().orElseThrow();
            assertThat(independent.independentOf()).isEqualTo(hier.key());
            Map<String, String> decided = Map.of(hier.key(), "human-maryam");
            assertThat(RouteDerivation.mayDecide(independent, "human-maryam", r, decided)).isFalse();
            assertThat(RouteDerivation.mayDecide(independent, "human-hamad", r, decided)).isTrue();
            // and the reverse order: whoever decided the independent stage may not take the hierarchical one
            assertThat(RouteDerivation.mayDecide(hier, "human-hamad", r, Map.of(independent.key(), "human-hamad"))).isFalse();
        }

        @Test
        @DisplayName("ADR-078: a distance exception has no stage of its own; the route's final stage decides it")
        void aDistanceExceptionIsDecidedByTheFinalStage() {
            var r = RouteDerivation.derive(h.path(h.id("800")), policy.routing(), policy.crossBranch(), List.of());
            assertThat(r).extracting(RouteStage::kind).containsOnly(RouteDerivation.Kind.HIERARCHY);
            assertThat(r.get(r.size() - 1).finalStage()).isTrue();
            assertThat(java.util.Arrays.stream(RouteDerivation.Kind.values()).map(Enum::name)).doesNotContain("EXCEPTION");
        }
    }

    @Nested
    @DisplayName("hierarchy drift (O-10, O-16)")
    class Drift {

        @Test
        void noChangeNoDrift() {
            var snap = HierarchySnapshot.take(h, h.id("800"), T0);
            assertThat(HierarchyDrift.detect(snap, h).drifted()).isFalse();
            assertThat(HierarchyDrift.activationRefusal(RestationingState.APPROVED_NOT_ACTIVATED, snap, h)).isEmpty();
        }

        @Test
        void aParentChangeOfTheRequestingUnitPausesAndBlocksActivationEvenWhenApproved() {
            var snap = HierarchySnapshot.take(h, h.id("800"), T0);
            assertThat(snap.externalPath()).containsExactly("800", "700", "600");
            h.reparent("800", "701");
            var d = HierarchyDrift.detect(snap, h);
            assertThat(d.drifted()).isTrue();
            assertThat(d.current()).containsExactly(h.id("800"), h.id("701"), h.id("600"));
            assertThat(HierarchyDrift.mustPause(RestationingState.UNDER_REVIEW, snap, h)).isTrue();
            assertThat(HierarchyDrift.mustPause(RestationingState.APPROVED_NOT_ACTIVATED, snap, h)).isTrue();
            assertThat(HierarchyDrift.mustPause(RestationingState.ACTIVATED_PERMANENT, snap, h)).isFalse();
            assertThat(HierarchyDrift.activationRefusal(RestationingState.APPROVED_NOT_ACTIVATED, snap, h))
                    .hasValueSatisfying(m -> assertThat(m).contains(HierarchyDrift.MESSAGE));
            // the rebuilt route starts at the SAME requesting unit with its new ancestry
            assertThat(RouteDerivation.derive(h.path(h.id("800")), policy.routing(), policy.crossBranch(), List.of()))
                    .extracting(RouteStage::unit).containsExactly(h.id("800"), h.id("701"), h.id("600"));
        }

        @Test
        void aChangeElsewhereDoesNotDrift() {
            var snap = HierarchySnapshot.take(h, h.id("800"), T0);
            h.reparent("901", "701");
            assertThat(HierarchyDrift.detect(snap, h).drifted()).isFalse();
        }

        @Test
        void pausedRequestsCannotBeActivated() {
            var snap = HierarchySnapshot.take(h, h.id("800"), T0);
            assertThat(HierarchyDrift.activationRefusal(RestationingState.PAUSED_HIERARCHY_CHANGED, snap, h)).isPresent();
        }
    }

    @Nested
    @DisplayName("terrain (O-05, O-05b, O-06)")
    class Terrain {

        @Test
        void theLargestAreaGovernsAndTheAllowanceExtendsTheMaximumOnly() {
            TerrainDecision t = TerrainRule.decide(List.of(new TerrainShare("FLAT", 400_000), new TerrainShare("HILLY", 700_000)), policy);
            assertThat(t.tie()).isFalse();
            assertThat(t.controlling().code()).isEqualTo("HILLY");
            var leg = DeploymentRules.leg(policy.primary(), policy, 9300.0, t);
            assertThat(leg.effectiveMinM()).isEqualTo(5000);
            assertThat(leg.effectiveMaxM()).isEqualTo(10_000); // 5–8 + 2 = 5–10
            assertThat(leg.status()).isEqualTo(LegStatus.OK);
            assertThat(t.percent(t.shares().get(0))).isCloseTo(63.6, org.assertj.core.data.Offset.offset(0.1));
        }

        @Test
        void aTieIsDecidedByTheConfiguredPriorityNotByTheAllowance() {
            var shares = List.of(new TerrainShare("HILLY", 500_000), new TerrainShare("FLAT", 500_000));
            TerrainDecision t = TerrainRule.decide(shares, policy); // priority ROLLING > FLAT > HILLY
            assertThat(t.tie()).isTrue();
            assertThat(t.resolved()).isTrue();
            assertThat(t.tied()).containsExactlyInAnyOrder("FLAT", "HILLY");
            assertThat(t.controlling().code()).isEqualTo("FLAT");
            assertThat(DeploymentRules.leg(policy.primary(), policy, 7000.0, t).effectiveMaxM()).isEqualTo(8000);
            var reversed = new StationingPolicy(policy.maxFootprintAreaM2(), policy.deploymentRequirement(), policy.primary(),
                    policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(), List.of("HILLY", "FLAT", "ROLLING"), policy.terrainAppliesTo(),
                    policy.exception(), policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault());
            assertThat(TerrainRule.decide(shares, reversed).controlling().code()).isEqualTo("HILLY");
        }

        @Test
        void tiedClassesWithoutAValidPriorityBlock() {
            var partial = new StationingPolicy(policy.maxFootprintAreaM2(), policy.deploymentRequirement(), policy.primary(),
                    policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(), List.of("ROLLING", "FLAT"), policy.terrainAppliesTo(),
                    policy.exception(), policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault());
            TerrainDecision t = TerrainRule.decide(List.of(new TerrainShare("HILLY", 500_000), new TerrainShare("FLAT", 500_000)), partial);
            assertThat(t.resolved()).isFalse();
            assertThat(DeploymentRules.leg(partial.primary(), partial, 6000.0, t).status()).isEqualTo(LegStatus.TERRAIN_TIE_UNRESOLVED);
        }

        @Test
        void oneTerrainValueAddsOnGroundThatIsNotFlatAndNeverLess() {
            var cls = policy.terrainSlopeClassification();
            java.util.function.BiFunction<StationingPolicy.Leg, StationingPolicy.TerrainExtra, StationingPolicy> with = (l, f) -> new StationingPolicy(policy.maxFootprintAreaM2(),
                    policy.deploymentRequirement(), l, l, cls, Map.of(), policy.terrainClassPriority(), policy.terrainAppliesTo(), policy.exception(),
                    policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault(), null, f);
            var km = new StationingPolicy.Leg(5000, 8000, true, new StationingPolicy.TerrainExtra(StationingPolicy.TerrainExtra.Kind.ABSOLUTE, 2000));
            var pct = new StationingPolicy.Leg(5000, 8000, true, new StationingPolicy.TerrainExtra(StationingPolicy.TerrainExtra.Kind.PERCENT, 20));
            var off = new StationingPolicy.Leg(5000, 8000, false, new StationingPolicy.TerrainExtra(StationingPolicy.TerrainExtra.Kind.PERCENT, 20));
            String flat = cls.classes().get(0).code();
            String steep = cls.classes().get(cls.classes().size() - 1).code();
            java.util.function.BiFunction<StationingPolicy.Leg, String, Double> max = (l, code) -> {
                var p = with.apply(l, null);
                return DeploymentRules.leg(l, p, 6000.0, TerrainRule.decide(List.of(new TerrainShare(code, 1)), p)).effectiveMaxM();
            };
            assertThat(max.apply(km, flat)).isEqualTo(8000);
            assertThat(max.apply(km, steep)).isEqualTo(10_000);
            assertThat(max.apply(pct, flat)).isEqualTo(8000);
            assertThat(max.apply(pct, steep)).isEqualTo(9600);
            assertThat(max.apply(off, steep)).isEqualTo(8000);
            // the minimum never moves
            var p = with.apply(pct, null);
            assertThat(DeploymentRules.leg(pct, p, 6000.0, TerrainRule.decide(List.of(new TerrainShare(steep, 1)), p)).effectiveMinM()).isEqualTo(5000);
            // no allowance per class is asked for when each leg has its own value
            assertThat(p.problems()).noneMatch(x -> x.contains("لم تُهيأ إضافة فئة الأرض"));
            assertThat(with.apply(new StationingPolicy.Leg(5000, 8000, true, new StationingPolicy.TerrainExtra(StationingPolicy.TerrainExtra.Kind.ABSOLUTE, 0)), null).problems())
                    .anyMatch(x -> x.contains("إضافة طبيعة الأرض"));
            // the footprint: more area on ground that is not flat, the base on flat ground or when not known
            var area = with.apply(off, new StationingPolicy.TerrainExtra(StationingPolicy.TerrainExtra.Kind.PERCENT, 50));
            assertThat(area.maxFootprintOn(flat)).isEqualTo(policy.maxFootprintAreaM2());
            assertThat(area.maxFootprintOn(null)).isEqualTo(policy.maxFootprintAreaM2());
            assertThat(area.maxFootprintOn(steep)).isEqualTo(policy.maxFootprintAreaM2() * 1.5);
        }

        @Test
        void slopeColourLimitsAreCheckedAndChangeNoRule() {
            java.util.function.Function<StationingPolicy.SlopeDisplay, StationingPolicy> with = d -> new StationingPolicy(policy.maxFootprintAreaM2(),
                    policy.deploymentRequirement(), policy.primary(), policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(),
                    policy.terrainClassPriority(), policy.terrainAppliesTo(), policy.exception(), policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault(), d);
            assertThat(with.apply(null).problems()).isEqualTo(policy.problems());
            assertThat(with.apply(new StationingPolicy.SlopeDisplay(5, 15)).problems()).isEqualTo(policy.problems());
            assertThat(with.apply(new StationingPolicy.SlopeDisplay(10, 10)).problems()).isEqualTo(policy.problems());
            for (var bad : List.of(new StationingPolicy.SlopeDisplay(0, 30), new StationingPolicy.SlopeDisplay(30, 10), new StationingPolicy.SlopeDisplay(10, 700))) {
                assertThat(with.apply(bad).problems()).anyMatch(p -> p.contains("ألوان الانحدار"));
            }
            var t = TerrainRule.decide(List.of(new TerrainShare("HILLY", 1)), policy);
            var changed = with.apply(new StationingPolicy.SlopeDisplay(1, 2));
            assertThat(DeploymentRules.leg(changed.primary(), changed, 6000.0, TerrainRule.decide(List.of(new TerrainShare("HILLY", 1)), changed)).effectiveMaxM())
                    .isEqualTo(DeploymentRules.leg(policy.primary(), policy, 6000.0, t).effectiveMaxM());
        }

        @Test
        void minAndMaxIsNeverPublishableTheMinimumStays() {
            var mm = new StationingPolicy(policy.maxFootprintAreaM2(), policy.deploymentRequirement(), policy.primary(),
                    policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(), policy.terrainClassPriority(), TerrainAppliesTo.MIN_AND_MAX,
                    policy.exception(), policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault());
            var t = TerrainRule.decide(List.of(new TerrainShare("HILLY", 1)), mm);
            var leg = DeploymentRules.leg(mm.primary(), mm, 6000.0, t);
            assertThat(leg.effectiveMinM()).isEqualTo(7000);
            assertThat(leg.effectiveMaxM()).isEqualTo(10_000);
            assertThat(mm.problems()).containsExactly("إضافة الأرض تمد الحد الأقصى فقط، والحد الأدنى لا يتغير (O-06)");
        }
    }

    @Nested
    @DisplayName("deployment, footprint and occupancy (O-08, O-15)")
    class Deployment {

        @Test
        void legStatuses() {
            var flat = TerrainRule.decide(List.of(new TerrainShare("FLAT", 1)), policy);
            assertThat(DeploymentRules.leg(policy.primary(), policy, null, flat).status()).isEqualTo(LegStatus.NOT_PLACED);
            assertThat(DeploymentRules.leg(policy.primary(), policy, 4999.0, flat).status()).isEqualTo(LegStatus.OUT_OF_RANGE);
            assertThat(DeploymentRules.leg(policy.primary(), policy, 8500.0, flat).status()).isEqualTo(LegStatus.NEEDS_EXCEPTION);
            assertThat(DeploymentRules.leg(policy.primary(), policy, 9001.0, flat).status()).isEqualTo(LegStatus.OUT_OF_RANGE);
        }

        @Test
        void requiredNeedsBothOptionalNoneOrBothNeverOne() {
            assertThat(DeploymentRules.pair(DeploymentRequirement.REQUIRED, true, false)).isNotEmpty();
            assertThat(DeploymentRules.pair(DeploymentRequirement.REQUIRED, true, true)).isEmpty();
            assertThat(DeploymentRules.pair(DeploymentRequirement.OPTIONAL, false, false)).isEmpty();
            assertThat(DeploymentRules.pair(DeploymentRequirement.OPTIONAL, true, true)).isEmpty();
            assertThat(DeploymentRules.pair(DeploymentRequirement.OPTIONAL, false, true)).isNotEmpty();
        }

        @Test
        void maximumFootprintBlocks() {
            assertThat(DeploymentRules.footprintWithin(199_999, policy)).isTrue();
            assertThat(DeploymentRules.footprintWithin(200_001, policy)).isFalse();
        }

        @Test
        void onlyAuthoritativeRecordsOccupyAndAVacatedSiteIsNotAConflict() {
            UUID a = UUID.randomUUID(), j = UUID.randomUUID(), k = UUID.randomUUID();
            UUID u800 = h.id("800"), u802 = h.id("802");
            var records = List.of(
                    new Occupancy(a, u800, Kind.STATIONING, T0.minus(Duration.ofDays(400)), null, "st-1"),
                    new Occupancy(a, u802, Kind.STATIONING, T0.minus(Duration.ofDays(400)), null, "st-2"),
                    new Occupancy(k, u802, Kind.RESERVATION, T0.minus(Duration.ofDays(5)), T0.plus(Duration.ofDays(60)), "RSV-42"),
                    new Occupancy(j, u800, Kind.APPROVED_USE, T0.minus(Duration.ofDays(30)), T0.minus(Duration.ofDays(1)), "expired"));
            // site J has only a (non-input) link and an expired use: not occupied; K is reserved
            assertThat(OccupancyRule.occupiedSites(records, Set.of(u800), T0)).containsExactlyInAnyOrder(a, k);
            // when everyone stationed at A moves, A is not a conflict for this request
            assertThat(OccupancyRule.occupiedSites(records, Set.of(u800, u802), T0)).containsExactly(k);
        }
    }

    @Nested
    @DisplayName("outbound contract and sender (O-01)")
    class Outbound {

        final UUID site = UUID.randomUUID();

        StationingEvent event(StationingEvent.Type type) {
            return StationingEvent.of(type, "800", "SS-TS", site, "FMS-117", T0, T0, "policy-1/rev-1", "RS-2026-0101");
        }

        @Test
        void theContractCarriesTheRequiredFieldsAndAStableIdempotentId() {
            var e = event(StationingEvent.Type.STATIONING_ACTIVATED);
            assertThat(e.payload()).containsKeys("eventId", "schema", "source", "type", "orgExternalId", "siteId", "siteExternalId",
                    "effectiveAt", "recordedAt", "sourceVersion", "auditRef");
            assertThat(e.payload()).containsEntry("schema", "tmrkz.stationing.v1").containsEntry("source", "TMRKZ")
                    .containsEntry("orgExternalId", "800");
            assertThat(event(StationingEvent.Type.STATIONING_ACTIVATED).eventId()).isEqualTo(e.eventId());
            assertThat(event(StationingEvent.Type.TEMPORARY_STATIONING_ENDED).eventId()).isNotEqualTo(e.eventId());
            assertThatThrownBy(() -> StationingEvent.of(StationingEvent.Type.SITE_LINK_CREATED, "", " ", site, null, T0, T0, "v", "ref"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void retriesWithBackoffThenParksAsFailedWithTheReasonAndNeverDrops() {
            var ledger = new MemoryLedger();
            var e = event(StationingEvent.Type.TEMPORARY_STATIONING_STARTED);
            ledger.save(new Delivery(e, State.PENDING, 0, T0, null));
            var sender = new StationingEventSender(ledger, ev -> Destination.Result.retry("الوجهة غير متاحة"));
            Instant now = T0;
            for (int i = 0; i < StationingEventSender.MAX_ATTEMPTS; i++) {
                sender.process(now, 10);
                now = now.plus(Duration.ofMinutes(10));
            }
            Delivery d = ledger.get(e.eventId()).orElseThrow();
            assertThat(d.state()).isEqualTo(State.FAILED);
            assertThat(d.attempts()).isEqualTo(10);
            assertThat(d.lastError()).isEqualTo("الوجهة غير متاحة");
            assertThat(StationingEventSender.backoff(1)).isEqualTo(Duration.ofSeconds(4));
            assertThat(StationingEventSender.backoff(9)).isEqualTo(Duration.ofSeconds(300));
        }

        @Test
        void aPermanentRefusalFailsAtOnceAndAnExceptionIsRetried() {
            var ledger = new MemoryLedger();
            var a = event(StationingEvent.Type.SITE_LINK_CREATED);
            var b = event(StationingEvent.Type.SITE_LINK_ENDED);
            ledger.save(new Delivery(a, State.PENDING, 0, T0, null));
            ledger.save(new Delivery(b, State.PENDING, 0, T0, null));
            new StationingEventSender(ledger, ev -> {
                if (ev.type() == StationingEvent.Type.SITE_LINK_CREATED) {
                    return Destination.Result.refuse("مخطط غير مقبول");
                }
                throw new IllegalStateException("timeout");
            }).process(T0, 10);
            assertThat(ledger.get(a.eventId()).orElseThrow().state()).isEqualTo(State.FAILED);
            assertThat(ledger.get(b.eventId()).orElseThrow()).satisfies(d -> {
                assertThat(d.state()).isEqualTo(State.PENDING);
                assertThat(d.lastError()).contains("timeout");
                assertThat(d.availableAt()).isAfter(T0);
            });
        }

        @Test
        void deliveredOnceAndTheDestinationSeesTheEventId() {
            var ledger = new MemoryLedger();
            var e = event(StationingEvent.Type.STATIONING_ACTIVATED);
            ledger.save(new Delivery(e, State.PENDING, 0, T0, null));
            List<UUID> seen = new ArrayList<>();
            var sender = new StationingEventSender(ledger, ev -> {
                seen.add(ev.eventId());
                return Destination.Result.ok();
            });
            sender.process(T0, 10);
            sender.process(T0.plusSeconds(60), 10);
            assertThat(seen).containsExactly(e.eventId());
            assertThat(ledger.get(e.eventId()).orElseThrow().state()).isEqualTo(State.DELIVERED);
        }

        @Test
        void replayNeedsPermissionAndAReasonAndIsAudited() {
            var ledger = new MemoryLedger();
            var e = event(StationingEvent.Type.STATIONING_CORRECTED);
            ledger.save(new Delivery(e, State.FAILED, 10, T0, "x"));
            var sender = new StationingEventSender(ledger, ev -> Destination.Result.ok());
            assertThatThrownBy(() -> sender.replay(e.eventId(), false, "p", "سبب", T0)).isInstanceOf(SecurityException.class);
            assertThatThrownBy(() -> sender.replay(e.eventId(), true, "p", " ", T0)).isInstanceOf(IllegalArgumentException.class);
            sender.replay(e.eventId(), true, "operator-1", "أُصلحت الوجهة", T0);
            assertThat(ledger.get(e.eventId()).orElseThrow().state()).isEqualTo(State.PENDING);
            assertThat(ledger.audit).containsExactly("REPLAY|operator-1|أُصلحت الوجهة");
        }
    }

    @Nested
    @DisplayName("read contract scope")
    class ReadScope {

        final StationingView v800 = view("800"), v900 = view("900"), v802 = view("802");

        StationingView view(String ext) {
            return new StationingView(h.id(ext), ext, UUID.randomUUID(), null, "PERMANENT", T0, null);
        }

        @Test
        void allowedDescendantDeniedUnrelatedAndCrossBranch() {
            // a consumer scoped to u800 with descendants (resolved scope u800, u900, u1000, u1001, u901)
            var scope = Set.of(h.id("800"), h.id("900"), h.id("1000"), h.id("1001"), h.id("901"));
            var g = StationingFixtures.viewGrant(scope);
            assertThat(StationingReadAccess.filter(List.of(g), List.of(v800, v900, v802))).containsExactly(v800, v900);
            // the cross-branch unit u802 (moved by a u800 request) stays invisible to the u800 scope
            assertThat(StationingReadAccess.visible(List.of(g), h.id("802"))).isFalse();
            // without VIEW nothing is visible even inside the scope
            assertThat(StationingReadAccess.visible(List.of(StationingFixtures.grant(Set.of(Permission.CREATE), scope)), h.id("800"))).isFalse();
            // no grant: denied
            assertThat(StationingReadAccess.visible(List.of(), h.id("800"))).isFalse();
        }
    }

    @Nested
    @DisplayName("slope classification (owner stop-gate decision 2)")
    class SlopeBands {

        final List<StationingPolicy.SlopeClass> fao = StationingPolicyDefaults.FAO_SLOPE_CLASSES;

        @Test
        void halfOpenBandsInTheEncodingsUnitsPutEachCellInOneClass() {
            Map<Integer, String> expected = new LinkedHashMap<>();
            expected.put(0, "FLAT");
            expected.put(199, "FLAT");
            expected.put(200, "UNDULATING");
            expected.put(999, "UNDULATING");
            expected.put(1000, "ROLLING");
            expected.put(1499, "ROLLING");
            expected.put(1500, "HILLY");
            expected.put(2999, "HILLY");
            expected.put(3000, "MOUNTAINOUS");
            expected.put(65534, "MOUNTAINOUS");
            expected.forEach((v, code) -> assertThat(TerrainClassifier.classOf(fao, v).code()).as(v + "").isEqualTo(code));
            assertThat(policy.terrainSlopeClassification().classify(1.99).code()).isEqualTo("FLAT");
            assertThat(policy.terrainSlopeClassification().classify(2.0).code()).isEqualTo("UNDULATING");
            assertThat(policy.terrainSlopeClassification().classify(30.0).code()).isEqualTo("MOUNTAINOUS");
        }

        @Test
        void theInitialValuesAreTheDocumentedFaoGradientsWithoutAllowances() {
            assertThat(fao).extracting(StationingPolicy.SlopeClass::code)
                    .containsExactly("FLAT", "UNDULATING", "ROLLING", "HILLY", "MOUNTAINOUS");
            assertThat(fao).extracting(StationingPolicy.SlopeClass::toPct).containsExactly(2.0, 10.0, 15.0, 30.0, null);
            var none = withClassification(policy.terrainSlopeClassification(), Map.of());
            assertThat(none.problems()).hasSize(5).allMatch(p -> p.contains("لم تُهيأ إضافة فئة الأرض"));
        }

        @Test
        void thresholdsMustBeContiguousFromZeroOpenEndedAndEncodable() {
            List<StationingPolicy.SlopeClass> bad = List.of(
                    new StationingPolicy.SlopeClass("FLAT", "مستوٍ", 0.5, 2.0),
                    new StationingPolicy.SlopeClass("UNDULATING", "متموّج", 2.5, 10.0),
                    new StationingPolicy.SlopeClass("ROLLING", "تضاريس متدرجة", 10, 10.125),
                    new StationingPolicy.SlopeClass("HILLY", "تلال", 10.125, 700.0),
                    new StationingPolicy.SlopeClass("MOUNTAINOUS", "جبلي", 700, 800.0));
            var p = withClassification(new StationingPolicy.SlopeClassification("TEST_TERRAIN", "1", bad), StationingFixtures.allowances());
            assertThat(p.problems()).anyMatch(m -> m.contains("تبدأ من 0"))
                    .anyMatch(m -> m.contains("غير متصلة"))
                    .anyMatch(m -> m.contains("بخانتين عشريتين"))
                    .anyMatch(m -> m.contains("مفتوحة الحد الأعلى"));
            var extra = new LinkedHashMap<>(StationingFixtures.allowances());
            extra.put("ROCKY", 100.0);
            assertThat(withClassification(policy.terrainSlopeClassification(), extra).problems())
                    .containsExactly("إضافة لفئة غير موجودة في تصنيف الميل: ROCKY");
        }

        @Test
        void aCellAreaIsGeodesicOnTheEllipsoid() {
            // one arc-second at 24° N: about 30.8 m north–south by 28.3 m east–west
            assertThat(TerrainClassifier.pixelAreaM2(24, 1.0 / 3600, 1.0 / 3600)).isBetween(865.0, 880.0);
            // at the equator 30.92 m (normal radius) by 30.72 m (meridian radius)
            assertThat(TerrainClassifier.pixelAreaM2(0, 1.0 / 3600, 1.0 / 3600)).isBetween(949.0, 951.0);
        }

        StationingPolicy withClassification(StationingPolicy.SlopeClassification sc, Map<String, Double> allowances) {
            return new StationingPolicy(policy.maxFootprintAreaM2(), policy.deploymentRequirement(), policy.primary(),
                    policy.alternative(), sc, allowances, List.of(), policy.terrainAppliesTo(), policy.exception(),
                    policy.crossBranch(), policy.routing(), policy.deploymentAreaDefault());
        }
    }

    @Nested
    @DisplayName("policy validation")
    class PolicyValidation {
        @org.junit.jupiter.api.Test
        @org.junit.jupiter.api.DisplayName("ADR-115: a policy that measures terrain names its dataset; one that measures none needs no dataset")
        void datasetOnlyWhenTerrainIsMeasured() {
            java.util.function.BiFunction<Boolean, Boolean, StationingPolicy> p = (on, named) -> new StationingPolicy(policy.maxFootprintAreaM2(),
                    policy.deploymentRequirement(),
                    new StationingPolicy.Leg(policy.primary().minM(), policy.primary().maxM(), on, policy.primary().terrainExtra(), policy.primary().minAreaM2(), policy.primary().maxAreaM2()),
                    new StationingPolicy.Leg(policy.alternative().minM(), policy.alternative().maxM(), on, policy.alternative().terrainExtra(), policy.alternative().minAreaM2(), policy.alternative().maxAreaM2()),
                    new StationingPolicy.SlopeClassification(named ? "copernicus-glo30" : null, named ? "2026.11" : null, policy.terrainSlopeClassification().classes()),
                    policy.terrainAllowancesM(), policy.terrainClassPriority(), policy.terrainAppliesTo(), policy.exception(), policy.crossBranch(),
                    policy.routing(), policy.deploymentAreaDefault(), policy.slopeDisplay());
            String rule = "تصنيف الميل يجب أن يذكر مجموعة بيانات الأرض المعتمدة وإصدارها";
            org.assertj.core.api.Assertions.assertThat(p.apply(true, false).problems()).contains(rule);
            org.assertj.core.api.Assertions.assertThat(p.apply(false, false).problems()).doesNotContain(rule);
            org.assertj.core.api.Assertions.assertThat(p.apply(true, true).problems()).doesNotContain(rule);
        }


        @Test
        void theDemonstrationPolicyIsValid() {
            assertThat(policy.problems()).isEmpty();
        }

        @Test
        void invalidValuesAreRefused() {
            var bad = new StationingPolicy(0, DeploymentRequirement.OPTIONAL, new StationingPolicy.Leg(8000, 5000, true),
                    policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(), List.of("FLAT", "FLAT", "UNKNOWN"), TerrainAppliesTo.MAX_ONLY,
                    new StationingPolicy.DistanceException(true, 0), new CrossBranch(true, List.of(), false),
                    new Routing(StartAt.SELF, policy.routing().levels().stream().filter(l -> !l.finalStage()).toList()), null);
            assertThat(bad.problems()).hasSize(7);
        }

        @Test
        void theSingleClickDeploymentAreaDefaultIsOptionalAndBounded() {
            assertThat(policy.deploymentAreaDefault()).isNull(); // not configured is a valid policy
            assertThat(withDefault(new DeploymentAreaDefault(Shape.SQUARE, 90_000)).problems()).isEmpty();
            assertThat(withDefault(new DeploymentAreaDefault(Shape.CIRCLE, StationingPolicy.MAX_DEPLOYMENT_AREA_DEFAULT_M2)).problems()).isEmpty();
            // deployment areas have no footprint maximum
            assertThat(withDefault(new DeploymentAreaDefault(Shape.SQUARE, policy.maxFootprintAreaM2() * 10)).problems()).isEmpty();

            assertThat(withDefault(new DeploymentAreaDefault(null, 90_000)).problems())
                    .containsExactly("شكل المنطقة الابتدائية لمنطقة الانتشار مطلوب (مربع أو دائرة)");
            for (double a : new double[] {0, -1, Double.NaN}) {
                assertThat(withDefault(new DeploymentAreaDefault(Shape.SQUARE, a)).problems()).as("" + a)
                        .containsExactly("مساحة المنطقة الابتدائية لمنطقة الانتشار يجب أن تكون أكبر من صفر");
            }
            assertThat(withDefault(new DeploymentAreaDefault(Shape.CIRCLE, 25_000_001)).problems())
                    .containsExactly("مساحة المنطقة الابتدائية لمنطقة الانتشار لا تتجاوز 25 كم² (25000000 م²): 25000001 م²");
            assertThat(withDefault(new DeploymentAreaDefault(Shape.CIRCLE, Double.POSITIVE_INFINITY)).problems()).hasSize(1);
        }

        @Test
        void aVersionStoredBeforeTheDeploymentAreaDefaultReadsItAsNotConfigured() {
            Json json = new Json();
            ObjectNode stored = (ObjectNode) json.tree(withDefault(new DeploymentAreaDefault(Shape.SQUARE, 90_000)));
            assertThat(stored.path("deploymentAreaDefault").path("shape").asText()).isEqualTo("SQUARE");
            assertThat(stored.path("deploymentAreaDefault").path("areaM2").asDouble()).isEqualTo(90_000);
            stored.remove("deploymentAreaDefault"); // the jsonb of a version published before the value existed
            StationingPolicy legacy = json.read(stored.toString(), StationingPolicy.class);
            assertThat(legacy.deploymentAreaDefault()).isNull();
            assertThat(legacy).isEqualTo(policy);
            assertThat(legacy.problems()).isEmpty();
        }

        @Test
        void theVersionChangesListTheDeploymentAreaDefault() {
            Json json = new Json();
            var square = withDefault(new DeploymentAreaDefault(Shape.SQUARE, 90_000));
            var changes = StationingPolicyStore.diff(json.tree(policy), json.tree(square));
            assertThat(changes).extracting(StationingPolicyStore.Change::key).containsExactly("deploymentAreaDefault");
            assertThat(changes.get(0).previous().isNull()).isTrue();
            assertThat(changes.get(0).current().path("areaM2").asDouble()).isEqualTo(90_000);
            assertThat(StationingPolicyStore.diff(json.tree(square), json.tree(policy))).extracting(StationingPolicyStore.Change::key)
                    .containsExactly("deploymentAreaDefault"); // removing it (back to not configured) is a change too
            var circle = withDefault(new DeploymentAreaDefault(Shape.CIRCLE, 90_000));
            assertThat(StationingPolicyStore.diff(json.tree(square), json.tree(circle))).hasSize(1);
            assertThat(StationingPolicyStore.diff(json.tree(policy), json.tree(policy))).isEmpty();
        }

        StationingPolicy withDefault(DeploymentAreaDefault d) {
            return new StationingPolicy(policy.maxFootprintAreaM2(), policy.deploymentRequirement(), policy.primary(),
                    policy.alternative(), policy.terrainSlopeClassification(), policy.terrainAllowancesM(), policy.terrainClassPriority(),
                    policy.terrainAppliesTo(), policy.exception(), policy.crossBranch(), policy.routing(), d);
        }
    }

    /** In-memory {@link StationingEventSender.Ledger} (the stationing outbox table comes with the schema work). */
    static final class MemoryLedger implements StationingEventSender.Ledger {

        final Map<UUID, Delivery> rows = new LinkedHashMap<>();
        final List<String> audit = new ArrayList<>();

        @Override
        public List<Delivery> due(Instant now, int max) {
            return rows.values().stream().filter(d -> d.state() == State.PENDING && !d.availableAt().isAfter(now)).limit(max).toList();
        }

        @Override
        public Optional<Delivery> get(UUID eventId) {
            return Optional.ofNullable(rows.get(eventId));
        }

        @Override
        public void save(Delivery d) {
            rows.put(d.event().eventId(), d);
        }

        @Override
        public void audit(UUID eventId, String action, String by, String reason, Instant at) {
            audit.add(action + "|" + by + "|" + reason);
        }
    }

    @SuppressWarnings("unused")
    private static Map<String, String> none() {
        return new HashMap<>();
    }
}
