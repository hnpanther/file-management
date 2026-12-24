package com.hnp.filemanagement.access.persistence;

import com.hnp.filemanagement.access.domain.People;
import com.hnp.filemanagement.folder.domain.AccessShareSql;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderTrails;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.shared.util.SearchTerms;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

/**
 * Who holds access to one folder or one file, read from what gives it (roadmap 13.25): the administrators, the folder
 * grants of people, roles and API keys on the folder and the ones above it, the class grants that cover it, and what was
 * given folder by folder and file by file.
 *
 * <p><b>The one reading of it.</b> The list on a file's and a folder's page ({@code WhoHasAccessService}) and the access
 * report's "who reaches this folder" both ask here, so they cannot come to disagree with each other - and
 * {@code WhoHasAccessTest} holds both to what {@code FolderAccessService} then lets each person open.
 *
 * <p>Nothing here checks who is asking. Names, usernames and codes only, never another detail of an account.
 */
@Repository
public class AccessGrantReader {

    /** What gives the access. */
    public enum Source { ADMINISTRATOR, FOLDER_GRANT, CLASS_GRANT, API_KEY, FOLDER_SHARE, FILE_SHARE }

    /** Who holds it. */
    public enum Holder { PERSON, ROLE, UNIT, API_KEY }

    /**
     * One grant.
     *
     * @param holderId        the account's, the role's, the unit's or the key's id
     * @param holder          its username, name, code or key id; {@code holderTitle} what a person reads
     * @param usable          the account is enabled, or the key answers now; true for a role and a unit
     * @param folderId        the folder it is on - the one asked about or one above it - or null: a file's share, and a
     *                        class grant of no scope
     * @param classTitle      the class of a class grant, or null
     * @param shareId         the external id of a share, or null
     * @param includeSubUnits a unit's share that covers the units below it too
     */
    public record Grant(Source source, Holder holderKind, int holderId, String holder, String holderTitle, boolean usable,
                        FolderPermission permission, Integer folderId, String folderTitle, String classTitle, String shareId,
                        boolean includeSubUnits, Instant expiresAt) {
    }

    /** Somebody a role or a unit comes down to. */
    public record Person(int id, String username, String name, boolean enabled) {
    }

    /** How many enabled accounts a role or a unit comes down to, and the first of them by name. */
    public record Members(long count, List<String> names) {

        public static final Members NONE = new Members(0, List.of());
    }

    /** A person, a role or a unit access can be given to. */
    public record Recipient(Holder kind, String key, String title) {
    }

    /** How many names a grant shows of whoever it comes down to. */
    static final int NAMES_SHOWN = 20;

    private static final String ADMIN_ROLE = FixedRole.ADMIN.roleName();

    private final NamedParameterJdbcTemplate jdbc;

    public AccessGrantReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ the grants

    /**
     * Everything that gives access to the folder of this path - and, with a file, to that file.
     *
     * @param path      the folder's materialised path; every folder above it is named in it
     * @param classPath its class path, or null
     * @param fileId    a file in the folder, or null to ask about the folder alone
     */
    public List<Grant> grantsOn(String path, String classPath, Integer fileId) {
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("folders", FolderTrails.idsOf(path))
                .addValue("classPath", classPath == null ? "/" : classPath)
                .addValue("fileId", fileId == null ? 0 : fileId)
                .addValue("adminRole", ADMIN_ROLE);
        return jdbc.query("""
                SELECT 'ADMINISTRATOR' AS source, 'ROLE' AS holder_kind, r.id AS holder_id, r.role_name AS holder,
                       r.role_name AS title, NULL AS first_name, NULL AS last_name, TRUE AS usable, 'WRITE' AS permission,
                       NULL::integer AS folder_id, NULL AS folder_title, 0 AS depth, NULL AS class_title, NULL AS share_id,
                       FALSE AS sub_units, NULL::timestamptz AS expires_at
                FROM role r WHERE UPPER(r.role_name) = UPPER(:adminRole)
                UNION ALL
                SELECT 'FOLDER_GRANT', 'PERSON', u.id, u.username, NULL, u.first_name, u.last_name, u.enabled = 1, g.permission,
                       f.id, f.display_name, f.depth, NULL, NULL, FALSE, NULL
                FROM user_folder g JOIN folder f ON f.id = g.folder_id JOIN app_user u ON u.id = g.user_id
                WHERE g.folder_id IN (:folders)
                UNION ALL
                SELECT 'FOLDER_GRANT', 'ROLE', r.id, r.role_name, r.role_name, NULL, NULL, TRUE, g.permission,
                       f.id, f.display_name, f.depth, NULL, NULL, FALSE, NULL
                FROM role_folder g JOIN folder f ON f.id = g.folder_id JOIN role r ON r.id = g.role_id
                WHERE g.folder_id IN (:folders)
                UNION ALL
                SELECT 'CLASS_GRANT', 'ROLE', r.id, r.role_name, r.role_name, NULL, NULL, TRUE, g.permission,
                       s.id, s.display_name, COALESCE(s.depth, 0), c.title, NULL, FALSE, NULL
                FROM role_class_grant g JOIN role r ON r.id = g.role_id JOIN folder_class c ON c.id = g.class_id
                LEFT JOIN folder s ON s.id = g.scope_folder_id
                WHERE strpos(:classPath, '/' || g.class_id || '/') > 0
                  AND (g.scope_folder_id IS NULL OR g.scope_folder_id IN (:folders))
                UNION ALL
                SELECT CASE WHEN s.folder_id IS NULL THEN 'FILE_SHARE' ELSE 'FOLDER_SHARE' END,
                       CASE WHEN s.user_id IS NOT NULL THEN 'PERSON' WHEN s.role_id IS NOT NULL THEN 'ROLE' ELSE 'UNIT' END,
                       COALESCE(s.user_id, s.role_id, s.org_unit_id), COALESCE(u.username, r.role_name, o.code),
                       COALESCE(r.role_name, o.name), u.first_name, u.last_name, COALESCE(u.enabled, 1) = 1, 'READ',
                       f.id, f.display_name, COALESCE(f.depth, 0), NULL, s.external_id, s.include_sub_units, s.expires_at
                FROM access_share s
                LEFT JOIN folder f ON f.id = s.folder_id
                LEFT JOIN app_user u ON u.id = s.user_id
                LEFT JOIN role r ON r.id = s.role_id
                LEFT JOIN org_unit o ON o.id = s.org_unit_id
                WHERE (s.folder_id IN (:folders) OR s.file_info_id = :fileId)
                  AND (s.expires_at IS NULL OR s.expires_at > now())
                UNION ALL
                SELECT 'API_KEY', 'API_KEY', k.id, k.key_id, k.title, NULL, NULL,
                       k.enabled = 1 AND k.revoked_at IS NULL AND (k.expires_at IS NULL OR k.expires_at > now()), g.permission,
                       f.id, f.display_name, f.depth, NULL, NULL, FALSE, k.expires_at
                FROM api_key_folder g JOIN folder f ON f.id = g.folder_id JOIN api_key k ON k.id = g.api_key_id
                WHERE g.folder_id IN (:folders)
                ORDER BY source, holder_kind, holder, depth DESC""", parameters, GRANT);
    }

    private static final RowMapper<Grant> GRANT = (rs, n) -> {
        String holder = rs.getString("holder");
        String title = rs.getString("title");
        Timestamp expires = rs.getTimestamp("expires_at");
        return new Grant(Source.valueOf(rs.getString("source")), Holder.valueOf(rs.getString("holder_kind")),
                rs.getInt("holder_id"), holder,
                title != null ? title : People.nameOf(rs.getString("first_name"), rs.getString("last_name"), holder),
                rs.getBoolean("usable"), FolderPermission.valueOf(rs.getString("permission")),
                rs.getObject("folder_id", Integer.class), rs.getString("folder_title"), rs.getString("class_title"),
                rs.getString("share_id"), rs.getBoolean("sub_units"), expires == null ? null : expires.toInstant());
    };

    // ------------------------------------------------------------------ whom a role or a unit comes down to

    /** Everybody who holds each of these roles, disabled accounts included, by username. */
    public Map<Integer, List<Person>> holdersOf(Collection<Integer> roleIds) {
        Map<Integer, List<Person>> holders = new HashMap<>();
        if (!roleIds.isEmpty()) {
            jdbc.query("""
                    SELECT ur.role_id AS of_id, u.id, u.username, u.first_name, u.last_name, u.enabled
                    FROM user_role ur JOIN app_user u ON u.id = ur.user_id
                    WHERE ur.role_id IN (:ids)
                    ORDER BY UPPER(u.username), u.id""", new MapSqlParameterSource("ids", roleIds),
                    rs -> { holders.computeIfAbsent(rs.getInt("of_id"), id -> new ArrayList<>()).add(person(rs)); });
        }
        return holders;
    }

    /** Everybody in the unit - and with {@code subUnits} in the units below it - disabled accounts included, by username. */
    public List<Person> peopleOfUnit(int unitId, boolean subUnits) {
        return jdbc.query("""
                SELECT u.id, u.username, u.first_name, u.last_name, u.enabled
                FROM org_unit given
                JOIN org_unit own ON own.id = given.id OR (:subUnits AND own.path LIKE given.path || '%')
                JOIN app_user u ON u.org_unit_id = own.id
                WHERE given.id = :unitId
                ORDER BY UPPER(u.username), u.id""",
                new MapSqlParameterSource("unitId", unitId).addValue("subUnits", subUnits), (rs, n) -> person(rs));
    }

    private static Person person(ResultSet rs) throws SQLException {
        String username = rs.getString("username");
        return new Person(rs.getInt("id"), username,
                People.nameOf(rs.getString("first_name"), rs.getString("last_name"), username), rs.getInt("enabled") == 1);
    }

    /** The enabled accounts of each of these roles, counted, with the first names of them. */
    public Map<Integer, Members> membersOfRoles(Collection<Integer> roleIds) {
        return roleIds.isEmpty() ? Map.of() : members("""
                SELECT ur.role_id AS of_id, u.username, u.first_name, u.last_name
                FROM user_role ur JOIN app_user u ON u.id = ur.user_id
                WHERE u.enabled = 1 AND ur.role_id IN (:ids)""", roleIds);
    }

    /** The enabled accounts of each of these units, with {@code subUnits} those of the units below them too. */
    public Map<Integer, Members> membersOfUnits(Collection<Integer> unitIds, boolean subUnits) {
        return unitIds.isEmpty() ? Map.of() : members("""
                SELECT given.id AS of_id, u.username, u.first_name, u.last_name
                FROM org_unit given
                JOIN org_unit own ON own.id = given.id%s
                JOIN app_user u ON u.org_unit_id = own.id
                WHERE u.enabled = 1 AND given.id IN (:ids)""".formatted(subUnits ? " OR own.path LIKE given.path || '%'" : ""), unitIds);
    }

    private Map<Integer, Members> members(String accounts, Collection<Integer> ids) {
        Map<Integer, Members> members = new LinkedHashMap<>();
        jdbc.query("""
                SELECT of_id, count(*) AS people, array_agg(name ORDER BY n) FILTER (WHERE n <= :shown) AS names
                FROM (SELECT of_id, name, row_number() OVER (PARTITION BY of_id ORDER BY name) AS n
                      FROM (SELECT a.of_id, COALESCE(NULLIF(btrim(concat_ws(' ', a.first_name, a.last_name)), ''), a.username) AS name
                            FROM (%s) a) named) numbered
                GROUP BY of_id""".formatted(accounts), new MapSqlParameterSource("ids", ids).addValue("shown", NAMES_SHOWN), rs -> {
            Array names = rs.getArray("names");
            members.put(rs.getInt("of_id"), new Members(rs.getLong("people"), List.of((String[]) names.getArray())));
        });
        return members;
    }

    /** The enabled accounts one share reaches, for telling them - whoever gave it left out. */
    public List<Integer> reachedBy(int shareId, int butNot) {
        return jdbc.queryForList("SELECT DISTINCT r.user_id FROM (" + AccessShareSql.REACHING + """

                ) r JOIN app_user u ON u.id = r.user_id
                WHERE r.id = :shareId AND u.enabled = 1 AND u.id <> :butNot""",
                new MapSqlParameterSource("shareId", shareId).addValue("butNot", butNot), Integer.class);
    }

    // ------------------------------------------------------------------ choosing a recipient

    /** At most {@code limit} of each kind whose name or code holds what was typed: enabled accounts, roles, active units. */
    public List<Recipient> recipientsNamed(String typed, int limit) {
        MapSqlParameterSource parameters = new MapSqlParameterSource("pattern", "%" + SearchTerms.escapeLike(typed.strip()) + "%")
                .addValue("limit", limit);
        return jdbc.query("""
                (SELECT 'PERSON' AS kind, username AS key, first_name, last_name, NULL AS title FROM app_user
                 WHERE enabled = 1 AND (UPPER(username) LIKE UPPER(:pattern) ESCAPE '\\'
                       OR UPPER(concat_ws(' ', first_name, last_name)) LIKE UPPER(:pattern) ESCAPE '\\')
                 ORDER BY UPPER(username) LIMIT :limit)
                UNION ALL
                (SELECT 'ROLE', role_name, NULL, NULL, role_name FROM role
                 WHERE UPPER(role_name) LIKE UPPER(:pattern) ESCAPE '\\' ORDER BY UPPER(role_name) LIMIT :limit)
                UNION ALL
                (SELECT 'UNIT', code, NULL, NULL, name FROM org_unit
                 WHERE active AND (UPPER(code) LIKE UPPER(:pattern) ESCAPE '\\' OR UPPER(name) LIKE UPPER(:pattern) ESCAPE '\\')
                 ORDER BY path LIMIT :limit)""", parameters, (rs, n) -> {
            String key = rs.getString("key");
            String title = rs.getString("title");
            return new Recipient(Holder.valueOf(rs.getString("kind")), key,
                    title != null ? title : People.nameOf(rs.getString("first_name"), rs.getString("last_name"), key));
        });
    }

    // ------------------------------------------------------------------ what was given to one person

    /**
     * A file or a folder given to a person.
     *
     * @param through the title of the role or the unit it was given to, or null when it was given to them
     */
    public record Received(Integer fileId, Integer folderId, String title, String folderPath, String through, String givenBy,
                           Instant givenAt, Instant expiresAt, String note) {
    }

    /**
     * What was given to this person, themselves or through a role or their unit, and still answers: once each, by its
     * latest share, newest first. {@code limit} rows from {@code offset}.
     */
    public List<Received> receivedBy(int userId, long offset, int limit) {
        return jdbc.query("""
                SELECT * FROM (
                    SELECT DISTINCT ON (r.file_info_id, r.folder_id)
                           r.file_info_id, r.folder_id, COALESCE(fi.file_name, own.display_name) AS title, f.path AS folder_path,
                           COALESCE(ro.role_name, ou.name) AS through,
                           g.username, g.first_name, g.last_name, s.created_at, s.expires_at, s.note
                    FROM (""" + AccessShareSql.REACHING + """
                
                    ) r
                    JOIN access_share s ON s.id = r.id
                    JOIN app_user g ON g.id = s.created_by
                    LEFT JOIN role ro ON ro.id = s.role_id
                    LEFT JOIN org_unit ou ON ou.id = s.org_unit_id
                    LEFT JOIN file_info fi ON fi.id = r.file_info_id
                    LEFT JOIN folder own ON own.id = r.folder_id
                    JOIN folder f ON f.id = COALESCE(r.folder_id, fi.folder_id)
                    WHERE r.user_id = :userId AND f.path NOT LIKE '/0/%'
                    ORDER BY r.file_info_id, r.folder_id, s.created_at DESC, s.id DESC) given
                ORDER BY created_at DESC, file_info_id DESC NULLS LAST, folder_id DESC
                LIMIT :limit OFFSET :offset""", new MapSqlParameterSource("userId", userId).addValue("limit", limit)
                .addValue("offset", offset), (rs, n) -> {
            Timestamp expires = rs.getTimestamp("expires_at");
            return new Received(rs.getObject("file_info_id", Integer.class), rs.getObject("folder_id", Integer.class),
                    rs.getString("title"), rs.getString("folder_path"), rs.getString("through"),
                    People.nameOf(rs.getString("first_name"), rs.getString("last_name"), rs.getString("username")),
                    rs.getTimestamp("created_at").toInstant(), expires == null ? null : expires.toInstant(), rs.getString("note"));
        });
    }

    // ------------------------------------------------------------------ open to whoever has the address

    /** The live share links to the revisions of one file. */
    public int liveLinksTo(int fileId) {
        Integer links = jdbc.queryForObject("""
                SELECT count(*) FROM file_share_link l JOIN file_details d ON d.id = l.file_details_id
                WHERE d.file_info_id = :fileId AND l.revoked_at IS NULL AND l.expires_at > now()
                  AND (l.max_downloads IS NULL OR l.download_count < l.max_downloads)""",
                new MapSqlParameterSource("fileId", fileId), Integer.class);
        return links == null ? 0 : links;
    }

    /** Whether any revision of the file is on the public page, or can be fetched by its public address. */
    public boolean isPublic(int fileId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM file_info f JOIN file_details d ON d.file_info_id = f.id
                               WHERE f.id = :fileId AND f.state = 0 AND d.state = 0)""",
                new MapSqlParameterSource("fileId", fileId), Boolean.class));
    }
}
