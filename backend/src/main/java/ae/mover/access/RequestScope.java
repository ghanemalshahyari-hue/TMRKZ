package ae.mover.access;

import java.util.Set;
import java.util.UUID;

/**
 * The organisations and sites a request relates to. Responsible organisations of the requested facilities are
 * included because the facility's administering body has a legitimate relation to the request.
 */
public record RequestScope(
        UUID requestId,
        UUID createdBy,
        String status,
        UUID ownerOrgId,
        Set<UUID> participantOrgs,
        Set<UUID> infoOrgs,
        Set<UUID> resourceOrgs,
        Set<UUID> siteIds,
        Set<UUID> resourceIds,
        java.util.Map<UUID, UUID> fyi,
        Set<UUID> directedOrgs) {

    /**
     * Whom the request's reading reaches: its own organisations, and the units one of its steps was directed to (ADR-143). The
     * latter read it and decide that step only: {@link #relatedOrgs} — which the other steps and the closing rest on — leaves
     * them out.
     */
    public Set<UUID> readingOrgs() {
        java.util.HashSet<UUID> all = new java.util.HashSet<>(relatedOrgs());
        all.addAll(directedOrgs);
        return all;
    }

    public Set<UUID> relatedOrgs() {
        java.util.HashSet<UUID> all = new java.util.HashSet<>();
        all.add(ownerOrgId);
        all.addAll(participantOrgs);
        all.addAll(resourceOrgs);
        return all;
    }

    public boolean decided() {
        return "APPROVED".equals(status) || "CLOSED".equals(status);
    }
}
