package com.hnp.filemanagement.identity.persistence;

import com.hnp.filemanagement.identity.domain.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Users, local and Active Directory alike — {@code loginType} says which, and an AD user still has
 * a row here so that roles and history have something to point at.
 *
 * <p>Two things to know before adding a query:
 *
 * <ul>
 *   <li><b>{@code roles} is lazy.</b> Anything that needs the authority graph must fetch it, which
 *       is what {@link #findByUsernameWithRolesAndPermissions} exists for. Everything else — list
 *       pages, duplicate checks — must not, or every row drags its roles and their permissions
 *       along.</li>
 *   <li><b>Names compare without case, and say so.</b> A username is looked up with
 *       {@code IgnoreCase} or {@code UPPER(...)} on both sides, and searched the same way; MySQL's
 *       {@code unicode_ci} collation made a bare {@code =} case-insensitive, PostgreSQL's does not
 *       (issue 86).</li>
 *   <li><b>Every query here is JPQL or derived, never native SQL.</b> The PostgreSQL migration in
 *       Phase 3 has to change the dialect and nothing else; a native query would have to be
 *       rewritten - the table is {@code app_user} since V2.14 because {@code user} is a reserved
 *       word there.</li>
 * </ul>
 */
public interface UserRepository extends JpaRepository<User, Integer> {

    /** Whether the name is taken - compared without case, as a unique username is (issue 86). */
    boolean existsByUsernameIgnoreCase(String username);

    boolean existsByPersonelCode(Integer personelCode);

    boolean existsByNationalCode(String nationalCode);

    boolean existsByPhoneNumber(String phoneNumber);

    /** Whether the address is taken - without case, as {@code uq_user_email} has it. */
    boolean existsByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCaseAndIdNot(String email, Integer id);

    /** How many accounts are asked for a one-time code (roadmap 13.23). */
    long countByOtpEnabledTrueAndEnabled(int enabled);

    // The same four, leaving one account out: what an edit asks, since the account being edited
    // holds its own values and must not count as the duplicate of itself (issue 88).

    boolean existsByUsernameIgnoreCaseAndIdNot(String username, Integer id);

    boolean existsByPersonelCodeAndIdNot(Integer personelCode, Integer id);

    boolean existsByNationalCodeAndIdNot(String nationalCode, Integer id);

    boolean existsByPhoneNumberAndIdNot(String phoneNumber, Integer id);

    Optional<User> findByUsernameIgnoreCase(String username);

    /**
     * The login path: the user plus every authority they hold, in one query.
     *
     * <p>Without the fetch joins this was three round trips — user, then roles, then the
     * permissions of each role — on every single sign-in. Fetching both levels is only legal
     * because {@code roles} and {@code permissions} are mapped as {@link java.util.Set}; two
     * {@code List}-mapped collections in one query is Hibernate's {@code MultipleBagFetchException}.
     *
     * <p>The name is compared without case: {@code admin} signs in to {@code Admin}. MySQL's
     * collation did that by itself; PostgreSQL compares exactly, so the query says it (issue 86).
     */
    @Query("""
            SELECT DISTINCT u FROM User u
            LEFT JOIN FETCH u.roles r
            LEFT JOIN FETCH r.permissions
            WHERE UPPER(u.username) = UPPER(:username)
            """)
    Optional<User> findByUsernameWithRolesAndPermissions(@Param("username") String username);

    /** A user with their roles, for the pages that render role names but not permissions. */
    @Query("""
            SELECT DISTINCT u FROM User u
            LEFT JOIN FETCH u.roles
            WHERE u.id = :id
            """)
    Optional<User> findByIdWithRoles(@Param("id") int id);

    /** Everybody who holds this role, with their roles - what a role's holders are given a copy by. */
    @Query("""
            SELECT DISTINCT u FROM User u
            LEFT JOIN FETCH u.roles
            WHERE u.id IN (SELECT h.id FROM User h JOIN h.roles r WHERE r.id = :roleId)
            """)
    List<User> findHoldersOfRole(@Param("roleId") int roleId);

    /** Who holds this role and not the named one - whose sessions end when it loses a permission. */
    @Query("""
            SELECT DISTINCT u.id FROM User u JOIN u.roles r
            WHERE r.id = :roleId
              AND u.id NOT IN (SELECT a.id FROM User a JOIN a.roles ar WHERE UPPER(ar.roleName) = UPPER(:without))
            ORDER BY u.id
            """)
    List<Integer> findHolderIdsOfRoleWithout(@Param("roleId") int roleId, @Param("without") String without);

    /**
     * How many enabled accounts other than this one hold the named role - what keeps the last
     * enabled administrator from being disabled or demoted (issue 91).
     */
    @Query("""
            SELECT COUNT(DISTINCT u) FROM User u JOIN u.roles r
            WHERE UPPER(r.roleName) = UPPER(:roleName) AND u.enabled = 1 AND u.id <> :userId
            """)
    long countEnabledHoldersOfRoleOtherThan(@Param("roleName") String roleName, @Param("userId") int userId);

    @Query("""
            SELECT DISTINCT u.id FROM User u JOIN u.roles r
            WHERE UPPER(r.roleName) = UPPER(:roleName) AND u.enabled = 1 ORDER BY u.id
            """)
    List<Integer> findEnabledHoldersOfRole(@Param("roleName") String roleName);

    List<User> findByEnabledOrderByUsernameAsc(int enabled);

    List<User> findByEnabledAndOrgUnitIdOrderByUsernameAsc(int enabled, Integer orgUnitId);

    /** Whether an account holds the named role - without loading the account, its roles or their permissions. */
    @Query("""
            SELECT COUNT(u) > 0 FROM User u JOIN u.roles r
            WHERE u.id = :userId AND UPPER(r.roleName) = UPPER(:roleName)
            """)
    boolean holdsRole(@Param("userId") int userId, @Param("roleName") String roleName);

    /**
     * Pooled task recipients must hold the permission explicitly and must not be administrators.
     * Single query without lazy graph traversal so Hibernate L1 cache state cannot miss permissions.
     */
    @Query("""
            SELECT DISTINCT u.id FROM User u
            JOIN u.roles r JOIN r.permissions p
            WHERE u.enabled = 1 AND p.permissionName = :permission
              AND NOT EXISTS (
                  SELECT a.id FROM User a JOIN a.roles ar LEFT JOIN ar.permissions ap
                  WHERE a.id = u.id AND (UPPER(ar.roleName) = UPPER(:adminRole)
                    OR ap.permissionName = com.hnp.filemanagement.identity.domain.PermissionEnum.ADMIN))
            ORDER BY u.id ASC
            """)
    List<Integer> findActiveUserIdsWithPermission(@Param("permission") com.hnp.filemanagement.identity.domain.PermissionEnum permission,
                                                  @Param("adminRole") String adminRole);

    /** Everybody who may do this, the administrators too: who is told of what the application watches (roadmap 13.8). */
    @Query("""
            SELECT DISTINCT u.id FROM User u JOIN u.roles r JOIN r.permissions p
            WHERE u.enabled = 1 AND (p.permissionName = :permission
              OR p.permissionName = com.hnp.filemanagement.identity.domain.PermissionEnum.ADMIN)
            ORDER BY u.id ASC
            """)
    List<Integer> findActiveUserIdsWithPermissionOrAdmin(@Param("permission") com.hnp.filemanagement.identity.domain.PermissionEnum permission);

    /** Whether {@code userId} holds {@code permission} or the ADMIN role/authority. */
    @Query("""
            SELECT COUNT(DISTINCT u.id) > 0 FROM User u
            JOIN u.roles r
            LEFT JOIN r.permissions p
            WHERE u.id = :userId
              AND (UPPER(r.roleName) = UPPER(:adminRole)
                   OR p.permissionName = :permission
                   OR p.permissionName = com.hnp.filemanagement.identity.domain.PermissionEnum.ADMIN)
            """)
    boolean userHasPermission(@Param("userId") int userId,
                              @Param("permission") com.hnp.filemanagement.identity.domain.PermissionEnum permission,
                              @Param("adminRole") String adminRole);

    /**
     * The user list page. {@code search} matches the username or the full name, and
     * {@code searchNumber} the id or the personnel code. An empty box is the empty string and a
     * null number, and each matches everything. The text is never {@code null}: PostgreSQL cannot
     * type a null bound into {@code LIKE CONCAT(...)}, and here it finds nothing
     * ({@code SearchTerms.blankToEmpty}, issue 87). The number may be null - its comparison with
     * the id types it.
     *
     * <p>This returns a {@link Page}. It used to be two methods — one for the rows, one for the
     * count — with the same {@code WHERE} clause written out twice, which is one edit away from
     * a pager that disagrees with its own list.
     */
    @Query("""
            SELECT u FROM User u
            WHERE ((:searchNumber) IS NULL OR u.id = (:searchNumber) OR u.personelCode = (:searchNumber))
              AND (:search = ''
                   OR UPPER(u.username) LIKE UPPER(CONCAT('%', (:search), '%')) ESCAPE '\\'
                   OR UPPER(CONCAT(u.firstName, ' ', u.lastName)) LIKE UPPER(CONCAT('%', (:search), '%')) ESCAPE '\\')
            """)
    Page<User> search(@Param("searchNumber") Integer searchNumber, @Param("search") String search, Pageable pageable);

    /**
     * The accounts these names belong to, each once, with whether it holds the named role - for the
     * locked-sign-ins page (roadmap 12.1): one statement for a page of names. {@code upperNames}
     * are the names upper-cased, compared with {@code UPPER(username)}, which is unique and
     * indexed. An account holds a role once, so the join adds no row.
     */
    @Query("""
            SELECT new com.hnp.filemanagement.identity.persistence.SignInAccount(u.id, u.username, u.enabled, r.id)
            FROM User u LEFT JOIN u.roles r ON UPPER(r.roleName) = UPPER(:roleName)
            WHERE UPPER(u.username) IN :upperNames
            """)
    List<SignInAccount> findSignInAccounts(@Param("upperNames") Collection<String> upperNames,
                                           @Param("roleName") String roleName);

    /**
     * The accounts these ids belong to, each once, with whether it holds the named role - for the page of
     * who is signed in (2.16.0): one statement for the page's sessions.
     */
    @Query("""
            SELECT new com.hnp.filemanagement.identity.persistence.OnlineAccount(u.id, u.username, u.firstName, u.lastName,
                   u.enabled, r.id)
            FROM User u LEFT JOIN u.roles r ON UPPER(r.roleName) = UPPER(:roleName)
            WHERE u.id IN :ids
            """)
    List<OnlineAccount> findOnlineAccounts(@Param("ids") Collection<Integer> ids, @Param("roleName") String roleName);

    /**
     * Online accounts among {@code ids} whose username or full name contains {@code search} (issue 127).
     */
    @Query("""
            SELECT new com.hnp.filemanagement.identity.persistence.OnlineAccount(u.id, u.username, u.firstName, u.lastName,
                   u.enabled, r.id)
            FROM User u LEFT JOIN u.roles r ON UPPER(r.roleName) = UPPER(:roleName)
            WHERE u.id IN :ids
              AND (UPPER(u.username) LIKE UPPER(CONCAT('%', :search, '%')) ESCAPE '\\'
                   OR UPPER(CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))) LIKE UPPER(CONCAT('%', :search, '%')) ESCAPE '\\')
            """)
    List<OnlineAccount> findOnlineAccountsMatching(@Param("ids") Collection<Integer> ids,
                                                   @Param("search") String search,
                                                   @Param("roleName") String roleName);
}
