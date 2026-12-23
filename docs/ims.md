# Integrated Management System (IMS) Module

The **Integrated Management System (IMS)** module provides a standards-aligned, 100% self-hosted quality, audit, CAPA, controlled document, and form-automation workspace inside the `file-management` platform, covering:

* **ISO 9001:2015 §7.5** — Controlled Document Register, Revision Lifecycle, Multi-Stage Approval Workflow (`SEQUENTIAL` / `PARALLEL`, per-stage `ALL` / `ANY`), Admin-Managed Electronic Signatures with Apache POI `.docx` Stamping, Dedicated Approved Document Library, and Legacy Pre-Coded Document Import.
* **ISO 19011:2018** — Internal & External Audit Programmes, Audit Sessions, Findings (`MAJ`, `MIN`, `OFI`, `PO`, `REFERENCE`), Direct Evidence File Uploads, and Frozen Revisioned Audit Reports.
* **ISO 9001:2015 §10.2** — CAPA (Corrective Action & Improvement) Cases, Root Cause Analysis, Task Assignment with Deadline Extensions & Delegation, Verifier Independence (`SEC-06`), and Effectiveness Evaluation.
* **Versioned Form Builder & Word (`.docx`) Template Automation** — Author reusable forms + `.docx` templates containing `{{field_key}}` placeholders that generate controlled Word files directly into DMS.
* **Unified Work Task Inbox & Personal Notification Webhooks** — Real-time top-bar Task Inbox badge (`کارتابل وظایف`), Notification Bell, and per-user asynchronous signed HTTP POST notification webhooks.

All IMS code lives under `com.hnp.filemanagement.ims` behind strict Hexagonal Architecture ports so the module can be extracted into a standalone microservice later without rewriting business logic.

---

## 1. Architecture & Extraction Boundary

```
com.hnp.filemanagement.ims
├── ImsProperties / ImsFeatureGuard   # Feature toggle: filemanagement.ims.enabled=true
├── port/                             # Outbound Hexagonal ports (ZERO DMS/Identity entity imports)
│   ├── ImsDocumentPort               # Store, hide/reveal, delete draft, download, unit folders
│   ├── ImsIdentityPort               # Users, personnel codes, roles, org units, admin checks
│   └── ImsAuditPort                  # Immutable system action_history bridge
├── adapter/                          # ONLY package allowed to touch DMS / Identity / Trash internals
│   ├── DmsDocumentAdapter            # Bridges to FileService, FolderService, AppSettingService, DownloadRecorder
│   ├── HostIdentityAdapter           # Bridges to UserRepository & RoleRepository
│   ├── HostAuditAdapter              # Bridges to ActionHistoryService
│   └── ImsTrashPurgeGuard            # Blocks Recycle Bin purge of any file linked to IMS or signed copy
├── core/                             # OrgUnits (supervisors/members), Scope, Standards, Calendar, Numbering, Events
├── audit/                            # ISO 19011 Programmes, Sessions, Findings, Evidence Uploads, Reports
├── capa/                             # ISO 9001 §10.2 CAPA Cases, Root Causes, Tasks, Effectiveness
└── document/                         # Controlled Documents, Multi-Stage Approvals, Signatures, Word Templates
```

Architectural boundaries are enforced automatically on every build by:
* `ImsModuleBoundaryTest` — fails if any class in `ims/**` outside `ims/adapter/**` imports `file.*`, `folder.*`, `identity.domain/persistence.*`, `storage.*`, or `trash.*`.
* `EndpointGuardTest`, `PermissionNamesTest`, `PermissionGroupTest` — guarantee every HTTP endpoint declares `@PreAuthorize` backed by a registered `PermissionEnum` and `PermissionGroup`.
* `UiResourceTest` — enforces 100% self-hosted offline operation (zero external CDNs or `/webjars/`).

---

## 2. Database Schema (Flyway Migrations)

* `V3.26__Ims_foundation.sql` — Core IMS tables (`org_unit`, `ims_role_unit_grant`, `ims_standard`, `ims_standard_edition`, `ims_clause`, `ims_lookup`, `ims_holiday`, `ims_code_sequence`, `ims_record_event`, `ims_document_link`, `notification`, `work_task`, `work_task_extension`, `work_task_delegation`, audit/CAPA/controlled-document/form-template tables).
* `V3.28__Ims_document_approvals_and_signatures.sql` — Multi-approver steps (`ims_document_approval_step`), `ims_user_signature`, signed `.docx` references (`signed_file_info_id`, `signed_file_details_id`), and `review_cycle`.
* `V3.29__Ims_enhancements.sql`:
  * `file_info.search_hidden` (`BOOLEAN NOT NULL DEFAULT FALSE`) — hides `DRAFT` / `IN_REVIEW` IMS files from DMS search & full-text content search until published `EFFECTIVE`.
  * `org_unit.supervisor_user_id` — optional unit supervisor reference.
  * `ims_document_revision.approval_mode` (`SEQUENTIAL` | `PARALLEL`).
  * `ims_document_approval_step.stage_number` (`INT >= 1`), `stage_rule` (`ALL` | `ANY`), and `WAITING` / `SKIPPED` lifecycle states.
  * `user_notification_preference` — personal notification webhook configuration (`webhook_enabled`, `webhook_url`, `webhook_secret`).
* `V3.34__Ims_list_search_keys.sql` — `search_key` (code and title, folded) with a trigram index on `ims_controlled_document`, `ims_action_case` and `ims_audit_programme`; it fills the rows that exist.

---

## 3. Access Control & Organizational Unit Visibility

IMS enforces **two-tier authorization**:

### Tier 1: Endpoint Permissions (`PermissionGroup`)

| Group | Permissions | Default in `USER` role? | Purpose |
|---|---|---|---|
| `IMS_CORE` | `IMS_DASHBOARD_PAGE`, `IMS_INBOX_PAGE`, `IMS_TASK_ACTION`, `IMS_APPROVED_DOCS_PAGE`, `IMS_DOCUMENT_SUBMIT_DRAFT` | **Yes** (reconciled automatically on startup) | Every signed-in employee can open their Task Inbox (`/ims/inbox`), view & download their unit's Approved IMS Documents (`/ims/approved-documents`), view in-workflow documents of their own unit, and submit new drafts for coding. |
| `IMS_AUDIT` | `IMS_AUDIT_PAGE`, `IMS_AUDIT_MANAGE`, `IMS_AUDIT_APPROVE`, `IMS_FINDING_MANAGE`, `IMS_FINDING_APPROVE`, `IMS_READ_CONFIDENTIAL`, `IMS_READ_HIGHLY_CONFIDENTIAL` | No | Internal/external auditors and audit programme coordinators. |
| `IMS_CAPA` | `IMS_CAPA_PAGE`, `IMS_CAPA_MANAGE`, `IMS_CAPA_VERIFY`, `IMS_CAPA_EFFECTIVENESS` | No | CAPA coordinators and independent verifiers. |
| `IMS_DOCUMENT_CONTROL` | `IMS_DOCUMENT_PAGE`, `IMS_DOCUMENT_MANAGE`, `IMS_DOCUMENT_PUBLISH`, `IMS_FORM_TEMPLATE_MANAGE`, `IMS_FORM_SUBMIT` | No | IMS document controllers and form template authors. |
| `IMS_ADMIN` | `IMS_SETTINGS_MANAGE` | No | Manage assignments, supervisors, grants, unit status and holidays. |
| `IMS_COORDINATION` | `IMS_COORDINATE` | No | Cross-unit scope and creation of IMS master data. Confidentiality clearance is still checked. |

The fixed **IMS_MANAGER** role combines core, audit, CAPA, document control and coordination.
It can register units, standards, editions, clauses, lookups and holidays. It cannot change
memberships or role grants, delete holidays, administer signatures, edit another author's draft
or decide a review assigned to someone else. A normal author submits a draft with automatic
numbering. Coordinators may override numbering. Form submissions are visible to the submitter
and coordinators. Assigning the role gives no host application settings or raw DMS access.

The server resolves upload destinations under the configured IMS root for every write.
Templates use `Word Templates`, generated submissions use `Forms`, documents use their unit
hierarchy and audit evidence and reports use `Audits` and `Audit-Reports` below the audited
unit. The old report-folder property and form folder overrides are ignored. A failed hierarchy
creation aborts the write. Existing stored files are left in place.

> **Admin-Only Signatures:** Uploading or deleting user signature images (`POST /ims/signatures/upload`, `POST /ims/signatures/{userId}/delete`) is strictly restricted to `ADMIN` (`@PreAuthorize("hasAuthority('ADMIN')")` plus service-layer `identityPort.isAdmin(principalId)`). Regular users cannot forge or replace their own or others' signature images.

### Tier 2: Organizational Unit Scope (`ImsScopeService`)

1. **`ADMIN`** bypasses unit scope restrictions.
2. **Confidentiality Gate:** Records marked `CONFIDENTIAL` or `HIGHLY_CONFIDENTIAL` additionally require `IMS_READ_CONFIDENTIAL` or `IMS_READ_HIGHLY_CONFIDENTIAL`.
3. **Unit Membership Visibility (Automatic):** Any user assigned to an `org_unit` automatically has read access to:
   * All `EFFECTIVE` (approved) controlled documents owned by their unit (via `/ims/approved-documents` and `/ims/documents/{externalId}`).
   * All `DRAFT` / `IN_REVIEW` controlled documents owned by their unit (so unit members can follow in-flight documents).
   * Any document they created/submitted for coding or are assigned as an approver on.
4. **Role-to-Unit Grants:** Cross-unit roles (e.g., QA Managers or Internal Auditors) receive `READ` or `WRITE` grants on a parent unit with `include_below = true` on `/ims/settings/org-units`.
5. **Controlled Document Downloads vs. General DMS Links:**
   * Controlled documents stored under the configured IMS Root Folder are streamed via `GET /ims/documents/{ext}/revisions/{rev}/download` (with `?signed=true` for signed Word copies) after verifying `ImsScopeService.requireRead(...)`, and every download is logged by `DownloadRecorder`.
   * Arbitrary DMS files linked via `ImsDocumentLinkService` outside the IMS Root Folder strictly obey DMS folder access (`DOC-LINK` redaction rule).
6. **An endpoint permission is not a unit.** Every audit, finding, CAPA and task operation, read or write, asks
   `ImsScopeService` about the record itself, by id as in the lists. Approving an audit programme takes
   `IMS_AUDIT_APPROVE`; a CAPA's effectiveness is assessed only once its work is done.
7. **Tasks.** The person a task binds can ask for a later deadline and not grant it: an extension applies at once only
   from an administrator, or from a holder of `IMS_CAPA_VERIFY` who is not its assignee and is its verifier or has
   `WRITE` on its unit. A delegate is bound like the assignee. Those same people answer a request, never their own.
   A task that names no verifier is verified under the same unit rule.
8. **Signature images** are shown to their owner and to an administrator only.
9. **The lists ask the database.** The scope above is also a condition of every list's statement
   (`ImsListQuery.readableBy`), so a page reads its own rows only. The rule therefore stands in two places,
   `ReadScope.allows` and `readableBy`: change both, and `ImsListEquivalenceTest` compares them over random readers. The
   search box folds its term as the files' search does (`ImsSearchKey`): ي and ی, ك and ک, Persian and ASCII digits and
   half-spaces make no difference.

---

## 4. Dedicated IMS Root Folder & Hierarchical Unit Storage

Before creating controlled documents or uploading audit evidence, an administrator must configure the dedicated top-level IMS folder in **General Settings (`/settings/general`)**:

* Create or select a top-level folder under `Home` (e.g., `Home / IMS`).
* The selected IMS root folder is protected from deletion (`DependencyResourceException`) while configured.
* If no IMS root folder is configured, attempting to create a controlled document or upload audit evidence fails with a clear error asking the user to contact the system administrator (`ims.error.imsRootFolderNotConfigured`).
* **IMS-Managed Storage Without DMS Explorer Folder Grants:**
  * Files stored under the configured IMS Root Folder are managed through dedicated IMS-authorized storage operations
    (`FileService.createNewFileManaged` / `createNewFileDetailsManaged` / `deleteCompleteFileByIdManaged` and
    `FolderService.createManagedSubfolder`), gated by IMS permissions and `ImsScopeService`.
  * Consequently, regular users who submit or edit draft controlled documents do **not** need DMS `READ`/`WRITE` grants
    on the IMS root folder and cannot browse raw IMS drafts in DMS Explorer.
* **Automatic Hierarchical Unit Folders:**
  * Whenever an organizational unit is created (e.g., `Operations` → child `Maintenance`), IMS automatically creates the matching nested DMS folder path:
    `Home / IMS / Operations / Maintenance`
  * Controlled document files for that unit are stored automatically inside `Home / IMS / Operations / Maintenance` (no manual DMS folder selection required!).
  * Audit evidence files and audit reports for that unit are stored automatically inside `Home / IMS / Operations / Maintenance / Audits` and `.../Audit-Reports`.

### Hiding Draft IMS Files from DMS Search

* When a new controlled document or revision file is uploaded in `DRAFT` status, `DmsDocumentAdapter` sets `file_info.search_hidden = true`.
* Both DMS file search (`FileInfoRepository.search*`) and PostgreSQL full-text content search (`PostgresContentSearch`) filter `search_hidden = FALSE`, so draft / unapproved IMS documents never leak into general DMS search results.
* When a revision is published to `EFFECTIVE`, `ImsControlledDocumentService.publishRevision` flips `search_hidden = false` on both the published file and its signed Word copy, making them immediately discoverable in DMS search and `/ims/approved-documents`.
* A file whose revisions are all `SUPERSEDED` or `OBSOLETE`, its signed copy too, is still found and carries «منسوخ» there
  (`ImsObsoleteRevisions`, issue 134) - with the module switched off as well.
* The lists of documents and the approved library come newest first (by registration, and by the date in force); the order
  can be chosen, and the pager and the Excel file keep it with the other filters.
* **Draft File Replacement:** While a revision is in `DRAFT`, only the revision author can update the title, change summary, and/or upload a replacement file (a coordinator may hand the draft to another author, below). A replacement creates a new file. Only a hidden single-revision file matching the managed folder and generated draft name can move to the Recycle Bin. The adapter checks remaining IMS links, including audit evidence and forms. A linked file keeps its own search visibility. An initial revision link requires its parent file ID and read access.

---

## 5. Multi-Stage Controlled Document Approval Engine

A controlled document revision follows the lifecycle:

```
DRAFT ──▶ PENDING_IMS_CHECK ──▶ IN_REVIEW (Stage 1 ──▶ Stage 2 ──▶ ... ──▶ Stage N) ──▶ APPROVED ──▶ EFFECTIVE ──▶ SUPERSEDED / OBSOLETE
  ▲              │                  │
  └──────────────┴──────────────────┘  (IMS Manager can return to DRAFT for editing at any point before EFFECTIVE)
```

### Author-to-IMS Handoff (`DRAFT → PENDING_IMS_CHECK`), Pooled IMS Inbox & Finalization

1. A unit member with `IMS_DOCUMENT_SUBMIT_DRAFT` (included in default `USER` role) registers a document request and
   uploads/replaces draft files while the revision stays in `DRAFT`. **Approval stages cannot be configured while a
   revision is in `DRAFT`** (enforced in both UI and `ImsControlledDocumentService`, even for IMS managers / admins).
2. When satisfied with the draft, the author clicks **Send to IMS Manager Inbox**
   (`POST /ims/documents/{ext}/revisions/{rev}/send-to-ims`), transitioning the revision from `DRAFT` to
   `PENDING_IMS_CHECK`. **Every active non-admin IMS Manager** (`IMS_DOCUMENT_MANAGE` / `IMS_DOCUMENT_PUBLISH`)
   receives both a notification and a pooled `DOCUMENT_IMS_CHECK` item in their Task Inbox (`/ims/inbox`).
3. While `PENDING_IMS_CHECK`, the draft file is read-only for everyone. The first IMS Manager to handle it either:
   * **Returns to `DRAFT`** (`POST .../return-draft`) with mandatory feedback — closing the pooled `DOCUMENT_IMS_CHECK`
     tasks for all IMS Managers and placing a `DOCUMENT_DRAFT_REVISION` task + notification in the author's inbox, OR
   * **Configures Multi-Stage Approvals and Launches `IN_REVIEW`** using the stage-grouped builder (Stage 1..N, each
     stage supporting multiple approvers and per-stage `ALL` / `ANY` rule) — closing the pooled `DOCUMENT_IMS_CHECK`
     tasks for all IMS Managers and activating Stage 1 approvers.
   * Direct approval during `PENDING_IMS_CHECK` is refused. A coordinator must assign at least one reviewer
     before launching a cycle, and the last reviewer cannot be removed: the review would be in nobody's inbox.
     Replace them, or return the revision to `DRAFT`. Only `ADMIN` may launch a cycle with no reviewer and approve it.
4. Once all approval stages complete, the revision moves to `APPROVED` (not yet `EFFECTIVE`), and **every active IMS
   non-admin publisher** (`IMS_DOCUMENT_PUBLISH`) receives a `DOCUMENT_FINALIZE` task in their Task Inbox plus
   a notification. When any IMS Manager finalizes (`publishRevision` → `EFFECTIVE`), all pooled `DOCUMENT_FINALIZE`
   tasks close automatically and the document becomes searchable and active.
5. The date it takes effect is today or earlier: a published revision is in force at once, and supersedes the one before
   it at once, so a date still to come is refused. Publish it on that day.

### Access, inbox and recovery

* **Nobody waits unheard.** With no active IMS manager (or no publisher), the administrators are notified of the draft (or
  of the approved revision). When an awaited approver's account is disabled, or a stage reaches one who already is, the
  managers are notified, once each: replace them, or the review stands still. When an administrator decides in an
  approver's place, the approver's task and notification close. The verifier named for a CAPA action must hold
  `IMS_CAPA_VERIFY` - nobody else could verify it; with none named, whoever gave the work is told that it is done.
  An action that names nobody to do it goes to the case's owner.
* **A deadline extension is asked for and answered.** The request is listed in the inbox of everybody who may answer it
  and on its CAPA case. The named verifier is notified; if they may no longer verify, everybody who oversees the task;
  if there is nobody, the administrators. Approving moves the current deadline and never the original one, a rejection
  needs a reason, and the asker is notified of either. One request waits at a time: a later one, a deadline the overseer
  moves themself, or the task being verified settles it as `SUPERSEDED`.
* **A draft whose author has left is handed over.** Only its author corrects a draft, so a holder of
  `IMS_DOCUMENT_MANAGE` or `IMS_DOCUMENT_PUBLISH` (or an administrator) gives it to another on the document's page, with a
  reason. The new author must have an active account, `IMS_DOCUMENT_SUBMIT_DRAFT` or `IMS_DOCUMENT_MANAGE`, and access to
  the document's unit and confidentiality. The correction task moves with the draft, and the event history keeps who
  handed it over, when and why. The managers are notified when a draft's author is disabled, or when a revision is
  returned to one who already is. The document's own author does not change: once theirs has left, an administrator
  starts the next revision and hands that draft over.
* The approver needs only the inbox page to decide, and the author of a draft only `IMS_DOCUMENT_SUBMIT_DRAFT` to open it.
* The configured IMS root and all descendants are read-only through the ordinary DMS, including for administrators. Use the IMS upload and revision workflows. Moving or deleting an ancestor of the protected tree is also blocked.
* Approved document filters list the member’s unit and units covered by role grants. Registration and audit programme pickers use membership and write grants. The confidentiality check still applies. The document manager’s register is separate from the approved library.
* An assigned approver can open the assigned revision from the inbox without a unit grant. Reassignment, skipping or returning to draft ends this exception. The inbox shows up to 100 personal review, return, handoff and publication actions. Links require current access. Standalone task submissions and verifications have a separate history.
* Pooled review and publication exclude administrators, including dual-role administrators. Explicitly assigned reviewers and authors still get their own work. V3.32 retires ineligible open pooled tasks and links to skipped, removed and replaced reviews. User role changes retire obsolete pooled assignments and expire existing sessions after commit.
* A decision in an ANY stage retires peer requests and notifications in the same transaction. Returning a document for correction preserves the last route as editable defaults on resubmission, including skipped peers and later stages. Changing the draft upload replaces its private file at version one and retains the revision label. Shared sources remain protected.
* Opening a record marks its linked notifications read for the viewer. The document shows the current task holders. Only the author with an open correction task sees the return banner. The event history retains the reason.
* The document author or an administrator can draft a successor after final approval (`APPROVED`) or publication (`EFFECTIVE`). Publish the approved version before starting the next review because the finalization queue belongs to the document. A new register entry without a revision may receive its first file.
* Word templates default to `Word Templates` under the configured IMS root. Configure the root in General Settings before creating or uploading templates.
* For older cycles containing both a return and a later approval in an `ANY` stage, review the timestamps in history. If the first decision was a return, use **Return to draft** with a reason, then let the author resubmit. This closes the pooled tasks and preserves both events. A legacy `PENDING_IMS_CHECK` record without a task can also be opened from the register by an IMS manager. No automatic replay changes past decisions.

### The pages

What a page of the module is made of, and the rules it follows, is in [ui.md](ui.md#the-pages-of-the-ims). Two answers it
gives come from the services, so that a page never offers what the server refuses: `ImsNextStep` (where a CAPA case, an
audit programme or a session may go from here, and whether a reason is asked) and `ImsProgress` (the stages of its way).
Evidence is attached by searching a file by name (`GET /ims/capa/files`, the files the viewer may read), not by its number.

### Excel (`.xlsx`) Export Across All Lists & Bulk User Excel Import

* Every IMS list (`/ims/documents`, `/ims/approved-documents`, `/ims/audits`, `/ims/capa`, `/ims/templates`, `/ims/inbox`, `/ims/settings/org-units`, `/ims/settings/standards`, `/ims/settings/lookups`) and core DMS list (`/users`, `/roles`, `/files/file-info`, `/files/history`, `/files/downloads`) provides a direct RTL `.xlsx` export (`/export.xlsx`) respecting the viewer's permissions, folder/unit scope, and active search filters.
* Administrators (`SAVE_NEW_USER` / `ADMIN`) can download a ready-to-use Excel template (`GET /users/import/template.xlsx`) and bulk-import users (`POST /users/import`) with: personnel code, first name, last name, phone number, national code, username, password (optional for Active Directory-only users), authentication type (`0`/Both, `1`/Local, `2`/Active Directory), active/inactive status, personal profile folder creation (`Yes`/`No`), and optional email — with Persian digit normalization and per-row error reporting.

### Approval Modes & Per-Stage Rules

When the IMS Manager submits a `DRAFT` revision to `IN_REVIEW`, they choose:
1. **Stage Progression Mode (`approvalMode`):**
   * `SEQUENTIAL` *(default)* — Only the lowest stage (Stage 1) starts as `PENDING` and appears in those approvers' `/ims/inbox` and top-bar badge. Higher stages (Stage 2, Stage 3, ...) start as `WAITING` (dormant: zero inbox tasks and zero notifications until the preceding stage finishes).
   * `PARALLEL` — Every stage starts as `PENDING` immediately.
2. **Per-Stage Completion Rule (`stageRule`):**
   * `ALL` *(default)* — Every active approver in that stage must approve before the stage completes.
   * `ANY` — The first approval or return closes the other tasks in that stage as `SKIPPED`. Approval advances the sequential workflow. A return pauses advancement and opens a pooled IMS review. A database write lock on the document serializes competing decisions.
3. **Mid-Cycle Governance (Employee Departure / Return / Re-work):**
   * **Searchable Approver Picker (`GET /ims/users/search?q=...`):** Approvers can be searched live by **personnel code** (`personelCode`), **full name**, or **username**.
   * **Replace Approver:** Any `PENDING`, `WAITING`, or `RETURNED` step can be replaced mid-cycle with a mandatory reason; the original row stays in history as `REPLACED`, its task is cancelled, and a replacement step is created in the same stage with the same `stageRule` and active/waiting state.
   * **Remove Approver:** Any `PENDING`, `WAITING`, or `RETURNED` step can be removed with a mandatory reason; removing the final blocker automatically evaluates and advances the stage. The last one in the cycle can only be replaced.
   * **Add Approver:** Additional approvers can be added to any stage mid-cycle.
   * **Return Feedback & Re-submission:** An approver can return a revision with mandatory comments; the IMS Manager can return the revision to `DRAFT` (cancelling open `PENDING`/`WAITING` steps), allow edits/file replacement, and re-submit into `reviewCycle + 1`.
4. **Word (`.docx`) Electronic Signature Stamping (Apache POI):**
   * The original draft `.docx` stays completely untouched (unsigned).
   * On `APPROVED` or `EFFECTIVE`, clicking **Generate Signed Word Copy** (or ticking automatic stamping on Publish) uses Apache POI (`DocxTemplateEngine.stampApprovalSignatures`) to append an RTL approval & signature table embedding each approved signer's admin-uploaded PNG/JPEG signature image, role title, Jalali decision date, and comment, saving `{CODE}-{REV}-signed.docx` into the unit's DMS folder.
   * Both the unsigned file and the signed copy are protected against Recycle Bin purge by `ImsTrashPurgeGuard`.

---

## 6. Worked End-to-End Examples

### Example A: Initial Setup (Administrator)

1. **Configure IMS Root Folder:**
   Open **General Settings (`/settings/general`)**, click **Create & Select IMS Folder** with name `IMS` (creates `Home / IMS` and stores `ims.root-folder-id`).
2. **Create Organizational Units & Supervisors:**
   Open **IMS → Organizational Units (`/ims/settings/org-units`)**:
   * Create parent unit: Code `OPS`, Name `Operations`, Supervisor `Ali Rezaei`.
     → Automatically creates DMS folder `Home / IMS / Operations`.
   * Create child unit: Code `MNT`, Name `Maintenance`, Parent `OPS`, Supervisor `Sara Karimi`.
     → Automatically creates DMS folder `Home / IMS / Operations / Maintenance`.
3. **Assign Users to Units:**
   On the same page, assign `a.saljooghi` (personnel code `401012`) and `r.mohammadi` (`402015`) to `MNT`.
   Both immediately appear in the **Members** column of `MNT`.
4. **Upload User Signatures (Admin Only):**
   In the **User Signatures Management** card on `/ims/settings/org-units`, upload transparent PNG signature images (≤ 512 KB) and titles (e.g., `Shift Supervisor`, `Maintenance Manager`) for approvers.

---

### Example B: Coding & Multi-Stage Approval of a New Procedure (`WI-MNT-001`)

**Scenario:** An engineer in `Maintenance` drafts a new Work Instruction *"Compressor Maintenance Procedure"* that must be approved in **2 sequential stages**:
* **Stage 1 (`ANY` — First approval suffices):** Shift Supervisor A (`a.saljooghi`) OR Shift Supervisor B (`r.mohammadi`).
* **Stage 2 (`ALL` — Both must approve):** Maintenance Manager (`s.karimi`) AND QA Manager (`m.ahmadi`).

**Steps:**

1. **Submit Draft & Preview Next Code:**
   * Open **IMS → Controlled Documents (`/ims/documents`)**.
   * Select Document Type `WI` and Owner Unit `MNT — Maintenance`.
   * The form automatically previews the probable next code (`WI-MNT-001`) via `GET /ims/documents/next-code?documentType=WI&ownerUnitId=...`.
   * Enter Title *"Compressor Maintenance Procedure"*, attach `compressor-draft.docx`, and submit.
   * **Result:** Document `WI-MNT-001` is created in `DRAFT`, `Rev-01` is created, and `WI-MNT-001-Rev-01.docx` is stored inside `Home / IMS / Operations / Maintenance` with `search_hidden = true` (invisible in DMS search!).
2. **Optional Draft Replacement:**
   * Before submission, the IMS Manager notices a typo, edits the title/summary, and uploads `compressor-draft-v2.docx` in the Draft Edit card.
   * **Result:** The old draft file moves to the Recycle Bin, the new file replaces it (still `search_hidden = true`), and `UPDATE_DRAFT_REVISION` logs both filenames in the immutable audit trail.
3. **Submit for Multi-Stage Sequential Review:**
   * Select **Sequential (`SEQUENTIAL`)**.
   * Add Stage `1`, Rule `ANY`, search `401012` → pick `a.saljooghi` (`Shift Supervisor 1`).
   * Add Stage `1`, Rule `ANY`, search `mohammadi` → pick `r.mohammadi` (`Shift Supervisor 2`).
   * Add Stage `2`, Rule `ALL`, search `karimi` → pick `s.karimi` (`Maintenance Manager`).
   * Add Stage `2`, Rule `ALL`, search `ahmadi` → pick `m.ahmadi` (`QA Manager`).
   * Click **Submit to IN_REVIEW**.
   * **Result:**
     * `a.saljooghi` and `r.mohammadi` are `PENDING` → each receives **exactly 1 notification** (and optional webhook POST), and their top-bar **Task Inbox** icon shows badge `1`.
     * `s.karimi` and `m.ahmadi` are `WAITING` → **0 notifications, 0 inbox tasks** until Stage 1 finishes.
4. **Stage 1 (`ANY`) Execution:**
   * `a.saljooghi` clicks the top-bar Task Inbox icon (`/ims/inbox`), opens `WI-MNT-001`, downloads the draft, and clicks **Approve**.
   * **Result:**
     * `a.saljooghi`'s step becomes `APPROVED` (inbox badge drops to `0`).
     * `r.mohammadi`'s step automatically becomes `SKIPPED` (task cancelled, inbox badge drops to `0`).
     * Stage 2 activates automatically: `s.karimi` and `m.ahmadi` transition from `WAITING` → `PENDING`, each receives 1 notification, and their top-bar Task Inbox badge becomes `1`.
5. **Mid-Cycle Replacement (Optional):**
   * Suppose `m.ahmadi` goes on leave. The IMS Manager clicks **Replace** on her `PENDING` row, selects deputy `h.naderi`, and enters reason *"Annual leave"*.
   * `m.ahmadi`'s row is preserved as `REPLACED` in history; `h.naderi` receives the active Stage 2 task.
6. **Stage 2 (`ALL`) Completion & Publishing with Signature Stamping:**
   * `s.karimi` approves → revision remains `IN_REVIEW` (because Stage 2 is `ALL`).
   * `h.naderi` approves → all stages complete, revision automatically transitions to `APPROVED`!
   * IMS Manager clicks **Publish (`EFFECTIVE`)** with **Auto-stamp Word signatures** checked.
   * **Result:**
     * `WI-MNT-001-Rev-01-signed.docx` is generated via Apache POI with the signature images of `a.saljooghi`, `s.karimi`, and `h.naderi`.
     * Both `WI-MNT-001-Rev-01.docx` and `WI-MNT-001-Rev-01-signed.docx` flip to `search_hidden = false` (now searchable in DMS!).
     * Every member of `MNT` (holding default `USER` role) sees `WI-MNT-001` on **IMS → Approved IMS Documents (`/ims/approved-documents`)** and can download either the signed or unsigned copy directly.

---

### Example C: Direct Import of Pre-Coded Legacy Documents

When migrating an organization's existing approved binders (already coded and signed externally):

1. Open **IMS → Controlled Documents (`/ims/documents`)**.
2. In the **Direct Upload of Pre-Coded Legacy Document** card (`POST /ims/documents/legacy`, requires `IMS_DOCUMENT_PUBLISH` or `ADMIN`):
   * Document Type: `PR`
   * Existing Code: `PR-HR-014`
   * Title: `Performance Evaluation Procedure`
   * Owner Unit: `HR — Human Resources`
   * Revision Label: `Rev-04`
   * Effective Date: `1404/01/15` (Jalali date picker)
   * Attach `PR-HR-014-Rev04.pdf` (or `.docx`) and submit.
3. **Result:** The file is saved into `Home / IMS / Human Resources` (`search_hidden = false`), the document is immediately `ACTIVE` with `Rev-04` in `EFFECTIVE` status, and all `HR` unit members immediately see it in `/ims/approved-documents`.

---

### Example D: Direct Audit Evidence Upload & Frozen Audit Report (ISO 19011)

1. Open **IMS → Audits (`/ims/audits`)**, create an Internal Audit Programme (`AUD-1405-001`), and add a session for `MNT — Maintenance`.
2. Inside the Audit Session detail page (`/ims/audits/sessions/{ext}`):
   * Record Findings (`MAJ`, `MIN`, `OFI`, `PO`, `REFERENCE`) linked to ISO standard clauses.
   * In the **Direct Evidence Upload** card, choose any local file (checklist PDF, photo, log export) and submit — no pre-upload into DMS needed! The file is automatically stored in `Home / IMS / Operations / Maintenance / Audits` and linked to the session.
   * Click **Issue Frozen Report Revision** — generates a revisioned Word (`.docx`) audit report stored automatically in `Home / IMS / Operations / Maintenance / Audit-Reports`.
   * For approved `MAJ` / `MIN` / `OFI` findings, click **Open CAPA Case** to create a linked ISO 9001 §10.2 CAPA case automatically.

---

### Example E: Personal Notification Webhooks

Any authenticated user can receive real-time push notifications to an internal bot, chat bridge (e.g., Mattermost, Rocket.Chat, Bale, Matrix, n8n), or ERP endpoint:

1. Open **Notifications (`/notifications`)**.
2. Under **Personal Notification Webhook Settings**:
   * Enter Webhook URL: `https://hooks.internal.local/ims/a-saljooghi` — its host must be in
     `filemanagement.webhooks.allowed-hosts`, checked on saving and again before each send. **With an empty list no
     personal webhook works**: any account can fill this form, and it must not become a way to reach the
     inside of the network.
   * Optional HMAC-SHA256 Secret: `my-shared-secret` (stored encrypted; needs the master key)
   * Check **Enable webhook notifications** and click **Save**.
3. Whenever a notification commits for that user, `NotificationWebhookDispatcher` sends an asynchronous HTTP POST:
   * Headers: `Content-Type: application/json; charset=UTF-8`, `X-Notification-Event: USER_NOTIFICATION`, and (when secret is configured) `X-Notification-Signature: sha256=<hex-hmac-sha256>`.
   * JSON body:
     ```json
     {
       "event": "USER_NOTIFICATION",
       "notificationId": "c8b2f8d4-...",
       "recipientUserId": 42,
       "kind": "DOCUMENT_REVIEW_REQUESTED",
       "title": "درخواست تأیید سند: WI-MNT-001 (Rev-01)",
       "body": "مرحله 1 — Shift Supervisor 1 — Compressor Maintenance Procedure",
       "subjectType": "CONTROLLED_DOCUMENT",
       "subjectId": 17,
       "linkUrl": "/ims/documents/...",
       "createdAt": "2026-12-18T17:30:00Z"
     }
     ```
4. Webhook delivery runs asynchronously *after transaction commit* with a 5-second timeout and never blocks or rolls back IMS actions.

---

## 7. Automated Test Coverage

* `ImsModuleBoundaryTest` — hexagonal module boundary guard.
* `ImsFoundationAndSecurityTest` — org units, materialized paths, unit-scoped role grants, confidentiality tiers, DOC-LINK redaction, Jalali calendar, numbering, Recycle Bin purge guard.
* `ImsAuditAndCapaLifecycleTest` — ISO 19011 audit programmes/sessions/findings/frozen reports & ISO 9001 §10.2 CAPA lifecycle + verifier independence (`SEC-06`).
* `ImsDocumentAndWordTemplateTest` — controlled document revisioning, single-`EFFECTIVE` enforcement, Word `.docx` form template placeholder extraction & generation.
* `ImsDocumentApprovalAndRootFolderTest` — dedicated IMS root folder protection, multi-approver return/replace/remove, admin-only signatures, Apache POI `.docx` signature stamping.
* `ImsV329EnhancementsTest` — mandatory IMS root folder error, hierarchical org-unit DMS folders, unit supervisors & member listings, next-code preview, hidden draft DMS search & draft file replacement, multi-stage `SEQUENTIAL` (`ANY` → `SKIPPED` → `WAITING` → `PENDING` → `ALL`) workflow, zero duplicate notifications, top-bar open-task counter, legacy pre-coded upload, Approved IMS Library, default `USER` unit-member visibility & downloads, personnel-code user search, direct audit evidence uploads, and signed personal notification webhook delivery.
* `ImsWorkflowFixesTest` — regular author uploads/replaces drafts under IMS root with `folder-access.enabled=true` and zero DMS folder grants, strict `DRAFT` stage-setup lock, multi-IMS-manager pooled inbox (`DOCUMENT_IMS_CHECK` / `DOCUMENT_FINALIZE` / `DOCUMENT_DRAFT_REVISION`) and notifications, multi-approver stages (`ANY` then `ALL`), and org-unit member & supervisor removal.
* `ImsScopeAndLifecycleTest` — audits, CAPA cases and tasks closed to another unit by id, approval and effectiveness rules, what an obsolete document withdraws, who a signed copy names, the title of a document in force, repeating-group checks, signature images.
* `ImsPagesTest` — every page as a person uses it: a document, a CAPA case, an audit and a form from first form to last state, what a reader without rights is not offered, and that a document's page asks no more statements with ten revisions than with two.
* `ims/lists` — the lists' scope, filters, search and order against the rule in Java (`ImsListEquivalenceTest`), the folded keys `V3.34` writes against `SearchKey` (`ImsSearchKeyMigrationTest`), and their time at size (`ImsListScaleTest`, tagged `scale`).
* `ImsWebAndNavigationTest` — navigation visibility, RBAC enforcement, and page rendering.
