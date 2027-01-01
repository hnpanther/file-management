# Document Control & Standalone Word Templates

The **Document Control** («کنترل و گردش اسناد») module numbers the organization's controlled documents and takes each one
through its multi-stage approval, electronic signature stamping, and publication inside the `file-management` platform —
100% self-hosted. Renamed from `ims` in `V3.48` (roadmap 8.26), it is accompanied by the standalone **Word Templates**
(`com.hnp.filemanagement.wordtemplate`, roadmap 8.27) module so any unit can generate `.docx` files directly into real
working DMS folders even when Document Control is switched off.

It covers:

* **Controlled Document Register & Configurable Document Types (`controlled_document_type`)** — Manage document types
  (prefix, Persian title, default review period, active status, and optional default approval route) on
  `/document-control/settings/document-types`, register documents with automatic unique numbering, multi-stage approval
  (`SEQUENTIAL` / `PARALLEL`, per-stage `ALL` / `ANY`), admin-managed electronic signatures with Apache POI `.docx`
  stamping, approved document library (`/document-control/approved-documents`), and legacy pre-coded document import.
* **Standalone Word (`.docx`) Templates (`/word-templates`)** — Independent module (`com.hnp.filemanagement.wordtemplate`)
  with its own dedicated, protected root folder for raw `.docx` templates (`word-template.root-folder-id`), pre-publish
  placeholder/loop/dry-run validation (`DocxTemplateValidator`), filename patterns (`{{contract_no}}-{{date}}`), saving
  generated `.docx` files directly into real user working folders under normal DMS folder `WRITE` access/quotas/locks,
  «ساخت از قالب» button in DMS Explorer, and template/version provenance displayed on `/files/file-info/{id}`.
* **Task Inbox & Personal Notification Webhooks** — Pooled and personal document tasks (`/document-control/inbox`),
  top-bar badge, Notification Bell, and per-user asynchronous signed HTTP POST notification webhooks (`/notifications`).

---

## 1. Architecture & Extraction Boundaries

```
com.hnp.filemanagement.doccontrol
├── DocControlProperties / DocControlFeatureGuard   # Feature toggle: filemanagement.document-control.enabled=true
├── port/                                           # Outbound Hexagonal ports (ZERO DMS/Identity entity imports)
│   ├── DocControlDocumentPort                      # Store, hide/reveal, delete draft, download, unit folders
│   ├── DocControlIdentityPort                      # Users, personnel codes, roles, org units, admin checks
│   └── DocControlAuditPort                         # Immutable system action_history bridge
├── adapter/                                        # ONLY package allowed to touch DMS / Identity / Trash internals
│   ├── DmsDocumentAdapter                          # Bridges to FileService, FolderService, AppSettingService, DownloadAudit
│   ├── HostIdentityAdapter                         # Bridges to UserRepository & RoleRepository
│   ├── HostAuditAdapter                            # Bridges to ActionHistoryService
│   ├── DocControlTrashPurgeGuard                   # Blocks Recycle Bin purge of controlled documents & signed copies
│   └── WordTemplateControlledDocAdapter            # Optional SPI bridge implementing ControlledDocumentAttachmentHook
├── core/                                           # OrgUnits (supervisors/members), Scope, Numbering, Events, Inbox
└── document/                                       # Controlled Documents, Configurable Types, Approvals, Signatures

com.hnp.filemanagement.wordtemplate
├── domain/                                         # WordTemplate, WordTemplateVersion, WordTemplateSubmission,
│                                                   # DocxTemplateEngine, DocxTemplateValidator, WordTemplateService,
│                                                   # WordTemplateStorageService, WordTemplateProvenanceService,
│                                                   # WordTemplateTrashPurgeGuard, ControlledDocumentAttachmentHook
├── persistence/                                    # Repositories for word_template, word_template_version, word_template_submission
└── web/                                            # WordTemplateController (/word-templates/**)
```

Architectural boundaries are enforced automatically on every build by:
* `DocControlModuleBoundaryTest` — fails if any class in `doccontrol/**` outside `doccontrol/adapter/**` imports
  `file.*`, `folder.*`, `identity.domain/persistence.*`, `storage.*`, or `trash.*`, and fails if `wordtemplate/**`
  depends on `DocControlFeatureGuard` or `doccontrol.document.*`.
* `EndpointGuardTest`, `PermissionNamesTest`, `PermissionGroupTest` — guarantee every HTTP endpoint declares
  `@PreAuthorize` backed by a registered `PermissionEnum` and `PermissionGroup`.
* `UiResourceTest` — enforces 100% self-hosted offline operation (zero external CDNs or `/webjars/`).

---

## 2. Database Schema (Flyway Migrations)

* `V3.26__Ims_foundation.sql`, `V3.28`, `V3.29`, `V3.34`, `V3.39` — Original applied migrations (never edited).
* `V3.48__Document_control_and_word_templates.sql`:
  * Renames all 10 tables (`controlled_document`, `controlled_document_revision`, `controlled_document_approval_step`,
    `doc_control_user_signature`, `doc_control_role_unit_grant`, `doc_control_number_sequence`,
    `doc_control_record_event`, `word_template`, `word_template_version`, `word_template_submission`) plus their
    constraints and indexes.
  * Creates and seeds `controlled_document_type` (`PR`, `WI`, `BL`, `FR`, `PL`, `ST`) with `code_prefix`, `title`,
    `review_period_months`, `active`, `default_approval_mode`, and `default_route_json`.
  * Adds `file_name_pattern`, `allow_target_override`, and `output_mode` to `word_template`.
  * Migrates stored `app_setting` (`document-control.root-folder-id`), `role` (`DOC_CONTROL_MANAGER`), `permission`
    (`DOC_CONTROL_*`, `WORD_TEMPLATE_*`), `controlled_document_revision.status` (`PENDING_CONTROL_CHECK`),
    `work_task.kind` (`DOCUMENT_CONTROL_CHECK`), `notification.link_url`, `upload_channel_limit` (`DOC_CONTROL`), and
    `action_history` entity/table names.

---

## 3. Access Control & Dedicated Root Folders

### Permission Groups (`PermissionGroup`)

| Group | Permissions | Default in `USER` role? | Purpose |
|---|---|---|---|
| `DOC_CONTROL_CORE` | `DOC_CONTROL_DASHBOARD_PAGE`, `DOC_CONTROL_INBOX_PAGE`, `DOC_CONTROL_APPROVED_DOCS_PAGE`, `DOC_CONTROL_SUBMIT_DRAFT` | **Yes** | Dashboard, task inbox, unit approved library, and draft submission. |
| `DOC_CONTROL_MANAGEMENT` | `DOC_CONTROL_DOCUMENT_PAGE`, `DOC_CONTROL_DOCUMENT_MANAGE`, `DOC_CONTROL_DOCUMENT_PUBLISH`, `DOC_CONTROL_READ_CONFIDENTIAL`, `DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL` | No | Controlled document lifecycle management and confidentiality clearances. |
| `DOC_CONTROL_ADMIN` | `DOC_CONTROL_SETTINGS_MANAGE` | No | Org units, document types, memberships, supervisors, and role-unit grants. |
| `DOC_CONTROL_COORDINATION` | `DOC_CONTROL_COORDINATE` | No | Cross-unit scope, org unit creation, and document type configuration. |
| `WORD_TEMPLATES_USE` | `WORD_TEMPLATE_USE` | **Yes** | Filling published Word templates and generating `.docx` files into user-writable DMS folders. |
| `WORD_TEMPLATES_ADMIN` | `WORD_TEMPLATE_MANAGE` | No | Designing templates, uploading raw `.docx` files, and publishing template versions. |

The fixed **`DOC_CONTROL_MANAGER`** («مسئول کنترل اسناد») role combines `DOC_CONTROL_CORE`, `DOC_CONTROL_MANAGEMENT`,
`DOC_CONTROL_COORDINATION`, `WORD_TEMPLATES_USE`, and `WORD_TEMPLATES_ADMIN`.

Before upgrading an installation that has reviews in progress, list any approvals whose assigned approver lacks the
document's confidentiality clearance (`DOC_CONTROL_READ_CONFIDENTIAL` / `DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL`):

```sql
-- Approvals in progress whose approver is not cleared for the document's level (issue 153)
SELECT d.code, d.confidentiality, r.revision_label, s.status, s.role_label, u.username
FROM controlled_document_approval_step s
JOIN controlled_document_revision r ON r.id = s.revision_id AND r.review_cycle = s.review_cycle AND r.status = 'IN_REVIEW'
JOIN controlled_document d ON d.id = r.document_id AND d.confidentiality <> 'ORDINARY'
JOIN app_user u ON u.id = s.approver_user_id
WHERE s.status IN ('PENDING', 'WAITING')
  AND NOT EXISTS (
    SELECT 1 FROM user_role ur
    JOIN role ro ON ro.id = ur.role_id
    LEFT JOIN permission_role rp ON rp.role_id = ro.id
    LEFT JOIN permission p ON p.id = rp.permission_id
    WHERE ur.user_id = u.id
      AND (upper(ro.role_name) = 'ADMIN'
           OR p.permission_name = 'DOC_CONTROL_READ_' || d.confidentiality))
ORDER BY d.code, s.stage_number, u.username;
```

### Two Separate Dedicated Root Folders (`/settings/general`)

1. **`document-control.root-folder-id`** (e.g., `Home / DocumentControl`): stores controlled documents, drafts
   (`search_hidden = true` until `EFFECTIVE`), and signed copies inside automatic organizational-unit subfolders.
2. **`word-template.root-folder-id`** (e.g., `Home / WordTemplates`): stores raw `.docx` template versions (protected
   against deletion and direct Explorer writes, and cannot be set to the same folder as `document-control.root-folder-id`).
   **Generated output files** from Word templates are **not** forced here — they are written directly into the user's real
   working DMS folder using standard `FileService.createNewFile` / `createNewFileDetails`, enforcing normal DMS `WRITE`
   grants, folder class rules, check-out locks, metadata, and quotas.

---

## 4. Configurable Document Types & Default Approval Routes

Managed on `/document-control/settings/document-types` (`DOC_CONTROL_SETTINGS_MANAGE || DOC_CONTROL_COORDINATE || ADMIN`):

* Any custom type (e.g., `CN` — «قرارداد», `MN` — «صورت‌جلسه») can be added with a 2–12 character uppercase prefix,
  Persian title, default review period (1–120 months), default approval mode (`SEQUENTIAL` / `PARALLEL`), and an
  optional default multi-stage approval route.
* When a revision enters `PENDING_CONTROL_CHECK` for its first cycle, the stage builder on
  `/document-control/documents/{id}` pre-populates the document type's default approval route (still editable before launch).
* Once any document uses a type, its `code_prefix` becomes immutable and deletion is refused (`DependencyResourceException`);
  administrators toggle it inactive instead while existing documents remain readable.

---

## 5. Standalone Word Templates: Validation, Working-Folder Output & Provenance

* **Pre-Publish Validation (`DocxTemplateValidator`):** Inspects body paragraphs, tables, headers, and footers of the
  uploaded `.docx` against the version's field schema and built-in placeholders (`submission_code`, `submission_title`,
  `submitted_by`, `submitted_date_jalali`, `template_key`, `template_title`, `document_type`, `today`, `date`, `code`,
  `title`). Unknown placeholders, unclosed/mismatched/non-table loops, or dry-run fill errors **hard-block** publication;
  unused schema fields are surfaced as non-blocking warnings.
* **Working-Folder Output & Filename Pattern:** Each template configures an optional default target folder, a filename
  pattern (e.g., `{{contract_no}}-{{date}}`, default `{{submission_code}}`), whether users may override the target folder
  (`allow_target_override`), and collision behavior (`NEW_OR_VERSION` adds version `n + 1`; `NEW_FILE` rejects duplicates).
* **Explorer Integration & Provenance:** DMS Explorer displays «ساخت از قالب» on writable folders linking to
  `/word-templates?folderId={id}`. Every generated file records its exact `template_version_id` in
  `word_template_submission`, surfaced on `/files/file-info/{id}` («ساخته‌شده از قالب {عنوان} (نسخه {شماره})») and
  protected from Recycle Bin purge by `WordTemplateTrashPurgeGuard`.

---

## 6. Automated Test Coverage

* `DocControlModuleBoundaryTest` — hexagonal boundary for `doccontrol` + independence guard for `wordtemplate`.
* `ControlledDocumentTypeTest` — seeded & custom document types, default approval route pre-fill, prefix lock, deactivation, RBAC.
* `WordTemplateStandaloneAndValidationTest` — separate `word-template.root-folder-id` conflict/delete/write protection,
  pre-publish validation (unknown placeholders, unclosed loops, unused-field warnings), working-folder output, filename
  pattern, `NEW_OR_VERSION` vs `NEW_FILE`, DMS folder `WRITE` enforcement, file-page provenance, and `WordTemplateTrashPurgeGuard`.
* `DocControlDisabledToggleTest` — verifies `/document-control/**` returns 404 when disabled while `/word-templates/**` remains 200 OK.
* `DocControlFoundationAndSecurityTest`, `ControlledDocumentAndWordTemplateTest`, `DocControlApprovalAndRootFolderTest`,
  `DocControlEnhancementsTest`, `DocControlWorkflowFixesTest`, `DocControlScopeAndLifecycleTest`,
  `DocControlConcurrentLifecycleTest`, `DocControlPagesTest`, `DocControlWebAndNavigationTest`,
  `ExcelExportImportAndDocControlCheckTest`, `doccontrol/lists/*`, and `DocxTemplateEngineTest`.
