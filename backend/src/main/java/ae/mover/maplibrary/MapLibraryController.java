package ae.mover.maplibrary;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import jakarta.servlet.http.HttpServletRequest;

/** «إدارة الخرائط» for the system administrator, and the published maps for every map page (ADR-155). */
@RestController
@RequestMapping("/api/v1/map/library")
public class MapLibraryController {

    private final AccessService access;
    private final MapLibraryService library;

    public MapLibraryController(AccessService access, MapLibraryService library) {
        this.access = access;
        this.library = library;
    }

    @GetMapping
    public Map<String, Object> list(Actor actor) {
        return library.list(access.context(actor));
    }

    @GetMapping("/published")
    public List<Map<String, Object>> published(Actor actor) {
        return library.published(actor);
    }

    /** Read in pieces (HTTP ranges): a map file is far larger than what a page needs of it. A converted file never changes under its name. */
    @GetMapping("/{id}/files/{name}")
    public ResponseEntity<Resource> file(Actor actor, @PathVariable UUID id, @PathVariable String name) {
        Path f = library.file(actor, id, name);
        return ResponseEntity.ok().contentType(name.endsWith(".geojson") ? MediaType.APPLICATION_JSON : MediaType.APPLICATION_OCTET_STREAM)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate()).eTag("\"" + name + "\"").header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(f));
    }

    @PostMapping("/uploads")
    public Map<String, Object> begin(Actor actor, @RequestBody MapLibraryService.NewUpload in) {
        return library.begin(access.context(actor), in);
    }

    @PutMapping(value = "/uploads/{id}/files/{index}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public Map<String, Object> part(Actor actor, @PathVariable UUID id, @PathVariable int index, @RequestParam long offset, HttpServletRequest request) throws IOException {
        return library.part(access.context(actor), id, index, offset, request.getInputStream());
    }

    @PostMapping("/uploads/{id}/finish")
    public Map<String, Object> finish(Actor actor, @PathVariable UUID id) {
        return library.finish(access.context(actor), id);
    }

    @DeleteMapping("/uploads/{id}")
    public void cancel(Actor actor, @PathVariable UUID id) {
        library.cancel(access.context(actor), id);
    }

    @PostMapping("/{id}/publish")
    public Map<String, Object> publish(Actor actor, @PathVariable UUID id) {
        return library.publish(access.context(actor), id);
    }

    @PostMapping("/{id}/hide")
    public Map<String, Object> hide(Actor actor, @PathVariable UUID id) {
        return library.hide(access.context(actor), id);
    }

    @PostMapping("/{id}/archive")
    public Map<String, Object> archive(Actor actor, @PathVariable UUID id) {
        return library.archive(access.context(actor), id);
    }

    public record DefaultInput(boolean on) {
    }

    @PostMapping("/{id}/default")
    public Map<String, Object> setDefault(Actor actor, @PathVariable UUID id, @RequestBody DefaultInput in) {
        return library.setDefault(access.context(actor), id, in.on());
    }

    @PostMapping("/{id}/settings")
    public Map<String, Object> settings(Actor actor, @PathVariable UUID id, @RequestBody MapLibraryService.SettingsInput in) {
        return library.settings(access.context(actor), id, in);
    }

    @PostMapping("/{id}/convert")
    public Map<String, Object> convert(Actor actor, @PathVariable UUID id, @RequestBody MapLibraryService.PlaceInput in) {
        return library.convertAgain(access.context(actor), id, in);
    }

    @PostMapping("/{id}/check")
    public Map<String, Object> check(Actor actor, @PathVariable UUID id) {
        return library.check(access.context(actor), id);
    }

    @GetMapping("/{id}/history")
    public List<Map<String, Object>> history(Actor actor, @PathVariable UUID id) {
        return library.history(access.context(actor), id);
    }

    @GetMapping("/{id}/picture")
    public ResponseEntity<byte[]> picture(Actor actor, @PathVariable UUID id) throws IOException {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore()).body(library.picture(access.context(actor), id));
    }

    @DeleteMapping("/{id}")
    public void remove(Actor actor, @PathVariable UUID id) {
        library.remove(access.context(actor), id);
    }
}
