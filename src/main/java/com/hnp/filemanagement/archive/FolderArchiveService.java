package com.hnp.filemanagement.archive;

import org.springframework.transaction.annotation.Isolation;
import java.util.stream.IntStream;
import java.util.regex.Pattern;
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
// One moment of the database for all of it (issue 178): between two statements a folder below may be renamed or moved.
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class FolderArchiveService {

    private static final Pattern ENDS_IN_DOT_OR_SPACE = Pattern.compile("[. ]+$");
    private static final Pattern DEVICE = Pattern.compile("(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]) *(\\..*)?", Pattern.CASE_INSENSITIVE);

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
        if (folder.getKind() == FolderKind.ROOT || folder.getKind() == FolderKind.PROFILES) {
            // Nor the one folder everybody's personal folders are in.
            throw new InvalidDataException("this folder is not exported whole; name a folder below it", "archive.root");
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
        String above = folder.getKeyPath();
        // Of a folder readable itself nothing is left out - no need to look for what may not be read.
        boolean complete = access.canRead(folder.getPath()) || !repository.leavesOut(folder.getPath(), scope);
        Set<String> taken = new HashSet<>();
        if (!complete) {
            taken.add(FolderArchiveWriter.incompletePath(folder.getName()).toLowerCase(Locale.ROOT));
        }
        List<String> paths = rows.stream().map(row -> {
            if (!row.keyPath().startsWith(above)) {
                throw new IllegalStateException("folder id=" + row.folderId() + " is below folder id=" + folder.getId()
                        + " by its path and not by its key path");
            }
            return safePath(folder.getName() + "/" + row.keyPath().substring(above.length()) + row.fileName());
        }).toList();
        // The folders first: a file named as one of them could not be unpacked beside it.
        for (String path : paths) {
            for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                taken.add(path.substring(0, slash).toLowerCase(Locale.ROOT));
            }
        }
        List<FolderArchive.Entry> entries = IntStream.range(0, rows.size()).mapToObj(i -> entry(rows.get(i), paths.get(i), taken)).toList();
        return new FolderArchive(folder.getId(), folder.getName(), complete, entries);
    }

    private static FolderArchive.Entry entry(FolderArchiveRepository.Row row, String path, Set<String> taken) {
        return new FolderArchive.Entry(freeName(path, row.extension(), taken), row.storageKey(), row.size(), row.storedAt(), row.fileInfoId(), row.fileDetailsId(),
                row.fileName() + "." + row.extension(), row.version(), row.folderId());
    }

    /**
     * The names a person gave, as names every program that opens a ZIP can write: no part is {@code .} or {@code ..} -
     * which would be written outside the directory chosen - no character is one Windows refuses, none ends in a dot or a
     * space, which it drops, and none is a device's name ({@code CON}, {@code aux.txt}).
     */
    static String safePath(String path) {
        StringBuilder safe = new StringBuilder();
        for (String part : path.split("/")) {
            String name = part.replaceAll("[\\\\:*?\"<>|\\p{Cntrl}]", "_");
            name = ENDS_IN_DOT_OR_SPACE.matcher(name).replaceFirst("_");
            safe.append(safe.isEmpty() ? "" : "/").append(name.isEmpty() || DEVICE.matcher(name).matches() ? "_" + name : name);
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
