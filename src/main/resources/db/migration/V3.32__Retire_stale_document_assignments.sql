-- Earlier releases included the ADMIN wildcard in pooled work. Preserve each
-- personal approval and all decisions, even if the reviewer has since changed role.
WITH invalidated AS (
    UPDATE work_task t
       SET status = 'CANCELLED', updated_at = CURRENT_TIMESTAMP, version = version + 1,
           verification_note = 'لغو ارجاع گروهی به علت نداشتن سمت مسئول سند'
     WHERE t.subject_type = 'CONTROLLED_DOCUMENT' AND t.status = 'OPEN'
       AND t.kind IN ('DOCUMENT_IMS_CHECK', 'DOCUMENT_FINALIZE')
       AND t.assignee_user_id IS NOT NULL
       AND (EXISTS (
                SELECT 1 FROM user_role ur JOIN role r ON r.id = ur.role_id
                LEFT JOIN permission_role pr ON pr.role_id = r.id
                LEFT JOIN permission p ON p.id = pr.permission_id
                WHERE ur.user_id = t.assignee_user_id
                  AND (upper(r.role_name) = 'ADMIN' OR p.permission_name = 'ADMIN'))
            OR NOT EXISTS (
                SELECT 1 FROM user_role ur
                JOIN permission_role pr ON pr.role_id = ur.role_id
                JOIN permission p ON p.id = pr.permission_id
                WHERE ur.user_id = t.assignee_user_id
                  AND (p.permission_name = 'IMS_DOCUMENT_PUBLISH'
                       OR (t.kind = 'DOCUMENT_IMS_CHECK' AND p.permission_name = 'IMS_DOCUMENT_MANAGE'))))
    RETURNING subject_id, assignee_user_id, kind
)
UPDATE notification n
   SET is_read = TRUE, read_at = COALESCE(n.read_at, CURRENT_TIMESTAMP), link_url = NULL
  FROM invalidated t
 WHERE n.subject_type = 'CONTROLLED_DOCUMENT' AND n.subject_id = t.subject_id
   AND n.recipient_user_id = t.assignee_user_id AND n.dedupe_key IS NULL
   AND n.kind = CASE WHEN t.kind = 'DOCUMENT_FINALIZE' THEN 'DOCUMENT_APPROVED'
                     ELSE 'DOCUMENT_REVIEW_REQUESTED' END;

-- A skipped, replaced or withdrawn reviewer must not follow an expired link.
UPDATE notification n
   SET is_read = TRUE, read_at = COALESCE(n.read_at, CURRENT_TIMESTAMP), link_url = NULL
  FROM ims_document_approval_step s
 WHERE n.kind = 'DOCUMENT_REVIEW_REQUESTED' AND n.recipient_user_id = s.approver_user_id
   AND n.dedupe_key = 'doc-approval:' || s.external_id
   AND s.status IN ('SKIPPED', 'REPLACED', 'REMOVED');
