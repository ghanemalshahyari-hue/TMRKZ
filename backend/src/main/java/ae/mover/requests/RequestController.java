package ae.mover.requests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import ae.mover.access.AccessService;
import ae.mover.access.Permission;
import ae.mover.attachments.AttachmentService;
import ae.mover.common.PageResult;
import ae.mover.requests.Commands.ChangeRequestInput;
import ae.mover.requests.Commands.CloseInput;
import ae.mover.requests.Commands.DecisionInput;
import ae.mover.requests.Commands.DraftInput;
import ae.mover.requests.Commands.SubmitInput;
import ae.mover.reservations.ExecutionService;
import ae.mover.security.Actor;

@RestController
@RequestMapping("/api/v1")
public class RequestController {

    private final AccessService access;
    private final RequestTypes types;
    private final RequestService requests;
    private final RequestViews views;
    private final DecisionService decisions;
    private final ExecutionService execution;
    private final AttachmentService attachments;
    private final ae.mover.signing.SigningJobs signingJobs;
    private final SiteRequestActions siteActions;
    private final CommunicationService communications;
    private final RevisionChanges changes;
    private final RelocationService relocations;

    public RequestController(AccessService access, RequestTypes types, RequestService requests, RequestViews views,
                             DecisionService decisions, ExecutionService execution, AttachmentService attachments,
                             ae.mover.signing.SigningJobs signingJobs, SiteRequestActions siteActions,
                             CommunicationService communications, RevisionChanges changes, RelocationService relocations) {
        this.access = access;
        this.relocations = relocations;
        this.changes = changes;
        this.communications = communications;
        this.siteActions = siteActions;
        this.types = types;
        this.requests = requests;
        this.views = views;
        this.decisions = decisions;
        this.execution = execution;
        this.attachments = attachments;
        this.signingJobs = signingJobs;
    }

    @PostMapping("/request-types")
    public Map<String, Object> createRequestType(Actor actor, @RequestBody RequestTypes.NewType in) {
        return types.create(access.context(actor), in);
    }

    @DeleteMapping("/request-types/{code}")
    public ResponseEntity<Void> removeRequestType(Actor actor, @PathVariable String code) {
        types.remove(access.context(actor), code);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/request-types")
    public List<RequestTypes.TypeView> requestTypes(Actor actor) {
        access.context(actor).requireAny(Permission.VIEW, Permission.VIEW_SUMMARY, Permission.CREATE, Permission.CONFIGURE);
        return types.views();
    }

    /** The site menu and the site panel: which administrative use requests this person may start from the site. */
    @GetMapping("/sites/{id}/request-actions")
    public SiteRequestActions.View siteRequestActions(Actor actor, @PathVariable UUID id) {
        var ctx = access.context(actor);
        ctx.requireAny(Permission.VIEW, Permission.VIEW_SUMMARY, Permission.MANAGE_FACILITIES);
        return siteActions.forSite(ctx, id);
    }

    @GetMapping("/requests")
    public PageResult<RequestViews.RequestListItem> list(Actor actor, @RequestParam(required = false) String status,
                                                         @RequestParam(required = false) String q,
                                                         @RequestParam(required = false) Integer page,
                                                         @RequestParam(required = false) Integer size,
                                                         @RequestParam(required = false, defaultValue = "false") boolean excludeDrafts,
                                                         @RequestParam(required = false, defaultValue = "false") boolean mine,
                                                         @RequestParam(required = false) String type,
                                                         @RequestParam(required = false) String from,
                                                         @RequestParam(required = false) String to,
                                                         @RequestParam(required = false) String sort,
                                                         @RequestParam(required = false) String dir) {
        return views.list(access.context(actor), status, page, size, new RequestViews.ListFilter(q, excludeDrafts, mine, type, from, to), sort, dir);
    }

    /** How many requests of each status match the same filters, within the person's scope: the list's status tabs. */
    @GetMapping("/requests/counts")
    public Map<String, Long> counts(Actor actor, @RequestParam(required = false) String q,
                                    @RequestParam(required = false, defaultValue = "false") boolean excludeDrafts,
                                    @RequestParam(required = false, defaultValue = "false") boolean mine,
                                    @RequestParam(required = false) String type,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to) {
        return views.counts(access.context(actor), new RequestViews.ListFilter(q, excludeDrafts, mine, type, from, to));
    }

    @PostMapping("/requests")
    public RequestViews.RequestDetail create(Actor actor, @RequestBody DraftInput in) {
        var ctx = access.context(actor);
        return views.detail(ctx, requests.create(ctx, in));
    }

    @GetMapping("/requests/{id}")
    public RequestViews.RequestDetail detail(Actor actor, @PathVariable UUID id) {
        return views.detail(access.context(actor), id);
    }

    @GetMapping("/requests/{id}/boundaries")
    public Map<String, Object> boundaries(Actor actor, @PathVariable UUID id, @RequestParam(required = false) Integer revision) {
        return views.boundaries(access.context(actor), id, revision);
    }

    @PatchMapping("/requests/{id}/draft")
    public RequestViews.RequestDetail updateDraft(Actor actor, @PathVariable UUID id, @RequestBody DraftInput in,
                                                  @RequestParam(defaultValue = "false") boolean auto) {
        var ctx = access.context(actor);
        requests.updateDraft(ctx, id, in, auto);
        return views.detail(ctx, id);
    }

    @PostMapping("/requests/{id}/submit")
    public RequestViews.RequestDetail submit(Actor actor, @PathVariable UUID id, @RequestBody SubmitInput in,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return requests.submit(access.context(actor), id, in, key);
    }

    /** The relocation proposal of a request (organisation, current site, proposed location). */
    @GetMapping("/requests/{id}/relocation")
    public RelocationService.View relocation(Actor actor, @PathVariable UUID id) {
        return relocations.get(access.context(actor), id);
    }

    @org.springframework.web.bind.annotation.PutMapping("/requests/{id}/relocation")
    public RelocationService.View saveRelocation(Actor actor, @PathVariable UUID id, @RequestBody RelocationService.Input in) {
        return relocations.save(access.context(actor), id, in);
    }

    /** What changed between a submitted revision and the one before it (default: the latest). */
    @GetMapping("/requests/{id}/changes")
    public RevisionChanges.Comparison changes(Actor actor, @PathVariable UUID id, @RequestParam(required = false) Integer revision) {
        return changes.compare(access.context(actor), id, revision);
    }

    /** Recorded communications of the request's decisions (full view only). */
    @GetMapping("/requests/{id}/communications")
    public List<CommunicationService.View> communications(Actor actor, @PathVariable UUID id) {
        return communications.list(access.context(actor), id);
    }

    @PostMapping("/requests/{id}/communications")
    public List<CommunicationService.View> communicate(Actor actor, @PathVariable UUID id, @RequestBody CommunicationService.Input in,
                                                       @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return communications.record(access.context(actor), id, in, key);
    }

    @PostMapping("/requests/{id}/close")
    public RequestViews.RequestDetail close(Actor actor, @PathVariable UUID id, @RequestBody(required = false) CloseInput in,
                                            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return execution.close(access.context(actor), id, in == null ? new CloseInput(null, null, null) : in, key);
    }

    @PostMapping(value = "/requests/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public RequestViews.AttachmentView upload(Actor actor, @PathVariable UUID id, @RequestParam("fieldId") String fieldId,
                                              @RequestParam("file") MultipartFile file) throws IOException {
        return attachments.upload(access.context(actor), id, fieldId, file.getOriginalFilename(), file.getBytes());
    }

    @GetMapping("/attachments/{id}/content")
    public ResponseEntity<byte[]> download(Actor actor, @PathVariable UUID id) {
        AttachmentService.Download d = attachments.download(access.context(actor), id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.fileName(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(d.contentType()))
                .body(d.content());
    }

    @PostMapping("/reservations/{id}/change-requests")
    public RequestViews.RequestDetail changeRequest(Actor actor, @PathVariable UUID id, @RequestBody ChangeRequestInput in) {
        var ctx = access.context(actor);
        return views.detail(ctx, requests.changeRequest(ctx, id, in.typeCode()));
    }

    // ---- tasks --------------------------------------------------------------------------------------

    @GetMapping("/tasks")
    public List<DecisionService.TaskItem> tasks(Actor actor) {
        return decisions.myTasks(access.context(actor));
    }

    @GetMapping("/tasks/{id}/approval-document")
    public DecisionService.ApprovalDocumentPreview approvalDocument(Actor actor, @PathVariable UUID id) {
        return decisions.approvalDocument(access.context(actor), id);
    }

    /** Re-validates the certificate signature and seal of the request's approval document now. */
    @GetMapping("/requests/{id}/approval-document/verification")
    public java.util.Map<String, Object> verifyApprovalDocument(Actor actor, @PathVariable UUID id) {
        return views.verifyApprovalDocument(access.context(actor), id);
    }

    public record SigningInput(Integer expectedRevision) {
    }

    /** Certificate signature of the approval document (PKI mode), before the decision publishes it. */
    @PostMapping("/tasks/{id}/signing")
    public ae.mover.signing.SigningJobs.JobView sign(Actor actor, @PathVariable UUID id, @RequestBody SigningInput in) {
        return decisions.signForTask(access.context(actor), id, in == null ? null : in.expectedRevision());
    }

    @PostMapping("/tasks/{id}/decision")
    public RequestViews.RequestDetail decide(Actor actor, @PathVariable UUID id, @RequestBody DecisionInput in,
                                             @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        try {
            return decisions.decide(access.context(actor), id, in, key);
        } catch (ae.mover.common.ApiException e) {
            // a signature that this decision could not publish stays on record, marked unpublished with the reason
            if (in != null && in.signingJobId() != null && e.code() != ae.mover.common.ErrorCode.SIGNATURE_REQUIRED) {
                try {
                    signingJobs.unpublished(UUID.fromString(in.signingJobId()), e.code().name() + ": " + e.getMessage());
                } catch (IllegalArgumentException ignored) {
                    // not an identifier: nothing to record
                }
            }
            throw e;
        }
    }
}
