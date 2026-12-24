-- The IMS module keeps what it is used for: numbering the controlled documents, their approval cycle, the inbox, the
-- form templates. Audits, corrective actions (CAPA), the standards with their clauses, the lookups and the holidays,
-- and the tasks that stood by themselves (their deadline extensions and delegations) are gone from the application
-- (roadmap 8.25). Never released: no production database holds a row of them.

-- Files that were evidence stay as they are, ordinary files; only the links go.
DROP TABLE ims_document_link;

DROP TABLE ims_effectiveness_assessment;
DROP TABLE ims_root_cause;
DROP TABLE ims_action_case_source;
DROP TABLE ims_action_case;
DROP TABLE ims_audit_report_revision;
DROP TABLE ims_finding;
DROP TABLE ims_auditor_assignment;
DROP TABLE ims_audit_session;
DROP TABLE ims_audit_programme;
DROP TABLE ims_clause;
DROP TABLE ims_standard_edition;
DROP TABLE ims_standard;
DROP TABLE ims_lookup;
DROP TABLE ims_holiday;

DROP TABLE work_task_extension;
DROP TABLE work_task_delegation;
DELETE FROM work_task WHERE subject_type <> 'CONTROLLED_DOCUMENT';

DELETE FROM ims_record_event
 WHERE subject_type NOT IN ('CONTROLLED_DOCUMENT', 'FORM_TEMPLATE', 'FORM_SUBMISSION');

-- The application reads these three by name into an enum that no longer has them.
DELETE FROM notification
 WHERE kind IN ('TASK_SUBMITTED', 'TASK_VERIFIED', 'TASK_RETURNED', 'TASK_DELEGATED', 'TASK_EXTENSION_REQUESTED',
                'TASK_EXTENSION_DECIDED', 'AUDIT_SUBMITTED', 'AUDIT_APPROVED', 'FINDING_SUBMITTED', 'FINDING_APPROVED',
                'FINDING_RETURNED', 'CAPA_ASSIGNED', 'CAPA_STATUS_CHANGED')
    OR link_url LIKE '/ims/capa%' OR link_url LIKE '/ims/audits%';
DELETE FROM action_history
 WHERE entity_name IN ('ImsStandard', 'ImsAuditProgramme', 'ImsAuditSession', 'ImsFinding', 'ImsActionCase');
DELETE FROM permission_role
 WHERE permission_id IN (SELECT id FROM permission WHERE permission_name IN (
       'IMS_TASK_ACTION', 'IMS_AUDIT_PAGE', 'IMS_AUDIT_MANAGE', 'IMS_AUDIT_APPROVE', 'IMS_FINDING_MANAGE',
       'IMS_FINDING_APPROVE', 'IMS_CAPA_PAGE', 'IMS_CAPA_MANAGE', 'IMS_CAPA_VERIFY', 'IMS_CAPA_EFFECTIVENESS'));
DELETE FROM permission
 WHERE permission_name IN (
       'IMS_TASK_ACTION', 'IMS_AUDIT_PAGE', 'IMS_AUDIT_MANAGE', 'IMS_AUDIT_APPROVE', 'IMS_FINDING_MANAGE',
       'IMS_FINDING_APPROVE', 'IMS_CAPA_PAGE', 'IMS_CAPA_MANAGE', 'IMS_CAPA_VERIFY', 'IMS_CAPA_EFFECTIVENESS');
