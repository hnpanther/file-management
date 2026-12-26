-- Whether an API key (v1) may make a file public as it uploads it (issue 152). Until now every key could, and so could
-- everybody who may upload: public files are listed for every signed-in person, or for anybody at all.
-- Off for a new key until it is asked for. On for every v1 key there is, revoked ones included (a replacement copies the
-- revoked key's switches): an integration that publishes today goes on without a change, and an administrator takes it
-- from the keys that do not need it. An S3 key never publishes, so it is off for those.
ALTER TABLE api_key ADD COLUMN may_publish BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE api_key SET may_publish = TRUE WHERE kind = 'V1';
