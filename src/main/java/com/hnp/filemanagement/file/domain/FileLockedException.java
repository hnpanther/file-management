package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.shared.exception.LocalizedRefusal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.time.Instant;
import java.util.Optional;

/**
 * Raised when a write, move, metadata change, or delete targets a file actively checked out by
 * another user (roadmap 13.4). Maps to HTTP {@code 409 Conflict}.
 */
@ResponseStatus(code = HttpStatus.CONFLICT)
public class FileLockedException extends RuntimeException implements LocalizedRefusal {

    private final int fileId;
    private final String lockedByUsername;
    private final Instant expiresAt;
    private final String messageCode;
    private final Object[] messageArguments;

    public FileLockedException(int fileId, String lockedByUsername, Instant expiresAt,
                               String englishMessage, String messageCode, Object... messageArguments) {
        super(englishMessage);
        this.fileId = fileId;
        this.lockedByUsername = lockedByUsername;
        this.expiresAt = expiresAt;
        this.messageCode = messageCode;
        this.messageArguments = messageArguments == null ? new Object[0] : messageArguments.clone();
    }

    public int getFileId() {
        return fileId;
    }

    public String getLockedByUsername() {
        return lockedByUsername;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    @Override
    public Optional<String> getMessageCode() {
        return Optional.ofNullable(messageCode);
    }

    @Override
    public Object[] getMessageArguments() {
        return messageArguments.clone();
    }
}
