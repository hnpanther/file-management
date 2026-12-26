package com.hnp.filemanagement.archive;

/**
 * An export failed after its first bytes had gone. There is no answering any more: it is let through to the server, which
 * closes the connection without ending the response - so the receiver sees a transfer that broke, never a short file. It carries no cause: Spring would look for a status on one, and
 * try to answer with it.
 */
public class ArchiveInterruptedException extends RuntimeException {

    public ArchiveInterruptedException(String message) {
        super(message);
    }
}
