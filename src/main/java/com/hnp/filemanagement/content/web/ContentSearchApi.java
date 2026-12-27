package com.hnp.filemanagement.content.web;

import com.hnp.filemanagement.content.ContentSearch;
import com.hnp.filemanagement.content.ContentSearchService;
import com.hnp.filemanagement.content.Snippets;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Files by the text in them and their names, on API v1 (roadmap 11.2): the same search as the page - only files the
 * caller may read, each result with the pages it matched on and a snippet of each, the latest
 * version of a file unless {@code allVersions=true} - and, since 12.8, narrowed by a fragment of the
 * name, a folder and those below it, the file's metadata or a folder's above it, kinds and dates,
 * each optional and all of them together; without words, the newest files that hold the rest. A page at a time, {@code size} at most 200, with
 * {@code hasNext} and no count. Switched off, a 404.
 */
@RestController
@RequestMapping("/api/v1/files")
public class ContentSearchApi {

    /**
     * A result: the file, the revision that matched, the trail of folders it is in (the root left out),
     * its matching pages when words were asked, what its metadata holds for the keys asked, and
     * {@code nameMatched}: the file's name alone holds every word - {@code matchedPages} may then be 0.
     */
    public record Hit(String fileId, int fileNumber, String fileName, String fileDetailsId, int fileDetailsNumber,
                      int version, boolean latestVersion, String extension, int folderId, String folderName,
                      List<String> folderTrail, int matchedPages, List<PageHit> pages, Map<String, String> metadata,
                      Instant createdAt, long fileSize, String createdBy, boolean publicVisible, boolean nameMatched) {
    }

    /**
     * A page, slide or sheet that matched: {@code page} from 1 (0 for a document without pages),
     * {@code unit} PAGE, SLIDE, SHEET or WHOLE, a sheet's {@code label}, where its text came from
     * ({@code source}: TEXT, TEXT_REVERSED, OCR, BOTH), and a snippet with the offsets of the words found.
     */
    public record PageHit(int page, String unit, String label, String source, String snippet, List<int[]> matches) {
    }

    /**
     * A page of results; {@code limited} when the words are on more pages than a search ranks - the
     * best match is then the best of the newest of them, and another word narrows the search; {@code didYouMean}
     * other words to ask for when these found little, or null.
     */
    public record Page(List<Hit> items, int page, int size, boolean hasNext, boolean limited, String didYouMean) {
    }

    private final ContentSearchService contentSearchService;
    private final GlobalGeneralLogging globalGeneralLogging;

    public ContentSearchApi(ContentSearchService contentSearchService, GlobalGeneralLogging globalGeneralLogging) {
        this.contentSearchService = contentSearchService;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    // API_SEARCH_FILE_CONTENTS
    @PreAuthorize("hasAuthority('API_SEARCH_FILE_CONTENTS') || hasAuthority('ADMIN')")
    @GetMapping("content-search")
    public Page search(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "q", required = false) String q,
                       @RequestParam(value = "name", required = false) String name,
                       @RequestParam(value = "folderId", required = false) Integer folderId,
                       @RequestParam(value = "metadata", required = false) String metadata,
                       @RequestParam(value = "folderMetadata", required = false) String folderMetadata,
                       @RequestParam(value = "metadataRange", required = false) String metadataRange,
                       @RequestParam(value = "folderMetadataRange", required = false) String folderMetadataRange,
                       @RequestParam(value = "type", required = false) List<String> types,
                       @RequestParam(value = "from", required = false) String from,
                       @RequestParam(value = "to", required = false) String to,
                       @RequestParam(value = "period", required = false) String period,
                       @RequestParam(value = "uploader", required = false) String uploader,
                       @RequestParam(value = "minSizeKb", required = false) Long minSizeKb,
                       @RequestParam(value = "maxSizeKb", required = false) Long maxSizeKb,
                       @RequestParam(value = "visibility", required = false) String visibility,
                       @RequestParam(value = "source", required = false) String source,
                       @RequestParam(value = "allVersions", required = false) Boolean allVersions,
                       @RequestParam(value = "sort", required = false) String sort,
                       @RequestParam(value = "page", required = false) Integer page,
                       @RequestParam(value = "size", required = false) Integer size) {
        boolean every = Boolean.TRUE.equals(allVersions);
        globalGeneralLogging.detail("api content search page=" + page + (folderId == null ? "" : " folder=" + folderId)
                + (every ? " (every version)" : ""));
        ContentSearchService.Results results = contentSearchService.search(new ContentSearchService.SearchRequest(
                q, name, folderId, metadata, folderMetadata, types, from, to, every, sort,
                period, uploader, minSizeKb, maxSizeKb, visibility, source, metadataRange, folderMetadataRange), page, size, userDetails.getId());
        List<Hit> hits = new ArrayList<>(results.items().size());
        for (ContentSearchService.Result result : results.items()) {
            ContentSearch.Hit hit = result.hit();
            List<PageHit> pages = result.pages().stream().map(ContentSearchApi::pageHit).toList();
            Map<String, String> values = new LinkedHashMap<>();
            result.metadata().forEach(value -> values.put(value.key(), value.value()));
            hits.add(new Hit(hit.fileExternalId(), hit.fileId(), hit.fileName(), hit.fileDetailsExternalId(),
                    hit.fileDetailsId(), hit.version(), hit.version() == hit.lastVersion(), hit.fileExtension(),
                    hit.folderId(), hit.folderName(), result.trail(), result.matchedPages(), pages, values,
                    hit.createdAt(), hit.fileSize(), hit.createdBy(), hit.publicVisible(), hit.nameMatched()));
        }
        return new Page(hits, results.page(), results.size(), results.hasNext(), results.limited(), results.didYouMean());
    }

    private static PageHit pageHit(ContentSearchService.PageMatch match) {
        StringBuilder text = new StringBuilder();
        List<int[]> matches = new ArrayList<>();
        for (Snippets.Segment segment : match.snippet().segments()) {
            if (segment.match()) {
                matches.add(new int[]{text.length(), segment.text().length()});
            }
            text.append(segment.text());
        }
        return new PageHit(match.pageNumber(), match.unit(), match.label(), match.source(), text.toString(), matches);
    }
}
