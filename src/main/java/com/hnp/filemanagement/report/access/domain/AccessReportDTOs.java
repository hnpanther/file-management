package com.hnp.filemanagement.report.access.domain;

import java.time.Instant;
import java.util.List;

/**
 * Immutable read models for the Access Report (roadmap 13.7, ISO 27001 A.5.15–A.5.18).
 *
 * <p>By privacy design, user rows carry only {@code id}, {@code username}, {@code fullName}, and
 * {@code enabled} — never national code, phone number, or email address.
 */
public final class AccessReportDTOs {

    private AccessReportDTOs() {
    }

    public record ReviewInfo(int id, String subjectKind, Integer subjectId,
                             String reviewerUsername, String reviewerFullName,
                             Instant reviewedAt, String note) {
    }

    public record FolderOption(int id, String displayName, String pathLabel, int depth) {
    }

    public record UserOption(int id, String username, String fullName, boolean enabled) {
    }

    public record RoleOption(int id, String roleName) {
    }

    public record ApiKeyOption(int id, String title, String keyId, boolean usable) {
    }

    // ---- Question 1: Who may reach this folder? ----

    public record PersonFolderAccessRow(int userId, String username, String fullName, boolean enabled,
                                        String effectiveVerb, boolean adminBypass, List<String> reasons) {
    }

    public record ApiKeyFolderAccessRow(int apiKeyId, String title, String keyId, boolean usable,
                                        String effectiveVerb, List<String> reasons) {
    }

    public record FolderAccessReport(int folderId, String displayName, String pathLabel, String classTitle,
                                     boolean inRecycleBin,
                                     List<PersonFolderAccessRow> people, int peoplePage, int peopleTotalPages,
                                     long peopleTotal,
                                     List<ApiKeyFolderAccessRow> apiKeys,
                                     ReviewInfo lastReview) {
    }

    // ---- Question 2: What may this person reach, and do? ----

    public record PermissionSourceRow(String permission, List<String> sourceRoles) {
    }

    public record GrantSummaryRow(String grantKind, String verb, String targetLabel, String scopeLabel,
                                  String sourceLabel, long coveredFolders) {
    }

    public record PersonAccessReport(int userId, String username, String fullName, boolean enabled,
                                     boolean isAdmin, Instant lastSignInAt,
                                     List<RoleOption> roles,
                                     List<PermissionSourceRow> permissions,
                                     List<GrantSummaryRow> grants,
                                     ReviewInfo lastReview) {
    }

    // ---- Question 3: What does this role give, and to whom? ----

    public record RoleAccessReport(int roleId, String roleName, boolean fixedRole, boolean isAdminRole,
                                   List<String> permissions,
                                   List<GrantSummaryRow> folderGrants,
                                   List<GrantSummaryRow> classGrants,
                                   String uploadPolicySummary,
                                   List<UserOption> holders, int holdersPage, int holdersTotalPages,
                                   long holdersTotal,
                                   ReviewInfo lastReview) {
    }

    // ---- Question 4: What may this API key reach? ----

    public record ApiKeyAccessReport(int apiKeyId, String title, String keyId, String kind,
                                     boolean enabled, boolean usable, Instant expiresAt, Instant revokedAt,
                                     Instant lastUsedAt, String creatorUsername, String creatorFullName,
                                     boolean creatorEnabled,
                                     boolean mayCreateFolders, boolean mayDeleteFiles, boolean mayDeleteFolders,
                                     String uploadPolicySummary,
                                     List<GrantSummaryRow> folderGrants,
                                     ReviewInfo lastReview) {
    }

    // ---- Question 5: What is open outside folder access? ----

    public record PublicFolderCount(int folderId, String folderLabel, long fileCount) {
    }

    public record PublicFileRow(int fileInfoId, String fileName, String folderLabel,
                                String createdByUsername, Instant createdAt) {
    }

    public record LiveShareLinkRow(int linkId, int fileInfoId, String fileName, int version,
                                   String folderLabel, String creatorUsername,
                                   Instant expiresAt, boolean hasPassword,
                                   int downloadCount, Integer maxDownloads) {
    }

    public record OpenOutsideReport(long totalPublicFiles,
                                    List<PublicFolderCount> publicByFolder,
                                    List<PublicFileRow> publicFiles, int publicPage, int publicTotalPages,
                                    long totalLiveShareLinks,
                                    List<LiveShareLinkRow> liveShareLinks, int sharePage, int shareTotalPages) {
    }

    // ---- Findings tab ----

    public record PrivilegedUserFinding(int userId, String username, String fullName, boolean enabled,
                                        boolean isAdmin, List<String> sensitivePermissions) {
    }

    public record DisabledWithGrantsFinding(int userId, String username, String fullName, int grantCount,
                                            List<String> roles) {
    }

    public record InactiveWithGrantsFinding(int userId, String username, String fullName, Instant lastSignInAt,
                                            int grantCount) {
    }

    public record ApiKeyFinding(int apiKeyId, String title, String keyId, String reason,
                                Instant lastUsedAt, Instant expiresAt) {
    }

    public record BroadGrantFinding(String subjectKind, int subjectId, String subjectLabel,
                                    int folderId, String folderLabel, int depth, String verb) {
    }

    public record UnreviewedSubjectFinding(String subjectKind, int subjectId, String subjectLabel,
                                           Instant lastReviewedAt) {
    }

    public record FindingsReport(int inactiveDays, int reviewMaxDays,
                                 List<PrivilegedUserFinding> privilegedUsers,
                                 List<DisabledWithGrantsFinding> disabledWithGrants,
                                 List<InactiveWithGrantsFinding> inactiveWithGrants,
                                 List<ApiKeyFinding> apiKeyFindings,
                                 List<BroadGrantFinding> broadGrants,
                                 List<RoleOption> unusedRoles,
                                 List<LiveShareLinkRow> weakShareLinks,
                                 List<UnreviewedSubjectFinding> unreviewedRoles,
                                 List<UnreviewedSubjectFinding> unreviewedApiKeys,
                                 ReviewInfo overallReview,
                                 List<ReviewInfo> recentReviews) {
    }
}
