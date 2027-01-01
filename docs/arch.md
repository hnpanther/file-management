# Architecture — Current State

> The codebase as it stands - kept current with each release, 2.8.0 the latest; a section names
> the release that last changed what it describes. For where it is going, see
> [target-architecture.md](target-architecture.md); for the order, [roadmap.md](roadmap.md).

## 1. What the application is

A server-rendered file-management web application. Users organise files into a folder tree
of any depth up to a configured limit (six by default), upload them into any folder, and create
additional **versions** and **formats** of the same logical file; each user may have a folder of
their own, with a quota, and anyone who may read a file can hand out a temporary link to one of
its revisions that works without a sign-in. Files live on the local filesystem (or an optional
self-hosted S3-compatible store); all metadata lives in PostgreSQL. A small machine-facing REST API (`/api/v1/files`) was added later for programmatic upload, download and delete, an S3-style one (`/api/v2` and `/s3`) after it, and an RFC 4918 WebDAV drive surface (`/dav/**`, roadmap 13.19) for Windows Explorer and Microsoft Office.

### Core engineering principles

* **Access control on every endpoint**: Every controller, AJAX resource, and REST API handler must
  declare explicit authorization (`@PreAuthorize` with `PermissionEnum` and `PermissionGroup`,
  verified by `EndpointGuardTest` and `PermissionNamesTest`) and enforce object/folder-level access
  inside the service layer (`docs/access.md`).
* **Clean architecture and clean code**: Strict feature-sliced packages (`domain/`, `persistence/`,
  `web/`), thin HTTP handlers, business logic and `@Transactional` boundaries in services,
  constructor injection only, Entity → DTO mapping inside transactions, explicit domain exceptions,
  Flyway-managed schema, and comprehensive automated tests.
* **100% self-hosted (zero internet dependency)**: The application is designed for private and
  air-gapped deployments. No CDN links, external fonts/scripts, external cloud APIs, or `/webjars/`
  are permitted; all frontend assets, icons, fonts, widgets (including the Jalali date picker), and
  offline validation lists are bundled locally and verified by `UiResourceTest`. Optional
  integrations (Tika, S3 object storage, Active Directory, webhooks) are self-hosted and disabled or
  gracefully degraded when absent.

## 2. Technology stack

| Concern | Choice | Version |
|---|---|---|
| Language | Java | 25 (since 1.4.0; 21 before) |
| Framework | Spring Boot | 4.2.0 (Tomcat 11.0.27 pinned, Spring Security 7, Hibernate 7, Jackson 3) |
| Packaging | Executable JAR (embedded Tomcat) | `java -jar target/file-management.jar` |
| View layer | Thymeleaf + `thymeleaf-extras-springsecurity6` | |
| Client assets | Self-hosted Tailwind CSS 4 + Alpine.js, vendored Bootstrap Icons, jQuery, Select2, and local Vazirmatn (no `/webjars/`, no CDN) | |
| Persistence | Spring Data JPA / Hibernate (`ddl-auto=validate`, `open-in-view=false`) | |
| Database | PostgreSQL (`postgresql`, PG 18) | |
| Schema | Flyway (`flyway-core` + `flyway-database-postgresql`) | |
| Security | Spring Security 7, optional Active Directory via `spring-security-ldap`, local password policy (`13.14`) | |
| Boilerplate | Lombok (`1.18.48`, explicit `annotationProcessorPaths`) | |
| Content detection | Apache Tika (`tika-core` only: magic-byte detection for the content-kinds probe; full-text extraction runs in `deploy/tika`) | 3.4.0 |
| Word (`.docx`) engine | Apache POI (`poi-ooxml`: `XWPFDocument` for IMS form templates, starter `.docx`, and frozen audit reports; pinned `>= 5.4.0` for CVE-2025-31672) | 6.0.1 |
| Object storage | AWS SDK v2 S3 (`2.60.4`, synchronous Apache 5 client) for optional S3 backend | 2.60.4 |
| OpenAPI | `springdoc-openapi-starter-webmvc-ui` (self-hosted classpath UI) | 3.3.0 |
| Build | Maven wrapper | 3.9.5 |

## 3. Package layout

**Packages by feature** (2.1.0, roadmap 2.3). Each feature keeps its own layers:

```
com.hnp.filemanagement
├── archive/    a folder and what is below it as one ZIP, made while it is sent (the explorer, API v1)
├── audit/      action history: who did what to which record
├── access/     one file or folder given to a person, a role or a unit; who has access (13.25). What a share
│               opens is asked in folder/ (AccessShareSql, OpenedFile, ReadScopeSql)
├── content/    searching the contents of files (2.15.0): the queue, the worker, the Tika client,
│               the reading of pages, the ContentSearch port and its PostgreSQL engine, the pages
├── file/       files and revisions, upload and download, content kinds, the upload policy,
│               share links, check-out/check-in locking (13.4), the v1 and v2 APIs
├── folder/     the tree, folder access (grants), tags and tag groups, quotas, personal folders
├── identity/   users, roles, permissions, API keys, local password policy (13.14); security/
│               (sign-in, Active Directory, forced password change, the filter chains) and
│               bootstrap/ (the fixed roles and the first administrator)
├── doccontrol/ modular Document Control (Phase 8, docs/document-control.md): isolated behind
├── wordtemplate/ standalone Word (.docx) template builder & generator (roadmap 8.27): independent of doccontrol
│               port/ and adapter/ (checked by ImsModuleBoundaryTest); core/ (org units, scope,
│               numbering, the inbox), and document/ (controlled documents and their approval,
│               versioned form builder & pure-Java .docx engine)
├── monitoring/ what the application watches about itself, its alerts and metrics (13.8, docs/monitoring.md)
├── notification/ shared in-app notification inbox (13.3 + 8.15)
├── report/     the reports on the files (2.16.0): their statements, the daily count, the pages, CSV
├── retention/  how long files are kept, legal holds, the disposal list (13.5): asked by every delete and move
├── settings/   the general settings page and its app_setting rows
├── storage/    the BlobStore port, its filesystem and S3 adapters, the storage write journal,
│               sweeper, checksum backfill, and periodic SHA-256 integrity scrubber (13.2)
├── task/       what waits for a person in the approval of a document - the inbox (8.15)
├── trash/      the recycle bin (2.18.0): into it, back out, purged, its page
├── webdav/     RFC 4918 WebDAV network-drive surface (/dav/**, roadmap 13.19, docs/webdav.md):
│               filter, service, per-user Office scratch store, StAX XML codec, and lock bridge
├── webhook/    webhooks (2.19.0): the subscriptions, the matching in memory, the outbox, the sender, the page
└── shared/     config/, domain/ (AbstractEntity), exception/, util/ (SearchKey, SearchTerms),
                validation/, web/ (the logging interceptor, the exception advice, ApiResult,
                PageResponse)
```

Inside a feature, `domain/` holds the entities, the services, their DTOs and the feature's mapper;
`persistence/` the repositories; `web/` what serves HTTP - a `*Controller` returns a Thymeleaf view
name, a `*Resource` is REST for the pages' own AJAX (session, CSRF) and a `*Api` is REST for
machines (an API key, stateless). A change to how revisions work stays in `file/`.
One feature may call another's services; business logic stays in services, never in a
controller.

## 4. The domain model

Since Phase 7 step 4 (migration `V2.8`) a file's place is one thing: a row in `folder`. The
taxonomy tables that used to sit beside it (`general_tag`, `file_category`, `file_sub_category`,
`main_tag_file`) are gone, and with them the mirror that kept the two in step. Since `V2.9` the
three fixed levels the taxonomy left behind are gone too: a folder is a folder, at any depth.

```
Folder(ROOT "Home")
  └─N─ Folder(FOLDER, depth 1) ──N:1──> TagGroup     the "general tag": a label group, not a place
        └─N─ Folder(FOLDER, depth 2)
              └─N─ … down to filemanagement.folders.max-depth (6)
                    └─N─ FileInfo ──1:N──> FileDetails      files sit in any folder below the root
                          └─N:M─> Tag ──N:1──> TagGroup
```

* **Folder** — one table, one tree, `parent_id` for structure and `path` as a derived index: a
  materialised path of ids with a leading and trailing slash (`/1/5/26/`), built from ids so a
  rename or a move costs nothing, and carrying the trailing slash so `/1/7/` cannot match
  `/1/70/`. `kind` is `ROOT` (one row, `Home`), `FOLDER` for everything below it, `PROFILES`
  (one row, `Home/Profiles`, `V2.11`) or `USER_HOME` (a user's own folder under it, carrying
  `owner_user_id`); `depth` is the level, and the only thing that varies with it. Every
  folder below the root holds folders and files alike, down to
  `filemanagement.folders.max-depth` — a limit for people, not for the code — except
  `Profiles`, which holds homes and nothing else. `quota_bytes` (`V2.11`) caps the bytes of
  every revision beneath the folder, null for none — see "Personal folders and quotas". `name` is a safe
  path segment (`ValidationUtil`: no separator, none of `<>:"|?*`, no control character, not a
  dot-name, no trailing dot or space, not a Windows-reserved name — spaces, dots and Persian
  are fine), at most 100 characters, unique among siblings case-insensitively, and one name is
  reserved at the top level, `files`, the directory the storage layout lives under;
  `display_name` is what a person reads.
* **TagGroup** — what the old *general tag* was: a grouping label carried by a top-level folder
  (`folder.tag_group_id`, required at depth 1, absent deeper). It is **not a folder**, has no
  directory and no level in the tree; creating a top-level folder names an existing group or a
  new one, a rename may change it, and nothing deeper may carry one. Managed on
  `/settings/tag-groups` (`TagGroupService`): name, title, and a delete refused while a folder
  carries the group or a tag sits in it.
* **FileInfo** — the *logical* file (e.g. "the Q3 report"). `folder_id` is `NOT NULL` and names
  any folder but the root (`FileService.targetFolderOf`). Holds `last_version` and the
  visibility `state`.
* **FileDetails** — one *concrete artefact*: a specific (version, format) pair of a `FileInfo`.
  Carries `file_name`, `file_extension`, `content_type`, `file_size`, `version`, `version_name`,
  and `storage_key` — the one record of where its bytes are.
* **Tag / file_tag** — labels, not places. A file's tags are a *function of its folder chain*:
  `TagMirrorService.tagsFor(folder)` is one tag per folder from the top level down to the file's
  own, in the top-level folder's group, named by the folder name and titled by its label;
  `retag(file)` makes the set exactly that, and `retagFilesUnder(folder)` re-derives the subtree
  on the inputs that change it - a rename, a move, a change of group. Unique by `(group, name)`,
  so two folders on one chain both named `HSED` are *one* tag, carried once.
  `findIdsWhoseTagsDisagreeWithTheFolders` must be empty (`FileServiceTest`, `FolderServiceTest`).

### The chain of a file

`FolderService.ancestryOf(folders)` reads, for a whole page of files at once, every folder from
the top level down to each file's own — one `findAllById` over the ids their paths name, which is
what the materialised path is for, since a chain of any depth cannot be fetch-joined. Everything
that used to read three fixed levels reads the chain: the `folderPath` / `folderTitle` on
`FileInfoDTO` and `PublicFileDetailsDTO` (the labels joined with ` / `), the breadcrumb of a
search hit in the tree, and the tags. Queries that a converter will walk fetch the file's folder
(`JOIN FETCH f.folder`) and search across the ancestors with a path-prefix `EXISTS`.

### Where a file's name is unique

Per **folder** — `uq_file_info_name_per_folder`, and since `V2.9` the storage layout cannot
disagree: every file's bytes live under `files/{its own id}/`, so a namesake anywhere is another
file in another directory (section 5). `FileService.isDuplicate` is the friendly error; the
constraint is the guarantee. A file name itself is a safe segment with an extension
(`ValidationUtil.checkCorrectFileName`: at least one dot, the extension letters and digits;
spaces, inner dots and Persian are fine).

### Managing the tree

`FolderService` is the one writer of `folder`: `create(parentId, …)`, `rename`, `move`,
`delete`, each needing `WRITE` on the parent (both parents for a move): a folder's name and place are its
parent's (`FolderAccessService.requireChangeAccess`, issue 111) and each writing an `action_history` row. A rename changes names,
labels and — at the top level — the group; a move rewrites `parent`, `depth` and `path` for the
whole subtree in one transaction, refuses the folder's own subtree, the depth limit and a taken
sibling name, and carries the tag group across (a folder moved to the top level keeps the group
it came from; a top-level folder moved beneath another loses its own). Neither moves a byte or
rewrites a key — that is what `storage_key` is for — and both re-tag the subtree. A delete takes
an empty folder only (409 while it holds folders or files) and its grants go with it
(`ON DELETE CASCADE`). The root and a `USER_HOME` are neither renamed, moved nor deleted. The
explorer is the screen for all four (section 6).

**Deleting a folder with everything in it** (roadmap 10.3) is `FolderTreeDeleteService`, a
class of its own behind a permission of its own (`REST_DELETE_FOLDER_TREE`, on
`DELETE /resource/folders/{id}?recursive=true`), so that pruning empty folders never implies
erasing a subtree. One transaction: every file's rows through `FileService.deleteFileRows`
(each with its own audit row, its bytes' address kept back), then the folders deepest first
(grants cascade), then the bytes, then one audit row for the tree with its totals — so a
database failure anywhere rolls back with the disk untouched, and the bytes are removed
best-effort once the rows are gone: a missing directory is nothing to remove, a failure is
logged, counted in the audit row and left as an orphan directory, never thrown, because an
exception there would restore rows whose bytes were already erased. The single-file delete
follows the same rule for a directory that is already gone. `WRITE` on the parent, as
for the empty delete (grants are path prefixes, so that covers the tree). The cap
`filemanagement.folders.max-delete-files` (default 1000) refuses a larger tree with a 409 that
names the count: a bound on one transaction and one pass over the disk, not a quota; a larger
tree is deleted in parts. The explorer's confirmation names the totals from the folder's
details (`totalFolders`, `totalFiles`).

### How the entities are mapped

Four rules hold across every entity, and each replaced something that was actively wrong.

**Identity lives in `AbstractEntity`.** Every entity extends it, and it owns the `id` plus `equals`,
`hashCode` and `toString` — all three `final`. Previously every entity was annotated `@Data`, which
generated them over *all* fields including the associations:

* `toString()` recursed across `FileInfo` ↔ `FileDetails` until the stack overflowed, so any log
  line or exception message that touched an entity crashed the request;
* `equals`/`hashCode` initialised lazy collections just to answer a comparison;
* `hashCode` included the generated id, which is null before the insert, so an entity put into a
  `HashSet` before flush could not be found afterwards.

The replacements compare ids (via `Hibernate.getClass`, so a lazy proxy equals its entity), hash on
the type, and print `Type#id`. `EntityIdentityTest` pins all three down.

**Audit columns live in `AuditableEntity`.** The six domain tables share `created_at`, `updated_at`,
`created_by`, `updated_by`. The timestamps are written by Hibernate's `@CreationTimestamp` /
`@UpdateTimestamp`; they used to be set by hand in every service, and an update that forgot the
second line kept a stale timestamp.

**Every association is `LAZY`.** Loading one `FileInfo` used to load its two users, its
sub-category, that category, that category's tag, its main tag, *that* tag's sub-category — a join
across the whole schema for a row on a list page. What a query needs it now fetches explicitly;
see §"Fetch plans" below.

**Many-to-many collections are `Set`, not `List`.** A `List`-mapped many-to-many is a Hibernate
*bag*: changing one member deletes every join row for the owner and re-inserts the survivors. It is
also what makes the login query legal — two `List` collections in one `JOIN FETCH` is
`MultipleBagFetchException`.

### Fetch plans

With lazy associations, a query states what it needs. Two shapes appear in the repositories:

* fetching `@ManyToOne` chains is free to paginate — one row per entity either way — so
  `FileInfoRepository.search` returns a `Page` with the whole folder chain attached;
* fetching a collection cannot be paginated in SQL, so those queries return a single row
  (`findByIdAndFetchFileDetails`) and use `DISTINCT`.

`spring.jpa.open-in-view` is **off**. With it on, a lazy association touched during template
rendering silently issues a query from the view layer, which is an N+1 invisible in the service
code. With it off, anything a page needs must be fetched inside a `@Transactional` service method —
which is why no service returns an entity.

**Children are read by query, not through the parent's collection.** `FolderRepository.findChildrenWithTagGroup`,
`countChildFoldersByParent` and `FolderService.delete`'s emptiness checks query the child
tables directly. Reading a parent's collection answers from the persistence context, which can
hand back a collection initialised earlier in the same transaction when it was empty — a folder
that had just gained a child looked empty, and a delete check passed.

### Versions vs. formats

`FileService.createNewFileDetails` branches on `FileUploadDTO.type`:

* `"version"` — must be exactly `fileInfo.lastVersion + 1`. Creates a new `FileDetails` and bumps
  `FileInfo.lastVersion`.
* `"format"` — must be `<= lastVersion`. Copies `version`/`versionName` from a *reference*
  `FileDetails` (`fileDetailsId`) and rejects a duplicate (version, extension) pair.

Both paths require the uploaded file's base name to equal `fileInfo.fileName`.

### Metadata (2.13.0)

A **metadata document** - what is known about a document or a folder that its bytes and name do not
say - is a JSON object in a `jsonb` column: `file_details.metadata` (one per revision; a file's is its
newest revision's) and `folder.metadata`, `NULL` for none and never `{}` (a check constraint says so),
V3.10. The pieces:

* **`MetadataRules`** (`shared.metadata`) - the one validator, asked by every route before anything is
  stored: an object, `filemanagement.metadata.max-bytes` and `max-depth`, keys of 1-100 characters,
  no duplicate key, nothing `jsonb` cannot hold; numbers kept as written (`BigDecimal`). A refusal is
  an `InvalidDataException` with a `metadata.invalid.*` code that names the rule, never the content.
* **The routes in** - `FileService.createNewFile` / `createNewFileDetails` (the form, v1's `metadata`
  field; a new version without one takes the current, unless `inheritMetadata` is off - the S3
  surface, `S3Metadata`, where each `PUT` carries its own), and **afterwards** `FileMetadataService`
  (a file's - every format of its newest version - or a revision's) and `FolderMetadataService` (a
  folder's; never the root or `Profiles`, a home only its user's or an administrator's).
* **Conditions** - `MetadataPrecondition`: `If-None-Match: *` and `If-Match` against the document's
  tag (`MetadataDocument.etag`, of `jsonb`'s own text, read back after each write), `412`
  (`PreconditionFailedException`) otherwise; the web forms send the tag they were opened on.
* **Records** - every change is a `METADATA_CHANGED` file-history event or a `folder_metadata_change`
  row with both documents, and an `action_history` row; an upload's document is on its upload event.
  **Never logged**: a log line says how many keys and bytes, `MetadataDocument.toString` says only its
  size, and the DTOs that carry one exclude it from `toString`.
* **Search** - `MetadataSearchRepository`: containment `@>` through the GIN indexes (`jsonb_path_ops`),
  a folder's document reaching the files below it through `ix_folder_path`'s range, the reader's
  grants in the query (`GrantedFolderPath`); the queue of undescribed folders off the partial
  `ix_folder_undescribed`. `MetadataSearchTest` plans each one.

### Metadata forms (after 2.19.0)

What a folder class asks of metadata (package `form`, V3.44): at most two forms a class, one for its folders' own documents and one for the files below them.

* **Whose form**: a folder's is its own class's. A file's is the nearest folder's above it whose class has one, read off `folder.class_path`
  (`MetadataForms.ofFilesIn`); a nearer form replaces, it is never merged; `NONE` says "no form from here down", `OFF` is as if there were none.
* **Checked** in `MetadataForms.accept` / `acceptChange`, by `FileService` (upload, version), `FileMetadataService` and `FolderMetadataService`: values that mean the
  field's kind are stored as it (`FormCheck.fit`), and a compulsory form that is not met throws `MetadataFormException`, every defect in it. Not for
  S3, v2 and the drive, whose clients cannot be asked again; nor when a folder is made, a file moved or restored: those are listed as defective.
* **The defects are found in SQL** (`FormDefectSql`) by the rules of `FormCheck`; `FormDefectSqlTest` holds the two equal. A pattern is of the part of
  the syntax Java and PostgreSQL read alike (`FieldPattern`).
* **Ranges**: `file_metadata_value` and `folder_metadata_value` hold each top-level key that is a number or a day, typed and indexed, for every document, form or no form.
  **Kept by triggers** on the documents' columns, so no way of writing one can forget them. `MetadataRange` makes the conditions; the files below folders
  within a range are found through an array of those folders, computed once (`below`).
* **The records** (`MetadataRecords`, `/files/metadata-records`): a class's folders or files by the form's fields, filtered, a page at a time, or as Excel (at most 10,000 rows).

### Searching the contents of files (2.15.0)

The text inside the files - a PDF's pages, a scan's words, a spreadsheet's sheets - read by Apache
Tika (deploy/tika, a host of its own) and searched page by page (roadmap Phase 11). Package `content`:

* **The queue** (`file_content`, V3.12) - one row per revision, written `PENDING` by `ContentQueue` in
  `FileService.store`, in the transaction that stores the bytes (every route - the form, v1, v2, S3,
  multipart - stores there): a rolled-back upload has none, a committed one always has one. Removed
  with its revision (`ON DELETE CASCADE`).
* **The worker** (`ContentWorker`, built by `ContentConfig`) - threads of its own (`concurrency`, 1),
  started when the application is ready and only if `extraction.enabled` and the Tika URLs are sound
  (`ContentSearchProperties.whyReadingCannotRun`); nothing calls Tika otherwise, and **no setting of
  it stops the start** - only `engine` other than `postgres` does. A revision is claimed with
  `FOR UPDATE SKIP LOCKED` and a lease, read with no connection held, and its outcome and pages written
  in one short transaction. Tika unreachable or busy (`TikaClient.Unavailable`) puts it back with no
  attempt spent and pauses the worker (30 s doubling to `retry-max-wait-minutes`); `422`
  (`TikaClient.Refused`) is `FAILED` at once; anything else is an attempt, retried after 5 min, 30 min,
  3 h, `FAILED` after `max-attempts`. Nothing escapes the loop. A new upload wakes an idle worker once
  it commits.
* **Reading** (`ContentReader`, `HttpTikaClient`, `TikaReading`) - a PDF or an image to the OCR
  container once (`auto`: a text page read as text, a scanned one recognised), a JPEG decoded here and
  sent as a grey PNG first (`OcrImage`: Tesseract's decoder refuses some that Java reads, issue 122), an
  Office document to the text container; the XHTML streamed and split into pages (`div.page`), slides (`div.slide-content`)
  and sheets (`div.sheet`), the OCR of a page (`div.ocr`) apart; capped at `max-text-mb` (*partial*).
  Each PDF text page judged by its function words (`TextQuality`): stored reversed - put right
  (`TEXT_REVERSED`); garbage - the document read again with `every-page`, the page kept with both
  readings (`BOTH`), if it has at most `reread-max-pages` pages (40; `every-page` OCRs all of them); a
  reading again that fails leaves the first standing (issue 121). An error's body that is markup - the
  document's own XHTML - never reaches a reason (issue 120). A PDF OCR'd to no text is `FAILED`, never `EMPTY` (the JPEG 2000 case).
* **The pages** (`file_content_page`) - a row per page, slide or sheet (0 for what has none), long ones
  in parts of 100,000 characters; `search_text` folded by `ContentFolding` exactly as `SearchKey` folds
  a name and reduced to letters and digits, so matching depends on no locale; `search_vector` its
  generated `tsvector` (`simple`), GIN-indexed.
* **Searching** (`ContentSearchService` over the `ContentSearch` port, `PostgresContentSearch`) - the
  query made of folded words only (`ContentQuery`: units, each required **somewhere in the revision** - on any of its
  pages or in its name (11.7); a word a prefix, a quoted part a phrase within one page); the reader's grants in the
  query (`GrantedFolderPath`), the latest version unless every one is asked for, both **before** any bound. A name that
  matches ranks first, then a page holding every word. Snippets cut in Java from the text
  as read (`Snippets`), the words found marked through the folded text's map, written with `th:text`.
* **Persian forms** (`PersianForms`, 11.7) - asked by the query, never stored: a plural as its singular, an ending after a
  space or a half-space, two neighbouring words as one. `ۀ` and `ة` are folded to `ه`, in the pages and in the names alike.
* **After the reading** (`ContentIndexer`, `V3.36`, 11.7) - each revision's text folded by today's rules and its words
  collected into `content_lexicon`, from the text already stored, for 20 seconds of each minute at most. `file_content.indexed`
  holds the `VERSION` it was done by: a change of the folding raises `VERSION`, and the archive is worked through
  again while the application runs. Until its turn a revision is searched as it was folded before.
* **"Did you mean"** (`SpellingSuggestions`, 11.7) - for a search that found little, the nearest words of the lexicon by
  trigram, offered and never searched unasked - and only when a search for those very words finds something in the reader's
  own scope: a suggestion tells of no document they may not open.
* **The advanced search** (2.16.0, roadmap 12.8) - beside the words, any of: a folder and those below
  it (the range of its `path`, `ix_folder_path`), a fragment of the name (the file list's folded key,
  its trigram index), the file's metadata and a folder's above it (`MetadataConditions`: a key a
  containment test, a number typed as text and a dotted key `a.b` matched both ways, through the GIN
  indexes; a described folder only if the reader may read it - no oracle), kinds, days (Gregorian,
  ISO, in the application's zone, the last included), and the order (best match, newest, oldest).
  `SearchCriteria` carries them; `PostgresContentSearch.conditions` makes each an indexed condition on
  the revision, and `planOf` picks one of five ways with two probes stopped at their bound (the statements are
  `ContentSearchSql`'s, and `ContentSearchPathsTest` asks every way the same question and wants the same answer):

  | The words | The rest | The way |
  |---|---|---|
  | none | anything | `FILES_ONLY` - the revisions alone, newest first, no pages |
  | on at most 20,000 pages | anything | `WORDS_FIRST` - the words' GIN index behind a planning fence |
  | on more | at most 2,000 revisions | `FILES_FIRST` - those revisions, then each one's pages through the key |
  | on more | more, or nothing; by date, size or name | `IN_ORDER` - the revisions walked in the order asked, each tested until the page is full: nothing ranked, nothing left out |
  | on more | more, or nothing; best match | `NEWEST_PAGES` - the newest revisions walked back, each one's pages through the key, until 20,000 pages; said (`limited`) |

  A revision's pages are read through the page key behind a fence (`PAGES_OF_ONE`), never joined as
  a set - joined, the planner scanned every page to keep a few. Measured at 100,000 pages and 10,000
  described files on 2026-12-24 (`AdvancedSearchScaleTest`, `ContentSearchScaleTest`): 16 to 595 ms for the advanced
  ones; a rare word 56-173 ms, a word on 1% of the pages 90-135, on every page 584-761 by best match and 137-215 in an
  order, "did you mean" among 500,000 words 560. The folder chooser offers, by name, the folders the
  reader may walk into (`folderChoices` over `FolderSearchRepository.visibleMatches`: access in the
  statement, the folder named exactly first, a sibling of the same label told apart by its name), with
  their trails - a folder chosen outside the grants is no results, and the page shows no name for it.
* **Never logged**: no text, no snippet, no metadata; the parameters `q`, `name`, `metadata` and
  `folderMetadata` are masked by `GlobalGeneralLogging`. The status page (`/settings/content-extraction`) shows reasons, never text,
  and failures only of files the reader may open. The file's page shows each version's reading beside
  its external id (2.16.0) - the state, the pages and those read by OCR, the characters, the lane, the
  type Tika saw, the attempts and the reason; a pending one only its turn - to whoever holds
  `CONTENT_EXTRACTION_PAGE` (one statement for every version, asked only then), with the retry of a
  failed one for `RETRY_CONTENT_EXTRACTION`.
* **A folder whose files are not read** (2.16.0, `V3.16`): `folder.content_reading` - `NULL` follows the
  folder above (every folder, as migrated), `TRUE` / `FALSE` its own; the nearest folder above with a value,
  itself included, decides, or the folder reads (`ContentReadingSql.reads`, over the few folders with a
  value - `ix_folder_content_reading` - compared on the materialised path). The columns are not mapped on
  `Folder`: written in SQL only (`FolderContentReadingRepository`), so a save of a folder never writes back
  a value read before. A revision queued in a folder that does not read is `EXCLUDED` (`ContentQueue.enqueue`,
  the backfill alike), and the worker asks again after its claim (`excludeIfNotRead`). **Switched off**,
  nothing read changes - its text stays and is found; what was waiting is held back with what comes after; a
  reading under way finishes. **Switched on again**, or a file or a folder moved where it reads, what was held
  back is queued behind new uploads (`ContentQueue.settle`, after the change is written - a folder's move
  arrives as `FolderMoved`). The setting and the queue never race: `settle` holds the advisory lock
  `ContentReadingSql.LOCK` exclusively, queueing holds it shared, so an upload in its transaction while its
  folder is switched on is waited for and queued (`FolderReadingConcurrencyTest` fails without the lock).
  The page `/files/folders/{id}/content-reading` (`FolderReadingController`, `FolderReadingService`) shows
  what decides, the revisions held back and the folders below with their own setting, to whoever may read the
  folder with `CONTENT_EXTRACTION_PAGE` or `SET_FOLDER_CONTENT_READING`; the choice - follow, on, off - to
  whoever holds the latter and may write in the folder; each change in `action_history`. The status page lists
  every folder with a setting of its own the reader may read; the explorer's folder details say whether it
  reads (`contentRead`). Measured at 20,000 folders and 100,000 revisions (`FolderReadingScaleTest`): 2.5 s to
  switch off, 2.7 s on again (the uploads wait that long at most), 7 ms an upload's decision. `/actuator/health` has `contentExtraction`, always
  `UP`, a `warning` when reading cannot run, Tika is lost or an upload has waited a day.

### Webhooks (2.19.0)

A subscription (`webhook`, roadmap 13.18, package `webhook`) names a place - a folder and what is below it, the
folder alone, or a class - the events it wants, an address and its pace; each matching change to a file is `POST`ed
there as S3-shaped JSON, signed (the receiver's side: [webhooks.md](webhooks.md)).

* **Born in the one funnel.** Every change to a file, by any way, records a `file_history` event through
  `FileHistoryService.record`; at its end `WebhookOutbox.queue` matches the event against the subscriptions held in
  memory (`WebhookRuleCache`, `WebhookRules`: the folder's materialised path and class path as text, no statement) and
  inserts a `webhook_delivery` row per match **in the change's transaction** - rolled back with it, or committed with
  it. Off (`filemanagement.webhooks.enabled`), or with no subscription, it returns before any work.
* **Sent off the request.** `WebhookDispatcher` (a `SmartLifecycle`, only while on) asks which subscriptions have a
  delivery due (one statement), takes their due rows under `FOR UPDATE SKIP LOCKED`, each subscription at its own rate
  and concurrency, and hands them to a fixed pool of senders, waking again as each send ends; `WebhookSender` posts with `HttpClient` - no redirect, a timeout, the allowlist checked again, the HMAC
  signature, the receiver's credential, once more at once when a connection gave no answer at all - and the outcome is written in a short transaction of its own: delivered,
  tried again later (1 min to 6 h, eight attempts within a day), or `FAILED`; a run of failures pauses the
  subscription (`AUTO`). Leases let a killed sender's rows go; `WebhookRetention` removes finished rows nightly.
* **Secrets** (`WebhookSecrets`): the signing secret made here and shown once, the receiver's credential typed by a
  person - both AES-GCM under the S3 keys' master key, sealed to their subscription and use.

### Reports on the files (2.16.0)

Thirteen reports at `/reports/{slug}` (roadmap 12.9), package `report`, behind one permission,
`REPORTS_PAGE`: the overview (totals and each top-level folder), the folders a level at a time,
growth month by month, kinds, the largest, versions, uploaders, downloads, cold files, duplicates,
quotas, coverage (metadata and contents) and integrity.

* **Every figure is over the folders the reader may read** - the grants in each statement
  (`ReportRepository`: `seen`, the readable folders, asked once per folder, not per revision); a row
  never names a folder, a file or an uploader the reader could not see. Integrity is over the whole
  installation, so for an unrestricted reader only. A reader whose readable folders are a real share
  of the tree (5 %) has nested loops switched off for the report's transaction (`planFor`, `SET LOCAL`):
  PostgreSQL guesses a few folders for any grant, and walked a reader of half the archive by index.
* **What is recorded decides what is said**: `file_details` says when bytes arrived, not what was kept
  on a day (a deleted revision leaves no row, and `file_history` keeps a deleted file's latest size
  only), so the trend of what is stored and the projection of when the disk is full read
  **`storage_snapshot`** (V3.13) - each top-level folder's files, revisions and bytes, counted once a day
  by `StorageSnapshotJob` (asked hourly, idempotent per day); until two weeks of it exist, the rate is
  drawn from what arrived, and the page says so. Downloads are kept `retention-days`, so a cold file
  is cold over at most that; the page says so too.
* **Months are Jalali months** in `filemanagement.time-zone` (`JalaliDate.monthOf` / `startOf`); a
  statement buckets them with `width_bucket` over the months' starting instants, cast once (cast per
  row it cost 3 s at a million revisions).
* **One shape for all** (`ReportView`): headline figures, tables of typed columns (`Kind`: a size, a
  share, a month, a file, a folder...), notes. One template draws any of them (`reports/reports.html`,
  bars in CSS, no chart library), `ReportFormat` shows a value (Persian digits and units) or writes it
  for a spreadsheet, and every table is a CSV (`/reports/{slug}/csv?table=`): UTF-8 with a BOM, every
  cell quoted, a name that begins as a formula prefixed with an apostrophe.
* **Measured at a million revisions** (`ReportScaleTest`): 0.2-1.3 s a report counted afresh,
  1.3-2.1 s for versions, cold and duplicate files (a grouping of every revision by its file or its
  checksum); a report is kept `cache-minutes` (5) for the same reader and question
  (`ReportCache`), so the next view is immediate. Production's archive is some forty times smaller.

### Magic-number columns

Every entity carries `enabled` and `state` as bare `Integer`s. Per the comment on `FileInfoDTO`:

| Column | Value | Meaning |
|---|---|---|
| `FileInfo.state` | `0` | public |
| | `-1` | private |
| | `1` | "rule base" — declared in a comment, never reachable (`changeFileInfoState` rejects it) |
| `FileDetails.state` | `0` | visible |
| `*.enabled` | `1` | active |

A file is publicly downloadable only when **both** `FileDetails.state = 0` **and**
`FileInfo.state = 0` (`FileDetailsRepository.findPublicFile`).

## 5. Physical storage layout

`BlobStore` has two implementations, and one setting picks which the installation uses
(`BlobStoreConfig`, 2.6.0):

| `filemanagement.storage.backend` | Store | Where a key lands |
|---|---|---|
| `filesystem` (default) | `FilesystemBlobStore` | a path under `base-dir`, resolved by `within` |
| `s3` | `S3BlobStore` - SeaweedFS, Ceph RGW, MinIO, S3 (AWS SDK v2, path-style) | an object in `filemanagement.storage.s3.bucket`, key = `[prefix/]storage_key` |

The key is the same on both, byte for byte: moving an installation from one to the other is a copy
of the bytes (roadmap 4.4), not a change to any row. `S3BlobStore` writes a file that fits in one
part (`part-size-mb`, 16) as one `PutObject` and a larger one as a multipart upload, holding one
part in memory at most; it sends the SHA-256 it computes, which the store keeps - the file's own
for a single part, and for a multipart object a *composite*, the SHA-256 of the parts' SHA-256s
with `-n` (so a copy verifies a large object by computing the same from the file and the part
size, not against `checksum_sha256`); it refuses to overwrite (a `HeadObject` first); it serves a
download lazily, so a `Range` request is a ranged `GetObject`, and holds one of the client's
connections until the last byte is sent - so the pool is `max-connections` (200), no smaller than
the server's request threads (2.7.0; the SDK's own 50 failed the 51st download at once); and
`deleteDirectory` lists `prefix + "/"` and deletes a thousand at a time. A start with `s3` refuses
a missing setting, a missing bucket, refused credentials and a store that does not answer, and adds
the bucket to `/actuator/health/readiness` (2.7.3, issue 104 - the filesystem's root likewise: one
`blobStore` indicator for either backend, with `db`, in the readiness group). A store that goes away while running fails uploads and
downloads with a `StorageUnavailableException` - **503 with `Retry-After`**, as on the filesystem
(2.7.1, issue 100) - and leaves no row and no note behind; the pages that do not need bytes go on
working (`S3OutageTest`). **A store that hangs** - takes the connection and says nothing - costs a
request seconds, not minutes (2.7.1, issue 101): a call that moves no body (every `HeadObject`,
which comes before every read and write, a listing, a delete) has a limit per attempt and in all,
a download waits a limited time for its first byte and is then limited only by silence (its length
is the file's), and the readiness check has one short attempt (`filemanagement.storage.s3.timeouts`,
`S3HungStoreTest`, `S3BlobStoreTest`). The layout below is the filesystem's; in a bucket the same
keys are object keys.

`FilesystemBlobStore` takes the storage root from `FileManagementProperties` and resolves every
key against it.

```
{base-dir}/
├── files/                              every file uploaded since V2.9 (saveByKey creates parents)
│   ├── {shard}/                        since 1.5.0: "s" + file id / 1000, three digits at least
│   │   └── {file id}/                     files/s000/123, files/s001/1234, files/s999/999999,
│   │       └── {fileNameWithoutExtension}/  files/s1000/1000000 - the width grows past a million
│   │           └── v{version}/
│   │               └── {fileName}.{ext}
│   └── {file id}/                      1.4.0: the same, without the shard
│       └── {fileNameWithoutExtension}/v{version}/{fileName}.{ext}
└── {category name}/                    files stored before V2.9, under the names of the two
    └── {sub-category name}/            folders above them as they stood when written
        └── {fileNameWithoutExtension}/
            └── v{version}/
                └── {fileName}.{ext}
```

By the file's *own id* so that nothing above it — a folder renamed or moved, the file itself
moved — changes anything on disk, and a file that leaves a folder leaves nothing behind for a
namesake to collide with; the older layouts stay where they are, because a key records where
the bytes went and nothing rebuilds it. A later version of a file goes beside its first version
whichever layout wrote that (`FileService.directoryOf`, read off the existing key). The
layouts share one root, which is why no top-level folder may be named `files`: `FolderService`
refuses the name and `V2.9` refuses to run where one exists.

The shard (`StorageLayout`, roadmap 10.1) is for what surrounds the application, not for it:
no code lists `files/`, and NTFS finds one entry among a million without trouble — but
Explorer, `dir`, a backup job and a virus scanner all crawl on a directory with a million
children. A thousand directories of at most a thousand is what they can walk. `StorageLayout`
is the one place the shape is written; it is never read back, so files stored flat by 1.4.0
keep their keys and their place. The `s` on the shard is what keeps the two id-based layouts
apart on disk: a flat directory is a bare id, so a shard named `123` would *be* file 123's
directory, and deleting that file would take the shard — a thousand other files — with it.

### The storage port

One interface, one shape, and it is the shape an object store can also take (roadmap 2.2):

```java
StoredBlob put(StorageKey key, InputStream data);   // never overwrites; returns size + SHA-256
Resource   open(StorageKey key);
boolean    exists(StorageKey key);
void       delete(StorageKey key);
void       deleteDirectory(String prefix);          // everything under a prefix
```

A `StorageKey` is the whole location as one opaque string — the value in
`file_details.storage_key` — and it is written once, when the bytes are stored, never rebuilt
from the folder names at read time. That is what lets a folder be renamed or moved, and a file
be moved between folders, without touching a byte (`StorageKeyTest`). The key's own rule is the
one every backend shares: a relative path, no leading slash, no backslash, no empty segment, no
`.` or `..`. Two spellings of one object would otherwise exist, and on a filesystem some of
them would name somewhere else entirely.

**The boundary.** `FilesystemBlobStore.within(relative)` turns a key into an absolute path: the
root is resolved and normalised, the key is resolved beneath it and normalised (which folds
`..`), and the result must still start with the root and must not *be* the root. Anything else
is refused before a filesystem call, whatever the caller spelled (issues 4 and 16). The key rule
and this one both stay: a key can be well formed and still name somewhere it may not.

**`StoredBlob`** is what the store actually wrote — the byte count and the SHA-256 of the bytes
that streamed past, computed during the write rather than taken from the caller. `FileService`
records both on the revision: `file_details.checksum_sha256` (since 1.8.0) and `file_size` as
stored. Phase 4 is what needs the checksum, since copying bytes between two stores is only
verifiable with it (issues 6 and 7). Revisions stored before 1.8.0 get theirs from
**`ChecksumBackfill`**: after the application is ready, on a virtual thread of its own, it reads
each revision that has none, a batch at a time in id order, and writes the digest only where the
column is still null and the key is still the one it read (`recordChecksum`) - no transaction is
held while the bytes stream. A revision whose bytes are missing is logged and left null; the run
ends with a summary line, and a restart resumes with what is still null
(`filemanagement.storage.checksum-backfill-enabled`).

**The contract** every implementation keeps is written once, in `BlobStoreContractTest`: what
`put` refuses, what a missing key answers, what a directory delete takes with it, which keys are
refused. A second store — the S3 adapter of Phase 4 — is finished when it passes that class.

**The storage copy** (2.8.0, roadmap 4.4) moves an installation's bytes between the two stores:
`storage.copy.StorageCopy`, started by `StorageCopyCommand` when the jar is given
`--spring.profiles.active=storage-copy` - outside the application, from its configuration alone.
What it needs beyond the port is `CopyableStore`, which both stores implement and nothing else in
the application uses: `facts` (size, the store's checksum, the copy's own record, without reading),
`copyIn` (the bytes made visible only once they hash to the expected SHA-256 - a temporary name
renamed into place, or a `PutObject` / multipart upload carrying the checksums, completed only
after the whole has hashed right) and `forEachObject` (a listing). Its promises are
`CopyableStoreContractTest`, run against both. The copy reads `file_details` and
`file_storage_write` and never writes the database; its modes, report and runbook are in
[storage-copy.md](storage-copy.md).

### Writing bytes inside a transaction

An upload is one transaction for the database and no transaction at all for the disk. Nothing
makes those two agree by itself, so the agreement is arranged, in `StorageWriter` — the only way
into `put` (roadmap 2.3, [issue 3](issues.md#3-storage-writes-are-not-atomic-with-the-database--s1)):

```
StorageWriteJournal.begin(key)   ← commits by itself, before the bytes exist, on a connection of its own
BlobStore.put(key, bytes)        ← the final key, not a staging one
registerSynchronization(...)     ← afterCompletion:
                                     rolled back → delete the bytes, clear the note
                                     committed   → clear the note
                                     unknown     → leave both; the sweeper decides
```

`file_storage_write` (`V2.13`) is that note, and it is the one record that outlives the
transaction whose outcome is in doubt. What stays in it is what nobody was alive to clear — the
process was killed between the write and the commit — and `StorageSweeper` settles each note
older than `unfinished-after-minutes` against `file_details.storage_key`: a key a revision claims
keeps its bytes, a key nothing claims loses them, a write still under way in this process is left alone however old, and while the store does
not answer the notes wait. A write that failed leaves its note too, unless the key was taken: a store that did not answer may have kept
the bytes. It is a scheduled job (`SchedulingConfig`: they share
`spring.task.scheduling.pool.size` threads), and it reads notes rather than walking the storage root, so its cost is the
number of uploads in flight and not the number of files stored.

**The notes have connections of their own** (`JournalConnections`, at most four, opened when needed, used by plain JDBC and given back at once - Spring's `JdbcTemplate` would keep one
until the upload's transaction ends). An upload holds one connection of the
pool while its bytes are written; when the note took a second from the same pool, twenty uploads beginning together each held one and
waited for another ([issue 170](issues.md)). Nothing else may take a second connection inside a transaction - no `REQUIRES_NEW` on
the way of an upload.

**The bytes go to their final key**, not to a staging key promoted on commit. A promotion has a
window of its own, between the rename and the commit, so it moves the problem rather than
removing it; it would make a stored file unreadable until its transaction committed; and the
failure it is meant to cover is the one the journal covers anyway. The window that remains is a
commit that fails after `afterCompletion` could not run at all — a killed process — which is
exactly what the sweeper is for.

**Physical deletions are durably deferred** (issues 189, 190, `V3.47`). Since 2.18.0 a delete moves rows to the
recycle bin (`Trash`) without touching storage; when `TrashPurge` purges a bin entry, it deletes the database rows and
enqueues the resulting `DIRECTORY` or `OBJECT` addresses into `storage_removal` **inside the same transaction**
(`BlobRemovals`). A rolled-back purge enqueues nothing. `BlobRemovalWorker` drains due rows every minute outside any
database transaction after `filemanagement.storage.remove-after-hours` (default `24` hours, giving live backups a safe
window), verifying the database no longer references the file or revision before deleting bytes, stopping immediately on
`StorageUnavailableException`, treating missing bytes (`ResourceNotFoundException`) as already done, and retrying other
failures with backoff (`1m, 5m, 30m, 2h, 6h`). `RemovalCheck` (`removal`) alerts when any row is more than 24 hours past
its `due_at`.

### Changes to one file, one after the other

Every change to a file - its description, its state, its folder, its metadata, a new version, by whatever way in - first holds its row
(`FileInfoRepository.lockForChange`; a delete, `lockAndReadFolderPath`) and only then reads it. So two new versions take two numbers, and
a file deleted meanwhile is a `404` instead of being written back out of the bin ([issue 163](issues.md)). `FileInfo` and `FileDetails` are
`@DynamicUpdate`: a change writes its own columns, never a check-out's back to nothing. The lock of a change is `FOR NO KEY UPDATE`, which
holds up no row that merely names the file. What was loaded before the lock is read again (`ReadAfterLock`). A name is held first
(`FileNameLock`), so that two new files of one name - or of two spellings the search takes for one - are a file and a `409`. A new file holds its
folder's row once its bytes are written, and deleting a folder holds every folder below it (`FolderRepository.lockSubtree`, in the order of
their ids). The order is always the class lock (`FolderClassLock`), the name, the file, the folder it goes into, the quota, the content queue's.

### What each operation touches

Three things describe where a file is, and they are deliberately independent: the **tree**
(`folder.parent_id`, `folder.depth`, and `folder.path`, a materialised path of ids such as
`/1/5/412/`), the **key** (`file_details.storage_key`, one per stored version, e.g.
`files/9081/report/v2/report.pdf`), and the **bytes** (the file under `base-dir` at exactly the
key's relative path). The key is written once, when the version is stored, and is the only thing
a read ever consults; the tree is what people navigate; the bytes follow the key. The table is
exhaustive — an operation not listed here (changing a description, a state, a permission) touches
none of the three.

| Operation | Tree (`folder` rows) | Keys (`storage_key`) | Bytes on disk | Tags (`file_tag`) |
|---|---|---|---|---|
| **Upload a new file** (`FileService.createNewFile`; web form, v1, v2 `PUT`) | — | one new key, `files/{shard}/{file id}/rev/v1/{revision external id}.{ext}`, the extension in lower case - nothing a person wrote (`StorageLayout.keyFor`, 2.10.0; 1.5.0 - 2.9.0 put the title where `rev` is) | one file written at that path; `put` creates the directories and refuses an existing key | derived: one tag per folder from the top level down, in the top-level folder's group |
| **New version / new format of a file** (`createNewFileDetails`) | — | one new key under the file's id directory, in the current layout, **whatever its first version's**: a file stored flat under `files/{id}` or under the old `{category}/{sub}` layout then holds revisions in two directories, each recorded on its own row | one file written; nothing else moves | — |
| **Delete one version or format** (`deleteFileDetails`; 2.18.0) | one row in the recycle bin: a folder of its own under the bin (its holder), and a file in it made to hold the revision | **nothing** - the row moves to the holding file and keeps its key, which still names its own file's id | **nothing** | — |
| **Delete a file** (`deleteCompleteFileById`, or deleting its last version; 2.18.0) | one row in the recycle bin: a holder under the bin; the file's `folder_id` set to it | **nothing** | **nothing** | left as they were (a restore derives them again) |
| **Create a folder** (`FolderService.create`; by hand, v1, or S3 making the folders of a key) | one row: `parent_id`, `depth = parent + 1`, `path = parent.path + id + "/"`, `key_path = parent.key_path + name + "/"` (`""` for a top-level folder, a bucket - `Folder.onCreate`, V3.9); `class_id` from the parent's class (`FolderClassRules`, 2.17.0) and `class_path = parent.class_path + class + "/"`; and **the rows of its class's template**, made with it the same way (`FolderService.makeTemplate`) - or nothing at all when the parent's class refuses the name | — | **nothing** — a folder has no directory until its first upload | — |
| **Rename a folder** (`rename`: name, label, or at the top level the group) | that row's `name` / `display_name` / `tag_group_id`; `path` and `depth` unchanged (they are ids); when the name changed, `key_path` **rewritten for the whole subtree** in one statement (`FolderRepository.rewriteKeyPathsBelow`) - a top-level folder's name is in no key, so its rename rewrites none | **nothing** | **nothing** — a file stored under the old layout keeps its old directory name; one stored under `files/` never had a folder name in it | re-derived for every file beneath, when the name or the group changed |
| **Move a folder** (`move`) | the folder's `parent_id`; `depth`, `path` and `key_path` **rewritten for the whole subtree** (`/1/5/412/…` → `/1/9/412/…`) in one transaction, and `class_path` by a statement from the database's values (`FolderRepository.rewriteClassPaths`) - the folder keeps its class; `tag_group_id` set to the former top-level folder's group when the target is the root, cleared when a top-level folder goes below another | **nothing** | **nothing** | re-derived for every file beneath (the chain of names changed, and possibly the group) |
| **Set a folder's class** (`FolderClassAssignment.set`, 2.17.0) | that row's `class_id`; `class_path` **rewritten for the folder and its subtree** in one statement; the template's rows its new class holds, where missing | **nothing** | **nothing** | — |
| **Apply the classes below a folder** (`FolderClassAssignment.run`, 2.17.0) | `class_id` of each folder below without one that the rules class, then `class_path` repaired in one statement; each classed folder's missing template rows, a folder per transaction | **nothing** | **nothing** | — |
| **Move a file** (`FileService.moveFile`) | — (the file's `folder_id` changes) | **nothing** | **nothing** — the file's directory is its own id, wherever it is filed | re-derived for the file |
| **Delete a folder**, empty or with everything in it (`Trash.deleteFolder`, behind `FolderTreeDeleteService`; 2.18.0) | a holder under the bin; the folder's `parent_id` set to it, and `path`, `key_path`, `depth` and `class_path` **rewritten for the whole subtree** by statements - as a move, without loading a row; its grants, class, settings, metadata and tag group kept on the rows | **nothing** | **nothing** | left as they were |
| **Restore from the bin** (`TrashRestore`; 2.18.0) | a file: its `folder_id`; a revision: its `file_info_id` back to its file (and its version, when that number was taken); a folder: as a **move** (`FolderService.restoreFromBin`) - paths, keys, depths, class paths, the tag group at the top level; the holder row and the entry gone | **nothing** | **nothing** | re-derived for every file restored |
| **Purge from the bin** (`TrashPurge`; 2.18.0, durable queue V3.47) | every row of the entry gone, deepest first, then its holder and the entry; grants cascade; `storage_removal` rows inserted in the same transaction | every key of every file beneath gone | **durably deferred (`BlobRemovalWorker`)** after `filemanagement.storage.remove-after-hours` (default 24h): each file's own directory, read off every revision's key by its shape (`StorageLayout.fileDirectoryOf` - never by counting parents), the shard directory left; under the old layout the file's `…/{title}/` directory, the shared `{category}/{sub}/` left; a revision purged alone, its own key and nothing else; a key of no known shape, or one under another file's id, refuses the purge before any row goes; live-reference check before deleting; retries across crashes and store outages; `RemovalCheck` alerts if >24h overdue | rows cascade |
| **Change a tag group's name or title** (`/settings/tag-groups`) | — | — | — | — (tags hang off the group's id) |

What follows from the table:

* **Retention and legal hold are asked first** (13.5, `RetentionProtection`): a delete - of a file, a revision, a folder - and a
  purge are refused while a rule or a hold keeps anything of it; so are a move out of a held folder, and a move, a restore
  elsewhere or a change of class that would take a file out from under the rule that keeps it. With no rule and no hold,
  each asks one statement ([access.md](access.md#retention-and-legal-hold)).
* **Nothing is removed but by a purge** (2.18.0, roadmap 13.1). Every delete is a move into the recycle bin -
  a folder of its own outside the tree (id 0, `/0/`), which no grant reaches and every list leaves out
  ([access.md](access.md#the-recycle-bin)) - and the rows and bytes of what was deleted stay until a purge, by hand
  or every night after `filemanagement.trash.retention-days`.
* **`folder.path` and `storage_key` are two different things.** The first is an index over the
  tree and changes with every move; the second is an address on disk and never changes. A move of
  a folder holding ten thousand files is a few `UPDATE`s on `folder` and `file_tag` and zero disk
  I/O.
* **The directory tree under `base-dir` is not a mirror of the folder tree**, and it stops being
  one the first time a folder is renamed or moved. For files stored since `V2.9` it never was:
  `files/s009/9081/` says nothing about where file 9081 is filed. The database is the only source of a
  file's place; a backup is the database **and** `base-dir` together
  ([deployment.md](deployment.md)).
* **Three layouts, one root.** A file stored before `V2.9` lives under the names its two
  upper folders had when it was written and stays there through every rename and move; every
  later version of it goes beside it. A file stored by 1.4.0 lives flat under its own id, one
  stored since 1.5.0 under a shard and its id. The only place they could meet is a top-level
  folder literally named `files`, which `FolderService` refuses and `V2.9` checks for. Nothing
  relocates the old files
  ([issue 81](issues.md#81-base-dir-holds-three-layouts-side-by-side--s3-by-design-recorded)).
* **Deleting removes what is the file's own and nothing above it.** Under an id-based layout
  that is the id directory, so a deleted file leaves no empty directory behind — a million
  deletions must not leave a million of them — and the shard directory, which is shared, stays.
  Under the old layout it is the file's `{name}/` directory, and the shared
  `{category}/{sub}/` above it is left, possibly empty: removing it would mean deciding whether
  it is "ours", which that layout cannot answer safely. Which case applies is read off the
  stored key (`StorageLayout.isIdBased`).
* **`key_path` is the S3 surface's, derived like `path`** (V3.9, 2.12.0): the names from below the
  bucket down to the folder, each with its `/`, so an object's key is `key_path` + title + `.` +
  extension, and the listing reads folders in that order off two byte-ordered indexes
  (`ix_folder_parent_key_path`, `ix_folder_bucket_key_path`). Create, rename, move and a user's home
  renamed with the user (`UserHomeService`) keep it; `FolderRepository.findRowsWhoseKeyPathDisagrees`
  is empty after each (`FolderServiceTest`), and every start on the `prod` profile sets any row that
  disagrees (`KeyPathRepair` - what a rollback to a release before 2.12.0 leaves).
* **Tags are derived, never stored independently.** Every operation that changes a file's chain
  of folder names re-derives `file_tag` for the files beneath, and
  `FileInfoRepository.findIdsWhoseTagsDisagreeWithTheFolders` is empty after each
  (`FolderServiceTest`, `FileServiceTest`).

## 6. HTTP layers

There are four parallel HTTP surfaces over the same services:

| Kind (in a feature's `web/`) | Base path | Returns | Auth | Purpose |
|---|---|---|---|---|
| `*Controller` | `/files`, `/users`, `/roles`, `/api-keys`, `/settings/upload`, `/settings/content-kinds`, `/settings/tag-groups`, `/settings/general`, `/files/explorer`, `/` | Thymeleaf view names | form login, session | the UI |
| `*Resource` | `/resource/**` | JSON (`ApiResult` or a DTO) | form login, session, CSRF | AJAX called by the pages themselves |
| `FileApi` | `/api/v1/files` | JSON | an API key, stateless | external integrations |
| `ObjectStoreApi` | `/api/v2/{bucket}` | JSON, S3-style | `Authorization: Bearer fmk_…` (an API key), stateless | external integrations, scoped to folders |

The v2 surface is described by an OpenAPI document at `/api-docs/v2-object-store` and a Swagger
page at `/swagger-ui/index.html`, both behind `VIEW_API_DOCS` on the browser chain and switchable
off with `springdoc.api-docs.enabled` / `springdoc.swagger-ui.enabled` (roadmap 9.6).

### The REST contract

Both JSON surfaces answer the same way. This was not true until the cleanup pass: each endpoint
caught its own exceptions and invented its own wording, so the same failure came back as 400 from
one path and 404 from another.

**Success** is `ApiResult` for a mutation and a DTO for a lookup:

```json
{"outcome": "DELETED", "resource": "fileDetails", "id": 41}
```

`outcome` is one of `CREATED`, `UPDATED`, `DELETED`, `STATE_CHANGED`. The status code carries the
meaning; the body carries the identity of what changed. Success is always 200 — the pages branch
only on `xhr.status === 200` and never read the body.

**Failure** is an RFC 9457 problem document, `application/problem+json`:

```json
{
  "type": "https://github.com/hnpanther/file-management/blob/main/docs/issues.md#resourcenotfoundexception",
  "title": "ResourceNotFoundException",
  "status": 404,
  "detail": "file info with id=999999 not exists",
  "path": "/resource/files/file-info/999999"
}
```

The status comes from the `@ResponseStatus` on the exception class, so the exception is the single
source of truth:

| Exception | Status | Means |
|---|---|---|
| `ResourceNotFoundException` | 404 | the id does not exist |
| `DuplicateResourceException` | 409 | something with that name already exists |
| `DependencyResourceException` | 409 | still referenced — a category with sub-categories, a tag with files |
| `InvalidDataException` | 400 | a value outside the allowed set, or a missing required field |
| `BusinessException` | 417 | a rule the caller could not have known from the request alone |
| `StorageUnavailableException` | 503, `Retry-After: 30` | the storage behind the request failed - the object store does not answer or hangs, the disk is full (2.7.1, issue 100); the request is worth sending again. A `BusinessException` by type, so what caught one still does |
| — (`AccessDenied`) | 403 | `@PreAuthorize` refused |
| — (`InvalidRequestBody`) | 400 | the body is not readable JSON |
| — (`InvalidParameter`) | 400 | a path variable or query parameter will not convert |
| — (`Unexpected`) | 500 | anything else; the message is generic |

Authentication is the one answer that does not come from this advice. `/api/**` takes an API key and a
missing or wrong one is a **401** carrying `WWW-Authenticate`, produced by an explicit entry
point on that chain. It used to be `302 Location: /login`: `BasicAuthenticationEntryPoint` reports
with `sendError`, whose ERROR dispatch re-entered the filter chains as `/error` — which no longer
matches `/api/**`, so the session chain answered with a redirect. Since `GET /login` returns 200,
any client that follows redirects could read a final 200 and conclude a failed call had succeeded.

The wording of the generic messages depends on the surface: `/api/**` gets English, because its
callers are programs, and everything else gets the Persian bundle. A domain exception's own message
is English on both and is passed through untouched.

A request that accepts `text/html` gets `error.html` at the same status instead of the problem
document, so a browser navigation still lands on a page.

### Endpoint inventory

<details>
<summary>Thymeleaf controllers</summary>

| Method | Path | Permission |
|---|---|---|
| GET | `/` | permitAll - it only redirects: to the file list for whoever may see it, to the public files otherwise |
| GET | `/login` | permitAll |
| GET / POST | `/files/create`, `/files` | `CREATE_FILE_PAGE`, `SAVE_NEW_FILE` |
| GET | `/files/public-files` | open to everyone, or to signed-in people only - the `public-files.anonymous` setting, asked on every request (`PublicFilesAuthorizationManager`); no permission beyond being signed in |
| GET | `/files/public-download/{id}` | the same switch (`?inline=1` is honoured only for `ContentTypes.inlineSafe` kinds; every download carries `nosniff` and a `default-src 'none'` CSP) |
| GET / POST | `/settings/general` | `GENERAL_SETTINGS_PAGE`, `SAVE_GENERAL_SETTINGS` |
| GET | `/files/file-info`, `/files/file-info/{id}` | `GET_ALL_FILE_INFO_PAGE`, `FILE_INFO_PAGE` |
| GET | `/files/file-info/{fileInfoId}/file-details/{fileDetailsId}/download` | `DOWNLOAD_FILE` |
| GET | `/files/folders/{folderId}/archive` - the folder and what is below it as one ZIP: what the reader may read of it, at most `filemanagement.folder-archive.max-files` and `max-size`, 429 above `per-user` at once | `DOWNLOAD_FILE` |
| GET / POST | `/files/file-info/{fileInfoId}/file-details/create`, `.../file-details` | `SAVE_NEW_FILE_DETAILS_PAGE`, `SAVE_NEW_FILE_DETAILS` |
| GET / POST | `/users/**` | one permission per handler; `POST /users/{id}/home` creates the user's personal folder (`CREATE_USER_HOME`), `POST /users/{id}/home/quota` sets or clears its quota in megabytes (`SET_FOLDER_QUOTA`). `POST /users/{id}` refuses a changed username unless the principal holds the ADMIN role |
| GET | `/roles`, `/roles/create`, `/roles/{id}` (`?tab=permissions`, `folders` or `upload`) | `GET_ALL_ROLE_PAGE`, `CREATE_ROLE_PAGE`, `UPDATE_ROLE_PAGE` |
| POST | `/roles` (a name only; answers with a redirect to the new role's page) | `ADMIN`, as every `POST` below it (issue 154) |
| POST | `/roles/{id}/permissions`, `/roles/{id}/folders` - the edit page's first two tabs, each saved alone, each the complete selection of its tab | `ADMIN` |
| POST | `/roles/{id}/upload-policy` - the third tab (`GLOBAL`, or `OWN` with the ticked kinds) | `ADMIN` |
| POST | `/roles/{id}/copy` (`newRoleName`) - a new role with the source's permissions, folder grants and own upload policy | `ADMIN` |
| GET / POST | `/share/{token}` | permitAll — the landing page, and the download (a `POST`, with the password when the link has one); unknown, expired, revoked and used-up tokens are one 404 |
| GET | `/files/share-links` | `SHARE_LINKS_PAGE` (one's own links; every link with `REVOKE_SHARE_LINK`) |
| GET | `/files/content-search` (`q`, `name`, `folder`, `metadata`, `folderMetadata`, `type`, `from`, `to`, `sort`, `all=1` for every version, `page`) - the search, in contents and beyond (2.16.0); a 404 while `filemanagement.content-search.enabled` is off | `SEARCH_FILE_CONTENTS` |
| GET | `/files/content-search/folders` (`q`) - the folders the search's chooser offers: those the person may walk into, with their trails, as JSON | `SEARCH_FILE_CONTENTS` |
| GET | `/settings/content-extraction` - the status of reading contents | `CONTENT_EXTRACTION_PAGE` |
| POST | `/settings/content-extraction/{fileDetailsId}/retry` (`file` - sent from the file's page, which it answers with: `?readingQueued` / `?readingNotQueued`), `/settings/content-extraction/retry-failed` | `RETRY_CONTENT_EXTRACTION` |
| GET | `/files/folders/{folderId}/content-reading` - whether a folder's files are read for the search, and what decides it (2.16.0) | `SET_FOLDER_CONTENT_READING` or `CONTENT_EXTRACTION_PAGE` (and read access to the folder) |
| POST | `/files/folders/{folderId}/content-reading` (`choice` - `INHERIT`, `ON`, `OFF`) | `SET_FOLDER_CONTENT_READING` (and write access to the folder) |
| GET | `/settings/online-users` - who is signed in, each person's sessions (2.16.0) | `ONLINE_USERS_PAGE` |
| POST | `/settings/online-users/end` (`session` - a session's handle), `/settings/online-users/end-all` (`userId`) | `END_USER_SESSION` |
| GET | `/reports`, `/reports/{slug}` (`folder`, `months`, `days`) - the reports on the files (2.16.0), over the reader's folders | `REPORTS_PAGE` |
| GET | `/reports/{slug}/csv` (`table`, and the report's own) - one of its tables as CSV | `REPORTS_PAGE` |

</details>

<details>
<summary>REST — /resource/** (session)</summary>

| Method | Path |
|---|---|
| GET | `/resource/folders/children?folderId=&page=&size=&folderPage=&folderSize=&filter=&folderAround=` - files and child folders each paged (2.11.0, roadmap 12.4: a page of folders with the level's total in `folderPage`; `filter` narrows both by name; `folderAround` opens the folders' page that holds that child), or `?fileId=` for the folder a file is in at the page that lists it - "show in the explorer"; a 400 if both are given (each file entry names its latest revision - of the latest version, the format uploaded last - as `latestFileDetailsId`, for the explorer's download), `/resource/folders/{id}` (one folder's details: trail, group, direct and total counts, audit), `/resource/folders/search?query=&folderId=` (folders by id / name / label as `folders`, at most 20, the reader's folder access in the statement - the number typed first, the name typed exactly next (2.16.0, issue 123); files paged as `hits`) (`REST_GET_FOLDER_CONTENT` / `REST_SEARCH_FOLDER_CONTENT`, or `FILE_EXPLORER_PAGE`) |
| GET | `/resource/folders/tag-groups` (`REST_GET_TAG_GROUPS` or `REST_CREATE_FOLDER`) |
| POST | `/resource/folders` `{parentId, name, displayName, tagGroupId | newTagGroupName}` → 201 (`REST_CREATE_FOLDER`; under the root a group is needed, deeper none is taken; 400 past the depth limit) |
| PUT | `/resource/folders/{id}` `{name, displayName, tagGroupId?}` (`REST_RENAME_FOLDER`; the group only at the top level) |
| PUT | `/resource/folders/{id}/move` `{parentId}` (`REST_MOVE_FOLDER`; 400 into itself, past the depth limit; 409 on a taken name) |
| DELETE | `/resource/folders/{id}` → `{"outcome":"DELETED","resource":"folder"}`, 409 while not empty (`REST_DELETE_FOLDER`) |
| DELETE | `/resource/folders/{id}?recursive=true` → the same, with every folder, file and byte beneath; 409 above `filemanagement.folders.max-delete-files`, 400 for the root or a home (`REST_DELETE_FOLDER_TREE`) |
| DELETE, PUT | `/resource/files/file-info/{id}`, `.../change-state`, `.../move` `{folderId}` (`REST_MOVE_FILE_INFO`: 400 into the root, 403 without write on both folders, 409 on a taken name) |
| DELETE, PUT | `/resource/files/file-info/{id}/file-details/{fdId}`, `.../change-state/{newState}` |
| PUT | `/resource/users/{userId}/change-enabled`, `.../change-login-type/{type}` |
| POST | `/resource/files/file-details/{id}/share-links` `{minutes?, password?, maxDownloads?}` → 201 `{link, url}`, the token shown this once (`CREATE_SHARE_LINK` and `READ` on the folder; 400 below one minute or download, or without a password under `REQUIRED`) |
| DELETE | `/resource/share-links/{id}` (`CREATE_SHARE_LINK` for one's own, `REVOKE_SHARE_LINK` for anyone's; 403 otherwise) |
| GET | `/resource/files/tree/children?type=&id=&page=&size=&filter=` → `{nodes, page, filter}`, a page of the level, folders then files (2.11.0) |
| GET | `/resource/folder-grants/children?parentId=&page=&size=&filter=`, `/resource/folder-grants/search?query=` - the access tree of the role and key pages, a level at a time and by name (`REST_GET_FOLDER_GRANT_TREE`, `UPDATE_ROLE_PAGE`, `CREATE_API_KEY_PAGE` or `UPDATE_API_KEY_PAGE`) |

</details>

<details>
<summary>REST — /api/v1/files (an API key)</summary>

| Method | Path | Permission |
|---|---|---|
| GET | `/health-test` | `API_HEALTH_TEST` |
| POST | `/` (multipart; private unless `public-file=1` or `true` - since 1.7.0, before which it was public unless `0`; the place is `folderId`, the id of any folder below the root — a request without it is a 400 naming the parameter; the pre-step-4 triple is ignored) | `API_SAVE_NEW_FILE` |
| DELETE | `/file-info/{fileInfoId}/file-details/{fileDetailsId}` (each id a number or an external id - below) | `API_DELETE_FILE_DETAILS` |
| DELETE | `/file-details/{fileDetailsId}` (the same delete by the version's id alone) | `API_DELETE_FILE_DETAILS` |
| GET | `/file-info/{fileInfoId}/file-details/{fileDetailsId}/download` | `API_DOWNLOAD_FILE` |
| GET | `/file-details/{fileDetailsId}/download` (the same download by the version's id alone) | `API_DOWNLOAD_FILE` |
| GET | `/file-info/{fileInfoId}/download` (`?version=`, `?format=`) - a file by its own id: the latest version, or the one named; a version with several formats and no `format` is a 400 listing them (1.9.0) | `API_DOWNLOAD_FILE` |
| GET | `/content-search` (`q`, `name`, `folderId`, `metadata`, `folderMetadata`, `type`, `from`, `to`, `sort`, `allVersions`, `page`, `size`) - files by the text in them and the rest (2.15.0, 2.16.0), each with the pages it matched on; a 404 while the search is off | `API_SEARCH_FILE_CONTENTS` |

The id-only forms with `folderId` on the upload are the contract an integration keeps since Phase 7
step 4: nothing in them names anything but a folder and a version. **Since 2.4.0 every id in these
paths is an external id** - the file's or the revision's `external_id`, a UUID in any case
(`ExternalId`, converted like any path variable, so a segment that is not one - a number included -
is the 400 `InvalidParameter` a malformed id always was, and for a number says the parameter takes
the external id). From 1.8.0 to 2.3.0 a path took the number too, while the clients moved over.
The upload answers `fileId`, `fileDetailsId`, `fileExternalId`, `fileDetailsExternalId` and
`checksumSha256`, as before; only the external ones can be sent back. An external id is a name,
not a permission: the folder check is the same. A person reads a revision's external id on the
file page when their role holds `VIEW_FILE_EXTERNAL_ID` (ADMIN does).
Every v1 download says which revision it served - `X-File-External-Id`, `X-File-Details-Id`,
`X-File-Details-External-Id`, `X-File-Version`, `X-Checksum-SHA256` (`FileApi.serve`) - and a
`HEAD` answers those alone, with the stored size as `Content-Length`, without opening the file
(Spring would otherwise run the `GET` and read the whole file to discard it). **The client-facing guide is [api-v1.md](api-v1.md).** Both deletes are judged on the file's own folder
(`requireWriteAccess` on the `FileInfo`), the same way a download and a new version are. The
whole group takes a Bearer API key, which reaches its own folders only, and no password.

</details>

<details>
<summary>REST — /api/v2 (Bearer API key; roadmap 9.3)</summary>

Every handler requires `API_KEY`, which every key carries and no person does, or `ADMIN`. Which
objects a call actually reaches is decided by folder access inside `ObjectStoreService`: a key's
own scopes, never its creator's. A bucket is a top-level folder, matched case-insensitively and with
`_` ≡ `-`; a key is the path beneath it, decoded, with the version as a segment.

| Method | Path | Answers |
|---|---|---|
| GET | `/{bucket}?prefix=&delimiter=/&max-keys=&continuation-token=` | 200 listing; 404 no such bucket; 403 outside the key's folders |
| GET | `/{bucket}/{folders…}/{file}/v{n}/{file}.{ext}` (zero or more folder segments below the bucket) | 200 bytes with `ETag`, `Last-Modified`, `x-fm-version`; 206 for a `Range`; 404; 403 |
| GET | `…?metadata`, or `HEAD` on the URL above | 200 metadata as JSON / headers only |
| PUT | `/{bucket}/{folders…}/{file}/{file}.{ext}` — **no** version segment; the body is the file | 201 with the canonical key and `x-fm-version`; 409 if the key names a version; 403 without `WRITE` on the folder |
| DELETE | `/{bucket}/{folders…}/{file}/v{n}/{file}.{ext}` | 204; removing the last version removes the file |

Not S3-compatible: no Signature V4, no XML, so the AWS CLI and SDKs do not connect (roadmap 9.4).
A runnable client — upload, inspect, download, list, delete, standard library only — is in
[`template/v2_client.py`](../template/v2_client.py); it takes the base URL, the key, the bucket and
the folder from environment variables and never holds a credential in the file.

</details>

## 7. Security model

### Three filter chains

`SecurityConfig` publishes three `SecurityFilterChain` beans, and a fourth for the S3 surface:

* **`@Order(0)` `s3SecurityFilterChain`** (2.9.0) — `securityMatcher("/s3/**")`, stateless, CSRF and
  CORS off, nothing but `S3AuthenticationFilter`: AWS Signature V4 in the `Authorization` header or a
  pre-signed URL, checked against an `S3` key's secret (`ApiKeyService.s3Credential`, decrypted by
  `S3SecretCipher`); on success a principal like a bearer key's - its creator, the key's id beside
  them, the `API_KEY` authority. Refusals, the filter's and the chain's, are S3's XML (`S3Errors`).
  What it serves, and how, is [api-s3.md](api-s3.md). A multipart upload (2.14.0,
  `S3MultipartService`) keeps its parts as files in the upload temporary directory and its state in
  `s3_multipart_upload` / `s3_multipart_part`; completed, it is one `S3ObjectService.put` of the
  parts read as one body (`S3PartsBody`) - no second path for a file to be stored by.

* **`@Order(0)` `actuatorSecurityFilterChain`** — `securityMatcher("/actuator/**")`, stateless,
  permits `/actuator/health`, `/actuator/health/**` and `/actuator/info`, asks `/actuator/prometheus` for the metrics token
  (`MetricsAuthorizationManager`, 13.8), and refuses everything else under `/actuator` with a plain 403, whether or not it is
  exposed (roadmap 9.5).
* **`@Order(1)` `apiSecurityFilterChain`** — `securityMatcher("/api/**")`, CSRF off, CORS off,
  `SessionCreationPolicy.STATELESS`. `ApiKeyAuthenticationFilter` is the only way in (issue 130): a request carrying `Authorization: Bearer fmk_…` is resolved through
  `ApiKeyService.authenticate` (hash comparison, enabled, not revoked, not expired) into a principal
  whose `id` is the key's creator and whose `apiKeyId` is set; a password is not compared, only recorded
  as refused (`SignInAudit.passwordNotTaken`) - except of the accounts the operator named for the time an integration takes to
  move (`ApiPasswordAccounts`, `filemanagement.api.password-accounts`, empty by default), which sign in by HTTP Basic through the same
  `LockoutAuthenticationManager` as a person; anything but a good key gets the chain's single
  401 entry point. The filter never writes a response of its own.
* **`@Order(2)` `securityFilterChain`** — everything else. CSRF **on** (all AJAX templates read
  `_csrf` / `_csrf_header` from `<meta>` tags and set the header), form login at `/login`,
  logout by `POST /logout` with its token (a `GET` goes to `/`). PermitAll list: `/`, `/share/**`, `/favicon.ico`, `/css/**`, `/js/**`,
  `/vendor/**`; `/files/public-files/**` and `/files/public-download/**` follow the
  `public-files.anonymous` setting (`PublicFilesAuthorizationManager`).
  **Two entry points for an unauthenticated request**, chosen by what made it
  (`SecurityConfig.isScriptCall`): a script — `X-Requested-With: XMLHttpRequest`, or an `Accept`
  that asks for JSON and not HTML — gets `401` and no `Location`; a person navigating is sent to
  `/login` as before. The same predicate decides what is *not* remembered for replay after login.
  Before the split, an expired session answered a `fetch` with a redirect the browser followed,
  and the script received the login page's HTML with a `200` (issue 77).

### Authentication

`AuthenticationManagerBuilder` is assembled conditionally on
`filemanagement.auth.ldap.activedirectory.enabled`:

* **off** → `DaoAuthenticationProvider` only (BCrypt against the `app_user` table; the username is
  matched without case, so `admin` signs in to `Admin` on any database - issue 86).
* **on** → `ActiveDirectoryCustomAuthenticationProvider` first, then `DaoAuthenticationProvider`.
  The AD provider is shaped for a real directory: several controllers as a JNDI fail-over list,
  connect/read timeouts on every bind, an optional PKCS12 truststore handed to JNDI through
  `LdapTrustStoreSocketFactory` (self-signed controller certificates, pinned), and a hostname
  check that can be switched off only when that pin exists. `deployment.md`, "Active Directory
  behind a load balancer"; `ActiveDirectoryConnectionTest` exercises the trust with a real
  handshake.

`User.loginType` gates which provider may accept a user: `0` = either, `1` = local DB only,
`2` = Active Directory only. `UserDetailsServiceImpl` refuses `loginType != 0 && != 1`; the AD
provider refuses `loginType != 0 && != 2`.

**Wrong passwords are counted** (2.7.4, issue 105): the manager the form and the drive use is the built one
wrapped in `LockoutAuthenticationManager`, so the form and the drive's HTTP Basic share `LoginAttempts` - after
`filemanagement.auth.lockout.max-failed-attempts` (5) wrong passwords in a row a username is refused
for `lock-minutes` (15), the right password included, before any provider is asked. Counted by the
name typed (no account needed, so a lock reveals no names), only for `BadCredentialsException`, in
memory; the form redirects a lock to `/login?locked`. API keys are not counted.

**A one-time code** (roadmap 13.23, package `identity.otp`): for an account with `otp_enabled`, while the setting of `/settings/otp` is on, a right password ends in
`OneTimeCodeRequiredException` and `/login/code`, not in a session signed in. `OtpChallenges` keeps the code in memory for that session (hashed; six digits, one use,
two minutes, five tries), `OtpSender` posts it to the organisation's service off no transaction, and the session's id changes once more when the code is right. **Not sent is
not signed in.** A wrong code counts in `LoginAttempts` with the passwords. The drive's HTTP Basic, which has nowhere for a code, refuses such an account; `/api/**`
takes keys and is untouched. Neither the code nor the header's value is logged; `RememberedCredentials` asks again when the account's option changes.

**The locked sign-ins** (2.7.5, roadmap 12.1): `LoginAttempts` also keeps, per name, the last five
distinct addresses of its attempts (from the request's `WebAuthenticationDetails`, so the client's
behind the proxy) and the attempts its lock refused, which never lengthen it.
`/settings/locked-sign-ins` (`SignInLockController`, `LOCKED_SIGN_INS_PAGE`) lists what is counted
now, fifty names a page with their accounts in one statement; `UNLOCK_SIGN_IN` forgets one name's
count and lock (`SignInLockService.unlock`), recorded in `action_history` as `UNLOCK SIGN-IN` -
against the account, or entity id 0 for a name nobody has - and refused for an account holding
ADMIN unless the principal holds it (`UserService.requireAdministratorFor`).

### Authorization

Authorities are **not** roles — they are `PermissionEnum` constants, one per handler method
(~70 of them). `UserDetailsServiceImpl` loads a user's permissions through their roles and, if
any role is named `ADMIN`, additionally grants the synthetic `ADMIN` authority. Every handler
carries `@PreAuthorize("hasAuthority('X') || hasAuthority('ADMIN')")`.

### Roles: two fixed, the rest edited on a three-tab page (1.9.0)

* **`FixedRole`** defines three built-in roles. **DOC_CONTROL_MANAGER** coordinates Document Control across units, with no platform privileges. **ADMIN** is
  everything, and says so: the name gives its holders the `ADMIN` wildcard and passes every folder
  check (`FolderAccessService`); the role *holds* every assignable permission row
  (`FixedRole.everything()`, computed from `PermissionEnum`, so a constant added in a release is
  ADMIN's on the next start); and its holders may upload every kind the content catalogue knows,
  built-in and custom, up to the server's cap (`UploadPolicyService.administratorLimits`, computed
  on each upload, so a kind added on the content-kinds page is theirs at once). It has no folder
  grants and no upload policy row - it needs neither. **USER** is what every new account is given
  (`UserService.createUser`): `FixedRole.USER_PERMISSIONS`, which is the groups `FILE_READ`,
  `FILE_WRITE`, `FILE_DELETE`, `FOLDER_MANAGE` and `SHARE_LINKS` - and no folder grants, so with
  folder access on its holders reach their own personal folder (a direct `WRITE` grant from
  `UserHomeService`) and whatever else they are granted, nothing more. **With folder access off,
  USER's permissions apply to every folder.** USER follows the system-wide upload policy. The
  services refuse every change to either (`RoleService.requireEditable`, called for permissions,
  folder grants and `UploadPolicyService.saveForRole`), and `DataInitializer.reconcile` brings
  both back to the definition on every start - copying anything extra of USER's into
  `USER_PREVIOUS` first and giving that copy to every holder of USER, so no one loses access;
  nothing of ADMIN's needs keeping (section "Bootstrap").
* **`PermissionGroup`** sorts every assignable permission into exactly one group (`FILE_READ`,
  `USERS_ADMIN`, ...). It is **for the role page only**: ticking a group ticks its members in the
  browser, and what is saved is the members - no table stores a group and no `@PreAuthorize`
  names one, so a group can be redrawn without a migration. `ADMIN` and `API_KEY` are
  `NOT_ASSIGNABLE`: never offered, and kept as they are when a role's permissions are saved.
  `PermissionGroupTest` fails when a new `PermissionEnum` constant is in no group.
* **The edit page** (`role/role-edit.html`, `RoleController`) is three tabs - permissions, folder
  access, upload policy - each its own form posting to its own address and answered with a
  redirect back to the same tab with a flash message; saving one never touches the other two.
* **Only an administrator makes or changes one** (issue 154), or an API key: either can be given anything. `GET_ALL_ROLE_PAGE`,
  `UPDATE_ROLE_PAGE` and the key pages' permissions show the pages read-only (`read_only_notice`).
* **A permission taken from a role** ends its holders' sessions after the commit (`RolePermissionsRemoved`, issue 155).
* **Copying** (`RoleService.copyRole`) makes an independent new role with the
  source's permissions, folder grants and own upload policy, held by nobody. A copy of ADMIN gets
  every assignable permission but not the name's two privileges (the wildcard, the folder bypass).
* **Only an administrator changes a username** (`UserService.updateUser`): holding
  `SAVE_UPDATED_USER` edits the rest of a person's details, not the name they sign in with. Asked
  of the database (`RoleService.isAdministrator`, the ADMIN role), like the folder bypass.
* **An administrator's account is an administrator's business** (issue 91). Whoever may reset an
  administrator's password, disable them or hand out ADMIN holds ADMIN in effect, so `UserService`
  refuses each of those - and every change to an account holding ADMIN, and every change that
  gives or takes the role - unless the person making it holds ADMIN too
  (`requireAdministratorFor`). The last **enabled** administrator can be neither disabled nor
  demoted (`requireAnotherAdministrator`). Ordinary accounts are managed with the ordinary
  permissions.

### Folder access — the second question

> The whole model as an administrator sets it up - every source of a grant, folder classes and class grants
> (2.17.0), what each operation needs - is [access.md](access.md); this section is how it came to be.

Since Phase 6 there is a second, independent question: not "may this user list folders" but "may this
user see *this* folder". Both must pass.

* `folder` is the tree — `Home` and folders beneath it to any depth — written only by
  `FolderService` (section 4).
* A grant is a row in `role_folder` or `user_folder` naming a folder and a verb, and it covers
  everything beneath that folder - or, since 2.17.0, a row in `role_class_grant` naming a class, a verb and
  optionally a scope folder, covering every folder of the class within the scope and what is beneath each
  ([access.md](access.md#folder-classes-and-class-grants)). `folder.path` is a materialised path of ids with a leading and
  trailing slash (`/1/5/26/`), so "is this inside that grant?" is a prefix test and an indexed range
  scan.
* **The verb is `READ` or `WRITE`, and `WRITE` implies `READ`** (roadmap 9.1). One ordered column
  rather than two flags, so "may write but may not read" cannot be represented and nothing has to
  decide what it would mean. `FolderAccess` keeps two reduced path lists, and every write path is in
  the readable one as well — but they are reduced independently, because a `READ` on a parent must
  not swallow a `WRITE` on its child.
* `FolderAccessService.accessFor(principalId)` resolves it once per call into a `FolderAccess`; the
  `ADMIN` role is unrestricted and reads no grant rows at all.
* **An API key is scoped to its own folders, not to its creator's** (roadmap 9.2). A request
  authenticated with `Authorization: Bearer fmk_…` carries a principal whose `id` is the person
  who created the key — so `principalId` and `action_history` are unchanged — and whose
  `apiKeyId` sends `accessFor` to `api_key_folder` instead. There is no administrator shortcut
  on that path: a key reaches what it was granted however powerful its creator is. **And a key
  is outside the enforcement flag**: the flag exists so that switching enforcement on cannot
  lock people out before their roles have grants; a key is created with its grants, so its scope
  applies whether the flag is on or off. Since 1.2.0 a key also holds the three v1 file
  authorities (`API_SAVE_NEW_FILE`, `API_DELETE_FILE_DETAILS`, `API_DOWNLOAD_FILE`), so an
  integration uses the v1 id routes with a key and
  reaches exactly what it would reach on v2.
* **Readable and traversable are different.** A grant can sit in the middle of the tree, and the
  holder has no right to the folders above it — but hiding those would leave no route down to what
  they do have. So an ancestor of a grant is shown and can be opened, revealing only the branch that
  leads to the grant; its other branches and any file content stay hidden. `canRead` answers the
  first question, `isOnPathTo` the second, and `visible` is their union.
* Enforcement covers the tree, the folder listing and search behind the explorer, the file list
  (pushed into the query, so paging counts stay honest), the file page, both download endpoints and
  — since roadmap 9.1 — every upload path, which is what closed issue 76. The public page and
  download are deliberately outside it: they show files marked public, to everyone or to
  signed-in people, as the `public-files.anonymous` setting says.
* **The tree addresses a node by its folder id** — including the ids a search hit reports; there is
  no other id since step 4. A file is addressed by its own id and authorised through its folder.

**It is on by default in the shipped configuration.** `application.properties` and the production
deployment templates set `filemanagement.folder-access.enabled=true` (fail-closed, issue 197), so
non-administrators only reach folders granted to them or their roles. Grants are set on the role
edit page, one three-state control per folder — no access, read, or read and write. Explicitly
setting the flag to `false` makes `accessFor` answer "unrestricted" for every person (used only as
a temporary, audited migration override or in tests that omit the property).

With the flag off, holding `DOWNLOAD_FILE` still grants download of every file, private ones
included (issue 14) — the endpoint permission is then the only check there is.

### Personal folders and quotas

A user may have one folder of their own, `Home/Profiles/{username}` (kind `USER_HOME`,
`V2.11`, roadmap 10.4), made by `UserHomeService.ensureHome`: the folder under `Profiles`
(kind `PROFILES`, one row, created or adopted by the migration), named after the user and
labelled with their name; a `WRITE` grant in `user_folder` for that user directly, so that
with folder access on they reach it without any role; and the quota
`filemanagement.profiles.default-quota-mb` gives a new home (`0` for none). Idempotent, one
transaction, one `action_history` row. It is asked for by the new-user form (a box ticked by
default) and by the user's page (`POST /users/{id}/home`, `CREATE_USER_HOME`) — an
administrator's decision each time, never on a sign-in. A personal folder does **not** change
where anyone lands after signing in - the landing page is what it always was; it is one more
place to go, a link in the navigation offered to whoever has one and may open the explorer
(`UserHomeNavigation.folderIdOf`, asked by the navbar fragment, so the lookup happens on the
pages that render a menu and nowhere else). A home is renamed only with its user (`UserService.updateUser` →
`renameHomeOf`), moved by nobody, deleted by nobody — `FolderService` and the tree delete
refuse all three for `ROOT`, `PROFILES` and `USER_HOME` alike (`isSystemFolder`) — and
nothing is created under `Profiles` by hand (`canHoldFolders` and `canHoldFiles` say no).

**The quota** is a column on `folder`, not on the user, so the check is one and general:
`FolderQuotaService.requireRoom(target, bytes)` walks the target's path, and every folder on
it carrying `quota_bytes` must satisfy `used + incoming <= quota`, `used` being
`SUM(file_details.file_size)` over that folder's subtree, computed each time (a maintained
counter would drift; the sum runs over the index on `path`). It is asked again when the bytes are written, under a lock of
that folder's quota (`requireStillRoom`), so that uploads at once cannot pass it together. It is asked before anything is
inserted on every path that adds bytes: `createNewFile`, `createNewFileDetails` (version and
format alike), `moveFile` (with the file's revisions as the incoming size) and
`FolderService.move` (the subtree's), the last two skipping any quota folder the source
already sits under — a move within a quota adds nothing to it, a move out asks nothing. A
refusal is `QuotaExceededException`, a 409 that names the folder, its quota, its usage and
the size; the upload forms say it in Persian, the JSON layers return it as problem detail. A
home's quota is set, changed or cleared on the user's page (`POST /users/{id}/home/quota`,
megabytes or blank, `SET_FOLDER_QUOTA`); lowering it below what is stored is allowed and
simply stops the next upload. The explorer's folder details show `usedBytes / quotaBytes` on a
folder that carries one.

### Temporary share links

A share link (`file_share_link`, `V2.12`, roadmap 10.5) is a link to one stored **revision**,
valid for a number of minutes, optionally behind a password, optionally for a number of
downloads, that anyone holding it may download at `/share/{token}` **without signing in** and
outside folder access — the link is the access. Which is why making one needs the access:
`CREATE_SHARE_LINK` and `READ` on the file's folder (`ShareLinkService.create`), the same test
as downloading the file oneself. The validity is clamped to
`filemanagement.share-links.max-minutes` silently (the answer names the real expiry), defaults
to `default-minutes`, and `password=REQUIRED` makes a password mandatory for the installation.

The token is 32 random bytes, base64url; only its SHA-256 is stored, as for an API key, so the
table never holds a working link, and the token is shown once — in the answer to the creation —
and never again. The revision, not the logical file, so that a link hands out what its maker
saw and not a version uploaded later; deleting the revision or the file removes its links
(`FileService`, entity by entity, not left to the schema's cascade). A visitor sees a landing
page on `GET` — the file, its size, when the link ends, a password field if there is one — and
the `POST` is the download, so that a link previewer or a prefetch never spends one of a capped
link's downloads. Unknown, expired, revoked and exhausted tokens are one identical 404
(`ShareLinkService.usable`), so the token space cannot be probed; a wrong password
`max-failed-attempts` times locks the link for `lock-minutes`, and BCrypt checks it in constant
time. A download reads the row **locked** (`findByTokenHashForUpdate`), because it writes the
count: without it two downloads arriving together would both pass a cap of one. The token
travels in the path, so every place that writes a path down masks it
(`GlobalGeneralLogging.maskSecrets`: `/share/***`) - the access log, the exception log and the
problem JSON's `path` alike. Revoking is the maker's (`CREATE_SHARE_LINK`) or anyone's under `REVOKE_SHARE_LINK`, which
also shows every link on `/files/share-links` (`SHARE_LINKS_PAGE` shows one's own). Creation,
revocation and every download are `action_history` rows — the download on the maker, since the
visitor has no principal. The clock is a bean (`ClockConfig`) so that expiry and locks are tested
without waiting.

### Enabling and disabling an account

`user.enabled` is asked by Spring Security when it authenticates (`UserDetailsImpl.isEnabled`),
which stops the next sign-in but not a session that already exists - so
`UserService.changeEnabled(userId, 0, …)` also ends them, through `ActiveUserSessions` and the
`SessionRegistry` the browser chain registers into (`SessionRegistryConfig`, a configuration of
its own because `SecurityConfig` would close a bean cycle). The count of ended sessions is part
of the `action_history` row. The switch is on the user's page and on the users list, both behind
`REST_CHANGE_USER_ENABLED`.

**Who is signed in** (2.16.0): the registry is a `TrackedSessionRegistry`, which remembers of each
session when, from which address and with which browser it signed in - taken off the signing-in request
(bound by Spring Boot's `RequestContextFilter` before the security filters; the address the proxy
reported, as everywhere) and forgotten with the session. `/settings/online-users` (`OnlineUserController`,
`ONLINE_USERS_PAGE`, over `OnlineUserService`) lists each person signed in on this instance with their
sessions - the latest used first, a session used in the last five minutes marked active, the accounts in
one statement - and `END_USER_SESSION` ends one session, or all of a person's (their own others, when
it is the person asking). **A session is named by its handle, never its id** - the id is the cookie
that signs its holder in; the handle is the first 20 hex of its SHA-256 (`ActiveUserSessions.handleOf`).
Nobody ends the session they are using from here; an administrator's sessions are ended only by an
administrator (`requireAdministratorFor`, issue 91); each end is in `action_history` (`END SESSION` /
`END SESSIONS`) and the log. Only the browser's sessions are there - an API key or v1's password keeps
none - and a browser closed without signing out stays until the session times out. An ended session's
next request is sent to `/login?expired`, which says why (a script's gets a 401) - the expired-session
strategy in `SecurityConfig`, which a disabled account's sessions take too; Spring's own answer was a
line of English text. Ending a session leaves the account as it was: disabling it is what keeps someone out.

### Run-time settings

`app_setting` (`V2.10`) holds the switches an administrator flips without a restart, one row per
name, read by `AppSettingService` on every use - a lookup by unique key, chosen over a cache
because the one reader that matters is the security chain. The first switch,
`public-files.anonymous`, decides whether `/files/public-files` and `/files/public-download/**`
answer a visitor who is not signed in: `PublicFilesAuthorizationManager` sits on those two
paths in the browser chain in place of the `permitAll` they carried, grants everyone while the
switch is on, and otherwise grants only an authenticated, non-anonymous principal - so a
visitor is sent to the login form like any other protected page, and the login form drops its
"public files" link while the switch is off. Edited on `/settings/general`
(`GENERAL_SETTINGS_PAGE` / `SAVE_GENERAL_SETTINGS`); every change is an `action_history` row.

### The upload policy

Which kinds of file may be uploaded, and how large each may be, is a setting rather than a
constant: `upload_policy` and `upload_policy_rule` (`V2.6`), edited on `/settings/upload`
(`UPLOAD_POLICY_PAGE`, `SAVE_UPLOAD_POLICY`) for the whole system, on a role's edit page for that
role alone, and on an API key's page for that key alone (2.16.0, `upload_policy.api_key_id`, `V3.15`;
a policy belongs to one role, one key, or neither - the system-wide one - `ck_upload_policy_one_owner`).
The rules:

* **What is on offer is the catalogue, never more.** `ContentTypes` lists the kinds it can
  recognise from their first bytes; the policy chooses among them and sets a size. A kind the
  application cannot verify cannot be allowed by any setting.
* **A role without a policy of its own is governed by the system-wide one; with one, by that
  alone.** An own policy that lists nothing means the role may upload nothing.
* **Across several roles, the union**: a person may upload what any of their roles allows, up to
  the largest limit any of them gives for that kind — the same way permissions combine. A person
  with no role has the system-wide limits.
* **An API key: its own policy if it has one, the system-wide one otherwise** (2.16.0, roadmap 12.7) -
  on v1, v2, S3 and a multipart upload's start alike (`effectiveLimitsFor` asks `ActingApiKey`), whoever
  made it: not its creator's roles' policy, and not the administrator's exemption below. Set on the
  key's page (shown with `UPLOAD_POLICY_PAGE`, saved with `SAVE_UPLOAD_POLICY` as well as the key's own
  permission; a section posted without it changes nothing), validated before the key is written, copied
  to the key that replaces a revoked one, recorded in the action history.
* **The administrator is above the policy** (1.9.0): a holder of the ADMIN role may upload every
  catalogued kind - built-in and custom - up to the server's cap (`administratorLimits`),
  whatever the policies say. Computed on each upload, not stored: a custom kind added on the
  content-kinds page is the administrator's immediately, with no policy to edit. A copy of the
  ADMIN role does not inherit this; it follows the policies like any role.
* **One enforcement point.** `UploadPolicyService.requireAllowed` is called in
  `FileService.newFileDetails`, which every route that stores a file passes through — the form,
  v1, v2, a new version. A refusal is `UploadRefusedException` (a 400 whose `detail` names the
  kind or the size and the limit); the pages say the same in Persian, and the upload form shows
  the person's own limits and restricts the file picker to them.
* **The server's cap is the ceiling.** `spring.servlet.multipart.max-file-size` is enforced by the
  container before any of this; a limit above it is refused on save, and the pages show it.
* **Each way in may have a lower ceiling** (roadmap 13.22, `upload_channel_limit`, `V3.35`): the pages, v1, v2, the
  drive, S3 and the IMS, on the same settings page. No row is the server's cap. It holds for everybody, the
  administrator and every key included, and the smallest of the three applies: the server's cap, the channel's limit,
  the policy's for that kind. **The channel is read from the request's own path** (`UploadChannel.current()`), never
  from anything the client says. `UploadPolicyService.largestBodyBytes()` is what a receiver bounds a body by while it
  arrives; `requireAllowed` asks again of the file as stored, a multipart upload's joined parts included. A machine is
  answered `413` (S3's `EntityTooLarge`), a person in words. What the application writes itself - a filled form, a
  stamped or labelled copy - is `GeneratedContent` and no channel's.

### Receiving a file

Every upload is written to the upload temporary directory (`UploadTempDirectory`) as it arrives, with no database
connection held, and stored from there; none is ever a `byte[]` (roadmap 13.21).

* **Two ways to be written.** A form (the pages, v1, the IMS) by Tomcat, as `upload_*.tmp`, as soon as anything reads a
  parameter of it - which is in `CsrfFilter`, before any controller. A bare body (a v2 `PUT`, S3, the drive) by the
  application: `SpooledRequestBody`, an S3 part by `S3MultipartService`. `UploadMultipartConfig` makes both the same directory.
* **`UploadSpace` says whether there is room**, before a byte is written: what the disk has free, less
  `filemanagement.upload.temp-min-free`, less what the uploads in progress have yet to write; a person's further upload
  gets at most half of what is left. A body of unknown length takes its room 32 MB at a time. `UploadSpaceFilter` does it for
  forms, ahead of `CsrfFilter`; there a form with a file from **nobody signed in** is not written at all but sent to the sign-in
  page. A refusal is `UploadSpaceException`: a sentence on a page, `503` with `Retry-After` in the APIs, `ServiceUnavailable`
  in S3, `507` on the drive.
* **A client that asks first (`Expect: 100-continue`) is answered first**: the go-ahead is sent when the body is read, so a
  refusal reaches it before it sends anything (`UploadMultipartConfig`).
* **`UploadTempFiles`** removes what a killed process left, by the names above only, and only from a configured directory.
* **The storage copy is inside the transaction**: `FileService.store` streams the temporary file to the `BlobStore` and
  holds one connection (in the IMS the document's lock as well) for as long as that takes - some 11 to 16 seconds for a gigabyte on an SSD. A slow
  sender holds none.
* **The IMS passes `ImsContent`** (a size and a stream) through `ImsDocumentPort`, and gets a `Resource` back. Only what
  POI works on is read whole, by `readControlledRevision(id, person, maxBytes)`, up to `DocxTemplateEngine.MAX_BYTES`.

### The content security policy

Every page is sent with `Content-Security-Policy` (`shared.web.csp`, roadmap 13.24):

```
default-src 'self'; script-src 'self' 'nonce-...'; style-src 'self' 'unsafe-inline'; img-src 'self' data:;
object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'; report-uri /csp-report
```

A script that got into a page - in a file's name, a description, a form's answer - does not run: it has no nonce, and
the nonce is new for every answer. `ContentSecurityPolicy` makes it before the handler runs, puts it in the request as
`cspNonce` for the templates, and writes the header; an answer with a policy of its own (an inline preview) keeps it.
`filemanagement.csp.mode` is `enforce`, `report-only` or `off`.

What a browser stopped it posts to `POST /csp-report`, a chain of its own with no session and no CSRF token: anybody may
post there, so a report is at most 8 KB, always answered `204`, and written to the log as one line per different thing an
hour, two hundred at most (`CspReports`), without the query string and with a share link's token taken out. How a page is
written under it: [ui.md](ui.md#what-the-content-security-policy-asks-of-a-page).

### The content catalogue

What `ContentTypes` can recognise has two halves. The **built-in** kinds are in code, each with
its signature (`%PDF-`, the PNG header, the ZIP and OLE2 containers, `ftyp`, ...); they cannot be
edited or removed, and they are the only kinds a browser may ever render inline. The **custom**
kinds are rows of `content_kind` (`V2.7`), added on `/settings/content-kinds` (`CONTENT_KIND_PAGE`,
`SAVE_CONTENT_KIND`, `DELETE_CONTENT_KIND`) and registered into the same static registry by
`ContentKindService` at start-up and after every change, so an upload route cannot tell the two
apart: same extension check, same byte check, same served type. A custom kind is an extension, a
media type and a rule - a signature of at least two bytes at an offset, or "text only" (no NUL in
the first block). It is never inline-safe.

The page has a **probe**: hand it a sample and it answers, without storing a byte, with the
extension, what Tika makes of the first bytes (`tika-core`, detection only), the bytes as hex,
whether the catalogue already knows the extension and whether the bytes would pass its rule. The
add-form is prefilled from that answer; what gets stored is what the person submits.

Two things can never become a kind: a built-in extension, and anything a browser would execute
as a document of this origin (`html htm xhtml shtml svg xml xsl xslt js mjs`,
`ContentTypes.isBrowserActive`) - refused by the service and, as a second line, skipped by the
registry. A new kind is on the upload-policy pages from then on, allowed for nobody until ticked;
deleting one also deletes every policy rule that named it, and files already stored under it
keep their rows and are served as `application/octet-stream` attachments.

### Bootstrap

`BootstrapConfig`'s runner runs only when the `prod` or the `local` profile is active. `DataInitializer`
inserts any missing `PermissionEnum` value, creates the `ADMIN` and `USER` roles, brings both to
their `FixedRole` definition - which is how a permission added in a release reaches ADMIN: the
seeding inserts its row and the reconcile gives it to ADMIN, in the same start (anything extra of
USER's is first copied into `USER_PREVIOUS` and given to the same people, with a WARN line saying
so; nothing is written when both already match) - and creates the `Admin` account if absent (password from `filemanagement.bootstrap.admin-password` -
`FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD` - or generated and logged once, at WARN, to the console and
`app_log.log`; there is no default password). The pre-flight report that preceded step 4 is gone with the step: `V2.8`
itself refuses to run on a database that would have failed it (section 10).

## 8. Cross-cutting concerns

**Audit trail** — `ActionHistoryService.saveActionHistory(entity, id, action, userId, ...)` writes an
`action_history` row. It is called explicitly from the services after each mutation; it is not an
aspect, so coverage depends on the author remembering.

**The file history** (2.5.0) — `file_history`, one row per thing that happened to a file:
`FILE_UPLOADED`, `VERSION_ADDED`, `FORMAT_ADDED`, `DESCRIPTION_CHANGED`, `FILE_MOVED`,
`FILE_PUBLISHED` / `FILE_UNPUBLISHED`, `REVISION_PUBLISHED` / `REVISION_UNPUBLISHED`,
`REVISION_DELETED`, `FILE_DELETED`, `SHARE_LINK_CREATED` / `SHARE_LINK_REVOKED` (`FileEvent`, stored
by name). `FileHistoryService.record` writes it from `FileService` and `ShareLinkService`, in the
transaction of the change (`MANDATORY`): a refused or rolled-back change leaves no event. Each row
copies in what a person reads - the name, the revision's version, format and size, the folders
above as one line, the username, the API key - and has no foreign key to the file, its revisions
or its folder, so a file deleted with every revision, or a folder deleted with everything under
it (one event per file, naming the folder), keeps its account. A file is followed by its external
id, never reused; its number is kept only to relate to `action_history`. Read as a `Slice` - a page
and whether there is another, never a count - through one index per way of reading it (one file,
everything by time, one event, one person, one API key, and a trigram index on the folded name),
two statements a page; a search by name plans for its value (`SET LOCAL plan_cache_mode =
force_custom_plan`, `FileHistorySearch`), since a cached generic plan walked the time index for a
name found in a few rows. A reader sees the events of the folders their access reaches. Pages:
`/files/history` (`FILE_HISTORY_PAGE`), a file's own on its page, `/api-keys/{id}/activity`
(`API_KEY_ACTIVITY_PAGE`). `action_history` stays as it was - the general audit trail.

**Who downloaded what** (2.7.0) — `file_download`, one row per download: the time, the channel
(`DownloadChannel`: the file page, a preview, the public files, a share link, API v1, API v2), the
file and revision with their name and version copied in, the folder, the person (id and username)
or the API key, the share link, and the client's address - so a file is answered for with or
without a user behind it. Every handler that sends bytes calls `DownloadAudit.served` once it has
decided to; that is where a `HEAD` and a `Range` that does not start at byte 0 (a PDF viewer's
later requests) are told apart from a download, and where the address is read - the request's
remote address, which Tomcat takes from `X-Forwarded-For` when the proxy sending it is trusted
(`server.forward-headers-strategy=native`). `DownloadRecorder` never makes a download wait or fail:
`record` puts the event on a bounded queue (10,000) and returns; a daemon thread writes what is
queued every second with one batched `INSERT` per 200, through `JdbcTemplate` on a connection of
its own, outside any request's transaction; a batch the database refuses is written again record by record, and only the one refused is dropped, in the log, a
full queue drops and warns at most once a minute, and a clean stop writes what is queued (it is a
`SmartLifecycle` below the web server's phase, so it stops after the last request). The same
actor taking the same revision through the same channel within 60 seconds is one download. No
foreign key: a record outlives the file, the link and the folder. Read like the file history - a
`Slice`, newest first, one index per way of reading (everything, one file, one person, one key, one
address), scoped by folder access - at `/files/downloads` and on a file's page
(`FILE_DOWNLOADS_PAGE`). `DownloadRetention` removes records older than
`filemanagement.downloads.retention-days` every night, 10,000 rows a statement;
`filemanagement.downloads.enabled=false` records nothing.

**Which API key did it** (2.3.0) — a request made with an API key runs as the key's creator, so
`userId`, `created_by` and `action_history.user_id` are that person. The key itself is read from
the request by `ActingApiKey` and recorded beside them without any caller passing it:
`ActionHistoryService` writes it into `action_history.api_key_id` on every row, and `FileService`
into `created_by_api_key_id` on the file and the revision it creates (the two places every route
creates them). The file page shows «از طریق API با کلید «title»» in the creator's place
(`FileMapper.withApiKeyTitles`, off the keys `findByIdAndFetchFileDetails` fetches). Downloads are
not recorded in the database (roadmap 9.2).

**Logging** — one writer per concern:

* `LoggingInterceptor` (registered by `MyWebMvcConfigurer`) writes two lines per request: what
  arrived - method, path (a share-link token masked), caller, the signed-in user, the handler
  Spring chose - and what was answered.
* A handler adds only what the interceptor cannot know, with
  `GlobalGeneralLogging.detail("...")` - an id, a name, a decision. The six-line preamble that
  used to rebuild the request line by hand in over a hundred handlers is gone (roadmap 2.1,
  issue 25).

`logback-spring.xml` writes to `filemanagement.log.path` (`FILEMANAGEMENT_LOG_PATH`, default
`./logs`), rolling daily and at 10 MB, keeping 10 days within 1 GB.
`com.hnp.filemanagement` is at `debug`, root at `info`.

**Two messages for one refusal.** An `InvalidDataException` may carry a message code beside its
English message (issue 89). The API answers the English one as the detail, as before; a page shows
the code's text from `messages.properties`, so a person reads which rule and which file - «نوع
فایل .vsdx برای شما مجاز نیست؛ ...» - rather than "enter the information correctly". The upload
path gives one to every refusal a person can fix; the generic sentence is left for what a person
could not have caused.

**Exception handling** — one `@ControllerAdvice`, `GlobalExceptionHandler`. It picks its shape from
the request: `Accept: text/html` gets `error.html` at the right status, anything else gets an
RFC 9457 `ProblemDetail`. The status is read off the `@ResponseStatus` annotation on the exception
class rather than hard-coded in the advice, so adding an exception type does not mean editing the
advice.

There used to be a second advice scoped to `FileApi` which disagreed with this one — an
authorization failure was 403 through one path and 400 through the other — and the page controllers
each caught their own exceptions and flattened them. Both are gone; see §6, "The REST contract".

The page controllers still catch, and should: they re-render the submitted form with a message
beside it, which a status code cannot do.

**Mapping** — one mapper per feature (`UserMapper`, `RoleMapper`, `FileMapper`,
`ActionHistoryMapper`, 2.1.0, issue 29), each saying which associations must be loaded before it
is called, each unit-tested with no Spring and no database (`MappersTest`).

**Time** (2.2.0, issue 24) — every time is an instant: `TIMESTAMPTZ(0)` in the database, `Instant`
in the entities and DTOs, `Instant.now(clock)` for "now". A wall clock exists only where a person
reads or types one, and its zone is `filemanagement.time-zone` (`Asia/Tehran`), which is the zone
of the application's `Clock` (`ClockConfig`) - never the server's, so a host or container on UTC
changes nothing but the log's timestamps.

* Server-rendered pages format through `JalaliDate` (`@jalali.format(instant)`, or
  `@jalali.local(instant)` for a Gregorian page);
* the pages' scripts read the zone from `<meta name="app-time-zone">` (`fragments.html`) and hand it
  to `Intl.DateTimeFormat` - the explorer's dates, the share dialog's expiry (`appDateTime`);
* a date a person types - the day an API key expires on - is a day in that zone
  (`ApiKeyService.endOf`).

JSON carries instants as ISO-8601 in UTC (`2026-09-19T13:03:55Z`); the v1 API carries no times.

**Search** (1.8.0, 2.2.0, issues 86 and 21) — a search is a fragment of a folded key:
`SearchKey` folds names, descriptions and folder labels in Java (case, Persian and Arabic digits,
the half-space, the marks) into `search_*` columns, and a query asks
`REPLACE(key, ' ', '') LIKE '%term%'` with the term folded the same way. `V3.2` puts a trigram
GIN index (`pg_trgm`) on exactly that expression for every searched column, so PostgreSQL reads
only the rows that can match and then checks each against the `LIKE` - the results are what they
would be without the index. Two rules keep it that way:

* **write the expression as the index has it** - `REPLACE(x.searchName, ' ', '')` - or the planner
  will not use the index; `SearchIndexTest` plans every search's actual SQL and fails if one does
  not;
* **match across tables with a `UNION` of ids, not an `OR` with an `EXISTS`** - a file matched
  through the folders above it (`FileInfoRepository.search`, `FileDetailsRepository.searchPublicFiles`)
  is found per arm through an index; the same condition as an `OR` reads every file and, for each,
  every folder (73 seconds for 205,000 files, against a few milliseconds). An empty search goes to a
  query that does not search at all (`findPageWithFolder`, `findPublicFiles`).

## 9. Request flow — uploading a new file

```
POST /files (multipart)
  └─ FileController.saveNewFile
       ├─ @PreAuthorize SAVE_NEW_FILE || ADMIN; public? REST_CHANGE_FILE_INFO_STATE too (v1: API_PUBLISH_FILE), else 403
       ├─ @Validated(InsertValidation): the required fields only; the file's kind is the service's to judge
       └─ FileService.createNewFile(dto, principalId, publicFile)          @Transactional
            ├─ targetFolderOf(dto): folderId → any folder but the root, else 400
            ├─ folderAccessService.requireWriteAccess(access, folder)
            ├─ isDuplicate(baseName, folder) → 409 if taken in this folder
            ├─ ValidationUtil.checkCorrectFileName
            ├─ build FileInfo (folder, state, lastVersion = 1); tagMirrorService.retag(fileInfo)
            ├─ build FileDetails v1: UploadPolicyService.requireAllowed(principal, file) → kind and size for this person
            │                        then externalId = random UUID, storageKey, content_type = ContentTypes.detect
            ├─ fileInfoRepository.save(fileInfo)          ← cascades to FileDetails
            ├─ actionHistoryService.saveActionHistory × 2
            └─ storageWriter.write(fileDetails.storageKey, bytes)          ← disk write, LAST
                 ├─ StorageWriteJournal.begin(key)   ← committed by itself, on a connection of its own
                 ├─ blobStore.put(key, bytes)        → StoredBlob: size, SHA-256
                 ├─ registerSynchronization → rolled back? delete the bytes; either way clear the note
                 └─ fileDetails.checksumSha256 (and fileSize) ← from the StoredBlob, committed with the row
```

The disk write is still not part of the transaction — nothing can put it there — but it no longer
outlives one that does not commit (§5, "Writing bytes inside a transaction",
[issue 3](issues.md#3-storage-writes-are-not-atomic-with-the-database--s1)).

## 10. Database schema

The tables as they stand after every migration — columns, keys, indexes — are in
[schema.md](schema.md), generated from the migrated database and checked on every build.

**PostgreSQL only since release C (2.1.0).** `src/main/resources/db/migration/V3.0__Baseline.sql` is
the whole schema, written in PostgreSQL's terms with its seed rows, and every database - production
since the cut-over of 2026-09-26 - starts from it; a schema change is the next `V3.x` beside it.
What it does differently from the MySQL history below is written at its top (and in
[schema.md](schema.md)): `TIMESTAMP(0)`, identities, a unique index on `upper(column)` for each name
MySQL compared without case, an index on every foreign key.

| Version | Contents |
|---|---|
| `V3.0__Baseline.sql` | the whole schema and its seed rows (release B, 2.0.0) |
| `V3.1__Timestamps_with_time_zone.sql` | 2.2.0, issue 24: all 28 timestamp columns `TIMESTAMPTZ(0)`, the values already there read as `Asia/Tehran` (the summer time before 1401 included); refuses to finish if a timestamp without a zone is left |
| `V3.6__File_downloads.sql` | 2.7.0: `file_download`, no foreign key, and its five indexes, each newest first: by time, file, person, API key, address |
| `V3.5__File_history.sql` | 2.5.0: `file_history` and its six indexes, filled from the files and revisions there are (exact: their own rows), from what `action_history` recorded about them after they were made, and from the files it records as gone (by number, nameless - their names were never recorded) |
| `V3.4__Sequences_past_every_id_ever_used.sql` | 2.5.0, issue 98: each identity sequence moved past every id its table or its audit rows ever used, only forward |
| `V3.3__Record_the_acting_api_key.sql` | 2.3.0: `created_by_api_key_id` on `file_info` and `file_details`, `api_key_id` on `action_history` - the API key an upload, a new version or a delete was made with, beside the key's creator |
| `V3.2__Trigram_search_indexes.sql` | 2.2.0, issue 21: `pg_trgm` (trusted - the database's owner may create it) and a GIN trigram index on `replace(column, ' ', '')` for the name and description keys of `file_info` and `file_details` and the name and label keys of `folder` |

The MySQL history, `V1.0` to `V2.19`, retired with MySQL in release C - kept here because it is how
the schema came to be:

| Version | Contents |
|---|---|
| `V1.0__Initial_Setup.sql` | `user`, `role`, `user_role`, `permission`, `permission_role`, `general_tag`, `file_category`, `file_sub_category`, `main_tag_file` (the four dropped by `V2.8`), `file_info`, `file_details` |
| `V1.1__Add_LoginType_To_User.sql` | `user.login_type INT NOT NULL DEFAULT 0 AFTER updated_at` |
| `V1.2__Add_Action_History_Table.sql` | `action_history` |
| `V1.3__Add_Uniqueness_And_Indexes.sql` | the composite unique constraints the services check in Java, and indexes on the filtered columns |
| `V1.4__Add_Folder_Mirror.sql` | `folder`, plus the backfill that mirrors every category, sub-category and main tag into it |
| `V1.5__Add_Folder_Grants.sql` | `role_folder`, `user_folder` |
| `V2.0__Add_Permission_To_Folder_Grants.sql` | `permission` (READ / WRITE) on both grant tables |
| `V2.1__Add_Api_Keys.sql` | `api_key`, `api_key_folder` |
| `V2.2__Add_Storage_Key_To_File_Details.sql` | `file_details.storage_key`, backfilled from `relative_path` (roadmap 7.1) |
| `V2.3__Add_Folder_To_File_Info.sql` | `file_info.folder_id`, nullable, indexed, backfilled to the folder mirroring the file's main tag; written on every upload, read by the v2 API since step 3 (roadmap 7.2 step 1) |
| `V2.4__Add_Tags.sql` | `tag_group` (one per general tag), `tag` (unique per group), `file_tag`; backfilled from the three levels beneath each general tag, names merging within a group; re-runnable (roadmap 7.2 step 2) |
| `V2.5__Normalise_Content_Type.sql` | data only: `file_details.content_type` rewritten from the extension for the nine accepted kinds, so the column holds the server's word rather than the client's (issues 12, 13) |
| `V2.6__Add_Upload_Policy.sql` | `upload_policy` (one system-wide row, `role_id` null; one per role that has its own), `upload_policy_rule` (extension → `max_size_bytes`); the system-wide row seeded with the nine default kinds at 20 MB |
| `V2.7__Add_Content_Kind.sql` | `content_kind`: the custom half of the content catalogue - extension, media type, and a byte signature at an offset or "text only"; empty until an administrator adds one |
| `V2.10__Add_App_Setting.sql` | `app_setting` (name → value, audited), seeded with `public-files.anonymous = true`, the behaviour there always was; `GENERAL_SETTINGS_PAGE` and `SAVE_GENERAL_SETTINGS` |
| `V2.11__Profiles_And_Quota.sql` | `folder.quota_bytes`; `uq_folder_owner_user` (one home per user); the `Profiles` top-level folder (kind `PROFILES`, in a `profiles` tag group), created — or adopted, if a top-level folder of that name exists and holds no files directly (refused otherwise, fail-fast); `CREATE_USER_HOME` and `SET_FOLDER_QUOTA` |
| `V2.13__Add_File_Storage_Write.sql` | `file_storage_write`: the note a byte write leaves until its transaction ends, which `StorageSweeper` settles (roadmap 2.3) |
| `V2.14__Rename_User_To_App_User.sql` | `user` renamed `app_user` - reserved in PostgreSQL; ids, foreign keys and indexes unchanged (release A) |
| `V2.15__Widen_File_Size.sql` | `file_details.file_size` a `BIGINT` (issue 6) |
| `V2.16__Checksum_External_Id_And_Search_Keys.sql` | 1.8.0: `file_details.hash_id` renamed `external_id` (and its index); `file_details.checksum_sha256`; `file_info.external_id`; the search keys - `search_name` and `search_description` on `file_info` and `file_details`, `search_name` and `search_display_name` on `folder`, `utf8mb4_bin` - all nullable here |
| `V2_17__Fill_Search_Keys_And_External_Ids` (Java) | fills them for existing rows: every key from `SearchKey`, a random UUID for every file, a revision's id kept if it is a canonical UUID (lower-cased) and replaced otherwise; paged by id, one transaction, re-runnable |
| `V2.18__Require_External_Id_And_Search_Keys.sql` | makes them `NOT NULL` (all but a file's description key and the checksum), narrows `external_id` to `VARCHAR(36)` ascii, adds `uq_file_info_external_id` |
| `V2.12__Add_File_Share_Link.sql` | `file_share_link` (token hash, revision, expiry, optional password hash and download cap, counts, lock, revocation, maker); `CREATE_SHARE_LINK`, `SHARE_LINKS_PAGE`, `REVOKE_SHARE_LINK` |
| `V2.9__Folders_Any_Depth.sql` | Folders of any depth: refuses to run where a top-level folder or a stored key is named `files`; `CATEGORY` / `SUB_CATEGORY` / `TAG` become `FOLDER`; `REST_MOVE_FOLDER` (mapped onto the roles that may rename) and the three `TAG_GROUP` page permissions |
| `V2.8__Remove_Taxonomy.sql` | Phase 7 step 4. Fails fast first: `file_info.folder_id NOT NULL`, `uq_file_info_name_per_folder`, `folder.tag_group_id` backfilled from each category's general tag and required on every `CATEGORY` row. Then the four `REST_*_FOLDER` / `REST_GET_TAG_GROUPS` permissions, mapped onto the roles that held the taxonomy ones; the 27 taxonomy permissions deleted; `file_info` / `file_details` lose `file_path`, `relative_path`, `file_sub_category_id`, `main_tag_file_id`; `folder` loses `general_tag_id`, `source_type`, `source_id`; `main_tag_file`, `file_sub_category`, `file_category`, `general_tag` dropped. Not reversible without the backup |

`V1.3` turns four rules that lived only in application code into constraints: a sub-category name is
unique per category, a main-tag name per sub-category, a file name per sub-category, and a
(version, format) pair per file. Each of those checks was a `SELECT` followed by an `INSERT`, which
two concurrent requests can both pass — and for a category or a sub-category that also means two
rows claiming one directory on disk. The in-code checks stay, because they are what turns a
violation into a readable 409 instead of a 500.

It also declares the indexes the application depends on. MySQL creates one per foreign key,
PostgreSQL does not, and Phase 3 migrates to PostgreSQL.

If an existing database already holds rows that violate one of these rules the migration fails and
Flyway stops with nothing half-applied; find them with the matching
`SELECT ... GROUP BY ... HAVING COUNT(*) > 1` and resolve them first.

All of it is MySQL-specific: `ENGINE = InnoDB`, `DEFAULT CHARSET = utf8mb4 COLLATE utf8mb4_unicode_ci`,
`AUTO_INCREMENT`, `DATETIME`, `#` line comments, `ADD COLUMN ... AFTER`.

`schema-db/schema.sql`, a hand-maintained duplicate of the schema that began with
`DROP DATABASE IF EXISTS file_management;`, was deleted in Phase 0 (issue 32); Flyway is the only
source of the schema.

`spring.jpa.hibernate.ddl-auto=validate` — Hibernate verifies the mapping against the Flyway-built
schema at startup but never modifies it.

## 11. Configuration

| Property | Default in repo | Used by |
|---|---|---|
| `spring.profiles.active` | `local` | gates the admin / permission seeding |
| `server.port` | `8122` | |
| `spring.datasource.*` | `jdbc:postgresql://localhost:5434/file_management?sslmode=disable` (the port `compose.yaml` publishes), user/pass `file_management` | |
| `spring.jpa.hibernate.ddl-auto` | `validate` | |
| `spring.flyway.baseline-on-migrate` | `true` | |
| `filemanagement.base-dir` | `./TempFiles/files/main/` | `FilesystemBlobStore` - the storage root when the backend is `filesystem` (`FILEMANAGEMENT_BASE_DIR`). `file.management.base-dir` until 2.7.0; setting the old name stops the start (`BlobStoreConfig.refuseRetiredBaseDir`) |
| `filemanagement.storage.backend` | `filesystem` | `BlobStoreConfig`: `filesystem` or `s3` (2.6.0) |
| `filemanagement.storage.s3.*` | endpoint, bucket, keys empty; region `us-east-1`; path-style `true`; prefix empty; part size 16 MB; `max-connections` 200; `timeouts.*` (2.7.1): connect 2 s, read (silence) 30 s, attempt 5 s, call 15 s, health 3 s | `S3BlobStore`, read only for the `s3` backend (`FILEMANAGEMENT_S3_*`) |
| `filemanagement.time-zone` | `Asia/Tehran` | the zone of the application's `Clock`: what the pages show times in, and what a typed date is read in (§8, "Time"). Never the server's zone; an unknown zone fails the start |
| `spring.servlet.multipart.max-file-size` / `max-request-size` | `20MB` | |
| `filemanagement.default.page-size` | `30` | rows per list page, read from `FileManagementProperties`; a `page-size` in the URL is clamped to 200 and a bad one falls back to this (`PageRequests`) |
| `filemanagement.folders.max-depth` | `6` | `FolderService`: how deep the tree may go below `Home`; a create or a move past it is a 400 |
| `filemanagement.folders.max-delete-files` | `1000` | `FolderTreeDeleteService`: the most files one recursive delete may remove; a larger tree is a 409 naming the count |
| `filemanagement.profiles.default-quota-mb` | `0` | `UserHomeService`: the quota a new personal folder is created with, in megabytes; `0` for none. Changed per user on the user's page afterwards |
| `filemanagement.share-links.max-minutes` | `1440` | `ShareLinkService`: the longest a share link may live; a longer request is clamped to it, silently |
| `filemanagement.share-links.default-minutes` | `60` | the validity when the maker does not say |
| `filemanagement.share-links.password` | `OPTIONAL` | `REQUIRED` refuses a link without a password |
| `filemanagement.share-links.max-failed-attempts` | `5` | wrong passwords before a link locks |
| `filemanagement.share-links.lock-minutes` | `15` | how long it stays locked |
| `filemanagement.downloads.enabled` | `true` | `DownloadRecorder`: whether downloads are recorded (2.7.0); off, nothing is queued and no writer starts |
| `filemanagement.downloads.retention-days` | `365` | `DownloadRetention`: records older than this go every night at 03:40; `0` keeps them |
| `filemanagement.folder-archive.max-size` / `max-files` / `per-user` | `2GB`, `5000`, `2` | `FolderArchiveService`: the most one ZIP of a folder holds, and how many one person or key receives at once (`FILEMANAGEMENT_FOLDER_ARCHIVE_*`) |
| `spring.task.scheduling.pool.size` | `4` | the threads of every `@Scheduled` job (`FILEMANAGEMENT_SCHEDULER_THREADS`, issue 171) |
| `filemanagement.reports.capacity-gb` | `0` | `ReportService`: the space given to the files; the growth report projects when it is full (2.16.0) |
| `filemanagement.reports.snapshot-enabled` | `true` | `StorageSnapshotJob`: each top-level folder counted once a day into `storage_snapshot` |
| `filemanagement.reports.cache-minutes` | `5` | `ReportCache`: how long a report is kept for the same reader and question (0 - 60) |
| `filemanagement.monitoring.*` | on; no metrics token; no backup directory | `SystemMonitor` and its checks, `MetricsAuthorizationManager`: every one in [monitoring.md](monitoring.md) |
| `filemanagement.storage.sweep-enabled` | `true` | `StorageSweeper`: whether the scheduled sweep of unfinished byte writes runs. Off leaves the notes for an operator to settle by hand |
| `filemanagement.storage.sweep-every-minutes` | `15` | how often it runs. Read by the `@Scheduled` annotation from the raw property, because an annotation is resolved before any binding happens |
| `filemanagement.storage.unfinished-after-minutes` | `60` | how old a byte write must be before it is treated as abandoned; longer than any upload could possibly take |
| `filemanagement.storage.sweep-batch-size` | `200` | notes settled per read |
| `filemanagement.storage.checksum-backfill-enabled` | `true` | `ChecksumBackfill`: whether it runs, once, after each start, for the revisions with no checksum. Off also logs how many there are |
| `filemanagement.storage.checksum-backfill-batch-size` | `50` | revisions read per batch |
| `filemanagement.auth.ldap.activedirectory.enabled` / `.domain` / `.url` | `false`, `hnp.local`, `ldap://172.29.76.9` | |

Every setting of the application's own is under `filemanagement.*`, bound and validated once in
`FileManagementProperties` (roadmap 2.1). The last one with another prefix, `file.management.base-dir`,
was retired in 2.7.0 - not silently: an installation that still sets it is refused at the start
and told the new name, because a renamed setting that is simply ignored changes behaviour without a
word.

## 12. Tests

`./mvnw verify` runs 1042 tests and needs only a working Docker daemon: `DatabaseSupport` points the
application at one PostgreSQL 18 container per JVM (`support/TestDatabases`, created as production's
database is: UTF-8, ICU's root locale), and `StorageRootSupport` gives each test a clean storage
root. Test classes sit in the package of what they test; the ones that span features
(`PortableQueriesTest`, `ListQueryCountTest`, `ListOrderTieBreakTest`, `PersianNameFoldingTest`,
`MappersTest`, `SearchIndexTest`, `MigrationTest`) sit at the root. The suite passes with the JVM
on any zone - `./mvnw verify -DargLine=-Duser.timezone=UTC` is how a container would run it - and
on Windows and Linux alike: `.gitattributes` keeps text sources, Thymeleaf templates and container
scripts on `LF` (`UiResourceTest`), tests comparing multi-line rendered HTML or workspace documents
normalise `\r\n` to `\n` so an editor's line endings cannot break an assertion
(`SchemaDocumentationTest`, `ImsPagesTest`), and `support/TestDocker` serialises Testcontainers'
initial daemon discovery across Surefire's forked JVMs so simultaneous Windows named-pipe probes
while Docker Desktop wakes from idle do not trip Testcontainers' fail-fast flag.

Four kinds, and the kind is the point — each answers something the others cannot.

| Kind | How | What only it can answer |
|---|---|---|
| **Unit** | plain JUnit, or Mockito with every collaborator mocked | that a guard clause rejects before anything is written: `FileServiceUnitTest` asserts the storage service is never touched on a rejected upload. `EntityIdentityTest` and `ValidationUtilTest` need neither Spring nor Docker |
| **Repository** | `@DataJpaTest` + real PostgreSQL | that a fetch plan actually resolved (`Hibernate.isInitialized`), that a bulk update reached the database, that a cascade removed what it should, and that the schema enforces its constraints |
| **Service** | `@ServiceIntegrationTest` — `@SpringBootTest` + `@Transactional` | that the whole path works through the real Spring beans, so the transaction annotations are live |
| **Web** | `@SpringBootTest` + MockMvc | status codes, response shapes, redirects and authorization, through the real security chain |

**Source-reading tests** are a fourth kind, needing neither Spring nor Docker: they read the
repository's own files and assert a rule the compiler cannot. `PermissionNamesTest` checks every
`hasAuthority('X')` in the Java sources and the templates against `PermissionEnum` - a drifted
name compiles and then silently locks an endpoint or a control to administrators
([issue 84](issues.md#84-the-new-user-page-asks-for-a-permission-that-does-not-exist--s3)).
`MessageBundleTest` checks that the externalised templates hold no Persian, `DependencyPinTest`
that the build targets the Java version it says.

Two things about the service tests are deliberate corrections of how they used to work.

**The beans are Spring's, not `new`.** They used to be constructed by hand —
`new SomeService(entityManager, repository, actionHistoryService)` — which produces an object
with no proxy, so every `@Transactional` on the class under test was inert. Those tests could not
have caught a missing transaction boundary, which is precisely the class of bug that turned out to
be there.

**Each test rolls back.** `@Transactional` on the test class replaces `@Commit` on every method plus
a hand-written sequence of `deleteAll()` calls in `@AfterEach` — in foreign-key order, so adding a
table meant editing six teardowns, and a test that failed part-way left rows that broke the next
class to run. Where a test is about a constraint that only fires at flush time, it flushes
explicitly.

Fixtures come from `support/TestData`, which sets every `NOT NULL` column to something valid and
generates the unique ones, so a test overrides only what it is actually about.

| Class | Covers |
|---|---|
| `shared/domain/EntityIdentityTest` | `equals` / `hashCode` / `toString`, and both sides of the `FileInfo` ↔ `FileDetails` link |
| `shared/validation/ValidationUtilTest` | the naming rules, including path traversal |
| `file/persistence/FileInfoRepositoryTest` | fetch plans, the `lastVersion` recompute, orphan removal, the `V1.3` constraints |
| `identity/persistence/UserRepositoryTest` | the login fetch, permission de-duplication, the search page |
| `file/domain/FileServiceUnitTest` | the upload guard clauses, and that a rejected request writes nothing |
| `*/domain/*ServiceTest` | each service end to end against a real database |
| `shared/web/RestContractTest` | the REST contract of §6 |
| `identity/security/AuthenticationRedirectTest` | where an anonymous, a signed-in and an unauthorized visitor land |
| `folder/web/FileTreeTest` | the tree page and its children endpoint |
| `UiResourceTest` | every asset the templates reference exists locally — no CDN, no network at runtime |
| `MessageBundleTest` | every `#{...}` key is backed, and no Persian is hardcoded in a template |
| `DependencyPinTest` | the pinned versions that clear known advisories stay pinned |
| `FileManagementApplicationTests` | the context starts |
| `SearchIndexTest` | every search's actual SQL is planned by PostgreSQL onto its trigram indexes (issue 21), and each way the file history is read onto its index |
| `SearchWildcardTest` | `%` and `_` in every search stand for themselves (issue 96) |
| `file/domain/FileHistoryServiceTest`, `FileHistoryFolderAccessTest`, `file/web/FileHistoryPageTest` | one event per change, in its transaction, outliving the file; the pages behind their permissions, under folder access, in a fixed number of statements |
| `file/web/DownloadRecordingTest`, `DownloadRecordingResilienceTest`, `DownloadRecordingDisabledTest`, `DownloadClientAddressTest`, `DownloadAuditTest`, `file/domain/DownloadRecorderTest`, `FileDownloadServiceTest` | every way out records one row with its person, key, link and address; a `HEAD`, a later range and a repeat do not; a database hanging and then down costs twenty downloads nothing; `X-Forwarded-For` through the real server; the pages, folder access, a fixed number of statements, the retention (2.7.0) |
| `storage/S3StorageWriterTest`, `S3StorageSweeperTest`, `S3ChecksumBackfillTest` | every case of the filesystem's storage tests, again on the s3 backend |
| `EndpointGuardTest`, `ForeignKeyIndexTest`, `PageQueryCountTest`, `identity/security/LoginLockoutTest`, `SecurityHeadersTest` | every handler guarded but the seven open on purpose; every foreign key indexed; the busy pages a fixed number of statements; wrong passwords locking a name on the form and the drive alike, and `/api/**` taking none; the protective headers (2.7.4, issues 105-108) |
| `storage/CopyableStoreContractTest` (both stores), `storage/copy/StorageCopyTest`, `StorageCopyCommandTest` | a copy that leaves the verified object or nothing; every scenario of the cut-over and the way back on real rows and SeaweedFS - passes, damaged and missing sources, a wrong object, rows deleted meanwhile, the prune's guards, a stop and a resume; the command's refusals (2.8.0) |
| `identity/security/LoginAttemptsTest`, `identity/web/SignInLockPageTest` | what the lock keeps per name - addresses, refusals, expiry - and the locked sign-ins page: its permissions, ADMIN unlocked by ADMIN only, each unlock recorded, one statement a page (2.7.5) |
| `identity/web/OnlineUsersPageTest`, `identity/security/SignInOriginTest`, `TrackedSessionRegistryTest`, `identity/domain/BrowserNamesTest` | who is signed in (2.16.0): each session with its origin and browser and never its id; one ended, or all of a person's, the next request sent to `/login?expired` (a script a 401); the session asking kept; an administrator's ended by an administrator only; each end recorded; a real form sign-in on a real port registered with its address and browser |
| `content/FolderContentReadingTest`, `FolderReadingConcurrencyTest`, `FolderReadingPageTest`, `FolderReadingScaleTest` (scale) | a folder's reading switched off and on (2.16.0): what was read stays found, what waits and what comes is held back, queued again when it reads - by a setting, a file's move, a folder's move; the nearest setting decides; the backfill and the worker ask the same; who may see and change it; an upload and a switch racing in two committed transactions, each way; 100,000 revisions settled |
| `folder/domain/ExplorerFolderSearchTest`, `content/ReadingOnTheFilePageTest` | the explorer's folder hits with access in the statement among 20,000 folders (issue 123); each version's reading on the file page, for `CONTENT_EXTRACTION_PAGE` only, and a retry that answers with the page (2.16.0) |
| `NavbarSectionTest` | a menu section is shown to whoever may open any link in it (2.7.5) |
| `shared/web/ActuatorTest`, `ReadinessProbeTest` | the probes themselves: readiness `503 DOWN` with the storage root gone, the store hung, the database stopped - each within seconds - and liveness `UP` throughout (2.7.3, issue 104) |
| `file/web/S3HungStoreTest`, `FilesystemUnavailableTest` | a store paused, not stopped: every call a 503 within its limit, readiness DOWN at once, pages untouched, recovery without a restart; a storage root that cannot be written is the same 503 (2.7.1) |
| `file/web/S3ScenariosTest`, `S3OutageTest`, `storage/S3ConcurrencyTest` | on the s3 backend, object by object: a duplicate stores nothing (also under a race), a rollback removes its object, versions and formats are objects of their own, each delete removes exactly its objects, a move or rename none, every download reads the bucket; the store going away; 120 downloads at once |
| `file/web/ApiKeyAttributionTest` | an upload, a new version and a delete with a real `Bearer` key record the key on the rows and the audit trail, and the file page names it (2.3.0) |
| `MigrationTest` | `V3.1` turns times already written into their instants; every migration runs as a database owner that is no superuser, as production's |

## 13. Known structural weaknesses

Catalogued in full in [issues.md](issues.md). The ones that shape the architecture:

1. Three HTTP layers over one service layer. The two JSON layers now share one contract (§6); the
   Thymeleaf layer deliberately does not, because it re-renders forms rather than returning statuses.
2. ~~`FileStorageService`'s directory half is filesystem-shaped~~ — gone (roadmap 2.2): the port
   is `BlobStore`, one key names one object, and `BlobStoreContractTest` is what a second
   implementation has to satisfy.
3. Storage and database mutations are still not one transaction — nothing can make them one — but
   a write no longer outlives a transaction that does not commit: `StorageWriter` undoes it, and
   `StorageSweeper` settles what a killed process left (§5, roadmap 2.3). A delete keeps the order
   it had: rows first, bytes last, a byte that cannot be removed logged and left rather than
   undoing the rows (§4, "What each operation touches").
4. ~~`@Table(name = "user")` — a reserved word in PostgreSQL~~ — the table is `app_user` since
   `V2.14` (1.7.0), and the application runs on PostgreSQL since 2026-09-26.
5. ~~Every `@ManyToOne` is `EAGER`; `ModelConverterUtil` walks the full graph on every list page~~ —
   every association is `LAZY` (issue 20), a list's query fetches what its mapper reads
   (`ListQueryCountTest` counts the statements), and the mappers are per feature (issue 29, 2.1.0).
6. Authorization is per-endpoint **and** per-folder since Phase 6 (§7), and a single file may be given to somebody beside that (13.25): a grant
   names a folder and covers everything beneath it. A temporary share link is the one way a single
   revision is reachable on its own, and it is deliberately short-lived.
