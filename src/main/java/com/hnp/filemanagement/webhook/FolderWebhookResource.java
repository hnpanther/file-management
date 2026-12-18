package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Authenticated JSON read endpoint for stored folder-webhook responses of a file (roadmap 13.20).
 */
@RestController
@RequestMapping("/resource/folder-webhooks")
public class FolderWebhookResource {

    private final FolderWebhookService folderWebhookService;

    public FolderWebhookResource(FolderWebhookService folderWebhookService) {
        this.folderWebhookService = folderWebhookService;
    }

    // FILE_INFO_PAGE (plus service-layer folder READ check)
    @PreAuthorize("hasAuthority('FILE_INFO_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/files/{fileInfoId}")
    public List<FolderWebhookService.ResponseView> responsesForFile(@AuthenticationPrincipal UserDetailsImpl principal,
                                                                    @PathVariable("fileInfoId") int fileInfoId) {
        return folderWebhookService.listResponsesForFileAuthorized(fileInfoId, principal.getId());
    }
}
