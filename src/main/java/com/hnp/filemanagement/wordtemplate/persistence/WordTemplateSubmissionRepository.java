package com.hnp.filemanagement.wordtemplate.persistence;

import com.hnp.filemanagement.wordtemplate.domain.WordTemplateSubmission;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface WordTemplateSubmissionRepository extends JpaRepository<WordTemplateSubmission, Integer> {
    Optional<WordTemplateSubmission> findByExternalId(String externalId);

    interface Summary {
        String getSubmissionCode();
        String getTitle();
        String getTemplateTitle();
        int getVersionNumber();
        Integer getFileInfoId();
        Integer getFileDetailsId();
    }

    @Query("""
            select s.submissionCode as submissionCode, s.title as title, t.title as templateTitle,
                   v.versionNumber as versionNumber, s.generatedFileInfoId as fileInfoId,
                   s.generatedFileDetailsId as fileDetailsId
            from WordTemplateSubmission s
            join WordTemplateVersion v on v.id = s.templateVersionId
            join WordTemplate t on t.id = v.templateId
            where :coordinator = true or s.submittedByUserId = :principalId
            order by s.createdAt desc, s.id desc
            """)
    List<Summary> summaries(int principalId, boolean coordinator, Limit limit);

    interface ProvenanceRow {
        String getTemplateExternalId();
        String getTemplateKey();
        String getTemplateTitle();
        int getVersionNumber();
        String getSubmissionCode();
        java.time.Instant getCreatedAt();
    }

    @Query("""
            select t.externalId as templateExternalId, t.templateKey as templateKey,
                   t.title as templateTitle, v.versionNumber as versionNumber,
                   s.submissionCode as submissionCode, s.createdAt as createdAt
            from WordTemplateSubmission s
            join WordTemplateVersion v on v.id = s.templateVersionId
            join WordTemplate t on t.id = v.templateId
            where s.generatedFileInfoId = :fileInfoId
            order by s.createdAt desc, s.id desc
            limit 1
            """)
    Optional<ProvenanceRow> findProvenanceByGeneratedFileInfoId(int fileInfoId);

    List<WordTemplateSubmission> findByTemplateVersionIdOrderByCreatedAtDescIdDesc(int templateVersionId);
    boolean existsByGeneratedFileInfoId(int fileInfoId);
    boolean existsByGeneratedFileDetailsId(int fileDetailsId);
}
