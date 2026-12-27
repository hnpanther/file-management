package com.hnp.filemanagement.archive;

import java.util.concurrent.Semaphore;
import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.web.ContentDispositions;
import com.hnp.filemanagement.file.web.DownloadAudit;
import com.hnp.filemanagement.identity.security.ActingApiKey;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * Answers a request with a folder's export, for the page and for the API alike: one of a person's few at a time, its
 * headers, its bytes, and each file in the record of downloads ({@link DownloadChannel#ARCHIVE}).
 *
 * <p>The length is not known before the last byte, so none is sent. What tells the receiver that it has everything is
 * the end of the response itself: after a failure half way it never comes ({@link ArchiveInterruptedException}).
 */
@Component
public class FolderArchiveResponder {

    /** {@code false} when some files were left out because the caller may not read them. */
    public static final String COMPLETE_HEADER = "X-Archive-Complete";
    /** How many files are in it - the note of an incomplete one not counted. */
    public static final String FILES_HEADER = "X-Archive-Files";

    private static final Logger logger = LoggerFactory.getLogger(FolderArchiveResponder.class);

    private final FolderArchiveWriter writer;
    private final DownloadAudit downloadAudit;
    private final FolderArchiveProperties properties;
    /** Exports in progress, by who receives them. */
    private final ConcurrentMap<String, Integer> receiving = new ConcurrentHashMap<>();

    private final Semaphore inProgress;

    public FolderArchiveResponder(FolderArchiveWriter writer, DownloadAudit downloadAudit, FolderArchiveProperties properties) {
        this.writer = writer;
        this.downloadAudit = downloadAudit;
        this.properties = properties;
        this.inProgress = new Semaphore(properties.maxConcurrent());
    }

    /** @param settled the export, asked for once there is room for it: a refusal costs no query */
    public void send(Supplier<FolderArchive> settled, int principalId, HttpMethod method, HttpServletResponse response) {
        Integer apiKeyId = ActingApiKey.currentId();
        String receiver = apiKeyId != null ? "key " + apiKeyId : "user " + principalId;
        begin(receiver);
        try {
            if (!inProgress.tryAcquire()) {
                throw new TooManyArchivesException(properties.maxConcurrent(), true);
            }
            try {
                answer(settled, method, response);
            } finally {
                inProgress.release();
            }
        } finally {
            receiving.computeIfPresent(receiver, (who, n) -> n == 1 ? null : n - 1);
        }
    }

    private void answer(Supplier<FolderArchive> settled, HttpMethod method, HttpServletResponse response) {
        FolderArchive archive = settled.get();
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDispositions.attachment(archive.folderName() + ".zip"));
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "default-src 'none'");
        response.setHeader(COMPLETE_HEADER, String.valueOf(archive.complete()));
        response.setHeader(FILES_HEADER, String.valueOf(archive.entries().size()));
        if (HttpMethod.HEAD.equals(method)) {
            return;
        }
        stream(archive, response);
    }

    private void stream(FolderArchive archive, HttpServletResponse response) {
        try {
            writer.write(archive, response.getOutputStream(), this::record);
            response.flushBuffer();
        } catch (AsyncRequestNotUsableException e) {
            // The receiver hung up: nobody to answer.
            logger.info("the export of folder id={} was given up by its receiver", archive.folderId());
        } catch (IOException | RuntimeException e) {
            if (response.isCommitted()) {
                logger.error("the export of folder id={} failed half way; its connection is cut", archive.folderId(), e);
                throw new ArchiveInterruptedException("the export of folder id=" + archive.folderId() + " failed half way");
            }
            // Nothing has left yet: an answer like any other, without the ZIP's headers.
            response.reset();
            if (e instanceof RuntimeException refusal) {
                throw refusal;
            }
            throw new java.io.UncheckedIOException((IOException) e);
        }
    }

    private void begin(String receiver) {
        receiving.compute(receiver, (who, n) -> {
            int now = n == null ? 0 : n;
            if (now >= properties.perUser()) {
                throw new TooManyArchivesException(properties.perUser(), false);
            }
            return now + 1;
        });
    }

    private void record(FolderArchive.Entry file) {
        FileDownloadDTO download = new FileDownloadDTO();
        download.setFileInfoId(file.fileInfoId());
        download.setFileDetailsId(file.fileDetailsId());
        download.setFileName(file.fileName());
        download.setVersion(file.version());
        download.setFolderId(file.folderId());
        downloadAudit.servedWhole(download, DownloadChannel.ARCHIVE);
    }
}
