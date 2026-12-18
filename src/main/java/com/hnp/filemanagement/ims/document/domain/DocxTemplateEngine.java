package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 100% self-hosted, zero-external-dependency OOXML Word ({@code .docx}) template engine.
 *
 * <p>Capabilities:
 * <ul>
 *   <li>Handles Microsoft Word split XML runs ({@code <w:r><w:t>}) across paragraphs, tables,
 *       headers, and footers while preserving formatting ({@code <w:rPr>}) and RTL/Persian text.</li>
 *   <li>Supports scalar placeholders ({@code {{field_key}}}) and repeating table rows
 *       ({@code {{#group_key}} ... {{col_key}} ... {{/group_key}}} inside a {@code <w:tr>}).</li>
 *   <li>Auto-extracts placeholders from an uploaded {@code .docx} template.</li>
 *   <li>Generates standards-compliant RTL Persian {@code .docx} files (starter templates & reports).</li>
 *   <li>Hardened against XXE (DOCTYPE disallowed) and ZIP bombs (bounded entry count and bytes).</li>
 * </ul>
 */
@Component
public class DocxTemplateEngine {

    public static final String DOCX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";

    private static final int MAX_ZIP_ENTRIES = 500;
    private static final long MAX_UNCOMPRESSED_BYTES = 25L * 1024 * 1024;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_OPEN = Pattern.compile("\\{\\{\\s*#([a-zA-Z0-9_.-]+)\\s*}}");
    private static final Pattern LOOP_CLOSE = Pattern.compile("\\{\\{\\s*/([a-zA-Z0-9_.-]+)\\s*}}");

    public record ExtractedPlaceholders(List<String> fields, Map<String, List<String>> groups) {}

    /**
     * Scans a {@code .docx} template (body, headers, footers) and extracts all scalar placeholders
     * and repeating-row groups, even when Microsoft Word split them across multiple XML runs.
     */
    public ExtractedPlaceholders extractPlaceholders(byte[] docxBytes) {
        Map<String, byte[]> entries = readZipSafely(docxBytes);
        Set<String> fields = new LinkedHashSet<>();
        Map<String, Set<String>> groups = new LinkedHashMap<>();

        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            if (!isTemplateXmlPart(e.getKey())) {
                continue;
            }
            Document doc = parseXmlSafely(e.getValue());

            // First inspect repeating table rows so group-scoped placeholders are classified under their group.
            Set<Element> groupParagraphs = new LinkedHashSet<>();
            NodeList rows = doc.getElementsByTagNameNS(W_NS, "tr");
            for (int i = 0; i < rows.getLength(); i++) {
                Element row = (Element) rows.item(i);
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
                    NodeList ps = row.getElementsByTagNameNS(W_NS, "p");
                    for (int p = 0; p < ps.getLength(); p++) {
                        groupParagraphs.add((Element) ps.item(p));
                    }
                }
            }

            NodeList paragraphs = doc.getElementsByTagNameNS(W_NS, "p");
            for (int i = 0; i < paragraphs.getLength(); i++) {
                Element p = (Element) paragraphs.item(i);
                if (groupParagraphs.contains(p)) {
                    continue;
                }
                String text = collectParagraphText(p);
                Matcher m = PLACEHOLDER.matcher(text);
                while (m.find()) {
                    fields.add(m.group(1));
                }
            }
        }

        Map<String, List<String>> groupLists = new LinkedHashMap<>();
        groups.forEach((k, v) -> groupLists.put(k, List.copyOf(v)));
        return new ExtractedPlaceholders(List.copyOf(fields), groupLists);
    }

    /**
     * Fills a {@code .docx} template with scalar {@code values} and optional repeating-row
     * {@code repeatingGroups}, returning the resulting valid {@code .docx} archive bytes.
     */
    public byte[] fill(byte[] templateDocx, Map<String, String> values,
                       Map<String, List<Map<String, String>>> repeatingGroups) {
        Map<String, byte[]> entries = readZipSafely(templateDocx);
        Map<String, String> safeValues = values == null ? Map.of() : values;
        Map<String, List<Map<String, String>>> safeGroups = repeatingGroups == null ? Map.of() : repeatingGroups;

        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            if (!isTemplateXmlPart(e.getKey())) {
                continue;
            }
            Document doc = parseXmlSafely(e.getValue());
            expandRepeatingRows(doc, safeGroups, safeValues);
            replaceParagraphPlaceholders(doc, safeValues);
            e.setValue(serializeXml(doc));
        }
        return writeZip(entries);
    }

    /**
     * Builds a clean, valid, RTL Persian {@code .docx} document from scratch (used both for
     * starter Word templates containing {@code {{placeholders}}} and for direct Audit Report exports).
     */
    public byte[] createSimpleRtlDocx(String title, String subtitle,
                                      Map<String, String> keyValues,
                                      List<String> tableHeaders,
                                      List<List<String>> tableRows) {
        StringBuilder body = new StringBuilder();
        body.append(rtlParagraph(title, true, 32));
        if (subtitle != null && !subtitle.isBlank()) {
            body.append(rtlParagraph(subtitle, false, 22));
        }
        if (keyValues != null && !keyValues.isEmpty()) {
            body.append("<w:tbl><w:tblPr><w:bidiVisual/>")
                    .append("<w:tblBorders>")
                    .append("<w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>")
                    .append("<w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>")
                    .append("</w:tblBorders></w:tblPr>");
            for (Map.Entry<String, String> kv : keyValues.entrySet()) {
                body.append("<w:tr>")
                        .append("<w:tc>").append(rtlParagraph(kv.getKey(), true, 22)).append("</w:tc>")
                        .append("<w:tc>").append(rtlParagraph(kv.getValue() == null ? "" : kv.getValue(), false, 22)).append("</w:tc>")
                        .append("</w:tr>");
            }
            body.append("</w:tbl>");
            body.append(rtlParagraph("", false, 20));
        }

        if (tableHeaders != null && !tableHeaders.isEmpty()) {
            body.append("<w:tbl><w:tblPr><w:bidiVisual/>")
                    .append("<w:tblBorders>")
                    .append("<w:top w:val=\"single\" w:sz=\"6\" w:space=\"0\" w:color=\"94A3B8\"/>")
                    .append("<w:bottom w:val=\"single\" w:sz=\"6\" w:space=\"0\" w:color=\"94A3B8\"/>")
                    .append("<w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>")
                    .append("<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>")
                    .append("<w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>")
                    .append("</w:tblBorders></w:tblPr>");
            body.append("<w:tr>");
            for (String h : tableHeaders) {
                body.append("<w:tc><w:tcPr><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F1F5F9\"/></w:tcPr>")
                        .append(rtlParagraph(h, true, 20)).append("</w:tc>");
            }
            body.append("</w:tr>");
            if (tableRows != null) {
                for (List<String> row : tableRows) {
                    body.append("<w:tr>");
                    for (int i = 0; i < tableHeaders.size(); i++) {
                        String cell = i < row.size() && row.get(i) != null ? row.get(i) : "";
                        body.append("<w:tc>").append(rtlParagraph(cell, false, 20)).append("</w:tc>");
                    }
                    body.append("</w:tr>");
                }
            }
            body.append("</w:tbl>");
        }

        String documentXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                """ + body + """
                    <w:sectPr><w:bidi/></w:sectPr>
                  </w:body>
                </w:document>
                """;

        String contentTypes = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>
                """;

        String rels = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
                """;

        Map<String, byte[]> parts = new LinkedHashMap<>();
        parts.put("[Content_Types].xml", contentTypes.getBytes(StandardCharsets.UTF_8));
        parts.put("_rels/.rels", rels.getBytes(StandardCharsets.UTF_8));
        parts.put("word/document.xml", documentXml.getBytes(StandardCharsets.UTF_8));
        return writeZip(parts);
    }

    // ------------------------------------------------------------------ internals

    private void expandRepeatingRows(Document doc,
                                     Map<String, List<Map<String, String>>> groups,
                                     Map<String, String> rootValues) {
        NodeList rowNodes = doc.getElementsByTagNameNS(W_NS, "tr");
        List<Element> snapshot = new ArrayList<>();
        for (int i = 0; i < rowNodes.getLength(); i++) {
            snapshot.add((Element) rowNodes.item(i));
        }

        for (Element row : snapshot) {
            String rowText = collectRowText(row);
            Matcher open = LOOP_OPEN.matcher(rowText);
            if (!open.find()) {
                continue;
            }
            String groupName = open.group(1);
            List<Map<String, String>> items = groups.getOrDefault(groupName, List.of());
            Node parent = row.getParentNode();
            if (parent == null) {
                continue;
            }

            for (Map<String, String> item : items) {
                Element clone = (Element) row.cloneNode(true);
                Map<String, String> merged = new LinkedHashMap<>(rootValues);
                if (item != null) {
                    merged.putAll(item);
                }
                stripLoopTagsInElement(clone, groupName);
                replaceParagraphPlaceholdersInElement(clone, merged);
                parent.insertBefore(clone, row);
            }
            parent.removeChild(row);
        }
    }

    private void stripLoopTagsInElement(Element container, String groupName) {
        NodeList ps = container.getElementsByTagNameNS(W_NS, "p");
        Pattern openTag = Pattern.compile("\\{\\{\\s*#" + Pattern.quote(groupName) + "\\s*}}");
        Pattern closeTag = Pattern.compile("\\{\\{\\s*/" + Pattern.quote(groupName) + "\\s*}}");
        for (int i = 0; i < ps.getLength(); i++) {
            Element p = (Element) ps.item(i);
            rewriteParagraph(p, text -> closeTag.matcher(openTag.matcher(text).replaceAll("")).replaceAll(""));
        }
    }

    private void replaceParagraphPlaceholders(Document doc, Map<String, String> values) {
        replaceParagraphPlaceholdersInElement(doc.getDocumentElement(), values);
    }

    private void replaceParagraphPlaceholdersInElement(Element root, Map<String, String> values) {
        NodeList paragraphs = root.getElementsByTagNameNS(W_NS, "p");
        for (int i = 0; i < paragraphs.getLength(); i++) {
            Element p = (Element) paragraphs.item(i);
            rewriteParagraph(p, text -> {
                Matcher m = PLACEHOLDER.matcher(text);
                if (!m.find()) {
                    return text;
                }
                StringBuilder out = new StringBuilder();
                int last = 0;
                do {
                    out.append(text, last, m.start());
                    String key = m.group(1);
                    String replacement = values.containsKey(key) ? (values.get(key) == null ? "" : values.get(key)) : "";
                    out.append(replacement);
                    last = m.end();
                } while (m.find());
                out.append(text, last, text.length());
                return out.toString();
            });
        }
    }

    /**
     * Rewrites a paragraph's text across split {@code <w:t>} runs while preserving the formatting
     * ({@code <w:rPr>}) of the first run that contains text.
     */
    private void rewriteParagraph(Element p, java.util.function.UnaryOperator<String> transform) {
        List<Element> textNodes = collectTextElements(p);
        if (textNodes.isEmpty()) {
            return;
        }
        StringBuilder full = new StringBuilder();
        for (Element t : textNodes) {
            full.append(t.getTextContent());
        }
        String original = full.toString();
        if (!original.contains("{{")) {
            return;
        }
        String replaced = transform.apply(original);
        if (replaced.equals(original)) {
            return;
        }
        // Put the transformed text into the first <w:t> (preserving its run's <w:rPr>) and clear the rest.
        Element first = textNodes.get(0);
        first.setTextContent(replaced);
        if (replaced.startsWith(" ") || replaced.endsWith(" ")) {
            first.setAttributeNS(XML_NS, "xml:space", "preserve");
        }
        for (int i = 1; i < textNodes.size(); i++) {
            textNodes.get(i).setTextContent("");
        }
    }

    private static List<Element> collectTextElements(Element paragraph) {
        NodeList list = paragraph.getElementsByTagNameNS(W_NS, "t");
        List<Element> out = new ArrayList<>(list.getLength());
        for (int i = 0; i < list.getLength(); i++) {
            out.add((Element) list.item(i));
        }
        return out;
    }

    private static String collectParagraphText(Element p) {
        StringBuilder sb = new StringBuilder();
        for (Element t : collectTextElements(p)) {
            sb.append(t.getTextContent());
        }
        return sb.toString();
    }

    private static String collectRowText(Element row) {
        StringBuilder sb = new StringBuilder();
        NodeList ps = row.getElementsByTagNameNS(W_NS, "p");
        for (int i = 0; i < ps.getLength(); i++) {
            sb.append(collectParagraphText((Element) ps.item(i))).append('\n');
        }
        return sb.toString();
    }

    private static boolean isTemplateXmlPart(String name) {
        return name.equals("word/document.xml")
                || (name.startsWith("word/header") && name.endsWith(".xml"))
                || (name.startsWith("word/footer") && name.endsWith(".xml"));
    }

    private static Map<String, byte[]> readZipSafely(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            throw new InvalidDataException("invalid docx archive", "ims.template.error.invalidDocx");
        }
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long totalBytes = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entries.size() >= MAX_ZIP_ENTRIES) {
                    throw new InvalidDataException("docx archive has too many entries", "ims.template.error.invalidDocx");
                }
                String name = entry.getName();
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                    throw new InvalidDataException("unsafe entry path in docx archive", "ims.template.error.invalidDocx");
                }
                if (!entry.isDirectory()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int read;
                    while ((read = zis.read(buf)) != -1) {
                        totalBytes += read;
                        if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                            throw new InvalidDataException("docx archive exceeds maximum uncompressed size",
                                    "ims.template.error.invalidDocx");
                        }
                        baos.write(buf, 0, read);
                    }
                    entries.put(name, baos.toByteArray());
                }
                zis.closeEntry();
            }
        } catch (IOException e) {
            throw new InvalidDataException("could not read docx archive", "ims.template.error.invalidDocx");
        }
        if (!entries.containsKey("word/document.xml")) {
            throw new InvalidDataException("not a valid Word (.docx) file: missing word/document.xml",
                    "ims.template.error.invalidDocx");
        }
        return entries;
    }

    private static byte[] writeZip(Map<String, byte[]> entries) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to write docx archive", e);
        }
        return baos.toByteArray();
    }

    private static Document parseXmlSafely(byte[] xmlBytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new ByteArrayInputStream(xmlBytes));
        } catch (Exception e) {
            throw new InvalidDataException("invalid XML inside docx template", "ims.template.error.invalidDocx");
        }
    }

    private static byte[] serializeXml(Document doc) {
        try {
            TransformerFactory tf = TransformerFactory.newInstance();
            tf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            Transformer transformer = tf.newTransformer();
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            transformer.setOutputProperty(OutputKeys.STANDALONE, "yes");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            transformer.transform(new DOMSource(doc), new StreamResult(out));
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize docx XML", e);
        }
    }

    private static String rtlParagraph(String text, boolean bold, int halfPoints) {
        String escaped = escapeXml(text == null ? "" : text);
        String bTag = bold ? "<w:b/><w:bCs/>" : "";
        return "<w:p><w:pPr><w:bidi/><w:jc w:val=\"right\"/></w:pPr>"
                + "<w:r><w:rPr><w:rtl/>" + bTag
                + "<w:sz w:val=\"" + halfPoints + "\"/><w:szCs w:val=\"" + halfPoints + "\"/>"
                + "</w:rPr><w:t xml:space=\"preserve\">" + escaped + "</w:t></w:r></w:p>";
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
