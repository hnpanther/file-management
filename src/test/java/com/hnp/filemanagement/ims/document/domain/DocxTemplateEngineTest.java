package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pure unit tests for {@link DocxTemplateEngine}: split MS Word runs, headers/footers, repeating
 * table rows, Persian RTL generation, XML escaping, and ZIP/XXE hardening.
 */
class DocxTemplateEngineTest {

    private final DocxTemplateEngine engine = new DocxTemplateEngine();

    @Test
    @DisplayName("extracts and fills placeholders split across multiple Word XML runs, headers, footers, and repeating table rows")
    void fillsSplitRunsHeadersFootersAndRepeatingRows() throws Exception {
        // Real MS Word often splits "{{document_code}}" across multiple <w:r><w:t> runs with proofErr between them.
        String docXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p>
                      <w:r><w:rPr><w:b/></w:rPr><w:t>کد سند: {{</w:t></w:r>
                      <w:proofErr w:type="spellStart"/>
                      <w:r><w:t>document</w:t></w:r>
                      <w:r><w:t>_code}}</w:t></w:r>
                    </w:p>
                    <w:p><w:r><w:t>توضیح: {{notes}}</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p><w:r><w:t>نام</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>واحد</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>{{#attendees}}{{name}}</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>{{dept}}{{/attendees}}</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                  </w:body>
                </w:document>
                """;
        String headerXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:p><w:r><w:t>سازمان: {{org_name}}</w:t></w:r></w:p>
                </w:hdr>
                """;

        byte[] template = buildZip(Map.of(
                "word/document.xml", docXml,
                "word/header1.xml", headerXml));

        DocxTemplateEngine.ExtractedPlaceholders extracted = engine.extractPlaceholders(template);
        assertThat(extracted.fields()).containsExactlyInAnyOrder("document_code", "notes", "org_name");
        assertThat(extracted.groups()).containsKey("attendees");
        assertThat(extracted.groups().get("attendees")).containsExactlyInAnyOrder("name", "dept");

        byte[] filled = engine.fill(
                template,
                Map.of(
                        "document_code", "PR-QLT-007",
                        "notes", "بررسی کیفیت <گام ۱> & تأیید",
                        "org_name", "شرکت نمونه"),
                Map.of("attendees", List.of(
                        Map.of("name", "علی رضایی", "dept", "تضمین کیفیت"),
                        Map.of("name", "سارا محمدی", "dept", "تولید"))));

        Map<String, String> outParts = readZipTexts(filled);
        String outDoc = outParts.get("word/document.xml");
        String outHdr = outParts.get("word/header1.xml");

        assertThat(outDoc).contains("PR-QLT-007")
                .contains("بررسی کیفیت &lt;گام ۱&gt; &amp; تأیید")
                .contains("علی رضایی").contains("تضمین کیفیت")
                .contains("سارا محمدی").contains("تولید")
                .doesNotContain("{{")
                .contains("<w:b/>"); // Preserved run formatting
        assertThat(outHdr).contains("شرکت نمونه").doesNotContain("{{org_name}}");
    }

    @Test
    @DisplayName("built-in RTL Persian docx generator creates a valid template that round-trips cleanly")
    void generatesValidRtlDocx() throws Exception {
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
        String outDoc = readZipTexts(filled).get("word/document.xml");
        assertThat(outDoc).contains("FR-001").contains("جلسه بازنگری مدیریت").contains("تصویب اهداف کیفیت");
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
        byte[] xxeZip = buildZip(Map.of("word/document.xml", xxe));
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

    private static Map<String, String> readZipTexts(byte[] zip) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                out.put(entry.getName(), new String(zis.readAllBytes(), StandardCharsets.UTF_8));
                zis.closeEntry();
            }
        }
        return out;
    }
}
