package com.hnp.filemanagement.wordtemplate.domain;

import com.hnp.filemanagement.trash.TrashPurgeGuard;
import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateSubmissionRepository;
import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateVersionRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Prevents permanent purge from the recycle bin whenever a DMS file or revision is referenced as a
 * raw Word ({@code .docx}) template version or as a generated Word template submission (roadmap 8.27).
 */
@Component
public class WordTemplateTrashPurgeGuard implements TrashPurgeGuard {

    private final WordTemplateVersionRepository versionRepository;
    private final WordTemplateSubmissionRepository submissionRepository;

    public WordTemplateTrashPurgeGuard(WordTemplateVersionRepository versionRepository,
                                       WordTemplateSubmissionRepository submissionRepository) {
        this.versionRepository = versionRepository;
        this.submissionRepository = submissionRepository;
    }

    @Override
    public Optional<String> reasonFileCannotBePurged(int fileInfoId) {
        if (versionRepository.existsByDocxFileInfoId(fileInfoId)) {
            return Optional.of("referenced as a Word template file");
        }
        if (submissionRepository.existsByGeneratedFileInfoId(fileInfoId)) {
            return Optional.of("referenced as a generated Word template submission");
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> reasonRevisionCannotBePurged(int fileDetailsId) {
        if (versionRepository.existsByDocxFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as a Word template version");
        }
        if (submissionRepository.existsByGeneratedFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as a generated Word template submission revision");
        }
        return Optional.empty();
    }
}
