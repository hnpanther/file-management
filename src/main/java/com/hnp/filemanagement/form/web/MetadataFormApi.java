package com.hnp.filemanagement.form.web;

import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderMetadataService;
import com.hnp.filemanagement.form.FormTarget;
import com.hnp.filemanagement.form.MetadataForm;
import com.hnp.filemanagement.form.MetadataForms;
import com.hnp.filemanagement.form.MetadataRecords;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;

/**
 * The metadata forms for a program: which there are, which a folder's documents follow - before it uploads - and which
 * documents do not fit theirs. And, for the upload page, the form of the folder chosen.
 */
@RestController
public class MetadataFormApi {

    /** The forms a folder's documents follow: its files' ({@code files}) and its own ({@code folder}); null for none. */
    public record InFolder(int folderId, MetadataFormView.Form files, MetadataFormView.Form folder) {
    }

    /** A document that does not fit: {@code problems} field by field, never a value. A folder's {@code id} is its id. */
    public record Defective(String id, String name, List<String> folderTrail, Integer version, List<Problem> problems) {
    }

    public record Problem(String key, String title, String problem, String message) {
    }

    public record DefectivePage(List<Defective> items, int page, int size, boolean hasNext) {
    }

    private final MetadataForms metadataForms;
    private final MetadataRecords records;
    private final FolderMetadataService folderMetadataService;
    private final GlobalGeneralLogging globalGeneralLogging;

    public MetadataFormApi(MetadataForms metadataForms, MetadataRecords records, FolderMetadataService folderMetadataService,
                           GlobalGeneralLogging globalGeneralLogging) {
        this.metadataForms = metadataForms;
        this.records = records;
        this.folderMetadataService = folderMetadataService;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    /** Every form in effect. */
    // API_GET_METADATA (the forms)
    @PreAuthorize("hasAuthority('API_GET_METADATA') || hasAuthority('ADMIN')")
    @GetMapping("/api/v1/metadata-forms")
    public List<MetadataFormView.Form> forms() {
        globalGeneralLogging.detail("metadata forms");
        return records.forms().stream().map(MetadataFormView.Form::of).toList();
    }

    /** The forms in effect in a folder. {@code READ} on it. */
    // API_GET_METADATA (a folder's forms)
    @PreAuthorize("hasAuthority('API_GET_METADATA') || hasAuthority('ADMIN')")
    @GetMapping("/api/v1/folders/{folderId}/metadata-form")
    public InFolder inFolder(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("folderId") int folderId) {
        return of(folderId, userDetails.getId());
    }

    /** The same for the upload page, which asks as a folder is chosen. */
    //REST_GET_FOLDER_CONTENT (a folder's metadata form)
    @PreAuthorize(FolderAccessService.BROWSE)
    @GetMapping("/resource/folders/{folderId}/metadata-form")
    public InFolder forUpload(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("folderId") int folderId) {
        return of(folderId, userDetails.getId());
    }

    private InFolder of(int folderId, int principalId) {
        globalGeneralLogging.detail("metadata form in folder id=" + folderId);
        // Refused here for a folder the caller may not read, as its metadata would be.
        folderMetadataService.of(folderId, principalId);
        return new InFolder(folderId, metadataForms.ofFilesIn(folderId).map(MetadataFormView.Form::of).orElse(null),
                metadataForms.ofFolder(folderId).map(MetadataFormView.Form::of).orElse(null));
    }

    /**
     * The documents that do not fit a class's form, newest first; only of what the caller may read.
     *
     * @param of {@code file} or {@code folder}
     */
    // API_SEARCH_METADATA (what does not fit its form)
    @PreAuthorize("hasAuthority('API_SEARCH_METADATA') || hasAuthority('ADMIN')")
    @GetMapping("/api/v1/metadata-forms/{folderClass}/{of}/defects")
    public DefectivePage defects(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("folderClass") String folderClass,
                                 @PathVariable("of") String of, @RequestParam(value = "page", required = false) Integer page,
                                 @RequestParam(value = "size", required = false) Integer size) {
        FormTarget target;
        try {
            target = FormTarget.valueOf(of.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new InvalidDataException("the form is one of 'file' or 'folder'");
        }
        globalGeneralLogging.detail("documents that do not fit the metadata form of class " + folderClass + " for " + target);
        MetadataForm form = records.forms().stream()
                .filter(each -> each.target() == target && each.className().equalsIgnoreCase(folderClass)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("folder class '" + folderClass + "' has no such metadata form in effect"));
        int rows = PageRequests.size(size, MetadataRecords.PAGE_SIZE);
        MetadataRecords.Page found = records.page(form.classId(), target, MetadataRecords.Asked.DEFECTIVE, PageRequests.number(page),
                rows, userDetails.getId());
        return new DefectivePage(found.items().stream().map(record -> new Defective(
                record.externalId() == null ? String.valueOf(record.id()) : record.externalId(), record.name(), record.trail(),
                record.version(), record.defects().stream().map(defect -> new Problem(defect.key(), defect.title(),
                defect.problem().name(), defect.english())).toList())).toList(), found.page(), rows, found.hasNext());
    }
}
