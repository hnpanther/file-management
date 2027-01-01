package com.hnp.filemanagement.identity.domain;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.hnp.filemanagement.identity.domain.PermissionEnum.*;

/**
 * The permissions sorted into the jobs people are given, for the role page only (issue 19).
 *
 * <p><b>Nothing enforces a group.</b> A role still holds individual permissions, and every
 * {@code @PreAuthorize} still names one. A group is a shortcut on the role page: ticking it ticks
 * its members, unticking it unticks them, and what is saved is the members, exactly as if each had
 * been ticked by hand. So a group can be regrouped, renamed or split without a migration, and a
 * role saved before a group changed keeps what it has.
 *
 * <p>Every assignable permission is in exactly one group - {@code PermissionGroupTest} fails
 * otherwise, so a new {@link PermissionEnum} constant has to be placed here when it is added.
 * {@link #NOT_ASSIGNABLE} is the exception list: {@code ADMIN} is the wildcard held by the role of
 * that name, and {@code API_KEY} is given to API keys by the filter that authenticates them; neither
 * is offered on the role page.
 *
 * <p>The title and the description of each group are in {@code messages.properties} under
 * {@code permissionGroup.{NAME}.title} and {@code .description}.
 */
public enum PermissionGroup {

    /** Seeing folders and files, opening a file's page, downloading - where the folder access allows. */
    FILE_READ(FILE_EXPLORER_PAGE, FILE_TREE_PAGE, FILE_INFO_PAGE, GET_ALL_FILE_INFO_PAGE,
            DOWNLOAD_FILE, REST_GET_FOLDER_CONTENT,
            REST_SEARCH_FOLDER_CONTENT, REST_GET_FILE_TREE, REST_SEARCH_FILE_TREE, SHARED_WITH_ME_PAGE),

    /** Uploading, new versions and formats, editing a description, moving a file, check-out/check-in. */
    FILE_WRITE(CREATE_FILE_PAGE, SAVE_NEW_FILE, SAVE_NEW_FILE_DETAILS_PAGE, SAVE_NEW_FILE_DETAILS,
            REST_UPDATE_FILE_INFO_DESCRIPTION, REST_MOVE_FILE_INFO, CHECK_OUT_FILE, WHO_HAS_ACCESS),

    /** Breaking another user's active file check-out lock (roadmap 13.4). */
    FILE_LOCK_ADMIN(FORCE_UNLOCK_FILE),

    /** Making a file or a version public or private. */
    FILE_PUBLISH(REST_CHANGE_FILE_INFO_STATE, REST_CHANGE_STATE_FILE_DETAILS),

    /** Seeing each version's external id on the file page - for whoever sets up an integration. */
    FILE_EXTERNAL_ID(VIEW_FILE_EXTERNAL_ID),

    /** The history of every file, deleted ones included, and each file's own on its page. */
    FILE_HISTORY(FILE_HISTORY_PAGE),

    /** Who downloaded which file, when and from which address, and each file's own on its page. */
    FILE_DOWNLOADS(FILE_DOWNLOADS_PAGE),

    /** Editing a file's metadata on its page (roadmap 12.2); seeing it needs only the file page. */
    FILE_METADATA(EDIT_FILE_METADATA),

    /** The files and folders of a class listed by the fields of its metadata form. */
    METADATA_RECORDS(METADATA_RECORDS_PAGE),

    /** Editing a folder's metadata, and the queue of folders still to be described (roadmap 12.3). */
    FOLDER_METADATA(EDIT_FOLDER_METADATA, FOLDER_METADATA_QUEUE_PAGE),

    /** Searching the text of files - only those in folders the person may read (roadmap 11.2). */
    FILE_CONTENT_SEARCH(SEARCH_FILE_CONTENTS),

    /** The status of reading contents, and queuing a failed reading again. */
    CONTENT_EXTRACTION(CONTENT_EXTRACTION_PAGE, RETRY_CONTENT_EXTRACTION),

    /** Whether the files of a folder and of those below it are read for the search in contents (2.16.0). */
    FOLDER_CONTENT_READING(SET_FOLDER_CONTENT_READING),

    /** The reports on the files - counted over the folders the person may read (roadmap 12.9). */
    REPORTS(REPORTS_PAGE),

    /** The folder classes themselves - defined, changed, deleted (roadmap Phase 14). */
    FOLDER_CLASSES_ADMIN(FOLDER_CLASSES_PAGE, SAVE_FOLDER_CLASS, DELETE_FOLDER_CLASS),

    /** A folder's class set, and the classes' rules applied below a folder, where the person may write (roadmap Phase 14). */
    FOLDER_CLASS_SET(SET_FOLDER_CLASS),

    /** Deleting a file, or one of its versions - into the recycle bin since 2.18.0. */
    FILE_DELETE(REST_DELETE_FILE_INFO, REST_DELETE_FILE_DETAILS),

    /**
     * The recycle bin (2.18.0): what was deleted from where the person may write, and bringing it back - every
     * account's, as deleting is: a delete one cannot undo is the worse half.
     */
    TRASH(TRASH_PAGE, RESTORE_FROM_TRASH),

    /** Removing from the recycle bin for good - what the person may restore; kept apart: nothing comes back. */
    TRASH_PURGE(PURGE_TRASH),

    /**
     * Webhooks (2.19.0): the subscriptions that send what happens to files to another system - every file under
     * their folder, whatever the subscriber may read; an administrator's.
     */
    WEBHOOKS_ADMIN(WEBHOOKS_PAGE, SAVE_WEBHOOK, DELETE_WEBHOOK),

    /** Creating, renaming, moving and deleting empty folders. */
    FOLDER_MANAGE(REST_CREATE_FOLDER, REST_RENAME_FOLDER, REST_MOVE_FOLDER, REST_DELETE_FOLDER, REST_GET_TAG_GROUPS),

    /** Deleting a folder with everything beneath it - kept apart because it is the most destructive. */
    FOLDER_DELETE_TREE(REST_DELETE_FOLDER_TREE),

    /** Making temporary share links to files one may read, and seeing one's own. */
    SHARE_LINKS(CREATE_SHARE_LINK, SHARE_LINKS_PAGE),

    /** Seeing and revoking everybody's share links. */
    SHARE_LINKS_ADMIN(REVOKE_SHARE_LINK),

    /**
     * Giving a person, a role or a unit access to one file or folder, and taking it back (roadmap 13.25). Not in USER: who
     * may open a document to somebody the folders keep it from is decided, not everybody's.
     */
    ACCESS_SHARES(GIVE_ACCESS),

    /** The user pages: list, create, edit, passwords, roles, enabling, personal folders and quotas. */
    USERS_ADMIN(GET_ALL_USER_PAGE, CREATE_NEW_USER_PAGE, SAVE_NEW_USER, UPDATE_USER_PAGE, SAVE_UPDATED_USER,
            VIEW_USER_PROFILE, CHANGE_USER_PASSWORD_PAGE, CHANGE_USER_PASSWORD, USER_ROLE_PAGE,
            SAVE_UPDATED_USER_ROLE, REST_CHANGE_USER_ENABLED, REST_CHANGE_USER_LOGIN_TYPE,
            CREATE_USER_HOME, SET_FOLDER_QUOTA),

    /** The sign-ins locked by wrong passwords: seeing them, with where the attempts came from, and unlocking one. */
    SIGN_IN_LOCKS(LOCKED_SIGN_INS_PAGE, UNLOCK_SIGN_IN),

    /** Who is signed in, with their sessions - and ending one, or all of a person's (2.16.0). */
    ONLINE_USERS(ONLINE_USERS_PAGE, END_USER_SESSION),

    /** The history of signing in and out (2.17.1). */
    SIGN_IN_HISTORY(SIGN_IN_HISTORY_PAGE),

    /** The role pages: list, create, copy, edit. */
    ROLES_ADMIN(GET_ALL_ROLE_PAGE, CREATE_ROLE_PAGE, SAVE_NEW_ROLE, COPY_ROLE, UPDATE_ROLE_PAGE, SAVE_UPDATED_ROLE,
            REST_GET_FOLDER_GRANT_TREE),

    /** The settings pages: upload policy, content kinds, general settings, tag groups, integrity checks. */
    SETTINGS_ADMIN(UPLOAD_POLICY_PAGE, SAVE_UPLOAD_POLICY, CONTENT_KIND_PAGE, SAVE_CONTENT_KIND,
            DELETE_CONTENT_KIND, GENERAL_SETTINGS_PAGE, SAVE_GENERAL_SETTINGS, TAG_GROUP_PAGE,
            SAVE_TAG_GROUP, DELETE_TAG_GROUP, RUN_INTEGRITY_CHECK),

    /** The API key pages and the API documentation. */
    API_KEYS_ADMIN(GET_ALL_API_KEY_PAGE, CREATE_API_KEY_PAGE, SAVE_NEW_API_KEY, UPDATE_API_KEY_PAGE,
            SAVE_UPDATED_API_KEY, REVOKE_API_KEY, API_KEY_ACTIVITY_PAGE, VIEW_API_DOCS, RENEW_API_KEY,
            REISSUE_API_KEY),

    /** The v1 API: held by every API key, and of no use to a person - the API takes keys only (issue 130). */
    API_V1(API_HEALTH_TEST, API_SAVE_NEW_FILE, API_PUBLISH_FILE, API_DELETE_FILE_DETAILS, API_DOWNLOAD_FILE,
            API_GET_METADATA, API_SET_METADATA, API_SEARCH_METADATA, API_SEARCH_FILE_CONTENTS,
            API_GET_ACCESS, API_GIVE_ACCESS),

    /** Document Control core workspace: dashboard, task inbox, approved unit documents library, and draft submission (granted to USER). */
    DOC_CONTROL_CORE(DOC_CONTROL_DASHBOARD_PAGE, DOC_CONTROL_INBOX_PAGE, DOC_CONTROL_APPROVED_DOCS_PAGE, DOC_CONTROL_SUBMIT_DRAFT),

    /** Controlled documents, lifecycle publishing, and confidentiality tiers (roadmap 8.19, 8.26). */
    DOC_CONTROL_MANAGEMENT(DOC_CONTROL_DOCUMENT_PAGE, DOC_CONTROL_DOCUMENT_MANAGE, DOC_CONTROL_DOCUMENT_PUBLISH,
            DOC_CONTROL_READ_CONFIDENTIAL, DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL),

    /** Document Control base administration: organizational units, document types, and unit grants (roadmap 8.15, 8.26). */
    DOC_CONTROL_ADMIN(DOC_CONTROL_SETTINGS_MANAGE),
    DOC_CONTROL_COORDINATION(DOC_CONTROL_COORDINATE),

    /** Filling published Word (.docx) templates to generate documents directly into DMS folders (granted to USER, roadmap 8.27). */
    WORD_TEMPLATES_USE(WORD_TEMPLATE_USE),

    /** Creating, editing, uploading raw .docx files, and publishing Word templates (roadmap 8.27). */
    WORD_TEMPLATES_ADMIN(WORD_TEMPLATE_MANAGE),

    /** Mounting folders as a network drive over WebDAV (/dav/**) in Windows Explorer / Office (roadmap 13.19). */
    WEBDAV(WEBDAV_ACCESS),

    /** Access report and periodic ISO 27001 access review sign-off (/settings/access, roadmap 13.7). */
    ACCESS_REPORT(ACCESS_REPORT_PAGE, ACCESS_REPORT_REVIEW),

    /** How long files are kept, legal holds, and deleting what the time is up for (/settings/retention, roadmap 13.5). */
    RETENTION(RETENTION_PAGE, MANAGE_RETENTION_RULES, MANAGE_LEGAL_HOLDS, DISPOSE_FILES),

    /** What the application watches about itself, and its alerts (/settings/monitoring, roadmap 13.8). */
    MONITORING(MONITORING_PAGE);

    /** Held, never offered on the role page; see the class comment. */
    public static final Set<PermissionEnum> NOT_ASSIGNABLE = Collections.unmodifiableSet(EnumSet.of(ADMIN, API_KEY));

    private final List<PermissionEnum> members;

    PermissionGroup(PermissionEnum... members) {
        this.members = List.of(members);
    }

    /** The permissions ticking this group ticks, in the order the page lists them. */
    public List<PermissionEnum> members() {
        return members;
    }

    /** The group a permission belongs to; empty for {@link #NOT_ASSIGNABLE} ones. */
    public static Optional<PermissionGroup> of(PermissionEnum permission) {
        return Arrays.stream(values()).filter(group -> group.members.contains(permission)).findFirst();
    }

    /** Every permission the role page offers: all of them but {@link #NOT_ASSIGNABLE}. */
    public static Set<PermissionEnum> assignable() {
        Set<PermissionEnum> all = EnumSet.allOf(PermissionEnum.class);
        all.removeAll(NOT_ASSIGNABLE);
        return all;
    }

    /** The members of several groups, as one set. */
    public static Set<PermissionEnum> membersOf(PermissionGroup... groups) {
        Set<PermissionEnum> members = EnumSet.noneOf(PermissionEnum.class);
        for (PermissionGroup group : groups) {
            members.addAll(group.members);
        }
        return members;
    }
}
