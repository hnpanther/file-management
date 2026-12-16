-- File check-out / check-in locking (roadmap 13.4): prevents conflicting edits while ensuring a
-- lock always expires automatically so a user on leave never leaves a file permanently locked.
-- lock_token prepares the same lock model for WebDAV (roadmap 13.19) and external integrations.

ALTER TABLE file_info
    ADD COLUMN checked_out_by         INTEGER,
    ADD COLUMN checked_out_at         TIMESTAMPTZ(0),
    ADD COLUMN checked_out_expires_at TIMESTAMPTZ(0),
    ADD COLUMN lock_token             VARCHAR(64),
    ADD COLUMN lock_reason            VARCHAR(250),
    ADD CONSTRAINT fk_file_info_checked_out_by FOREIGN KEY (checked_out_by) REFERENCES app_user (id) ON DELETE SET NULL;

CREATE INDEX ix_file_info_checked_out_expires
    ON file_info (checked_out_expires_at)
    WHERE checked_out_by IS NOT NULL;

CREATE INDEX fk_file_info_checked_out_by
    ON file_info (checked_out_by)
    WHERE checked_out_by IS NOT NULL;
