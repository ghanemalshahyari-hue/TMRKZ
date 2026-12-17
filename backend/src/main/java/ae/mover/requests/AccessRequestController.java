package ae.mover.requests;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/** Asking for permissions (ADR-044): open to anyone signed in, for themselves; deciding is checked by the engine. */
@RestController
@RequestMapping("/api/v1/access-requests")
public class AccessRequestController {

    private final AccessRequestService requests;
    private final AccessService access;

    public AccessRequestController(AccessRequestService requests, AccessService access) {
        this.requests = requests;
        this.access = access;
    }

    @GetMapping("/mine")
    public Map<String, Object> mine(Actor actor) {
        return requests.mine(access.context(actor));
    }

    @PostMapping
    public Map<String, Object> submit(Actor actor, @RequestBody AccessRequestService.NewRequest in) {
        return requests.submit(access.context(actor), in);
    }

    @PostMapping("/{id}/resubmit")
    public Map<String, Object> resubmit(Actor actor, @PathVariable UUID id, @RequestBody AccessRequestService.NewRequest in) {
        return requests.resubmit(access.context(actor), id, in);
    }

    @GetMapping("/offer")
    public List<Map<String, Object>> offer(Actor actor) {
        return requests.offer(access.context(actor));
    }

    @PutMapping("/offer")
    public List<Map<String, Object>> saveOffer(Actor actor, @RequestBody Map<String, Object> offer) {
        return requests.saveOffer(access.context(actor), offer);
    }

    @GetMapping("/inbox")
    public List<Map<String, Object>> inbox(Actor actor) {
        return requests.inbox(access.context(actor));
    }

    @PostMapping("/{id}/decision")
    public Map<String, Object> decide(Actor actor, @PathVariable UUID id, @RequestBody AccessRequestService.Decide in) {
        return requests.decide(access.context(actor), id, in);
    }

    /** Followed, not decided now: advised on and waiting for another approver; and, for a final approver, still with the unit. */
    @GetMapping("/following")
    public Map<String, Object> following(Actor actor) {
        return requests.following(access.context(actor));
    }

    public record Why(String reason) {
    }

    @PostMapping("/{id}/bypass")
    public Map<String, Object> bypass(Actor actor, @PathVariable UUID id, @RequestBody(required = false) Why in) {
        return requests.bypass(access.context(actor), id, in == null ? null : in.reason());
    }

    @PostMapping("/{id}/withdraw")
    public Map<String, Object> withdraw(Actor actor, @PathVariable UUID id) {
        return requests.withdraw(access.context(actor), id);
    }

    /** «الصلاحيات التي ستصبح فعالة» before the final approval (ADR-069): what would be written, nothing written. */
    @PostMapping("/{id}/preview")
    public Map<String, Object> preview(Actor actor, @PathVariable UUID id, @RequestBody AccessRequestService.Preview in) {
        return requests.preview(access.context(actor), id, in);
    }

    /** The units the final approver may anchor a role at: the person's main-unit branch, with HR levels (ADR-069). */
    @GetMapping("/{id}/scope-tree")
    public Map<String, Object> scopeTree(Actor actor, @PathVariable UUID id) {
        return requests.scopeTree(access.context(actor), id);
    }
}
