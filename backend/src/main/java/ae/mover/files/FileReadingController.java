package ae.mover.files;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.multipart.MultipartFile;

import ae.mover.access.AccessService;
import ae.mover.security.Actor;

/** «قراءة الملفات» (ADR-147): files in, proposed places out, and the save of the ones the person accepts. */
@RestController
@RequestMapping("/api/v1")
public class FileReadingController {

    private final AccessService access;
    private final FileReadings readings;

    public FileReadingController(AccessService access, FileReadings readings) {
        this.access = access;
        this.readings = readings;
    }

    @GetMapping("/file-readings/status")
    public Map<String, Object> status(Actor actor) {
        return readings.status(access.context(actor));
    }

    @GetMapping("/file-readings")
    public List<Map<String, Object>> list(Actor actor) {
        return readings.list(access.context(actor));
    }

    /** {@code pages} and {@code pictures}: for a PDF or a photograph, what the browser read of it. */
    @PostMapping("/file-readings/files")
    public Map<String, Object> begin(Actor actor, @RequestParam("file") MultipartFile file, @RequestParam(value = "reading", required = false) UUID reading,
                                     @RequestParam(value = "pages", required = false) String pages,
                                     @RequestParam(value = "pictures", required = false) List<MultipartFile> pictures) {
        return readings.addFile(access.context(actor), reading, file.getOriginalFilename(), FileReadings.bytes(file), pages,
                pictures == null ? List.of() : pictures.stream().map(FileReadings::bytes).toList());
    }

    @GetMapping("/file-readings/{id}")
    public Map<String, Object> one(Actor actor, @PathVariable UUID id) {
        return readings.view(access.context(actor), id);
    }

    @DeleteMapping("/file-readings/{id}")
    public void delete(Actor actor, @PathVariable UUID id) {
        readings.delete(access.context(actor), id);
    }

    @DeleteMapping("/file-readings/{id}/files/{file}")
    public Map<String, Object> removeFile(Actor actor, @PathVariable UUID id, @PathVariable UUID file) {
        return readings.removeFile(access.context(actor), id, file);
    }

    /** {@code files}: ones that failed, to be read again; without it, those not read yet. */
    public record ReadInput(List<UUID> files) {
    }

    @PostMapping("/file-readings/{id}/read")
    public Map<String, Object> read(Actor actor, @PathVariable UUID id, @RequestBody(required = false) ReadInput in) {
        return readings.start(access.context(actor), id, in == null ? null : in.files());
    }

    @PostMapping("/file-readings/{id}/stop")
    public Map<String, Object> stop(Actor actor, @PathVariable UUID id) {
        return readings.stop(access.context(actor), id);
    }

    @GetMapping("/file-readings/{id}/progress")
    public Map<String, Object> progress(Actor actor, @PathVariable UUID id) {
        return readings.progress(access.context(actor), id);
    }

    public record ManyInput(List<String> rows, FileReadings.RowEdit edit) {
    }

    @PutMapping("/file-readings/{id}/rows")
    public Map<String, Object> editMany(Actor actor, @PathVariable UUID id, @RequestBody ManyInput in) {
        return readings.editMany(access.context(actor), id, in.rows(), in.edit());
    }

    /** {@code radius}: metres; null leaves the points as points. */
    public record PointShapeInput(Double radius) {
    }

    @PutMapping("/file-readings/{id}/point-shape")
    public Map<String, Object> pointShape(Actor actor, @PathVariable UUID id, @RequestBody PointShapeInput in) {
        return readings.pointShape(access.context(actor), id, in.radius());
    }

    /** {@code rows}: the ones meant, when the person chose some. */
    public record TalkInput(String text, List<String> rows) {
    }

    @PostMapping("/file-readings/{id}/messages")
    public Map<String, Object> talk(Actor actor, @PathVariable UUID id, @RequestBody TalkInput in) {
        return readings.talk(access.context(actor), id, in == null ? null : in.text(), in == null ? null : in.rows());
    }

    @PostMapping("/file-readings/{id}/messages/{message}/undo")
    public Map<String, Object> undo(Actor actor, @PathVariable UUID id, @PathVariable long message) {
        return readings.undo(access.context(actor), id, message);
    }

    @PostMapping("/file-readings/{id}/rows")
    public Map<String, Object> add(Actor actor, @PathVariable UUID id, @RequestBody FileReadings.RowEdit in) {
        return readings.add(access.context(actor), id, in);
    }

    @PutMapping("/file-readings/{id}/rows/{ref}")
    public Map<String, Object> edit(Actor actor, @PathVariable UUID id, @PathVariable String ref, @RequestBody FileReadings.RowEdit in) {
        return readings.edit(access.context(actor), id, ref, in);
    }

    @PostMapping("/file-readings/{id}/rows/{ref}/split")
    public Map<String, Object> split(Actor actor, @PathVariable UUID id, @PathVariable String ref) {
        return readings.split(access.context(actor), id, ref);
    }

    public record SaveInput(List<String> rows, String reason) {
    }

    @PostMapping("/file-readings/{id}/save")
    public Map<String, Object> save(Actor actor, @PathVariable UUID id, @RequestBody SaveInput in) {
        return readings.save(access.context(actor), id, in == null ? null : in.rows(), in == null ? null : in.reason());
    }

    @GetMapping("/file-readings/{id}/files/{file}/pages/{page}")
    public Map<String, Object> page(Actor actor, @PathVariable UUID id, @PathVariable UUID file, @PathVariable int page) {
        return readings.page(access.context(actor), id, file, page);
    }

    @GetMapping("/file-readings/{id}/files/{file}/pages/{page}/pictures/{n}")
    public ResponseEntity<byte[]> picture(Actor actor, @PathVariable UUID id, @PathVariable UUID file, @PathVariable int page, @PathVariable int n) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).header("X-Content-Type-Options", "nosniff")
                .body(readings.picture(access.context(actor), id, file, page, n));
    }

    /** Always a download, never opened as a page of the program. */
    @GetMapping("/file-readings/originals/{file}")
    public ResponseEntity<byte[]> original(Actor actor, @PathVariable UUID file) {
        FileReadings.Download d = readings.original(access.context(actor), file);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(d.content());
    }

    @GetMapping("/sites/{id}/source-files")
    public List<Map<String, Object>> sources(Actor actor, @PathVariable UUID id) {
        return readings.sources(access.context(actor), id);
    }
}
