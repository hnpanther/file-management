package com.hnp.filemanagement.shared.web.csp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * What the browsers say the policy stopped, one log line for each thing on each page, once an hour however
 * many people meet it. Anybody can send a report, so nothing in one is believed or repeated as it came: the
 * directive is a name, what was blocked is a word or a host, and a page is its path without its ids - a
 * share link's path holds its token. The sample of the script is never logged, it may be a person's text.
 */
@Component
public class CspReports {

    private static final Logger log = LoggerFactory.getLogger(CspReports.class);

    private static final Duration SAID_AGAIN = Duration.ofHours(1);
    /** So many different things in an hour; past it the rest are dropped until one is an hour old. */
    static final int MOST = 200;

    private final ObjectMapper mapper;
    private final Clock clock;
    private final Map<String, Instant> said = new LinkedHashMap<>();

    public CspReports(ObjectMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    /** @return the line logged, or empty when it was said already, or says nothing */
    public Optional<String> received(byte[] body) {
        Optional<String> line = lineOf(body).filter(this::isNew);
        line.ifPresent(said -> log.warn("content security policy: {}", said));
        return line;
    }

    private Optional<String> lineOf(byte[] body) {
        try {
            JsonNode report = mapper.readTree(body).path("csp-report");
            String directive = text(report, "effective-directive");
            if (directive.isEmpty()) {
                directive = text(report, "violated-directive").split(" ")[0];
            }
            if (!directive.matches("[a-z-]{3,40}")) {
                return Optional.empty();
            }
            return Optional.of(directive + " stopped " + blocked(text(report, "blocked-uri"))
                    + " on " + page(text(report, "document-uri"))
                    + " (" + page(text(report, "source-file")) + ":" + report.path("line-number").asInt(0) + ")");
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private synchronized boolean isNew(String line) {
        Instant now = clock.instant();
        said.values().removeIf(at -> at.plus(SAID_AGAIN).isBefore(now));
        if (said.containsKey(line) || said.size() >= MOST) {
            return false;
        }
        said.put(line, now);
        return true;
    }

    private static String text(JsonNode report, String name) {
        JsonNode value = report.path(name);
        return value.isString() ? value.stringValue() : "";
    }

    /** {@code inline}, {@code eval}, {@code data} - or the host of an address, never the address. */
    private static String blocked(String value) {
        if (value.matches("[a-z-]{1,30}")) {
            return value;
        }
        URI uri = uri(value);
        return uri == null || uri.getHost() == null || !uri.getHost().matches("[A-Za-z0-9.:\\[\\]-]{1,120}")
                ? "something" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
    }

    /** A path with only the words of it: a number, an id or a token is a {@code *}. */
    private static String page(String value) {
        URI uri = uri(value);
        if (uri == null || uri.getRawPath() == null || uri.getRawPath().isEmpty()) {
            return "-";
        }
        StringBuilder path = new StringBuilder();
        for (String part : uri.getRawPath().split("/")) {
            if (!part.isEmpty()) {
                path.append('/').append(part.matches("[a-z.-]{1,40}") ? part : "*");
            }
            if (path.length() > 150) {
                break;
            }
        }
        String shown = path.isEmpty() ? "/" : path.toString();
        return shown.startsWith("/share/") ? "/share/*" : shown;
    }

    private static URI uri(String value) {
        try {
            return value.isEmpty() ? null : URI.create(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
