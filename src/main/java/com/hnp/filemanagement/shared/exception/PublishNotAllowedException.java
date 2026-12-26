package com.hnp.filemanagement.shared.exception;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.Optional;

/**
 * A file asked to be public by somebody who may upload but not publish (issue 152) - a 403 that says so: the general
 * one would not tell an integration that the upload itself is allowed, and only its {@code public-file} is not.
 */
@ResponseStatus(code = HttpStatus.FORBIDDEN)
public class PublishNotAllowedException extends AccessDeniedException implements LocalizedRefusal {

    public PublishNotAllowedException(String message) {
        super(message);
    }

    @Override
    public Optional<String> getMessageCode() {
        return Optional.of("file.upload.publicNotAllowed");
    }

    @Override
    public Object[] getMessageArguments() {
        return new Object[0];
    }
}
