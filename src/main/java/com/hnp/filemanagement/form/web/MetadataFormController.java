package com.hnp.filemanagement.form.web;

import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.form.FieldType;
import com.hnp.filemanagement.form.FormMode;
import com.hnp.filemanagement.form.FormTarget;
import com.hnp.filemanagement.form.MetadataForm;
import com.hnp.filemanagement.form.MetadataFormSettings;
import com.hnp.filemanagement.form.MetadataFormSettings.Row;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** A folder class's two metadata forms, seen and defined with the class's own permissions. */
@Controller
@RequestMapping("/settings/folder-classes/{id}/forms")
public class MetadataFormController {

    private static final String VIEW = "settings/metadata-forms.html";
    private static final Row EMPTY = new Row("", "", "TEXT", false, "", "", "", "");

    /** A form as the page shows it: what is stored, or what was posted and refused. */
    public record Shown(FormTarget target, boolean exists, String mode, List<Row> rows, List<FormMode> modes) {
    }

    private final MetadataFormSettings settings;
    private final MetadataFormView view;
    private final FolderClassService folderClassService;
    private final UiMessages messages;
    private final GlobalGeneralLogging globalGeneralLogging;

    public MetadataFormController(MetadataFormSettings settings, MetadataFormView view, FolderClassService folderClassService,
                                  UiMessages messages, GlobalGeneralLogging globalGeneralLogging) {
        this.settings = settings;
        this.view = view;
        this.folderClassService = folderClassService;
        this.messages = messages;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    //FOLDER_CLASSES_PAGE (a class's metadata forms)
    @PreAuthorize("hasAuthority('FOLDER_CLASSES_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String forms(@PathVariable("id") int id, Model model) {
        globalGeneralLogging.detail("metadata forms of folder class id=" + id);
        return page(id, null, model);
    }

    //SAVE_FOLDER_CLASS (a class's metadata form)
    @PreAuthorize("hasAuthority('SAVE_FOLDER_CLASS') || hasAuthority('ADMIN')")
    @PostMapping("/{target}")
    public String save(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id,
                       @PathVariable("target") FormTarget target, @RequestParam(value = "mode", required = false) FormMode mode,
                       HttpServletRequest request, Model model, RedirectAttributes redirect) {
        List<Row> rows = rowsOf(request);
        globalGeneralLogging.detail("save metadata form of folder class id=" + id + " for " + target + ", " + rows.size() + " rows");
        try {
            settings.save(id, target, mode, rows, userDetails.getId());
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            model.addAttribute("refused", messages.refusal(e, "form.invalid"));
            return page(id, new Shown(target, settings.one(id, target).isPresent(), mode == null ? "" : mode.name(), rows, modesOf(target)), model);
        }
        redirect.addFlashAttribute("saved", messages.get(target == FormTarget.FILE ? "metadataForm.saved.FILE" : "metadataForm.saved.FOLDER"));
        return "redirect:/settings/folder-classes/" + id + "/forms";
    }

    //SAVE_FOLDER_CLASS (a class's metadata form, taken away)
    @PreAuthorize("hasAuthority('SAVE_FOLDER_CLASS') || hasAuthority('ADMIN')")
    @PostMapping("/{target}/delete")
    public String delete(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("id") int id,
                         @PathVariable("target") FormTarget target, RedirectAttributes redirect) {
        globalGeneralLogging.detail("delete metadata form of folder class id=" + id + " for " + target);
        settings.delete(id, target, userDetails.getId());
        redirect.addFlashAttribute("saved", messages.get("metadataForm.deleted"));
        return "redirect:/settings/folder-classes/" + id + "/forms";
    }

    private String page(int id, Shown refused, Model model) {
        Map<FormTarget, Shown> forms = new EnumMap<>(FormTarget.class);
        for (FormTarget target : FormTarget.values()) {
            forms.put(target, refused != null && refused.target() == target ? refused
                    : settings.one(id, target).map(this::shown)
                    .orElseGet(() -> new Shown(target, false, FormMode.WARN.name(), List.of(EMPTY), modesOf(target))));
        }
        model.addAttribute("folderClass", folderClassService.one(id));
        model.addAttribute("forms", List.of(forms.get(FormTarget.FOLDER), forms.get(FormTarget.FILE)));
        model.addAttribute("types", FieldType.values());
        model.addAttribute("empty", EMPTY);
        return VIEW;
    }

    private Shown shown(MetadataForm form) {
        List<Row> rows = new ArrayList<>(form.fields().stream().map(field -> new Row(field.key(), field.title(), field.type().name(),
                field.required(), field.pattern(), view.bound(field.type(), field.min()), view.bound(field.type(), field.max()),
                String.join("\n", field.options()))).toList());
        if (rows.isEmpty()) {
            rows.add(EMPTY);
        }
        return new Shown(form.target(), true, form.mode().name(), rows, modesOf(form.target()));
    }

    private static List<FormMode> modesOf(FormTarget target) {
        return target == FormTarget.FILE ? List.of(FormMode.REQUIRE, FormMode.WARN, FormMode.OFF, FormMode.NONE)
                : List.of(FormMode.REQUIRE, FormMode.WARN, FormMode.OFF);
    }

    /** The posted rows, read off the request: bound to a list, one row whose option holds a comma would be two. */
    private static List<Row> rowsOf(HttpServletRequest request) {
        String[] keys = request.getParameterValues("fieldKey");
        List<Row> rows = new ArrayList<>();
        for (int i = 0; keys != null && i < Math.min(keys.length, 200); i++) {
            rows.add(new Row(keys[i], at(request, "fieldTitle", i), at(request, "fieldType", i),
                    "true".equals(at(request, "fieldRequired", i)), at(request, "fieldPattern", i), at(request, "fieldMin", i),
                    at(request, "fieldMax", i), at(request, "fieldOptions", i)));
        }
        return rows;
    }

    private static String at(HttpServletRequest request, String name, int i) {
        String[] values = request.getParameterValues(name);
        return values == null || i >= values.length ? "" : values[i];
    }
}
