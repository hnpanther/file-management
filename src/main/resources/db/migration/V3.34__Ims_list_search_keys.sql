-- The IMS lists are searched, ordered and paged by the database (roadmap 8.24, issue 131).
--
-- search_key: the record's code and title as SearchKey.forSearch folds them, a line between the two (no folded
-- term holds one) - Persian
-- and Arabic letters one, digits ASCII, no spaces and no half-spaces, upper case. The entities write it with
-- the code and the title (ImsSearchKey); the rows that exist are filled here by the same rules in SQL.
-- A unit's name is matched among the units, which every list has read already, so it needs no key.

CREATE FUNCTION pg_temp.ims_fold(value TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE AS $$
    SELECT upper(translate(
        regexp_replace(normalize(value, NFKD),
            '[\s\u0001-\u001F\u007F-\u009F\u00AD\u0300-\u036F\u0483-\u0489\u0610-\u061C\u0640\u064B-\u065F\u0670\u06D6-\u06DD\u06DF-\u06E4\u06E7\u06E8\u06EA-\u06ED\u180E\u2000-\u200F\u2028-\u202F\u205F-\u206F\u20D0-\u20F0\u3000\uFE00-\uFE0F\uFEFF]',
            '', 'g'),
        U&'\06F0\06F1\06F2\06F3\06F4\06F5\06F6\06F7\06F8\06F9\0660\0661\0662\0663\0664\0665\0666\0667\0668\0669\064A\0649\0643',
        U&'01234567890123456789\06CC\06CC\06A9'))
$$;

ALTER TABLE ims_controlled_document ADD COLUMN search_key TEXT;
UPDATE ims_controlled_document SET search_key = pg_temp.ims_fold(code) || E'\n' || pg_temp.ims_fold(title);
ALTER TABLE ims_controlled_document ALTER COLUMN search_key SET NOT NULL;
CREATE INDEX ix_ims_cd_search_key_trgm ON ims_controlled_document USING gin (search_key gin_trgm_ops);
CREATE INDEX ix_ims_cd_created ON ims_controlled_document (created_at DESC, id DESC);

ALTER TABLE ims_action_case ADD COLUMN search_key TEXT;
UPDATE ims_action_case SET search_key = pg_temp.ims_fold(code) || E'\n' || pg_temp.ims_fold(title);
ALTER TABLE ims_action_case ALTER COLUMN search_key SET NOT NULL;
CREATE INDEX ix_ims_ac_search_key_trgm ON ims_action_case USING gin (search_key gin_trgm_ops);
CREATE INDEX ix_ims_ac_created ON ims_action_case (created_at DESC, id DESC);

ALTER TABLE ims_audit_programme ADD COLUMN search_key TEXT;
UPDATE ims_audit_programme SET search_key = pg_temp.ims_fold(code) || E'\n' || pg_temp.ims_fold(title);
ALTER TABLE ims_audit_programme ALTER COLUMN search_key SET NOT NULL;
CREATE INDEX ix_ims_ap_search_key_trgm ON ims_audit_programme USING gin (search_key gin_trgm_ops);
