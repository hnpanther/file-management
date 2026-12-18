package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.ims.core.persistence.ImsRoleUnitGrantRepository;
import com.hnp.filemanagement.ims.core.persistence.OrgUnitRepository;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Second-tier authorization for IMS records: organizational unit scope + record participation +
 * confidentiality tier (roadmap 8.14).
 *
 * <p>Rules:
 * <ul>
 *   <li>Administrators ({@code ADMIN}) have unrestricted scope.</li>
 *   <li>Confidential records ({@code CONFIDENTIAL}, {@code HIGHLY_CONFIDENTIAL}) additionally require
 *       {@code IMS_READ_CONFIDENTIAL} / {@code IMS_READ_HIGHLY_CONFIDENTIAL}.</li>
 *   <li>A user reaches a record if (a) they are an explicit participant on it, OR (b) their role
 *       holds a matching unit grant covering the record's {@code orgUnitId}, OR (c) the record has
 *       no unit assigned and no restrictive grants exclude it, OR (d) the user belongs directly to
 *       that same {@code orgUnitId} for read access.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ImsScopeService {

    private final ImsIdentityPort identityPort;
    private final ImsRoleUnitGrantRepository grantRepository;
    private final OrgUnitRepository unitRepository;

    public ImsScopeService(ImsIdentityPort identityPort,
                           ImsRoleUnitGrantRepository grantRepository,
                           OrgUnitRepository unitRepository) {
        this.identityPort = identityPort;
        this.grantRepository = grantRepository;
        this.unitRepository = unitRepository;
    }

    public boolean canRead(int principalId, Integer recordOrgUnitId,
                           ImsConfidentiality confidentiality, boolean isParticipant) {
        if (identityPort.isAdmin(principalId)) {
            return true;
        }
        if (!hasConfidentialityClearance(principalId, confidentiality)) {
            return false;
        }
        if (isParticipant) {
            return true;
        }
        if (recordOrgUnitId == null) {
            return true;
        }
        ImsIdentityPort.UserSummary user = identityPort.findUser(principalId).orElse(null);
        if (user != null && recordOrgUnitId.equals(user.orgUnitId())) {
            return true;
        }
        return coversUnit(principalId, recordOrgUnitId, false);
    }

    public void requireRead(int principalId, Integer recordOrgUnitId,
                            ImsConfidentiality confidentiality, boolean isParticipant, String recordLabel) {
        if (!canRead(principalId, recordOrgUnitId, confidentiality, isParticipant)) {
            throw new AccessDeniedException("no IMS read scope for " + recordLabel);
        }
    }

    public boolean canWrite(int principalId, Integer recordOrgUnitId,
                            ImsConfidentiality confidentiality, boolean isParticipant) {
        if (identityPort.isAdmin(principalId)) {
            return true;
        }
        if (!hasConfidentialityClearance(principalId, confidentiality)) {
            return false;
        }
        if (isParticipant) {
            return true;
        }
        if (recordOrgUnitId == null) {
            return true;
        }
        return coversUnit(principalId, recordOrgUnitId, true);
    }

    public void requireWrite(int principalId, Integer recordOrgUnitId,
                             ImsConfidentiality confidentiality, boolean isParticipant, String recordLabel) {
        if (!canWrite(principalId, recordOrgUnitId, confidentiality, isParticipant)) {
            throw new AccessDeniedException("no IMS write scope for " + recordLabel);
        }
    }

    public boolean hasConfidentialityClearance(int principalId, ImsConfidentiality confidentiality) {
        if (confidentiality == null || confidentiality == ImsConfidentiality.ORDINARY) {
            return true;
        }
        if (confidentiality == ImsConfidentiality.CONFIDENTIAL) {
            return identityPort.hasAuthority(principalId, "IMS_READ_CONFIDENTIAL");
        }
        return identityPort.hasAuthority(principalId, "IMS_READ_HIGHLY_CONFIDENTIAL");
    }

    private boolean coversUnit(int principalId, int targetUnitId, boolean requireWrite) {
        Set<Integer> roleIds = identityPort.roleIdsOf(principalId);
        if (roleIds.isEmpty()) {
            return false;
        }
        List<ImsRoleUnitGrant> grants = grantRepository.findByRoleIdIn(roleIds);
        if (grants.isEmpty()) {
            return false;
        }
        OrgUnit target = unitRepository.findById(targetUnitId).orElse(null);
        if (target == null) {
            return false;
        }
        Map<Integer, OrgUnit> grantedUnits = unitRepository.findAllById(
                        grants.stream().map(ImsRoleUnitGrant::getOrgUnitId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(OrgUnit::getId, u -> u));

        for (ImsRoleUnitGrant g : grants) {
            if (requireWrite && !"WRITE".equalsIgnoreCase(g.getVerb())) {
                continue;
            }
            OrgUnit granted = grantedUnits.get(g.getOrgUnitId());
            if (granted == null) {
                continue;
            }
            if (g.isIncludeBelow()) {
                if (target.getPath().startsWith(granted.getPath())) {
                    return true;
                }
            } else if (target.getId().equals(granted.getId())) {
                return true;
            }
        }
        return false;
    }
}
