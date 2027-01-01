package com.hnp.filemanagement.folder.persistence;

import com.hnp.filemanagement.folder.domain.AccessShareSql;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderKind;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The folder tree (roadmap Phase 6; the structure itself since Phase 7 step 4).
 *
 * <p>Two access patterns dominate and shape everything here: one level of the tree by
 * {@code parent}, and <em>every descendant</em> of a set of folders, which folder-level access
 * control has to ask on every list and every search. The second is why {@code path} exists — it
 * turns that question into an indexed prefix scan.
 */
public interface FolderRepository extends JpaRepository<Folder, Integer> {

    interface ExplorerFolder {
        Folder getFolder();
        String getDocControlRootId();
        String getWordTemplateRootId();
    }

    /** Fetch the write restrictions with the level, without a settings lookup per page or child. */
    @Query("""
            SELECT f AS folder, dc.value AS docControlRootId, wt.value AS wordTemplateRootId FROM Folder f
            LEFT JOIN AppSetting dc ON dc.key = 'document-control.root-folder-id'
            LEFT JOIN AppSetting wt ON wt.key = 'word-template.root-folder-id'
            WHERE f.id = :id
            """)
    Optional<ExplorerFolder> findExplorerFolder(@Param("id") int id);

    /**
     * The single root. Declared as a list rather than an {@code Optional} because the schema cannot
     * enforce "only one row with a null parent" — a unique index treats nulls as distinct —
     * so the caller checks rather than trusting a query that would throw somewhere unhelpful. The recycle bin
     * has no parent either (roadmap 13.1) and is no root: it is outside the tree.
     */
    @Query("SELECT f FROM Folder f WHERE f.parent IS NULL AND f.kind = com.hnp.filemanagement.folder.domain.FolderKind.ROOT")
    List<Folder> findRoots();

    Optional<Folder> findByPath(String path);

    List<Folder> findByParentIdOrderByNameAsc(Integer parentId);

    /** Whether a folder holds any folder - never a reason to read its level. */
    boolean existsByParentId(Integer parentId);

    /** A sibling by name - the uniqueness check before a create or rename, case-insensitive like the column. */
    Optional<Folder> findByParentIdAndNameIgnoreCase(Integer parentId, String name);

    /**
     * The children of a folder whose names fold to this key ({@code SearchKey}): what a new or a
     * renamed folder's name is checked against, so that {@code گزارش‌ها} and {@code گزارشها} are one
     * name on either database (issue 86). A list, because rows written before the check compared
     * keys may already share one.
     */
    List<Folder> findByParentIdAndSearchName(Integer parentId, String searchName);

    /** One folder with its parent and its tag group loaded. */
    @Query("""
            SELECT f FROM Folder f
            LEFT JOIN FETCH f.parent
            LEFT JOIN FETCH f.tagGroup
            WHERE f.id = :id
            """)
    Optional<Folder> findByIdWithTagGroup(@Param("id") int id);

    /** How many top-level folders carry this group - what stands in the way of deleting it. */
    long countByTagGroupId(Integer tagGroupId);

    /** How many folders carry each tag group, in one query; a group with none has no row. */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.ChildCount(f.tagGroup.id, COUNT(f.id))
            FROM Folder f
            WHERE f.tagGroup IS NOT NULL
            GROUP BY f.tagGroup.id
            """)
    List<ChildCount> countFoldersPerTagGroup();

    /**
     * Folders found by id, or by a fragment of the name or the label - their folded keys, against
     * a term folded by {@code SearchKey.forSearch} (issue 86) - inside one subtree (the
     * root's own path covers everything). The root itself is never a hit. No folder access: for
     * the access tree of the role and key pages, which an administrator edits. A reader's search
     * is {@code FolderSearchRepository.visibleMatches}, access in the statement (issue 123).
     */
    @Query("""
            SELECT f FROM Folder f
            LEFT JOIN FETCH f.tagGroup
            WHERE f.kind <> com.hnp.filemanagement.folder.domain.FolderKind.ROOT
              AND f.path LIKE CONCAT(:pathPrefix, '%')
              AND ((:id IS NOT NULL AND f.id = :id)
               OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
               OR REPLACE(f.searchDisplayName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY f.depth ASC, f.name ASC, f.id ASC
            """)
    List<Folder> searchFolders(@Param("id") Integer id, @Param("term") String term,
                               @Param("pathPrefix") String pathPrefix, Pageable pageable);

    /** These folders, each with its tag group - the rows a search found, in one statement. */
    @Query("SELECT f FROM Folder f LEFT JOIN FETCH f.tagGroup WHERE f.id IN :ids")
    List<Folder> findAllWithTagGroupByIdIn(@Param("ids") Collection<Integer> ids);

    /** One folder with its parent, tag group and audit users loaded - the details pane. */
    @Query("""
            SELECT f FROM Folder f
            LEFT JOIN FETCH f.parent
            LEFT JOIN FETCH f.tagGroup
            LEFT JOIN FETCH f.createdBy
            LEFT JOIN FETCH f.updatedBy
            WHERE f.id = :id
            """)
    Optional<Folder> findByIdWithDetails(@Param("id") int id);

    /** The deepest level under a folder (its own included), for the depth limit on a move. */
    @Query("SELECT MAX(f.depth) FROM Folder f WHERE f.path LIKE CONCAT(:pathPrefix, '%')")
    Integer maxDepthUnder(@Param("pathPrefix") String pathPrefix);

    List<Folder> findByTagGroupId(Integer tagGroupId);

    /**
     * One page of a level of the tree (roadmap 12.4), each folder's tag group attached: the children
     * of one folder whose name or label holds the term (folded by {@code SearchKey.forSearch} and
     * escaped, {@code ''} for every child), in the order of {@code uq_folder_sibling_name} -
     * {@code upper(name)}, which no two siblings share - so the index walks the level in page order
     * and a page deep into twenty thousand siblings reads no more than it skips.
     */
    @Query(value = """
            SELECT f FROM Folder f
            LEFT JOIN FETCH f.tagGroup
            WHERE f.parent.id = :parentId
              AND (:term = ''
                   OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDisplayName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY UPPER(f.name) ASC, f.id ASC
            """,
            countQuery = """
            SELECT COUNT(f) FROM Folder f
            WHERE f.parent.id = :parentId
              AND (:term = ''
                   OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDisplayName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<Folder> findLevel(@Param("parentId") int parentId, @Param("term") String term, Pageable pageable);

    /**
     * {@link #findLevel} among these children only - the ones on the way to a grant, for a reader
     * who may walk through the folder but not read it ({@code FolderAccess.visibleChildIdsUnder}).
     * Must not be called with an empty set.
     */
    @Query(value = """
            SELECT f FROM Folder f
            LEFT JOIN FETCH f.tagGroup
            WHERE f.parent.id = :parentId AND f.id IN :ids
              AND (:term = ''
                   OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDisplayName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            ORDER BY UPPER(f.name) ASC, f.id ASC
            """,
            countQuery = """
            SELECT COUNT(f) FROM Folder f
            WHERE f.parent.id = :parentId AND f.id IN :ids
              AND (:term = ''
                   OR REPLACE(f.searchName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\'
                   OR REPLACE(f.searchDisplayName, ' ', '') LIKE CONCAT('%', :term, '%') ESCAPE '\\')
            """)
    Page<Folder> findLevelAmong(@Param("parentId") int parentId, @Param("ids") Collection<Integer> ids,
                                @Param("term") String term, Pageable pageable);

    /**
     * A folder's children that have no metadata yet, newest first (roadmap 12.3): the queue of what an
     * upload made and a person is still to describe - read off {@code ix_folder_undescribed}, a page
     * at a time. {@code all} for a reader who may read the folder; otherwise only {@code ids}, the
     * children on the way to a grant ({@code FolderAccess.visibleChildIdsUnder}), never empty.
     */
    @Query("""
            SELECT f FROM Folder f
            WHERE f.parent.id = :parentId AND f.metadata IS NULL
              AND (:all = TRUE OR f.id IN :ids)
            ORDER BY f.createdAt DESC, f.id DESC
            """)
    org.springframework.data.domain.Slice<Folder> findUndescribedChildren(@Param("parentId") int parentId,
                                                                          @Param("all") boolean all,
                                                                          @Param("ids") Collection<Integer> ids,
                                                                          Pageable pageable);

    /**
     * How many siblings sort before this folder in {@link #findLevel}'s order - its position in its
     * parent's level, so the page that holds it can be opened directly (a deep link, "show in the
     * tree"). Compared in SQL, as the listing sorts, rather than by an upper case Java computed.
     */
    @Query("""
            SELECT COUNT(f) FROM Folder f, Folder c
            WHERE c.id = :childId AND f.parent.id = c.parent.id
              AND (UPPER(f.name) < UPPER(c.name) OR (UPPER(f.name) = UPPER(c.name) AND f.id < c.id))
            """)
    long countSiblingsBefore(@Param("childId") int childId);

    /** {@link #countSiblingsBefore} among these siblings only ({@link #findLevelAmong}). */
    @Query("""
            SELECT COUNT(f) FROM Folder f, Folder c
            WHERE c.id = :childId AND f.parent.id = c.parent.id AND f.id IN :ids
              AND (UPPER(f.name) < UPPER(c.name) OR (UPPER(f.name) = UPPER(c.name) AND f.id < c.id))
            """)
    long countSiblingsBeforeAmong(@Param("childId") int childId, @Param("ids") Collection<Integer> ids);

    /**
     * How many child folders each of these folders has, in one query.
     *
     * <p>A parent with no children has no row here rather than a zero — {@code GROUP BY} cannot
     * invent one — so the caller treats a missing key as zero.
     */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.ChildCount(f.parent.id, COUNT(f.id))
            FROM Folder f
            WHERE f.parent.id IN :parentIds
            GROUP BY f.parent.id
            """)
    List<ChildCount> countChildFoldersByParent(@Param("parentIds") Collection<Integer> parentIds);

    Optional<Folder> findByKindAndOwnerUserId(FolderKind kind, Integer ownerUserId);

    /** The one folder of a kind - the root, or the Profiles folder. */
    Optional<Folder> findFirstByKind(FolderKind kind);

    long countByKind(FolderKind kind);

    /**
     * Rows whose derived columns disagree with the structure they are derived from — a folder whose
     * {@code path} is not its parent's path plus its own id, or whose {@code depth} is not one more
     * than its parent's.
     *
     * <p>{@code path} is denormalised, so something has to be able to say whether it still tells the
     * truth. This is that something: it is asserted empty by the reconciliation test on every build,
     * and it is what an administrator would run after any direct database surgery.
     */
    @Query("""
            SELECT f FROM Folder f
            WHERE f.parent IS NOT NULL
              AND (f.path <> CONCAT(f.parent.path, f.id, '/') OR f.depth <> f.parent.depth + 1)
            """)
    List<Folder> findRowsWhoseDerivedColumnsDisagree();

    /**
     * Folders whose {@code key_path} is not what their parent's and their name make it - {@code ""}
     * under the root, the parent's and the name and a slash elsewhere (V3.9). Empty is the only
     * acceptable answer; the reconciliation tests ask after every rename and move.
     */
    @Query("""
            SELECT f FROM Folder f
            WHERE (f.parent IS NULL AND f.keyPath <> '')
               OR (f.parent IS NOT NULL AND f.parent.kind = com.hnp.filemanagement.folder.domain.FolderKind.ROOT
                   AND f.keyPath <> '')
               OR (f.parent IS NOT NULL AND f.parent.kind <> com.hnp.filemanagement.folder.domain.FolderKind.ROOT
                   AND f.keyPath <> CONCAT(f.parent.keyPath, f.name, '/'))
            """)
    List<Folder> findRowsWhoseKeyPathDisagrees();

    /**
     * Sets every folder's key path to what the names above it make it, where it is not - as V3.9
     * first wrote them, in one statement, and touching no row that is right. What a start runs
     * ({@code KeyPathRepair}): a release before 2.12.0, run on this database after it - a rollback -
     * renames and moves without keeping them, and V3.9 does not run twice. From every folder of no parent: the root,
     * whose children are buckets of no key path, and the recycle bin (roadmap 13.1), whose are not.
     *
     * @return the number of folders set
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query(nativeQuery = true, value = """
            WITH RECURSIVE keyed (id, kind, key_path) AS (
                SELECT f.id, f.kind, CAST('' AS VARCHAR(4000))
                FROM folder f
                WHERE f.parent_id IS NULL
                UNION ALL
                SELECT c.id, c.kind, CAST(CASE WHEN k.kind = 'ROOT' THEN '' ELSE k.key_path || c.name || '/' END AS VARCHAR(4000))
                FROM folder c
                JOIN keyed k ON c.parent_id = k.id
            )
            UPDATE folder f SET key_path = keyed.key_path
            FROM keyed
            WHERE f.id = keyed.id AND f.key_path <> keyed.key_path
            """)
    int repairKeyPaths();

    /**
     * A folder's path as committed now, the folder held where it is until this transaction ends: a move or a delete
     * of it, or of a folder above it, waits; other files put into it do not. What puts a file into a folder asks it
     * last, so that no file lands in a folder that went to the recycle bin meanwhile (issue 167).
     */
    @Query(nativeQuery = true, value = "SELECT path FROM folder WHERE id = :id FOR SHARE")
    Optional<String> holdAndReadPath(@Param("id") int id);

    /**
     * A folder's path as committed now, its row held for a change to it - a label, a quota: a delete or a move of it
     * comes before or after, and a folder that went to the recycle bin meanwhile is seen there (issue 167).
     */
    @Query(nativeQuery = true, value = "SELECT path FROM folder WHERE id = :id FOR NO KEY UPDATE")
    Optional<String> lockAndReadPath(@Param("id") int id);

    /**
     * Holds a folder and every folder beneath it until this transaction ends, in the order of their ids: what puts a
     * file into one of them ({@link #holdAndReadPath}) is done before this answers, or waits and finds them where they
     * went. A delete and a move take it, with the class lock held, before they count, check or record the files -
     * what is decided is then what is moved (issue 167).
     *
     * @return the folders held
     */
    @Query(nativeQuery = true, value = """
            SELECT count(*) FROM (
                SELECT id FROM folder WHERE path LIKE :pathPrefix || '%' ORDER BY id FOR NO KEY UPDATE) held
            """)
    long lockSubtree(@Param("pathPrefix") String pathPrefix);

    /**
     * The folders whose {@code class_path} (roadmap Phase 14, V3.17) is not their parent's and their own class
     * after it - none, wherever only 2.17.0 and later have written. What a test asserts empty after anything
     * that makes or moves a folder or changes a class.
     */
    @Query(nativeQuery = true, value = """
            SELECT f.id FROM folder f
            LEFT JOIN folder p ON p.id = f.parent_id
            WHERE f.class_path <> COALESCE(p.class_path, '/') || COALESCE(f.class_id || '/', '')
            ORDER BY f.id
            """)
    List<Integer> findRowsWhoseClassPathDisagrees();

    /**
     * Sets every folder's class path to what the classes above it and its own make it, where it is not - in
     * one statement, touching no row that is right. What a start runs ({@code ClassPathRepair}): a release
     * before 2.17.0, run on this database after it - a rollback - makes and moves folders without keeping it.
     *
     * @return the number of folders set
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query(nativeQuery = true, value = """
            WITH RECURSIVE classed (id, class_path) AS (
                SELECT f.id, CAST('/' || COALESCE(f.class_id || '/', '') AS VARCHAR(1000))
                FROM folder f
                WHERE f.parent_id IS NULL
                UNION ALL
                SELECT c.id, CAST(k.class_path || COALESCE(c.class_id || '/', '') AS VARCHAR(1000))
                FROM folder c
                JOIN classed k ON c.parent_id = k.id
            )
            UPDATE folder f SET class_path = classed.class_path
            FROM classed
            WHERE f.id = classed.id AND f.class_path <> classed.class_path
            """)
    int repairClassPaths();

    /**
     * Rewrites the class path of a folder ({@code pathPrefix}, its own path) and of everything beneath it, from
     * the old prefix - its class path before, as the database holds it - to the new: a change of its class, or a
     * move. The only way a class path changes after a folder is made ({@code Folder#classPath}).
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE folder
            SET class_path = :newPrefix || substr(class_path, :oldLength + 1)
            WHERE path LIKE :pathPrefix || '%'
            """)
    int rewriteClassPaths(@Param("pathPrefix") String pathPrefix, @Param("newPrefix") String newPrefix,
                          @Param("oldLength") int oldLength);

    /**
     * Moves a subtree's paths, keys and depths in one statement - the folder at {@code oldPrefix} and everything beneath
     * it: a path from {@code oldPrefix} to {@code newPrefix}, a key path from its first {@code oldKeyLength} characters
     * to {@code newKeyPrefix}, a depth by {@code delta}. A move, a restore from the recycle bin. Its parent and the rest
     * of the folder's own row are the caller's, written first.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE folder
            SET path = :newPrefix || substr(path, :oldLength + 1),
                key_path = :newKeyPrefix || substr(key_path, :oldKeyLength + 1),
                depth = depth + :delta
            WHERE path LIKE :oldPrefix || '%'
            """)
    int rewriteSubtree(@Param("oldPrefix") String oldPrefix, @Param("newPrefix") String newPrefix,
                       @Param("oldLength") int oldLength, @Param("newKeyPrefix") String newKeyPrefix,
                       @Param("oldKeyLength") int oldKeyLength, @Param("delta") int delta);

    /** Takes the tag group from every folder strictly beneath this path: only a top-level folder carries one. */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE folder SET tag_group_id = NULL
            WHERE path LIKE :pathPrefix || '%' AND path <> :pathPrefix AND tag_group_id IS NOT NULL
            """)
    int clearTagGroupsBelow(@Param("pathPrefix") String pathPrefix);

    /** A folder's class path as the database holds it - not as an entity read earlier remembers it. */
    @Query(nativeQuery = true, value = "SELECT class_path FROM folder WHERE id = :id")
    String classPathOf(@Param("id") int id);

    /**
     * Rewrites the key path of every folder strictly beneath one ({@code pathPrefix}, its own path),
     * from the old prefix - its key path before - to the new: a rename or a move of it, in one
     * statement for any width of subtree. The folder's own row is the caller's to set; a statement
     * that also wrote it would race the entity the caller holds.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Folder f
            SET f.keyPath = CONCAT(:newPrefix, SUBSTRING(f.keyPath, :oldLength + 1))
            WHERE f.path LIKE CONCAT(:pathPrefix, '%') AND f.path <> :pathPrefix
            """)
    int rewriteKeyPathsBelow(@Param("pathPrefix") String pathPrefix, @Param("newPrefix") String newPrefix,
                             @Param("oldLength") int oldLength);

    /**
     * Every folder at or below a path prefix, shallowest first — the prefix scan {@code path} was
     * denormalised for. Pass a full path including its trailing slash ({@code /1/7/}); the trailing
     * slash is what stops it matching {@code /1/70/}.
     */
    @Query("""
            SELECT f FROM Folder f
            WHERE f.path LIKE CONCAT(:pathPrefix, '%')
            ORDER BY f.depth ASC
            """)
    List<Folder> findSubtree(@Param("pathPrefix") String pathPrefix);

    /** How many folders sit at or below a path prefix, the folder itself included. */
    @Query("SELECT COUNT(f) FROM Folder f WHERE f.path LIKE CONCAT(:pathPrefix, '%')")
    long countSubtree(@Param("pathPrefix") String pathPrefix);

    /**
     * Folders granted to this person directly, with what each one allows. Returns paths rather than
     * entities because that is all an access decision needs, and it keeps the per-request resolution
     * to two small queries.
     */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.GrantedPath(g.folder.path, g.permission)
            FROM UserFolderGrant g
            WHERE g.user.id = :userId AND g.folder.path NOT LIKE '/0/%'
            """)
    List<GrantedPath> findGrantsDirectly(@Param("userId") int userId);


    /**
     * The same, through any of this person's roles - their folder grants, and what their class grants cover
     * (roadmap Phase 14) as the paths a folder grant would name: each folder of the class within the grant's
     * scope (everywhere without one), and the scope folder itself when it lies beneath a folder of the class. A
     * folder is beneath one of these exactly when its class path holds the class and it lies within the scope -
     * the test the SQL asks ({@code GrantedFolderPath}). And a row of no path ({@code CLASS_GRANT}) for each class grant
     * held, whatever it covers: the statements of a reader without one stay as they were ({@code FolderReadScope}).
     * One statement, as before class grants: a request resolves its access in two. Nothing in the recycle bin
     * (roadmap 13.1): a deleted folder keeps its grants for a restore, and they cover nothing meanwhile.
     *
     * <p>In the same statement, what was given beside the grants (roadmap 13.25, {@code AccessShareSql}): each folder
     * ({@code SHARED_FOLDER}, read only), and the folder of each single file ({@code OPENED_FILE}) - once each, however
     * many files in it were given.
     */
    @Query(nativeQuery = true, value = """
            SELECT f.path AS path, rf.permission AS permission, 'FOLDER' AS kind
            FROM user_role ur
            JOIN role_folder rf ON rf.role_id = ur.role_id
            JOIN folder f ON f.id = rf.folder_id
            WHERE ur.user_id = :userId AND f.path NOT LIKE '/0/%'
            UNION ALL
            SELECT CAST(NULL AS VARCHAR(1000)), g.permission, 'CLASS_GRANT'
            FROM user_role ur
            JOIN role_class_grant g ON g.role_id = ur.role_id
            WHERE ur.user_id = :userId
            UNION ALL
            SELECT d.path, g.permission, 'CLASS'
            FROM user_role ur
            JOIN role_class_grant g ON g.role_id = ur.role_id
            JOIN folder d ON d.class_id = g.class_id
            LEFT JOIN folder s ON s.id = g.scope_folder_id
            WHERE ur.user_id = :userId AND d.path NOT LIKE '/0/%'
              AND (s.id IS NULL OR (d.path LIKE s.path || '%' AND s.path NOT LIKE '/0/%'))
            UNION ALL
            SELECT s.path, g.permission, 'CLASS'
            FROM user_role ur
            JOIN role_class_grant g ON g.role_id = ur.role_id
            JOIN folder s ON s.id = g.scope_folder_id
            WHERE ur.user_id = :userId AND s.class_path LIKE '%/' || g.class_id || '/%' AND s.path NOT LIKE '/0/%'
            UNION ALL
            SELECT DISTINCT f.path, 'READ', CASE WHEN s.folder_id IS NULL THEN 'OPENED_FILE' ELSE 'SHARED_FOLDER' END
            FROM (""" + AccessShareSql.REACHING + """
            ) s
            LEFT JOIN file_info fi ON fi.id = s.file_info_id
            JOIN folder f ON f.id = COALESCE(s.folder_id, fi.folder_id)
            WHERE s.user_id = :userId AND f.path NOT LIKE '/0/%'
            """)
    List<RoleGrantedPath> findGrantsThroughRolesAndShares(@Param("userId") int userId);

    /** Whether this file was given to this person by itself - to them, a role or a unit of theirs (roadmap 13.25). */
    @Query("SELECT COUNT(o) > 0 FROM OpenedFile o WHERE o.userId = :userId AND o.fileId = :fileId")
    boolean isOpenedTo(@Param("fileId") int fileId, @Param("userId") int userId);

    /** The folders granted to one API key, with what each one allows (roadmap 9.2). */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.GrantedPath(g.folder.path, g.permission)
            FROM ApiKeyFolderGrant g
            WHERE g.apiKey.id = :apiKeyId AND g.folder.path NOT LIKE '/0/%'
            """)
    List<GrantedPath> findGrantsOfApiKey(@Param("apiKeyId") int apiKeyId);

    /** The folders granted to a person directly, as rows — for showing what a grant points at. */
    @Query("SELECT g.folder FROM UserFolderGrant g WHERE g.user.id = :userId")
    List<Folder> findFoldersGrantedDirectly(@Param("userId") int userId);
}
