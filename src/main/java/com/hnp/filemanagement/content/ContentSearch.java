package com.hnp.filemanagement.content;

import com.hnp.filemanagement.folder.domain.FolderReadScope;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Where a content search runs (roadmap 11, "One search, two engines"): a query and a reader's scope
 * in, revisions and their matching pages out - never SQL or an engine's own language beyond this
 * line, so that another engine (OpenSearch, 11.6) can answer the same calls. Whatever the engine,
 * <b>a file the reader may not open is never a result, a page or a count</b>: the scope is applied by
 * the engine, in its query.
 *
 * <p>A revision matches when it holds every {@linkplain ContentQuery.Unit unit} of the query - each on any of
 * its pages, slides or sheets, or in its name (roadmap 11.7) - and whatever else the criteria ask: its folder,
 * its metadata and its folders', its kind, its date (roadmap 12.8).
 */
public interface ContentSearch {

    /**
     * A revision found: its file, its folder, upload time, size, uploader, visibility, how well it matched (0
     * unless the best match was asked first), whether its name alone holds every word, and {@code limited} when
     * the words are on more pages than are ranked and the best match is the best of the newest of them.
     */
    record Hit(int fileDetailsId, String fileDetailsExternalId, int version, String fileExtension, int fileId,
               String fileExternalId, String fileName, int lastVersion, int folderId, String folderName, String folderPath,
               double rank, boolean nameMatched, boolean limited, String metadata,
               Instant createdAt, long fileSize, String createdBy, boolean publicVisible) {

        @Override
        public String toString() {
            // Never the metadata - it may be personal.
            return "Hit[file details " + fileDetailsId + ", rank " + rank + "]";
        }
    }

    /** A page, slide or sheet of a revision that matched, with its text for the snippet. */
    record Page(int pageNumber, int part, String unit, String label, String source, String text) {

        @Override
        public String toString() {
            return "Page[" + unit + " " + pageNumber + "." + part + ", " + source + "]";
        }
    }

    /** The pages of a revision that hold the words: how many, and the first of them. */
    record Pages(int total, List<Page> shown) {

        static final Pages NONE = new Pages(0, List.of());
    }

    /**
     * Revisions matching {@code criteria} that the reader may open, in the order asked - for the best match, a
     * name that holds every word first, then a page that does; the newest first where there are no words to
     * rank by, and nothing is ranked in any other order. {@code metadata} of a
     * hit is its document only when the criteria asked the file's metadata.
     *
     * @return up to {@code size + 1}: the page, and one more if there is a next
     */
    List<Hit> search(SearchCriteria criteria, FolderReadScope scope, int page, int size);

    /**
     * The pages of these revisions that hold every word - or, where no page of one does, those that hold some,
     * the most of them first - at most {@code perRevision} of each, and their number. For revisions already
     * found in the reader's scope ({@link #search}), never others; one found by its name alone may have none.
     */
    Map<Integer, Pages> pages(SearchCriteria criteria, List<Integer> fileDetailsIds, int perRevision);
}
