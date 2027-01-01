package com.hnp.filemanagement.wordtemplate.domain;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the Apache POI ({@code poi-ooxml}) {@link DocxTemplateEngine}: split MS Word runs,
 * headers & footers, repeating table rows, multi-line line breaks, Persian RTL generation,
 * XML character safety, and ZIP/XXE hardening.
 */
class DocxTemplateEngineTest {

    private final DocxTemplateEngine engine = new DocxTemplateEngine();

    @Test
    @DisplayName("extracts and fills placeholders split across multiple Word runs, headers, footers, multi-line fields, and repeating table rows")
    void fillsSplitRunsHeadersFootersMultiLineAndRepeatingRows() throws Exception {
        byte[] template;
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            // Simulate Microsoft Word splitting "{{document_code}}" across three separate runs with bold on the first run
            XWPFParagraph p1 = doc.createParagraph();
            XWPFRun r1 = p1.createRun();
            r1.setBold(true);
            r1.setText("کد سند: {{");
            XWPFRun r2 = p1.createRun();
            r2.setText("document");
            XWPFRun r3 = p1.createRun();
            r3.setText("_code}}");

            XWPFParagraph p2 = doc.createParagraph();
            p2.createRun().setText("توضیح: {{notes}}");

            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("نام");
            table.getRow(0).getCell(1).setText("واحد");
            table.getRow(1).getCell(0).setText("{{#attendees}}{{name}}");
            table.getRow(1).getCell(1).setText("{{dept}}{{/attendees}}");

            XWPFHeader header = doc.createHeader(HeaderFooterType.DEFAULT);
            header.createParagraph().createRun().setText("سازمان: {{org_name}}");

            XWPFFooter footer = doc.createFooter(HeaderFooterType.DEFAULT);
            footer.createParagraph().createRun().setText("نسخه: {{rev_label}}");

            doc.write(out);
            template = out.toByteArray();
        }

        DocxTemplateEngine.ExtractedPlaceholders extracted = engine.extractPlaceholders(template);
        assertThat(extracted.fields()).containsExactlyInAnyOrder("document_code", "notes", "org_name", "rev_label");
        assertThat(extracted.groups()).containsKey("attendees");
        assertThat(extracted.groups().get("attendees")).containsExactlyInAnyOrder("name", "dept");

        byte[] filled = engine.fill(
                template,
                Map.of(
                        "document_code", "PR-QLT-007",
                        "notes", "بررسی کیفیت <گام ۱> & تأیید\nخط دوم توضیحات",
                        "org_name", "شرکت نمونه",
                        "rev_label", "R02"),
                Map.of("attendees", List.of(
                        Map.of("name", "علی رضایی", "dept", "تضمین کیفیت"),
                        Map.of("name", "سارا محمدی", "dept", "تولید"))));

        try (XWPFDocument result = new XWPFDocument(new ByteArrayInputStream(filled))) {
            XWPFParagraph outP1 = result.getParagraphs().get(0);
            assertThat(outP1.getText()).isEqualTo("کد سند: PR-QLT-007");
            assertThat(outP1.getRuns().getFirst().isBold()).isTrue(); // Preserved first-run formatting

            XWPFParagraph outP2 = result.getParagraphs().get(1);
            assertThat(outP2.getText()).contains("بررسی کیفیت <گام ۱> & تأیید").contains("خط دوم توضیحات");
            assertThat(outP2.getRuns().getFirst().getCTR().getBrList()).hasSize(1); // Multi-line converted to <w:br/>

            XWPFTable outTable = result.getTables().getFirst();
            assertThat(outTable.getNumberOfRows()).isEqualTo(3); // 1 header + 2 expanded attendee rows
            assertThat(outTable.getRow(1).getCell(0).getText()).isEqualTo("علی رضایی");
            assertThat(outTable.getRow(1).getCell(1).getText()).isEqualTo("تضمین کیفیت");
            assertThat(outTable.getRow(2).getCell(0).getText()).isEqualTo("سارا محمدی");
            assertThat(outTable.getRow(2).getCell(1).getText()).isEqualTo("تولید");

            assertThat(result.getHeaderList().getFirst().getText()).contains("شرکت نمونه").doesNotContain("{{");
            assertThat(result.getFooterList().getFirst().getText()).contains("R02").doesNotContain("{{");
        }
    }

    @Test
    @DisplayName("built-in RTL Persian docx generator creates a valid Apache POI document that round-trips cleanly")
    void generatesValidRtlDocxAndHandlesEmptyRepeatingGroup() throws Exception {
        Map<String, String> kv = new LinkedHashMap<>();
        kv.put("کد سند", "{{code}}");
        kv.put("عنوان", "{{title}}");
        byte[] starter = engine.createSimpleRtlDocx("صورتجلسه", "توضیح", kv,
                List.of("بند", "شرح"),
                List.of(List.of("{{#rows}}{{item}}", "{{desc}}{{/rows}}")));

        DocxTemplateEngine.ExtractedPlaceholders extracted = engine.extractPlaceholders(starter);
        assertThat(extracted.fields()).containsExactly("code", "title");
        assertThat(extracted.groups().get("rows")).containsExactly("item", "desc");

        byte[] filled = engine.fill(starter,
                Map.of("code", "FR-001", "title", "جلسه بازنگری مدیریت"),
                Map.of("rows", List.of(Map.of("item", "۱", "desc", "تصویب اهداف کیفیت"))));

        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(filled))) {
            assertThat(doc.getDocument().getBody().getSectPr().isSetBidi()).isTrue();
            assertThat(doc.getTables()).hasSize(2);
            XWPFTable kvTable = doc.getTables().get(0);
            assertThat(kvTable.getRow(0).getCell(1).getText()).isEqualTo("FR-001");
            assertThat(kvTable.getRow(1).getCell(1).getText()).isEqualTo("جلسه بازنگری مدیریت");
            XWPFTable dataTable = doc.getTables().get(1);
            assertThat(dataTable.getNumberOfRows()).isEqualTo(2);
            assertThat(dataTable.getRow(1).getCell(1).getText()).isEqualTo("تصویب اهداف کیفیت");
        }

        // When repeating group has 0 items, the template row is cleanly removed leaving only the header row
        byte[] emptyRows = engine.fill(starter, Map.of("code", "FR-002", "title", "خالی"), Map.of("rows", List.of()));
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(emptyRows))) {
            XWPFTable dataTable = doc.getTables().get(1);
            assertThat(dataTable.getNumberOfRows()).isEqualTo(1);
            for (XWPFTableRow row : dataTable.getRows()) {
                assertThat(row.getCell(0).getText()).doesNotContain("{{#");
            }
        }
    }

    @Test
    @DisplayName("rejects invalid archives, path traversal entries, and XXE DOCTYPE declarations")
    void rejectsMalformedOrHostileDocx() throws Exception {
        assertThatThrownBy(() -> engine.extractPlaceholders("not a zip".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(InvalidDataException.class);

        byte[] traversal = buildZip(Map.of("../evil.xml", "<x/>", "word/document.xml", "<w:document/>"));
        assertThatThrownBy(() -> engine.extractPlaceholders(traversal))
                .isInstanceOf(InvalidDataException.class);

        String xxe = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body/></w:document>
                """;
        byte[] xxeZip = buildZip(Map.of(
                "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
                "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
                "word/document.xml", xxe));
        assertThatThrownBy(() -> engine.extractPlaceholders(xxeZip))
                .isInstanceOf(InvalidDataException.class);
    }

    private static byte[] buildZip(Map<String, String> parts) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, String> e : parts.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    @Test
    @DisplayName("refused: macros, the same part twice, a part Word would fetch from elsewhere - a link to click is not one (issue 159)")
    void refusesWhatWordWouldRunOrFetch() throws Exception {
        byte[] plain = engine.createSimpleRtlDocx("متن", "v1", Map.of(), null, null);
        assertThatThrownBy(() -> engine.extractPlaceholders(with(plain, "word/vbaProject.bin", "x")))
                .isInstanceOfSatisfying(InvalidDataException.class, e -> assertThat(e.getMessageCode()).contains("docControl.template.error.macros"));
        assertThatThrownBy(() -> engine.extractPlaceholders(with(plain, "WORD/document.xml", "<x/>"))).isInstanceOf(InvalidDataException.class);
        String relationships = """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1"
                Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/%s" Target="%s" TargetMode="External"/></Relationships>""";
        byte[] attached = with(plain, "word/_rels/settings.xml.rels", relationships.formatted("attachedTemplate", "file://10.0.0.1/share/t.dotm"));
        assertThatThrownBy(() -> engine.extractPlaceholders(attached))
                .isInstanceOfSatisfying(InvalidDataException.class, e -> assertThat(e.getMessageCode()).contains("docControl.template.error.outsidePart"));
        engine.extractPlaceholders(with(plain, "word/_rels/footnotes.xml.rels", relationships.formatted("hyperlink", "https://example.ir/")));
    }

    /** The archive with one more part at its end. */
    private static byte[] with(byte[] docx, String name, String content) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(docx));
             ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                zip.putNextEntry(new ZipEntry(entry.getName()));
                in.transferTo(zip);
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }
}
