package com.hnp.filemanagement.ims.core.domain;

/**
 * A state a record may be moved to from where it is, as its page offers it.
 *
 * @param to         the state
 * @param reason     whether the page asks for a reason first
 * @param onward     whether it is the usual way on: the others go back, put off or break off
 */
public record ImsNextStep(String to, boolean reason, boolean onward) {}
