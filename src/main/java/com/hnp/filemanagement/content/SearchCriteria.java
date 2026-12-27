package com.hnp.filemanagement.content;

import com.hnp.filemanagement.form.MetadataRange;
import java.time.Instant;
import java.util.List;

/**
 * What an advanced search asks (roadmap 12.8): any of these, all of them together. Made by
 * {@link ContentSearchService} from what a person typed, every part already checked and in the form a
 * query compares - nothing here is text that reaches SQL as syntax.
 *
 * @param text           words in the text inside the files or in their names, or null
 * @param nameKey        a fragment of the file's name, folded as names are and escaped for {@code LIKE}, or null
 * @param folderPath     a folder's materialised path ({@code /1/7/22/}): the files in it and below it, or null
 * @param metadata       the file's own document must hold each row - each row a list of documents, any one of
 *                       which will do (a value typed {@code 1500} matches the number and the string) - or empty
 * @param folderMetadata one folder above the file, readable by the reader, must hold every row - or empty
 * @param askedKeys      the keys of the file's metadata asked, for a result to show what it holds for them
 * @param extensions     the file's kind, lower case, any of them - or empty
 * @param from           uploaded at or after, or null
 * @param until          uploaded before, or null
 * @param allVersions    every version of a file, or its latest only (every format of it)
 * @param sort           the order of the results
 * @param metadataRanges       keys of the file's own document, each within its range - or empty
 * @param folderMetadataRanges keys of the folder above, the one that holds {@code folderMetadata} - or empty
 */
public record SearchCriteria(ContentQuery text, String nameKey, String folderPath, List<List<String>> metadata,
                             List<List<String>> folderMetadata, List<String> askedKeys, List<String> extensions,
                             Instant from, Instant until, boolean allVersions, Sort sort,
                             String uploaderPattern, Long minSizeBytes, Long maxSizeBytes,
                             Visibility visibility, TextSource source,
                             List<MetadataRange> metadataRanges, List<MetadataRange> folderMetadataRanges) {

    /** The order of the results. */
    public enum Sort {
        /** The best match first - with words; without them, the newest. */
        RELEVANCE,
        /** The newest revision first (by upload time, then id). */
        NEWEST,
        /** The oldest revision first (by upload time, then id). */
        OLDEST,
        /** Largest file size first. */
        LARGEST,
        /** Smallest file size first. */
        SMALLEST,
        /** File name A-Z / Alif-Ya. */
        NAME_ASC,
        /** File name Z-A / Ya-Alif. */
        NAME_DESC
    }

    /** Visibility filter on file and revision state. */
    public enum Visibility {
        ANY, PUBLIC, PRIVATE
    }

    /** Extraction source filter on indexed pages. */
    public enum TextSource {
        ANY, TEXT, OCR
    }

    public SearchCriteria {
        metadata = metadata == null ? List.of() : List.copyOf(metadata);
        folderMetadata = folderMetadata == null ? List.of() : List.copyOf(folderMetadata);
        askedKeys = askedKeys == null ? List.of() : List.copyOf(askedKeys);
        extensions = extensions == null ? List.of() : List.copyOf(extensions);
        sort = sort == null ? Sort.RELEVANCE : sort;
        visibility = visibility == null ? Visibility.ANY : visibility;
        source = source == null ? TextSource.ANY : source;
        metadataRanges = metadataRanges == null ? List.of() : List.copyOf(metadataRanges);
        folderMetadataRanges = folderMetadataRanges == null ? List.of() : List.copyOf(folderMetadataRanges);
    }

    /** Compatibility constructor for searches without uploader, size, visibility or source filters. */
    public SearchCriteria(ContentQuery text, String nameKey, String folderPath, List<List<String>> metadata,
                          List<List<String>> folderMetadata, List<String> askedKeys, List<String> extensions,
                          Instant from, Instant until, boolean allVersions, Sort sort) {
        this(text, nameKey, folderPath, metadata, folderMetadata, askedKeys, extensions, from, until, allVersions,
                sort, null, null, null, Visibility.ANY, TextSource.ANY, List.of(), List.of());
    }

    /** Words only, in every folder, the latest versions - the search of 2.15.0. */
    public static SearchCriteria ofText(ContentQuery text, boolean allVersions) {
        return new SearchCriteria(text, null, null, List.of(), List.of(), List.of(), List.of(), null, null, allVersions,
                Sort.RELEVANCE);
    }

    /** The same search for other words. */
    SearchCriteria withText(ContentQuery other) {
        return new SearchCriteria(other, nameKey, folderPath, metadata, folderMetadata, askedKeys, extensions, from, until,
                allVersions, sort, uploaderPattern, minSizeBytes, maxSizeBytes, visibility, source, metadataRanges,
                folderMetadataRanges);
    }

    public boolean hasText() {
        return text != null;
    }

    /** Whether anything narrows the files, besides the words, the versions and the reader's scope. */
    public boolean hasFileFilters() {
        return nameKey != null || folderPath != null || !metadata.isEmpty() || !folderMetadata.isEmpty()
                || !extensions.isEmpty() || from != null || until != null
                || uploaderPattern != null || minSizeBytes != null || maxSizeBytes != null
                || visibility != Visibility.ANY || source != TextSource.ANY
                || !metadataRanges.isEmpty() || !folderMetadataRanges.isEmpty();
    }

    /** Whether anything at all is asked. */
    public boolean asksAnything() {
        return hasText() || hasFileFilters();
    }

    @Override
    public String toString() {
        // Never the words, the name, the uploader or the documents - any may be personal.
        return "SearchCriteria[text=" + hasText() + ", name=" + (nameKey != null) + ", folder=" + (folderPath != null)
                + ", metadata=" + metadata.size() + ", folderMetadata=" + folderMetadata.size() + ", ranges="
                + (metadataRanges.size() + folderMetadataRanges.size()) + ", kinds="
                + extensions.size() + ", dates=" + (from != null || until != null) + ", uploader=" + (uploaderPattern != null)
                + ", size=" + (minSizeBytes != null || maxSizeBytes != null) + ", visibility=" + visibility
                + ", source=" + source + ", allVersions=" + allVersions + ", sort=" + sort + "]";
    }
}
