package com.hnp.filemanagement.s3api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Keeps a client waiting while its answer is made (issue 148): putting the parts of 5 GiB together
 * takes most of a minute, and an SDK that hears nothing for 30 seconds sends the completion again -
 * to an upload that has ended, so it is told {@code NoSuchUpload} of a file that was stored.
 *
 * <p>As S3 itself does: work that outlasts the interval is answered {@code 200} with the XML
 * declaration, then a line feed every interval, and what became of it - the result or an
 * {@code <Error>} - follows as the document's one element. The SDKs read the {@code <Error>} of such
 * an answer. Work that ends sooner is answered as anything else, with its own status and headers.
 *
 * <p>The work stays on the request's thread; only the line feeds are written from another, and none
 * once {@link #close} has returned. A client that has gone away does not stop the work.
 */
final class S3KeepAlive implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(S3KeepAlive.class);
    private static final String BEGUN = S3KeepAlive.class.getName() + ".begun";

    private final HttpServletRequest request;
    private final HttpServletResponse response;
    private final CountDownLatch ended = new CountDownLatch(1);
    private final Thread beats;

    private S3KeepAlive(HttpServletRequest request, HttpServletResponse response, Duration interval) {
        this.request = request;
        this.response = response;
        this.beats = Thread.ofVirtual().name("s3-keep-alive").start(() -> beat(interval));
    }

    static S3KeepAlive during(HttpServletRequest request, HttpServletResponse response, Duration interval) {
        return new S3KeepAlive(request, response, interval);
    }

    private void beat(Duration interval) {
        try {
            while (!ended.await(interval.toMillis(), TimeUnit.MILLISECONDS)) {
                if (request.getAttribute(BEGUN) == null) {
                    request.setAttribute(BEGUN, Boolean.TRUE);
                    response.setStatus(HttpServletResponse.SC_OK);
                    response.setContentType("application/xml");
                    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    // nginx would hold the line feeds back until it had a buffer of them.
                    response.setHeader("X-Accel-Buffering", "no");
                    response.getOutputStream().write(S3Xml.DECLARATION.getBytes(StandardCharsets.UTF_8));
                }
                response.getOutputStream().write('\n');
                response.flushBuffer();
            }
        } catch (IOException e) {
            logger.info("s3: the client left before its answer: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Ends the line feeds, and waits for one being written: from here on the answer is the request's thread's alone. */
    @Override
    public void close() {
        ended.countDown();
        boolean interrupted = false;
        while (true) {
            try {
                beats.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Whether the answer has begun already, as a {@code 200}: what follows is its element and nothing else. */
    static boolean begun(HttpServletRequest request) {
        return request.getAttribute(BEGUN) != null;
    }

    /** The document to write now: whole, or without the declaration that was sent before it. */
    static String rest(HttpServletRequest request, String document) {
        return begun(request) && document.startsWith(S3Xml.DECLARATION) ? document.substring(S3Xml.DECLARATION.length()) : document;
    }
}
