package com.hnp.filemanagement.folder.domain;

import com.hnp.filemanagement.trash.TrashEntryRepository;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * The quota a folder may carry ({@code folder.quota_bytes}, {@code V2.11}, roadmap 10.4): a cap
 * on the total size of every revision of every file anywhere beneath it.
 *
 * <p><b>Where it is asked.</b> Before anything is inserted, on every path that adds bytes under a
 * folder: a new file, a new version, a new format, a file moved in, a folder moved in. Every
 * folder on the way up from the target - the target itself included, the root excluded - that
 * carries a quota must have room for what is coming: {@code used + incoming <= quota}. A move
 * <em>within</em> a quota's subtree adds nothing to it, so a quota folder the source already sits
 * under is skipped; a move out never asks.
 *
 * <p><b>Usage is computed, not kept.</b> {@code SUM(file_details.file_size)} over the subtree,
 * each time. A maintained counter would have to follow every upload, delete, move and format
 * change and be right after every one of them, and a counter that has drifted is worse than a
 * query that is slower; the index on {@code folder.path} is what the sum runs over.
 *
 * <p><b>Two at once</b> (issue 166). Each of two uploads finds room for itself alone. So an upload, asked before its bytes
 * are written, is asked again after ({@link #requireStillRoom}) with the quota held: one after the other, and the second
 * counts the first. Held for the last moment of an upload, not while its bytes are written. A move holds it from its check.
 */
@Service
public class FolderQuotaService {

    private static final Logger logger = LoggerFactory.getLogger(FolderQuotaService.class);

    private final FolderRepository folderRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final TrashEntryRepository trashEntryRepository;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    /** The first half of the advisory lock's key, the quota folder's id the second. */
    private static final int LOCK = 0x46_4D_51_55; // "FMQU"

    public FolderQuotaService(FolderRepository folderRepository, FileDetailsRepository fileDetailsRepository,
                              TrashEntryRepository trashEntryRepository, JdbcTemplate jdbc,
                              EntityManager entityManager) {
        this.folderRepository = folderRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.trashEntryRepository = trashEntryRepository;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
    }

    /**
     * The bytes stored beneath a folder, itself included - and those deleted from beneath it that are in the recycle
     * bin (roadmap 13.1): they are still on the disk until purged, and a delete must not be a way round a quota.
     */
    public long usageOf(Folder folder) {
        return fileDetailsRepository.sumSizeUnder(folder.getPath()) + inBin(folder);
    }

    /**
     * The same of a folder that is in the bin itself, about to come back: what was deleted from beneath it earlier is
     * found by the path it had in the tree.
     */
    long usageOfBinned(Folder folder, String pathInTree) {
        return fileDetailsRepository.sumSizeUnder(folder.getPath()) + trashEntryRepository.bytesFrom(pathInTree);
    }

    /** The bytes deleted from beneath a folder that are in the recycle bin - the part of {@link #usageOf} a purge frees. */
    public long inBin(Folder folder) {
        return trashEntryRepository.bytesFrom(folder.getPath());
    }

    /**
     * Refuses the bytes if any quota above the target has no room for them.
     *
     * @param target        the folder the bytes are going into
     * @param incomingBytes how many
     * @throws QuotaExceededException 409, naming the folder, its quota, its usage and the size
     */
    public void requireRoom(Folder target, long incomingBytes) {
        requireRoom(target, incomingBytes, null);
    }

    /**
     * Asked again of an upload once its rows and bytes are written, each quota above held until the transaction ends:
     * the usage has the upload in it, and every upload that ended before. Ancestors are refreshed so a folder moved
     * under a quota or a quota added/lowered while bytes were streaming is enforced (issue 191).
     */
    public void requireStillRoom(Folder target, long uploadedBytes) {
        if (uploadedBytes <= 0) {
            return;
        }
        List<Folder> ancestors = folderRepository.findAllById(FolderService.idsIn(target.getPath()));
        for (Folder ancestor : ancestors) {
            entityManager.refresh(ancestor);
        }
        List<Folder> quotaFolders = ancestors.stream()
                .filter(folder -> folder.getQuotaBytes() != null)
                .sorted((a, b) -> Integer.compare(b.getDepth(), a.getDepth()))
                .toList();
        hold(quotaFolders);
        for (Folder quotaFolder : quotaFolders) {
            entityManager.refresh(quotaFolder);
            Long quota = quotaFolder.getQuotaBytes();
            if (quota == null) {
                continue;
            }
            long used = usageOf(quotaFolder);
            if (used > quota) {
                logger.info("quota refused after the upload: folder={} quota={} used with it={} uploaded={}",
                        quotaFolder.getId(), quota, used, uploadedBytes);
                throw new QuotaExceededException(quotaFolder, quota, used - uploadedBytes, uploadedBytes);
            }
        }
    }

    /** In the order of their ids, so that two that hold several do not wait for each other. */
    private void hold(List<Folder> quotaFolders) {
        quotaFolders.stream().map(Folder::getId).sorted().forEach(id ->
                jdbc.query("SELECT pg_advisory_xact_lock(?, ?)", rs -> null, LOCK, id));
    }

    /**
     * The same, for a move: a quota folder the source already sits under gains nothing.
     *
     * @param sourcePath the path of the file's folder, or of the folder being moved; null for an upload
     */
    public void requireRoom(Folder target, long incomingBytes, String sourcePath) {
        if (incomingBytes <= 0) {
            return;
        }
        List<Folder> quotaFolders = quotaFoldersAbove(target).stream()
                .filter(folder -> sourcePath == null || !sourcePath.startsWith(folder.getPath())).toList();
        if (sourcePath != null) {
            hold(quotaFolders);
        }
        for (Folder quotaFolder : quotaFolders) {
            long quota = quotaFolder.getQuotaBytes();
            long used = usageOf(quotaFolder);
            if (used + incomingBytes > quota) {
                logger.info("quota refused: folder={} quota={} used={} incoming={}",
                        quotaFolder.getId(), quota, used, incomingBytes);
                throw new QuotaExceededException(quotaFolder, quota, used, incomingBytes);
            }
        }
    }

    /**
     * The folders on the way up from the target that carry a quota, the target included, nearest
     * first. One query over the path's ids; the root never carries one.
     */
    List<Folder> quotaFoldersAbove(Folder target) {
        List<Integer> ids = FolderService.idsIn(target.getPath());
        return folderRepository.findAllById(ids).stream()
                .filter(folder -> folder.getQuotaBytes() != null)
                .sorted((a, b) -> Integer.compare(b.getDepth(), a.getDepth()))
                .toList();
    }
}
