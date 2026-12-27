package com.hnp.filemanagement.identity.otp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Hands one message to the service that sends it (roadmap 13.23): a {@code POST} of
 * {@code {"phone", "content", "email", "personelCode", "type": "opt"}} with the header an administrator set. Any
 * {@code 2xx} is "sent". Never throws for what the service or the network did, never follows a redirect, never sends one
 * twice - a second code is a second message on somebody's phone - and never logs the code, the text, the header's value
 * or anything the service answered but its status, since a service may well answer with what it was sent.
 */
@Component
public class OtpSender {

    private static final Logger logger = LoggerFactory.getLogger(OtpSender.class);

    /** The contract's, spelled so; the receiving service tells by it what the message is. */
    static final String TYPE = "opt";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Where to send, the header's value decrypted; both of the header null for none. */
    public record Target(String url, String headerName, String headerValue) {

        @Override
        public String toString() {
            return "Target[header=" + headerName + "]";
        }
    }

    /** Whom to, and what: a missing number or address goes as {@code null}. */
    public record Message(String phone, String email, String personelCode, String content) {

        @Override
        public String toString() {
            return "Message[]";
        }
    }

    /** Whether it was taken; if not, the status (null: no answer) and why, in a few words. */
    public record Outcome(boolean sent, Integer status, String error) {
    }

    private final HttpClient client;
    private final Duration timeout;

    public OtpSender(OtpProperties properties) {
        this.timeout = Duration.ofSeconds(properties.timeoutSeconds());
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(timeout)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public Outcome send(Target target, Message message) {
        Outcome outcome = post(target, message);
        if (!outcome.sent()) {
            logger.warn("one-time code not sent: {}", outcome.error());
        }
        return outcome;
    }

    private Outcome post(Target target, Message message) {
        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(requireAddress(target.url()))
                    .timeout(timeout)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json, */*")
                    .POST(HttpRequest.BodyPublishers.ofString(bodyOf(message), StandardCharsets.UTF_8));
            if (target.headerName() != null) {
                builder.setHeader(target.headerName(), target.headerValue());
            }
            request = builder.build();
        } catch (IllegalArgumentException e) {
            // Its message quotes the header's value.
            return new Outcome(false, null, "the address or the header cannot be sent");
        }
        try {
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            return status >= 200 && status < 300 ? new Outcome(true, status, null)
                    : new Outcome(false, status, "HTTP " + status);
        } catch (HttpTimeoutException e) {
            return new Outcome(false, null, "no answer within " + timeout.toSeconds() + " s");
        } catch (IOException e) {
            return new Outcome(false, null, "unreachable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(false, null, "interrupted: the application is stopping");
        }
    }

    static String bodyOf(Message message) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("phone", message.phone());
        body.put("content", message.content());
        body.put("email", message.email());
        body.put("personelCode", message.personelCode());
        body.put("type", TYPE);
        return JSON.writeValueAsString(body);
    }

    /** An {@code http} or {@code https} address with a host and nobody's name in it. */
    static URI requireAddress(String url) {
        URI uri = URI.create(url == null ? "" : url.strip());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || !(scheme.equals("http") || scheme.equals("https"))) {
            throw new IllegalArgumentException("not an http or https address");
        }
        return uri;
    }

    /** Whether this header can be sent at all: its name a token the client allows, its value one line. */
    static boolean sendable(String name, String value) {
        try {
            HttpRequest.newBuilder(URI.create("http://localhost/")).header(name, value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
