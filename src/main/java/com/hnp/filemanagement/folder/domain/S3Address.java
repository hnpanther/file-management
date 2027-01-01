package com.hnp.filemanagement.folder.domain;

import java.util.List;
import java.util.Locale;

/**
 * The bucket and object key where an S3 client finds a file revision (roadmap 9.10, 13.27).
 *
 * <p>Single source of truth shared by the S3 API ({@code S3ObjectService}), webhook payloads
 * ({@code WebhookOutbox} / {@code WebhookPayloads}), and the file page ({@code FileService}):
 * the bucket is the top-level folder's name in lower case with {@code _} replaced by {@code -};
 * the key is the folder's {@code key_path} concatenated with {@code fileName + "." + extension}.
 * This is never {@code file_details.storage_key}, which is an internal physical storage key.
 */
public final class S3Address {

    private S3Address() {
    }

    /** Bucket and key prefix for a folder, computed once per file and combined with each revision's extension. */
    public record Location(String bucket, String keyPrefix) {

        /** The S3 object key for a revision of {@code fileName} (without extension) and {@code extension}. */
        public String keyFor(String fileName, String extension) {
            return objectKey(keyPrefix, fileName, extension);
        }
    }

    /** A top-level folder's name as its S3 bucket name: lower case, {@code _} as {@code -}. */
    public static String bucketName(String topLevelFolderName) {
        return topLevelFolderName.toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** An object's S3 key from its folder's {@code key_path}, file name (without extension), and extension. */
    public static String objectKey(String keyPath, String fileName, String extension) {
        String prefix = keyPath == null ? "" : keyPath;
        return prefix + fileName + "." + extension;
    }

    /**
     * Computes the bucket and key prefix for a folder from its ancestry (outermost top-level folder
     * first, the folder itself last) without issuing any extra queries. Returns {@code null} when
     * {@code ancestry} is empty.
     */
    public static Location ofAncestry(List<Folder> ancestry) {
        if (ancestry == null || ancestry.isEmpty()) {
            return null;
        }
        String bucket = bucketName(ancestry.getFirst().getName());
        String keyPrefix = ancestry.getLast().getKeyPath();
        return new Location(bucket, keyPrefix == null ? "" : keyPrefix);
    }
}
