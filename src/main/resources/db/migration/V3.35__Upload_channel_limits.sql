-- Roadmap 13.22: the largest file each way in takes - the web pages, API v1, API v2, the network drive, S3 and the
-- IMS - under the server's own cap. A channel without a row takes what the server takes, as every one of them did
-- before this: the migration adds no row, so nothing changes until an administrator sets a limit.

CREATE TABLE upload_channel_limit
(
    channel        VARCHAR(16) PRIMARY KEY,
    max_size_bytes BIGINT NOT NULL,
    CONSTRAINT ck_upload_channel_limit_size CHECK (max_size_bytes > 0)
);
