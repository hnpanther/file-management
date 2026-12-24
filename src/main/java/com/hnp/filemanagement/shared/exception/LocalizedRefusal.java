package com.hnp.filemanagement.shared.exception;

import java.util.Optional;

/**
 * A refusal that can be said to a person: a {@code messages.properties} entry beside the English message, which is for
 * the log and for machines. {@code GlobalExceptionHandler} and {@code UiMessages} ask for it by this, whichever
 * exception carries it.
 */
public interface LocalizedRefusal {

    /** The entry that says this to a person, when there is one. */
    Optional<String> getMessageCode();

    /** Its {@code {0}}, {@code {1}}, ... */
    Object[] getMessageArguments();
}
