package com.hnp.filemanagement.shared.web.csp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nothing in a template that the content security policy would stop (roadmap 13.24). What it stops, it stops
 * in the browser only and with no error on the page - a button that does nothing - so it is held here.
 */
class CspTemplatesTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");
    private static final Path SCRIPTS = Path.of("src/main/resources/static/js");

    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    private static final Pattern HANDLER = Pattern.compile("[\\s\"'](?:th:)?on[a-z]+\\s*=\\s*[\"']");
    private static final Pattern SCRIPT = Pattern.compile("<script\\b[^>]*>");
    private static final Pattern SCRIPT_BODY = Pattern.compile("(<script\\b[^>]*>).*?</script>", Pattern.DOTALL);
    /** Alpine's own attributes: {@code x-…}, {@code x-bind:…}, {@code :…}, {@code @…}. */
    private static final Pattern ALPINE = Pattern.compile(
            "[\\s\"]((?:x-[a-z]+|@|:)[\\w.:-]*)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern QUOTED = Pattern.compile("'(?:[^'\\\\]|\\\\.)*'");
    /** What Alpine's CSP build does not understand. */
    private static final Pattern REFUSED = Pattern.compile(
            ";|=>|`|\\?\\.|\\.\\.\\.|\\+=|-=|\\b(?:typeof|new|if|return|function|await|window|document|location"
                    + "|navigator|setTimeout|Number|String|Math|JSON|Object|Array|fetch)\\b");
    private static final Pattern COMPONENT = Pattern.compile("x-data=\"\\s*([A-Za-z_$][\\w$]*)\\s*\\(");
    private static final Pattern REGISTERED = Pattern.compile("Alpine\\.data\\(\\s*[\"']([\\w$]+)[\"']");

    @Test
    @DisplayName("no onclick or any other handler attribute")
    void noHandlerAttribute() throws IOException {
        assertThat(found(HANDLER)).isEmpty();
    }

    @Test
    @DisplayName("a script written in a page carries the answer's nonce")
    void everyInlineScriptHasTheNonce() throws IOException {
        List<String> without = new ArrayList<>();
        for (Path template : templates()) {
            Matcher script = SCRIPT.matcher(markup(template));
            while (script.find()) {
                if (!script.group().contains("src=") && !script.group().contains("th:nonce=\"${cspNonce}\"")) {
                    without.add(template.getFileName() + ": " + script.group());
                }
            }
        }
        assertThat(without).isEmpty();
    }

    @Test
    @DisplayName("every Alpine expression is one its CSP build can evaluate")
    void everyExpressionIsUnderstood() throws IOException {
        List<String> refused = new ArrayList<>();
        int seen = 0;
        for (Path template : templates()) {
            Matcher attribute = ALPINE.matcher(withoutScripts(template));
            while (attribute.find()) {
                seen++;
                if (attribute.group(1).equals("x-html")
                        || REFUSED.matcher(QUOTED.matcher(attribute.group(2)).replaceAll("''")).find()) {
                    refused.add(template.getFileName() + ": " + attribute.group(1) + "=" + attribute.group(2));
                }
            }
        }
        assertThat(seen).as("expressions looked at").isGreaterThan(500);
        assertThat(refused).isEmpty();
    }

    @Test
    @DisplayName("a component a template names is registered: a global function is not found")
    void everyComponentIsRegistered() throws IOException {
        Set<String> registered = new TreeSet<>();
        Set<String> used = new TreeSet<>();
        for (Path template : templates()) {
            String text = Files.readString(template);
            REGISTERED.matcher(text).results().forEach(name -> registered.add(name.group(1)));
            COMPONENT.matcher(text).results().forEach(name -> used.add(name.group(1)));
        }
        try (var scripts = Files.list(SCRIPTS)) {
            for (Path script : scripts.toList()) {
                REGISTERED.matcher(Files.readString(script)).results().forEach(name -> registered.add(name.group(1)));
            }
        }
        // app.js registers its own from a list of names.
        Matcher list = Pattern.compile("\\[([^\\]]*)]\\.forEach\\(function \\(name\\) \\{\\s*window\\.Alpine\\.data")
                .matcher(Files.readString(SCRIPTS.resolve("app.js")));
        assertThat(list.find()).isTrue();
        Pattern.compile("\"(\\w+)\"").matcher(list.group(1)).results().forEach(name -> registered.add(name.group(1)));

        assertThat(used).hasSizeGreaterThan(8);
        assertThat(registered).containsAll(used);
    }

    private static List<String> found(Pattern pattern) throws IOException {
        List<String> found = new ArrayList<>();
        for (Path template : templates()) {
            pattern.matcher(withoutScripts(template)).results()
                    .forEach(match -> found.add(template.getFileName() + ": " + match.group().strip()));
        }
        return found;
    }

    private static String markup(Path template) throws IOException {
        return COMMENT.matcher(Files.readString(template)).replaceAll("");
    }

    private static String withoutScripts(Path template) throws IOException {
        return SCRIPT_BODY.matcher(markup(template)).replaceAll("$1</script>");
    }

    private static List<Path> templates() throws IOException {
        try (var files = Files.walk(TEMPLATES)) {
            return files.filter(path -> path.toString().endsWith(".html")).toList();
        }
    }
}
