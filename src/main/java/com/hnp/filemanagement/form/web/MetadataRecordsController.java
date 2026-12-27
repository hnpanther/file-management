package com.hnp.filemanagement.form.web;

import com.hnp.filemanagement.form.FormTarget;
import com.hnp.filemanagement.form.MetadataForm;
import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.form.MetadataRecords;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The folders and files of a class by the fields of its metadata form ({@link MetadataRecords}), and the same as Excel. */
@Controller
@RequestMapping("/files/metadata-records")
public class MetadataRecordsController {

    private static final String VIEW = "file-management/files/metadata-records.html";
    /** Rows an Excel file holds at most. */
    static final int EXCEL_ROWS = 10_000;

    /** Which form, as the page's address names it: {@code 12-FOLDER}. */
    private record Chosen(int classId, FormTarget target) {

        static Chosen of(String form) {
            try {
                String[] parts = form.split("-", 2);
                return new Chosen(Integer.parseInt(parts[0]), FormTarget.valueOf(parts[1]));
            } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                throw new ResourceNotFoundException("no such metadata form");
            }
        }
    }

    private final MetadataRecords records;
    private final MetadataFormView view;
    private final UiMessages messages;
    private final GlobalGeneralLogging globalGeneralLogging;

    public MetadataRecordsController(MetadataRecords records, MetadataFormView view, UiMessages messages,
                                     GlobalGeneralLogging globalGeneralLogging) {
        this.records = records;
        this.view = view;
        this.messages = messages;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    // METADATA_RECORDS_PAGE
    @PreAuthorize("hasAuthority('METADATA_RECORDS_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String page(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "form", required = false) String form,
                       @RequestParam(value = "metadata", required = false) String metadata,
                       @RequestParam(value = "metadataText", required = false) String metadataText,
                       @RequestParam(value = "metadataRange", required = false) String metadataRange,
                       @RequestParam(value = "defective", required = false) String defective,
                       @RequestParam(value = "page", required = false) Integer page, Model model) {
        globalGeneralLogging.detail("metadata records, form=" + form + " page=" + page);
        List<MetadataForm> forms = records.forms();
        String chosen = form == null || form.isBlank() ? forms.stream().findFirst().map(MetadataRecordsController::nameOf).orElse(null) : form;
        model.addAttribute("forms", forms);
        model.addAttribute("chosen", chosen);
        model.addAttribute("metadata", metadata);
        model.addAttribute("metadataText", metadataText);
        model.addAttribute("metadataRange", metadataRange);
        model.addAttribute("defective", "1".equals(defective));
        if (chosen == null) {
            return VIEW;
        }
        model.addAttribute("chosenForm", forms.stream().filter(each -> nameOf(each).equals(chosen)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("no such metadata form in effect")));
        model.addAttribute("query", "?form=" + chosen + part("metadata", metadata) + part("metadataText", metadataText)
                + part("metadataRange", metadataRange) + ("1".equals(defective) ? "&defective=1" : ""));
        try {
            Chosen which = Chosen.of(chosen);
            model.addAttribute("records", records.page(which.classId, which.target,
                    new MetadataRecords.Asked(metadata, metadataText, metadataRange, "1".equals(defective)),
                    PageRequests.number(page), MetadataRecords.PAGE_SIZE, userDetails.getId()));
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            model.addAttribute("message", messages.refusal(e, "form.invalid"));
        }
        return VIEW;
    }

    /** The same list as a spreadsheet, its first {@value #EXCEL_ROWS} rows. */
    // METADATA_RECORDS_PAGE (as Excel)
    @PreAuthorize("hasAuthority('METADATA_RECORDS_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("excel")
    public ResponseEntity<byte[]> excel(@AuthenticationPrincipal UserDetailsImpl userDetails, @RequestParam("form") String form,
                                        @RequestParam(value = "metadata", required = false) String metadata,
                                        @RequestParam(value = "metadataText", required = false) String metadataText,
                                        @RequestParam(value = "metadataRange", required = false) String metadataRange,
                                        @RequestParam(value = "defective", required = false) String defective) {
        Chosen which = Chosen.of(form);
        MetadataRecords.Page found = records.page(which.classId, which.target,
                new MetadataRecords.Asked(metadata, metadataText, metadataRange, "1".equals(defective)), 0, EXCEL_ROWS,
                userDetails.getId());
        globalGeneralLogging.detail("metadata records as Excel, form=" + form + " rows=" + found.items().size());
        List<String> headers = new ArrayList<>(List.of(messages.get("metadataRecords.name"), messages.get("metadataRecords.trail")));
        found.form().fields().forEach(field -> headers.add(field.title()));
        headers.add(messages.get("metadataRecords.defects"));
        List<List<String>> rows = new ArrayList<>();
        for (MetadataRecords.Record record : found.items()) {
            List<String> row = new ArrayList<>(List.of(record.name(), String.join(" / ", record.trail())));
            for (Field field : found.form().fields()) {
                row.add(view.shown(field, record.document()));
            }
            row.add(String.join(" - ", view.sentences(record.defects())));
            rows.add(row);
        }
        return ExcelWorkbookBuilder.toResponse(
                ExcelWorkbookBuilder.singleSheet(messages.get("metadataRecords.heading"), headers, rows),
                "metadata-" + found.form().className() + "-" + form.substring(form.indexOf('-') + 1).toLowerCase() + ".xlsx");
    }

    /** {@code 12-FOLDER}. */
    static String nameOf(MetadataForm form) {
        return form.classId() + "-" + form.target();
    }

    private static String part(String name, String value) {
        return value == null || value.isBlank() ? "" : "&" + name + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
