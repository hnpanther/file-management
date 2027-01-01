package com.hnp.filemanagement.wordtemplate.domain;

import org.apache.poi.xwpf.usermodel.IBody;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pre-publish validator for Word ({@code .docx}) templates (roadmap 8.27 step 6).
 *
 * <p>Checks the uploaded {@code .docx} against the version's field schema and built-in system
 * placeholders before allowing publication:
 * <ul>
 *   <li>Hard errors (block publish): unknown placeholders, unclosed/mismatched/non-table loops,
 *       or a failed dry-run trial fill.</li>
 *   <li>Warnings (non-blocking): schema fields that are not referenced anywhere in the {@code .docx}.</li>
 * </ul>
 */
@Component
public class DocxTemplateValidator {

    /** System placeholders always injected automatically during generation. */
    public static final Set<String> BUILTIN_PLACEHOLDERS = Set.of(
            "submission_code",
            "submission_title",
            "submitted_by",
            "submitted_date_jalali",
            "template_key",
            "template_title",
            "document_type",
            "today",
            "date",
            "code",
            "title",
            "approval_signatures"
    );

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_OPEN = Pattern.compile("\\{\\{\\s*#([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_CLOSE = Pattern.compile("\\{\\{\\s*/([a-zA-Z0-9_.-]+)\\s*}}");

    public record ValidationReport(
            boolean valid,
            List<String> unknownPlaceholders,
            List<String> loopErrors,
            String dryRunError,
            List<String> unusedSchemaFields
    ) {
        public boolean hasErrors() {
            return !unknownPlaceholders.isEmpty()
                    || !loopErrors.isEmpty()
                    || (dryRunError != null && !dryRunError.isBlank());
        }
    }

    private final DocxTemplateEngine engine;

    public DocxTemplateValidator(DocxTemplateEngine engine) {
        this.engine = engine;
    }

    public ValidationReport validate(byte[] docxBytes, List<WordTemplateService.FieldDefinition> schemaFields) {
        List<WordTemplateService.FieldDefinition> safeFields = schemaFields == null ? List.of() : schemaFields;
        Set<String> scalarKeys = new LinkedHashSet<>();
        Map<String, Set<String>> groupColumns = new LinkedHashMap<>();
        for (WordTemplateService.FieldDefinition f : safeFields) {
            if ("repeating_group".equals(f.type())) {
                Set<String> cols = new LinkedHashSet<>();
                if (f.columns() != null) {
                    f.columns().forEach(c -> cols.add(c.key()));
                }
                groupColumns.put(f.key(), cols);
            } else {
                scalarKeys.add(f.key());
            }
        }

        Set<String> unknownPlaceholders = new LinkedHashSet<>();
        Set<String> loopErrors = new LinkedHashSet<>();
        Set<String> usedScalars = new LinkedHashSet<>();
        Set<String> usedGroups = new LinkedHashSet<>();

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docxBytes))) {
            List<IBody> bodies = new ArrayList<>();
            bodies.add(doc);
            bodies.addAll(doc.getHeaderList());
            bodies.addAll(doc.getFooterList());
            for (IBody body : bodies) {
                scanBody(body, scalarKeys, groupColumns, unknownPlaceholders, loopErrors, usedScalars, usedGroups);
            }
        } catch (Exception e) {
            return new ValidationReport(false, List.of(), List.of(),
                    "failed to open .docx archive: " + e.getMessage(), List.of());
        }

        // Unused schema fields are surfaced as non-blocking warnings.
        List<String> unused = new ArrayList<>();
        for (String key : scalarKeys) {
            if (!usedScalars.contains(key)) {
                unused.add(key);
            }
        }
        for (String group : groupColumns.keySet()) {
            if (!usedGroups.contains(group)) {
                unused.add("#" + group);
            }
        }

        String dryRunError = null;
        if (unknownPlaceholders.isEmpty() && loopErrors.isEmpty()) {
            dryRunError = tryDryRunFill(docxBytes, safeFields);
        }

        boolean valid = unknownPlaceholders.isEmpty() && loopErrors.isEmpty() && dryRunError == null;
        return new ValidationReport(
                valid,
                List.copyOf(unknownPlaceholders),
                List.copyOf(loopErrors),
                dryRunError,
                List.copyOf(unused));
    }

    private void scanBody(IBody body,
                          Set<String> scalarKeys,
                          Map<String, Set<String>> groupColumns,
                          Set<String> unknownPlaceholders,
                          Set<String> loopErrors,
                          Set<String> usedScalars,
                          Set<String> usedGroups) {
        for (XWPFParagraph p : body.getParagraphs()) {
            String text = paragraphText(p);
            Matcher open = LOOP_OPEN.matcher(text);
            while (open.find()) {
                loopErrors.add("{{#" + open.group(1) + "}}");
            }
            Matcher close = LOOP_CLOSE.matcher(text);
            while (close.find()) {
                loopErrors.add("{{/" + close.group(1) + "}}");
            }
            checkScalarPlaceholders(text, scalarKeys, Set.of(), unknownPlaceholders, usedScalars);
        }
        for (XWPFTable table : body.getTables()) {
            scanTable(table, scalarKeys, groupColumns, unknownPlaceholders, loopErrors, usedScalars, usedGroups);
        }
    }

    private void scanTable(XWPFTable table,
                           Set<String> scalarKeys,
                           Map<String, Set<String>> groupColumns,
                           Set<String> unknownPlaceholders,
                           Set<String> loopErrors,
                           Set<String> usedScalars,
                           Set<String> usedGroups) {
        for (XWPFTableRow row : table.getRows()) {
            String rowText = collectRowText(row);
            List<String> opens = findAll(LOOP_OPEN, rowText);
            List<String> closes = findAll(LOOP_CLOSE, rowText);

            if (!opens.isEmpty() || !closes.isEmpty()) {
                if (opens.size() != 1 || closes.size() != 1 || !opens.getFirst().equals(closes.getFirst())) {
                    for (String g : opens) {
                        if (!closes.contains(g)) {
                            loopErrors.add("{{#" + g + "}}");
                        }
                    }
                    for (String g : closes) {
                        if (!opens.contains(g)) {
                            loopErrors.add("{{/" + g + "}}");
                        }
                    }
                    if (opens.size() > 1 || closes.size() > 1) {
                        loopErrors.add("{{#" + (opens.isEmpty() ? closes.getFirst() : opens.getFirst()) + "}}");
                    }
                    continue;
                }
                String groupKey = opens.getFirst();
                usedGroups.add(groupKey);
                Set<String> allowedCols = groupColumns.get(groupKey);
                if (allowedCols == null) {
                    unknownPlaceholders.add("#" + groupKey);
                    allowedCols = Set.of();
                }
                String stripped = LOOP_CLOSE.matcher(LOOP_OPEN.matcher(rowText).replaceAll("")).replaceAll("");
                checkScalarPlaceholders(stripped, scalarKeys, allowedCols, unknownPlaceholders, usedScalars);
                continue;
            }
            for (XWPFTableCell cell : row.getTableCells()) {
                scanBody(cell, scalarKeys, groupColumns, unknownPlaceholders, loopErrors, usedScalars, usedGroups);
            }
        }
    }

    private void checkScalarPlaceholders(String text,
                                         Set<String> scalarKeys,
                                         Set<String> groupCols,
                                         Set<String> unknownPlaceholders,
                                         Set<String> usedScalars) {
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            String key = m.group(1);
            if (scalarKeys.contains(key)) {
                usedScalars.add(key);
            } else if (!groupCols.contains(key) && !BUILTIN_PLACEHOLDERS.contains(key)) {
                unknownPlaceholders.add(key);
            }
        }
    }

    private String tryDryRunFill(byte[] docxBytes, List<WordTemplateService.FieldDefinition> fields) {
        Map<String, String> sampleScalars = new LinkedHashMap<>();
        for (String builtin : BUILTIN_PLACEHOLDERS) {
            sampleScalars.put(builtin, "SAMPLE");
        }
        Map<String, List<Map<String, String>>> sampleGroups = new LinkedHashMap<>();
        for (WordTemplateService.FieldDefinition f : fields) {
            if ("repeating_group".equals(f.type())) {
                List<Map<String, String>> rows = new ArrayList<>();
                for (int r = 1; r <= 2; r++) {
                    Map<String, String> row = new LinkedHashMap<>();
                    if (f.columns() != null) {
                        for (WordTemplateService.FieldDefinition col : f.columns()) {
                            row.put(col.key(), sampleValueFor(col, r));
                        }
                    }
                    rows.add(row);
                }
                sampleGroups.put(f.key(), rows);
            } else {
                sampleScalars.put(f.key(), sampleValueFor(f, 1));
            }
        }
        try {
            byte[] filled = engine.fill(docxBytes, sampleScalars, sampleGroups);
            if (filled == null || filled.length < 4) {
                return "empty generated output";
            }
            try (XWPFDocument reopened = new XWPFDocument(new ByteArrayInputStream(filled))) {
                reopened.getParagraphs();
            }
            return null;
        } catch (Exception e) {
            return e.getMessage() != null ? e.getMessage() : "dry-run fill failed";
        }
    }

    private static String sampleValueFor(WordTemplateService.FieldDefinition f, int index) {
        return switch (f.type()) {
            case "number" -> String.valueOf(index * 10);
            case "checkbox" -> "بله";
            case "jalali_date" -> "1405/01/01";
            case "select" -> (f.options() != null && !f.options().isEmpty()) ? f.options().getFirst() : "نمونه";
            default -> "نمونه-" + index;
        };
    }

    private static List<String> findAll(Pattern pattern, String text) {
        List<String> matches = new ArrayList<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            matches.add(m.group(1));
        }
        return matches;
    }

    private static String paragraphText(XWPFParagraph p) {
        List<XWPFRun> runs = p.getRuns();
        if (runs == null || runs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (XWPFRun run : runs) {
            String t = run.text();
            if (t != null) {
                sb.append(t);
            }
        }
        return sb.toString();
    }

    private static String collectRowText(XWPFTableRow row) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableCell cell : row.getTableCells()) {
            for (XWPFParagraph p : cell.getParagraphs()) {
                sb.append(paragraphText(p)).append('\n');
            }
        }
        return sb.toString();
    }
}
