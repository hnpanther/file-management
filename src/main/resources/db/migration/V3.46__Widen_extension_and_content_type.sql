-- Issue 195: align stored extension and media-type widths with content_kind and upload_policy_rule
-- (16-character extensions and 255-character media types) so accepted custom kinds fit every column.
ALTER TABLE file_details
    ALTER COLUMN file_extension TYPE VARCHAR(16),
    ALTER COLUMN content_type TYPE VARCHAR(255);

ALTER TABLE file_history
    ALTER COLUMN file_extension TYPE VARCHAR(16);
