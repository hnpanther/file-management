package com.hnp.filemanagement.monitoring;

/**
 * Something a {@link SystemCheck} found that a person should know of.
 *
 * @param part   which part of the check it is about, so that two of them are two alerts: {@code storage}, {@code temp}
 * @param detail the sentence a person reads; it names no file and nobody
 */
public record Problem(String part, Severity severity, String detail) {
}
