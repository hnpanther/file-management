package com.hnp.filemanagement.archive;

import java.time.Instant;
import java.util.List;

/**
 * What a folder's export holds, settled before the first byte is sent: which revisions, under which names. Nothing is
 * read from the database after it, so an export holds no connection while it is received.
 *
 * @param folderId   the folder exported
 * @param folderName its name: the ZIP's, and the one directory everything in it is under
 * @param complete   whether every file of the folder is in it; false when some are left out because the reader may not read them
 * @param entries    the files, by their place in the folder
 */
public record FolderArchive(int folderId, String folderName, boolean complete, List<Entry> entries) {

    /**
     * One file of it: the newest revision in its format.
     *
     * @param path where it is in the ZIP
     */
    public record Entry(String path, String storageKey, long size, Instant storedAt,
                        int fileInfoId, int fileDetailsId, String fileName, int version, int folderId) {
    }
}
