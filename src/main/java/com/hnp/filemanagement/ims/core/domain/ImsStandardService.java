package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.persistence.ImsClauseRepository;
import com.hnp.filemanagement.ims.core.persistence.ImsStandardEditionRepository;
import com.hnp.filemanagement.ims.core.persistence.ImsStandardRepository;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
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
 * Management system standards, editions, and clauses catalog (roadmap 8.15 CORE-03).
 */
@Service
@Transactional(readOnly = true)
public class ImsStandardService {

    public record StandardDTO(int id, String externalId, String code, String title, String description, boolean active) {}
    public record EditionDTO(int id, String externalId, int standardId, String standardCode,
                             String editionCode, String title, boolean active) {
        public String label() { return standardCode + ":" + editionCode + " — " + title; }
    }
    public record ClauseDTO(int id, int editionId, Integer parentId, String code, String title,
                            String description, boolean active) {}

    private final ImsStandardRepository standardRepository;
    private final ImsStandardEditionRepository editionRepository;
    private final ImsClauseRepository clauseRepository;
    private final ImsAuditPort auditPort;
    private final Clock clock;

    public ImsStandardService(ImsStandardRepository standardRepository,
                              ImsStandardEditionRepository editionRepository,
                              ImsClauseRepository clauseRepository,
                              ImsAuditPort auditPort,
                              Clock clock) {
        this.standardRepository = standardRepository;
        this.editionRepository = editionRepository;
        this.clauseRepository = clauseRepository;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    public List<StandardDTO> listStandards() {
        return standardRepository.findAllByOrderByCodeAsc().stream()
                .map(s -> new StandardDTO(s.getId(), s.getExternalId(), s.getCode(), s.getTitle(), s.getDescription(), s.isActive()))
                .toList();
    }

    public List<EditionDTO> listEditions() {
        Map<Integer, String> codes = standardRepository.findAll().stream()
                .collect(Collectors.toMap(ImsStandard::getId, ImsStandard::getCode));
        return editionRepository.findAllByOrderByStandardIdAscEditionCodeDesc().stream()
                .map(e -> new EditionDTO(e.getId(), e.getExternalId(), e.getStandardId(),
                        codes.getOrDefault(e.getStandardId(), ""), e.getEditionCode(), e.getTitle(), e.isActive()))
                .toList();
    }

    public List<ClauseDTO> listClauses(Integer editionId) {
        List<ImsClause> rows = editionId == null
                ? clauseRepository.findAllByOrderByEditionIdAscCodeAsc()
                : clauseRepository.findByEditionIdOrderByCodeAsc(editionId);
        return rows.stream()
                .map(c -> new ClauseDTO(c.getId(), c.getEditionId(), c.getParentId(), c.getCode(), c.getTitle(), c.getDescription(), c.isActive()))
                .toList();
    }

    @Transactional
    public StandardDTO createStandard(String code, String title, String description, int principalId) {
        String cleanCode = requireText(code, "code").toUpperCase();
        String cleanTitle = requireText(title, "title");
        if (standardRepository.findByCodeIgnoreCase(cleanCode).isPresent()) {
            throw new DuplicateResourceException("standard already exists: " + cleanCode);
        }
        ImsStandard s = new ImsStandard();
        s.setExternalId(UUID.randomUUID().toString());
        s.setCode(cleanCode);
        s.setTitle(cleanTitle);
        s.setDescription(description != null ? description.trim() : null);
        s.setActive(true);
        s.setCreatedByUserId(principalId);
        s.setCreatedAt(Instant.now(clock));
        standardRepository.save(s);
        auditPort.record(EntityEnum.ImsStandard, s.getId(), ActionEnum.CREATE, principalId,
                "CREATE IMS STANDARD", "Create standard " + cleanCode);
        return new StandardDTO(s.getId(), s.getExternalId(), s.getCode(), s.getTitle(), s.getDescription(), s.isActive());
    }

    @Transactional
    public EditionDTO createEdition(int standardId, String editionCode, String title, int principalId) {
        ImsStandard std = standardRepository.findById(standardId)
                .orElseThrow(() -> new ResourceNotFoundException("standard not found, id=" + standardId));
        String cleanEdition = requireText(editionCode, "editionCode");
        String cleanTitle = requireText(title, "title");
        if (editionRepository.findByStandardIdAndEditionCodeIgnoreCase(standardId, cleanEdition).isPresent()) {
            throw new DuplicateResourceException("edition already exists: " + std.getCode() + ":" + cleanEdition);
        }
        ImsStandardEdition ed = new ImsStandardEdition();
        ed.setExternalId(UUID.randomUUID().toString());
        ed.setStandardId(standardId);
        ed.setEditionCode(cleanEdition);
        ed.setTitle(cleanTitle);
        ed.setActive(true);
        ed.setCreatedByUserId(principalId);
        ed.setCreatedAt(Instant.now(clock));
        editionRepository.save(ed);
        auditPort.record(EntityEnum.ImsStandard, standardId, ActionEnum.UPDATE_VALUES, principalId,
                "CREATE IMS EDITION", "Create edition " + std.getCode() + ":" + cleanEdition);
        return new EditionDTO(ed.getId(), ed.getExternalId(), standardId, std.getCode(),
                ed.getEditionCode(), ed.getTitle(), ed.isActive());
    }

    @Transactional
    public ClauseDTO createClause(int editionId, String code, String title, String description, int principalId) {
        ImsStandardEdition ed = editionRepository.findById(editionId)
                .orElseThrow(() -> new ResourceNotFoundException("standard edition not found, id=" + editionId));
        String cleanCode = requireText(code, "code");
        String cleanTitle = requireText(title, "title");
        if (clauseRepository.findByEditionIdAndCodeIgnoreCase(editionId, cleanCode).isPresent()) {
            throw new DuplicateResourceException("clause already exists in edition: " + cleanCode);
        }
        ImsClause c = new ImsClause();
        c.setEditionId(ed.getId());
        c.setCode(cleanCode);
        c.setTitle(cleanTitle);
        c.setDescription(description != null ? description.trim() : null);
        c.setActive(true);
        clauseRepository.save(c);
        auditPort.record(EntityEnum.ImsStandard, ed.getStandardId(), ActionEnum.UPDATE_VALUES, principalId,
                "CREATE IMS CLAUSE", "Create clause " + cleanCode + " in editionId=" + editionId);
        return new ClauseDTO(c.getId(), c.getEditionId(), c.getParentId(), c.getCode(), c.getTitle(), c.getDescription(), c.isActive());
    }

    private static String requireText(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new InvalidDataException(field + " is required", "ims.error.requiredField");
        }
        return v.trim();
    }
}
