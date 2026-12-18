package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.persistence.ImsRoleUnitGrantRepository;
import com.hnp.filemanagement.ims.core.persistence.OrgUnitRepository;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Organizational units and role-to-unit scope grants (roadmap 8.14 & 8.15 CORE-01).
 */
@Service
@Transactional(readOnly = true)
public class OrgUnitService {

    public record OrgUnitDTO(int id, String externalId, String code, String name,
                             Integer parentId, String path, int depth, boolean active) {}

    public record UnitGrantDTO(int id, int roleId, String roleName, int orgUnitId,
                               String orgUnitCode, String orgUnitName, boolean includeBelow, String verb) {}

    private final OrgUnitRepository unitRepository;
    private final ImsRoleUnitGrantRepository grantRepository;
    private final ImsIdentityPort identityPort;
    private final ImsAuditPort auditPort;
    private final Clock clock;

    public OrgUnitService(OrgUnitRepository unitRepository,
                          ImsRoleUnitGrantRepository grantRepository,
                          ImsIdentityPort identityPort,
                          ImsAuditPort auditPort,
                          Clock clock) {
        this.unitRepository = unitRepository;
        this.grantRepository = grantRepository;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public List<OrgUnitDTO> listAll() {
        return unitRepository.findAllByOrderByPathAsc().stream().map(OrgUnitService::toDto).toList();
    }

    public List<OrgUnitDTO> listActive() {
        return unitRepository.findByActiveTrueOrderByPathAsc().stream().map(OrgUnitService::toDto).toList();
    }

    public Map<Integer, OrgUnitDTO> mapAll() {
        return unitRepository.findAllByOrderByPathAsc().stream()
                .collect(Collectors.toMap(OrgUnit::getId, OrgUnitService::toDto));
    }

    public OrgUnitDTO requireById(int id) {
        return toDto(unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id)));
    }

    @Transactional
    public OrgUnitDTO create(String code, String name, Integer parentId, int principalId) {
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

        Instant now = Instant.now(clock);
        OrgUnit unit = new OrgUnit();
        unit.setExternalId(UUID.randomUUID().toString());
        unit.setCode(cleanCode);
        unit.setName(cleanName);
        unit.setParentId(parent != null ? parent.getId() : null);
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

        auditPort.record(EntityEnum.OrgUnit, unit.getId(), ActionEnum.CREATE, principalId,
                "CREATE ORG UNIT", "Create org unit " + cleanCode + " (" + cleanName + ")");
        return toDto(unit);
    }

    @Transactional
    public OrgUnitDTO update(int id, String name, boolean active, int principalId) {
        OrgUnit unit = unitRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("org unit not found, id=" + id));
        unit.setName(requireText(name, "name"));
        unit.setActive(active);
        unit.setUpdatedAt(Instant.now(clock));
        auditPort.record(EntityEnum.OrgUnit, unit.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE ORG UNIT", "Update org unit id=" + id + " active=" + active);
        return toDto(unit);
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
                .collect(Collectors.toMap(ImsIdentityPort.RoleSummary::id, ImsIdentityPort.RoleSummary::roleName));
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
        String normalizedVerb = verb == null ? "" : verb.trim().toUpperCase();
        if (!normalizedVerb.equals("READ") && !normalizedVerb.equals("WRITE")) {
            throw new InvalidDataException("grant verb must be READ or WRITE");
        }
        if (!unitRepository.existsById(orgUnitId)) {
            throw new ResourceNotFoundException("org unit not found, id=" + orgUnitId);
        }
        ImsRoleUnitGrant grant = grantRepository.findByRoleIdAndOrgUnitIdAndVerb(roleId, orgUnitId, normalizedVerb)
                .orElseGet(ImsRoleUnitGrant::new);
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
        ImsRoleUnitGrant grant = grantRepository.findById(grantId)
                .orElseThrow(() -> new ResourceNotFoundException("unit grant not found, id=" + grantId));
        grantRepository.delete(grant);
        auditPort.record(EntityEnum.Role, grant.getRoleId(), ActionEnum.DELETE, principalId,
                "REMOVE IMS UNIT GRANT", "Remove IMS unit grant id=" + grantId);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidDataException(field + " is required", "ims.error.requiredField");
        }
        return value.trim();
    }

    private static OrgUnitDTO toDto(OrgUnit u) {
        return new OrgUnitDTO(u.getId(), u.getExternalId(), u.getCode(), u.getName(),
                u.getParentId(), u.getPath(), u.getDepth(), u.isActive());
    }
}
