package com.hnp.filemanagement.file.persistence;

import com.hnp.filemanagement.folder.persistence.ChildCount;
import com.hnp.filemanagement.file.domain.FileInfo;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Files, as opposed to their versions — one row per logical file, with {@code FileDetails} holding
 * the revisions.
 *
 * <p>Four conventions run through this interface.
 *
 * <p><b>Fetching is explicit.</b> Every association on {@code FileInfo} is lazy, so a query says
 * what it needs. {@code JOIN FETCH} on the {@code @ManyToOne} side is free to paginate — it is one
 * row per file either way — which is why {@link #search} can fetch the whole folder chain and
 * still return a {@link Page}. Fetching the {@code fileDetailsList} collection cannot be paginated
 * in SQL, so the queries that do it return a single file.
 *
 * <p><b>JPQL, not native SQL.</b> The PostgreSQL migration has to change the dialect and nothing
 * else. The native query the project used to have — in the deleted {@code MainTagFileDAO} —
 * spelled a table {@code file_Info}, which MySQL on Windows accepted and PostgreSQL would not
 * have. The one native query left, {@link #findIdsWhoseTagsDisagreeWithTheFolders}, is plain
 * SQL-92 and says why it is native.
 *
 * <p><b>Text compares the same way on every database.</b> A search compares folded keys
 * ({@code SearchKey}, V2.16): {@code REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\'},
 * with the term folded by {@code SearchKey.forSearch} and escaped by {@code SearchTerms.escapeLike},
 * so that a {@code %} or a {@code _} typed stands for itself (issue 96) - so case, Persian and Arabic digits, the
 * half-space and the marks are all folded in Java, identically for the stored key and the term,
 * and the database compares plain text. The spaces are dropped on both sides, so a half-space, a
 * space and none all meet. MySQL's {@code unicode_ci} collation did part of this by itself and
 * PostgreSQL does none of it (issue 86); with the keys folded in Java, no collation has to.
 * Whether a folder already holds a name compares the keys too, spaces kept
 * ({@link #existsByFolderIdAndSearchName}). {@code REPLACE(x.searchName, ' ', '')} is also,
 * character for character, the expression of a trigram index on each searched column
 * ({@code V3.2}, issue 21), which is what lets PostgreSQL answer a {@code LIKE '%term%'} without
 * reading every row; write it any other way and the index is not used ({@code SearchIndexTest}).
 * The v2 API's lookup of an object by its key is exact but for case,
 * {@code UPPER(column) = UPPER(:name)}. Path prefixes are digits and slashes and stay as they are.
 *
 * <p><b>Reads that a converter will walk fetch the folder.</b> {@code FileMapper} goes
 * from a file to its folder and from there to every folder above it; the folder is fetched with
 * the file, and the chain above - of any depth since {@code V2.9} - is loaded for the whole page
 * in one query by {@code FolderService.ancestryOf}, off the materialised path. Without either, a
 * page of forty files is forty files plus a lazy load per level each.
 *
 * <p>Since Phase 7 step 4 a file's place is {@code folder_id} and nothing else; every query here
 * that names a place names a folder.
 */
public interface FileInfoRepository extends JpaRepository<FileInfo, Integer> {

    /**
     * One file with its revisions and its folder, by id - and the API keys that created them, which
     * the file page names (2.3.0).
     *
     * <p>{@code LEFT JOIN FETCH} on the revisions, not {@code JOIN FETCH}: an inner join drops a
     * file that has no versions, and this method is used on the delete path, where a file whose
     * last version has just gone still has to be found in order to be removed. The keys are
     * {@code LEFT} for the same reason: most rows were created by a person, with no key.
     */
    @Query("""
            SELECT DISTINCT f FROM FileInfo f
            LEFT JOIN FETCH f.createdByApiKey
            LEFT JOIN FETCH f.checkedOutBy
            LEFT JOIN FETCH f.fileDetailsList d
            LEFT JOIN FETCH d.createdByApiKey
            JOIN FETCH f.folder t
            WHERE f.id = :id
            """)
    Optional<FileInfo> findByIdAndFetchFileDetails(@Param("id") int id);

    /**
     * One file with its folder, creator, lock holder and API key, without loading its revisions collection - used by the
     * paged file page (issue 127) so a file with hundreds of revisions loads only one page of them.
     */
    @Query("""
            SELECT f FROM FileInfo f
            LEFT JOIN FETCH f.createdByApiKey
            LEFT JOIN FETCH f.checkedOutBy
            JOIN FETCH f.createdBy
            JOIN FETCH f.folder t
            WHERE f.id = :id
            """)
    Optional<FileInfo> findByIdWithFolderAndCreator(@Param("id") int id);

    /** The files of a page, each with its folder - what its reader's access and its place are read from. */
    @Query("SELECT f FROM FileInfo f JOIN FETCH f.createdBy JOIN FETCH f.folder WHERE f.id IN :ids")
    List<FileInfo> findByIdsWithFolderAndCreator(@Param("ids") Collection<Integer> ids);

    /** The file with this name in this folder, with its revisions; the name compared without case. */
    @Query("""
            SELECT DISTINCT f FROM FileInfo f
            LEFT JOIN FETCH f.fileDetailsList
            JOIN FETCH f.folder t
            WHERE t.id = :folderId AND UPPER(f.fileName) = UPPER(:name)
            """)
    Optional<FileInfo> findByFolderIdAndFileNameWithDetails(@Param("folderId") int folderId, @Param("name") String name);

    /**
     * The file list page with no search, for a reader of everything - everything but the recycle bin (roadmap
     * 13.1), as every list for that reader leaves it out by its path: one query, one row per file, its folder attached. The
     * folders above it are loaded for the page as a batch by {@code FolderService.ancestryOf},
     * since a chain of any depth cannot be fetch-joined.
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE t.path NOT LIKE '/0/%'
            """,
            countQuery = "SELECT COUNT(f) FROM FileInfo f WHERE f.folder.path NOT LIKE '/0/%'")
    Page<FileInfo> findPageWithFolder(Pageable pageable);

    /**
     * The file list page, searched: the files whose name or description holds the term, and the
     * files anywhere under a folder whose name or label holds it (never the root's).
     *
     * <p>Written as a {@code UNION} of the ids each of those finds, not as one {@code WHERE} with
     * {@code OR}: each arm is then a trigram index scan ({@code V3.2}, issue 21), and PostgreSQL
     * reads only the files that match. The same condition as an {@code OR} with an {@code EXISTS}
     * over the folders above each file - what this was until 2.2.0 - reads every file and, for
     * each, every folder: 73 seconds for 200,000 files, 5 milliseconds as it is written here.
     *
     * <p>For an empty term the caller uses {@link #findPageWithFolder}; here it would match every
     * row the slow way. {@code null} matches nothing - the empty string is what means "all", and
     * PostgreSQL cannot type a {@code null} in {@code LIKE CONCAT(...)} where no column sits beside
     * it (issue 87).
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE t.path NOT LIKE '/0/%'
              AND f.searchHidden = false
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            WHERE f.folder.path NOT LIKE '/0/%'
              AND f.searchHidden = false
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """)
    Page<FileInfo> search(@Param("search") String search, Pageable pageable);

    /**
     * The list page restricted to what one person or one key may read - the same search, the same
     * fetch plan, a different filter. Folder access pushed into the query rather than applied to
     * the rows afterwards (roadmap 6.6): filtering the fetched page in Java would leave a pager
     * counting rows the person cannot see. Asked against the grants themselves
     * ({@code GrantedFolderPath}, roadmap 12.4), never as a list of folder ids - a grant over more
     * than 65,535 folders made that a statement PostgreSQL refuses.
     *
     * @param userId   the reader, or 0 for a key ({@code FolderReadScope})
     * @param apiKeyId the key, or 0 for a person
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE f.searchHidden = false
              AND EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND t.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, t.classPath) > 0)
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder t
            WHERE f.searchHidden = false
              AND EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND t.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, t.classPath) > 0)
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """)
    Page<FileInfo> searchReadable(@Param("search") String search, @Param("userId") int userId,
                                  @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /**
     * {@link #searchReadable} for a person some single files were given to as well ({@code OpenedFile}, roadmap 13.25). A statement
     * of its own: the reader of folders alone keeps the one that was measured for them.
     *
     * <p>The two ways in are a union of ids, never {@code EXISTS (...) OR f.id IN (...)}: PostgreSQL makes no join of a
     * condition under an {@code OR}, and read every grant again for each file - over eight seconds for a person given a
     * hundred files, in an installation of a hundred thousand ({@code AccessShareScaleTest}).
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE f.searchHidden = false
              AND f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder t
            WHERE f.searchHidden = false
              AND f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
              AND f.id IN (SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE REPLACE(g.searchDescription, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                           UNION
                           SELECT g.id FROM FileInfo g
                           WHERE g.folder.id IN (SELECT d.id FROM Folder d, Folder a
                                                 WHERE a.depth > 0 AND a.path NOT LIKE '/0/%' AND d.path LIKE CONCAT(a.path, '%')
                                                   AND (REPLACE(a.searchName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\'
                                                        OR REPLACE(a.searchDisplayName, ' ', '') LIKE CONCAT('%', :search, '%') ESCAPE '\\')))
            """)
    Page<FileInfo> searchReadableOrOpened(@Param("search") String search, @Param("userId") int userId,
                                  @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /** {@link #findPageWithFolder} restricted to what one person or one key may read ({@link #searchReadable}). */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND t.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, t.classPath) > 0)
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder t
            WHERE EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND t.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, t.classPath) > 0)
            """)
    Page<FileInfo> findPageReadable(@Param("userId") int userId, @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /** {@link #findPageReadable} for a person some single files were given to as well ({@link #searchReadableOrOpened}). */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder t
            WHERE f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder t
            WHERE f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
            """)
    Page<FileInfo> findPageReadableOrOpened(@Param("userId") int userId, @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /**
     * Tree "find a file" search — see issue 73: two nodes at different depths of the same category
     * can carry the identical label, so a label alone cannot find a file or say where it lives. This
     * matches by exact id (when the query parses as one) or a fragment of the name/description, and
     * fetches the file's folder; the branch the tree opens on the way to the hit is read off the
     * folder's path.
     */
    @Query("""
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder d
            WHERE d.path NOT LIKE '/0/%'
              AND f.searchHidden = false
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY CASE WHEN :id IS NOT NULL AND f.id = :id THEN 0 ELSE 1 END ASC, f.createdAt DESC, f.id DESC
            """)
    List<FileInfo> searchForTree(@Param("id") Integer id, @Param("term") String term, Pageable pageable);

    long countByFolderId(int folderId);

    /** Every file under a folder, itself included - the details pane's total. */
    @Query("SELECT COUNT(f) FROM FileInfo f WHERE f.folder.path LIKE CONCAT(:pathPrefix, '%')")
    long countBySubtree(@Param("pathPrefix") String pathPrefix);

    /** The ids of every file under a folder, itself included - what a tree delete removes one by one. */
    @Query("SELECT f.id FROM FileInfo f WHERE f.folder.path LIKE CONCAT(:pathPrefix, '%') ORDER BY f.id")
    List<Integer> findIdsBySubtree(@Param("pathPrefix") String pathPrefix);

    /**
     * Recomputes the denormalised {@code lastVersion} from the revisions that exist, as one
     * statement. Both flags matter: the pending removal of a version has to reach the database
     * before the subquery runs, and the entity in the persistence context has to be reloaded
     * afterwards or it would still show the old number.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE FileInfo f
            SET f.lastVersion = COALESCE((SELECT MAX(fd.version) FROM FileDetails fd WHERE fd.fileInfo = f), 0)
            WHERE f.id = :fileInfoId
            """)
    int recalculateLastVersion(@Param("fileInfoId") int fileInfoId);

    // ------------------------------------------------------------------ by folder

    /** Every file in a set of folders — what the v2 listing is made of. */
    @Query("SELECT f FROM FileInfo f WHERE f.folder.id IN :folderIds")
    List<FileInfo> findByFolderIdIn(@Param("folderIds") Collection<Integer> folderIds);

    /**
     * The file with this name in this folder, without its revisions - the v2 API's lookup of an
     * object by its key. Without case, as {@code uq_file_info_name_per_folder} compares (issue 86).
     */
    @Query("SELECT f FROM FileInfo f WHERE f.folder.id = :folderId AND UPPER(f.fileName) = UPPER(:name)")
    Optional<FileInfo> findByFolderIdAndFileName(@Param("folderId") int folderId, @Param("name") String name);

    /**
     * Whether a folder already holds a file whose name folds to this key ({@code SearchKey}) - the
     * duplicate check on upload and on a move: {@code گزارش‌ها} and {@code گزارشها}, or {@code ۱۴۰۳}
     * and {@code 1403}, are one name, on MySQL and PostgreSQL alike (issue 86). Checked by the
     * service; the unique constraint on the name itself is the guarantee against a race.
     */
    boolean existsByFolderIdAndSearchName(int folderId, String searchName);

    /** Whether a folder holds any file - the S3 surface deletes an empty folder only. */
    boolean existsByFolderId(int folderId);

    /**
     * The file a folder holds under a name that folds to this key - the S3 surface's "a title
     * already there is a new version" (roadmap 9.10.5), compared exactly as the duplicate check
     * above compares, so a name it would refuse as a duplicate is found here as the same file.
     */
    @Query("SELECT f FROM FileInfo f LEFT JOIN FETCH f.fileDetailsList WHERE f.folder.id = :folderId AND f.searchName = :searchName")
    Optional<FileInfo> findByFolderIdAndSearchNameWithDetails(@Param("folderId") int folderId,
                                                              @Param("searchName") String searchName);

    /** The number of the file a client named by its external id ({@code external_id}, V2.16). */
    @Query("SELECT f.id FROM FileInfo f WHERE f.externalId = :externalId")
    Optional<Integer> findIdByExternalId(@Param("externalId") String externalId);


    /**
     * Every file beneath a folder with its folder and its tags, in one statement - what a rename, a move or a restore
     * re-tags ({@code TagMirrorService.retagFilesUnder}).
     */
    @Query("SELECT DISTINCT f FROM FileInfo f JOIN FETCH f.folder d LEFT JOIN FETCH f.tags WHERE d.path LIKE CONCAT(:pathPrefix, '%')")
    List<FileInfo> findBySubtreeWithFolderAndTags(@Param("pathPrefix") String pathPrefix);

    /** Every file beneath a folder, by its materialised path - what a rename re-tags. */
    @Query("SELECT f FROM FileInfo f JOIN f.folder d WHERE d.path LIKE CONCAT(:pathPrefix, '%')")
    List<FileInfo> findBySubtree(@Param("pathPrefix") String pathPrefix);

    /** The files directly in a folder, one page at a time — what the explorer lists. */
    Page<FileInfo> findByFolderId(int folderId, Pageable pageable);

    /**
     * {@link #findByFolderId} narrowed to the files whose name or description holds a term - the
     * explorer's and the tree's filter of one level (roadmap 12.4), folded and escaped as every
     * search is. Not for an empty term: the caller lists the folder then.
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            WHERE f.folder.id = :folderId
              AND (REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            WHERE f.folder.id = :folderId
              AND (REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<FileInfo> findInFolderMatching(@Param("folderId") int folderId, @Param("term") String term, Pageable pageable);

    /** How many files {@link #findInFolderMatching} finds, without reading them. */
    @Query("""
            SELECT COUNT(f) FROM FileInfo f
            WHERE f.folder.id = :folderId
              AND (REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    long countInFolderMatching(@Param("folderId") int folderId, @Param("term") String term);

    /**
     * The files of one folder that were given to this person one by one (roadmap 13.25) - all that a folder they may not
     * read lists for them.
     *
     * @param term as {@link #findInFolderMatching} takes it, or {@code ''} for every one of them
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            WHERE f.id IN (SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId AND o.folderId = :folderId)
              AND (:term = '' OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            WHERE f.id IN (SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId AND o.folderId = :folderId)
              AND (:term = '' OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<FileInfo> findOpenedInFolder(@Param("folderId") int folderId, @Param("userId") int userId,
                                      @Param("term") String term, Pageable pageable);

    /** {@link #countInFolderSortedBefore} among the files {@link #findOpenedInFolder} lists. */
    @Query("""
            SELECT COUNT(f) FROM FileInfo f
            WHERE f.fileName < :fileName
              AND f.id IN (SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId AND o.folderId = :folderId)
            """)
    long countOpenedInFolderSortedBefore(@Param("folderId") int folderId, @Param("userId") int userId,
                                         @Param("fileName") String fileName);

    /**
     * How many files in a folder sort before this name: the file's position in the explorer's
     * listing of that folder, which is ordered by {@code fileName} ascending. The comparison and the
     * sort go through the same collation on either database, and a name is unique in its folder,
     * so there are no ties and the position is exact - no page has to be read to find it.
     */
    @Query("SELECT COUNT(f) FROM FileInfo f WHERE f.folder.id = :folderId AND f.fileName < :fileName")
    long countInFolderSortedBefore(@Param("folderId") int folderId, @Param("fileName") String fileName);

    /** How many files each of these folders holds directly — one grouped query for a whole level. */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.ChildCount(fi.folder.id, COUNT(fi.id))
            FROM FileInfo fi
            WHERE fi.folder.id IN :folderIds
            GROUP BY fi.folder.id
            """)
    List<ChildCount> countFilesByFolder(@Param("folderIds") Collection<Integer> folderIds);

    /**
     * The explorer's search, by id or by a fragment of the name or description, inside one subtree
     * - the root's own path covers everything. An exact id match always sorts first (issue 129),
     * the rest in the page request's order ({@code FileOrder}).
     */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY CASE WHEN :id IS NOT NULL AND f.id = :id THEN 0 ELSE 1 END ASC
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<FileInfo> searchFilesUnder(@Param("id") Integer id, @Param("term") String term,
                                    @Param("pathPrefix") String pathPrefix, Pageable pageable);

    /** The same search, also restricted to what one person or one key may read ({@link #searchReadable}). */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND d.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, d.classPath) > 0)
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY CASE WHEN :id IS NOT NULL AND f.id = :id THEN 0 ELSE 1 END ASC
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND EXISTS (SELECT 1 FROM GrantedFolderPath gr
                          WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND d.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, d.classPath) > 0)
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<FileInfo> searchFilesUnderReadable(@Param("id") Integer id, @Param("term") String term,
                                            @Param("pathPrefix") String pathPrefix, @Param("userId") int userId,
                                            @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /** {@link #searchFilesUnderReadable} for a person some single files were given to as well ({@link #searchReadableOrOpened}). */
    @Query(value = """
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY CASE WHEN :id IS NOT NULL AND f.id = :id THEN 0 ELSE 1 END ASC
            """,
            countQuery = """
            SELECT COUNT(f) FROM FileInfo f
            JOIN f.folder d
            WHERE d.path LIKE CONCAT(:pathPrefix, '%')
              AND f.searchHidden = false
              AND f.id IN (SELECT r.id FROM FileInfo r JOIN r.folder rf, GrantedFolderPath gr
                           WHERE gr.userId = :userId AND gr.apiKeyId = :apiKeyId AND rf.path LIKE CONCAT(gr.path, '%') AND LOCATE(gr.classKey, rf.classPath) > 0
                           UNION
                           SELECT o.fileId FROM OpenedFile o WHERE o.userId = :userId)
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDescription, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<FileInfo> searchFilesUnderReadableOrOpened(@Param("id") Integer id, @Param("term") String term,
                                            @Param("pathPrefix") String pathPrefix, @Param("userId") int userId,
                                            @Param("apiKeyId") int apiKeyId, Pageable pageable);

    /**
     * The files whose tags are not exactly the ones their folder chain says: a tag missing, a tag
     * too many, or a tag from the wrong group. Empty is the only acceptable answer, and
     * {@code FileServiceTest} and {@code FolderServiceTest} ask after every upload, rename and
     * move they make. Native, because the comparison is between two counts and a set membership,
     * which JPQL expresses badly. The chain is every folder whose path is a prefix of the file's
     * folder's path, the root left out; the group is the top-level folder's.
     *
     * <p>Names are compared through {@code UPPER} on both sides, as {@code TagMirrorService} looks
     * a tag up (issue 86). The SQL is otherwise SQL-92 - {@code CONCAT}, subselects, no
     * MySQL-only syntax - so the same text runs on PostgreSQL (roadmap 3.3). Not the files in the recycle bin
     * (roadmap 13.1): their tags are left as they were in the tree, and a restore derives them again.
     */
    @Query(value = """
            SELECT fi.id
            FROM file_info fi
                JOIN folder t ON t.id = fi.folder_id
                JOIN folder top ON top.depth = 1 AND t.path LIKE CONCAT(top.path, '%')
            WHERE t.path NOT LIKE '/0/%' AND (top.tag_group_id IS NULL
               OR (SELECT COUNT(*) FROM file_tag ft WHERE ft.file_info_id = fi.id)
                  <> (SELECT COUNT(DISTINCT tg.id) FROM tag tg
                      WHERE tg.group_id = top.tag_group_id
                        AND UPPER(tg.name) IN (SELECT UPPER(a.name) FROM folder a WHERE a.depth > 0 AND t.path LIKE CONCAT(a.path, '%')))
               OR EXISTS (SELECT 1 FROM file_tag ft JOIN tag tg ON tg.id = ft.tag_id
                          WHERE ft.file_info_id = fi.id
                            AND (tg.group_id <> top.tag_group_id
                                 OR UPPER(tg.name) NOT IN (SELECT UPPER(a.name) FROM folder a WHERE a.depth > 0 AND t.path LIKE CONCAT(a.path, '%')))))
            """, nativeQuery = true)
    List<Integer> findIdsWhoseTagsDisagreeWithTheFolders();

    /**
     * Locks a file's row for the rest of the transaction and answers its folder's path as committed now - what a
     * delete or a restore asks first (roadmap 13.1), so that two of them on one file are one after the other and the
     * second sees where the first left it, whatever this transaction read before. A statement, not a refresh with a
     * lock: Hibernate 7 fails refreshing a file whose revisions are loaded.
     */
    default Optional<String> lockAndReadFolderPath(int id) {
        return lockRowForDelete(id).flatMap(this::folderPathOf);
    }

    /**
     * The same for a <em>change</em> - a description, a state, a move, a new version (issue 163): what the change
     * then reads is the file as the last one left it, and a file deleted meanwhile is seen in the bin instead of
     * being written back to its folder. A weaker lock than a delete's: it waits for, and holds up, only other
     * changes and deletes of this file - not a row that merely names it, as the record of a download does.
     */
    default Optional<String> lockForChange(int id) {
        return lockRowForChange(id).flatMap(this::folderPathOf);
    }

    // The row alone, and its folder's path in a statement after: joined in one, a file moved while this waited was
    // matched against the folder it had left, and not found at all.
    @Query(nativeQuery = true, value = "SELECT folder_id FROM file_info WHERE id = :id FOR UPDATE")
    Optional<Integer> lockRowForDelete(@Param("id") int id);

    @Query(nativeQuery = true, value = "SELECT folder_id FROM file_info WHERE id = :id FOR NO KEY UPDATE")
    Optional<Integer> lockRowForChange(@Param("id") int id);

    @Query(nativeQuery = true, value = "SELECT path FROM folder WHERE id = :folderId")
    Optional<String> folderPathOf(@Param("folderId") int folderId);

    /** The file {@link #findByFolderIdAndSearchNameWithDetails} finds, its number alone - to lock it before it is read. */
    @Query("SELECT f.id FROM FileInfo f WHERE f.folder.id = :folderId AND f.searchName = :searchName")
    Optional<Integer> findIdByFolderIdAndSearchName(@Param("folderId") int folderId, @Param("searchName") String searchName);

    /** These files, each with its folder - what a folder's delete records in each file's history, in one statement. */
    @Query("SELECT f FROM FileInfo f JOIN FETCH f.folder WHERE f.id IN :ids")
    List<FileInfo> findAllWithFolderByIdIn(@Param("ids") Collection<Integer> ids);

    /**
     * Which of these files still exist - one query for a page of download records (2.7.0), or of the history: a file
     * in the recycle bin (roadmap 13.1) is not linked either, its page answering nobody.
     */
    @Query("SELECT f.id FROM FileInfo f WHERE f.id IN :ids AND f.folder.path NOT LIKE '/0/%'")
    List<Integer> findExistingIds(@Param("ids") Collection<Integer> ids);

    /** One file with its folder and current check-out holder fetched (roadmap 13.4). */
    @Query("""
            SELECT f FROM FileInfo f
            JOIN FETCH f.folder
            LEFT JOIN FETCH f.checkedOutBy
            WHERE f.id = :id
            """)
    Optional<FileInfo> findByIdWithFolderAndLock(@Param("id") int id);

    /** Files whose check-out lock has expired and should be swept (roadmap 13.4). */
    @Query("""
            SELECT f.id FROM FileInfo f
            WHERE f.checkedOutBy IS NOT NULL
              AND f.checkedOutExpiresAt IS NOT NULL
              AND f.checkedOutExpiresAt <= :now
            ORDER BY f.checkedOutExpiresAt ASC
            """)
    List<Integer> findExpiredLockIds(@Param("now") Instant now, Pageable pageable);

    /** Any file under {@code pathPrefix} actively checked out by someone other than {@code principalId} (roadmap 13.4). */
    @Query("""
            SELECT f FROM FileInfo f
            JOIN FETCH f.checkedOutBy u
            WHERE f.folder.path LIKE CONCAT(:pathPrefix, '%')
              AND f.checkedOutBy IS NOT NULL
              AND u.id <> :principalId
              AND (f.checkedOutExpiresAt IS NULL OR f.checkedOutExpiresAt > :now)
            """)
    List<FileInfo> findActivelyLockedByOtherUnder(@Param("pathPrefix") String pathPrefix,
                                                  @Param("principalId") int principalId,
                                                  @Param("now") Instant now,
                                                  Pageable pageable);

    /** Takes the check-out off every file at or beneath a folder - one that goes to the recycle bin. */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE file_info SET checked_out_by = NULL, checked_out_at = NULL, checked_out_expires_at = NULL, lock_token = NULL, lock_reason = NULL
            WHERE checked_out_by IS NOT NULL AND folder_id IN (SELECT id FROM folder WHERE path LIKE :pathPrefix || '%')
            """)
    int clearLocksUnder(@Param("pathPrefix") String pathPrefix);
}
