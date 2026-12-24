package com.hnp.filemanagement.retention.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.retention.DisposalList;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/** The disposal list's page (roadmap 13.5): the files whose time is up, and sending the chosen ones to the recycle bin. */
@Controller
@RequestMapping("/settings/retention/disposal")
public class DisposalController {

    private static final int PAGE_SIZE = 50;

    private final DisposalList disposalList;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public DisposalController(DisposalList disposalList, GlobalGeneralLogging globalGeneralLogging, UiMessages messages) {
        this.disposalList = disposalList;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    //RETENTION_PAGE
    @PreAuthorize("hasAuthority('RETENTION_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "page", required = false) Integer page, Model model) {
        int number = PageRequests.number(page);
        globalGeneralLogging.detail("disposal list, page=" + number);
        DisposalList.Page found = disposalList.page(userDetails.getId(), number, PAGE_SIZE);
        model.addAttribute("due", found.items());
        model.addAttribute("more", found.more());
        model.addAttribute("page", number);
        return "settings/disposal.html";
    }

    //DISPOSE_FILES
    @PreAuthorize("hasAuthority('DISPOSE_FILES') || hasAuthority('ADMIN')")
    @PostMapping
    public String dispose(@AuthenticationPrincipal UserDetailsImpl userDetails,
                          @RequestParam(value = "fileId", required = false) List<Integer> fileIds, RedirectAttributes redirect) {
        List<Integer> chosen = fileIds == null ? List.of() : fileIds;
        globalGeneralLogging.detail("dispose of " + chosen.size() + " file(s)");
        if (chosen.isEmpty()) {
            redirect.addFlashAttribute("refused", messages.get("retention.disposal.noneChosen"));
            return "redirect:/settings/retention/disposal";
        }
        DisposalList.Disposed disposed = disposalList.dispose(chosen, userDetails.getId());
        redirect.addFlashAttribute("saved", messages.get("retention.disposal.done", disposed.files()));
        if (disposed.refused() > 0) {
            redirect.addFlashAttribute("refused", messages.get("retention.disposal.refused", disposed.refused()));
        }
        return "redirect:/settings/retention/disposal";
    }
}
