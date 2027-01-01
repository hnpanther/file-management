# CLAUDE.md

The working agreement for this repository lives in **[AGENTS.md](AGENTS.md)** — read it first and
follow it. This file adds only the points worth repeating for an AI assistant working here.

## Orientation

| Question | Read |
|---|---|
| How does this application work? | [docs/arch.md](docs/arch.md) |
| Who may do what - permissions, folder grants, class grants, keys? | [docs/access.md](docs/access.md) |
| What does the database look like right now? | [docs/schema.md](docs/schema.md) — generated; regenerate it with every migration |
| Is this thing I found already known? | [docs/issues.md](docs/issues.md) — **check before "fixing"** |
| What is it becoming? | [docs/target-architecture.md](docs/target-architecture.md) |
| In what order, and what is next? | [docs/roadmap.md](docs/roadmap.md) — start at "Where things stand, and what comes next" |
| How is it deployed and backed up? | [docs/deployment.md](docs/deployment.md) |
| What is watched, who is told, and what does Prometheus read? | [docs/monitoring.md](docs/monitoring.md) |
| How are the files moved to the object store, and back? | [docs/storage-copy.md](docs/storage-copy.md) |
| What does an integration (APEX) call, and how does it move to the external ids? | [docs/api-v1.md](docs/api-v1.md) |
| What does an S3 client call, and how is it signed? | [docs/api-s3.md](docs/api-s3.md) |
| How do I work in it? | [AGENTS.md](AGENTS.md) |

## Verify, don't infer

* **Read the version in `pom.xml`; never take it from the log.** It is Spring Boot 4.2.0 on Java
  25 now, but a merge once discarded an upgrade and left the commit log claiming a version the
  build never had ([issue 1](docs/issues.md#1-the-spring-boot-upgrade-was-silently-reverted-by-a-merge--s1)).
* **The tests need only a Docker daemon.** `support/DatabaseSupport` starts a PostgreSQL 18
  container, `support/TestObjectStores` a SeaweedFS one for the object-store tests (2.6.0), and
  `support/StorageRootSupport` uses `./target/test-storage/`. Run `./mvnw verify`; the tests tagged
  `scale` (a million revisions, 100,000 pages, load) run only with `-Pscale` - before a release, and when
  a query they measure changes; a new scale test is tagged so. If you did not run it, say you did not run
  it - do not describe a change as verified.
* **PostgreSQL only since release C (2.1.0).** A schema change is the next
  `db/migration/V3.x__Description.sql`, never an edit of `V3.0` or any applied migration (Flyway
  checksums comments too, and production refuses to start on a mismatch).
* **A query that leans on a collation was wrong on MySQL and passed every test there.** Its
  `utf8mb4_unicode_ci` collation made `=` and `LIKE` on text case-insensitive by itself;
  PostgreSQL does not, so a name is compared through `UPPER(...)` and is unique on `upper(column)`
  ([issue 86](docs/issues.md#86-case-insensitive-equality-and-uniqueness-come-from-the-mysql-collation-and-release-a-plans-only-for-like--s2)).
* **`docs/issues.md` is a catalogue, not a backlog of things to fix now.** Each entry has a phase in
  the roadmap. Fixing one out of order can conflict with a later step (e.g. checksum backfill must
  precede the S3 migration; a schema change wanted soon belongs before PostgreSQL release B).

## Traps specific to writing code here

* **Compare names through `UPPER(...)` on both sides** (`IgnoreCase` in a derived query); **search
  files and folders through their folded keys** (`search_name` and the like, `SearchKey.forSearch`
  for the term - 1.8.0); and pass an empty search as `''`, never `null` - a `null` in `LIKE CONCAT(...)` is a type
  PostgreSQL refuses ([issue 87](docs/issues.md#87-an-empty-search-box-is-a-null-postgresql-cannot-type--s1-for-the-migration)).
  The accounts table is `app_user`; the entity is still `User`. Details in
  [AGENTS.md](AGENTS.md#database-changes).
* **ADMIN and USER are fixed roles, defined in `FixedRole`** and reset to that definition on every
  start (`DataInitializer.reconcile`, which first copies anything extra of USER's into
  `USER_PREVIOUS`). ADMIN holds every assignable permission and may upload every catalogued file
  type up to the server's cap; a new permission or content kind reaches it by itself, at the next
  start or at once - **do not write a migration for that**. Do not change what they hold anywhere else; a different role is a copy
  (`RoleService.copyRole`). Every account holds USER, so **a file operation that forgets
  `folderAccessService.requireWriteAccess` on the file's folder lets everybody do it** (issue 90).
  `PermissionGroup` is a role-page shortcut only - nothing stores a group.
* **Log an id, not an entity - and never a DTO.** `AbstractEntity.toString` prints `Type#id` and no
  longer recurses ([issue 2](docs/issues.md#2-data-on-bidirectional-jpa-entities--s1) is fixed), but
  an entity in a message says less than its id. A form DTO's `toString` prints what the person
  typed, which is how a password reached the log
  ([issue 92](docs/issues.md#92-a-user-form-wrote-the-password-it-carried-to-the-log--s1)); a failed
  binding is logged with `globalGeneralLogging.invalid(bindingResult)`, never by concatenation, and
  a new record holding a secret overrides `toString`.
* **An administrator's account is changed by an administrator only**
  ([issue 91](docs/issues.md#91-anybody-who-could-manage-users-could-make-themselves-an-administrator--s1),
  [issue 192](docs/issues.md#192-two-account-changes-can-leave-no-enabled-administrator--s1--p1)):
  a new user operation that changes an account, or who holds ADMIN, calls
  `UserService.requireAdministratorFor` first; any path that disables an account or removes ADMIN
  calls `RoleRepository.lockAdminRole()` first, before reading the account.
* **A page size from a URL goes through `PageRequests`** (at most 200 rows, never a 500), and a
  list converts nothing per row that its query did not fetch - `ListQueryCountTest` counts the
  statements.
* **A level of folders is paged, through `FolderLevelService`** (2.11.0): a folder may hold tens of
  thousands of folders (one per person, the ERP workflow). Never read a level whole
  (`findChildrenWithTagGroup`, `findAllByOrderByPathAsc`) to list it, and never filter one by folder
  access in Java - `FolderAccess.visibleChildIdsUnder` puts it in the query. `LargeTreeTest` pins the
  statements of every listing at 20,000 children.
* **Folder access in a list query is `FolderAccessService.readScope` and `GrantedFolderPath`**,
  never the readable folders' ids in an `IN`: a grant over 65,535 folders made that a statement
  PostgreSQL refuses (issue 114).
* **Bytes are written through `StorageWriter`, never through `BlobStore.put` directly.** It is
  what makes a write disappear with a transaction that does not commit, and what records it in
  `file_storage_write` so `StorageSweeper` can settle what a killed process left (roadmap 2.3,
  [issue 3](docs/issues.md#3-storage-writes-are-not-atomic-with-the-database--s1)). Reads and
  deletes go straight to the port.
* **Bytes go through `BlobStore`** (`put`, `open`, `exists`, `delete`, `deleteDirectory`): the
  filesystem (`FilesystemBlobStore`, the default) or an S3-compatible store (`S3BlobStore`, 2.6.0),
  one per installation, chosen by `filemanagement.storage.backend` in `BlobStoreConfig`. Nothing
  else may know which. One opaque `StorageKey` names one object;
  do not add a method that takes a directory, a version and an extension, and do not rebuild a
  location from folder names — `file_details.storage_key` is the only record of where the bytes
  are, and folders are renamed without moving them. Anything the port promises is written in
  `BlobStoreContractTest`, which every implementation must pass - the S3 one against a real
  SeaweedFS (`support/TestObjectStores`).
* **A general tag is not a folder.** `Folder` kinds are `ROOT`, `FOLDER`, `PROFILES` (the one
  folder the personal folders sit under; takes nothing by hand) and `USER_HOME` (a user's own,
  renamed only with the user, moved and deleted by nobody, usually carrying `quota_bytes`); the
  tree goes to `filemanagement.folders.max-depth`, every folder below the root holds folders and
  files, and only a top-level folder carries a `TagGroup` (the old general tag) in
  `folder.tag_group_id`. Do not treat a tag group as a place. A chain of any depth cannot be
  fetch-joined: load a page's ancestors with `FolderService.ancestryOf`, off the materialised
  path, never by walking `getParent()` per row.
* **`folder.key_path` is derived, like `path`** (V3.9, 2.12.0): the names below the bucket, each with
  its `/` - the S3 key's prefix, and what the listing orders by (`COLLATE "C"`, byte order, as S3).
  Anything that creates, renames or moves a folder keeps it (`Folder.onCreate`,
  `FolderService.rewriteKeyPath`, `UserHomeService`), and a test asserts
  `findRowsWhoseKeyPathDisagrees` empty after it; a folder inserted in SQL writes it too. Compare S3
  keys in Java with `S3Keys.compare`, never `String.compareTo` (UTF-16 is not byte order).
* **A folder class is access** (2.17.0, Phase 14): a role granted a class reaches every folder of it and
  below, within its scope. Every grant check goes through `GrantedFolderPath` (a class grant is one row: its
  scope's path and `class_key`) and `ReadScopeSql` - a new access predicate adds `class_path LIKE '%' ||
  class_key || '%'` beside the path test, or a class grant reaches nothing there. `folder.class_path` is derived
  like `key_path` but written **only by SQL** after creation (`updatable = false`, `rewriteClassPaths` from the
  database's values) - a new way to move a folder or change a class rewrites it so, and a test asserts
  `findRowsWhoseClassPathDisagrees` empty. A folder's class comes from its parent's (`FolderClassRules`) in
  `FolderService.create` - a new way to make a folder goes through it, or it skips the template and the rule.
  Making a folder holds `FolderClassLock` shared and reads its parent after; rewriting class paths (a class set, a
  move, the rules applied) holds it exclusively - a new way to do either takes it, or a folder made meanwhile keeps
  a class path from before (`FolderClassLockTest`).
* **A delete removes nothing; it goes to the recycle bin** (2.18.0, roadmap 13.1, package `trash`): a file, a
  revision, a folder - every way - is moved under the bin's folder, **outside the tree** (`Bin`: id 0, path `/0/`), by
  `Trash`; `TrashRestore` brings it back, and only `TrashPurge` removes rows and bytes (the bytes after its commit).
  Nothing reaches the bin - no grant, no administrator: a new list for an unrestricted reader leaves out
  `path NOT LIKE '/0/%'` (as `ReadScopeSql.readable` does), a new by-id read goes through `requireReadAccess` /
  `requireOutsideBin` (a 404), a new grant source leaves out folders in the bin, and the root is found by
  `kind = 'ROOT'`, never by `parent_id IS NULL` (the bin has no parent either). A new way to delete calls `Trash`; a
  new way to move a folder calls `TrashEntryRepository.followOrigins`. `TrashExclusionTest` holds it.
* **One file or folder may be given to a person, a role or a unit** (13.25, package `access`, table `access_share`), for reading, until its end.
  A folder given is a row of `GrantedFolderPath`; **a file given is a check of its own**: `requireOpenAccess` where a reading is meant (page,
  versions, download, the drive's `GET`), and `requireReadAccess` is **not** widened - a share link, a lock, retention, the IMS ask it. A new list
  or search of files uses `ReadScopeSql.withFiles` / `readableFile`, or the `...ReadableOrOpened` queries, and only when
  `FolderReadScope.files()`: everybody else's statement stays as it was. In JPQL the two ways in are a `UNION` of ids, never an `OR`
  (`AccessShareScaleTest`: eight seconds). Who a share reaches is said once, `AccessShareSql.REACHING`; who
  has access, once, `AccessGrantReader`. Never an API key's; a key gives only with its own switch (`may_give_access`). `AccessShareTest`.
* **An S3 handler takes only the query parameters it understands** (`S3Controller.asksWhatIsNotServed`,
  issue 116): a sub-resource it ignored ran as the plain operation - `DELETE …?tagging` deleted the
  file. A new S3 operation names its parameters there; anything else stays a 501.
* **A multipart upload is completed by `S3ObjectService.put`** (2.14.0) - its parts read as one body
  (`S3PartsBody`), never stored by a path of their own, so the checks, the versions and the records
  are a `PUT`'s. A part is a file named in its row, written before the row under the upload's lock;
  an upload is one key's (`NoSuchUpload` to any other).
* **Searching the contents of files is never in anyone's way** (2.15.0, package `content`): a new
  revision is queued by `ContentQueue` in `FileService.store` - nowhere else, and never by reading
  anything in a request; Tika is called by `ContentWorker` alone, on its own threads, with no
  connection held, and **no content-search setting may stop the application from starting** (only
  `engine`). A search goes through `ContentSearch` with the reader's scope *in* the query, before any
  bound; its text is folded by `ContentFolding` (SearchKey's rules - `ContentFoldingTest`), and neither a
  page's text nor a snippet nor the term (`q`, masked) is ever logged. A snippet is segments written
  with `th:text`, never HTML. A reading's reason holds no document text either: Tika answers a failed
  parse with the document's XHTML, which `HttpTikaClient.said` drops (issue 120). **A new part of the advanced search** (2.16.0) is a condition in
  `PostgresContentSearch.conditions` that an index serves, a parameter masked in `GlobalGeneralLogging`
  if a person typed it, and a case in `AdvancedSearchScaleTest`; a revision's pages are read through
  `PAGES_OF_ONE` (the key, behind a fence), never joined to the pages as a set.
* **A search's words are units, each required anywhere in the revision or in its name** (roadmap 11.7, `ContentQuery`), not on one
  page; how Persian writes a word is `PersianForms`, asked and never stored. **A change to the folding** (`SearchKey`,
  `ContentFolding`) raises `ContentIndexer.VERSION` - the pages are worked through again behind it - and brings a migration for the names'
  stored keys. A way of answering a search (`ContentSearchSql.Path`) must answer as the others do: `ContentSearchPathsTest`. A suggested
  word is shown only after a search in the reader's own scope found it.
* **A change to a file holds its row first** (issue 163): `FileInfoRepository.lockForChange` (a delete: `lockAndReadFolderPath`), then reads it through
  `ReadAfterLock` - what was loaded before the lock is stale. A new way to change one does too, or it brings a deleted file back out of the bin; a new name in a
  folder holds `FileNameLock`. Lock order: `FolderClassLock`, the name, the file, the folder it goes into (a subtree: `lockSubtree`), the quota, the content queue's.
* **Nothing on an upload's way takes a second pooled connection** (issue 170): no `REQUIRES_NEW` there; the storage notes use `JournalConnections`, by plain JDBC -
  a `JdbcTemplate` keeps its connection until the transaction ends. A folder's quota is asked twice, the second time under its lock (`requireStillRoom`).
* **A secret kept in the database is sealed by `S3SecretCipher`, and its column is named in `SecretResealer`** (issue 151), or changing the key loses it.
* **What only an administrator may do is asked in the service too** (`RequestAuthority.requireAdministrator`), and a page to go back to goes through `ReturnTo`.
* **Making a file public is a permission of its own, at upload too** (issue 152): `REST_CHANGE_FILE_INFO_STATE` on the web, the key's `may_publish` in v1.
  Roles and API keys are made and changed with `ADMIN` alone (issue 154); a new handler that does either asks for nothing less.
* **What is kept is not deleted** (roadmap 13.5, package `retention`): a new way to delete, purge, move, restore or reclass a file or a
  folder asks `RetentionProtection` before it writes; it refuses administrators too. `RetainedException` is a 409 - a new surface answers it
  as its clients expect (S3 `AccessDenied`). A new way is a case in `RetentionTest`.
* **Renaming, moving or deleting a folder asks for write on its parent** (issue 111): `FolderAccessService.requireChangeAccess`, and a page
  offers them by `changeable`, never by write on the folder itself.
* **A thing to watch is a `SystemCheck`** (roadmap 13.8, `monitoring/check`): cheap, changing nothing, its title
  `monitoring.check.<key>`; the page, the alerts and the metrics follow by themselves. No monitoring setting stops the start, no metric
  names a file or a person, and the metrics token is never logged. Every store is wrapped by `TimedBlobStore` in `BlobStoreConfig`:
  test a bean against the port, never with `instanceof` the backend.
* **A report counts over the reader's folders, in one statement** (2.16.0, package `report`):
  `ReportRepository`'s `with` / `readable` (the readable folders, `seen`, asked once per folder), never
  a figure counted in Java over rows read whole; `planFor` first. A month is a Jalali month
  (`JalaliDate.monthOf` / `startOf`), and a bound cast in a statement is cast once (a scalar subquery):
  per row it cost 3 s at a million revisions. A new report is a `Report`, its `ReportView`, its
  messages and a case in `ReportScaleTest`; a CSV cell a person wrote goes through `ReportController.quoted`.
* **Metadata is checked by `MetadataRules` and written through `FileMetadataService` /
  `FolderMetadataService`** (or an upload's own path) - never set on `FileDetails.metadata` or
  `Folder.metadata` elsewhere: those are what check access, record the change with both documents and
  read the stored text back for its tag. A document may be personal: **never log one, and never let a
  DTO that carries one print it** (`@ToString.Exclude`). `{}` is no document - the column is `NULL`.
* **A folder class's form is asked by `MetadataForms`** (V3.44, package `form`): a new way to write a document of metadata calls `accept` / `acceptChange`; S3, v2 and the drive are never
  refused by one. A rule is written twice, `FormCheck` and `FormDefectSql`, and `FormDefectSqlTest` holds them equal. `file_metadata_value` / `folder_metadata_value` are written by triggers alone.
  A range on a folder above a file goes through `MetadataRange.below` (as an `IN`: a minute at 100,000 files).
* **A one-time code** (V3.43, package `identity.otp`): a new way to sign in with a password asks `OtpSignIn` or refuses the account. The code, the text sent and the header's value are never logged or shown.
* **New files are stored by their own id, under a key that names nothing a person wrote**
  (`files/{shard}/{file id}/rev/v{n}/{revision external id}.{ext}`, 2.10.0, `StorageLayout` — the
  one place a key is written and the one place a file's directory is read back off a key, by its
  shape: **never count a key's parents** - a shorter key once put the third parent at the shard).
  1.5.0 - 2.9.0 put the title where `rev` is, 1.4.0 stored files flat under `files/{file id}/`,
  and older ones sit under the names of the folders above them as they stood. None is ever rebuilt
  from the tree, and `files` is a reserved top-level name. Do not move bytes on a rename or a
  move — what each operation may touch (tree, keys, bytes, tags) is tabulated in
  [docs/arch.md](docs/arch.md#what-each-operation-touches); keep it true.
* **An IMS list is a statement: `ImsListQuery`** (roadmap 8.24): never a list read whole and cut in Java. The reader's
  scope stands in two places, `ImsScopeService.ReadScope.allows` and `ImsListQuery.readableBy` - change both, and
  `ImsListEquivalenceTest` holds them equal. `search_key` is written by the entities with the code and the title
  (`ImsSearchKey`), so a row inserted in SQL writes it too.
* **Times are `Instant`s; a zone appears only where a person reads or types one**, and it is
  `filemanagement.time-zone` - the `Clock` bean's zone - never the server's (2.2.0,
  [issue 24](docs/issues.md#24-timestamps-are-hand-set-localdatetime--s2)). No
  `LocalDateTime.now()`, `LocalDate.now()` or `ZoneId.systemDefault()`; `Instant.now(clock)`, and
  `JalaliDate` / `appDateTime` to show one.
* **What an API key may upload is its own policy, or the system-wide one** (2.16.0, roadmap 12.7) -
  never its creator's roles' or ADMIN's: `UploadPolicyService.effectiveLimitsFor` asks `ActingApiKey`
  first. A policy belongs to one role, one key, or neither (`ck_upload_policy_one_owner`); the
  system-wide one is the row of neither (`findGlobal`) - a new kind of owner keeps that query true.
* **Each way in has its own size limit** (roadmap 13.22): `UploadChannel.current()` is read from the request's path, and a
  receiver of bytes bounds them by `UploadPolicyService.largestBodyBytes()` as they arrive. A new way to upload is a channel
  (or falls to `WEB`); a file the application writes itself is `GeneratedContent`, never held to a channel.
* **A receiver of bytes reserves its room first** (roadmap 13.21): `UploadSpace.reserve` before a byte goes to the temporary
  directory, closed when it is gone - `SpooledRequestBody` does it, `UploadSpaceFilter` for every form. No upload is ever a
  `byte[]`: the IMS passes `ImsContent` in and a `Resource` out, and only what POI works on is read whole, by
  `readControlledRevision` with its limit, and the import of people from Excel (`UserExcelService.MAX_BYTES`). `LargeFileScaleTest` (`-Pscale`) sends 2 to 5 GiB by every way in.
* **The browser runs only our own scripts** (CSP, roadmap 13.24): no `onclick` / `onchange` / `onsubmit`, a `<script>` in a
  template carries `th:nonce="${cspNonce}"`, and Alpine is its CSP build - no arrow function, template string or global in an
  expression, and a component is registered with `Alpine.data`. `CspTemplatesTest`; the rules are in
  [docs/ui.md](docs/ui.md#what-the-content-security-policy-asks-of-a-page).
* **A request with an API key runs as the key's creator; the key is recorded beside them** (2.3.0,
  [issue 97](docs/issues.md#97-what-an-api-key-did-was-recorded-as-its-creators-doing-with-nothing-to-say-a-key-did-it--s2)):
  `ActingApiKey.currentId()`. The audit trail takes it by itself; a new way to create a file or a
  revision sets `createdByApiKey` as `FileService` does.
* **Every authentication decision is a `sign_in_event`** (2.17.1): through `SignInAudit` - the form's success
  handler, `LockoutAuthenticationManager` for every refusal (the form and the drive's HTTP Basic - `/api/**` takes an API
  key and no password, but from the accounts `ApiPasswordAccounts` names), the sign-out handler,
  `ActiveUserSessions` for an ended session, a destroyed session that timed out. A new way to sign in or to end a
  session records too. Written by `SignInRecorder` off the request, never in its transaction; never a password,
  never a session's id (`handleOf`).
* **A session's id is never shown or logged** (2.16.0, `/settings/online-users`): it is the cookie that signs
  its holder in. A page names a session by `ActiveUserSessions.handleOf` (a digest), and ends it through
  `ActiveUserSessions`; an administrator's is ended by an administrator only.
* **Whether a folder's files are read for the search is `ContentReadingSql.reads`** (2.16.0, `V3.16`): the
  nearest `folder.content_reading` above, itself included, or yes - never worked out anywhere else. The
  columns are not mapped on `Folder` (a save would write back a stale value); a revision queued in a folder
  switched off is `EXCLUDED`, and anything that changes where a file sits or what a folder inherits calls
  `ContentQueue.settle` after writing, which takes the settings' advisory lock exclusively - queueing takes it
  shared. A new way to move a file or a folder settles too, or its revisions stay held back.
* **Every change to a file records a `file_history` event** (2.5.0): `fileHistoryService.record`
  in the transaction of the change, as `FileService` does - and a search term goes through
  `SearchTerms.escapeLike` with `ESCAPE '\'` on its `LIKE` (issue 96).
* **A webhook learns of a change only through `FileHistoryService.record`** (2.19.0, roadmap 13.18, package
  `webhook`): `WebhookOutbox.queue` runs at its end, in the change's transaction - a new change to a file that records
  its event is sent by itself, one that skips the history is never sent. A new history event that is a webhook event
  is named in `WebhookEvent`; a new way to move a file records with `recordMove` (the folder it left). The
  subscriptions are read by a statement (`WebhookRuleCache`), never through the entities; nothing is sent in a
  request but the page's test event; a body never carries a metadata value, content or a secret, and neither a body,
  a signing secret nor a receiver's credential is ever logged or put in the action history.
* **Every way bytes leave records the download** (2.7.0): `downloadAudit.served(download, channel)`
  in the handler once it has decided to send them; `DownloadRecorder` writes it off the request, so
  never write `file_download` in a request's transaction.
* **A search must hit its trigram index** (2.2.0,
  [issue 21](docs/issues.md#21-search-is-like-term-across-the-whole-graph--s2)): keep
  `REPLACE(x.searchName, ' ', '')` exactly as written, match through another table with a `UNION`
  of ids rather than `OR EXISTS`, and give a new search a case in `SearchIndexTest`.
* **Adding a field to a mapper (`FileMapper`, `UserMapper`, ...) that follows an association costs a query per row** -
  every association is `LAZY` and `open-in-view` is off. Fetch it in the repository query.
* **Flyway owns the schema; `docs/schema.md` describes it.** The old `schema-db/schema.sql`
  (which began with `DROP DATABASE IF EXISTS file_management;`) was deleted in Phase 0. Never
  recreate it, and never suggest a `DROP DATABASE` against anything but a throw-away local
  database — the one place the reset is written down, with that warning, is
  [docs/schema.md](docs/schema.md#a-throw-away-developer-database).
* **`CopyableStore` is the storage copy's, never the application's** (2.8.0, roadmap 4.4): the
  service reads and writes through `BlobStore` only. The copy (`storage.copy`) runs outside the
  application on `--spring.profiles.active=storage-copy`, reads the database and never writes it,
  and makes an object visible only once its bytes hash to the row's checksum; its guarantees are
  `CopyableStoreContractTest`, which both stores pass. A change to it changes
  [docs/storage-copy.md](docs/storage-copy.md) with it - the operators' only manual.
* **Every storage path is resolved by `FilesystemBlobStore.within`** against the absolute,
  normalised `base-dir`, and refused if it lands outside it or on the root itself. Do not build a
  `Path` from `baseDir` anywhere else. The root is resolved, never concatenated, so it means the
  same directory with or without a trailing separator.

## When adding an endpoint

Four things, all required (details in [AGENTS.md](AGENTS.md#conventions-in-this-codebase)):

1. a constant in `PermissionEnum` with the endpoint named in a comment above it, placed in exactly
   one `PermissionGroup` (the role page's groups - `PermissionGroupTest` fails otherwise);
2. `@PreAuthorize("hasAuthority('X') || hasAuthority('ADMIN')")` on the handler;
3. an `actionHistoryService.saveActionHistory(...)` call for any mutation;
4. a `globalGeneralLogging.detail(...)` line with what the request line cannot say (an id, a
   name) - `LoggingInterceptor` already logs who called what.

## Running the application

If you start it to check something, **stop it before you finish**. `spring-boot:run` holds port
8122 until the process dies, and the next attempt to start it fails with a port conflict whose
error message says nothing about the real cause. The commands are in
[AGENTS.md](AGENTS.md#commands); the rule is part of the
[definition of done](AGENTS.md#definition-of-done).

Note also that the application talks to a **real** PostgreSQL - `localhost:5434` by default, the
port `compose.yaml` publishes (the tests do not — they start their own through Testcontainers). Anything you do while it is running is done to real
data.

## Scope discipline

This repository has a lot of visible debt and an explicit plan for it. When asked to make a change:

* do the change that was asked;
* if you notice something else from `docs/issues.md` in the file you are touching, mention it —
  do not silently fold it into the diff;
* if you find something genuinely new, add it to `docs/issues.md` with a file reference and a
  severity, rather than fixing it unasked.

## Language

Code, comments, commit messages and documentation are in English. User-facing UI strings are in
Persian and live in `messages.properties` - `UiMessages` in a controller, `#{...}` in a template;
no Persian sentence goes into Java ([issue 26](docs/issues.md#26-persian-ui-strings-hardcoded-in-java--s3)
is resolved). A refusal the person should read is an `InvalidDataException` with a message code.
