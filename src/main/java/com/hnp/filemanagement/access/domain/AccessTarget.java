package com.hnp.filemanagement.access.domain;

/** What access is given to: one file, or one folder with everything below it - exactly one of the two. */
public record AccessTarget(Integer fileId, Integer folderId) {

    public AccessTarget {
        if ((fileId == null) == (folderId == null)) {
            throw new IllegalArgumentException("access is given to one file or one folder");
        }
    }

    public static AccessTarget file(int fileId) {
        return new AccessTarget(fileId, null);
    }

    public static AccessTarget folder(int folderId) {
        return new AccessTarget(null, folderId);
    }

    @Override
    public String toString() {
        return fileId == null ? "folder id=" + folderId : "file id=" + fileId;
    }
}
