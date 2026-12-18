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

## 4. Word (`.docx`) Template Authoring Guide

`DocxTemplateEngine` is **100% self-hosted in pure Java** (no LibreOffice, no external API, no internet dependency, hardened against XXE and ZIP bombs) and processes `word/document.xml`, `word/header*.xml`, and `word/footer*.xml`.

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

- **Scalar fields:** `{{field_key}}` anywhere in paragraphs, tables, headers, or footers. Even when Microsoft Word splits a placeholder across multiple internal `<w:r>` XML runs, `DocxTemplateEngine` reassembles and replaces it while preserving the first run's font/style (`<w:rPr>`).
- **Automatic system placeholders:**
  - `{{submission_code}}` — atomic unique submission code (e.g., `FR_MIN-1405-001`)
  - `{{submission_title}}` — submission title
  - `{{submitted_by}}` — submitter display name
  - `{{submitted_date_jalali}}` — formatted Jalali timestamp
  - `{{template_key}}`, `{{template_title}}`, `{{document_type}}`
- **Repeating table rows:** Place `{{#group_key}}` in the first cell and `{{/group_key}}` in the last cell of a Word table row, with `{{col_key}}` placeholders inside the cells. On submission, that table row is cloned once per submitted item row.
- **Starter template download:** On any template page (`/ims/templates/{id}`), click **«دانلود قالب نمونه Word با فیلدهای فرم»** to download a valid RTL Persian `.docx` pre-populated with all `{{placeholders}}`, customize it with corporate branding in MS Word, upload it back into the draft version, and click **Publish**.
- **Version immutability:** Once a template version is `PUBLISHED`, editing the schema creates a new `DRAFT` version (`v+1`) so historical submissions remain permanently faithful to the version they were filled with.

---

## 5. Configuration & Database Migration

All IMS settings live in `application.properties` and can be overridden via environment variables:

| Property | Env Variable | Default | Description |
|---|---|---|---|
| `filemanagement.ims.enabled` | `FILEMANAGEMENT_IMS_ENABLED` | `true` | Enables `/ims/**` routes and sidebar menu (`false` returns 404; purge guard remains active) |
| `filemanagement.ims.report-folder-id` | `FILEMANAGEMENT_IMS_REPORT_FOLDER_ID` | *(empty)* | Optional default DMS folder ID where issued audit reports are stored as `.docx` revisions |
| `filemanagement.ims.enforce-verifier-independence` | `FILEMANAGEMENT_IMS_ENFORCE_VERIFIER_INDEPENDENCE` | `true` | Blocks a CAPA task executor from verifying their own task (`ISO SEC-06`) |
| `filemanagement.ims.effectiveness-min-score` | `FILEMANAGEMENT_IMS_EFFECTIVENESS_MIN_SCORE` | `70` | Minimum percentage score (`0–100`) required for an `EFFECTIVE` assessment |
| `filemanagement.ims.notification-retention-days` | `FILEMANAGEMENT_IMS_NOTIFICATION_RETENTION_DAYS` | `180` | Days to retain read notifications (`0` keeps forever) |

Schema migration: `src/main/resources/db/migration/V3.26__Ims_module.sql` (documented in [docs/schema.md](schema.md)).

---

## 6. Automated Test Coverage

| Test Suite | Coverage |
|---|---|
| `DocxTemplateEngineTest` | Split MS Word XML runs, headers/footers, repeating table rows, RTL Persian generation, XML escaping, ZIP traversal & XXE rejection |
| `ImsModuleBoundaryTest` | Verifies zero unauthorized imports from DMS/Identity/Trash/Storage internals outside `ims/adapter/` |
| `ImsFoundationAndSecurityTest` | Org-unit materialized paths, unit grants, confidentiality gates, standards/clauses, Jalali work calendar, atomic numbering, DOC-LINK redaction, `TrashPurgeGuard`, notification deduplication |
| `ImsAuditCapaWorkflowTest` | ISO 19011 audit lifecycle, `REFERENCE` nonconformity exclusion, approved-finding amendments, frozen `.docx` report issuance, idempotent finding-to-CAPA creation, conservative NC guard, task extensions, verifier independence (`SEC-06`), effectiveness threshold & automatic reopening |
| `ImsDocumentAndWordTemplateTest` | System-wide unique document codes, atomic single-`EFFECTIVE` revision superseding, versioned form schemas, `.docx` template upload/placeholder extraction, server-side validation, filled `.docx` storage in DMS, automatic controlled-document revision attachment |
| `ImsWebAndNavigationTest` & `ImsDisabledToggleTest` | Endpoint authorization (`200` vs `403`), sidebar section rendering, notification bell, and `filemanagement.ims.enabled=false` (`404` & hidden menu) |
