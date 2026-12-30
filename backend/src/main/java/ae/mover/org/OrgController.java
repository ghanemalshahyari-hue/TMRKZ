package ae.mover.org;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import ae.mover.access.AccessService;
import ae.mover.authz.GrantAdminService;
import ae.mover.common.PageResult;
import ae.mover.security.Actor;

@RestController
@RequestMapping("/api/v1")
public class OrgController {

    private final AccessService access;
    private final OrganizationService orgs;
    private final GrantAdminService grants;
    private final UnitSymbolService symbols;

    private final MainUnitCard mainUnit;
    private final UnitAttachments attachments;

    public OrgController(AccessService access, OrganizationService orgs, GrantAdminService grants, UnitSymbolService symbols, MainUnitCard mainUnit,
                         UnitAttachments attachments) {
        this.attachments = attachments;
        this.mainUnit = mainUnit;
        this.access = access;
        this.symbols = symbols;
        this.orgs = orgs;
        this.grants = grants;
    }

    public record EndInput(String endAt, String reason) {
    }

    public record RevokeInput(String reason) {
    }

    /** ACTIVE units by default; {@code includeRetired=true} is AUDIT-gated history within the same scope (ADR-072). */
    @GetMapping("/organizations/tree")
    public List<OrganizationService.OrgNode> tree(Actor actor, @RequestParam(required = false) Boolean includeRetired) {
        return orgs.tree(access.context(actor), Boolean.TRUE.equals(includeRetired));
    }

    @GetMapping("/organizations/{id}")
    public OrganizationService.OrgDetail organization(Actor actor, @PathVariable UUID id) {
        return orgs.detail(access.context(actor), id);
    }

    @GetMapping("/organizations/roots")
    public List<OrganizationService.OrgBranch> roots(Actor actor) {
        return orgs.roots(access.context(actor));
    }

    @GetMapping("/organizations/search")
    public List<OrganizationService.OrgBranch> search(Actor actor, @RequestParam(required = false) String q,
                                                      @RequestParam(required = false) List<UUID> under,
                                                      @RequestParam(required = false) Integer limit) {
        return orgs.search(access.context(actor), q, under, limit);
    }

    @GetMapping("/organizations/{id}/children")
    public List<OrganizationService.OrgBranch> children(Actor actor, @PathVariable UUID id) {
        return orgs.branchChildren(access.context(actor), id);
    }

    /** «الوحدة الرئيسية»: is it a main unit, or which one it belongs to, as HR says; reads only (ADR-132). */
    @GetMapping("/organizations/{id}/main-unit")
    public MainUnitCard.Card mainUnit(Actor actor, @PathVariable UUID id, @RequestParam(required = false) Boolean all) {
        return mainUnit.of(access.context(actor), id, Boolean.TRUE.equals(all));
    }

    /** «الوحدات الرئيسية»: found in TMRKZ's own database by name, code or number, with or without HR (ADR-136). */
    @GetMapping("/organizations/main-units")
    public MainUnitCard.Search mainUnits(Actor actor, @RequestParam(required = false) String q) {
        return mainUnit.search(access.context(actor), q);
    }

    @org.springframework.web.bind.annotation.PutMapping("/organizations/{id}/main-unit")
    public MainUnitCard.Card declareMainUnit(Actor actor, @PathVariable UUID id, @RequestBody(required = false) MainUnitCard.DeclareInput in) {
        return mainUnit.declare(access.context(actor), id, in);
    }

    // ---- «إلحاق الوحدات» (ADR-146) ----------------------------------------------------------------------------

    @GetMapping("/organizations/{id}/attachments")
    public Map<String, Object> attachments(Actor actor, @PathVariable UUID id) {
        return attachments.of(access.context(actor), id);
    }

    /** The units this one may be attached to: by name (two letters at least), or the tree one level at a time. */
    @GetMapping("/organizations/{id}/attachment-hosts")
    public List<Map<String, Object>> attachmentHosts(Actor actor, @PathVariable UUID id, @RequestParam(required = false) String q,
                                                     @RequestParam(required = false) UUID parent) {
        return attachments.hosts(access.context(actor), id, q, parent);
    }

    @PostMapping("/organizations/{id}/attachments")
    public Map<String, Object> attach(Actor actor, @PathVariable UUID id, @RequestBody UnitAttachments.AttachInput in) {
        return attachments.attach(access.context(actor), id, in);
    }

    @org.springframework.web.bind.annotation.PutMapping("/unit-attachments/{id}")
    public ResponseEntity<Void> changeAttachment(Actor actor, @PathVariable UUID id, @RequestBody UnitAttachments.AttachInput in) {
        attachments.change(access.context(actor), id, in);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/unit-attachments/{id}/end")
    public ResponseEntity<Void> endAttachment(Actor actor, @PathVariable UUID id, @RequestBody UnitAttachments.EndInput in) {
        attachments.end(access.context(actor), id, in);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/people")
    public PageResult<Map<String, Object>> people(Actor actor, @RequestParam(required = false) String q,
                                                  @RequestParam(required = false) Integer page,
                                                  @RequestParam(required = false) Integer size) {
        return orgs.people(access.context(actor), q, page, size);
    }

    @PostMapping("/memberships")
    public Map<String, Object> addMembership(Actor actor, @RequestBody GrantAdminService.GrantInput in) {
        return grants.create(access.context(actor), in);
    }

    @PostMapping("/memberships/{id}/end")
    public Map<String, Object> endMembership(Actor actor, @PathVariable UUID id, @RequestBody EndInput in) {
        return grants.end(access.context(actor), id, in.endAt(), in.reason());
    }

    @GetMapping("/delegations")
    public List<OrganizationService.DelegationView> delegations(Actor actor) {
        return orgs.delegations(access.context(actor));
    }

    @PostMapping("/delegations")
    public Map<String, Object> delegate(Actor actor, @RequestBody OrganizationService.DelegationInput in) {
        return orgs.delegate(access.context(actor), in);
    }

    @PostMapping("/delegations/{id}/revoke")
    public ResponseEntity<Void> revoke(Actor actor, @PathVariable UUID id, @RequestBody RevokeInput in) {
        orgs.revokeDelegation(access.context(actor), id, in.reason());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/roles")
    public List<OrganizationService.RoleDef> roles(Actor actor) {
        return orgs.roles(access.context(actor));
    }

    // ---- unit identity symbols (ADR-021) ----------------------------------------------------------------------

    @GetMapping("/unit-symbols")
    public UnitSymbolService.Lookup unitSymbols(Actor actor, @RequestParam(required = false) String orgIds) {
        return symbols.lookup(access.context(actor), UnitSymbolService.ids(orgIds));
    }

    @GetMapping("/unit-symbols/catalog")
    public List<UnitSymbolService.CatalogEntry> unitSymbolCatalog(Actor actor) {
        return symbols.catalog(access.context(actor));
    }

    @PostMapping("/unit-symbols/catalog")
    public UnitSymbolService.CatalogEntry addUnitSymbol(Actor actor, @RequestBody UnitSymbolService.CatalogInput in) {
        return symbols.addCatalog(access.context(actor), in);
    }

    @PostMapping("/unit-symbols/catalog/{code}/active")
    public ResponseEntity<Void> unitSymbolActive(Actor actor, @PathVariable String code, @RequestBody UnitSymbolService.ActiveInput in) {
        symbols.setCatalogActive(access.context(actor), code, in);
        return ResponseEntity.noContent().build();
    }

    @org.springframework.web.bind.annotation.PutMapping("/organizations/{id}/unit-symbol")
    public UnitSymbolService.SymbolView assignUnitSymbol(Actor actor, @PathVariable UUID id, @RequestBody UnitSymbolService.AssignInput in) {
        return symbols.assign(access.context(actor), id, in);
    }

    @PostMapping("/organizations/{id}/unit-symbol/remove")
    public ResponseEntity<Void> removeUnitSymbol(Actor actor, @PathVariable UUID id, @RequestBody UnitSymbolService.RemoveInput in) {
        symbols.remove(access.context(actor), id, in);
        return ResponseEntity.noContent().build();
    }

    // ---- admin: employee number (system admin sets it without HR) ------------------------------------

    @org.springframework.web.bind.annotation.PutMapping("/people/{id}/employee-no")
    public Map<String, Object> setEmployeeNo(Actor actor, @PathVariable UUID id, @RequestBody OrganizationService.EmployeeNoInput in) {
        return orgs.setEmployeeNo(access.context(actor), id, in);
    }

    // ---- admin: unit management (create, update, retire) --------------------------------------------

    @PostMapping("/organizations")
    public Map<String, Object> createUnit(Actor actor, @RequestBody OrganizationService.CreateUnitInput in) {
        return orgs.createUnit(access.context(actor), in);
    }

    @org.springframework.web.bind.annotation.PutMapping("/organizations/{id}")
    public Map<String, Object> updateUnit(Actor actor, @PathVariable UUID id, @RequestBody OrganizationService.UpdateUnitInput in) {
        return orgs.updateUnit(access.context(actor), id, in);
    }

    @PostMapping("/organizations/{id}/retire")
    public ResponseEntity<Void> retireUnit(Actor actor, @PathVariable UUID id, @RequestBody OrganizationService.RetireUnitInput in) {
        orgs.retireUnit(access.context(actor), id, in);
        return ResponseEntity.noContent().build();
    }

    // ---- admin: level management (create, update, delete levels) ------------------------------------

    @GetMapping("/levels")
    public java.util.List<OrganizationService.LevelView> levels(Actor actor) {
        return orgs.levels(access.context(actor));
    }

    @org.springframework.web.bind.annotation.PutMapping("/levels/{level}")
    public OrganizationService.LevelView setLevel(Actor actor, @PathVariable int level, @RequestBody OrganizationService.SetLevelInput in) {
        return orgs.setLevel(access.context(actor), level, in);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/levels/{level}")
    public ResponseEntity<Void> deleteLevel(Actor actor, @PathVariable int level) {
        orgs.deleteLevel(access.context(actor), level);
        return ResponseEntity.noContent().build();
    }

    @org.springframework.web.bind.annotation.PutMapping("/organizations/{id}/level")
    public ResponseEntity<Void> setUnitLevel(Actor actor, @PathVariable UUID id, @RequestBody java.util.Map<String, Integer> body) {
        orgs.setUnitLevel(access.context(actor), id, body.get("level"));
        return ResponseEntity.noContent().build();
    }
    // the administrator lifecycle moved to ae.mover.authz.AdministratorController (ADR-103)
}
