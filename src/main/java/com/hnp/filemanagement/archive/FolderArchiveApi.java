package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A folder and everything below it as one ZIP, on API v1 - by the folder's id, or by its path as S3 names it. The guide
 * is {@code docs/api-v1.md}. Not under {@code /s3}, whose clients know no such operation.
 */
@RestController
@RequestMapping("/api/v1/folders")
public class FolderArchiveApi {

    private final FolderArchiveService service;
    private final FolderArchiveResponder responder;
    private final GlobalGeneralLogging globalGeneralLogging;

    public FolderArchiveApi(FolderArchiveService service, FolderArchiveResponder responder,
                            GlobalGeneralLogging globalGeneralLogging) {
        this.service = service;
        this.responder = responder;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    // API_DOWNLOAD_FILE (every file of a folder the caller may read)
    @PreAuthorize("hasAuthority('API_DOWNLOAD_FILE') || hasAuthority('ADMIN')")
    @GetMapping("{folderId}/archive")
    public void byId(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("folderId") int folderId,
                     HttpMethod method, HttpServletResponse response) {
        globalGeneralLogging.detail("export folder id=" + folderId + " as a ZIP");
        responder.send(() -> service.of(folderId, userDetails.getId()), userDetails.getId(), method, response);
    }

    /** @param path {@code bucket/folder/folder/}, as an S3 client names it */
    // API_DOWNLOAD_FILE (the same, by the folder's path)
    @PreAuthorize("hasAuthority('API_DOWNLOAD_FILE') || hasAuthority('ADMIN')")
    @GetMapping("archive")
    public void byPath(@AuthenticationPrincipal UserDetailsImpl userDetails, @RequestParam(value = "path", required = false) String path,
                       HttpMethod method, HttpServletResponse response) {
        globalGeneralLogging.detail("export the folder at '" + (path == null ? "" : path.replaceAll("\\p{Cntrl}", "_")) + "' as a ZIP");
        responder.send(() -> service.of(path, userDetails.getId()), userDetails.getId(), method, response);
    }
}
