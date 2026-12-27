package com.hnp.filemanagement.shared.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Says at the start what an installation still runs on that the repository publishes (issue 151). A warning and not a refusal:
 * the master key alone stops a start, and on the {@code prod} profile alone, because what it protects is worth nothing under
 * a public key and setting one costs nothing.
 */
@Component
public class ShippedSecretsWarning {

    private static final Logger logger = LoggerFactory.getLogger(ShippedSecretsWarning.class);

    private final Environment environment;

    public ShippedSecretsWarning(Environment environment) {
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warn() {
        for (String warning : warnings()) {
            logger.warn(warning);
        }
    }

    /** The names of the settings, never a value. */
    List<String> warnings() {
        List<String> said = new ArrayList<>();
        if ("file_management".equals(environment.getProperty("spring.datasource.password"))) {
            said.add("the database password is the one published with the source: change it, and set FILEMANAGEMENT_DB_PASSWORD");
        }
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            said.add("not running on the prod profile: the development encryption key is accepted and the start's checks of the"
                    + " folder paths are left out. A production server sets SPRING_PROFILES_ACTIVE=prod");
        }
        return said;
    }
}
