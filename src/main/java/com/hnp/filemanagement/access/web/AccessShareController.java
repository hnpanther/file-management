package com.hnp.filemanagement.access.web;

import com.hnp.filemanagement.access.domain.AccessShareService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * "Shared with me" (roadmap 13.25): the files and folders given to the reader, themselves or through a role or their
 * unit. Each is also where it really is, in the explorer, the tree and the network drive; this page is for finding it
 * without knowing where that is.
 */
@Controller
public class AccessShareController {

    static final int PAGE_SIZE = 50;
    static final int MAX_PAGE = 2_000;

    private final GlobalGeneralLogging globalGeneralLogging;
    private final AccessShareService accessShareService;

    public AccessShareController(GlobalGeneralLogging globalGeneralLogging, AccessShareService accessShareService) {
        this.globalGeneralLogging = globalGeneralLogging;
        this.accessShareService = accessShareService;
    }

    // SHARED_WITH_ME_PAGE
    @PreAuthorize("hasAuthority('SHARED_WITH_ME_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/files/shared-with-me")
    public String sharedWithMe(@AuthenticationPrincipal UserDetailsImpl user,
                               @RequestParam(value = "page", required = false) Integer page, Model model) {
        int number = Math.min(PageRequests.number(page), MAX_PAGE);
        globalGeneralLogging.detail("shared with me page=" + number);
        model.addAttribute("received", accessShareService.receivedBy(user.getId(), number, PAGE_SIZE));
        return "file-management/files/shared-with-me.html";
    }
}
