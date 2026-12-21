ALTER TABLE webhook
    ADD COLUMN min_bytes BIGINT,
    ADD COLUMN max_bytes BIGINT,
    ADD COLUMN actor_role_id INTEGER REFERENCES role(id),
    ADD COLUMN actor_unit_id INTEGER REFERENCES org_unit(id),
    ADD CONSTRAINT ck_webhook_sizes CHECK (
        min_bytes >= 0 AND max_bytes >= 0 AND min_bytes <= max_bytes
    );
CREATE INDEX ix_webhook_actor_role ON webhook(actor_role_id) WHERE actor_role_id IS NOT NULL;
CREATE INDEX ix_webhook_actor_unit ON webhook(actor_unit_id) WHERE actor_unit_id IS NOT NULL;

ALTER TABLE folder_webhook_rule
    ADD COLUMN min_bytes BIGINT,
    ADD COLUMN max_bytes BIGINT,
    ADD COLUMN actor_role_id INTEGER REFERENCES role(id),
    ADD COLUMN actor_unit_id INTEGER REFERENCES org_unit(id),
    ADD CONSTRAINT ck_folder_webhook_rule_sizes CHECK (
        min_bytes >= 0 AND max_bytes >= 0 AND min_bytes <= max_bytes
    );
CREATE INDEX ix_folder_webhook_rule_actor_role ON folder_webhook_rule(actor_role_id) WHERE actor_role_id IS NOT NULL;
CREATE INDEX ix_folder_webhook_rule_actor_unit ON folder_webhook_rule(actor_unit_id) WHERE actor_unit_id IS NOT NULL;

ALTER TABLE folder_webhook_rule
    ADD COLUMN extensions VARCHAR(300) NOT NULL DEFAULT '',
    ADD COLUMN upload_kind VARCHAR(20) NOT NULL DEFAULT 'ALL'
        CHECK (upload_kind IN ('ALL', 'NEW_FILE', 'NEW_REVISION'));
