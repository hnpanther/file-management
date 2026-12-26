package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.s3api.S3ObjectService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Settles what a folder's export holds ({@link FolderArchive}), and refuses one that is too large or empty - all of it
 * before a byte is sent. {@link FolderArchiveWriter} then sends it, outside any transaction.
 */
@Service
@Transactional(readOnly = true)
public class FolderArchiveService {

    private final FolderAccessService folderAccessService;
    private final S3ObjectService s3ObjectService;
    private final FolderArchiveRepository repository;
    private final FolderArchiveProperties properties;

    public FolderArchiveService(FolderAccessService folderAccessService, S3ObjectService s3ObjectService,
                                FolderArchiveRepository repository, FolderArchiveProperties properties) {
        this.folderAccessService = folderAccessService;
        this.s3ObjectService = s3ObjectService;
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * The export of a folder by its id: its files and those of every folder below it that this person - or this
     * request's API key - may read. A folder they do not even see is refused.
     */
    public FolderArchive of(int folderId, int principalId) {
        Folder folder = folderAccessService.requireFolder(folderId);
        FolderAccessService.requireOutsideBin(folder);
        FolderAccess access = folderAccessService.accessFor(principalId);
        if (!folderAccessService.visibleInExplorer(access, folder)) {
            throw new AccessDeniedException("no access to folder id=" + folderId);
        }
        return of(folder, access, principalId);
    }

    /**
     * The export of a folder named as an S3 client names it - {@code bucket/folder/folder/}, with or without
     * {@code s3://} before it and the last {@code /}. One that does not exist and one the caller does not see are the
     * same 404.
     */
    public FolderArchive of(String path, int principalId) {
        if (path == null || path.isBlank()) {
            throw new InvalidDataException("path is required: bucket/folder/.../, as S3 names it");
        }
        Folder folder;
        try {
            folder = s3ObjectService.folderAt(path, principalId);
        } catch (S3ObjectService.NotFound e) {
            throw new ResourceNotFoundException("no folder at path '" + path + "'; it is bucket/folder/.../, as S3 names it");
        }
        return of(folder, folderAccessService.accessFor(principalId), principalId);
    }

    private FolderArchive of(Folder folder, FolderAccess access, int principalId) {
        if (folder.getKind() == FolderKind.ROOT) {
            throw new InvalidDataException("the root is not exported whole; name a folder below it", "archive.root");
        }
        FolderReadScope scope = folderAccessService.readScope(access, principalId);
        int most = properties.maxFiles();
        List<FolderArchiveRepository.Row> rows = new ArrayList<>(repository.readable(folder.getPath(), scope, most + 1));
        if (rows.size() > most) {
            throw new InvalidDataException("the folder holds more than the " + most
                    + " files one export may; export the folders below it one by one", "archive.tooManyFiles", most);
        }
        long limit = properties.maxSize().toBytes();
        long size = rows.stream().mapToLong(FolderArchiveRepository.Row::size).sum();
        if (size > limit) {
            throw new InvalidDataException("the folder's files are " + megabytes(size) + " MB together, more than the "
                    + megabytes(limit) + " MB one export may be; export the folders below it one by one",
                    "archive.tooLarge", megabytes(size), megabytes(limit));
        }
        if (rows.isEmpty()) {
            throw new InvalidDataException("the folder holds no file you may read", "archive.empty");
        }
        rows.sort(Comparator.comparing(FolderArchiveRepository.Row::keyPath).thenComparing(FolderArchiveRepository.Row::fileName)
                .thenComparing(FolderArchiveRepository.Row::extension));

        // A top-level folder's own name is in no key path: the key path is what is below the bucket.
        int above = folder.getKeyPath().length();
        Set<String> taken = new HashSet<>();
        taken.add(FolderArchiveWriter.incompletePath(folder.getName()).toLowerCase(Locale.ROOT));
        List<FolderArchive.Entry> entries = rows.stream().map(row -> new FolderArchive.Entry(
                freeName(safePath(folder.getName() + "/" + row.keyPath().substring(above) + row.fileName()), row.extension(), taken),
                row.storageKey(), row.size(), row.storedAt(), row.fileInfoId(), row.fileDetailsId(),
                row.fileName() + "." + row.extension(), row.version(), row.folderId())).toList();
        return new FolderArchive(folder.getId(), folder.getName(), !repository.leavesOut(folder.getPath(), scope), entries);
    }

    /**
     * The names a person gave, as names every program that opens a ZIP can write: no part is {@code .} or {@code ..} -
     * which would be written outside the directory chosen - and no character is one Windows refuses.
     */
    static String safePath(String path) {
        StringBuilder safe = new StringBuilder();
        for (String part : path.split("/")) {
            String name = part.replaceAll("[\\\\:*?\"<>|\\p{Cntrl}]", "_");
            safe.append(safe.isEmpty() ? "" : "/").append(name.matches("\\.*") ? "_" + name : name);
        }
        return safe.toString();
    }

    /** {@code path.extension}, or {@code path (2).extension} when that is taken - compared without case, as Windows does. */
    private static String freeName(String path, String extension, Set<String> taken) {
        String name = path + "." + extension;
        for (int n = 2; !taken.add(name.toLowerCase(Locale.ROOT)); n++) {
            name = path + " (" + n + ")." + extension;
        }
        return name;
    }

    /** Rounded up, so that what is just above the limit never reads as equal to it. */
    private static long megabytes(long bytes) {
        return Math.ceilDiv(bytes, 1024L * 1024L);
    }
}
