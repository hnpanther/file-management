package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.LocalizedRefusal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.Optional;

/**
 * What was asked would delete a file that is on hold or still to be kept, or take it out of what keeps it (roadmap
 * 13.5) - a 409, and to an S3 client the {@code AccessDenied} an object lock answers with.
 */
@ResponseStatus(code = HttpStatus.CONFLICT)
public class RetainedException extends DependencyResourceException implements LocalizedRefusal {

    private final String messageCode;
    private final Object[] messageArguments;

    RetainedException(String message, String messageCode, Object... messageArguments) {
        super(message);
        this.messageCode = messageCode;
        this.messageArguments = messageArguments.clone();
    }

    @Override
    public Optional<String> getMessageCode() {
        return Optional.of(messageCode);
    }

    @Override
    public Object[] getMessageArguments() {
        return messageArguments.clone();
    }
}
