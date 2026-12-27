package com.hnp.filemanagement.archive;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * The bounds of a folder's export as one ZIP. A folder above either of the first two is refused before anything is sent.
 *
 * @param maxSize  the bytes of its files together, before compression (2 GB)
 * @param maxFiles the files in it (5,000)
 * @param perUser  the exports one person, or one API key, may receive at once (2): each holds a request's thread and
 *                 compresses for as long as its receiver takes
 * @param maxConcurrent the exports in progress together, whoever receives them (16): each is one of the server's threads
 */
@Validated
@ConfigurationProperties(prefix = "filemanagement.folder-archive")
public record FolderArchiveProperties(DataSize maxSize, @Min(1) Integer maxFiles, @Min(1) Integer perUser,
                                      @Min(1) Integer maxConcurrent) {

    public FolderArchiveProperties {
        maxSize = maxSize == null ? DataSize.ofGigabytes(2) : maxSize;
        maxFiles = maxFiles == null ? 5_000 : maxFiles;
        perUser = perUser == null ? 2 : perUser;
        maxConcurrent = maxConcurrent == null ? 16 : maxConcurrent;
        if (maxSize.toBytes() < 1) {
            throw new IllegalArgumentException("filemanagement.folder-archive.max-size must be more than nothing, was " + maxSize);
        }
    }
}
