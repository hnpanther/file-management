package com.hnp.filemanagement.folder.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.Getter;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.Subselect;
import org.hibernate.annotations.Synchronize;

/**
 * Which single files were given to which person - themselves, through a role or through their unit (roadmap 13.25) - as
 * one row per (person, share): read only, never stored, {@link GrantedFolderPath}'s counterpart for files.
 *
 * <p>Reading, and nothing else: no list of what a person may write, delete, share or hold asks here. A file in the
 * recycle bin is left out, as a folder's grant is; its share waits for a restore. A key has no rows: what a key reaches
 * is the folders granted to it.
 */
@Entity
@Immutable
@Getter
@Subselect(OpenedFile.SQL)
@Synchronize({"access_share", "user_role", "org_unit", "app_user", "file_info", "folder"})
public class OpenedFile {

    /** Its columns: {@code id}, {@code user_id}, {@code file_id}, {@code folder_id} and {@code folder_path}. */
    public static final String SQL = """
        SELECT s.id || '-' || s.user_id AS id, s.user_id AS user_id, s.file_info_id AS file_id, f.id AS folder_id,
               f.path AS folder_path
        FROM (""" + AccessShareSql.REACHING + """
        ) s JOIN file_info fi ON fi.id = s.file_info_id JOIN folder f ON f.id = fi.folder_id
        WHERE s.file_info_id IS NOT NULL AND f.path NOT LIKE '/0/%'
        """;

    @Id
    private String id;

    @Column(name = "user_id")
    private int userId;

    @Column(name = "file_id")
    private int fileId;

    @Column(name = "folder_id")
    private int folderId;

    @Column(name = "folder_path")
    private String folderPath;

    protected OpenedFile() {
    }
}
