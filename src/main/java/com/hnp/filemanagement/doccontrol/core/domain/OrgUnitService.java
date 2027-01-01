package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.core.persistence.DocControlRoleUnitGrantRepository;
import com.hnp.filemanagement.doccontrol.core.persistence.OrgUnitRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Organizational units, unit supervisors/members, hierarchical DMS unit folders, and role-to-unit
 * scope grants (roadmap 8.14 & 8.15 CORE-01).
 */
@Service
@Transactional(readOnly = true)
public class OrgUnitService {

    public record OrgUnitDTO(int id, String externalId, String code, String name,
                             Integer parentId, String path, int depth, boolean active,
                             Integer supervisorUserId, String supervisorName) {}

    public record OrgUnitDetailDTO(int id, String externalId, String code, String name,
                                   Integer parentId, String path, int depth, boolean active,
                                   Integer supervisorUserId, String supervisorName,
                                   List<DocControlIdentityPort.UserSummary> members) {}

    public record UnitGrantDTO(int id, int roleId, String roleName, int orgUnitId,
                               String orgUnitCode, String orgUnitName, boolean includeBelow, String verb) {}

    private final OrgUnitRepository unitRepository;
    private final DocControlRoleUnitGrantRepository grantRepository;
    private final DocControlIdentityPort identityPort;
    private final DocControlDocumentPort documentPort;
    private final DocControlAuditPort auditPort;
    private final Clock clock;

    public OrgUnitService(OrgUnitRepository unitRepository,
                          DocControlRoleUnitGrantRepository grantRepository,
                          DocControlIdentityPort identityPort,
                          DocControlDocumentPort documentPort,
                          DocControlAuditPort auditPort,
                          Clock clock) {
        this.unitRepository = unitRepository;
        this.grantRepository = grantRepository;
        this.identityPort = identityPort;
        this.documentPort = documentPort;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public List<OrgUnitDTO> listAll() {
        var units = unitRepository.findAllByOrderByPathAsc();
        var userNames = supervisors(units);
        return units.stream()
                .map(u -> toDto(u, userNames)).toList();
    }

    public List<OrgUnitDetailDTO> listAllWithMembers() {
        var users = identityPort.listActiveUsers();
        var userNames = users.stream().collect(Collectors.toMap(
                DocControlIdentityPort.UserSummary::id, DocControlIdentityPort.UserSummary::displayLabel));
        Map<Integer, List<DocControlIdentityPort.UserSummary>> byUnit = users.stream()
                .filter(u -> u.orgUnitId() != null)
                .collect(Collectors.groupingBy(DocControlIdentityPort.UserSummary::orgUnitId));
        return unitRepository.findAllByOrderByPathAsc().stream()
                .map(u -> new OrgUnitDetailDTO(
                        u.getId(), u.getExternalId(), u.getCode(), u.getName(),
                        u.getParentId(), u.getPath(), u.getDepth(), u.isActive(),
                        u.getSupervisorUserId(),
                        u.getSupervisorUserId() == null ? null : userNames.get(u.getSupervisorUserId()),
                        byUnit.getOrDefault(u.getId(), List.of())
                ))
                .toList();
    }

    public List<OrgUnitDTO> listActive() {
        var units = unitRepository.findByActiveTrueOrderByPathAsc();
        var userNames = supervisors(units);
        return units.stream()
                .map(u -> toDto(u, userNames)).toList();
    }

    public Map<Integer, OrgUnitDTO> mapAll() {
        var units = unitRepository.findAllByOrderByPathAsc();
        var userNames = supervisors(units);
        return units.stream()
                .collect(Collectors.toMap(OrgUnit::getId, u -> toDto(u, userNames)));
    }

    public OrgUnitDTO requireById(int id) {
        OrgUnit u = unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id));
        return toDto(u, supervisors(List.of(u)));
    }

    /**
     * Ordered display names from the top-level ancestor down to {@code orgUnitId}, used to mirror
     * the organizational unit hierarchy as nested DMS folders under the configured IMS root folder.
     */
    public List<String> hierarchyNamesOf(int orgUnitId) {
        OrgUnit unit = unitRepository.findById(orgUnitId)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + orgUnitId));
        List<Integer> ids = new ArrayList<>();
        if (unit.getPath() != null) {
            for (String part : unit.getPath().split("/")) {
                if (!part.isBlank()) {
                    try {
                        ids.add(Integer.parseInt(part));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (ids.isEmpty()) {
            return List.of(unit.getName());
        }
        Map<Integer, OrgUnit> byId = unitRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(OrgUnit::getId, u -> u));
        List<String> names = new ArrayList<>(ids.size());
        for (Integer id : ids) {
            OrgUnit node = byId.get(id);
            if (node != null && node.getName() != null && !node.getName().isBlank()) {
                names.add(node.getName().trim());
            }
        }
        return names.isEmpty() ? List.of(unit.getName()) : names;
    }

    @Transactional
    public OrgUnitDTO create(String code, String name, Integer parentId, int principalId) {
        return create(code, name, parentId, null, principalId);
    }

    @Transactional
    public OrgUnitDTO create(String code, String name, Integer parentId, Integer supervisorUserId, int principalId) {
        String cleanCode = requireText(code, "code").toUpperCase();
        String cleanName = requireText(name, "name");
        if (unitRepository.findByCodeIgnoreCase(cleanCode).isPresent()) {
            throw new DuplicateResourceException("org unit code already exists: " + cleanCode);
        }
        OrgUnit parent = null;
        if (parentId != null) {
            parent = unitRepository.findById(parentId)
                    .orElseThrow(() -> new ResourceNotFoundException("parent org unit not found, id=" + parentId));
        }
        if (supervisorUserId != null) {
            identityPort.requireUser(supervisorUserId);
        }

        Instant now = Instant.now(clock);
        OrgUnit unit = new OrgUnit();
        unit.setExternalId(UUID.randomUUID().toString());
        unit.setCode(cleanCode);
        unit.setName(cleanName);
        unit.setParentId(parent != null ? parent.getId() : null);
        unit.setSupervisorUserId(supervisorUserId);
        unit.setDepth(parent != null ? parent.getDepth() + 1 : 0);
        unit.setPath("/"); // updated with generated id below
        unit.setActive(true);
        unit.setCreatedByUserId(principalId);
        unit.setCreatedAt(now);
        unit.setUpdatedAt(now);
        unitRepository.saveAndFlush(unit);

        String prefix = parent != null ? parent.getPath() : "/";
        unit.setPath(prefix + unit.getId() + "/");
        unitRepository.save(unit);

        // Automatically mirror the org unit hierarchy in DMS when an IMS root folder is configured.
        if (documentPort.configuredDocControlRootFolderId().isPresent()) {
            documentPort.ensureDocControlHierarchy(hierarchyNamesOf(unit.getId()), principalId);
        }

        auditPort.record(EntityEnum.OrgUnit, unit.getId(), ActionEnum.CREATE, principalId,
                "CREATE ORG UNIT", "Create org unit " + cleanCode + " (" + cleanName + ")");
        return toDto(unit, supervisors(List.of(unit)));
    }

    @Transactional
    public OrgUnitDTO update(int id, String name, boolean active, int principalId) {
        OrgUnit unit = unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id));
        return update(id, name, unit.getSupervisorUserId(), active, principalId);
    }

    @Transactional
    public OrgUnitDTO update(int id, String name, Integer supervisorUserId, boolean active, int principalId) {
        OrgUnit unit = unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id));
        if (supervisorUserId != null) {
            identityPort.requireUser(supervisorUserId);
        }
        unit.setName(requireText(name, "name"));
        unit.setSupervisorUserId(supervisorUserId);
        unit.setActive(active);
        unit.setUpdatedAt(Instant.now(clock));
        auditPort.record(EntityEnum.OrgUnit, unit.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE ORG UNIT", "Update org unit id=" + id + " supervisor=" + supervisorUserId + " active=" + active);
        return toDto(unit, supervisors(List.of(unit)));
    }

    @Transactional
    public void clearSupervisor(int id, int principalId) {
        OrgUnit unit = unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id));
        unit.setSupervisorUserId(null);
        unit.setUpdatedAt(Instant.now(clock));
        auditPort.record(EntityEnum.OrgUnit, unit.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "CLEAR ORG UNIT SUPERVISOR", "Remove supervisor from org unit id=" + id);
    }

    @Transactional
    public void assignUserToUnit(int userId, Integer orgUnitId, int principalId) {
        identityPort.requireUser(userId);
        if (orgUnitId != null && !unitRepository.existsById(orgUnitId)) {
            throw new ResourceNotFoundException("org unit not found, id=" + orgUnitId);
        }
        identityPort.setUserOrgUnit(userId, orgUnitId);
        auditPort.record(EntityEnum.User, userId, ActionEnum.UPDATE_VALUES, principalId,
                "ASSIGN USER ORG UNIT", "Assign user id=" + userId + " to orgUnitId=" + orgUnitId);
    }

    public List<UnitGrantDTO> listGrants() {
        Map<Integer, String> roles = identityPort.listRoles().stream()
                .collect(Collectors.toMap(DocControlIdentityPort.RoleSummary::id, DocControlIdentityPort.RoleSummary::roleName));
        Map<Integer, OrgUnit> units = unitRepository.findAll().stream()
                .collect(Collectors.toMap(OrgUnit::getId, u -> u));
        return grantRepository.findAllByOrderByRoleIdAscOrgUnitIdAsc().stream()
                .map(g -> {
                    OrgUnit u = units.get(g.getOrgUnitId());
                    return new UnitGrantDTO(g.getId(), g.getRoleId(),
                            roles.getOrDefault(g.getRoleId(), "#" + g.getRoleId()),
                            g.getOrgUnitId(),
                            u != null ? u.getCode() : "",
                            u != null ? u.getName() : "#" + g.getOrgUnitId(),
                            g.isIncludeBelow(), g.getVerb());
                })
                .toList();
    }

    @Transactional
    public void addGrant(int roleId, int orgUnitId, boolean includeBelow, String verb, int principalId) {
        if (identityPort.isFixedRole(roleId)) {
            throw new InvalidDataException("fixed roles cannot receive IMS unit grants");
        }
        String normalizedVerb = verb == null ? "" : verb.trim().toUpperCase();
        if (!normalizedVerb.equals("READ") && !normalizedVerb.equals("WRITE")) {
            throw new InvalidDataException("grant verb must be READ or WRITE");
        }
        if (!unitRepository.existsById(orgUnitId)) {
            throw new ResourceNotFoundException("org unit not found, id=" + orgUnitId);
        }
        DocControlRoleUnitGrant grant = grantRepository.findByRoleIdAndOrgUnitIdAndVerb(roleId, orgUnitId, normalizedVerb)
                .orElseGet(DocControlRoleUnitGrant::new);
        grant.setRoleId(roleId);
        grant.setOrgUnitId(orgUnitId);
        grant.setIncludeBelow(includeBelow);
        grant.setVerb(normalizedVerb);
        if (grant.getId() == null) {
            grant.setCreatedByUserId(principalId);
            grant.setCreatedAt(Instant.now(clock));
        }
        grantRepository.save(grant);
        auditPort.record(EntityEnum.Role, roleId, ActionEnum.UPDATE_VALUES, principalId,
                "ADD IMS UNIT GRANT", "Grant " + normalizedVerb + " on orgUnitId=" + orgUnitId
                        + " (includeBelow=" + includeBelow + ") to roleId=" + roleId);
    }

    @Transactional
    public void removeGrant(int grantId, int principalId) {
        DocControlRoleUnitGrant grant = grantRepository.findById(grantId)
                .orElseThrow(() -> new ResourceNotFoundException("unit grant not found, id=" + grantId));
        grantRepository.delete(grant);
        auditPort.record(EntityEnum.Role, grant.getRoleId(), ActionEnum.DELETE, principalId,
                "REMOVE IMS UNIT GRANT", "Remove IMS unit grant id=" + grantId);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidDataException(field + " is required", "docControl.error.requiredField");
        }
        return value.trim();
    }

    private Map<Integer, String> supervisors(List<OrgUnit> units) {
        var ids = units.stream().map(OrgUnit::getSupervisorUserId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        return identityPort.findUsersById(ids).values().stream().filter(DocControlIdentityPort.UserSummary::enabled)
                .collect(Collectors.toMap(DocControlIdentityPort.UserSummary::id, DocControlIdentityPort.UserSummary::displayLabel, (a, b) -> a));
    }

    private static OrgUnitDTO toDto(OrgUnit u, Map<Integer, String> userNames) {
        return new OrgUnitDTO(u.getId(), u.getExternalId(), u.getCode(), u.getName(),
                u.getParentId(), u.getPath(), u.getDepth(), u.isActive(),
                u.getSupervisorUserId(),
                u.getSupervisorUserId() == null ? null : userNames.get(u.getSupervisorUserId()));
    }
}
