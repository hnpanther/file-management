package com.hnp.filemanagement.retention.web;

import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.retention.RetentionRules;
import com.hnp.filemanagement.retention.RetentionRules.Draft;
import com.hnp.filemanagement.retention.RetentionRules.Rule;
import com.hnp.filemanagement.retention.RetentionRules.Unit;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The retention rules' page (roadmap 13.5): the list, and the form that makes or changes one. */
@Controller
@RequestMapping("/settings/retention")
public class RetentionRuleController {

    private static final String VIEW = "settings/retention.html";
    private static final String PAGE = "redirect:/settings/retention";

    private final RetentionRules rules;
    private final FolderClassService folderClassService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public RetentionRuleController(RetentionRules rules, FolderClassService folderClassService,
                                   GlobalGeneralLogging globalGeneralLogging, UiMessages messages) {
        this.rules = rules;
        this.folderClassService = folderClassService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    /** What the form shows: a rule being made ({@code id} null) or changed. */
    public record Form(Integer id, Draft draft, String folderTitle) {
    }

    //RETENTION_PAGE
    @PreAuthorize("hasAuthority('RETENTION_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(Model model) {
        globalGeneralLogging.detail("retention rules page");
        return page(model, new Form(null, new Draft("", null, null, 5, Unit.YEARS, ""), null));
    }

    //RETENTION_PAGE
    @PreAuthorize("hasAuthority('RETENTION_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{id:\\d+}")
    public String edit(@PathVariable("id") int id, Model model, RedirectAttributes redirect) {
        globalGeneralLogging.detail("retention rule page, id=" + id);
        try {
            Rule rule = rules.one(id);
            boolean years = rule.years() != null;
            return page(model, new Form(id, new Draft(rule.title(), rule.folderId(), rule.classId(),
                    years ? rule.years() : rule.keepMonths(), years ? Unit.YEARS : Unit.MONTHS, rule.note()), rule.folderTitle()));
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("retention.rule.notFound"));
            return PAGE;
        }
    }

    //MANAGE_RETENTION_RULES
    @PreAuthorize("hasAuthority('MANAGE_RETENTION_RULES') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@AuthenticationPrincipal UserDetailsImpl userDetails, Posted posted, Model model, RedirectAttributes redirect) {
        globalGeneralLogging.detail("create retention rule");
        return save(null, posted, userDetails.getId(), model, redirect);
    }

    //MANAGE_RETENTION_RULES
    @PreAuthorize("hasAuthority('MANAGE_RETENTION_RULES') || hasAuthority('ADMIN')")
    @PostMapping("/{id:\\d+}")
    public String update(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id, Posted posted, Model model,
                         RedirectAttributes redirect) {
        globalGeneralLogging.detail("update retention rule id=" + id);
        return save(id, posted, userDetails.getId(), model, redirect);
    }

    /** The form's fields; not a number is no number, and no rule. */
    public record Posted(String title, String folderId, String classId, String amount, Unit unit, String note) {

        Draft draft() {
            return new Draft(title, number(folderId), number(classId), number(amount), unit, note);
        }

        private static Integer number(String typed) {
            try {
                return typed == null || typed.isBlank() ? null : Integer.valueOf(typed.strip());
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private String save(Integer id, Posted posted, int principalId, Model model, RedirectAttributes redirect) {
        Draft draft = posted.draft();
        try {
            if (id == null) {
                rules.create(draft, principalId);
            } else {
                rules.update(id, draft, principalId);
            }
            redirect.addFlashAttribute("saved", messages.get("retention.rule.saved"));
            return PAGE;
        } catch (InvalidDataException | ResourceNotFoundException | AccessDeniedException e) {
            globalGeneralLogging.detail(e.getClass().getSimpleName() + ":" + e.getMessage());
            model.addAttribute("refused", messages.refusal(e, "retention.invalid.target"));
            // The folder is chosen again: its title is not posted, and what refused may be the folder itself.
            return page(model, new Form(id, new Draft(draft.title(), null, draft.classId(), draft.amount(), draft.unit(),
                    draft.note()), null));
        }
    }

    //MANAGE_RETENTION_RULES
    @PreAuthorize("hasAuthority('MANAGE_RETENTION_RULES') || hasAuthority('ADMIN')")
    @PostMapping("/{id:\\d+}/delete")
    public String delete(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id, RedirectAttributes redirect) {
        globalGeneralLogging.detail("delete retention rule id=" + id);
        try {
            rules.delete(id, userDetails.getId());
            redirect.addFlashAttribute("saved", messages.get("retention.rule.deleted"));
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("retention.rule.notFound"));
        }
        return PAGE;
    }

    private String page(Model model, Form form) {
        model.addAttribute("form", form);
        model.addAttribute("rules", rules.all());
        model.addAttribute("classes", folderClassService.all());
        return VIEW;
    }
}
