package ae.mover.stationing;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessContext;
import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/**
 * Re-stationing requests of Model V3 (ADR-033): draft, checks, submission, stage decisions, activation; and their
 * lifecycle (ADR-034): cancellation before activation, cancellation before start, early return, extensions. Every
 * operation is authorised on the server ({@link RestationingService}, {@link RestationingLifecycle},
 * {@link ae.mover.access.AccessContext} confirmed by OpenFGA); the page only shows what the response allows.
 */
@RestController
@RequestMapping("/api/v1/restationing-requests")
public class RestationingController {

    private final AccessService access;
    private final RestationingService service;
    private final RestationingLifecycle lifecycle;
    private final Clock clock;

    public RestationingController(AccessService access, RestationingService service, RestationingLifecycle lifecycle, Clock clock) {
        this.access = access;
        this.service = service;
        this.lifecycle = lifecycle;
        this.clock = clock;
    }

    private Map<String, Object> view(AccessContext ctx, UUID id) {
        return lifecycle.decorate(ctx, service.view(ctx, id, clock.instant()), clock.instant());
    }

    @GetMapping
    public List<Map<String, Object>> list(Actor actor, @RequestParam(required = false) String state) {
        var ctx = access.context(actor);
        return lifecycle.markPending(ctx, service.list(ctx, state));
    }

    @PostMapping
    public Map<String, Object> create(Actor actor, @RequestBody RestationingService.CreateInput in) {
        var ctx = access.context(actor);
        UUID id = service.create(ctx, in, clock.instant());
        return view(ctx, id);
    }

    @GetMapping("/units")
    public List<Map<String, Object>> units(Actor actor) {
        return service.requestableUnits(access.context(actor));
    }

    /**
     * Occupied ground in red while placing a site or an area: number and shape only, no unit (ADR-113). With {@code request}:
     * around that request, its own units' camps free — for the approver correcting an area himself (ADR-117).
     */
    @GetMapping("/occupied-ground")
    public List<RestationingChecks.OccupiedGround> occupiedGround(Actor actor, @RequestParam(required = false) List<UUID> moving,
                                                                  @RequestParam(required = false) UUID request) {
        if (request != null) {
            return service.occupiedGroundFor(access.context(actor), request, clock.instant());
        }
        return service.occupiedGround(access.context(actor), moving, clock.instant());
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(Actor actor, @PathVariable UUID id) {
        return view(access.context(actor), id);
    }

    @PutMapping("/{id}/content")
    public Map<String, Object> edit(Actor actor, @PathVariable UUID id, @RequestBody RestationingService.ContentInput in,
                                    @RequestParam(required = false) Integer version, @RequestParam(defaultValue = "false") boolean auto) {
        var ctx = access.context(actor);
        service.edit(ctx, id, in, version, auto, clock.instant());
        return view(ctx, id);
    }

    /** «حذف المسودة»: a request never sent is removed (ADR-125). */
    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    public Map<String, Object> deleteDraft(Actor actor, @PathVariable UUID id) {
        service.deleteDraft(access.context(actor), id, clock.instant());
        return Map.of("deleted", id.toString());
    }

    /** «تعديل وإعادة الإرسال»: a new draft with the content of a rejected request, which stays in the record (ADR-139). */
    @PostMapping("/{id}/resend")
    public Map<String, Object> resend(Actor actor, @PathVariable UUID id) {
        var ctx = access.context(actor);
        return view(ctx, service.resend(ctx, id, clock.instant()));
    }

    /** «ختم عمليات الوحدة» and «ختم الاعتماد النهائي» of the request (ADR-055): visual stamps from the recorded approvals. */
    /** «تعديل بنفسي»: the current stage's approver corrects a deployment area during review (ADR-117). */
    /** Sent «للعلم» to the units named since its final approval, when none were named then (owner, 29 Nov 2026). */
    @PostMapping("/{id}/fyi-again")
    public Map<String, Object> fyiAgain(Actor actor, @PathVariable UUID id) {
        var ctx = access.context(actor);
        service.fyiAgain(ctx, id, clock.instant());
        return view(ctx, id);
    }

    @PostMapping("/{id}/approver-edit")
    public Map<String, Object> approverEdit(Actor actor, @PathVariable UUID id, @RequestBody RestationingService.ApproverEditInput in) {
        var ctx = access.context(actor);
        service.approverEdit(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    @GetMapping("/{id}/stamps")
    public Map<String, Object> stamps(Actor actor, @PathVariable UUID id) {
        return service.stamps(access.context(actor), id);
    }

    /** The submission checks of the current content (validation against the policy version, never a recommendation). */
    @GetMapping("/{id}/checks")
    public Map<String, Object> checks(Actor actor, @PathVariable UUID id) {
        return service.checks(access.context(actor), id, clock.instant());
    }

    /** First submission, resubmission after a return, or confirmation after a hierarchy change (reason required then). */
    @PostMapping("/{id}/submit")
    public Map<String, Object> submit(Actor actor, @PathVariable UUID id, @RequestBody(required = false) RestationingService.ReasonInput in) {
        var ctx = access.context(actor);
        service.submit(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    /** APPROVE, RETURN or REJECT on the current stage. */
    @PostMapping("/{id}/decision")
    public Map<String, Object> decide(Actor actor, @PathVariable UUID id, @RequestBody RestationingService.DecisionInput in) {
        var ctx = access.context(actor);
        service.decide(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    /**
     * ADR-095 compatibility: activation is part of final approval. The endpoint is retained so an older client does not 404,
     * but it no longer progresses state. A still-pending APPROVED_NOT_ACTIVATED request is a transient state inside the
     * final-approval transaction; the call returns the request's current view.
     */
    @PostMapping("/{id}/activate")
    public Map<String, Object> activate(Actor actor, @PathVariable UUID id, @RequestBody(required = false) RestationingService.ReasonInput in) {
        var ctx = access.context(actor);
        service.activate(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    // ---- lifecycle (ADR-034) --------------------------------------------------------------------------------

    @PostMapping("/{id}/cancellation")
    public Map<String, Object> askCancellation(Actor actor, @PathVariable UUID id, @RequestBody RestationingLifecycle.AskInput in) {
        var ctx = access.context(actor);
        lifecycle.askCancellation(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    /** A4: ask to cancel an activated temporary before its start. */
    @PostMapping("/{id}/start-cancellation")
    public Map<String, Object> askStartCancellation(Actor actor, @PathVariable UUID id, @RequestBody RestationingLifecycle.AskInput in) {
        var ctx = access.context(actor);
        lifecycle.askStartCancellation(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    /** D12: ask to end a temporary in force early. */
    @PostMapping("/{id}/early-return")
    public Map<String, Object> askEarlyReturn(Actor actor, @PathVariable UUID id, @RequestBody RestationingLifecycle.AskInput in) {
        var ctx = access.context(actor);
        lifecycle.askEarlyReturn(ctx, id, in, clock.instant());
        return view(ctx, id);
    }

    /** APPROVE or REJECT (with a reason) on a pending action, by another human holding its right. */
    @PostMapping("/{id}/actions/{actionId}/decision")
    public Map<String, Object> decideAction(Actor actor, @PathVariable UUID id, @PathVariable UUID actionId,
                                            @RequestBody RestationingLifecycle.DecideInput in) {
        var ctx = access.context(actor);
        lifecycle.decide(ctx, id, actionId, in, clock.instant());
        return view(ctx, id);
    }

    /** D10: prepare an extension of a temporary stationing (a draft of its own, submitted and decided as usual). */
    @PostMapping("/{id}/extensions")
    public Map<String, Object> createExtension(Actor actor, @PathVariable UUID id, @RequestBody RestationingLifecycle.ExtensionInput in) {
        var ctx = access.context(actor);
        UUID ext = lifecycle.createExtension(ctx, id, in, clock.instant());
        return view(ctx, ext);
    }
}
