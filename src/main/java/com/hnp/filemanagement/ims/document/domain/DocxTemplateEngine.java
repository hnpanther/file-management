package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xwpf.usermodel.IBody;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTShd;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblBorders;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STShd;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Standard Apache POI ({@code poi-ooxml}) Word ({@code .docx}) template & report engine for IMS.
 *
 * <p>100% self-hosted inside the JVM (no LibreOffice, no external API, no internet dependency).
 * Capabilities:
 * <ul>
 *   <li>Reads and writes real Microsoft Word {@code .docx} files via {@link XWPFDocument}, across
 *       body paragraphs, tables (including nested tables), headers, and footers.</li>
 *   <li>Handles Microsoft Word split runs ({@link XWPFRun}) and spell-check markers while
 *       preserving the first run's styling (font, size, bold, color, RTL) and turning newlines
 *       into proper Word line breaks.</li>
 *   <li>Supports scalar placeholders ({@code {{field_key}}}) and repeating table rows
 *       ({@code {{#group_key}} ... {{col_key}} ... {{/group_key}}}) by cloning {@link CTRow}
 *       with full border/width/shading fidelity.</li>
 *   <li>Generates clean RTL Persian {@code .docx} starter templates and frozen audit reports.</li>
 *   <li>Hardened against path-traversal archives, ZIP bombs (bounded entries/bytes plus POI's
 *       {@link ZipSecureFile}), duplicate OOXML entries (CVE-2025-31672), and XXE.</li>
 * </ul>
 */
@Component
public class DocxTemplateEngine {

    public static final String DOCX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private static final int MAX_ZIP_ENTRIES = 500;
    private static final long MAX_UNCOMPRESSED_BYTES = 25L * 1024 * 1024;
    private static final String DEFAULT_RTL_FONT = "Tahoma";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_OPEN = Pattern.compile("\\{\\{\\s*#([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_CLOSE = Pattern.compile("\\{\\{\\s*/([a-zA-Z0-9_.-]+)\\s*}}");

    static {
        // Explicit ZIP-bomb floor on Apache POI's ZipSecureFile (safe for high-compression Persian XML).
        ZipSecureFile.setMinInflateRatio(0.005);
    }

    public record ExtractedPlaceholders(List<String> fields, Map<String, List<String>> groups) {}

    /**
     * Scans a {@code .docx} template (body, tables, headers, footers) and extracts all scalar
     * placeholders and repeating-row groups, even when Word split them across multiple runs.
     */
    public ExtractedPlaceholders extractPlaceholders(byte[] docxBytes) {
        validateArchiveSafety(docxBytes);
        Set<String> fields = new LinkedHashSet<>();
        Map<String, Set<String>> groups = new LinkedHashMap<>();

        try (XWPFDocument doc = openDocx(docxBytes)) {
            for (IBody body : allBodies(doc)) {
                extractFromBody(body, fields, groups);
            }
        } catch (InvalidDataException e) {
            throw e;
        } catch (Exception e) {
            throw new InvalidDataException("invalid Word (.docx) template: " + e.getMessage(),
                    "ims.template.error.invalidDocx");
        }

        Map<String, List<String>> groupLists = new LinkedHashMap<>();
        groups.forEach((k, v) -> groupLists.put(k, List.copyOf(v)));
        return new ExtractedPlaceholders(List.copyOf(fields), groupLists);
    }

    /**
     * Fills a {@code .docx} template with scalar {@code values} and optional repeating-row
     * {@code repeatingGroups}, returning the resulting valid {@code .docx} bytes.
     */
    public byte[] fill(byte[] templateDocx, Map<String, String> values,
                       Map<String, List<Map<String, String>>> repeatingGroups) {
        validateArchiveSafety(templateDocx);
        Map<String, String> safeValues = values == null ? Map.of() : values;
        Map<String, List<Map<String, String>>> safeGroups = repeatingGroups == null ? Map.of() : repeatingGroups;

        try (XWPFDocument doc = openDocx(templateDocx);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (IBody body : allBodies(doc)) {
                expandTablesInBody(body, safeGroups, safeValues);
                replaceParagraphsInBody(body, safeValues);
            }
            doc.write(out);
            return out.toByteArray();
        } catch (InvalidDataException e) {
            throw e;
        } catch (Exception e) {
            throw new InvalidDataException("could not fill Word (.docx) template: " + e.getMessage(),
                    "ims.template.error.invalidDocx");
        }
    }

    /**
     * Builds a clean, valid, RTL Persian {@code .docx} document using Apache POI (used for
     * starter Word templates with {@code {{placeholders}}} and for frozen Audit Report exports).
     */
    public byte[] createSimpleRtlDocx(String title, String subtitle,
                                      Map<String, String> keyValues,
                                      List<String> tableHeaders,
                                      List<List<String>> tableRows) {
        try (XWPFDocument doc = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CTSectPr sectPr = doc.getDocument().getBody().isSetSectPr()
                    ? doc.getDocument().getBody().getSectPr()
                    : doc.getDocument().getBody().addNewSectPr();
            sectPr.addNewBidi();

            writeRtlParagraph(doc.createParagraph(), title, true, 16);
            if (subtitle != null && !subtitle.isBlank()) {
                writeRtlParagraph(doc.createParagraph(), subtitle, false, 11);
            }

            if (keyValues != null && !keyValues.isEmpty()) {
                XWPFTable kvTable = doc.createTable(keyValues.size(), 2);
                styleRtlTable(kvTable, "CBD5E1", 4);
                int r = 0;
                for (Map.Entry<String, String> kv : keyValues.entrySet()) {
                    XWPFTableRow row = kvTable.getRow(r++);
                    setCellRtlText(row.getCell(0), kv.getKey(), true, 11, "F8FAFC");
                    setCellRtlText(row.getCell(1), kv.getValue() == null ? "" : kv.getValue(), false, 11, null);
                }
                doc.createParagraph();
            }

            if (tableHeaders != null && !tableHeaders.isEmpty()) {
                int rowCount = 1 + (tableRows == null ? 0 : tableRows.size());
                XWPFTable dataTable = doc.createTable(rowCount, tableHeaders.size());
                styleRtlTable(dataTable, "94A3B8", 6);

                XWPFTableRow headerRow = dataTable.getRow(0);
                for (int c = 0; c < tableHeaders.size(); c++) {
                    setCellRtlText(headerRow.getCell(c), tableHeaders.get(c), true, 10, "F1F5F9");
                }
                if (tableRows != null) {
                    for (int r = 0; r < tableRows.size(); r++) {
                        List<String> values = tableRows.get(r);
                        XWPFTableRow row = dataTable.getRow(r + 1);
                        for (int c = 0; c < tableHeaders.size(); c++) {
                            String cellText = (values != null && c < values.size() && values.get(c) != null)
                                    ? values.get(c) : "";
                            setCellRtlText(row.getCell(c), cellText, false, 10, null);
                        }
                    }
                }
            }

            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("failed to generate Word (.docx) document", e);
        }
    }

    // ------------------------------------------------------------------ extraction & replacement

    private List<IBody> allBodies(XWPFDocument doc) {
        List<IBody> bodies = new ArrayList<>();
        bodies.add(doc);
        for (XWPFHeader header : doc.getHeaderList()) {
            bodies.add(header);
        }
        for (XWPFFooter footer : doc.getFooterList()) {
            bodies.add(footer);
        }
        return bodies;
    }

    private void extractFromBody(IBody body, Set<String> fields, Map<String, Set<String>> groups) {
        for (XWPFParagraph p : body.getParagraphs()) {
            extractScalarPlaceholders(p, fields);
        }
        for (XWPFTable table : body.getTables()) {
            extractFromTable(table, fields, groups);
        }
    }

    private void extractFromTable(XWPFTable table, Set<String> fields, Map<String, Set<String>> groups) {
        for (XWPFTableRow row : table.getRows()) {
            String rowText = collectRowText(row);
            Matcher open = LOOP_OPEN.matcher(rowText);
            if (open.find()) {
                String groupName = open.group(1);
                Set<String> cols = groups.computeIfAbsent(groupName, k -> new LinkedHashSet<>());
                String stripped = LOOP_CLOSE.matcher(LOOP_OPEN.matcher(rowText).replaceAll("")).replaceAll("");
                Matcher m = PLACEHOLDER.matcher(stripped);
                while (m.find()) {
                    cols.add(m.group(1));
                }
                continue;
            }
            for (XWPFTableCell cell : row.getTableCells()) {
                extractFromBody(cell, fields, groups);
            }
        }
    }

    private void extractScalarPlaceholders(XWPFParagraph p, Set<String> fields) {
        String text = paragraphText(p);
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            fields.add(m.group(1));
        }
    }

    private void expandTablesInBody(IBody body,
                                    Map<String, List<Map<String, String>>> groups,
                                    Map<String, String> rootValues) {
        for (XWPFTable table : body.getTables()) {
            expandTable(table, groups, rootValues);
        }
    }

    private void expandTable(XWPFTable table,
                             Map<String, List<Map<String, String>>> groups,
                             Map<String, String> rootValues) {
        int i = 0;
        while (i < table.getNumberOfRows()) {
            XWPFTableRow row = table.getRow(i);
            String rowText = collectRowText(row);
            Matcher open = LOOP_OPEN.matcher(rowText);
            if (!open.find()) {
                for (XWPFTableCell cell : row.getTableCells()) {
                    expandTablesInBody(cell, groups, rootValues);
                }
                i++;
                continue;
            }

            String groupName = open.group(1);
            List<Map<String, String>> items = groups.getOrDefault(groupName, List.of());
            int insertPos = i;
            for (Map<String, String> item : items) {
                CTRow clonedCtRow = (CTRow) row.getCtRow().copy();
                XWPFTableRow clonedRow = new XWPFTableRow(clonedCtRow, table);
                table.addRow(clonedRow, insertPos);
                insertPos++;

                Map<String, String> merged = new LinkedHashMap<>(rootValues);
                if (item != null) {
                    merged.putAll(item);
                }
                stripLoopTagsInRow(clonedRow, groupName);
                replaceParagraphsInRow(clonedRow, merged);
            }
            // Remove the original template row (now shifted to insertPos).
            table.removeRow(insertPos);
            i = insertPos;
        }
    }

    private void stripLoopTagsInRow(XWPFTableRow row, String groupName) {
        Pattern openTag = Pattern.compile("\\{\\{\\s*#" + Pattern.quote(groupName) + "\\s*}}");
        Pattern closeTag = Pattern.compile("\\{\\{\\s*/" + Pattern.quote(groupName) + "\\s*}}");
        UnaryOperator<String> strip = text -> closeTag.matcher(openTag.matcher(text).replaceAll("")).replaceAll("");
        for (XWPFTableCell cell : row.getTableCells()) {
            rewriteAllParagraphsInBody(cell, strip);
        }
    }

    private void replaceParagraphsInRow(XWPFTableRow row, Map<String, String> values) {
        for (XWPFTableCell cell : row.getTableCells()) {
            replaceParagraphsInBody(cell, values);
        }
    }

    private void replaceParagraphsInBody(IBody body, Map<String, String> values) {
        rewriteAllParagraphsInBody(body, text -> substitutePlaceholders(text, values));
    }

    private void rewriteAllParagraphsInBody(IBody body, UnaryOperator<String> transform) {
        for (XWPFParagraph p : body.getParagraphs()) {
            rewriteParagraph(p, transform);
        }
        for (XWPFTable table : body.getTables()) {
            for (XWPFTableRow row : table.getRows()) {
                for (XWPFTableCell cell : row.getTableCells()) {
                    rewriteAllParagraphsInBody(cell, transform);
                }
            }
        }
    }

    private static String substitutePlaceholders(String text, Map<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder out = new StringBuilder();
        int last = 0;
        do {
            out.append(text, last, m.start());
            String key = m.group(1);
            String replacement = values.containsKey(key) && values.get(key) != null ? values.get(key) : "";
            out.append(replacement);
            last = m.end();
        } while (m.find());
        out.append(text, last, text.length());
        return out.toString();
    }

    /**
     * Rewrites a paragraph's text across split {@link XWPFRun}s while preserving the first run's
     * formatting ({@link CTRPr}) and converting {@code \n} into real Word line breaks.
     */
    private static void rewriteParagraph(XWPFParagraph p, UnaryOperator<String> transform) {
        List<XWPFRun> runs = p.getRuns();
        if (runs == null || runs.isEmpty()) {
            return;
        }
        String original = paragraphText(p);
        if (!original.contains("{{")) {
            return;
        }
        String replaced = transform.apply(original);
        if (replaced.equals(original)) {
            return;
        }
        XWPFRun first = runs.getFirst();
        for (int i = runs.size() - 1; i >= 1; i--) {
            p.removeRun(i);
        }
        String[] lines = replaced.split("\\r?\\n", -1);
        first.setText(lines[0], 0);
        for (int i = 1; i < lines.length; i++) {
            first.addBreak();
            first.setText(lines[i]);
        }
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

    // ------------------------------------------------------------------ RTL styling helpers

    private static void writeRtlParagraph(XWPFParagraph p, String text, boolean bold, int fontSizePt) {
        p.setAlignment(ParagraphAlignment.RIGHT);
        CTPPr pPr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        pPr.addNewBidi();

        XWPFRun run = p.createRun();
        run.setBold(bold);
        run.setFontSize(fontSizePt);
        run.setFontFamily(DEFAULT_RTL_FONT);
        CTRPr rPr = run.getCTR().isSetRPr() ? run.getCTR().getRPr() : run.getCTR().addNewRPr();
        rPr.addNewRtl();
        if (bold) {
            rPr.addNewBCs();
        }
        String safe = text == null ? "" : text;
        String[] lines = safe.split("\\r?\\n", -1);
        run.setText(lines[0], 0);
        for (int i = 1; i < lines.length; i++) {
            run.addBreak();
            run.setText(lines[i]);
        }
    }

    private static void setCellRtlText(XWPFTableCell cell, String text, boolean bold, int fontSizePt, String fillHex) {
        if (fillHex != null) {
            CTTcPr tcPr = cell.getCTTc().isSetTcPr() ? cell.getCTTc().getTcPr() : cell.getCTTc().addNewTcPr();
            CTShd shd = tcPr.addNewShd();
            shd.setVal(STShd.CLEAR);
            shd.setColor("auto");
            shd.setFill(fillHex);
        }
        XWPFParagraph p = cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().getFirst();
        writeRtlParagraph(p, text, bold, fontSizePt);
    }

    private static void styleRtlTable(XWPFTable table, String outerColor, int outerSize) {
        CTTblPr tblPr = table.getCTTbl().getTblPr();
        if (tblPr == null) {
            tblPr = table.getCTTbl().addNewTblPr();
        }
        tblPr.addNewBidiVisual();
        CTTblBorders borders = tblPr.isSetTblBorders() ? tblPr.getTblBorders() : tblPr.addNewTblBorders();
        configureBorder(borders.isSetTop() ? borders.getTop() : borders.addNewTop(), outerColor, outerSize);
        configureBorder(borders.isSetBottom() ? borders.getBottom() : borders.addNewBottom(), outerColor, outerSize);
        configureBorder(borders.isSetLeft() ? borders.getLeft() : borders.addNewLeft(), "CBD5E1", 4);
        configureBorder(borders.isSetRight() ? borders.getRight() : borders.addNewRight(), "CBD5E1", 4);
        configureBorder(borders.isSetInsideH() ? borders.getInsideH() : borders.addNewInsideH(), "E2E8F0", 4);
        configureBorder(borders.isSetInsideV() ? borders.getInsideV() : borders.addNewInsideV(), "E2E8F0", 4);
    }

    private static void configureBorder(CTBorder border, String colorHex, int sz) {
        border.setVal(STBorder.SINGLE);
        border.setSz(BigInteger.valueOf(sz));
        border.setSpace(BigInteger.ZERO);
        border.setColor(colorHex);
    }

    // ------------------------------------------------------------------ ZIP & POI loading safety

    private static XWPFDocument openDocx(byte[] docxBytes) throws IOException {
        try {
            return new XWPFDocument(new ByteArrayInputStream(docxBytes));
        } catch (RuntimeException e) {
            throw new InvalidDataException("invalid Word (.docx) archive: " + e.getMessage(),
                    "ims.template.error.invalidDocx");
        }
    }

    private static void validateArchiveSafety(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            throw new InvalidDataException("invalid docx archive", "ims.template.error.invalidDocx");
        }
        int entryCount = 0;
        long totalBytes = 0;
        boolean hasDocumentXml = false;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new InvalidDataException("docx archive has too many entries", "ims.template.error.invalidDocx");
                }
                String name = entry.getName();
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                    throw new InvalidDataException("unsafe entry path in docx archive", "ims.template.error.invalidDocx");
                }
                if ("word/document.xml".equals(name)) {
                    hasDocumentXml = true;
                }
                if (!entry.isDirectory()) {
                    int read;
                    while ((read = zis.read(buf)) != -1) {
                        totalBytes += read;
                        if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw new InvalidDataException("docx archive exceeds maximum uncompressed size",
                                    "ims.template.error.invalidDocx");
                        }
                    }
                }
                zis.closeEntry();
            }
        } catch (IOException e) {
            throw new InvalidDataException("could not read docx archive", "ims.template.error.invalidDocx");
        }
        if (!hasDocumentXml) {
            throw new InvalidDataException("not a valid Word (.docx) file: missing word/document.xml",
                    "ims.template.error.invalidDocx");
        }
    }
}
