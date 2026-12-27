package com.hnp.filemanagement.identity.otp;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The service that sends the codes, as a real one on this machine: what it was asked, and the answer it is told to give. */
final class FakeSender implements AutoCloseable {

    record Asked(String method, String header, String contentType, JsonNode body) {

        String code() {
            Matcher matcher = Pattern.compile("[0-9]{6}").matcher(body.get("content").stringValue());
            if (!matcher.find()) {
                throw new AssertionError("no code in the text");
            }
            return matcher.group();
        }
    }

    final List<Asked> asked = new CopyOnWriteArrayList<>();
    volatile int answer = 200;
    private final HttpServer server;

    FakeSender() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/send", exchange -> {
            asked.add(new Asked(exchange.getRequestMethod(), exchange.getRequestHeaders().getFirst("X-Api-Key"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    JsonMapper.builder().build().readTree(exchange.getRequestBody().readAllBytes())));
            byte[] said = "{\"ok\":true}".getBytes();
            if (answer == 302) {
                exchange.getResponseHeaders().add("Location", url());
            }
            exchange.sendResponseHeaders(answer, said.length);
            exchange.getResponseBody().write(said);
            exchange.close();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/send";
    }

    Asked last() {
        return asked.getLast();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
