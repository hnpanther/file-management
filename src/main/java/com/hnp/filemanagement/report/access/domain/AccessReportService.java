package com.hnp.filemanagement.report.access.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.RoleClassGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.RoleClassGrantRepository;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.report.access.domain.AccessReportDTOs.*;
import com.hnp.filemanagement.report.access.persistence.AccessReviewRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.util.JalaliDate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Access Report service (roadmap 13.7, ISO 27001 A.5.15–A.5.18).
 *
 * <p>Answers the five authorization audit questions with exact reasons for every grant, computes
 * high-signal security findings, records periodic access review sign-offs, logs every lookup to
 * {@code action_history}, and exports reports to RTL Excel ({@code .xlsx}) without exposing
 * personal identifiers beyond username and full name.
 */
@Service
@Transactional(readOnly = true)
public class AccessReportService {

    public static final int DEFAULT_PAGE_SIZE = 30;
    public static final int DEFAULT_INACTIVE_DAYS = 90;
    public static final int DEFAULT_REVIEW_MAX_DAYS = 90;

    private static final String ADMIN_ROLE = FixedRole.ADMIN.roleName();

    private static final Set<String> ACCESS_CHANGING_PERMISSIONS = Set.of(
            PermissionEnum.SAVE_NEW_ROLE.name(),
            PermissionEnum.SAVE_UPDATED_ROLE.name(),
            PermissionEnum.COPY_ROLE.name(),
            PermissionEnum.SAVE_UPDATED_USER_ROLE.name(),
            PermissionEnum.SAVE_NEW_API_KEY.name(),
            PermissionEnum.SAVE_UPDATED_API_KEY.name(),
            PermissionEnum.SET_FOLDER_CLASS.name(),
            PermissionEnum.SAVE_FOLDER_CLASS.name(),
            PermissionEnum.REST_CHANGE_FILE_INFO_STATE.name(),
            PermissionEnum.REST_CHANGE_STATE_FILE_DETAILS.name()
    );

    private final FolderAccessService folderAccessService;
    private final FolderRepository folderRepository;
    private final FolderService folderService;
    private final RoleClassGrantRepository roleClassGrantRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final UploadPolicyService uploadPolicyService;
    private final AccessReviewRepository accessReviewRepository;
    private final ActionHistoryService actionHistoryService;
    private final NamedParameterJdbcTemplate jdbc;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public AccessReportService(FolderAccessService folderAccessService,
                               FolderRepository folderRepository,
                               FolderService folderService,
                               RoleClassGrantRepository roleClassGrantRepository,
                               UserRepository userRepository,
                               RoleRepository roleRepository,
                               ApiKeyRepository apiKeyRepository,
                               UploadPolicyService uploadPolicyService,
                               AccessReviewRepository accessReviewRepository,
                               ActionHistoryService actionHistoryService,
                               NamedParameterJdbcTemplate jdbc,
                               JalaliDate jalaliDate,
                               Clock clock) {
        this.folderAccessService = folderAccessService;
        this.folderRepository = folderRepository;
        this.folderService = folderService;
        this.roleClassGrantRepository = roleClassGrantRepository;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.uploadPolicyService = uploadPolicyService;
        this.accessReviewRepository = accessReviewRepository;
        this.actionHistoryService = actionHistoryService;
        this.jdbc = jdbc;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    public boolean isFolderAccessEnforced() {
        return folderAccessService.isEnforced();
    }

    // ------------------------------------------------------------------ picker lists

    public List<FolderOption> listFolderOptions() {
        String sql = """
                SELECT id, display_name, key_path, depth
                FROM folder
                WHERE path NOT LIKE '/0/%'
                ORDER BY depth ASC, UPPER(display_name) ASC, id ASC
                LIMIT 500
                """;
        return jdbc.query(sql, (rs, i) -> {
            int depth = rs.getInt("depth");
            String displayName = rs.getString("display_name");
            String keyPath = rs.getString("key_path");
            String label = depth == 0 ? displayName
                    : (keyPath == null || keyPath.isBlank() ? displayName : keyPath + " (" + displayName + ")");
            return new FolderOption(rs.getInt("id"), displayName, label, depth);
        });
    }

    public List<UserOption> listUserOptions() {
        String sql = """
                SELECT id, username, first_name, last_name, enabled
                FROM app_user
                ORDER BY UPPER(username) ASC, id ASC
                """;
        return jdbc.query(sql, (rs, i) -> new UserOption(
                rs.getInt("id"),
                rs.getString("username"),
                fullNameOf(rs.getString("first_name"), rs.getString("last_name")),
                rs.getInt("enabled") == 1
        ));
    }

    public List<RoleOption> listRoleOptions() {
        return roleRepository.findAll().stream()
                .sorted(Comparator.comparing(r -> r.getRoleName().toUpperCase(Locale.ROOT)))
                .map(r -> new RoleOption(r.getId(), r.getRoleName()))
                .toList();
    }

    public List<ApiKeyOption> listApiKeyOptions() {
        Instant now = Instant.now(clock);
        return apiKeyRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(k -> new ApiKeyOption(k.getId(), k.getTitle(), k.getKeyId(), k.isUsableAt(now)))
                .toList();
    }

    // ------------------------------------------------------------------ audit trail for reads

    @Transactional
    public void recordAccessReportView(String tab, Integer subjectId, boolean exported, int principalId) {
        String action = exported ? "ACCESS_REPORT_EXPORT_" + tab.toUpperCase(Locale.ROOT)
                : "ACCESS_REPORT_VIEW_" + tab.toUpperCase(Locale.ROOT);
        String detail = "tab=" + tab + (subjectId == null ? "" : ", subjectId=" + subjectId)
                + (exported ? ", format=xlsx" : "");
        actionHistoryService.saveActionHistory(EntityEnum.AccessReview,
                subjectId == null ? 0 : subjectId,
                ActionEnum.READ, principalId, action, detail);
    }

    // ------------------------------------------------------------------ review sign-off

    @Transactional
    public ReviewInfo recordReview(String subjectKindRaw, Integer subjectId, String note, int principalId) {
        AccessReviewSubjectKind kind = AccessReviewSubjectKind.parse(subjectKindRaw)
                .orElseThrow(() -> new InvalidDataException("invalid subject kind", "accessReport.review.invalidSubject"));
        Integer normalizedSubjectId = kind == AccessReviewSubjectKind.OVERALL ? null : subjectId;
        if (kind != AccessReviewSubjectKind.OVERALL && normalizedSubjectId == null) {
            throw new InvalidDataException("subject id required", "accessReport.review.invalidSubject");
        }
        verifySubjectExists(kind, normalizedSubjectId);

        AccessReview review = new AccessReview();
        review.setSubjectKind(kind);
        review.setSubjectId(normalizedSubjectId);
        review.setReviewedBy(userRepository.getReferenceById(principalId));
        review.setReviewedAt(Instant.now(clock));
        String cleanedNote = note == null ? null : note.strip();
        if (cleanedNote != null && cleanedNote.length() > 1000) {
            cleanedNote = cleanedNote.substring(0, 1000);
        }
        review.setNote(cleanedNote == null || cleanedNote.isBlank() ? null : cleanedNote);
        accessReviewRepository.save(review);

        actionHistoryService.saveActionHistory(EntityEnum.AccessReview, review.getId(), ActionEnum.CREATE,
                principalId, "ACCESS_REVIEW_SIGNED_OFF",
                "kind=" + kind + (normalizedSubjectId == null ? "" : ", subjectId=" + normalizedSubjectId));

        User reviewer = userRepository.findById(principalId).orElseThrow();
        return toReviewInfo(review, reviewer);
    }

    private void verifySubjectExists(AccessReviewSubjectKind kind, Integer subjectId) {
        switch (kind) {
            case OVERALL -> {
            }
            case ROLE -> {
                if (!roleRepository.existsById(subjectId)) {
                    throw new ResourceNotFoundException("role not found: id=" + subjectId);
                }
            }
            case API_KEY -> {
                if (!apiKeyRepository.existsById(subjectId)) {
                    throw new ResourceNotFoundException("api key not found: id=" + subjectId);
                }
            }
            case FOLDER -> {
                if (!folderRepository.existsById(subjectId)) {
                    throw new ResourceNotFoundException("folder not found: id=" + subjectId);
                }
            }
            case USER -> {
                if (!userRepository.existsById(subjectId)) {
                    throw new ResourceNotFoundException("user not found: id=" + subjectId);
                }
            }
        }
    }

    // ------------------------------------------------------------------ Question 1: Who may reach this folder?

    public FolderAccessReport whoReachesFolder(int folderId, int page, int pageSize) {
        Folder folder = folderRepository.findByIdWithTagGroup(folderId)
                .orElseThrow(() -> new ResourceNotFoundException("folder not found: id=" + folderId));
        String folderPath = folder.getPath();
        String folderClassPath = folder.getClassPath() == null ? "/" : folder.getClassPath();
        boolean inRecycleBin = folderPath != null && folderPath.startsWith("/0/");

        String pathLabel = buildPathLabel(folder);
        String classTitle = folder.getFolderClass() == null ? null : folder.getFolderClass().getTitle();

        Map<Integer, MutablePersonAccess> byUser = new LinkedHashMap<>();
        List<ApiKeyFolderAccessRow> apiKeyRows = new ArrayList<>();

        if (!inRecycleBin) {
            // 1) ADMIN role holders — bypass folder grants on every folder outside recycle bin.
            String adminSql = """
                    SELECT DISTINCT u.id, u.username, u.first_name, u.last_name, u.enabled, UPPER(u.username) AS sort_name
                    FROM app_user u
                    JOIN user_role ur ON ur.user_id = u.id
                    JOIN role r ON r.id = ur.role_id
                    WHERE UPPER(r.role_name) = UPPER(:adminRole)
                    ORDER BY sort_name ASC, u.id ASC
                    """;
            jdbc.query(adminSql, Map.of("adminRole", ADMIN_ROLE), rs -> {
                int uid = rs.getInt("id");
                String username = rs.getString("username");
                String fullName = fullNameOf(rs.getString("first_name"), rs.getString("last_name"));
                boolean enabled = rs.getInt("enabled") == 1;
                MutablePersonAccess acc = byUser.computeIfAbsent(uid,
                        id -> new MutablePersonAccess(id, username, fullName, enabled));
                acc.adminBypass = true;
                acc.mergeVerb(FolderPermission.WRITE);
                acc.reasons.add("نقش مدیر سامانه (ADMIN) — دسترسی کامل");
            });

            // 2) Direct user folder grants on this folder or any ancestor.
            String directSql = """
                    SELECT u.id, u.username, u.first_name, u.last_name, u.enabled,
                           uf.permission, gf.id AS grant_folder_id, gf.display_name AS grant_folder_name
                    FROM user_folder uf
                    JOIN app_user u ON u.id = uf.user_id
                    JOIN folder gf ON gf.id = uf.folder_id
                    WHERE gf.path NOT LIKE '/0/%'
                      AND :targetPath LIKE gf.path || '%'
                    ORDER BY UPPER(u.username) ASC, gf.depth ASC
                    """;
            jdbc.query(directSql, Map.of("targetPath", folderPath), rs -> {
                int uid = rs.getInt("id");
                String username = rs.getString("username");
                String fullName = fullNameOf(rs.getString("first_name"), rs.getString("last_name"));
                boolean enabled = rs.getInt("enabled") == 1;
                MutablePersonAccess acc = byUser.computeIfAbsent(uid,
                        id -> new MutablePersonAccess(id, username, fullName, enabled));
                FolderPermission perm = FolderPermission.valueOf(rs.getString("permission"));
                acc.mergeVerb(perm);
                int gfId = rs.getInt("grant_folder_id");
                String gfName = rs.getString("grant_folder_name");
                String scope = gfId == folderId ? "مستقیم روی همین پوشه" : "ارث‌بری از پوشه «" + gfName + "»";
                acc.reasons.add("مجوز مستقیم کاربر (" + perm.name() + ") — " + scope);
            });

            // 3) Role folder grants on this folder or any ancestor.
            String roleFolderSql = """
                    SELECT u.id, u.username, u.first_name, u.last_name, u.enabled,
                           r.role_name, rf.permission, gf.id AS grant_folder_id, gf.display_name AS grant_folder_name
                    FROM user_role ur
                    JOIN app_user u ON u.id = ur.user_id
                    JOIN role r ON r.id = ur.role_id
                    JOIN role_folder rf ON rf.role_id = r.id
                    JOIN folder gf ON gf.id = rf.folder_id
                    WHERE gf.path NOT LIKE '/0/%'
                      AND :targetPath LIKE gf.path || '%'
                    ORDER BY UPPER(u.username) ASC, UPPER(r.role_name) ASC, gf.depth ASC
                    """;
            jdbc.query(roleFolderSql, Map.of("targetPath", folderPath), rs -> {
                int uid = rs.getInt("id");
                String username = rs.getString("username");
                String fullName = fullNameOf(rs.getString("first_name"), rs.getString("last_name"));
                boolean enabled = rs.getInt("enabled") == 1;
                MutablePersonAccess acc = byUser.computeIfAbsent(uid,
                        id -> new MutablePersonAccess(id, username, fullName, enabled));
                FolderPermission perm = FolderPermission.valueOf(rs.getString("permission"));
                acc.mergeVerb(perm);
                String roleName = rs.getString("role_name");
                int gfId = rs.getInt("grant_folder_id");
                String gfName = rs.getString("grant_folder_name");
                String scope = gfId == folderId ? "همین پوشه" : "ارث‌بری از «" + gfName + "»";
                acc.reasons.add("از طریق نقش «" + roleName + "» (" + perm.name() + ") — " + scope);
            });

            // 4) Role class grants matching this folder's class_path and scope_folder.
            String roleClassSql = """
                    SELECT u.id, u.username, u.first_name, u.last_name, u.enabled,
                           r.role_name, g.permission, fc.title AS class_title,
                           sf.display_name AS scope_name
                    FROM user_role ur
                    JOIN app_user u ON u.id = ur.user_id
                    JOIN role r ON r.id = ur.role_id
                    JOIN role_class_grant g ON g.role_id = r.id
                    JOIN folder_class fc ON fc.id = g.class_id
                    LEFT JOIN folder sf ON sf.id = g.scope_folder_id
                    WHERE POSITION('/' || CAST(g.class_id AS VARCHAR) || '/' IN :targetClassPath) > 0
                      AND (sf.id IS NULL OR (sf.path NOT LIKE '/0/%' AND :targetPath LIKE sf.path || '%'))
                    ORDER BY UPPER(u.username) ASC, UPPER(r.role_name) ASC, fc.title ASC
                    """;
            jdbc.query(roleClassSql, Map.of("targetPath", folderPath, "targetClassPath", folderClassPath), rs -> {
                int uid = rs.getInt("id");
                String username = rs.getString("username");
                String fullName = fullNameOf(rs.getString("first_name"), rs.getString("last_name"));
                boolean enabled = rs.getInt("enabled") == 1;
                MutablePersonAccess acc = byUser.computeIfAbsent(uid,
                        id -> new MutablePersonAccess(id, username, fullName, enabled));
                FolderPermission perm = FolderPermission.valueOf(rs.getString("permission"));
                acc.mergeVerb(perm);
                String roleName = rs.getString("role_name");
                String ct = rs.getString("class_title");
                String scopeName = rs.getString("scope_name");
                String scopePart = scopeName == null ? "کل درخت" : "محدوده «" + scopeName + "»";
                acc.reasons.add("از طریق نقش «" + roleName + "» روی طبقه «" + ct + "» (" + perm.name() + "، " + scopePart + ")");
            });

            // 5) API keys with folder grants covering this folder.
            Instant now = Instant.now(clock);
            Map<Integer, MutableKeyAccess> byKey = new LinkedHashMap<>();
            String keySql = """
                    SELECT k.id, k.title, k.key_id, k.enabled, k.revoked_at, k.expires_at,
                           akf.permission, gf.id AS grant_folder_id, gf.display_name AS grant_folder_name
                    FROM api_key_folder akf
                    JOIN api_key k ON k.id = akf.api_key_id
                    JOIN folder gf ON gf.id = akf.folder_id
                    WHERE gf.path NOT LIKE '/0/%'
                      AND :targetPath LIKE gf.path || '%'
                    ORDER BY UPPER(k.title) ASC, gf.depth ASC
                    """;
            jdbc.query(keySql, Map.of("targetPath", folderPath), rs -> {
                int kid = rs.getInt("id");
                String title = rs.getString("title");
                String keyId = rs.getString("key_id");
                boolean enabled = rs.getInt("enabled") == 1;
                Timestamp revoked = rs.getTimestamp("revoked_at");
                Timestamp expires = rs.getTimestamp("expires_at");
                boolean usable = enabled && revoked == null && (expires == null || expires.toInstant().isAfter(now));
                MutableKeyAccess acc = byKey.computeIfAbsent(kid,
                        id -> new MutableKeyAccess(id, title, keyId, usable));
                FolderPermission perm = FolderPermission.valueOf(rs.getString("permission"));
                acc.mergeVerb(perm);
                int gfId = rs.getInt("grant_folder_id");
                String gfName = rs.getString("grant_folder_name");
                String scope = gfId == folderId ? "همین پوشه" : "ارث‌بری از «" + gfName + "»";
                acc.reasons.add("مجوز کلید API (" + perm.name() + ") — " + scope);
            });
            for (MutableKeyAccess acc : byKey.values()) {
                apiKeyRows.add(new ApiKeyFolderAccessRow(
                        acc.apiKeyId, acc.title, acc.keyId, acc.usable,
                        acc.effectiveVerb.name(), List.copyOf(acc.reasons)));
            }
        }

        List<PersonFolderAccessRow> allPeople = byUser.values().stream()
                .sorted(Comparator
                        .comparing((MutablePersonAccess p) -> !p.adminBypass)
                        .thenComparing(p -> p.effectiveVerb != FolderPermission.WRITE)
                        .thenComparing(p -> p.username.toUpperCase(Locale.ROOT)))
                .map(p -> new PersonFolderAccessRow(
                        p.userId, p.username, p.fullName, p.enabled,
                        p.effectiveVerb.name(), p.adminBypass, List.copyOf(p.reasons)))
                .toList();

        int safeSize = Math.max(1, pageSize);
        int totalPages = Math.max(1, (int) Math.ceil((double) allPeople.size() / safeSize));
        int safePage = Math.clamp(page, 0, totalPages - 1);
        int from = safePage * safeSize;
        int to = Math.min(allPeople.size(), from + safeSize);
        List<PersonFolderAccessRow> pagePeople = from >= allPeople.size() ? List.of() : allPeople.subList(from, to);

        ReviewInfo lastReview = latestReview(AccessReviewSubjectKind.FOLDER, folderId);

        return new FolderAccessReport(
                folderId, folder.getDisplayName(), pathLabel, classTitle, inRecycleBin,
                pagePeople, safePage, totalPages, allPeople.size(),
                apiKeyRows, lastReview);
    }

    // ------------------------------------------------------------------ Question 2: What may this person reach, and do?

    public PersonAccessReport whatPersonReaches(int userId) {
        User user = userRepository.findByIdWithRoles(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user not found: id=" + userId));

        boolean isAdmin = user.getRoles().stream()
                .anyMatch(r -> ADMIN_ROLE.equalsIgnoreCase(r.getRoleName()));

        List<RoleOption> roles = user.getRoles().stream()
                .sorted(Comparator.comparing(r -> r.getRoleName().toUpperCase(Locale.ROOT)))
                .map(r -> new RoleOption(r.getId(), r.getRoleName()))
                .toList();

        // Permissions with their source roles.
        Map<String, Set<String>> permToRoles = new TreeMap<>();
        for (Role roleRef : user.getRoles()) {
            Role loaded = roleRepository.findByIdWithPermissions(roleRef.getId()).orElse(roleRef);
            for (Permission p : loaded.getPermissions()) {
                permToRoles.computeIfAbsent(p.getPermissionName().name(), k -> new TreeSet<>())
                        .add(loaded.getRoleName());
            }
        }
        List<PermissionSourceRow> permissions = permToRoles.entrySet().stream()
                .map(e -> new PermissionSourceRow(e.getKey(), List.copyOf(e.getValue())))
                .toList();

        // All folder grants (direct, role folder, role class) with covered folder counts.
        List<GrantSummaryRow> grants = new ArrayList<>();

        String directSql = """
                SELECT uf.permission, f.id AS folder_id, f.display_name, f.path, f.key_path
                FROM user_folder uf
                JOIN folder f ON f.id = uf.folder_id
                WHERE uf.user_id = :userId AND f.path NOT LIKE '/0/%'
                ORDER BY f.depth ASC, UPPER(f.display_name) ASC
                """;
        jdbc.query(directSql, Map.of("userId", userId), rs -> {
            String path = rs.getString("path");
            long count = countSubtreeOutsideBin(path);
            grants.add(new GrantSummaryRow(
                    "DIRECT", rs.getString("permission"),
                    labelOf(rs.getString("display_name"), rs.getString("key_path")),
                    "مستقیم روی پوشه",
                    "مجوز مستقیم کاربر", count));
        });

        String roleFolderSql = """
                SELECT r.role_name, rf.permission, f.display_name, f.path, f.key_path
                FROM user_role ur
                JOIN role r ON r.id = ur.role_id
                JOIN role_folder rf ON rf.role_id = r.id
                JOIN folder f ON f.id = rf.folder_id
                WHERE ur.user_id = :userId AND f.path NOT LIKE '/0/%'
                ORDER BY UPPER(r.role_name) ASC, f.depth ASC, UPPER(f.display_name) ASC
                """;
        jdbc.query(roleFolderSql, Map.of("userId", userId), rs -> {
            String path = rs.getString("path");
            long count = countSubtreeOutsideBin(path);
            grants.add(new GrantSummaryRow(
                    "ROLE_FOLDER", rs.getString("permission"),
                    labelOf(rs.getString("display_name"), rs.getString("key_path")),
                    "پوشه و زیرپوشه‌ها",
                    "نقش «" + rs.getString("role_name") + "»", count));
        });

        String roleClassSql = """
                SELECT r.role_name, g.permission, g.class_id, fc.title AS class_title,
                       sf.display_name AS scope_name, sf.path AS scope_path
                FROM user_role ur
                JOIN role r ON r.id = ur.role_id
                JOIN role_class_grant g ON g.role_id = r.id
                JOIN folder_class fc ON fc.id = g.class_id
                LEFT JOIN folder sf ON sf.id = g.scope_folder_id
                WHERE ur.user_id = :userId
                  AND (sf.id IS NULL OR sf.path NOT LIKE '/0/%')
                ORDER BY UPPER(r.role_name) ASC, UPPER(fc.title) ASC
                """;
        jdbc.query(roleClassSql, Map.of("userId", userId), rs -> {
            int classId = rs.getInt("class_id");
            String scopePath = rs.getString("scope_path");
            String scopeName = rs.getString("scope_name");
            long count = countClassCoveredFolders(classId, scopePath);
            grants.add(new GrantSummaryRow(
                    "ROLE_CLASS", rs.getString("permission"),
                    "طبقه «" + rs.getString("class_title") + "»",
                    scopeName == null ? "کل درخت" : "محدوده «" + scopeName + "»",
                    "نقش «" + rs.getString("role_name") + "»", count));
        });

        Instant lastSignIn = lastSignInOf(userId);
        ReviewInfo lastReview = latestReview(AccessReviewSubjectKind.USER, userId);

        return new PersonAccessReport(
                user.getId(), user.getUsername(), fullNameOf(user.getFirstName(), user.getLastName()),
                user.getEnabled() == 1,
                isAdmin, lastSignIn, roles, permissions, grants, lastReview);
    }

    // ------------------------------------------------------------------ Question 3: What does this role give, and to whom?

    public RoleAccessReport whatRoleGrants(int roleId, int page, int pageSize) {
        Role role = roleRepository.findByIdWithPermissions(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("role not found: id=" + roleId));

        boolean isFixed = FixedRole.isFixed(role.getRoleName());
        boolean isAdminRole = ADMIN_ROLE.equalsIgnoreCase(role.getRoleName());

        List<String> permissions = role.getPermissions().stream()
                .map(p -> p.getPermissionName().name())
                .sorted()
                .toList();

        Role withFolders = roleRepository.findByIdWithFolders(roleId).orElse(role);
        List<GrantSummaryRow> folderGrants = withFolders.getFolderGrants().stream()
                .filter(g -> g.getFolder().getPath() != null && !g.getFolder().getPath().startsWith("/0/"))
                .sorted(Comparator.comparingInt(g -> g.getFolder().getDepth()))
                .map(g -> new GrantSummaryRow(
                        "ROLE_FOLDER", g.getPermission().name(),
                        labelOf(g.getFolder().getDisplayName(), g.getFolder().getKeyPath()),
                        "پوشه و زیرپوشه‌ها",
                        role.getRoleName(),
                        countSubtreeOutsideBin(g.getFolder().getPath())))
                .toList();

        List<RoleClassGrant> classGrantEntities = roleClassGrantRepository.findByRoleIdWithClassAndScope(roleId);
        List<GrantSummaryRow> classGrants = classGrantEntities.stream()
                .filter(g -> g.getScopeFolder() == null || !g.getScopeFolder().getPath().startsWith("/0/"))
                .map(g -> new GrantSummaryRow(
                        "ROLE_CLASS", g.getPermission().name(),
                        "طبقه «" + g.getFolderClass().getTitle() + "»",
                        g.getScopeFolder() == null ? "کل درخت" : "محدوده «" + g.getScopeFolder().getDisplayName() + "»",
                        role.getRoleName(),
                        countClassCoveredFolders(g.getFolderClass().getId(),
                                g.getScopeFolder() == null ? null : g.getScopeFolder().getPath())))
                .toList();

        String uploadPolicySummary;
        if (isAdminRole) {
            uploadPolicySummary = "مدیر سامانه — همه انواع فایل مجاز تا سقف سرور (" + uploadPolicyService.serverCapMb() + " مگابایت)";
        } else {
            Optional<Map<String, Long>> own = uploadPolicyService.roleLimits(roleId);
            uploadPolicySummary = own.map(limits -> "سیاست اختصاصی نقش (" + limits.size() + " پسوند مجاز)")
                    .orElse("سیاست عمومی سامانه");
        }

        List<UserOption> allHolders = userRepository.findHoldersOfRole(roleId).stream()
                .sorted(Comparator.comparing(u -> u.getUsername().toUpperCase(Locale.ROOT)))
                .map(u -> new UserOption(
                        u.getId(), u.getUsername(),
                        fullNameOf(u.getFirstName(), u.getLastName()),
                        u.getEnabled() == 1))
                .toList();

        int safeSize = Math.max(1, pageSize);
        int totalPages = Math.max(1, (int) Math.ceil((double) allHolders.size() / safeSize));
        int safePage = Math.clamp(page, 0, totalPages - 1);
        int from = safePage * safeSize;
        int to = Math.min(allHolders.size(), from + safeSize);
        List<UserOption> pageHolders = from >= allHolders.size() ? List.of() : allHolders.subList(from, to);

        ReviewInfo lastReview = latestReview(AccessReviewSubjectKind.ROLE, roleId);

        return new RoleAccessReport(
                role.getId(), role.getRoleName(), isFixed, isAdminRole,
                permissions, folderGrants, classGrants, uploadPolicySummary,
                pageHolders, safePage, totalPages, allHolders.size(), lastReview);
    }

    // ------------------------------------------------------------------ Question 4: What may this API key reach?

    public ApiKeyAccessReport whatApiKeyReaches(int apiKeyId) {
        ApiKey key = apiKeyRepository.findByIdWithFolders(apiKeyId)
                .orElseThrow(() -> new ResourceNotFoundException("api key not found: id=" + apiKeyId));

        Instant now = Instant.now(clock);
        User creator = key.getCreatedBy() == null ? null : userRepository.findById(key.getCreatedBy().getId()).orElse(null);

        List<GrantSummaryRow> folderGrants = key.getFolderGrants().stream()
                .filter(g -> g.getFolder().getPath() != null && !g.getFolder().getPath().startsWith("/0/"))
                .sorted(Comparator.comparingInt(g -> g.getFolder().getDepth()))
                .map(g -> new GrantSummaryRow(
                        "API_KEY_FOLDER", g.getPermission().name(),
                        labelOf(g.getFolder().getDisplayName(), g.getFolder().getKeyPath()),
                        "پوشه و زیرپوشه‌ها",
                        key.getTitle(),
                        countSubtreeOutsideBin(g.getFolder().getPath())))
                .toList();

        String uploadPolicySummary = uploadPolicyService.apiKeyLimits(apiKeyId)
                .map(limits -> "سیاست اختصاصی کلید (" + limits.size() + " پسوند مجاز)")
                .orElse("سیاست عمومی سامانه");

        ReviewInfo lastReview = latestReview(AccessReviewSubjectKind.API_KEY, apiKeyId);

        return new ApiKeyAccessReport(
                key.getId(), key.getTitle(), key.getKeyId(), key.getKind().name(),
                key.getEnabled() != null && key.getEnabled() == 1,
                key.isUsableAt(now),
                key.getExpiresAt(), key.getRevokedAt(), key.getLastUsedAt(),
                creator == null ? "-" : creator.getUsername(),
                creator == null ? "-" : fullNameOf(creator.getFirstName(), creator.getLastName()),
                creator != null && creator.getEnabled() == 1,
                key.isMayCreateFolders(), key.isMayDeleteFiles(), key.isMayDeleteFolders(),
                uploadPolicySummary, folderGrants, lastReview);
    }

    // ------------------------------------------------------------------ Question 5: What is open outside folder access?

    public OpenOutsideReport openOutsideFolderAccess(int publicPage, int sharePage, int pageSize) {
        Instant now = Instant.now(clock);
        int safeSize = Math.max(1, pageSize);

        Long totalPublic = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM file_info fi
                JOIN folder f ON f.id = fi.folder_id
                WHERE fi.state = 0 AND f.path NOT LIKE '/0/%'
                """, Map.of(), Long.class);
        long publicCount = totalPublic == null ? 0L : totalPublic;

        List<PublicFolderCount> publicByFolder = jdbc.query("""
                SELECT f.id, f.display_name, f.key_path, COUNT(fi.id) AS cnt
                FROM file_info fi
                JOIN folder f ON f.id = fi.folder_id
                WHERE fi.state = 0 AND f.path NOT LIKE '/0/%'
                GROUP BY f.id, f.display_name, f.key_path
                ORDER BY cnt DESC, UPPER(f.display_name) ASC
                LIMIT 50
                """, Map.of(), (rs, i) -> new PublicFolderCount(
                rs.getInt("id"),
                labelOf(rs.getString("display_name"), rs.getString("key_path")),
                rs.getLong("cnt")));

        int publicTotalPages = Math.max(1, (int) Math.ceil((double) publicCount / safeSize));
        int safePublicPage = Math.clamp(publicPage, 0, publicTotalPages - 1);

        List<PublicFileRow> publicFiles = jdbc.query("""
                SELECT fi.id, fi.file_name, f.display_name, f.key_path, u.username, fi.created_at
                FROM file_info fi
                JOIN folder f ON f.id = fi.folder_id
                JOIN app_user u ON u.id = fi.created_by
                WHERE fi.state = 0 AND f.path NOT LIKE '/0/%'
                ORDER BY fi.created_at DESC, fi.id DESC
                LIMIT :limit OFFSET :offset
                """, Map.of("limit", safeSize, "offset", safePublicPage * safeSize), (rs, i) -> new PublicFileRow(
                rs.getInt("id"),
                rs.getString("file_name"),
                labelOf(rs.getString("display_name"), rs.getString("key_path")),
                rs.getString("username"),
                rs.getTimestamp("created_at").toInstant()));

        MapSqlParameterSource shareParams = new MapSqlParameterSource("now", Timestamp.from(now));
        Long totalLinks = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM file_share_link l
                JOIN file_details fd ON fd.id = l.file_details_id
                JOIN file_info fi ON fi.id = fd.file_info_id
                JOIN folder f ON f.id = fi.folder_id
                WHERE l.revoked_at IS NULL
                  AND l.expires_at > :now
                  AND (l.max_downloads IS NULL OR l.download_count < l.max_downloads)
                  AND f.path NOT LIKE '/0/%'
                """, shareParams, Long.class);
        long liveLinkCount = totalLinks == null ? 0L : totalLinks;

        int shareTotalPages = Math.max(1, (int) Math.ceil((double) liveLinkCount / safeSize));
        int safeSharePage = Math.clamp(sharePage, 0, shareTotalPages - 1);

        shareParams.addValue("limit", safeSize).addValue("offset", safeSharePage * safeSize);
        List<LiveShareLinkRow> liveLinks = jdbc.query("""
                SELECT l.id, fi.id AS file_info_id, fd.file_name, fd.version,
                       f.display_name, f.key_path, u.username,
                       l.expires_at, l.password_hash, l.download_count, l.max_downloads
                FROM file_share_link l
                JOIN file_details fd ON fd.id = l.file_details_id
                JOIN file_info fi ON fi.id = fd.file_info_id
                JOIN folder f ON f.id = fi.folder_id
                JOIN app_user u ON u.id = l.created_by
                WHERE l.revoked_at IS NULL
                  AND l.expires_at > :now
                  AND (l.max_downloads IS NULL OR l.download_count < l.max_downloads)
                  AND f.path NOT LIKE '/0/%'
                ORDER BY l.expires_at ASC, l.id DESC
                LIMIT :limit OFFSET :offset
                """, shareParams, (rs, i) -> new LiveShareLinkRow(
                rs.getInt("id"),
                rs.getInt("file_info_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                labelOf(rs.getString("display_name"), rs.getString("key_path")),
                rs.getString("username"),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getString("password_hash") != null,
                rs.getInt("download_count"),
                rs.getObject("max_downloads", Integer.class)));

        return new OpenOutsideReport(
                publicCount, publicByFolder, publicFiles, safePublicPage, publicTotalPages,
                liveLinkCount, liveLinks, safeSharePage, shareTotalPages);
    }

    // ------------------------------------------------------------------ Findings tab

    public FindingsReport findings(int inactiveDays, int reviewMaxDays) {
        int safeInactiveDays = Math.clamp(inactiveDays, 1, 3650);
        int safeReviewDays = Math.clamp(reviewMaxDays, 1, 3650);
        Instant now = Instant.now(clock);
        Instant inactiveCutoff = now.minus(Duration.ofDays(safeInactiveDays));
        Instant reviewCutoff = now.minus(Duration.ofDays(safeReviewDays));

        // 1) Holders of ADMIN or access-changing permissions.
        Map<Integer, MutablePrivileged> privilegedMap = new LinkedHashMap<>();
        String privSql = """
                SELECT u.id, u.username, u.first_name, u.last_name, u.enabled,
                       r.role_name, p.permission_name
                FROM app_user u
                JOIN user_role ur ON ur.user_id = u.id
                JOIN role r ON r.id = ur.role_id
                LEFT JOIN permission_role pr ON pr.role_id = r.id
                LEFT JOIN permission p ON p.id = pr.permission_id
                WHERE UPPER(r.role_name) = UPPER(:adminRole)
                   OR p.permission_name IN (:sensitive)
                ORDER BY UPPER(u.username) ASC, p.permission_name ASC
                """;
        jdbc.query(privSql, Map.of("adminRole", ADMIN_ROLE, "sensitive", ACCESS_CHANGING_PERMISSIONS), rs -> {
            int uid = rs.getInt("id");
            String username = rs.getString("username");
            String fullName = fullNameOf(rs.getString("first_name"), rs.getString("last_name"));
            boolean enabled = rs.getInt("enabled") == 1;
            MutablePrivileged m = privilegedMap.computeIfAbsent(uid,
                    id -> new MutablePrivileged(id, username, fullName, enabled));
            if (ADMIN_ROLE.equalsIgnoreCase(rs.getString("role_name"))) {
                m.isAdmin = true;
            }
            String permName = rs.getString("permission_name");
            if (permName != null && ACCESS_CHANGING_PERMISSIONS.contains(permName)) {
                m.perms.add(permName);
            }
        });
        List<PrivilegedUserFinding> privilegedUsers = privilegedMap.values().stream()
                .map(m -> new PrivilegedUserFinding(m.userId, m.username, m.fullName, m.enabled,
                        m.isAdmin, List.copyOf(m.perms)))
                .toList();

        // Count grants per user (direct + role_folder + role_class_grant + ADMIN role).
        Map<Integer, Integer> grantCountsByUser = computeGrantCountsPerUser();
        Map<Integer, List<String>> roleNamesByUser = loadRoleNamesPerUser();
        Map<Integer, Instant> lastSignInByUser = loadLastSignIns();

        // 2) Disabled accounts holding grants or ADMIN.
        List<DisabledWithGrantsFinding> disabledWithGrants = new ArrayList<>();
        // 3) Enabled accounts with grants inactive for N days.
        List<InactiveWithGrantsFinding> inactiveWithGrants = new ArrayList<>();

        List<UserOption> allUsers = listUserOptions();
        for (UserOption u : allUsers) {
            int grantCount = grantCountsByUser.getOrDefault(u.id(), 0);
            if (grantCount <= 0) {
                continue;
            }
            if (!u.enabled()) {
                disabledWithGrants.add(new DisabledWithGrantsFinding(
                        u.id(), u.username(), u.fullName(), grantCount,
                        roleNamesByUser.getOrDefault(u.id(), List.of())));
            } else {
                Instant lastSignIn = lastSignInByUser.get(u.id());
                if (lastSignIn == null || lastSignIn.isBefore(inactiveCutoff)) {
                    inactiveWithGrants.add(new InactiveWithGrantsFinding(
                            u.id(), u.username(), u.fullName(), lastSignIn, grantCount));
                }
            }
        }

        // 4) API keys: unused, expired (not revoked), or created by a disabled account.
        List<ApiKeyFinding> apiKeyFindings = new ArrayList<>();
        for (ApiKey key : apiKeyRepository.findAllByOrderByCreatedAtDesc()) {
            if (key.getRevokedAt() != null) {
                continue;
            }
            List<String> issues = new ArrayList<>();
            if (key.getExpiresAt() != null && !key.getExpiresAt().isAfter(now)) {
                issues.add("منقضی شده و هنوز لغو (Revoke) نشده است");
            }
            if (key.getLastUsedAt() == null) {
                issues.add("هرگز استفاده نشده است");
            } else if (key.getLastUsedAt().isBefore(inactiveCutoff)) {
                issues.add("بیش از " + safeInactiveDays + " روز بدون استفاده");
            }
            if (key.getCreatedBy() != null && key.getCreatedBy().getEnabled() != 1) {
                issues.add("سازنده کلید غیرفعال است (" + key.getCreatedBy().getUsername() + ")");
            }
            if (!issues.isEmpty()) {
                apiKeyFindings.add(new ApiKeyFinding(
                        key.getId(), key.getTitle(), key.getKeyId(),
                        String.join("؛ ", issues), key.getLastUsedAt(), key.getExpiresAt()));
            }
        }

        // 5) Broad grants on Root (depth 0) or top-level (depth 1) folders.
        List<BroadGrantFinding> broadGrants = new ArrayList<>();
        jdbc.query("""
                SELECT 'ROLE' AS kind, r.id AS subject_id, r.role_name AS subject_label,
                       f.id AS folder_id, f.display_name, f.depth, rf.permission
                FROM role_folder rf
                JOIN role r ON r.id = rf.role_id
                JOIN folder f ON f.id = rf.folder_id
                WHERE f.depth <= 1 AND f.path NOT LIKE '/0/%' AND UPPER(r.role_name) <> UPPER(:adminRole)
                UNION ALL
                SELECT 'USER' AS kind, u.id AS subject_id, u.username AS subject_label,
                       f.id AS folder_id, f.display_name, f.depth, uf.permission
                FROM user_folder uf
                JOIN app_user u ON u.id = uf.user_id
                JOIN folder f ON f.id = uf.folder_id
                WHERE f.depth <= 1 AND f.path NOT LIKE '/0/%'
                UNION ALL
                SELECT 'API_KEY' AS kind, k.id AS subject_id, k.title AS subject_label,
                       f.id AS folder_id, f.display_name, f.depth, akf.permission
                FROM api_key_folder akf
                JOIN api_key k ON k.id = akf.api_key_id
                JOIN folder f ON f.id = akf.folder_id
                WHERE f.depth <= 1 AND f.path NOT LIKE '/0/%' AND k.revoked_at IS NULL
                ORDER BY depth ASC, kind ASC, subject_label ASC
                """, Map.of("adminRole", ADMIN_ROLE), rs -> {
            broadGrants.add(new BroadGrantFinding(
                    rs.getString("kind"), rs.getInt("subject_id"), rs.getString("subject_label"),
                    rs.getInt("folder_id"), rs.getString("display_name"), rs.getInt("depth"),
                    rs.getString("permission")));
        });

        // 6) Unused roles (no users assigned).
        List<RoleOption> unusedRoles = jdbc.query("""
                SELECT r.id, r.role_name
                FROM role r
                LEFT JOIN user_role ur ON ur.role_id = r.id
                WHERE ur.user_id IS NULL
                ORDER BY UPPER(r.role_name) ASC
                """, Map.of(), (rs, i) -> new RoleOption(rs.getInt("id"), rs.getString("role_name")));

        // 7) Live share links without password or expiring far in the future (> 30 days) / weak.
        List<LiveShareLinkRow> weakShareLinks = jdbc.query("""
                SELECT l.id, fi.id AS file_info_id, fd.file_name, fd.version,
                       f.display_name, f.key_path, u.username,
                       l.expires_at, l.password_hash, l.download_count, l.max_downloads
                FROM file_share_link l
                JOIN file_details fd ON fd.id = l.file_details_id
                JOIN file_info fi ON fi.id = fd.file_info_id
                JOIN folder f ON f.id = fi.folder_id
                JOIN app_user u ON u.id = l.created_by
                WHERE l.revoked_at IS NULL
                  AND l.expires_at > :now
                  AND (l.max_downloads IS NULL OR l.download_count < l.max_downloads)
                  AND f.path NOT LIKE '/0/%'
                  AND (l.password_hash IS NULL OR l.max_downloads IS NULL)
                ORDER BY l.expires_at DESC, l.id DESC
                LIMIT 100
                """, Map.of("now", Timestamp.from(now)), (rs, i) -> new LiveShareLinkRow(
                rs.getInt("id"),
                rs.getInt("file_info_id"),
                rs.getString("file_name"),
                rs.getInt("version"),
                labelOf(rs.getString("display_name"), rs.getString("key_path")),
                rs.getString("username"),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getString("password_hash") != null,
                rs.getInt("download_count"),
                rs.getObject("max_downloads", Integer.class)));

        // 8) Unreviewed roles and active API keys within reviewMaxDays.
        Map<String, Instant> latestReviews = loadLatestReviewTimestamps();

        List<UnreviewedSubjectFinding> unreviewedRoles = new ArrayList<>();
        for (RoleOption role : listRoleOptions()) {
            Instant reviewedAt = latestReviews.get("ROLE:" + role.id());
            if (reviewedAt == null || reviewedAt.isBefore(reviewCutoff)) {
                unreviewedRoles.add(new UnreviewedSubjectFinding("ROLE", role.id(), role.roleName(), reviewedAt));
            }
        }

        List<UnreviewedSubjectFinding> unreviewedApiKeys = new ArrayList<>();
        for (ApiKey key : apiKeyRepository.findAllByOrderByCreatedAtDesc()) {
            if (!key.isUsableAt(now)) {
                continue;
            }
            Instant reviewedAt = latestReviews.get("API_KEY:" + key.getId());
            if (reviewedAt == null || reviewedAt.isBefore(reviewCutoff)) {
                unreviewedApiKeys.add(new UnreviewedSubjectFinding("API_KEY", key.getId(),
                        key.getTitle() + " (" + key.getKeyId() + ")", reviewedAt));
            }
        }

        ReviewInfo overallReview = latestReview(AccessReviewSubjectKind.OVERALL, null);
        List<ReviewInfo> recentReviews = accessReviewRepository.findAllRecent().stream()
                .limit(15)
                .map(r -> toReviewInfo(r, r.getReviewedBy()))
                .toList();

        return new FindingsReport(
                safeInactiveDays, safeReviewDays,
                privilegedUsers, disabledWithGrants, inactiveWithGrants,
                apiKeyFindings, broadGrants, unusedRoles, weakShareLinks,
                unreviewedRoles, unreviewedApiKeys, overallReview, recentReviews);
    }

    // ------------------------------------------------------------------ Excel Export (privacy-safe)

    public byte[] exportExcel(String tab, Integer folderId, Integer userId, Integer roleId, Integer apiKeyId,
                              int inactiveDays, int reviewMaxDays) {
        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        String safeTab = tab == null ? "findings" : tab.strip().toLowerCase(Locale.ROOT);
        switch (safeTab) {
            case "folder" -> {
                if (folderId == null) {
                    throw new InvalidDataException("folderId is required");
                }
                FolderAccessReport r = whoReachesFolder(folderId, 0, 10_000);
                wb.addSheet("دسترسی کاربران به پوشه",
                        List.of("نام کاربری", "نام و نام خانوادگی", "وضعیت حساب", "سطح دسترسی مؤثر", "علت دسترسی"),
                        r.people().stream().map(p -> List.of(
                                p.username(), p.fullName(), p.enabled() ? "فعال" : "غیرفعال",
                                p.effectiveVerb(), String.join(" | ", p.reasons())
                        )).toList());
                wb.addSheet("کلیدهای API",
                        List.of("عنوان کلید", "شناسه کلید", "وضعیت", "سطح دسترسی", "علت دسترسی"),
                        r.apiKeys().stream().map(k -> List.of(
                                k.title(), k.keyId(), k.usable() ? "فعال" : "غیرفعال/منقضی",
                                k.effectiveVerb(), String.join(" | ", k.reasons())
                        )).toList());
            }
            case "user" -> {
                if (userId == null) {
                    throw new InvalidDataException("userId is required");
                }
                PersonAccessReport r = whatPersonReaches(userId);
                wb.addSheet("مجوزهای پوشه کاربر",
                        List.of("نام کاربری", "نام و نام خانوادگی", "نوع مجوز", "سطح", "هدف", "محدوده", "منبع", "تعداد پوشه‌های تحت پوشش"),
                        r.grants().stream().map(g -> List.of(
                                r.username(), r.fullName(), g.grantKind(), g.verb(),
                                g.targetLabel(), g.scopeLabel(), g.sourceLabel(), String.valueOf(g.coveredFolders())
                        )).toList());
                wb.addSheet("مجوزهای عملکردی",
                        List.of("نام کاربری", "مجوز", "نقش‌های منبع"),
                        r.permissions().stream().map(p -> List.of(
                                r.username(), p.permission(), String.join("، ", p.sourceRoles())
                        )).toList());
            }
            case "role" -> {
                if (roleId == null) {
                    throw new InvalidDataException("roleId is required");
                }
                RoleAccessReport r = whatRoleGrants(roleId, 0, 10_000);
                List<GrantSummaryRow> allGrants = new ArrayList<>();
                allGrants.addAll(r.folderGrants());
                allGrants.addAll(r.classGrants());
                wb.addSheet("مجوزهای پوشه نقش",
                        List.of("نقش", "نوع", "سطح", "هدف", "محدوده", "تعداد پوشه‌ها"),
                        allGrants.stream().map(g -> List.of(
                                r.roleName(), g.grantKind(), g.verb(), g.targetLabel(),
                                g.scopeLabel(), String.valueOf(g.coveredFolders())
                        )).toList());
                wb.addSheet("دارندگان نقش",
                        List.of("نام کاربری", "نام و نام خانوادگی", "وضعیت حساب"),
                        r.holders().stream().map(h -> List.of(
                                h.username(), h.fullName(), h.enabled() ? "فعال" : "غیرفعال"
                        )).toList());
            }
            case "key" -> {
                if (apiKeyId == null) {
                    throw new InvalidDataException("apiKeyId is required");
                }
                ApiKeyAccessReport r = whatApiKeyReaches(apiKeyId);
                wb.addSheet("دسترسی کلید API",
                        List.of("کلید", "شناسه کلید", "سطح", "پوشه", "تعداد پوشه‌های تحت پوشش"),
                        r.folderGrants().stream().map(g -> List.of(
                                r.title(), r.keyId(), g.verb(), g.targetLabel(), String.valueOf(g.coveredFolders())
                        )).toList());
            }
            case "open" -> {
                OpenOutsideReport r = openOutsideFolderAccess(0, 0, 10_000);
                wb.addSheet("فایل‌های عمومی",
                        List.of("نام فایل", "پوشه", "ایجادکننده", "تاریخ ایجاد"),
                        r.publicFiles().stream().map(f -> List.of(
                                f.fileName(), f.folderLabel(), f.createdByUsername(), formatInstant(f.createdAt())
                        )).toList());
                wb.addSheet("لینک‌های اشتراک فعال",
                        List.of("فایل", "نسخه", "پوشه", "سازنده", "انقضا", "رمزدار", "تعداد دانلود", "سقف دانلود"),
                        r.liveShareLinks().stream().map(l -> List.of(
                                l.fileName(), "V" + l.version(), l.folderLabel(), l.creatorUsername(),
                                formatInstant(l.expiresAt()), l.hasPassword() ? "بله" : "خیر",
                                String.valueOf(l.downloadCount()),
                                l.maxDownloads() == null ? "نامحدود" : String.valueOf(l.maxDownloads())
                        )).toList());
            }
            default -> {
                FindingsReport f = findings(inactiveDays, reviewMaxDays);
                wb.addSheet("دارندگان دسترسی حساس",
                        List.of("نام کاربری", "نام و نام خانوادگی", "وضعیت", "مدیر سامانه", "مجوزهای حساس"),
                        f.privilegedUsers().stream().map(p -> List.of(
                                p.username(), p.fullName(), p.enabled() ? "فعال" : "غیرفعال",
                                p.isAdmin() ? "بله" : "خیر", String.join("، ", p.sensitivePermissions())
                        )).toList());
                wb.addSheet("حساب‌های غیرفعال دارای مجوز",
                        List.of("نام کاربری", "نام و نام خانوادگی", "تعداد مجوزها", "نقش‌ها"),
                        f.disabledWithGrants().stream().map(d -> List.of(
                                d.username(), d.fullName(), String.valueOf(d.grantCount()),
                                String.join("، ", d.roles())
                        )).toList());
                wb.addSheet("حساب‌های بدون ورود اخیر",
                        List.of("نام کاربری", "نام و نام خانوادگی", "آخرین ورود", "تعداد مجوزها"),
                        f.inactiveWithGrants().stream().map(in -> List.of(
                                in.username(), in.fullName(),
                                in.lastSignInAt() == null ? "هرگز" : formatInstant(in.lastSignInAt()),
                                String.valueOf(in.grantCount())
                        )).toList());
                wb.addSheet("کلیدهای API نیازمند توجه",
                        List.of("عنوان کلید", "شناسه", "علت", "آخرین استفاده", "تاریخ انقضا"),
                        f.apiKeyFindings().stream().map(k -> List.of(
                                k.title(), k.keyId(), k.reason(),
                                k.lastUsedAt() == null ? "هرگز" : formatInstant(k.lastUsedAt()),
                                k.expiresAt() == null ? "بدون انقضا" : formatInstant(k.expiresAt())
                        )).toList());
                wb.addSheet("مجوزهای گسترده (ریشه و سطح ۱)",
                        List.of("نوع دارنده", "دارنده", "پوشه", "عمق", "سطح"),
                        f.broadGrants().stream().map(b -> List.of(
                                b.subjectKind(), b.subjectLabel(), b.folderLabel(),
                                String.valueOf(b.depth()), b.verb()
                        )).toList());
            }
        }
        return wb.toBytes();
    }

    // ------------------------------------------------------------------ internal helpers

    private long countSubtreeOutsideBin(String path) {
        if (path == null || path.startsWith("/0/")) {
            return 0L;
        }
        Long cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM folder WHERE path LIKE :p || '%' AND path NOT LIKE '/0/%'",
                Map.of("p", path), Long.class);
        return cnt == null ? 0L : cnt;
    }

    private long countClassCoveredFolders(int classId, String scopePath) {
        if (scopePath != null && scopePath.startsWith("/0/")) {
            return 0L;
        }
        if (scopePath == null) {
            Long cnt = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM folder
                    WHERE POSITION('/' || CAST(:classId AS VARCHAR) || '/' IN class_path) > 0
                      AND path NOT LIKE '/0/%'
                    """, Map.of("classId", classId), Long.class);
            return cnt == null ? 0L : cnt;
        }
        Long cnt = jdbc.queryForObject("""
                SELECT COUNT(*) FROM folder
                WHERE POSITION('/' || CAST(:classId AS VARCHAR) || '/' IN class_path) > 0
                  AND path LIKE :scopePath || '%'
                  AND path NOT LIKE '/0/%'
                """, Map.of("classId", classId, "scopePath", scopePath), Long.class);
        return cnt == null ? 0L : cnt;
    }

    private Instant lastSignInOf(int userId) {
        List<Instant> rows = jdbc.query("""
                SELECT MAX(occurred_at) AS last_at
                FROM sign_in_event
                WHERE user_id = :userId AND event = 'SIGNED_IN'
                """, Map.of("userId", userId), (rs, i) -> {
            Timestamp ts = rs.getTimestamp("last_at");
            return ts == null ? null : ts.toInstant();
        });
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<Integer, Instant> loadLastSignIns() {
        Map<Integer, Instant> map = new HashMap<>();
        jdbc.query("""
                SELECT user_id, MAX(occurred_at) AS last_at
                FROM sign_in_event
                WHERE user_id IS NOT NULL AND event = 'SIGNED_IN'
                GROUP BY user_id
                """, Map.of(), rs -> {
            Timestamp ts = rs.getTimestamp("last_at");
            if (ts != null) {
                map.put(rs.getInt("user_id"), ts.toInstant());
            }
        });
        return map;
    }

    private Map<Integer, Integer> computeGrantCountsPerUser() {
        Map<Integer, Integer> counts = new HashMap<>();
        jdbc.query("""
                SELECT user_id, COUNT(*) AS cnt FROM (
                    SELECT uf.user_id
                    FROM user_folder uf
                    JOIN folder f ON f.id = uf.folder_id
                    WHERE f.path NOT LIKE '/0/%'
                    UNION ALL
                    SELECT ur.user_id
                    FROM user_role ur
                    JOIN role_folder rf ON rf.role_id = ur.role_id
                    JOIN folder f ON f.id = rf.folder_id
                    WHERE f.path NOT LIKE '/0/%'
                    UNION ALL
                    SELECT ur.user_id
                    FROM user_role ur
                    JOIN role_class_grant g ON g.role_id = ur.role_id
                    UNION ALL
                    SELECT ur.user_id
                    FROM user_role ur
                    JOIN role r ON r.id = ur.role_id
                    WHERE UPPER(r.role_name) = UPPER(:adminRole)
                ) t
                GROUP BY user_id
                """, Map.of("adminRole", ADMIN_ROLE), rs -> {
            counts.put(rs.getInt("user_id"), rs.getInt("cnt"));
        });
        return counts;
    }

    private Map<Integer, List<String>> loadRoleNamesPerUser() {
        Map<Integer, List<String>> map = new HashMap<>();
        jdbc.query("""
                SELECT ur.user_id, r.role_name
                FROM user_role ur
                JOIN role r ON r.id = ur.role_id
                ORDER BY UPPER(r.role_name) ASC
                """, Map.of(), rs -> {
            map.computeIfAbsent(rs.getInt("user_id"), k -> new ArrayList<>())
                    .add(rs.getString("role_name"));
        });
        return map;
    }

    private Map<String, Instant> loadLatestReviewTimestamps() {
        Map<String, Instant> map = new HashMap<>();
        jdbc.query("""
                SELECT subject_kind, subject_id, MAX(reviewed_at) AS last_at
                FROM access_review
                GROUP BY subject_kind, subject_id
                """, Map.of(), rs -> {
            String kind = rs.getString("subject_kind");
            Integer subjectId = rs.getObject("subject_id", Integer.class);
            Timestamp ts = rs.getTimestamp("last_at");
            if (ts != null) {
                String key = subjectId == null ? kind : kind + ":" + subjectId;
                map.put(key, ts.toInstant());
            }
        });
        return map;
    }

    private ReviewInfo latestReview(AccessReviewSubjectKind kind, Integer subjectId) {
        return accessReviewRepository.findLatest(kind, subjectId)
                .map(r -> toReviewInfo(r, r.getReviewedBy()))
                .orElse(null);
    }

    private ReviewInfo toReviewInfo(AccessReview r, User reviewer) {
        return new ReviewInfo(
                r.getId(), r.getSubjectKind().name(), r.getSubjectId(),
                reviewer.getUsername(), fullNameOf(reviewer.getFirstName(), reviewer.getLastName()),
                r.getReviewedAt(), r.getNote());
    }

    private String buildPathLabel(Folder folder) {
        if (folder.getKind() == FolderKind.ROOT) {
            return folder.getDisplayName();
        }
        List<Folder> chain = folderService.ancestryOf(folder);
        if (chain.isEmpty()) {
            return folder.getDisplayName();
        }
        return chain.stream().map(Folder::getDisplayName).reduce((a, b) -> a + " / " + b)
                .orElse(folder.getDisplayName());
    }

    private static String labelOf(String displayName, String keyPath) {
        if (keyPath == null || keyPath.isBlank()) {
            return displayName;
        }
        return displayName + " [" + keyPath + "]";
    }

    private static String fullNameOf(String first, String last) {
        String a = first == null ? "" : first.strip();
        String b = last == null ? "" : last.strip();
        String joined = (a + " " + b).strip();
        return joined.isEmpty() ? "-" : joined;
    }

    private String formatInstant(Instant instant) {
        if (instant == null) {
            return "-";
        }
        return jalaliDate.format(instant);
    }

    private static final class MutablePersonAccess {
        final int userId;
        final String username;
        final String fullName;
        final boolean enabled;
        boolean adminBypass;
        FolderPermission effectiveVerb = FolderPermission.READ;
        final Set<String> reasons = new LinkedHashSet<>();

        MutablePersonAccess(int userId, String username, String fullName, boolean enabled) {
            this.userId = userId;
            this.username = username;
            this.fullName = fullName;
            this.enabled = enabled;
        }

        void mergeVerb(FolderPermission perm) {
            if (perm == FolderPermission.WRITE) {
                this.effectiveVerb = FolderPermission.WRITE;
            }
        }
    }

    private static final class MutableKeyAccess {
        final int apiKeyId;
        final String title;
        final String keyId;
        final boolean usable;
        FolderPermission effectiveVerb = FolderPermission.READ;
        final Set<String> reasons = new LinkedHashSet<>();

        MutableKeyAccess(int apiKeyId, String title, String keyId, boolean usable) {
            this.apiKeyId = apiKeyId;
            this.title = title;
            this.keyId = keyId;
            this.usable = usable;
        }

        void mergeVerb(FolderPermission perm) {
            if (perm == FolderPermission.WRITE) {
                this.effectiveVerb = FolderPermission.WRITE;
            }
        }
    }

    private static final class MutablePrivileged {
        final int userId;
        final String username;
        final String fullName;
        final boolean enabled;
        boolean isAdmin;
        final Set<String> perms = new TreeSet<>();

        MutablePrivileged(int userId, String username, String fullName, boolean enabled) {
            this.userId = userId;
            this.username = username;
            this.fullName = fullName;
            this.enabled = enabled;
        }
    }
}
