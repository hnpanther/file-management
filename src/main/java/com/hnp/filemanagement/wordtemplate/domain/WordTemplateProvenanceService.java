package com.hnp.filemanagement.wordtemplate.domain;

import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateSubmissionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Looks up whether a DMS file was generated from a Word template (roadmap 8.27 step 2) so
 * {@code /files/file-info/{id}} can display its exact template title and pinned version number.
 */
@Service
@Transactional(readOnly = true)
public class WordTemplateProvenanceService {

    public record Provenance(
            String templateExternalId,
            String templateKey,
            String templateTitle,
            int versionNumber,
            String submissionCode,
            Instant createdAt
    ) {}

    private final WordTemplateSubmissionRepository submissionRepository;

    public WordTemplateProvenanceService(WordTemplateSubmissionRepository submissionRepository) {
        this.submissionRepository = submissionRepository;
    }

    public Optional<Provenance> ofFile(int fileInfoId) {
        return submissionRepository.findProvenanceByGeneratedFileInfoId(fileInfoId)
                .map(row -> new Provenance(
                        row.getTemplateExternalId(),
                        row.getTemplateKey(),
                        row.getTemplateTitle(),
                        row.getVersionNumber(),
                        row.getSubmissionCode(),
                        row.getCreatedAt()));
    }
}
