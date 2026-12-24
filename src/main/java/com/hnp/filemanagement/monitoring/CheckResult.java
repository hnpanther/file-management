package com.hnp.filemanagement.monitoring;

import java.util.List;

/**
 * What one look of a {@link SystemCheck} found.
 *
 * @param readings what the page shows of it, well or not
 * @param problems what is wrong now; empty, all is well
 * @param measures its numbers, for the metrics
 */
public record CheckResult(List<Reading> readings, List<Problem> problems, List<Measure> measures) {

    /** One line of the page. */
    public record Reading(State state, String text) {
    }

    /** How a reading is shown. */
    public enum State { OK, WARNING, CRITICAL, OFF }

    /**
     * One number, a gauge named {@code filemanagement.<name>}.
     *
     * @param part the value of its {@code part} tag - one of a few, never a name a person gave - or null for none
     */
    public record Measure(String name, String part, double value) {
    }

    /** The check is not in use; {@code text} says how it is switched on. */
    public static CheckResult off(String text) {
        return new CheckResult(List.of(new Reading(State.OFF, text)), List.of(), List.of());
    }

    static State stateOf(Severity severity) {
        return severity == Severity.CRITICAL ? State.CRITICAL : State.WARNING;
    }

    /** The reading a problem is on the page. */
    public static Reading readingOf(Problem problem) {
        return new Reading(stateOf(problem.severity()), problem.detail());
    }
}
