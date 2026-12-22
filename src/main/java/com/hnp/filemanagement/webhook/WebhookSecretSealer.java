package com.hnp.filemanagement.webhook;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.function.BiFunction;

/**
 * Encrypts the webhook secrets an earlier release stored as they were typed ({@code V3.33}): at every start, whatever
 * is not sealed yet, once the master key is configured. Without the key they are left as they are and go on working -
 * {@link WebhookSecrets} opens both - and the log says so.
 */
@Component
public class WebhookSecretSealer {

    private static final Logger logger = LoggerFactory.getLogger(WebhookSecretSealer.class);

    private final JdbcTemplate jdbc;
    private final WebhookSecrets secrets;

    public WebhookSecretSealer(JdbcTemplate jdbc, WebhookSecrets secrets) {
        this.jdbc = jdbc;
        this.secrets = secrets;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void sealAtStart() {
        try {
            seal();
        } catch (RuntimeException e) {
            // Its message could quote a statement's values; the class says enough, and nothing depends on this.
            logger.error("webhook secrets could not be encrypted at start: {}", e.getClass().getSimpleName());
        }
    }

    /** Seals what is stored in the clear, and says how many values that was. */
    public int seal() {
        return seal("folder_webhook_rule", "signing_secret", secrets::sealFolderSigning)
                + seal("folder_webhook_rule", "auth_header_value", secrets::sealFolderAuth)
                + seal("user_notification_preference", "webhook_secret", secrets::sealNotification);
    }

    private int seal(String table, String column, BiFunction<Integer, String, String> sealer) {
        record Plain(int id, String value) { }
        var rows = jdbc.query("SELECT id, " + column + " FROM " + table + " WHERE " + column + " NOT LIKE '"
                + WebhookSecrets.SEALED + "%' ORDER BY id", (rs, i) -> new Plain(rs.getInt(1), rs.getString(2)));
        if (rows.isEmpty()) {
            return 0;
        }
        if (!secrets.configured()) {
            logger.warn("{} secrets in {}.{} are stored unencrypted: set filemanagement.s3-api.secret-encryption-key",
                    rows.size(), table, column);
            return 0;
        }
        int sealed = 0;
        for (Plain row : rows) {
            // Only over the value read: one a person replaced meanwhile is sealed already.
            sealed += jdbc.update("UPDATE " + table + " SET " + column + " = ? WHERE id = ? AND " + column + " = ?",
                    sealer.apply(row.id(), row.value()), row.id(), row.value());
        }
        logger.info("encrypted {} secrets in {}.{}", sealed, table, column);
        return sealed;
    }
}
