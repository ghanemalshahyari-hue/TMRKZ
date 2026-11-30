package ae.mover.system;

import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/** «البدء من جديد» (ADR-126): delete units with their branches, every request, or one request from its page. */
@RestController
@RequestMapping("/api/v1")
public class StartFreshController {

    private final AccessService access;
    private final StartFreshService service;

    public StartFreshController(AccessService access, StartFreshService service) {
        this.access = access;
        this.service = service;
    }

    @GetMapping("/start-fresh/units")
    public Map<String, Object> units(Actor actor) {
        return service.units(access.context(actor));
    }

    @PostMapping("/start-fresh/units/preview")
    public Map<String, Object> previewUnits(Actor actor, @RequestBody(required = false) StartFreshService.UnitsInput in) {
        return service.previewUnits(access.context(actor), in);
    }

    @PostMapping("/start-fresh/units/delete")
    public Map<String, Object> deleteUnits(Actor actor, @RequestBody(required = false) StartFreshService.UnitsInput in) {
        return service.deleteUnits(access.context(actor), in);
    }

    @GetMapping("/start-fresh/requests/preview")
    public Map<String, Object> previewRequests(Actor actor) {
        return service.previewRequests(access.context(actor));
    }

    @PostMapping("/start-fresh/requests/delete")
    public Map<String, Object> deleteRequests(Actor actor, @RequestBody(required = false) StartFreshService.ConfirmInput in) {
        return service.deleteAllRequests(access.context(actor), in);
    }

    @PostMapping("/restationing-requests/{id}/purge")
    public Map<String, Object> purgeRestationing(Actor actor, @PathVariable UUID id, @RequestBody(required = false) StartFreshService.ReasonInput in) {
        return service.deleteRestationing(access.context(actor), id, in);
    }

    @PostMapping("/requests/{id}/purge")
    public Map<String, Object> purgeRequest(Actor actor, @PathVariable UUID id, @RequestBody(required = false) StartFreshService.ReasonInput in) {
        return service.deleteRequest(access.context(actor), id, in);
    }
}
