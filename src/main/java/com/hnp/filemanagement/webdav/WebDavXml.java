package com.hnp.filemanagement.webdav;

import org.springframework.web.util.UriUtils;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RFC 4918 WebDAV XML response builder and header parser backed by the standard JDK StAX
 * ({@link XMLStreamWriter}) and Spring's RFC 3986 {@link UriUtils}.
 */
public final class WebDavXml {

    public static final String XML_UTF8 = "application/xml; charset=utf-8";

    private static final String DAV_NS = "DAV:";
    private static final String DAV_PREFIX = "D";
    private static final XMLOutputFactory XML_OUTPUT = XMLOutputFactory.newFactory();
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ISO_UTC = DateTimeFormatter.ISO_INSTANT;
    private static final Pattern OPAQUE_TOKEN = Pattern.compile("opaquelocktoken:([a-zA-Z0-9-]+)");

    public record ResourceProp(
            String href,
            String displayName,
            boolean collection,
            Long contentLength,
            String contentType,
            String etag,
            Instant createdAt,
            Instant lastModified,
            ActiveLock lock
    ) {}

    public record ActiveLock(
            String token,
            String owner,
            long timeoutSeconds,
            String href
    ) {}

    private WebDavXml() {}

    /** Builds a {@code 207 Multi-Status} XML document for a {@code PROPFIND} response. */
    public static String multiStatus(List<ResourceProp> resources) {
        return writeDocument(w -> {
            w.writeStartElement(DAV_PREFIX, "multistatus", DAV_NS);
            w.writeNamespace(DAV_PREFIX, DAV_NS);
            for (ResourceProp r : resources) {
                w.writeStartElement(DAV_PREFIX, "response", DAV_NS);
                writeTextElement(w, "href", r.href());
                w.writeStartElement(DAV_PREFIX, "propstat", DAV_NS);
                w.writeStartElement(DAV_PREFIX, "prop", DAV_NS);
                if (r.displayName() != null) {
                    writeTextElement(w, "displayname", r.displayName());
                }
                // Windows WebClient must recognize dotted usernames as directories, even when empty.
                writeTextElement(w, "iscollection", r.collection() ? "1" : "0");
                w.writeStartElement("Z", "Win32FileAttributes", "urn:schemas-microsoft-com:");
                w.writeNamespace("Z", "urn:schemas-microsoft-com:");
                w.writeCharacters(r.collection() ? "00000010" : "00000020");
                w.writeEndElement();
                if (r.collection()) {
                    w.writeStartElement(DAV_PREFIX, "resourcetype", DAV_NS);
                    w.writeEmptyElement(DAV_PREFIX, "collection", DAV_NS);
                    w.writeEndElement();
                } else {
                    w.writeEmptyElement(DAV_PREFIX, "resourcetype", DAV_NS);
                    if (r.contentLength() != null) {
                        writeTextElement(w, "getcontentlength", String.valueOf(r.contentLength()));
                    }
                    if (r.contentType() != null) {
                        writeTextElement(w, "getcontenttype", r.contentType());
                    }
                    if (r.etag() != null) {
                        writeTextElement(w, "getetag", "\"" + r.etag() + "\"");
                    }
                }
                if (r.createdAt() != null) {
                    writeTextElement(w, "creationdate", ISO_UTC.format(r.createdAt()));
                }
                if (r.lastModified() != null) {
                    writeTextElement(w, "getlastmodified", RFC_1123.format(r.lastModified()));
                }
                w.writeStartElement(DAV_PREFIX, "supportedlock", DAV_NS);
                w.writeStartElement(DAV_PREFIX, "lockentry", DAV_NS);
                w.writeStartElement(DAV_PREFIX, "lockscope", DAV_NS);
                w.writeEmptyElement(DAV_PREFIX, "exclusive", DAV_NS);
                w.writeEndElement();
                w.writeStartElement(DAV_PREFIX, "locktype", DAV_NS);
                w.writeEmptyElement(DAV_PREFIX, "write", DAV_NS);
                w.writeEndElement();
                w.writeEndElement();
                w.writeEndElement();
                if (r.lock() != null) {
                    w.writeStartElement(DAV_PREFIX, "lockdiscovery", DAV_NS);
                    writeActiveLock(w, r.lock());
                    w.writeEndElement();
                } else {
                    w.writeEmptyElement(DAV_PREFIX, "lockdiscovery", DAV_NS);
                }
                w.writeEndElement(); // prop
                writeTextElement(w, "status", "HTTP/1.1 200 OK");
                w.writeEndElement(); // propstat
                w.writeEndElement(); // response
            }
            w.writeEndElement(); // multistatus
        });
    }

    /** Builds a {@code 200 OK} RFC 4918 {@code LOCK} response body. */
    public static String lockResponse(ActiveLock lock) {
        return writeDocument(w -> {
            w.writeStartElement(DAV_PREFIX, "prop", DAV_NS);
            w.writeNamespace(DAV_PREFIX, DAV_NS);
            w.writeStartElement(DAV_PREFIX, "lockdiscovery", DAV_NS);
            writeActiveLock(w, lock);
            w.writeEndElement();
            w.writeEndElement();
        });
    }

    /** Builds an acknowledged {@code 207 Multi-Status} response for Windows/Office {@code PROPPATCH} calls. */
    public static String proppatchOk(String href) {
        return writeDocument(w -> {
            w.writeStartElement(DAV_PREFIX, "multistatus", DAV_NS);
            w.writeNamespace(DAV_PREFIX, DAV_NS);
            w.writeStartElement(DAV_PREFIX, "response", DAV_NS);
            writeTextElement(w, "href", href);
            w.writeStartElement(DAV_PREFIX, "propstat", DAV_NS);
            w.writeEmptyElement(DAV_PREFIX, "prop", DAV_NS);
            writeTextElement(w, "status", "HTTP/1.1 200 OK");
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndElement();
        });
    }

    /** Builds an RFC 4918 error XML body (e.g., {@code propfind-finite-depth} on Depth: infinity). */
    public static String errorXml(String elementName) {
        return writeDocument(w -> {
            w.writeStartElement(DAV_PREFIX, "error", DAV_NS);
            w.writeNamespace(DAV_PREFIX, DAV_NS);
            w.writeEmptyElement(DAV_PREFIX, elementName, DAV_NS);
            w.writeEndElement();
        });
    }

    /** Percent-encodes each path segment per RFC 3986 (spaces as {@code %20}, UTF-8 Persian bytes encoded). */
    public static String encodeHref(String mountPrefix, List<String> segments, boolean trailingSlash) {
        StringBuilder sb = new StringBuilder(mountPrefix);
        if (!mountPrefix.endsWith("/")) {
            sb.append('/');
        }
        for (int i = 0; i < segments.size(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(encodeSegment(segments.get(i)));
        }
        if (trailingSlash && !segments.isEmpty()) {
            sb.append('/');
        }
        return sb.toString();
    }

    public static String encodeSegment(String segment) {
        return UriUtils.encodePathSegment(segment, StandardCharsets.UTF_8);
    }

    /** Extracts the lock UUID from a {@code Lock-Token} or {@code If} header, or null if absent. */
    public static String extractLockToken(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return null;
        }
        Matcher m = OPAQUE_TOKEN.matcher(headerValue);
        return m.find() ? m.group(1) : null;
    }

    /** Formats a lock UUID into the standard RFC 4918 {@code Lock-Token} header value. */
    public static String formatLockTokenHeader(String tokenUuid) {
        return "<opaquelocktoken:" + tokenUuid + ">";
    }

    // ------------------------------------------------------------------ StAX helpers

    @FunctionalInterface
    private interface XmlBody {
        void write(XMLStreamWriter writer) throws XMLStreamException;
    }

    private static String writeDocument(XmlBody body) {
        StringWriter out = new StringWriter(512);
        try {
            XMLStreamWriter w = XML_OUTPUT.createXMLStreamWriter(out);
            w.writeStartDocument("utf-8", "1.0");
            body.write(w);
            w.writeEndDocument();
            w.flush();
            w.close();
            return out.toString();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("failed to serialize WebDAV XML", e);
        }
    }

    private static void writeTextElement(XMLStreamWriter w, String localName, String value) throws XMLStreamException {
        w.writeStartElement(DAV_PREFIX, localName, DAV_NS);
        w.writeCharacters(value);
        w.writeEndElement();
    }

    private static void writeActiveLock(XMLStreamWriter w, ActiveLock lock) throws XMLStreamException {
        w.writeStartElement(DAV_PREFIX, "activelock", DAV_NS);
        w.writeStartElement(DAV_PREFIX, "locktype", DAV_NS);
        w.writeEmptyElement(DAV_PREFIX, "write", DAV_NS);
        w.writeEndElement();
        w.writeStartElement(DAV_PREFIX, "lockscope", DAV_NS);
        w.writeEmptyElement(DAV_PREFIX, "exclusive", DAV_NS);
        w.writeEndElement();
        writeTextElement(w, "depth", "0");
        if (lock.owner() != null) {
            writeTextElement(w, "owner", lock.owner());
        }
        writeTextElement(w, "timeout", "Second-" + Math.max(1, lock.timeoutSeconds()));
        w.writeStartElement(DAV_PREFIX, "locktoken", DAV_NS);
        writeTextElement(w, "href", "opaquelocktoken:" + lock.token());
        w.writeEndElement();
        if (lock.href() != null) {
            w.writeStartElement(DAV_PREFIX, "lockroot", DAV_NS);
            writeTextElement(w, "href", lock.href());
            w.writeEndElement();
        }
        w.writeEndElement();
    }
}
