package ae.mover.stationing;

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

import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/** «تقسيم المنطقة إلى أجزاء» (ADR-148). */
@RestController
@RequestMapping("/api/v1/land-parts")
public class LandPartController {

    private final AccessService access;
    private final LandParts parts;

    public LandPartController(AccessService access, LandParts parts) {
        this.access = access;
        this.parts = parts;
    }

    @GetMapping
    public Map<String, Object> view(Actor actor, @RequestParam(required = false) UUID site, @RequestParam(required = false) UUID area, @RequestParam(required = false) UUID part) {
        return parts.view(access.context(actor), new LandParts.Ground(site, area, part));
    }

    @GetMapping("/unit/{unit}")
    public Map<String, Object> ofUnit(Actor actor, @PathVariable UUID unit) {
        return parts.ofUnit(access.context(actor), unit);
    }

    @PostMapping("/check")
    public LandParts.Check check(Actor actor, @RequestBody LandParts.PartInput in) {
        return parts.check(access.context(actor), in);
    }

    @PostMapping
    public Map<String, Object> give(Actor actor, @RequestBody LandParts.PartInput in) {
        return parts.give(access.context(actor), in);
    }

    /** The land after one cut; nothing is saved (ADR-150). */
    @PostMapping("/cut")
    public Map<String, Object> cut(Actor actor, @RequestBody LandParts.CutInput in) {
        return parts.cut(access.context(actor), in);
    }

    /** Every piece with its unit, with one press: all or none. */
    @PostMapping("/many")
    public Map<String, Object> giveAll(Actor actor, @RequestBody LandParts.ManyInput in) {
        return parts.giveAll(access.context(actor), in);
    }

    @PutMapping("/gap/{site}")
    public Map<String, Object> gap(Actor actor, @PathVariable UUID site, @RequestBody LandParts.GapInput in) {
        parts.gap(access.context(actor), site, in);
        return parts.view(access.context(actor), new LandParts.Ground(site, null, null));
    }

    @PostMapping("/{id}/end")
    public Map<String, Object> end(Actor actor, @PathVariable UUID id, @RequestBody LandParts.EndInput in) {
        parts.end(access.context(actor), id, in);
        return Map.of("ended", true);
    }

    @PostMapping("/{id}/request")
    public Map<String, Object> request(Actor actor, @PathVariable UUID id) {
        return parts.request(access.context(actor), id);
    }
}
