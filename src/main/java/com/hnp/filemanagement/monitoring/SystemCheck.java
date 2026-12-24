package com.hnp.filemanagement.monitoring;

import java.time.Instant;

/**
 * One thing the application watches about itself (roadmap 13.8). A new one is a component that implements this: the
 * {@link SystemMonitor} finds it, looks once a minute, raises and closes its alerts, shows its readings and publishes its
 * numbers. It needs a title, {@code monitoring.check.<key>}, in the messages.
 *
 * <p>A look must be cheap, and must not change anything. How long something has to be wrong before it is a problem is the
 * check's own to say; how often people are told of it is not.
 */
public interface SystemCheck {

    /** Its name, unique and never changed: the alerts are kept by it. */
    String key();

    /** @throws RuntimeException it could not look; its alerts then stay as they are */
    CheckResult look(Instant now);
}
