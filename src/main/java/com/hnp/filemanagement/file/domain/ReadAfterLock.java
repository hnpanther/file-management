package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.folder.domain.Folder;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.hibernate.Session;

import java.util.function.Supplier;

/**
 * A file read after its row was locked, as committed now. A query answers with the entity the transaction already holds,
 * its old values and all: a caller that had looked at the file before - the network drive finding it by its name - would
 * then decide on what was true before it waited for the lock (issue 163).
 */
final class ReadAfterLock {

    private ReadAfterLock() {
    }

    /**
     * @param folderPath the path of the file's folder, as the lock read it
     * @param read       the query that finds the file
     */
    static FileInfo file(EntityManager entityManager, int fileInfoId, String folderPath, Supplier<FileInfo> read) {
        Session session = entityManager.unwrap(Session.class);
        FileInfo held = session.getReference(FileInfo.class, fileInfoId);
        boolean readBefore = Hibernate.isInitialized(held);
        if (!readBefore) {
            // The reference made only to ask: the query below is to make the entity.
            session.detach(held);
            return read.get();
        }
        entityManager.flush();
        FileInfo file = read.get();
        entityManager.refresh(file);
        Folder folder = file.getFolder();
        if (!folderPath.equals(folder.getPath())) {
            entityManager.refresh(folder);
        }
        return file;
    }
}
