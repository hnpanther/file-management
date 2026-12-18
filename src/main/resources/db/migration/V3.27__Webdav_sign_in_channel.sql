-- WebDAV network-drive sign-in channel (roadmap 13.19).
-- Widens ck_sign_in_event_channel so failed WebDAV Basic-auth attempts are recorded under channel 'DAV'.

ALTER TABLE sign_in_event DROP CONSTRAINT ck_sign_in_event_channel;
ALTER TABLE sign_in_event ADD CONSTRAINT ck_sign_in_event_channel
    CHECK (channel IN ('WEB', 'API', 'KEY', 'S3', 'DAV'));
