package com.hnp.filemanagement.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

/**
 * The record of a byte write that is under way ({@code V2.13}, roadmap 2.3).
 *
 * <p>Both methods commit <b>by themselves</b>, and that is the whole point: the
 * upload's transaction is the thing whose outcome is in doubt, so a note that outlives it cannot
 * be written inside it. {@code begin} commits before the bytes are written and {@code finish}
 * commits after the outer transaction has ended, whichever way it ended - so a row that is still
 * here is a write whose outcome nobody got to record.
 *
 * <p>On connections of its own ({@link JournalConnections}), never on a second one of the application's pool: the
 * upload already holds one of those, and enough uploads at once would each wait for another's (issue 170).
 */
@Service
public class StorageWriteJournal {

    private static final Logger logger = LoggerFactory.getLogger(StorageWriteJournal.class);

    private final JournalConnections connections;
    private final Clock clock;

    public StorageWriteJournal(JournalConnections connections, Clock clock) {
        this.connections = connections;
        this.clock = clock;
    }

    /** Notes that this key is about to be written, and returns the note's id. */
    public Integer begin(String storageKey) {
        try (Connection connection = connections.open(); PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO file_storage_write (storage_key, created_at) VALUES (?, ?) RETURNING id")) {
            insert.setString(1, storageKey);
            insert.setTimestamp(2, Timestamp.from(Instant.now(clock)));
            try (ResultSet row = insert.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        } catch (SQLException e) {
            throw new DataAccessResourceFailureException("could not note the write of key=" + storageKey, e);
        }
    }

    /**
     * Removes the note: the write's outcome is settled, and nothing has to look at it again.
     *
     * <p>Never throws. It runs in {@code afterCompletion}, where an exception would be swallowed
     * by the transaction manager anyway, and where failing would leave the caller believing its
     * upload failed after it has already succeeded. A note that survives is harmless - the sweeper
     * finds a key a revision claims and lets it be.
     */
    public void finish(Integer id) {
        try (Connection connection = connections.open();
             PreparedStatement delete = connection.prepareStatement("DELETE FROM file_storage_write WHERE id = ?")) {
            delete.setInt(1, id);
            delete.executeUpdate();
        } catch (SQLException | RuntimeException e) {
            logger.warn("could not clear storage write journal entry id={}; the sweeper will", id, e);
        }
    }
}
