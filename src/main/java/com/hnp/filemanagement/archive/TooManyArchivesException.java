package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.shared.exception.LocalizedRefusal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.Optional;

/** The caller is receiving as many exports as one may at once: a 429, worth repeating when one of them is done. */
@ResponseStatus(code = HttpStatus.TOO_MANY_REQUESTS)
public class TooManyArchivesException extends RuntimeException implements LocalizedRefusal {

    private final int most;

    public TooManyArchivesException(int most) {
        super("you are receiving " + most + " folder exports already, which is as many as one may at once; try again when one is done");
        this.most = most;
    }

    @Override
    public Optional<String> getMessageCode() {
        return Optional.of("archive.tooMany");
    }

    @Override
    public Object[] getMessageArguments() {
        return new Object[]{most};
    }
}
