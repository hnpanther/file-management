package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** The explorer's "download the folder (ZIP)". */
@Controller
public class FolderArchiveController {

    private final FolderArchiveService service;
    private final FolderArchiveResponder responder;
    private final GlobalGeneralLogging globalGeneralLogging;

    public FolderArchiveController(FolderArchiveService service, FolderArchiveResponder responder,
                                   GlobalGeneralLogging globalGeneralLogging) {
        this.service = service;
        this.responder = responder;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    //DOWNLOAD_FILE
    @PreAuthorize("hasAuthority('DOWNLOAD_FILE') || hasAuthority('ADMIN')")
    @GetMapping("/files/folders/{folderId}/archive")
    public void archive(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("folderId") int folderId,
                        HttpMethod method, HttpServletResponse response) {
        globalGeneralLogging.detail("export folder id=" + folderId + " as a ZIP");
        responder.send(() -> service.of(folderId, userDetails.getId()), userDetails.getId(), method, response);
    }
}
