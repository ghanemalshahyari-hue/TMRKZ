package ae.mover.maplibrary;

import java.util.Map;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessService;
import ae.mover.common.Json;
import ae.mover.security.Actor;

/** «المباني والطرق» (ADR-157): what the open map data records inside an area, for everyone who is signed in; the file is the administrator's. */
@RestController
@RequestMapping("/api/v1/map/land")
public class LandDataController {

    private final AccessService access;
    private final LandDataService land;
    private final Json json;

    public LandDataController(AccessService access, LandDataService land, Json json) {
        this.access = access;
        this.land = land;
        this.json = json;
    }

    /** A GeoJSON polygon or multi-polygon in degrees. */
    public record AreaInput(Map<String, Object> geometry) {
    }

    @GetMapping
    public Map<String, Object> about(Actor actor) {
        return land.about();
    }

    @PostMapping("/inside")
    public LandDataService.Inside inside(Actor actor, @RequestBody AreaInput in) {
        return land.inside(in == null || in.geometry() == null ? null : json.tree((Object) in.geometry()));
    }

    @DeleteMapping("/{no}")
    public void remove(Actor actor, @PathVariable int no) {
        land.remove(access.context(actor), no);
    }
}
