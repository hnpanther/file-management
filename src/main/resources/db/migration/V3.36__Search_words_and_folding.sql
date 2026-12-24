-- Roadmap 11.7: what the content search still missed - "nameye" written with a hamza and "name" are one word, and
-- "did you mean" has the words of the archive to look in.

-- The fold of a name (SearchKey) now makes U+0629 (teh marbuta) and U+06D5 (what decomposition leaves of U+06C0, heh
-- with hamza above) a plain heh. A stored key is that fold already, so the two letters are all there is to put right.
UPDATE folder SET search_name = translate(search_name, U&'\0629\06D5', U&'\0647\0647'),
                  search_display_name = translate(search_display_name, U&'\0629\06D5', U&'\0647\0647')
WHERE search_name ~ U&'[\0629\06D5]' OR search_display_name ~ U&'[\0629\06D5]';
UPDATE file_info SET search_name = translate(search_name, U&'\0629\06D5', U&'\0647\0647'),
                     search_description = translate(search_description, U&'\0629\06D5', U&'\0647\0647')
WHERE search_name ~ U&'[\0629\06D5]' OR search_description ~ U&'[\0629\06D5]';
UPDATE file_details SET search_name = translate(search_name, U&'\0629\06D5', U&'\0647\0647'),
                        search_description = translate(search_description, U&'\0629\06D5', U&'\0647\0647')
WHERE search_name ~ U&'[\0629\06D5]' OR search_description ~ U&'[\0629\06D5]';
UPDATE file_history SET search_name = translate(search_name, U&'\0629\06D5', U&'\0647\0647')
WHERE search_name ~ U&'[\0629\06D5]';
UPDATE trash_entry SET search_name = translate(search_name, U&'\0629\06D5', U&'\0647\0647')
WHERE search_name ~ U&'[\0629\06D5]';
UPDATE ims_controlled_document SET search_key = translate(search_key, U&'\0629\06D5', U&'\0647\0647')
WHERE search_key ~ U&'[\0629\06D5]';
UPDATE ims_action_case SET search_key = translate(search_key, U&'\0629\06D5', U&'\0647\0647')
WHERE search_key ~ U&'[\0629\06D5]';
UPDATE ims_audit_programme SET search_key = translate(search_key, U&'\0629\06D5', U&'\0647\0647')
WHERE search_key ~ U&'[\0629\06D5]';

-- The pages' text may be gigabytes: it is not folded again here, while the application waits to start, but by
-- ContentIndexer a revision at a time, from the text already read - no file is read or recognised again.
--   indexed   the ContentIndexer.VERSION the revision's pages were last worked through by; 0, not yet
ALTER TABLE file_content ADD COLUMN indexed SMALLINT NOT NULL DEFAULT 0;
CREATE INDEX ix_file_content_to_index ON file_content (indexed, file_details_id) WHERE state = 'DONE';

-- The words read in the archive, folded, for "did you mean": letters alone, three to thirty of them.
--   files   how many revisions the word was found in, counted up to a thousand and never down - a weight that tells a
--           word from a slip of the OCR, not a figure. A word whose files are gone stays; it is never offered, for a
--           word is offered only when a search for it, as the person asking, finds a file.
CREATE TABLE content_lexicon
(
    word  VARCHAR(30) NOT NULL,
    files INTEGER     NOT NULL,
    CONSTRAINT pk_content_lexicon PRIMARY KEY (word)
);
CREATE INDEX ix_content_lexicon_word_trgm ON content_lexicon USING gin (word gin_trgm_ops);
