package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.doccontrol.core.persistence.DocControlRoleUnitGrantRepository;
import com.hnp.filemanagement.doccontrol.core.persistence.OrgUnitRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Second-tier authorization for IMS records: organizational unit scope + record participation +
 * confidentiality tier (roadmap 8.14).
 *
 * <p>Rules:
 * <ul>
 *   <li>Administrators ({@code ADMIN}) have unrestricted scope.</li>
 *   <li>Confidential records ({@code CONFIDENTIAL}, {@code HIGHLY_CONFIDENTIAL}) additionally require
 *       {@code DOC_CONTROL_READ_CONFIDENTIAL} / {@code DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL}.</li>
 *   <li>A user reaches a record if (a) they are an explicit participant on it, OR (b) their role
 *       holds a matching unit grant covering the record's {@code orgUnitId}, OR (c) the record has
 *       no unit assigned and no restrictive grants exclude it, OR (d) the user belongs directly to
 *       that same {@code orgUnitId} for read access.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class DocControlScopeService {

    private final DocControlIdentityPort identityPort;
    private final DocControlRoleUnitGrantRepository grantRepository;
    private final OrgUnitRepository unitRepository;

    public DocControlScopeService(DocControlIdentityPort identityPort,
                           DocControlRoleUnitGrantRepository grantRepository,
                           OrgUnitRepository unitRepository) {
        this.identityPort = identityPort;
        this.grantRepository = grantRepository;
        this.unitRepository = unitRepository;
    }

    public boolean canRead(int principalId, Integer recordOrgUnitId,
                           Confidentiality confidentiality, boolean isParticipant) {
        if (!hasConfidentialityClearance(principalId, confidentiality)) {
            return false;
        }
        if (isParticipant || identityPort.hasAuthority(principalId, "DOC_CONTROL_COORDINATE")) {
            return true;
        }
        if (recordOrgUnitId == null) {
            return true;
        }
        DocControlIdentityPort.UserSummary user = identityPort.findUser(principalId).orElse(null);
        if (user != null && recordOrgUnitId.equals(user.orgUnitId())) {
            return true;
        }
        return coversUnit(principalId, recordOrgUnitId, false);
    }

    public void requireRead(int principalId, Integer recordOrgUnitId,
                            Confidentiality confidentiality, boolean isParticipant, String recordLabel) {
        if (!canRead(principalId, recordOrgUnitId, confidentiality, isParticipant)) {
            throw new AccessDeniedException("no IMS read scope for " + recordLabel);
        }
    }

    public boolean canWrite(int principalId, Integer recordOrgUnitId,
                            Confidentiality confidentiality, boolean isParticipant) {
        if (!hasConfidentialityClearance(principalId, confidentiality)) {
            return false;
        }
        if (isParticipant || identityPort.hasAuthority(principalId, "DOC_CONTROL_COORDINATE")) {
            return true;
        }
        // A record of no unit is everybody's to read and nobody's in particular to write: the coordinator's (issue 158).
        return recordOrgUnitId != null && coversUnit(principalId, recordOrgUnitId, true);
    }

    public void requireWrite(int principalId, Integer recordOrgUnitId,
                             Confidentiality confidentiality, boolean isParticipant, String recordLabel) {
        if (!canWrite(principalId, recordOrgUnitId, confidentiality, isParticipant)) {
            throw new AccessDeniedException("no IMS write scope for " + recordLabel);
        }
    }

    public boolean hasConfidentialityClearance(int principalId, Confidentiality confidentiality) {
        if (confidentiality == null || confidentiality == Confidentiality.ORDINARY) {
            return true;
        }
        if (confidentiality == Confidentiality.CONFIDENTIAL) {
            return identityPort.hasAuthority(principalId, "DOC_CONTROL_READ_CONFIDENTIAL");
        }
        return identityPort.hasAuthority(principalId, "DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL");
    }

    /** The active people a word names who are cleared for the level - whom a document of it may be given to. */
    public List<DocControlIdentityPort.UserSummary> searchCleared(String query, int limit, Confidentiality confidentiality) {
        if (confidentiality == null || confidentiality == Confidentiality.ORDINARY) {
            return identityPort.searchActiveUsers(query, limit);
        }
        // Asked once, for everybody: a person at a time would be a statement for each one the word names.
        Set<Integer> cleared = new java.util.HashSet<>(identityPort.findActiveUserIdsWithAuthority(
                confidentiality == Confidentiality.CONFIDENTIAL ? "DOC_CONTROL_READ_CONFIDENTIAL" : "DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL"));
        cleared.addAll(identityPort.findActiveAdministratorIds());
        return identityPort.searchActiveUsers(query, limit, cleared::contains);
    }

    /** Reuse one permission snapshot for a listing rather than loading grants per row. */
    public record ReadScope(Set<Integer> units, boolean everyUnit, boolean confidential, boolean restricted) {

        public boolean everyLevel() {
            return confidential && restricted;
        }

        /** The confidentiality levels this person is cleared for, as they are stored. */
        public List<String> levels() {
            return Stream.of(Confidentiality.values()).filter(level -> switch (level) {
                case ORDINARY -> true;
                case CONFIDENTIAL -> confidential;
                case HIGHLY_CONFIDENTIAL -> restricted;
            }).map(Enum::name).toList();
        }

        public boolean allows(Integer unit, Confidentiality level, boolean participant) {
            if (level == Confidentiality.CONFIDENTIAL && !confidential) return false;
            if (level == Confidentiality.HIGHLY_CONFIDENTIAL && !restricted) return false;
            return participant || unit == null || units.contains(unit);
        }
    }

    public ReadScope readScope(int userId, java.util.Collection<OrgUnitService.OrgUnitDTO> units) {
        Set<Integer> readable = selectableUnits(List.copyOf(units), userId, false, true).stream()
                .map(OrgUnitService.OrgUnitDTO::id).collect(Collectors.toUnmodifiableSet());
        return new ReadScope(readable, readable.size() == units.size(),
                hasConfidentialityClearance(userId, Confidentiality.CONFIDENTIAL),
                hasConfidentialityClearance(userId, Confidentiality.HIGHLY_CONFIDENTIAL));
    }

    /** Resolve membership and grants once for the whole picker, including descendants. */
    public List<OrgUnitService.OrgUnitDTO> selectableUnits(List<OrgUnitService.OrgUnitDTO> active,
                                                         int userId, boolean writing, boolean includeMembership) {
        if (identityPort.hasAuthority(userId, "DOC_CONTROL_COORDINATE")) return active;
        Integer ownUnit = includeMembership
                ? identityPort.findUser(userId).map(DocControlIdentityPort.UserSummary::orgUnitId).orElse(null) : null;
        List<UnitGrant> grants = grantsFor(userId, writing);
        return active.stream().filter(unit -> Integer.valueOf(unit.id()).equals(ownUnit)
                || grants.stream().anyMatch(grant -> grant.covers(unit.id(), unit.path()))).toList();
    }

    private record UnitGrant(int id, String path, boolean includeBelow) {
        boolean covers(int targetId, String targetPath) {
            return id == targetId || (includeBelow && targetPath.startsWith(path));
        }
    }

    private boolean coversUnit(int principalId, int targetUnitId, boolean requireWrite) {
        List<UnitGrant> grants = grantsFor(principalId, requireWrite);
        return !grants.isEmpty() && unitRepository.findById(targetUnitId)
                .map(unit -> grants.stream().anyMatch(grant -> grant.covers(targetUnitId, unit.getPath())))
                .orElse(false);
    }

    private List<UnitGrant> grantsFor(int userId, boolean writing) {
        Set<Integer> roles = identityPort.roleIdsOf(userId);
        if (roles.isEmpty()) return List.of();
        var grants = grantRepository.findByRoleIdIn(roles).stream()
                .filter(g -> !writing || "WRITE".equalsIgnoreCase(g.getVerb())).toList();
        if (grants.isEmpty()) return List.of();
        Map<Integer, OrgUnit> units = unitRepository.findAllById(
                        grants.stream().map(DocControlRoleUnitGrant::getOrgUnitId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(OrgUnit::getId, u -> u));
        return grants.stream().filter(g -> units.containsKey(g.getOrgUnitId()))
                .map(g -> new UnitGrant(g.getOrgUnitId(), units.get(g.getOrgUnitId()).getPath(), g.isIncludeBelow()))
                .toList();
    }
}
