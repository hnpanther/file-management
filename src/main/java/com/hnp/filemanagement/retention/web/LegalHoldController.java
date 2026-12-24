package com.hnp.filemanagement.retention.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.retention.LegalHolds;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The legal holds' pages (roadmap 13.5): the list, one hold with what it names, and the button on a file's page. */
@Controller
public class LegalHoldController {

    private static final String LIST = "redirect:/settings/retention/holds";

    private final LegalHolds holds;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public LegalHoldController(LegalHolds holds, GlobalGeneralLogging globalGeneralLogging, UiMessages messages) {
        this.holds = holds;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    //RETENTION_PAGE
    @PreAuthorize("hasAuthority('RETENTION_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/settings/retention/holds")
    public String list(Model model) {
        globalGeneralLogging.detail("legal holds page");
        model.addAttribute("holds", holds.all());
        return "settings/legal-holds.html";
    }

    //RETENTION_PAGE
    @PreAuthorize("hasAuthority('RETENTION_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/settings/retention/holds/{id}")
    public String one(@PathVariable("id") int id, Model model, RedirectAttributes redirect) {
        globalGeneralLogging.detail("legal hold page, id=" + id);
        try {
            model.addAttribute("hold", holds.one(id));
            model.addAttribute("items", holds.items(id));
            return "settings/legal-hold.html";
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("retention.hold.notFound"));
            return LIST;
        }
    }

    //MANAGE_LEGAL_HOLDS
    @PreAuthorize("hasAuthority('MANAGE_LEGAL_HOLDS') || hasAuthority('ADMIN')")
    @PostMapping("/settings/retention/holds")
    public String place(@AuthenticationPrincipal UserDetailsImpl userDetails,
                        @RequestParam(value = "title", required = false) String title,
                        @RequestParam(value = "reason", required = false) String reason, RedirectAttributes redirect) {
        globalGeneralLogging.detail("place a legal hold");
        try {
            int id = holds.place(title, reason, userDetails.getId());
            redirect.addFlashAttribute("saved", messages.get("retention.hold.placed"));
            return LIST + "/" + id;
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            redirect.addFlashAttribute("refused", messages.refusal(e, "retention.invalid.target"));
            redirect.addFlashAttribute("typedTitle", title);
            redirect.addFlashAttribute("typedReason", reason);
            return LIST;
        }
    }

    //MANAGE_LEGAL_HOLDS
    @PreAuthorize("hasAuthority('MANAGE_LEGAL_HOLDS') || hasAuthority('ADMIN')")
    @PostMapping("/settings/retention/holds/{id}/folders")
    public String addFolder(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id,
                            @RequestParam(value = "folderId", required = false) Integer folderId, RedirectAttributes redirect) {
        globalGeneralLogging.detail("add folder id=" + folderId + " to legal hold id=" + id);
        if (folderId == null) {
            redirect.addFlashAttribute("refused", messages.get("retention.invalid.noFolder"));
            return LIST + "/" + id;
        }
        return change(id, "retention.hold.added", redirect, () -> holds.holdFolder(id, folderId, userDetails.getId()));
    }

    //MANAGE_LEGAL_HOLDS
    @PreAuthorize("hasAuthority('MANAGE_LEGAL_HOLDS') || hasAuthority('ADMIN')")
    @PostMapping("/settings/retention/holds/{id}/items/{itemId}/remove")
    public String remove(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id,
                         @PathVariable("itemId") int itemId, RedirectAttributes redirect) {
        globalGeneralLogging.detail("remove item id=" + itemId + " from legal hold id=" + id);
        return change(id, "retention.hold.removed", redirect, () -> holds.removeItem(id, itemId, userDetails.getId()));
    }

    //MANAGE_LEGAL_HOLDS
    @PreAuthorize("hasAuthority('MANAGE_LEGAL_HOLDS') || hasAuthority('ADMIN')")
    @PostMapping("/settings/retention/holds/{id}/release")
    public String release(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id,
                          @RequestParam(value = "note", required = false) String note, RedirectAttributes redirect) {
        globalGeneralLogging.detail("release legal hold id=" + id);
        return change(id, "retention.hold.released", redirect, () -> holds.release(id, note, userDetails.getId()));
    }

    private String change(int id, String done, RedirectAttributes redirect, Runnable change) {
        try {
            change.run();
            redirect.addFlashAttribute("saved", messages.get(done));
        } catch (InvalidDataException | ResourceNotFoundException | AccessDeniedException e) {
            globalGeneralLogging.detail(e.getClass().getSimpleName() + ":" + e.getMessage());
            redirect.addFlashAttribute("refused", messages.refusal(e, "retention.invalid.target"));
        }
        return LIST + "/" + id;
    }

    //MANAGE_LEGAL_HOLDS
    @PreAuthorize("hasAuthority('MANAGE_LEGAL_HOLDS') || hasAuthority('ADMIN')")
    @PostMapping("/files/file-info/{fileId}/hold")
    public String holdFile(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("fileId") int fileId,
                           @RequestParam("holdId") int holdId, RedirectAttributes redirect) {
        globalGeneralLogging.detail("add file id=" + fileId + " to legal hold id=" + holdId);
        // A file that is not there, or is not theirs to read, is answered by its own page.
        try {
            holds.holdFile(holdId, fileId, userDetails.getId());
            redirect.addFlashAttribute("retentionSaved", messages.get("retention.hold.added"));
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            redirect.addFlashAttribute("retentionRefused", messages.refusal(e, "retention.invalid.target"));
        }
        return "redirect:/files/file-info/" + fileId;
    }
}
