package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsFormSubmission;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface ImsFormSubmissionRepository extends JpaRepository<ImsFormSubmission, Integer> {
    Optional<ImsFormSubmission> findByExternalId(String externalId);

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
            from ImsFormSubmission s
            join ImsFormTemplateVersion v on v.id = s.templateVersionId
            join ImsFormTemplate t on t.id = v.templateId
            where :coordinator = true or s.submittedByUserId = :principalId
            order by s.createdAt desc, s.id desc
            """)
    List<Summary> summaries(int principalId, boolean coordinator, Limit limit);

    List<ImsFormSubmission> findByTemplateVersionIdOrderByCreatedAtDescIdDesc(int templateVersionId);
    boolean existsByGeneratedFileInfoId(int fileInfoId);
    boolean existsByGeneratedFileDetailsId(int fileDetailsId);
}
