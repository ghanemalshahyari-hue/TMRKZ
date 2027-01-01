package ae.mover.stationing;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/** «اعتماد مقدّم الطلب لطلبه» (ADR-171): the units where a requester may approve the stages of his own request. */
@RestController
@RequestMapping("/api/v1/stationing/self-approval")
public class SelfApprovalController {

    private final AccessService access;
    private final SelfApprovals rules;

    public SelfApprovalController(AccessService access, SelfApprovals rules) {
        this.access = access;
        this.rules = rules;
    }

    @GetMapping
    public List<Map<String, Object>> list(Actor actor) {
        return rules.list(access.context(actor));
    }

    /** Who would benefit from this choice now; nothing is saved. */
    @PostMapping("/people")
    public List<String> people(Actor actor, @RequestBody SelfApprovals.RuleInput in) {
        return rules.people(access.context(actor), in);
    }

    @PutMapping
    public List<Map<String, Object>> save(Actor actor, @RequestBody SelfApprovals.RuleInput in) {
        return rules.save(access.context(actor), in);
    }

    @DeleteMapping("/{unit}")
    public List<Map<String, Object>> remove(Actor actor, @PathVariable UUID unit) {
        return rules.remove(access.context(actor), unit);
    }
}
