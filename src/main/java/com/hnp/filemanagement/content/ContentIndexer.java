package com.hnp.filemanagement.content;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Collection;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * Works through what was read, for what a search needs besides the text itself (roadmap 11.7): the text folded by the
 * rules of today ({@link ContentFolding}), and the words of the archive that "did you mean" looks in
 * ({@link ContentLexicon}). From the text already stored: no file is read, and no Tika asked, again.
 *
 * <p>Every revision carries the {@link #VERSION} it was last worked through by. A new reading has none, and is worked
 * through soon after; when the folding changes, {@code VERSION} goes up and the whole archive is worked through again,
 * the newest first, while the application runs. Until its turn a revision is searched as it was folded before.
 *
 * <p>One revision at a time, each in a transaction of its own, and for {@link #A_TURN} of every minute at most: it is
 * never in the way of a search or a reading, and one interrupted is simply done again.
 */
@Component
public class ContentIndexer {

    /**
     * Raised by a change of {@link ContentFolding}. Zero is "not yet"; 1, the first (2.20.0): {@code ۀ} and
     * {@code ة} folded to {@code ه}, and the words collected.
     */
    static final int VERSION = 1;

    static final Duration A_TURN = Duration.ofSeconds(20);

    private static final Logger logger = LoggerFactory.getLogger(ContentIndexer.class);

    private final FileContentRepository repository;
    private final ContentLexicon lexicon;
    private final ContentSearchProperties properties;
    private final TransactionTemplate transactions;

    public ContentIndexer(FileContentRepository repository, ContentLexicon lexicon, ContentSearchProperties properties,
                          TransactionTemplate transactions) {
        this.repository = repository;
        this.lexicon = lexicon;
        this.properties = properties;
        this.transactions = transactions;
    }

    @Scheduled(initialDelay = 1, fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void scheduled() {
        if (!properties.enabled() && !properties.extraction().enabled()) {
            return;
        }
        try {
            int done = work(A_TURN);
            if (done > 0) {
                logger.info("content index: {} revision(s) worked through, {} left", done, repository.toIndex(VERSION));
            }
        } catch (RuntimeException e) {
            logger.error("content index: a revision could not be worked through, and is tried again in a minute", e);
        }
    }

    /**
     * Revisions one after the other until none is left or the time is up.
     *
     * @return how many
     */
    int work(Duration most) {
        long until = System.nanoTime() + most.toNanos();
        int done = 0;
        while (System.nanoTime() < until && !Thread.currentThread().isInterrupted()
                && Boolean.TRUE.equals(transactions.execute(status -> workThroughOne()))) {
            done++;
        }
        return done;
    }

    private boolean workThroughOne() {
        return repository.claimToIndex(VERSION).map(fileDetailsId -> {
            Collection<String> words = new TreeSet<>();
            repository.foldAgain(fileDetailsId, text -> {
                String folded = ContentFolding.fold(text);
                ContentLexicon.collect(folded, words);
                return folded;
            });
            lexicon.add(words);
            repository.indexed(fileDetailsId, VERSION);
            return true;
        }).orElse(false);
    }
}
