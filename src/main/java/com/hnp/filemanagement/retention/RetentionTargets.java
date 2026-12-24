package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/** What a rule or a hold may name - a folder or a file of the tree that whoever names it may read - and its words. */
@Component
class RetentionTargets {

    private final FolderAccessService folderAccessService;
    private final FileInfoRepository fileInfoRepository;

    RetentionTargets(FolderAccessService folderAccessService, FileInfoRepository fileInfoRepository) {
        this.folderAccessService = folderAccessService;
        this.fileInfoRepository = fileInfoRepository;
    }

    Folder requireFolder(int folderId, int principalId) {
        Folder folder = folderAccessService.requireFolder(folderId);
        FolderAccessService.requireOutsideBin(folder);
        if (!folderAccessService.accessFor(principalId).canRead(folder.getPath())) {
            throw new AccessDeniedException("no read access to folder id=" + folderId);
        }
        return folder;
    }

    FileInfo requireFile(int fileInfoId, int principalId) {
        FileInfo file = fileInfoRepository.findById(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file info with id=" + fileInfoId + " not exists"));
        folderAccessService.requireReadAccess(folderAccessService.accessFor(principalId), file);
        return file;
    }

    static String required(String typed, int length, String messageCode) {
        String text = optional(typed, length, messageCode);
        if (text == null) {
            throw new InvalidDataException("a text is missing", messageCode, length);
        }
        return text;
    }

    static String optional(String typed, int length, String messageCode) {
        String text = typed == null ? "" : typed.strip();
        if (text.length() > length) {
            throw new InvalidDataException("a text is longer than " + length + " characters", messageCode, length);
        }
        return text.isEmpty() ? null : text;
    }
}
