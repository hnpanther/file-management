-- Issue 126: record refused API key (KEY) and S3 key (S3) authentication attempts alongside WEB and API
-- in sign_in_event, so revoked/expired/unknown/bad-signature key attempts appear in /settings/sign-ins.
-- Successful key requests remain unrecorded (every call is one, and action/download history already records them).

ALTER TABLE sign_in_event DROP CONSTRAINT ck_sign_in_event_channel;
ALTER TABLE sign_in_event ADD CONSTRAINT ck_sign_in_event_channel CHECK (channel IN ('WEB', 'API', 'KEY', 'S3'));
