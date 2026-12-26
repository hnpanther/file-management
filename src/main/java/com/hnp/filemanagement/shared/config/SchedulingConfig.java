package com.hnp.filemanagement.shared.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on the scheduled jobs - the sweepers, the retentions, the nightly checks, the content index.
 *
 * <p>They run on {@code spring.task.scheduling.pool.size} threads, not on the one Spring Boot starts with: with
 * one, the integrity check of a large store held up every other job for as long as it read (issue 171). A job
 * never runs beside itself - the next run waits for the last - but it may run beside any other, as it always could
 * beside a request.
 *
 * <p>It is a configuration of its own rather than an annotation on the application class so that
 * the reason for the scheduler's threads is written down next to it. A job checks its own switch
 * itself (as {@code StorageSweeper} does {@code filemanagement.storage.sweep-enabled}) instead of being
 * conditional on it, so that the setting can be read in one place and the bean stays there to be called by hand.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
