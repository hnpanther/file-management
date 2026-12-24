package com.hnp.filemanagement.audit.domain;

import com.hnp.filemanagement.file.domain.ContentKind;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileShareLink;
import com.hnp.filemanagement.file.domain.UploadPolicy;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.TagGroup;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.settings.domain.AppSetting;

/**
 * What an {@code action_history} row is about. The four taxonomy names stay although their tables
 * went with Phase 7 step 4: the rows that name them are a log of what happened, and the column is
 * read back as this enum.
 */
public enum EntityEnum {

    FileCategory("file_category"),
    FileDetails("file_details"),
    FileInfo("file_info"),
    FileSubCategory("file_sub_category"),
    GeneralTag("general_tag"),
    MainTagFile("main_tag_file"),
    Permission("permission"),
    Role("role"),
    User("user"),
    ActionHistory("action_history"),
    UserRole("user_role"),
    PermissionRole("permission_role"),
    RoleFolder("role_folder"),
    ApiKey("api_key"),
    UploadPolicy("upload_policy"),
    ContentKind("content_kind"),
    Folder("folder"),
    TagGroup("tag_group"),
    AppSetting("app_setting"),
    FileShareLink("file_share_link"),
    FolderClass("folder_class"),
    RoleClassGrant("role_class_grant"),
    TrashEntry("trash_entry"),
    Webhook("webhook"),
    OrgUnit("org_unit"),
    WorkTask("work_task"),
    ImsStandard("ims_standard"),
    ImsAuditProgramme("ims_audit_programme"),
    ImsAuditSession("ims_audit_session"),
    ImsFinding("ims_finding"),
    ImsActionCase("ims_action_case"),
    ImsControlledDocument("ims_controlled_document"),
    ImsFormTemplate("ims_form_template"),
    ImsFormSubmission("ims_form_submission"),
    AccessReview("access_review"),
    FolderWebhookRule("folder_webhook_rule"),
    FileWebhookResponse("file_webhook_response"),
    RetentionRule("retention_rule"),
    LegalHold("legal_hold")
    ;


    private final String value;

    EntityEnum(String value) {
        this.value = value;
    }

    public String getValue() {
        return this.value;
    }

}
