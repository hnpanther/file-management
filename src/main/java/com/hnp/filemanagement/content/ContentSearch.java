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
 * <p>A revision matches when one of its pages, slides or sheets holds every word of the query, and
 * when it holds whatever else the criteria ask - its name, its folder, its metadata and its folders',
 * its kind, its date (roadmap 12.8).
 */
public interface ContentSearch {

    /**
     * A revision found: its file, its folder, upload time, size, uploader, visibility, how well it matched
     * and on how many of its pages - {@code limited} when the query matched more pages than are ranked, and
     * the answer comes from the newest of them.
     */
    record Hit(int fileDetailsId, String fileDetailsExternalId, int version, String fileExtension, int fileId,
               String fileExternalId, String fileName, int lastVersion, int folderId, String folderName, String folderPath,
               double rank, int pages, boolean limited, String metadata,
               Instant createdAt, long fileSize, String createdBy, boolean publicVisible) {

        @Override
        public String toString() {
            // Never the metadata - it may be personal.
            return "Hit[file details " + fileDetailsId + ", rank " + rank + ", " + pages + " pages]";
        }
    }

    /** A page, slide or sheet of a revision that matched, with its text for the snippet. */
    record Page(int pageNumber, int part, String unit, String label, String source, String text) {

        @Override
        public String toString() {
            return "Page[" + unit + " " + pageNumber + "." + part + ", " + source + "]";
        }
    }

    /**
     * Revisions matching {@code criteria} that the reader may open, in the order asked - the words'
     * pages ranked when there are words, the newest first when there are none. {@code metadata} of a
     * hit is its document only when the criteria asked the file's metadata.
     *
     * @return up to {@code size + 1}: the page, and one more if there is a next
     */
    List<Hit> search(SearchCriteria criteria, FolderReadScope scope, int page, int size);

    /**
     * The pages of these revisions that match, in page order, at most {@code perRevision} of each - for
     * revisions already found in the reader's scope ({@link #search}), never others.
     */
    Map<Integer, List<Page>> pages(ContentQuery query, List<Integer> fileDetailsIds, int perRevision);
}
