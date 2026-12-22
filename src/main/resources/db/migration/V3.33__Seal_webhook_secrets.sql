-- The folder webhooks' secrets and the personal notification webhooks' were stored as they were typed; from this
-- release they are encrypted under the S3 keys' master key, as a subscription's are (V3.22), and a ciphertext is
-- longer than what it hides. What is stored already is encrypted by the application at its next start, once the
-- master key is configured (WebhookSecretSealer) - SQL has no key to do it with.
ALTER TABLE folder_webhook_rule
    ALTER COLUMN signing_secret TYPE varchar(2000),
    ALTER COLUMN auth_header_value TYPE varchar(6000);

ALTER TABLE user_notification_preference
    ALTER COLUMN webhook_secret TYPE varchar(2000);
