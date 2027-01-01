-- Roadmap 8.26 (Steps 1 & 2) and 8.27 (Steps 1, 2 & 6):
-- 1. Rename IMS tables, constraints, indexes, and stored values to Document Control (doccontrol).
-- 2. Split Word template tables out into standalone word_template* tables with output destination
--    and filename-pattern settings.
-- 3. Add configurable controlled_document_type table with default approval routes and seed the six
--    initial document types (PR, WI, BL, FR, PL, ST).

-- ============================================================================
-- 1. Rename Document Control tables, constraints, and indexes
-- ============================================================================

ALTER TABLE ims_controlled_document RENAME TO controlled_document;
ALTER TABLE controlled_document RENAME CONSTRAINT fk_ims_cd_created_by TO fk_cd_created_by;
ALTER TABLE controlled_document RENAME CONSTRAINT fk_ims_cd_file_info TO fk_cd_file_info;
ALTER TABLE controlled_document RENAME CONSTRAINT fk_ims_cd_folder TO fk_cd_folder;
ALTER TABLE controlled_document RENAME CONSTRAINT fk_ims_cd_unit TO fk_cd_unit;
ALTER INDEX uq_ims_cd_code_upper RENAME TO uq_cd_code_upper;
ALTER INDEX uq_ims_cd_external_id RENAME TO uq_cd_external_id;
ALTER INDEX fk_ims_cd_created_by RENAME TO fk_cd_created_by;
ALTER INDEX ix_ims_cd_created RENAME TO ix_cd_created;
ALTER INDEX ix_ims_cd_file_info RENAME TO ix_cd_file_info;
ALTER INDEX ix_ims_cd_folder RENAME TO ix_cd_folder;
ALTER INDEX ix_ims_cd_search_key_trgm RENAME TO ix_cd_search_key_trgm;
ALTER INDEX ix_ims_cd_status_review RENAME TO ix_cd_status_review;
ALTER INDEX ix_ims_cd_unit RENAME TO ix_cd_unit;

ALTER TABLE ims_document_revision RENAME TO controlled_document_revision;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_approved_by TO fk_cdr_approved_by;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_created_by TO fk_cdr_created_by;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_document TO fk_cdr_document;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_file_details TO fk_cdr_file_details;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_published_by TO fk_cdr_published_by;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_signed_file_details TO fk_cdr_signed_file_details;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT fk_ims_dr_signed_file_info TO fk_cdr_signed_file_info;
ALTER TABLE controlled_document_revision RENAME CONSTRAINT ck_ims_dr_approval_mode TO ck_cdr_approval_mode;
ALTER INDEX uq_ims_dr_doc_rev RENAME TO uq_cdr_doc_rev;
ALTER INDEX uq_ims_dr_external_id RENAME TO uq_cdr_external_id;
ALTER INDEX uq_ims_dr_one_effective RENAME TO uq_cdr_one_effective;
ALTER INDEX fk_ims_dr_approved_by RENAME TO fk_cdr_approved_by;
ALTER INDEX fk_ims_dr_created_by RENAME TO fk_cdr_created_by;
ALTER INDEX fk_ims_dr_published_by RENAME TO fk_cdr_published_by;
ALTER INDEX ix_ims_dr_document RENAME TO ix_cdr_document;
ALTER INDEX ix_ims_dr_file_details RENAME TO ix_cdr_file_details;
ALTER INDEX ix_ims_dr_signed_file_details RENAME TO ix_cdr_signed_file_details;
ALTER INDEX ix_ims_dr_signed_file_info RENAME TO ix_cdr_signed_file_info;

ALTER TABLE ims_document_approval_step RENAME TO controlled_document_approval_step;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_approver TO fk_cdas_approver;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_created_by TO fk_cdas_created_by;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_decided_by TO fk_cdas_decided_by;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_replaced_by TO fk_cdas_replaced_by;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_revision TO fk_cdas_revision;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT fk_ims_das_work_task TO fk_cdas_work_task;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT ck_ims_das_status TO ck_cdas_status;
ALTER TABLE controlled_document_approval_step RENAME CONSTRAINT ck_ims_das_stage_rule TO ck_cdas_stage_rule;
ALTER INDEX uq_ims_das_external_id RENAME TO uq_cdas_external_id;
ALTER INDEX fk_ims_das_created_by RENAME TO fk_cdas_created_by;
ALTER INDEX fk_ims_das_decided_by RENAME TO fk_cdas_decided_by;
ALTER INDEX fk_ims_das_replaced_by RENAME TO fk_cdas_replaced_by;
ALTER INDEX fk_ims_das_work_task RENAME TO fk_cdas_work_task;
ALTER INDEX ix_ims_das_approver_status RENAME TO ix_cdas_approver_status;
ALTER INDEX ix_ims_das_revision_cycle RENAME TO ix_cdas_revision_cycle;

ALTER TABLE ims_user_signature RENAME TO user_signature;
ALTER TABLE user_signature RENAME CONSTRAINT fk_ims_us_updated_by TO fk_us_updated_by;
ALTER TABLE user_signature RENAME CONSTRAINT fk_ims_us_user TO fk_us_user;
ALTER INDEX uq_ims_us_user RENAME TO uq_us_user;
ALTER INDEX fk_ims_us_updated_by RENAME TO fk_us_updated_by;

ALTER TABLE ims_role_unit_grant RENAME TO doc_control_role_unit_grant;
ALTER TABLE doc_control_role_unit_grant RENAME CONSTRAINT fk_ims_rug_created_by TO fk_dcrug_created_by;
ALTER TABLE doc_control_role_unit_grant RENAME CONSTRAINT fk_ims_rug_role TO fk_dcrug_role;
ALTER TABLE doc_control_role_unit_grant RENAME CONSTRAINT fk_ims_rug_unit TO fk_dcrug_unit;
ALTER INDEX uq_ims_rug_role_unit_verb RENAME TO uq_dcrug_role_unit_verb;
ALTER INDEX fk_ims_rug_created_by RENAME TO fk_dcrug_created_by;
ALTER INDEX ix_ims_rug_role RENAME TO ix_dcrug_role;
ALTER INDEX ix_ims_rug_unit RENAME TO ix_dcrug_unit;

ALTER TABLE ims_number_sequence RENAME TO doc_control_number_sequence;

ALTER TABLE ims_record_event RENAME TO doc_control_record_event;
ALTER TABLE doc_control_record_event RENAME CONSTRAINT fk_ims_event_actor TO fk_dce_actor;
ALTER INDEX fk_ims_event_actor RENAME TO fk_dce_actor;
ALTER INDEX ix_ims_event_subject RENAME TO ix_dce_subject;

-- ============================================================================
-- 2. Split Word Template tables out to standalone word_template* (roadmap 8.27)
-- ============================================================================

ALTER TABLE ims_form_template RENAME TO word_template;
ALTER TABLE word_template RENAME CONSTRAINT fk_ims_ft_created_by TO fk_wt_created_by;
ALTER TABLE word_template RENAME CONSTRAINT fk_ims_ft_folder TO fk_wt_folder;
ALTER TABLE word_template RENAME CONSTRAINT fk_ims_ft_unit TO fk_wt_unit;
ALTER INDEX uq_ims_ft_external_id RENAME TO uq_wt_external_id;
ALTER INDEX uq_ims_ft_key_upper RENAME TO uq_wt_key_upper;
ALTER INDEX fk_ims_ft_created_by RENAME TO fk_wt_created_by;
ALTER INDEX ix_ims_ft_folder RENAME TO ix_wt_folder;
ALTER INDEX ix_ims_ft_unit RENAME TO ix_wt_unit;

ALTER TABLE word_template
    ADD COLUMN file_name_pattern     VARCHAR(200),
    ADD COLUMN allow_target_override BOOLEAN     NOT NULL DEFAULT TRUE,
    ADD COLUMN output_mode           VARCHAR(20) NOT NULL DEFAULT 'NEW_OR_VERSION';

ALTER TABLE word_template
    ADD CONSTRAINT ck_wt_output_mode CHECK (output_mode IN ('NEW_FILE', 'NEW_OR_VERSION'));

ALTER TABLE ims_form_template_version RENAME TO word_template_version;
ALTER TABLE word_template_version RENAME CONSTRAINT fk_ims_ftv_created_by TO fk_wtv_created_by;
ALTER TABLE word_template_version RENAME CONSTRAINT fk_ims_ftv_docx_file TO fk_wtv_docx_file;
ALTER TABLE word_template_version RENAME CONSTRAINT fk_ims_ftv_docx_rev TO fk_wtv_docx_rev;
ALTER TABLE word_template_version RENAME CONSTRAINT fk_ims_ftv_published_by TO fk_wtv_published_by;
ALTER TABLE word_template_version RENAME CONSTRAINT fk_ims_ftv_template TO fk_wtv_template;
ALTER INDEX uq_ims_ftv_external_id RENAME TO uq_wtv_external_id;
ALTER INDEX uq_ims_ftv_template_ver RENAME TO uq_wtv_template_ver;
ALTER INDEX fk_ims_ftv_created_by RENAME TO fk_wtv_created_by;
ALTER INDEX fk_ims_ftv_published_by RENAME TO fk_wtv_published_by;
ALTER INDEX ix_ims_ftv_docx_file RENAME TO ix_wtv_docx_file;
ALTER INDEX ix_ims_ftv_docx_rev RENAME TO ix_wtv_docx_rev;
ALTER INDEX ix_ims_ftv_template RENAME TO ix_wtv_template;

ALTER TABLE ims_form_submission RENAME TO word_template_submission;
ALTER TABLE word_template_submission RENAME CONSTRAINT fk_ims_fs_cdoc TO fk_wts_cdoc;
ALTER TABLE word_template_submission RENAME CONSTRAINT fk_ims_fs_gen_file TO fk_wts_gen_file;
ALTER TABLE word_template_submission RENAME CONSTRAINT fk_ims_fs_gen_rev TO fk_wts_gen_rev;
ALTER TABLE word_template_submission RENAME CONSTRAINT fk_ims_fs_submitted_by TO fk_wts_submitted_by;
ALTER TABLE word_template_submission RENAME CONSTRAINT fk_ims_fs_tpl_ver TO fk_wts_tpl_ver;
ALTER INDEX uq_ims_fs_code_upper RENAME TO uq_wts_code_upper;
ALTER INDEX uq_ims_fs_external_id RENAME TO uq_wts_external_id;
ALTER INDEX fk_ims_fs_submitted_by RENAME TO fk_wts_submitted_by;
ALTER INDEX ix_ims_fs_cdoc RENAME TO ix_wts_cdoc;
ALTER INDEX ix_ims_fs_gen_file RENAME TO ix_wts_gen_file;
ALTER INDEX ix_ims_fs_gen_rev RENAME TO ix_wts_gen_rev;
ALTER INDEX ix_ims_fs_tpl_ver RENAME TO ix_wts_tpl_ver;

-- ============================================================================
-- 3. Configurable Controlled Document Types + Default Approval Routes (8.26.2)
-- ============================================================================

CREATE TABLE controlled_document_type (
    id                    INTEGER GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    code_prefix           VARCHAR(16)    NOT NULL,
    title                 VARCHAR(200)   NOT NULL,
    review_period_months  INTEGER        NOT NULL DEFAULT 12,
    active                BOOLEAN        NOT NULL DEFAULT TRUE,
    default_approval_mode VARCHAR(16)    NOT NULL DEFAULT 'SEQUENTIAL',
    default_route_json    JSONB,
    created_by_user_id    INTEGER,
    created_at            TIMESTAMPTZ(0) NOT NULL DEFAULT now(),
    updated_by_user_id    INTEGER,
    updated_at            TIMESTAMPTZ(0),
    CONSTRAINT ck_cdt_approval_mode CHECK (default_approval_mode IN ('SEQUENTIAL', 'PARALLEL')),
    CONSTRAINT ck_cdt_review_months CHECK (review_period_months >= 1 AND review_period_months <= 120),
    CONSTRAINT fk_cdt_created_by FOREIGN KEY (created_by_user_id) REFERENCES app_user (id) ON DELETE SET NULL,
    CONSTRAINT fk_cdt_updated_by FOREIGN KEY (updated_by_user_id) REFERENCES app_user (id) ON DELETE SET NULL
);

CREATE UNIQUE INDEX uq_cdt_prefix_upper ON controlled_document_type (UPPER(code_prefix));
CREATE INDEX fk_cdt_created_by ON controlled_document_type (created_by_user_id);
CREATE INDEX fk_cdt_updated_by ON controlled_document_type (updated_by_user_id);

INSERT INTO controlled_document_type (code_prefix, title, review_period_months, active, default_approval_mode, created_at)
VALUES
    ('PR', 'روش اجرایی', 12, TRUE, 'SEQUENTIAL', now()),
    ('WI', 'دستورالعمل کاری', 12, TRUE, 'SEQUENTIAL', now()),
    ('BL', 'آیین‌نامه', 12, TRUE, 'SEQUENTIAL', now()),
    ('FR', 'فرم', 12, TRUE, 'SEQUENTIAL', now()),
    ('PL', 'خط‌مشی', 12, TRUE, 'SEQUENTIAL', now()),
    ('ST', 'استاندارد', 12, TRUE, 'SEQUENTIAL', now());

-- ============================================================================
-- 4. Migrate stored runtime values (settings, roles, permissions, states, links)
-- ============================================================================

UPDATE app_setting
SET setting_key = 'document-control.root-folder-id'
WHERE setting_key = 'ims.root-folder-id';

UPDATE role
SET role_name = 'DOC_CONTROL_MANAGER'
WHERE UPPER(role_name) = 'IMS_MANAGER';

UPDATE permission SET permission_name = 'DOC_CONTROL_DASHBOARD_PAGE'      WHERE permission_name = 'IMS_DASHBOARD_PAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_INBOX_PAGE'          WHERE permission_name = 'IMS_INBOX_PAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_APPROVED_DOCS_PAGE'  WHERE permission_name = 'IMS_APPROVED_DOCS_PAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_SUBMIT_DRAFT'        WHERE permission_name = 'IMS_DOCUMENT_SUBMIT_DRAFT';
UPDATE permission SET permission_name = 'DOC_CONTROL_DOCUMENT_PAGE'       WHERE permission_name = 'IMS_DOCUMENT_PAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_DOCUMENT_MANAGE'     WHERE permission_name = 'IMS_DOCUMENT_MANAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_DOCUMENT_PUBLISH'    WHERE permission_name = 'IMS_DOCUMENT_PUBLISH';
UPDATE permission SET permission_name = 'DOC_CONTROL_READ_CONFIDENTIAL'   WHERE permission_name = 'IMS_READ_CONFIDENTIAL';
UPDATE permission SET permission_name = 'DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL' WHERE permission_name = 'IMS_READ_HIGHLY_CONFIDENTIAL';
UPDATE permission SET permission_name = 'DOC_CONTROL_SETTINGS_MANAGE'     WHERE permission_name = 'IMS_SETTINGS_MANAGE';
UPDATE permission SET permission_name = 'DOC_CONTROL_COORDINATE'          WHERE permission_name = 'IMS_COORDINATE';
UPDATE permission SET permission_name = 'WORD_TEMPLATE_MANAGE'            WHERE permission_name = 'IMS_FORM_TEMPLATE_MANAGE';
UPDATE permission SET permission_name = 'WORD_TEMPLATE_USE'               WHERE permission_name = 'IMS_FORM_SUBMIT';

UPDATE controlled_document_revision
SET status = 'PENDING_CONTROL_CHECK'
WHERE status = 'PENDING_IMS_CHECK';

UPDATE doc_control_record_event
SET command = 'SEND_TO_CONTROL_CHECK'
WHERE command = 'SEND_TO_IMS_CHECK';

UPDATE doc_control_record_event
SET from_state = 'PENDING_CONTROL_CHECK'
WHERE from_state = 'PENDING_IMS_CHECK';

UPDATE doc_control_record_event
SET to_state = 'PENDING_CONTROL_CHECK'
WHERE to_state = 'PENDING_IMS_CHECK';

UPDATE work_task
SET kind = 'DOCUMENT_CONTROL_CHECK'
WHERE kind = 'DOCUMENT_IMS_CHECK';

UPDATE notification
SET link_url = REPLACE(link_url, '/ims/templates', '/word-templates')
WHERE link_url LIKE '/ims/templates%';

UPDATE notification
SET link_url = REPLACE(link_url, '/ims/', '/document-control/')
WHERE link_url LIKE '/ims/%';

UPDATE upload_channel_limit
SET channel = 'DOC_CONTROL'
WHERE channel = 'IMS';

UPDATE action_history
SET entity_name = 'ControlledDocument', table_name = 'controlled_document'
WHERE entity_name = 'ImsControlledDocument';

UPDATE action_history
SET entity_name = 'WordTemplate', table_name = 'word_template'
WHERE entity_name = 'ImsFormTemplate';

UPDATE action_history
SET entity_name = 'WordTemplateSubmission', table_name = 'word_template_submission'
WHERE entity_name = 'ImsFormSubmission';
