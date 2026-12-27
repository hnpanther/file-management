package com.hnp.filemanagement.identity.domain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Encrypts what is stored under the master key again after the key was changed (issue 151): at every start, whatever opens
 * only with the previous key - the one configured as such, or the development key an installation ran on - is sealed under the
 * current one. So the key is changed by setting it, and no S3 key, webhook or one-time-code service has to be set up again.
 */
@Component
public class SecretResealer {

    private static final Logger logger = LoggerFactory.getLogger(SecretResealer.class);

    /** A column of secrets: its table, and in SQL what each is bound to ({@code S3SecretCipher}'s associated data). */
    private record Column(String table, String name, String boundTo) {
    }

    private static final List<Column> COLUMNS = List.of(
            new Column("api_key", "secret_encrypted", "key_id"),
            new Column("webhook", "signing_secret", "'webhook:' || id || ':signing'"),
            new Column("webhook", "previous_signing_secret", "'webhook:' || id || ':signing'"),
            new Column("webhook", "auth_secret", "'webhook:' || id || ':auth'"),
            new Column("folder_webhook_rule", "signing_secret", "'folder-webhook:' || id || ':signing'"),
            new Column("folder_webhook_rule", "auth_header_value", "'folder-webhook:' || id || ':auth'"),
            new Column("user_notification_preference", "webhook_secret", "'notification-webhook:' || id"),
            new Column("otp_setting", "header_value", "'otp-setting:header'"));

    private final JdbcTemplate jdbc;
    private final S3SecretCipher cipher;

    public SecretResealer(JdbcTemplate jdbc, S3SecretCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void resealAtStart() {
        try {
            reseal();
        } catch (RuntimeException e) {
            // Its message could quote a statement's values. Until the next start they are read with the previous key.
            logger.error("secrets could not be encrypted under the current master key: {}", e.getClass().getSimpleName());
        }
    }

    /** Seals under the current key what is not, and says how many values that was. */
    public int reseal() {
        return cipher.configured() ? COLUMNS.stream().mapToInt(this::reseal).sum() : 0;
    }

    private int reseal(Column column) {
        record Sealed(int id, String value, String boundTo) {
        }
        int done = 0;
        int unreadable = 0;
        for (Sealed row : jdbc.query("SELECT id, " + column.name() + ", " + column.boundTo() + " FROM " + column.table()
                + " WHERE " + column.name() + " LIKE 'v1:%' ORDER BY id",
                (rs, n) -> new Sealed(rs.getInt(1), rs.getString(2), rs.getString(3)))) {
            Optional<String> sealed;
            try {
                sealed = cipher.resealed(row.value(), row.boundTo());
            } catch (IllegalStateException e) {
                unreadable++;
                continue;
            }
            if (sealed.isPresent()) {
                // Only over the value read: one a person replaced meanwhile is sealed already.
                done += jdbc.update("UPDATE " + column.table() + " SET " + column.name() + " = ? WHERE id = ? AND "
                        + column.name() + " = ?", sealed.get(), row.id(), row.value());
            }
        }
        if (done > 0) {
            logger.info("encrypted {} secrets in {}.{} under the current master key", done, column.table(), column.name());
        }
        if (unreadable > 0) {
            logger.warn("{} secrets in {}.{} open neither with the master key nor with the previous one", unreadable,
                    column.table(), column.name());
        }
        return done;
    }
}
