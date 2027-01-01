package com.hnp.filemanagement.identity.domain;

public enum PermissionEnum {

    ADMIN,

    // FileController @RequestMapping("/files") ===========================================================
    //@GetMapping("create")
    CREATE_FILE_PAGE,
    //@PostMapping
    SAVE_NEW_FILE,
    //@GetMapping("tree")
    FILE_TREE_PAGE,
    //@GetMapping("explorer")
    FILE_EXPLORER_PAGE,
    //@GetMapping("file-info/{id}")
    FILE_INFO_PAGE,
    //@GetMapping("file-info")
    GET_ALL_FILE_INFO_PAGE,
    //@GetMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}/download")
    //@GetMapping("/files/folders/{folderId}/archive")  - every file of a folder its reader may read, as one ZIP
    DOWNLOAD_FILE,
    //Not an endpoint of its own: on @GetMapping("file-info/{id}"), shows each revision's external id -
    //the id the v1 API takes since 2.4.0 - with a copy button. Hidden from everyone without it; ADMIN
    //holds it as it holds every assignable permission (FixedRole).
    VIEW_FILE_EXTERNAL_ID,
    //@GetMapping("history") - the history of every file: who uploaded, changed or deleted what, when,
    //with which API key - deleted files included (2.5.0). Also shows a file's own history on its page.
    FILE_HISTORY_PAGE,
    //@GetMapping("downloads") - who downloaded which file, when, from which address: a person, an
    //API key, a share link or nobody (2.7.0). Also shows a file's own downloads on its page.
    FILE_DOWNLOADS_PAGE,

    //@GetMapping("file-info/{fileInfoId}/file-details/create")
    SAVE_NEW_FILE_DETAILS_PAGE,

    SAVE_NEW_FILE_DETAILS,

    // ===================================================================================================

    // MetadataController @RequestMapping("/files") (roadmap 12.2, 12.3 - 2.13.0) ==========================
    //@GetMapping("file-info/{fileInfoId}/metadata"), @PostMapping("file-info/{fileInfoId}/metadata") - a file's
    //metadata, every format of its newest version; @GetMapping("file-details/{fileDetailsId}/metadata"),
    //@PostMapping("file-details/{fileDetailsId}/metadata") - one revision's; edited on the web, WRITE on the
    //file's folder as well. Reading it needs nothing more than the file page does.
    EDIT_FILE_METADATA,

    //@GetMapping("folders/{folderId}/metadata"), @PostMapping("folders/{folderId}/metadata") - a folder's
    //metadata, and its changes, edited on the web; WRITE on the folder as well. The page is shown to
    //FILE_EXPLORER_PAGE too, without the form, where the folder may be read.
    EDIT_FOLDER_METADATA,

    //@GetMapping("folders/{folderId}/undescribed") - a folder's children that have no metadata yet,
    //newest first: what the ERP's uploads made and a person is still to describe
    FOLDER_METADATA_QUEUE_PAGE,

    // MetadataRecordsController @RequestMapping("/files/metadata-records")
    //@GetMapping, @GetMapping("excel") - the folders and the files of a folder class by the fields of its metadata form,
    //and those that do not fit it; only what the person may read
    METADATA_RECORDS_PAGE,

    // ===================================================================================================

    // ContentSearchController @RequestMapping("/files") (roadmap 11.2 - 2.15.0) ==========================
    //@GetMapping("content-search") - search the text of files, read by Tika: each result with the pages it
    //matched on; only files in folders the person may read. Given on its own, not with USER. Since 12.8 the
    //advanced search too - a folder and those below it, the name, the metadata, kinds, dates - and
    //@GetMapping("content-search/folders"), the folders its chooser offers (those the person may walk into).
    SEARCH_FILE_CONTENTS,

    // ContentExtractionController @RequestMapping("/settings/content-extraction") (roadmap 11.2 - 2.15.0) ===
    //@GetMapping - how many revisions are read, waiting, failed; whether the worker runs and Tika answers;
    //the failures with their reason (of files the person may open)
    CONTENT_EXTRACTION_PAGE,

    //@PostMapping("{fileDetailsId}/retry"), @PostMapping("retry-failed") - a failed reading queued again
    RETRY_CONTENT_EXTRACTION,

    // FolderReadingController @RequestMapping("/files/folders/{folderId}/content-reading") (2.16.0) ==========
    //@PostMapping - whether the files of a folder, and of the folders below it, are read for the search in
    //contents: follow the folder above, on, or off (and in the folder, write access); the page itself is
    //shown with CONTENT_EXTRACTION_PAGE as well
    SET_FOLDER_CONTENT_READING,

    // ReportController @RequestMapping("/reports") (roadmap 12.9 - 2.16.0) =================================
    //@GetMapping, @GetMapping("{slug}"), @GetMapping("{slug}/csv") - the reports on the files: totals, folders,
    //growth, kinds, the largest, versions, uploaders, downloads, cold and duplicate files, quotas, coverage,
    //integrity - each counted over the folders the person may read, each table as CSV. Given on its own.
    REPORTS_PAGE,

    //@PostMapping("/reports/integrity/run") - trigger an on-demand SHA-256 integrity scan over stored blobs (roadmap 13.2)
    RUN_INTEGRITY_CHECK,

    // ===================================================================================================

    // RoleController ===================================================================================
    //@GetMapping("/roles/create")
    CREATE_ROLE_PAGE,
    //@PostMapping("/roles")
    SAVE_NEW_ROLE,
    //@GetMapping("/roles/{roleId}")
    UPDATE_ROLE_PAGE,
    //@PostMapping("/roles/{roleId}/permissions"), @PostMapping("/roles/{roleId}/folders") - the role page's
    //first two tabs, each saved on its own; the third, @PostMapping("/roles/{roleId}/upload-policy"),
    //needs SAVE_UPLOAD_POLICY as well. Refused for the fixed roles ADMIN and USER (FixedRole).
    SAVE_UPDATED_ROLE,
    //@PostMapping("/roles/{roleId}/copy") - a new role with the source's permissions, folder grants
    //and own upload policy; a copy of ADMIN gets every assignable permission (FixedRole.everything)
    COPY_ROLE,
    //@GetMapping("/roles")
    GET_ALL_ROLE_PAGE,

    // ===================================================================================================

    // UploadPolicyController @RequestMapping("/settings/upload") =======================================

    //@GetMapping - the system-wide upload policy page; also unlocks the role page's own-policy section,
    //and the API key page's (roadmap 12.7)
    UPLOAD_POLICY_PAGE,
    //@PostMapping - saves the system-wide policy; with SAVE_UPDATED_ROLE, a role's own policy too; with
    //SAVE_NEW_API_KEY or SAVE_UPDATED_API_KEY, an API key's own (roadmap 12.7)
    SAVE_UPLOAD_POLICY,

    // ===================================================================================================

    // ContentKindController @RequestMapping("/settings/content-kinds") ================================

    //@GetMapping, and @PostMapping("/probe") - the catalogue page and the sample probe, which stores nothing
    CONTENT_KIND_PAGE,
    //@PostMapping - adds a custom kind
    SAVE_CONTENT_KIND,
    //@PostMapping("/{extension}/delete")
    DELETE_CONTENT_KIND,

    // ------------------------------------------------------------------ GeneralSettingsController - /settings/general

    //@GetMapping - the general settings page
    GENERAL_SETTINGS_PAGE,
    //@PostMapping - saves the general settings
    SAVE_GENERAL_SETTINGS,

    // ------------------------------------------------------------------ TagGroupController - /settings/tag-groups

    //@GetMapping - the tag groups (the "general tags") a top-level folder may carry
    TAG_GROUP_PAGE,
    //@PostMapping, @PostMapping("/{id}") - create, rename or re-title a group
    SAVE_TAG_GROUP,
    //@PostMapping("/{id}/delete") - delete an unused group
    DELETE_TAG_GROUP,

    // ------------------------------------------------------------------ FolderClassController - /settings/folder-classes (roadmap Phase 14)

    //@GetMapping, @GetMapping("new"), @GetMapping("{id}") - the folder classes: each with its template, its rule for
    //other children, whether it is container only, and how many folders carry it
    FOLDER_CLASSES_PAGE,
    //@PostMapping, @PostMapping("{id}") - define a class, or change one; applies to what is made from then on
    SAVE_FOLDER_CLASS,
    //@PostMapping("{id}/delete") - delete a class no folder, grant or other class uses
    DELETE_FOLDER_CLASS,

    // FolderClassAssignController @RequestMapping("/files/folders/{folderId}/class") (roadmap Phase 14) ==========
    //@PostMapping - give a folder a class, or take it away (and write access on the folder); @PostMapping("apply/preview"),
    //@PostMapping("apply") - the classes' rules applied to the folders below it. The page is shown with
    //FOLDER_CLASSES_PAGE as well. Giving a folder a class gives it to every role granted that class.
    SET_FOLDER_CLASS,

    // ------------------------------------------------------------------ SignInLockController - /settings/locked-sign-ins

    //@GetMapping - the usernames locked by wrong passwords, or with failures counted, and the
    //addresses the attempts came from (roadmap 12.1)
    LOCKED_SIGN_INS_PAGE,
    //@PostMapping("/unlock") - lift one name's lock early; an account holding ADMIN asks ADMIN
    UNLOCK_SIGN_IN,

    // ------------------------------------------------------------------ OnlineUserController - /settings/online-users

    //@GetMapping - who is signed in: each person's sessions, when and where each signed in, the browser,
    //the last request (2.16.0)
    ONLINE_USERS_PAGE,
    //@PostMapping("/end"), @PostMapping("/end-all") - end one session, or all of a person's; an account
    //holding ADMIN asks ADMIN
    END_USER_SESSION,

    // ------------------------------------------------------------------ SignInHistoryController - /settings/sign-ins

    //@GetMapping - the history of signing in and out (2.17.1): every sign-in, refusal (the form, and the v1 API's
    //password), sign-out and ended or expired session - who, when, from which address and browser, and why a refusal
    SIGN_IN_HISTORY_PAGE,

    // ------------------------------------------------------------------ TrashController - /files/trash (2.18.0)

    //@GetMapping - the recycle bin: what was deleted from the folders the person may write in, newest first
    TRASH_PAGE,
    //@PostMapping("/{entryId}/restore") - bring an entry back, to where it was or to a folder chosen
    RESTORE_FROM_TRASH,
    //@PostMapping("/{entryId}/purge"), @PostMapping("/purge-older") - remove entries for good, one or every one older
    //than a date the person may restore; nothing comes back after it
    PURGE_TRASH,

    // ------------------------------------------------------------------ WebhookController - /settings/webhooks (2.19.0)

    //@GetMapping, @GetMapping("/{id}"), @GetMapping("/{id}/deliveries") - the subscriptions, one of them, its deliveries
    WEBHOOKS_PAGE,
    //@PostMapping, @PostMapping("/{id}"), @PostMapping("/{id}/rotate-secret"), @PostMapping("/{id}/pause"),
    //@PostMapping("/{id}/resume"), @PostMapping("/{id}/test"), @PostMapping("/{id}/retry") - make, change, rotate the
    //secret of, pause, resume, test a subscription and send a given-up delivery again
    SAVE_WEBHOOK,
    //@PostMapping("/{id}/delete") - a subscription, with every delivery of it
    DELETE_WEBHOOK,

    // ===================================================================================================

    // UserController @RequestMapping("/users")===========================================================

    //@GetMapping("/create")
    CREATE_NEW_USER_PAGE,
    //@PostMapping
    SAVE_NEW_USER,
    //@GetMapping("{userId}/edit")
    UPDATE_USER_PAGE,
    //@GetMapping("{userId}")
    VIEW_USER_PROFILE,
    //@GetMapping("{userId}/change-password")
    CHANGE_USER_PASSWORD_PAGE,
    //@PostMapping("{userId}/change-password")
    CHANGE_USER_PASSWORD,
    //@PostMapping("{userId}")
    SAVE_UPDATED_USER,
    //@GetMapping("{userId}/roles")
    USER_ROLE_PAGE,
    //@PostMapping("{userId}/roles")
    SAVE_UPDATED_USER_ROLE,
    //@GetMapping
    GET_ALL_USER_PAGE,

    // ===================================================================================================

    // FileResource @RequestMapping("/resource/files")====================================================
    //@DeleteMapping("file-info/{fileInfoId}")
    REST_DELETE_FILE_INFO,

    //@PutMapping("file-info/{fileInfoId}")
    REST_UPDATE_FILE_INFO_DESCRIPTION,
    //@PutMapping("file-info/{fileInfoId}/change-state")
    REST_CHANGE_FILE_INFO_STATE,
    //@PutMapping("file-info/{fileInfoId}/move") - move a file into another folder
    REST_MOVE_FILE_INFO,

    // FileLockResource @RequestMapping("/resource/files/file-info/{fileInfoId}/lock") (roadmap 13.4) ====
    //@PostMapping, @PutMapping, @DeleteMapping - check out, extend, and check in one's own file lock
    CHECK_OUT_FILE,
    //@PostMapping("force-unlock") - break another user's active check-out lock with an audit reason
    FORCE_UNLOCK_FILE,

    //@DeleteMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}")
    REST_DELETE_FILE_DETAILS,

    // @PutMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}/change-state/{newState}")
    REST_CHANGE_STATE_FILE_DETAILS,

    //@GetMapping("tree")
    REST_GET_FILE_TREE,

    //@GetMapping("search")
    REST_SEARCH_FILE_TREE,

    // ===================================================================================================

    // FolderResource @RequestMapping("/resource/folders") ===============================================
    //@GetMapping("children"), @GetMapping("{folderId}") - a listing, and one folder's details
    REST_GET_FOLDER_CONTENT,

    //@GetMapping("search")
    REST_SEARCH_FOLDER_CONTENT,

    //@PostMapping - create a child folder (Phase 7 step 4: the explorer manages the tree)
    REST_CREATE_FOLDER,

    //@PutMapping("{folderId}") - rename a folder
    REST_RENAME_FOLDER,

    //@DeleteMapping("{folderId}") - delete an empty folder
    REST_DELETE_FOLDER,

    //@DeleteMapping("{folderId}", params = "recursive=true") - delete a folder with every folder, file and byte beneath it (roadmap 10.3)
    REST_DELETE_FOLDER_TREE,

    //@PostMapping("{userId}/home") - create a user's personal folder under Profiles (UserController, roadmap 10.4)
    CREATE_USER_HOME,

    //@PostMapping("{userId}/home/quota") - set or clear the quota of a user's personal folder (UserController, roadmap 10.4)
    SET_FOLDER_QUOTA,

    // ShareLinkResource @RequestMapping("/resource") and ShareLinkController @RequestMapping("/files") (roadmap 10.5) =====

    //@PostMapping("files/file-details/{id}/share-links") - make a temporary link to a revision one may read; @DeleteMapping("share-links/{id}") - revoke one's own
    CREATE_SHARE_LINK,
    //@GetMapping("share-links") - the share links page: one's own
    SHARE_LINKS_PAGE,
    //@DeleteMapping("share-links/{id}") - revoke anyone's link, and see every link on the page
    REVOKE_SHARE_LINK,

    // AccessShareResource @RequestMapping("/resource/access") and AccessShareController (roadmap 13.25) =================
    //@PostMapping("files/{id}", "folders/{id}") - give a person, a role or a unit access to one file or folder one may write to;
    //@DeleteMapping("files/{id}/{shareId}", "folders/{id}/{shareId}") - take it back; @GetMapping("recipients") - find whom to give it to
    GIVE_ACCESS,
    //@GetMapping("files/{id}", "folders/{id}") - who has access to a file or a folder one may write to; with ACCESS_REPORT_PAGE, to any
    WHO_HAS_ACCESS,
    //AccessShareController @GetMapping("/files/shared-with-me") - the files and folders given to oneself
    SHARED_WITH_ME_PAGE,

    //@PutMapping("{folderId}/move") - move a folder, with everything beneath it, under another parent
    REST_MOVE_FOLDER,

    //@GetMapping("tag-groups") - the groups a new top-level folder may carry
    REST_GET_TAG_GROUPS,

    // FolderGrantTreeResource @RequestMapping("/resource/folder-grants") ================================
    //@GetMapping("children"), @GetMapping("search") - the folder-access tree of the role and API key
    // pages, opened a level at a time and searched by name (roadmap 12.4); those pages' own
    // permissions reach it too
    REST_GET_FOLDER_GRANT_TREE,

    // ===================================================================================================

    // ApiKeyController @RequestMapping("/api-keys") =====================================================
    //@GetMapping
    GET_ALL_API_KEY_PAGE,
    //@GetMapping("create")
    CREATE_API_KEY_PAGE,
    //@PostMapping - a key, and with SAVE_UPLOAD_POLICY its own upload policy (roadmap 12.7)
    SAVE_NEW_API_KEY,
    //@GetMapping("{id}")
    UPDATE_API_KEY_PAGE,
    //@PostMapping("{id}") - a key, and with SAVE_UPLOAD_POLICY its own upload policy (roadmap 12.7)
    SAVE_UPDATED_API_KEY,
    //@PostMapping("{id}/revoke")
    REVOKE_API_KEY,
    //@GetMapping("{id}/activity") - what one key has uploaded, added, changed and deleted (2.5.0)
    API_KEY_ACTIVITY_PAGE,
    //@PostMapping("{id}/renew") - a new date for a key that is not revoked, the same secret (roadmap 9.11)
    RENEW_API_KEY,
    //@PostMapping("{id}/reissue") - a new key, a new secret, in place of a revoked one (roadmap 9.11)
    REISSUE_API_KEY,

    /**
     * Held by an API key itself rather than by any person, and by every API key.
     *
     * <p>It is what the v2 endpoints will require, and it is deliberately not any of the
     * {@code API_*} constants above: those belong to the shared v1 account, and a key must not
     * inherit them by accident. Until v2 exists a key can authenticate and prove itself against
     * {@code API_HEALTH_TEST} and reach nothing else.
     */
    API_KEY,

    /**
     * Reading the OpenAPI document and the Swagger page (roadmap 9.6).
     *
     * <p>Not public. The document names every endpoint, its parameters and the authority each one
     * needs, which is a map of what is worth attacking; and the page's "try it out" posts real
     * requests. Held by a person, never by a key: a key is an integration, and an integration that
     * needed the documentation at runtime would be doing something else wrong.
     */
    VIEW_API_DOCS,

    // ===================================================================================================

    // UserResource @RequestMapping("/resource/users") ===================================================
    //@PutMapping("{userId}/change-enabled")
    REST_CHANGE_USER_ENABLED,

    //@PutMapping("{userId}/change-login-type/{type}")
    REST_CHANGE_USER_LOGIN_TYPE,

    // ===================================================================================================

    // FileApi @RequestMapping("api/v1/files") ==========================================================

//    @GetMapping("/health-test")
    API_HEALTH_TEST,

//    @PostMapping
    API_SAVE_NEW_FILE,

//    @PostMapping with public-file=1  - a file made public as it is uploaded; a key holds it when switched on for it (issue 152)
    API_PUBLISH_FILE,

//    @DeleteMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}")
//    @DeleteMapping("file-details/{fileDetailsId}")  - the same delete, by the version's id alone
    API_DELETE_FILE_DETAILS,

//    @GetMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}/download")
//    @GetMapping("file-details/{fileDetailsId}/download")  - the same download, by the version's id alone
//    @GetMapping("file-info/{fileInfoId}/download")  - a revision chosen by the file's own id: the latest, or ?version=, ?format=
//    @GetMapping("/api/v1/folders/{folderId}/archive"), ("/api/v1/folders/archive?path=")  - a folder as one ZIP
    API_DOWNLOAD_FILE,

//    @GetMapping("file-info/{fileInfoId}/metadata")  - a file's current metadata, its newest revision's (2.13.0)
//    @GetMapping("file-details/{fileDetailsId}/metadata")  - one revision's
//    FolderApi @GetMapping("{folderId}/metadata")  - a folder's
//    FolderApi @GetMapping("{folderId}/undescribed")  - its children without metadata, newest first
    API_GET_METADATA,

//    @PutMapping("file-info/{fileInfoId}/metadata")  - set, replace or clear a file's, every format of its newest version
//    @PutMapping("file-details/{fileDetailsId}/metadata")  - one revision's
//    FolderApi @PutMapping("{folderId}/metadata")  - a folder's
    API_SET_METADATA,

//    @GetMapping("search")  - files by their metadata, or their folders'
//    FolderApi @GetMapping("search")  - folders by their metadata
    API_SEARCH_METADATA,

//    AccessShareApi @GetMapping("files/file-info/{fileInfoId}/access", "folders/{folderId}/access")  - who was given a file or a folder
    API_GET_ACCESS,

//    AccessShareApi @PostMapping, @DeleteMapping("{shareId}") of the same  - give it to a person, a role or a unit, and take it back
    API_GIVE_ACCESS,

//    ContentSearchApi @GetMapping("content-search")  - files by the text in them, each with the pages it matched on (2.15.0)
    API_SEARCH_FILE_CONTENTS,

    // ===================================================================================================
    // IMS Module — Integrated Management System (roadmap Phase 8) =======================================

    // DocControlDashboardController @GetMapping("/document-control")
    DOC_CONTROL_DASHBOARD_PAGE,

    // DocControlDashboardController @GetMapping("/document-control/inbox")
    DOC_CONTROL_INBOX_PAGE,

    // ControlledDocumentController @GetMapping("/document-control/approved-documents") - approved/effective IMS documents per unit
    DOC_CONTROL_APPROVED_DOCS_PAGE,

    // ControlledDocumentController @PostMapping("/document-control/documents/submit-draft") - submit own draft document for IMS coding
    DOC_CONTROL_SUBMIT_DRAFT,

    // Confidentiality gate for IMS records marked CONFIDENTIAL (roadmap 8.14)
    DOC_CONTROL_READ_CONFIDENTIAL,

    // Confidentiality gate for IMS records marked HIGHLY_CONFIDENTIAL (roadmap 8.14)
    DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL,

    // ControlledDocumentController @GetMapping("/document-control/documents/**") & WordTemplateController @GetMapping("/word-templates/**")
    DOC_CONTROL_DOCUMENT_PAGE,

    // ControlledDocumentController @PostMapping("/document-control/documents", revisions, links),
    // @PostMapping("/document-control/documents/{id}/revisions/{revId}/hand-over") - or DOC_CONTROL_DOCUMENT_PUBLISH
    DOC_CONTROL_DOCUMENT_MANAGE,

    // ControlledDocumentController @PostMapping("/document-control/documents/{id}/revisions/{revId}/approve|publish|obsolete")
    DOC_CONTROL_DOCUMENT_PUBLISH,

    // WordTemplateController @PostMapping("/word-templates/**")
    WORD_TEMPLATE_MANAGE,

    // WordTemplateController @PostMapping("/word-templates/{id}/submit")
    WORD_TEMPLATE_USE,

    // DocControlSettingsController @GetMapping/@PostMapping("/document-control/settings/**")
    DOC_CONTROL_SETTINGS_MANAGE,

    // IMS master data endpoints and DocControlScopeService across all units
    DOC_CONTROL_COORDINATE,

    // ===================================================================================================
    // WebDAV Network Drive (roadmap 13.19) ==============================================================

    // WebDavFilter @/dav/** — mount folders as a drive in Windows Explorer / macOS / Linux
    WEBDAV_ACCESS,

    // ===================================================================================================
    // Access Report (roadmap 13.7, ISO 27001 A.5.15-A.5.18) =============================================

    // AccessReportController @GetMapping("/settings/access", "/settings/access/export.xlsx")
    ACCESS_REPORT_PAGE,

    // AccessReportController @PostMapping("/settings/access/reviews") — record periodic access review sign-off
    ACCESS_REPORT_REVIEW,

    // ===================================================================================================
    // Retention and legal hold (roadmap 13.5) ===========================================================

    // RetentionRuleController @GetMapping("/settings/retention"), LegalHoldController @GetMapping("/settings/retention/holds",
    // "/settings/retention/holds/{id}"), DisposalController @GetMapping("/settings/retention/disposal")
    RETENTION_PAGE,

    // RetentionRuleController @PostMapping("/settings/retention", "/settings/retention/{id}", "/settings/retention/{id}/delete")
    MANAGE_RETENTION_RULES,

    // LegalHoldController @PostMapping("/settings/retention/holds/**", "/files/file-info/{id}/hold")
    MANAGE_LEGAL_HOLDS,

    // DisposalController @PostMapping("/settings/retention/disposal")
    DISPOSE_FILES,

    // ===================================================================================================
    // Monitoring (roadmap 13.8) =========================================================================

    // MonitoringController @GetMapping("/settings/monitoring") - and who holds it is told of every alert (SystemAlerts)
    MONITORING_PAGE

    // ===================================================================================================

}
