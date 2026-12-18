# Integrated Management System (IMS) Module

> Modular, ISO-aligned Integrated Management System built inside `file-management` (roadmap Phase 8 & 13.3).
> Designed as a **self-contained modular monolith bounded context** so that it shares identity, permissions,
> and document storage today while remaining straightforward to extract into an independent microservice if needed.

---

## 1. Standards & Organizational Scope

The IMS module covers core organizational management-system workflows aligned with international standards:

| Standard / Clause | Capability in IMS |
|---|---|
| **ISO 19011** (Auditing) | Annual/periodic Audit Programmes (`INTERNAL` / `EXTERNAL`), Audit Sessions, Audit Teams, Findings (`MAJ`, `MIN`, `OFI`, `PO`, `REFERENCE` — where `REFERENCE` is never counted as a nonconformity), approved-finding amendments with mandatory reason, and immutable frozen Audit Report snapshots exported as RTL `.docx` files in DMS. |
| **ISO 9001 §10.2** (Nonconformity & Corrective Action / CAPA) | Corrective Action & Improvement Cases (`NONCONFORMITY` / `IMPROVEMENT`), idempotent creation from approved findings (`CAPA-AC-01`), Root Cause Analysis (`5-WHY`, `FISHBONE`, `FAULT-TREE`), Action Tasks (`WorkTask`) with **independent verification (`SEC-06`)**, and multi-round weighted Effectiveness Assessments with automatic reopening (`REOPENED`) preserving prior rounds. |
| **ISO 9001 §7.5** (Documented Information) | Controlled Documents with system-wide unique atomic codes (`PR`/`WI`/`BL`/`FR`/`PL`/`ST`), lifecycle `DRAFT → IN_REVIEW → APPROVED → EFFECTIVE → SUPERSEDED / OBSOLETE`, database-enforced **single `EFFECTIVE` revision** (`uq_ims_dr_one_effective`), periodic review cycles, and immutable DMS evidence links protected against recycle-bin purge (`DMS-INT-07`). |
| **Versioned Forms & Word (`.docx`) Templates** | Versioned JSON form schemas (`ims_form_template` / `ims_form_template_version`), automatic placeholder detection (`{{field}}` and repeating table rows `{{#group}}...{{/group}}`), starter RTL `.docx` generation, server-side validation, and automatic generation of filled `.docx` documents stored directly into DMS folders (with SHA-256, folder access, history, and optional Controlled Document revision attachment). |
| **Shared Inbox & Work Tasks** | Unified In-App Notification Inbox (`/notifications`, bell icon in top bar, idempotent `dedupe_key`) and unified Work Task Engine (`/ims/inbox`, computed overdue, deadline extensions preserving `original_due_at`, delegation audit trail, optimistic locking). |

---

## 2. Modular Architecture & Microservice Extraction Readiness

IMS is strictly isolated behind **Ports and Adapters** so that domain logic never depends on DMS or Identity internals:

```text
com.hnp.filemanagement
├── notification/              Shared in-app notification inbox (reused by DMS & IMS)
├── task/                      Shared work task engine (reused by IMS & future DMS workflows)
└── ims/                       Self-contained IMS bounded context
    ├── ImsProperties.java     Configuration & feature switch (filemanagement.ims.*)
    ├── ImsFeatureGuard.java   Returns 404 on /ims/** and hides sidebar when disabled
    ├── port/                  Outbound Ports (ONLY contract between IMS and host)
    │   ├── ImsDocumentPort    Read/verify DMS files, DOC-LINK redaction, store generated .docx
    │   ├── ImsIdentityPort    User summaries, role lookups, authority checks, org unit assignment
    │   └── ImsAuditPort       Bridges mutations into host action_history
    ├── adapter/               In-process Host Adapters (replace with HTTP/gRPC clients on extraction)
    │   ├── DmsDocumentAdapter
    │   ├── HostIdentityAdapter
    │   ├── HostAuditAdapter
    │   └── ImsTrashPurgeGuard Implements trash.TrashPurgeGuard SPI (always active)
    ├── core/                  Org units, unit scope grants, standards/clauses, lookups, calendar,
    │                          atomic numbering, document links, append-only record events, dashboard/inbox
    ├── audit/                 ISO 19011 Programmes, Sessions, Findings, Frozen Reports
    ├── capa/                  ISO 9001 §10.2 CAPA Cases, Root Causes, Effectiveness Assessments
    └── document/              Controlled Documents, DocxTemplateEngine, Versioned Forms & Submissions
```

### Enforced Architectural Guarantees

1. **Zero Reverse Coupling (`ImsModuleBoundaryTest`):** Automated test scans every `.java` file under `ims/` outside `ims/adapter/` and fails the build if any class imports `file.*`, `folder.*`, `identity.domain/persistence.*`, `trash.*`, or `storage.*`.
2. **Scalar Cross-Module References:** IMS JPA entities hold scalar IDs (`fileInfoId`, `fileDetailsId`, `ownerUserId`, `roleId`) rather than JPA `@ManyToOne` associations to DMS or Identity entities. PostgreSQL still enforces real foreign keys in the monolith today.
3. **Recycle-Bin Purge Guard SPI (`TrashPurgeGuard`):** The `trash` module defines a zero-IMS-dependency interface `TrashPurgeGuard`. `ImsTrashPurgeGuard` implements it and stays active **even when `filemanagement.ims.enabled=false`**, preventing permanent deletion of any DMS file/revision pinned as IMS evidence, controlled document revision, Word template, or generated form output.

### Extracting IMS into a Standalone Microservice Later

Because of the port/adapter seam, extracting IMS requires **zero changes to IMS domain services, entities, repositories, or controllers**:

1. Move `com.hnp.filemanagement.ims` (excluding `ims/adapter/`), `notification/`, and `task/` into a new Spring Boot service with its own PostgreSQL schema (`V3.26` tables, dropping the cross-database FKs to `app_user`/`file_info`/`file_details`/`role`/`folder`).
2. Replace `DmsDocumentAdapter`, `HostIdentityAdapter`, and `HostAuditAdapter` with REST/gRPC clients calling the DMS/Identity service (using existing external UUIDs and OAuth2/JWT or mTLS).
3. Replace `ImsTrashPurgeGuard` with a lightweight reference check or event-replicated table in DMS.

---

## 3. Navigation & Access Control

### Dedicated Sidebar Menu

When `filemanagement.ims.enabled=true` and the signed-in user holds any IMS permission (or `ADMIN`), a collapsible **«سامانه مدیریت یکپارچه (IMS)»** section appears in the sidebar (`templates/navbar.html`) with dedicated submenus:

- **Dashboard (`/ims`)** — KPI overview of programmes, open/overdue CAPA cases, active controlled documents, templates, and personal open tasks.
- **Task Inbox (`/ims/inbox`)** — Assigned, delegated, and verification tasks with start, submit, independent verify/return, deadline extension, and delegation actions.
- **Audits (`/ims/audits`)** — Audit programmes, sessions, findings, DMS evidence links, and frozen Word report revisions.
- **CAPA (`/ims/capa`)** — Corrective action and improvement cases, root causes, action tasks, and effectiveness assessments.
- **Controlled Documents (`/ims/documents`)** — System-wide unique document register and revision lifecycle.
- **Form Builder & Word Templates (`/ims/templates`)** — Versioned form schemas, `.docx` templates, and generated documents.
- **IMS Settings (`/ims/settings/org-units`, `/standards`, `/lookups`)** — Organizational unit hierarchy & role-unit grants, standards/editions/clauses, basic lookups, and Jalali work calendar holidays.

User management, Roles, Permissions, and Folder Access stay in the shared **«کاربران و دسترسی‌ها»** section. Every IMS permission is registered in `PermissionEnum` and grouped into five `PermissionGroup`s on the shared Role edit page (automatically granted to `ADMIN` on startup, never added to `USER` by default):

| PermissionGroup | Permissions |
|---|---|
| `IMS_CORE` | `IMS_DASHBOARD_PAGE`, `IMS_INBOX_PAGE`, `IMS_TASK_ACTION` |
| `IMS_AUDIT` | `IMS_AUDIT_PAGE`, `IMS_AUDIT_MANAGE`, `IMS_AUDIT_APPROVE`, `IMS_FINDING_MANAGE`, `IMS_FINDING_APPROVE`, `IMS_READ_CONFIDENTIAL`, `IMS_READ_HIGHLY_CONFIDENTIAL` |
| `IMS_CAPA` | `IMS_CAPA_PAGE`, `IMS_CAPA_MANAGE`, `IMS_CAPA_VERIFY`, `IMS_CAPA_EFFECTIVENESS` |
| `IMS_DOCUMENT_CONTROL` | `IMS_DOCUMENT_PAGE`, `IMS_DOCUMENT_MANAGE`, `IMS_DOCUMENT_PUBLISH`, `IMS_FORM_TEMPLATE_MANAGE`, `IMS_FORM_SUBMIT` |
| `IMS_ADMIN` | `IMS_SETTINGS_MANAGE` |

### Three-Layer Record Security

1. **Endpoint Permission:** Every IMS handler carries `@PreAuthorize(...)` (enforced by `EndpointGuardTest` and `PermissionNamesTest`); `/notifications` uses `@PreAuthorize("isAuthenticated()")` strictly scoped to the signed-in user.
2. **Unit Scope + Participation + Confidentiality (`ImsScopeService`):**
   - `org_unit` uses materialized paths (`/1/4/`). Role grants (`ims_role_unit_grant`) confer `READ` or `WRITE` on a unit (and optionally its sub-units).
   - Direct participants (e.g., lead auditor, assigned auditor, case owner) reach their own records.
   - Records marked `CONFIDENTIAL` or `HIGHLY_CONFIDENTIAL` additionally require `IMS_READ_CONFIDENTIAL` / `IMS_READ_HIGHLY_CONFIDENTIAL`.
3. **Linked DMS Document Redaction (`DOC-LINK`):** Every DMS link is resolved through `ImsDocumentPort.resolveForViewer` using the viewer's DMS folder grants. Viewers without folder read access see only «سند محدود» — never the file name, folder path, or download link.

---

## 4. Word (`.docx`) Template Authoring Guide (Apache POI)

`DocxTemplateEngine` is powered by the standard **Apache POI (`org.apache.poi:poi-ooxml`)** library
(`XWPFDocument`) — **100% self-hosted inside the JVM** (no LibreOffice, no external API, no internet
dependency) and hardened against path traversal, ZIP bombs (`ZipSecureFile` + entry/byte caps),
duplicate OOXML entries (CVE-2025-31672), and XXE. It processes body paragraphs, tables (including
nested tables), headers (`XWPFHeader`), and footers (`XWPFFooter`).

### Supported Field Types in Form Schema (`JSON`)

```json
{
  "fields": [
    {"key": "meeting_topic", "label": "موضوع جلسه", "type": "text", "required": true},
    {"key": "summary", "label": "خلاصه مذاکرات", "type": "textarea", "required": false},
    {"key": "meeting_date", "label": "تاریخ جلسه", "type": "jalali_date", "required": true},
    {"key": "attendee_count", "label": "تعداد حاضرین", "type": "number", "required": true},
    {"key": "category", "label": "نوع جلسه", "type": "select", "required": true, "options": ["بازنگری مدیریت", "کمیته کیفیت"]},
    {"key": "approved", "label": "تصویب شد", "type": "checkbox", "required": false},
    {
      "key": "decisions",
      "label": "مصوبات",
      "type": "repeating_group",
      "required": true,
      "columns": [
        {"key": "item", "label": "ردیف", "type": "text", "required": true},
        {"key": "action", "label": "شرح مصوبه", "type": "text", "required": true}
      ]
    }
  ]
}
```

### Placeholder Syntax in Microsoft Word

- **Scalar fields:** `{{field_key}}` anywhere in paragraphs, tables (including nested tables), headers, or footers. Even when Microsoft Word splits a placeholder across multiple internal `<w:r>` XML runs or spell-check markers, `DocxTemplateEngine` reassembles and replaces it via POI `XWPFRun` while preserving the first run's font/style (`CTRPr`). Multi-line text values (`\n` from `textarea` fields) are converted into real Word line breaks (`run.addBreak()`).
- **Automatic system placeholders:**
  - `{{submission_code}}` — atomic unique submission code (e.g., `FR_MIN-1405-001`)
  - `{{submission_title}}` — submission title
  - `{{submitted_by}}` — submitter display name
  - `{{submitted_date_jalali}}` — formatted Jalali timestamp
  - `{{template_key}}`, `{{template_title}}`, `{{document_type}}`
- **Repeating table rows:** Place `{{#group_key}}` in the first cell and `{{/group_key}}` in the last cell of a Word table row, with `{{col_key}}` placeholders inside the cells. On submission, Apache POI clones the underlying `CTRow` once per submitted item row — preserving exact column widths, borders, cell shading, fonts, and RTL layout (if 0 rows are submitted, the template row is removed cleanly).
- **Starter template download:** On any template page (`/ims/templates/{id}`), click **«دانلود قالب نمونه Word با فیلدهای فرم»** to download a valid RTL Persian `.docx` generated with Apache POI and pre-populated with all `{{placeholders}}`, customize it with corporate branding/logos/headers in MS Word, upload it back into the draft version, and click **Publish**.
- **Version immutability:** Once a template version is `PUBLISHED`, editing the schema creates a new `DRAFT` version (`v+1`) so historical submissions remain permanently faithful to the version they were filled with.

---

## 5. Step-by-Step Operational & User Workflows

### 5.1 Initial Organization Setup (`/ims/settings/*` & `/settings/general`)

1. **Dedicated IMS Root Folder (`/settings/general`):** Similar to `Home/Profiles`, an administrator can designate any top-level folder directly under `Home` (or create `Home/IMS` in one click) as the **IMS Root Folder** (`app_setting` key `ims.root-folder-id`). Once configured, it is protected from accidental deletion (`FolderTreeDeleteService`) and IMS automatically organizes outputs into subfolders (`Controlled-Documents`, `Audit-Reports`, `Forms`) whenever no custom target folder is specified.
2. **Organizational Units (`/ims/settings/org-units`):** Build your company hierarchy (e.g. *مدیریت کیفیت*, *تولید*, *فناوری اطلاعات*). Units maintain materialized paths so sub-unit inheritance works automatically.
3. **Role Unit Grants:** On the Org Units page, grant each role `READ` or `WRITE` scope on specific units (with optional *include sub-units*). Combine this with IMS permission groups on the shared Role edit page (`/roles`).
4. **Standards & Clauses (`/ims/settings/standards`):** Register standards (e.g. `ISO 9001`), editions (`2015`), and clauses (`§7.5`, `§8.5`, `§10.2`) so audit findings and CAPA cases link directly to standard clauses.
5. **Lookups & Jalali Work Calendar (`/ims/settings/lookups`):** Configure custom lookup values and register official Jalali holidays used in SLA / working-day calculations.

### 5.2 ISO 19011 Audit Lifecycle (`/ims/audits`)

1. **Create Programme:** Define the annual or periodic programme (`INTERNAL` or `EXTERNAL`), scope, and dates (using the self-hosted Jalali date picker).
2. **Schedule Audit Session & Team:** Add sessions under the programme, assign the lead auditor and team members, target unit, and confidentiality level.
3. **Record Findings & Attach DMS Evidence:** Log findings typed as `MAJ` (Major NC), `MIN` (Minor NC), `OFI`, `PO` (Positive Observation), or `REFERENCE` (informational only — never counted as a nonconformity). Attach supporting files from DMS via `DOC-LINK` (viewer redaction applies automatically).
4. **Approve & Amend Findings:** Approvers (`IMS_FINDING_APPROVE`) approve findings; any post-approval amendment requires an explicit reason and is logged in the append-only event stream.
5. **Issue Frozen Audit Report:** Click **Issue Report** to snapshot the audit into an immutable RTL `.docx` revision (stored in DMS when `filemanagement.ims.report-folder-id` or a folder is configured) and protected from Recycle Bin purge.
6. **Convert Finding to CAPA:** Click **Create CAPA** on any approved finding to open a linked corrective action case idempotently (`CAPA-AC-01` — clicking twice never creates duplicates).

### 5.3 ISO 9001 §10.2 CAPA Lifecycle (`/ims/capa`)

1. **Open Case:** Created from an audit finding or directly as a `NONCONFORMITY` / `IMPROVEMENT` case.
2. **Root Cause Analysis:** Record structured root causes (`5-WHY`, `FISHBONE`, `FAULT-TREE`).
3. **Create Action Tasks:** Assign one or more `WorkTask` items with responsible person, verifier, and Jalali due date. Assigned users immediately receive an in-app notification (`/notifications`) and see the task in **Task Inbox (`/ims/inbox`)**.
4. **Execute, Extend, Delegate & Verify:** Assignees start and submit tasks with completion notes (or request a deadline extension — preserving `original_due_at` — or delegate with full audit trail). A separate verifier (`IMS_CAPA_VERIFY`) verifies or returns the task; when `enforce-verifier-independence=true`, the executor cannot verify their own task (`ISO SEC-06`).
5. **Effectiveness Assessment:** Once actions are verified, evaluators (`IMS_CAPA_EFFECTIVENESS`) score effectiveness (`0–100`). Scores at or above `effectiveness-min-score` (default `70`) close the case as `EFFECTIVE`; lower scores automatically reopen the case (`REOPENED`) for a new corrective round while preserving prior assessment history.

### 5.4 ISO 9001 §7.5 Controlled Documents, Multi-Approver Review & Word Signatures (`/ims/documents`)

1. **Register Document:** Choose document type (`PR`, `WI`, `BL`, `FR`, `PL`, `ST`), title, owner unit, and review cycle; the atomic numbering service assigns a unique system-wide code (e.g., `WI-MNT-001`) or verifies a custom code.
2. **Draft & Multi-Approver Review (`DRAFT → IN_REVIEW → APPROVED → EFFECTIVE`):**
   - An author creates a `DRAFT` revision and attaches the unsigned `.docx` (or other file) from DMS.
   - The IMS Coordinator moves the revision to **`IN_REVIEW`** and assigns one or more ordered approvers (each with a role label such as *تأیید فنی*, *تضمین کیفیت*, *تصویب نهایی*). Each approver automatically receives a `WorkTask` in `/ims/inbox` and a bell notification.
   - **Dynamic Mid-Cycle Changes:** If an approver leaves the organization, goes on leave, or needs to be added/skipped while `IN_REVIEW`, the IMS Coordinator can **Add**, **Replace** (old step preserved as `REPLACED` with reason, old task cancelled, replacement notified), or **Remove** (preserved as `REMOVED` with reason) pending steps at any time without losing audit history.
   - **Return Loops:** Any approver can **Return** the document with mandatory feedback (flagged on `IN_REVIEW` and sent to the IMS Coordinator). The IMS Coordinator can then **Return to `DRAFT`** so the author can edit/upload a revised DMS file (`update-draft`) and start a new review cycle (`review_cycle + 1`), keeping prior cycle comments intact.
   - Once every active approver in the current cycle approves, the revision automatically transitions to **`APPROVED`**.
3. **Electronic Signatures Embedded in Final Word (`.docx`) Copy:**
   - Approvers can upload a self-hosted PNG/JPEG signature image + job title on `/ims/inbox` (`ims_user_signature`).
   - On `APPROVED` or `EFFECTIVE` `.docx` revisions (or automatically when checking *درج خودکار امضاها در Word* on publish), Apache POI (`DocxTemplateEngine.stampApprovalSignatures`) creates a separate signed copy (`{code}-{rev}-signed.docx`) embedding the RTL ISO 9001 approval table and each approver's actual signature image (or a crisp typographic electronic approval stamp if no image is uploaded) — keeping the original unsigned draft completely untouched.
4. **Single `EFFECTIVE` Revision & Purge Protection:** Making a revision `EFFECTIVE` atomically supersedes any prior `EFFECTIVE` revision (`uq_ims_dr_one_effective`). Every DMS file/revision referenced by a controlled document (both unsigned and signed copies), audit evidence, form template, or generated submission is blocked from Recycle Bin purge by `ImsTrashPurgeGuard`.

### 5.5 Form Builder & Word Document Generation (`/ims/templates`)

1. **Create Template:** Define template key, title, document type, target DMS folder, optional linked Controlled Document, and JSON form schema.
2. **Attach Word (`.docx`) Design:** Download the auto-generated RTL starter `.docx`, style it in Microsoft Word (keeping `{{field_key}}` and `{{#group}}...{{/group}}` markers), and upload it to the draft version. The UI lists all auto-detected placeholders so you can verify they match the schema.
3. **Publish & Submit:** Publish the version (`PUBLISHED`), then submit filled forms (`/ims/templates/{id}/submit`). The server validates all fields, fills the `.docx` via Apache POI, stores the generated Word document in the target DMS folder (enforcing folder access, quotas, and SHA-256 checksums), and optionally attaches it as a revision on the linked Controlled Document.

---

## 6. Configuration & Database Migration

All IMS settings live in `application.properties` and can be overridden via environment variables:

| Property | Env Variable | Default | Description |
|---|---|---|---|
| `filemanagement.ims.enabled` | `FILEMANAGEMENT_IMS_ENABLED` | `true` | Enables `/ims/**` routes and sidebar menu (`false` returns 404; purge guard remains active) |
| `filemanagement.ims.report-folder-id` | `FILEMANAGEMENT_IMS_REPORT_FOLDER_ID` | *(empty)* | Optional default DMS folder ID where issued audit reports are stored as `.docx` revisions |
| `filemanagement.ims.enforce-verifier-independence` | `FILEMANAGEMENT_IMS_ENFORCE_VERIFIER_INDEPENDENCE` | `true` | Blocks a CAPA task executor from verifying their own task (`ISO SEC-06`) |
| `filemanagement.ims.effectiveness-min-score` | `FILEMANAGEMENT_IMS_EFFECTIVENESS_MIN_SCORE` | `70` | Minimum percentage score (`0–100`) required for an `EFFECTIVE` assessment |
| `filemanagement.ims.notification-retention-days` | `FILEMANAGEMENT_IMS_NOTIFICATION_RETENTION_DAYS` | `180` | Days to retain read notifications (`0` keeps forever) |

Schema migrations: `src/main/resources/db/migration/V3.26__Ims_module.sql` and `V3.28__Ims_document_approval_workflow.sql` (documented in [docs/schema.md](schema.md)).

---

## 7. Automated Test Coverage

| Test Suite | Coverage |
|---|---|
| `DocxTemplateEngineTest` | Apache POI `XWPFDocument` split MS Word runs, headers & footers, multi-line line breaks, repeating table rows (populated & empty), RTL Persian generation, XML character safety, ZIP traversal & XXE rejection |
| `ImsModuleBoundaryTest` | Verifies zero unauthorized imports from DMS/Identity/Trash/Storage internals outside `ims/adapter/` |
| `ImsFoundationAndSecurityTest` | Org-unit materialized paths, unit grants, confidentiality gates, standards/clauses, Jalali work calendar, atomic numbering, DOC-LINK redaction, `TrashPurgeGuard`, notification deduplication |
| `ImsAuditCapaWorkflowTest` | ISO 19011 audit lifecycle, `REFERENCE` nonconformity exclusion, approved-finding amendments, frozen `.docx` report issuance, idempotent finding-to-CAPA creation, conservative NC guard, task extensions, verifier independence (`SEC-06`), effectiveness threshold & automatic reopening |
| `ImsDocumentAndWordTemplateTest` | System-wide unique document codes, atomic single-`EFFECTIVE` revision superseding, versioned form schemas, `.docx` template upload/placeholder extraction, server-side validation, filled `.docx` storage in DMS, automatic controlled-document revision attachment |
| `ImsDocumentApprovalAndRootFolderTest` | Dedicated `Home/IMS` root folder setting & delete protection, multi-approver review cycles, approver return to `IN_REVIEW`, coordinator return to `DRAFT` + draft file update, mid-cycle approver replacement & removal, PNG signature upload, Apache POI `.docx` signature image stamping, and signed-file purge protection |
| `ImsWebAndNavigationTest` & `ImsDisabledToggleTest` | Endpoint authorization (`200` vs `403`), sidebar section rendering, notification bell, and `filemanagement.ims.enabled=false` (`404` & hidden menu) |
