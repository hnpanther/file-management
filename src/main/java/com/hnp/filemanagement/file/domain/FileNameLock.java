package com.hnp.filemanagement.file.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * One name in one folder, held until the transaction ends: whoever puts a file there takes it before asking whether the
 * name is free, so two first uploads of one name come one after the other - the second finds the first's file, and is a
 * version of it or a refusal, not the unique index's 500 (issue 163). It is also what keeps the folded name unique:
 * {@code uq_file_info_name_per_folder} guards the exact spelling alone (issue 169).
 *
 * <p>An advisory lock, of a name that may not be there yet. Nobody waits for it but uploads of the same name. Taken before
 * any file's row, except by a move, which holds the file it moves.
 */
@Component
public class FileNameLock {

    private final JdbcTemplate jdbc;

    public FileNameLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @param searchName the name without its extension, folded ({@code SearchKey.of}) */
    public void hold(int folderId, String searchName) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> null,
                "file-name/" + folderId + "/" + searchName);
    }
}
