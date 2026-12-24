-- Whether an API key (v1) may give people access to files and folders in the folders it writes to, and see who was given
-- (roadmap 13.25). Off for every key there is, and for a new one until it is asked for: every v1 key holds the same fixed
-- permissions, so without a switch of its own each key made to file documents could also open them to anybody.
ALTER TABLE api_key ADD COLUMN may_give_access BOOLEAN NOT NULL DEFAULT FALSE;
