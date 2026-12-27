package com.hnp.filemanagement.shared.util;

import org.apache.commons.compress.archivers.zip.Zip64Mode;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import java.util.regex.Pattern;
import com.hnp.filemanagement.shared.exception.BusinessException;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Reusable Apache POI ({@code .xlsx}) workbook builder for RTL Persian/English spreadsheet exports.
 *
 * <p>Computes column widths deterministically from character lengths (no AWT font metrics required,
 * so it runs reliably inside minimal headless Linux containers), freezes header rows, and guards
 * against spreadsheet formula injection on untrusted string values.
 */
public final class ExcelWorkbookBuilder {

    public static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    /** The rows go to a temporary file as they are written (issue 174): only the last hundred are objects at once. */
    private final SXSSFWorkbook workbook = new SXSSFWorkbook(100);
    private final CellStyle headerStyle;
    private final CellStyle cellStyle;

    public ExcelWorkbookBuilder() {
        // Its default marks every part as larger than 4 GB, which this application's own import, and older readers, refuse.
        workbook.setZip64Mode(Zip64Mode.AsNeeded);
        Font headerFont = workbook.createFont();
        headerFont.setBold(true);
        headerFont.setFontHeightInPoints((short) 11);

        headerStyle = workbook.createCellStyle();
        headerStyle.setFont(headerFont);
        headerStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        headerStyle.setAlignment(HorizontalAlignment.RIGHT);
        headerStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        applyThinBorders(headerStyle);

        cellStyle = workbook.createCellStyle();
        cellStyle.setAlignment(HorizontalAlignment.RIGHT);
        cellStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        cellStyle.setWrapText(false);
        applyThinBorders(cellStyle);
    }

    public ExcelWorkbookBuilder addSheet(String sheetName, List<String> headers, List<List<String>> rows) {
        String safeSheet = sanitizeSheetName(sheetName);
        Sheet sheet = workbook.createSheet(safeSheet);
        sheet.setRightToLeft(true);
        sheet.createFreezePane(0, 1);

        int colCount = headers.size();
        int[] maxLens = new int[colCount];

        Row headerRow = sheet.createRow(0);
        headerRow.setHeightInPoints(22);
        for (int c = 0; c < colCount; c++) {
            String text = headers.get(c) == null ? "" : guardFormula(headers.get(c));
            Cell cell = headerRow.createCell(c);
            cell.setCellValue(text);
            cell.setCellStyle(headerStyle);
            maxLens[c] = Math.max(maxLens[c], text.length());
        }

        if (rows != null) {
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                List<String> values = rows.get(r);
                for (int c = 0; c < colCount; c++) {
                    String raw = (values != null && c < values.size() && values.get(c) != null) ? values.get(c) : "";
                    String safe = guardFormula(raw);
                    Cell cell = row.createCell(c);
                    cell.setCellValue(safe);
                    cell.setCellStyle(cellStyle);
                    if (safe.length() > maxLens[c]) {
                        maxLens[c] = safe.length();
                    }
                }
            }
        }

        for (int c = 0; c < colCount; c++) {
            int chars = Math.max(12, Math.min(maxLens[c] + 4, 48));
            sheet.setColumnWidth(c, chars * 256);
        }
        return this;
    }

    public byte[] toBytes() {
        try (workbook; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new BusinessException("failed to generate Excel workbook");
        }
    }

    public static byte[] singleSheet(String sheetName, List<String> headers, List<List<String>> rows) {
        return new ExcelWorkbookBuilder().addSheet(sheetName, headers, rows).toBytes();
    }

    public static ResponseEntity<byte[]> toResponse(byte[] xlsxBytes, String fileName) {
        String cleanName = fileName.endsWith(".xlsx") ? fileName : fileName + ".xlsx";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(XLSX_CONTENT_TYPE));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(cleanName, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(xlsxBytes);
    }

    private static void applyThinBorders(CellStyle style) {
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
    }

    private static final Pattern FORMULA = Pattern.compile("^[\\s\\p{Cntrl}]*[=+@-].*", Pattern.DOTALL);
    /** A dash standing for nothing, and a negative number: neither is a formula. */
    private static final Pattern NO_FORMULA = Pattern.compile("-|-[0-9]+([.,][0-9]+)*");

    /** Excel runs no text cell of an .xlsx; the same sheet saved as CSV and opened from there would (issue 160). */
    static String guardFormula(String value) {
        return FORMULA.matcher(value).matches() && !NO_FORMULA.matcher(value).matches() ? "'" + value : value;
    }

    private static String sanitizeSheetName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "Sheet1";
        }
        String clean = raw.replaceAll("[\\\\/?*\\[\\]:]", " ").trim();
        if (clean.isEmpty()) {
            return "Sheet1";
        }
        return clean.length() > 31 ? clean.substring(0, 31) : clean;
    }
}
