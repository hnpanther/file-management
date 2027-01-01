# Known Issues

Catalogue of defects, risks and debts found while reading the codebase at `redesign-arch` / `08db773`.
Each entry names the file so it can be verified independently.

Severity legend: **S1** breaks correctness or security · **S2** will break under production load or
during the planned migrations · **S3** maintainability / hygiene.

Sequencing of the fixes is in [roadmap.md](roadmap.md).

## What is open, in order (2026-12-31)

Each was looked up in the code on that day, at `10412f6`, and each entry holds its plan. The order is by what can go wrong and
cannot be undone, then by how likely it is, then by its size; it is a proposal until the owner takes it. Nothing here is built.
An entry that is not in this table is settled, or recorded only for its history.

**One order inside the first group**: 193 and 204 are one change; 190 after them, since both change `TrashPurge`; 191 uses the lock of 193.

| Issue | Severity | What can happen | Work |
|---|---|---|---|
| **Before the release - the operators'** | | | |
| [189](#189-a-successful-live-backup-can-still-miss-a-referenced-object--s1--p0) | S1 | A backup taken while the service runs can miss a file; no restore has been proven | code half done (`remove-after-hours`, `RESTORE-VERIFIED`); operational drill remains |
| [11](#11-credentials-and-infrastructure-details-are-committed--s1) | S1 | The old database password is in the git history | change it where it was used |
| **Before the release - the code** | | | |
| *(all resolved 2027-01-01: 193, 204, 192, 190 + code half of 189, 191, 194)* | — | — | — |
| **After the release** | | | |
| [200](#200-folder-webhook-delivery-can-queue-unbounded-work-and-strand-pending-rows--s2--p2) | S2 | Folder webhooks: an unbounded queue, and rows left waiting until a restart | medium, a migration |
| [202](#202-storage-integrity-checks-can-leave-older-revisions-unchecked-indefinitely--s2--p2) | S2 | The integrity check may never come back to old revisions | medium, a migration |
| [203](#203-download-counts-can-omit-events-even-after-a-retry--s2--p2) | S2 | Downloads lost under load are not told of | medium, a migration |
| [198](#198-slow-storage-and-word-generation-occupy-database-connections--s2--p2), [110](#110-an-upload-holds-a-database-connection-while-its-bytes-go-to-the-store--s3) | S2, S3 | An upload and a Word copy hold a database connection while they work | large, a release of its own |
| [201](#201-ims-excel-exports-still-materialise-the-full-input-and-output--s2--p2) | S2 | The IMS exports are built whole in memory | medium |
| **When there is time** | | | |
| [199](#199-a-long-run-of-protected-entries-makes-nightly-purge-repeatedly-scan-its-prefix--s3--p2) | S3 | The nightly purge reads what is kept again and again | small, after 190 and 193 |
| [150](#150-a-request-without-a-parameter-it-needs-answers-500--s3) | S3 | A missing parameter answers 500 | small |
| [109](#109-a-v2-listing-reads-the-buckets-whole-subtree-on-every-request--s2) | S2 | The v2 listing reads the whole bucket | goes with v2 |
| [133](#133-replacing-a-draft-whose-old-file-is-used-elsewhere-is-refused-as-a-duplicate-name--s3) | S3 | Replacing an IMS draft whose file is used elsewhere is refused | small |
| [136](#136-the-access-report-offers-the-first-500-folders--s3) | S3 | The access report offers 500 folders only | small |
| [135](#135-persian-sentences-in-java-again--s3) | S3 | About 230 lines of Persian text in Java | medium, a class at a time |
| [45](#45-the-prod-profile-writes-into-the-working-tree--s3), [22](#22-state--enabled-are-untyped-magic-numbers--s2) | S3, S2 | The storage directory's default on `prod`; `state` and `enabled` without a constraint | small |
| **Structure, no hurry** | | | |
| [38](#38-no-ci--s1), [43](#43-no-static-analysis-formatting-or-dependency-policy--s3) | S1, S3 | No CI, and no checks of the build - CI deferred by the owner | small |
| [18](#18-three-http-layers-over-one-service-layer--s2), [19](#19-permissionenum-is-a-hardcoded-list-of-endpoint-names--s2) | S2 | Two permissions for one operation, and one for each endpoint | large, a release of its own |
| [175](#175-structural-drift-god-classes-cross-feature-dependency-cycles-ims-boundary-drift-and-layering-violations--s3) | S3 | Very large classes, and features that depend on each other | large, in parts |

---

## Correctness

### 1. The Spring Boot upgrade was silently reverted by a merge — **S1**

`pom.xml` declares `spring-boot-starter-parent` **3.2.1**, but the history says otherwise:

```
08db773 (merge)  change version in pom
├── 74fd372      Update some property and docs      → pom has 3.2.1
└── b831286      update to spring boot 3.5.5        → pom has 3.5.5
```

`git show b831286:pom.xml` → `3.5.5`. `git show HEAD:pom.xml` → `3.2.1`. The merge resolved
`pom.xml` in favour of the `74fd372` side and threw away both `f813070` (3.5.4) and `b831286` (3.5.5).
The project version was also reverted from `1.0` back to `1.0.0`.

Consequence: the deployed artefact is on Spring Boot 3.2.x, which is out of OSS support, while the
commit log claims 3.5.5. Anyone reading the log will trust the wrong number.

*Fixed by the Spring Boot 4.1.1 upgrade in [roadmap.md](roadmap.md#phase-1--platform-upgrade--done); the
lesson is that this merge needs to be called out in the commit message so nobody re-applies 3.5.5.*

### 2. `@Data` on bidirectional JPA entities — **S1**

`FileInfo.fileDetailsList` ↔ `FileDetails.fileInfo` is a bidirectional association, and both classes
are annotated `@Data` (`entity/FileInfo.java`, `entity/FileDetails.java`). Lombok generates
`equals`/`hashCode`/`toString` over **all** fields, including the association on both sides.

* `toString()` on either entity recurses infinitely → `StackOverflowError`. Any log line, any
  exception message, any debugger inspection that touches one of these triggers it.
* `equals`/`hashCode` force the lazy `fileDetailsList` to initialise, defeating `FetchType.LAZY`.
* `hashCode` includes the generated `id`, which is `null` before persist and non-null after, so an
  entity put in a `HashSet` before flush is lost afterwards.

The same pattern exists on `FileCategory` ↔ `FileSubCategory` ↔ `MainTagFile`, `GeneralTag` ↔
`FileCategory`, `Role` ↔ `User` ↔ `Permission`.

Fix: replace `@Data` with `@Getter @Setter`, and hand-write `equals`/`hashCode` on the business key
(or on `id` with the `instanceof` + `Hibernate.getClass` guard), never on the associations.

**Fixed in the architecture pass.** All three methods moved to a `@MappedSuperclass`
`AbstractEntity` and are `final`: `equals` compares ids through `Hibernate.getClass` so a proxy
equals its entity, `hashCode` is constant per type so it survives the id being assigned at insert,
and `toString` prints `Type#id` and can never walk an association. `EntityIdentityTest` covers each
of the three original failure modes.

### 3. Storage writes are not atomic with the database — **S1**

`FileService.createNewFile` is `@Transactional`. It persists `FileInfo` + `FileDetails` + two
`action_history` rows, and only then calls `fileStorageService.save(...)`. The disk write is not
enlisted in the transaction:

* If the commit fails after the write, the bytes stay on disk with no row pointing at them.
* If the process dies between the write and the commit, likewise.

The delete path has the mirror problem. `deleteCompleteFileById` deletes the row, then calls
`fileStorageService.delete(address, "", 1, "", false)`, which walks the directory deleting entries
one at a time. If that walk throws halfway, the transaction rolls back and the row returns — but the
files it references are already partially gone.

There is no reconciliation job and no orphan sweeper, so both failure modes are permanent.

Fix: write to storage **before** the commit under a staged/temporary key, and register a
`TransactionSynchronization` that promotes on commit and deletes on rollback; for deletes, mark the
row deleted first and let an asynchronous sweeper remove the bytes.

> **Fixed for the write path** (roadmap 2.3, `V2.13`, 1.6.1), and not by a staged key.
>
> `StorageWriter` is the only way into `BlobStore.put`. It commits a note in
> `file_storage_write` - in a transaction of its own, so the note survives the one whose outcome
> is in doubt - then writes the bytes at their final key, then registers a
> `TransactionSynchronization`: a rollback deletes the bytes, a commit does not, and either way
> the note is cleared. So the first two bullets are gone: a commit that fails after the write
> takes the bytes with it. A refused write - a key already taken - registers nothing, because
> deleting a key one did not write is the one way this mechanism could destroy a stored file
> (`StorageWriterTest`).
>
> The reconciliation job the last paragraph asks for is `StorageSweeper`, the application's only
> scheduled one. What is left in `file_storage_write` is exactly the writes nobody was alive to
> settle, and each note older than `filemanagement.storage.unfinished-after-minutes` is settled
> against `file_details.storage_key`: a key a revision claims keeps its bytes, a key nothing
> claims loses them. It reads notes, not the storage root, so a million stored files cost it
> nothing (`StorageSweeperTest`).
>
> **The delete path stays as it is, deliberately**: every row change is flushed before a byte is
> touched, the bytes go last, and one that cannot be removed is logged and counted into the audit
> row rather than thrown - because undoing the rows after earlier files had already lost their
> bytes makes every retry erase more. Removing the bytes after the commit, as suggested above,
> cannot report what it failed to remove to the operation that asked for it, and cannot be
> observed by a test that rolls back. What remains is a commit that fails after the bytes are
> gone; `docs/arch.md` §5 records the trade, and the flush is what narrows it to the commit
> itself.

### 4. `FileStorageFileSystemService.load` has a broken guard — **S1** (latent)

```java
if(!checkCorrectDirectoryName(address) && !checkCorrectFileName(fileName)) {
    throw new BusinessException(...);
}
```

`address` is always `"{Category}/{SubCategory}"`, so it always contains `/`, so
`checkCorrectDirectoryName(address)` is always `false`, so `!checkCorrectDirectoryName(address)` is
always `true`. The condition collapses to `!checkCorrectFileName(fileName)` and the directory check
never runs. The operator should be `||`, and the directory check should be applied per path segment.

Not currently exploitable — `address` is derived from DB rows written through validated services —
but it is a dead guard on the file-read path, and the new storage layer must not inherit it.

> **Fixed.** The two checks became separate statements, each a refusal on its own, and the
> directory rule was applied per segment of the address (`requireCorrectAddress`) on `save`,
> `load`, both deletes and `createDirectory` - the sub-directory form of which had skipped the
> spelling check entirely. Behind both spelling rules stands the containment check of
> [issue 16](#16-no-path-containment-check-at-the-storage-boundary--s2), which is what the guard
> was for.
>
> **And then removed** (roadmap 2.2, 1.6.0): the method the guard was in is gone with the rest of
> the path-shaped half. What a key may be is now `StorageKey`'s own rule, what it may name is
> `FilesystemBlobStore.within`, and both are in `BlobStoreContractTest` - so the next
> implementation cannot inherit the guard either.

### 5. `FileDAO.isDuplicateNewFile` contains SQL that cannot execute — **S2**

> **Resolved in Phase 0.** `FileDAO` deleted.

```sql
SELECT fi.* FROM file_info fi JOIN file_sub_category WHERE fi.file_name = (:fileName) AND fsc.id = (:fileSubCategoryId)
```

A `JOIN` with no `ON`, a second table with no alias, and a predicate on `fsc.id` where `fsc` is never
bound. This would fail at runtime. `FileDAO` is dead code — nothing calls it (only `MainTagFileDAO`
is wired in, from `MainTagFileService.isDeletable`) — but it is committed and reads as if it works.

Fix: delete `FileDAO`. `FileService.isDuplicate` already does this correctly via
`FileInfoRepository.checkExistsFile`.

### 6. `file_size` is a 32-bit `INT` — **S2**

`file_details.file_size INT NOT NULL` in `V1.0__Initial_Setup.sql`, `Integer fileSize` on the entity,
and `FileService` writes `(int) fileInfoDTO.getMultipartFile().getSize()`. Files above 2 GiB overflow
into a negative number silently. The 20 MB multipart cap hides this today, but the cap is a config
value and the S3 work will raise it.

Fix: `BIGINT` / `long`, and migrate the column.

> **Fixed** in 1.7.0 (PostgreSQL release A, `V2.15`): `file_size` is `BIGINT NOT NULL`, the field a
> primitive `long`, and `FileService` stores `getSize()` without the cast. Every existing value
> fits unchanged; `PortableSchemaMigrationTest` migrates a row holding `Integer.MAX_VALUE` through
> `V2.15` and stores 3 GiB after it, and `PortableQueriesTest` reads and sums a 3 GiB size back
> through the entity.

### 7. `hash_id` is not a hash — **S2**

`FileDetails.hashId` is `UUID.randomUUID().toString()` (three call sites in `FileService`). The
column is named `hash_id`, carries a `UNIQUE` constraint, and the commented-out line above each
assignment shows it used to hold the file name. Nothing in the system ever computes a checksum of the
stored bytes.

Consequences: no integrity verification, no de-duplication, no `ETag` for conditional GETs, and no
way to detect silent corruption after the S3 migration.

Fix: keep the UUID as a surrogate `external_id`, and add a real `checksum_sha256` column populated
during the upload stream.

> **Fixed in 1.8.0** (`V2.16` - `V2.18`). `hash_id` is `external_id`, a lower-case random UUID
> with its unique index; the rows where the first code had stored the file name got a new UUID
> (`V2_17`, a Java migration - MySQL's `UUID()` is version 1, a timestamp and a MAC address), and
> `file_info` has an `external_id` of its own. `file_details.checksum_sha256` holds the SHA-256 of
> the stored bytes: written on every upload from what `StorageWriter` computed while writing
> (`StoredBlob`), and for older revisions by `ChecksumBackfill`, which reads each one back once in
> the background after the start, only fills what is empty, and logs every revision whose bytes
> are missing. The v1 API took either id in every path (`IdReference`; a malformed one is the same
> 400 `InvalidParameter` as before) and its upload answers both ids and the checksum. **Since 2.4.0
> it takes the external id only** (`ExternalId`): the PL/SQL clients moved over, and a number in a
> path is a 400 that says to send the external id - which also closes, for the API, the reuse of
> deleted rows' numbers (issue 98). Still open
> from the consequences above: de-duplication, and the v2 `ETag`, which stays
> `"v{version}-{size}"` rather than becoming the checksum - a changed `ETag` format is a change
> clients can see, to make on purpose.

### 8. The Active Directory provider returns `null` instead of throwing — **S1**

`ActiveDirectoryCustomAuthenticationProvider.authenticate` returns `null` when the user authenticated
against AD but has the wrong `loginType`, or is disabled. In Spring Security, `null` means
*"this provider has no opinion"*, so `ProviderManager` falls through to the next provider —
`DaoAuthenticationProvider` — which then re-attempts the same credentials against the local
password hash. A disabled AD user is not rejected; they are quietly re-tested against a different
backend, and the login failure reason is lost.

It also constructs a fresh `ActiveDirectoryLdapAuthenticationProvider` (and therefore a fresh LDAP
context factory) on **every** login attempt.

Fix: throw `DisabledException` / `BadCredentialsException`, and make the delegate a singleton bean.

> **Fixed.** The delegate is built once in `prepare()`. Every refusal is an exception chosen for
> what `ProviderManager` does next: `DisabledException` for a disabled account stops the chain
> (the account is no longer re-tested against its local hash); `BadCredentialsException` for a
> wrong password, an unknown account or a local-only account lets the local provider have its
> turn, which for a local-only account is the right backend. `null` remains only for "not
> configured". One more case was found while doing it: Spring's provider reports an unreachable
> directory as `InternalAuthenticationServiceException`, which the manager rethrows without
> asking anyone else - so a directory outage locked out every local account, the administrator's
> included. It is rethrown as a plain `AuthenticationServiceException` and logged at `ERROR`,
> and local accounts sign in through the outage. `ActiveDirectoryProviderOutcomeTest`.

### 9. `UserService`'s logger is bound to the wrong class — **S3**

```java
private final Logger logger = LoggerFactory.getLogger(RoleService.class);   // in UserService
```

Every `UserService` log line is attributed to `RoleService`, which makes log-level configuration and
grep-based debugging misleading.

**Fixed** in the cleanup pass. `GeneralTagController` had the same defect — its logger named
`FileSubCategoryController` — and was fixed with it.

### 10. Duplicated statements that hint at copy-paste bugs — **S3**

* `FileService.createNewFile`: `fileInfo.setDescription(fileInfoDTO.getDescription())` twice in a row.
* `FileManagementApplication.initialize`: `roleRepository.save(role)` twice for both `ADMIN` and `USER`.
* `SecurityConfig`: `auth.requestMatchers("/files/public-download/**").permitAll()` twice.
* `FileService.changeFileDetailsState`: the not-found message interpolates the **repository bean**
  (`fileDetailsRepository`) instead of `fileDetailsId`.
* `PermissionRepository` imports `javax.swing.text.html.Option` — an IDE auto-import accident.

**Fixed** in the cleanup pass, all five.

---

## Security

### 11. Credentials and infrastructure details are committed — **S1**

> **Partly addressed in Phase 0.** `application.properties` now reads every credential from the environment (`FILEMANAGEMENT_DB_PASSWORD` has no default, so startup fails loudly), the LDAP host is no longer in the file, and `application-local.properties` is gitignored with an `.example` alongside it. **The credentials already in the git history still have to be rotated**, and the `Admin`/`admin` bootstrap account is untouched.

| File | What is exposed |
|---|---|
| `src/main/resources/application.properties` | DB URL, username and password (`file_management` / `file_management`) |
| `src/test/resources/application.properties` | test DB credentials |
| `src/main/resources/application.properties` | AD domain `hnp.local` and LDAP host `ldap://172.29.76.9` |
| `schema-db/schema.sql` | `CREATE USER 'file_management'@'localhost' IDENTIFIED BY 'file_management'` |

Additionally, `FileManagementApplication.initialize` creates `Admin` / `admin` on every `prod`
startup and never forces a rotation, so the default administrator password is both public and
permanent.

Fix: environment variables / a secrets manager, `application-local.properties` gitignored, a
first-login password change, and rotation of anything already committed.

> **Open, the operators' part** (checked 2026-12-31). The random first password of `Admin` and its forced change are done
> (issue 63, 13.14). In the history of `application.properties` the one real secret is `spring.datasource.password`, in twenty old
> versions; the `CREATE USER` of the old `schema.sql` holds the same one. The Active Directory needs no secret of ours.
>
> **What to do**, on every installation that ever used that password:
>
> 1. A new one: `\password file_management` in `psql`, then `FILEMANAGEMENT_DB_PASSWORD`, then a restart.
> 2. The same for any other database, or test host, that was set up with it.
> 3. Look that `Admin` does not still have its first password: sign in with it, and expect a refusal.
> 4. Write the day here. The history is not rewritten: once the password opens nothing, there is nothing to hide, and every clone
>    would break.

### 12. File-type validation trusts the client — **S1**

> **Fixed.** `ContentTypes` decides what a file is from its extension (an allow-list of the nine
> kinds the form offers) and its first bytes (`%PDF-`, the PNG signature, a ZIP header for Office
> documents, `ftyp`, `ID3`, no NUL byte for text); the client's declared type is never read. It is
> enforced in `FileService.newFileDetails`, which every storing route passes through - the form,
> `/api/v1/files`, and `/api/v2` whose raw body bypassed the DTO validator entirely - and the
> `@ValidFile` validator delegated to it so the form and v1 answered early (removed in 1.7.0: its
> refusal pre-empted the policy's clearer answer - issue 89; the service is the one check). What is
> stored in `file_details.content_type` is the server's word; `V2.5` rewrites the existing rows to
> match. No Tika: the allow-list is nine fixed kinds, and a hand-written check has no dependency
> to keep current. `ContentTypesTest` and `UploadContentTypeTest`.

`FileValidator.isValid` allow-lists `MultipartFile.getContentType()`. That value is the
`Content-Type` header the *client* put in the multipart part — entirely attacker-controlled. A
`.exe`, a `.html` or an `.svg` renamed and labelled `image/png` passes.

The same unverified string is then persisted to `file_details.content_type` and replayed on download
via `MediaType.parseMediaType(contentType)`, so the server tells the browser to trust it too.

Fix: sniff the magic bytes (Apache Tika), verify the sniffed type against the extension **and** the
declared type, and store the sniffed value. Add an AV scan hook for untrusted uploads.

> Since `V2.6` the allow-list is a setting within that catalogue - the upload policy, system-wide
> and per role (`docs/arch.md`, "The upload policy") - and a few more verifiable kinds were
> catalogued (`gif csv doc xls ppt zip rar 7z`), allowed only when an administrator ticks them.
> Since `V2.7` the catalogue itself can grow at run time: a custom kind with its own byte
> signature, defined from a sample on `/settings/content-kinds` ("The content catalogue"). The
> rule that made this issue an issue is unchanged - nothing is stored that its bytes do not vouch
> for - and a browser-executable extension can never be a kind, built-in or custom.

### 13. `inline` disposition on the public download endpoint — **S1**

> **Fixed.** Every download - private, public and v2 - is served with the type the extension maps
> to, never with the row's `content_type`; a row whose extension the server does not know is
> `application/octet-stream` as an attachment. `inline` is honoured only for a render-safe
> allow-list (PDF, PNG, JPEG, MP4, MP3, plain text): a spreadsheet, or anything else, asked for
> inline is still an attachment. `X-Content-Type-Options: nosniff` is on every download and
> `Content-Security-Policy: default-src 'none'` on the inline ones - not `sandbox`, which makes
> Chrome download a PDF instead of rendering it. With issue 12 closed nothing that carries script
> can be stored; this closes the other end in case something already had been. No separate
> download origin yet; that stays a Phase 2 option. `UploadContentTypeTest`.

`GET /files/public-download/{id}?inline=1` is `permitAll` and sets
`Content-Disposition: inline` with the stored `content_type`. Combined with issue 12, any stored
HTML or SVG executes as script **on the application's own origin**, against the session of whoever
opens the link — stored XSS with full access to the authenticated UI.

There is no `Content-Security-Policy`, no `X-Content-Type-Options: nosniff`, and no separate download
origin.

Fix: serve downloads from a distinct origin or via pre-signed URLs; force `attachment` for anything
not on a small render-safe allow-list (PDF, PNG, JPEG, MP4, MP3); add `nosniff` and a restrictive CSP.

### 14. No resource-level authorization — **S1**

> **Closed for reads by the folder access of roadmap Phase 6**, once
> `filemanagement.folder-access.enabled` is on: the file list filters in the query, and the file
> page and both download endpoints check the folder the file is filed under before returning
> anything. Writing is not covered yet — see [issue 76](#76-a-folder-access-grant-does-not-gate-uploading-into-that-folder--s2).

`FileService.downloadFile(int fileDetailsId)` does `fileDetailsRepository.findById(...)` with **no**
visibility or ownership check. Any principal holding `DOWNLOAD_FILE` (or `API_DOWNLOAD_FILE`) can
enumerate `fileDetailsId` and pull every file in the system, including those with `state = -1`
(private). The permission model is purely per-endpoint; there is no notion of "which files may
*this* user see".

`downloadPublicFile` does check (`findPublicFile` requires `state = 0` on both rows), so the gap is
specific to the authenticated download paths.

Fix: introduce per-category / per-file ACLs, or at minimum scope private files to their creator plus
an explicit grant, and enforce it in the service, not the controller.

### 15. Exception handlers leak internals and mangle status codes — **S2**

`GlobalApiExceptionHandler`:

* maps `AccessDeniedException` to **400 Bad Request** — API clients can no longer distinguish
  "you sent nonsense" from "you are not allowed";
* returns `e.getMessage()` as the response body for every handled exception, and the catch-all
  `@ExceptionHandler(Exception.class)` returns the raw message with a 500. Messages in this codebase
  routinely embed entity IDs, file paths and SQL context.

The custom exceptions' own `@ResponseStatus` annotations (404 / 409 / 417) are overridden by the
advices, so the declared contract and the actual contract disagree.

Fix: a single RFC 9457 `ProblemDetail` handler, an opaque message for unhandled exceptions, and a
correlation id in the response for log lookup.

**Fixed** in the cleanup pass, except the correlation id. `GlobalApiExceptionHandler` is deleted;
`GlobalExceptionHandler` is now the only advice, reads the status off the exception's own
`@ResponseStatus`, returns `ProblemDetail` to non-browsers and `error.html` to browsers, and
replaces the message with a generic translated one for anything unhandled. A body Jackson cannot
read is 400 rather than 500. Pinned by `web/RestContractTest`; contract documented in
[arch.md §6](arch.md#the-rest-contract).

The correlation id is still missing — a 500 tells the user nothing they can quote to an
administrator. That belongs with the observability work in Phase 2.

### 16. No path-containment check at the storage boundary — **S2**

`FileStorageFileSystemService` concatenates strings (`baseDir + address + "/" + ...`) and never
calls `Path.normalize()` nor verifies that the resolved path still starts with `baseDir`. The inputs
come from DB rows today, so there is no live traversal hole, but the only thing standing between a
future caller and `../../` is a character-counting helper.

> **One consequence fixed on its own, 2026-09-16.** The concatenation also meant a root
> configured without a trailing separator fused with the first path segment. That was a documented
> rule until the key-shaped half of the port (roadmap 7.1) started *resolving* paths: from then on
> an upload with `base-dir=E:\…\files\main` landed correctly in `main\IMS\…` while the
> whole-file delete, still concatenating, looked in `mainIMS/…` and answered 404 - which is how
> the first 1.1.0 deployment found it. The constructor now normalises the separator
> (`FilesystemBlobStoreTest` replays the sequence on both spellings; since roadmap 2.2 the root is resolved rather than concatenated, so the convention is no longer load-bearing at all).
> The containment check itself is still this issue, and still Phase 2.

Fix: resolve against a canonical base and assert containment, in one place, unconditionally.

> **Fixed.** `within(relative)` is the one place a relative path becomes an absolute one: the
> root is made absolute and normalised, the relative part is resolved beneath it and normalised,
> and the result must still start with the root and must not *be* the root - which an empty
> address used to concatenate to, in front of a recursive delete. Every method goes through it
> before a filesystem call, and the string-built paths in the log messages are gone with the
> concatenation.
>
> Since roadmap 2.2 (1.6.0) it lives in `FilesystemBlobStore`, with a second, earlier refusal in
> front of it: `StorageKey` rejects the spellings themselves - a leading slash, a backslash, an
> empty or relative segment - so a key that could name two things never reaches a store at all.
> Both are in `BlobStoreContractTest`, which every implementation has to pass, plus
> `FilesystemBlobStoreTest` for what only a filesystem can get wrong (writing outside the root,
> deleting the root, the root's trailing separator).

### 17. No transport security configuration — **S2**

HTTP Basic on `/api/**` with no `requiresChannel().requiresSecure()`, no HSTS configuration, and no
documented TLS termination. Credentials are one misconfigured proxy away from the wire.

> **Narrowed.** TLS termination is documented (`deployment.md`, "Windows firewall"): the proxy
> holds the certificate and forwards to loopback with `X-Forwarded-*`, and
> `server.forward-headers-strategy=native` makes the application honour those headers from
> loopback and private addresses only. Once a request is known to be secure, Spring Security's
> defaults send `Strict-Transport-Security` and mark the session cookie `Secure` - the HSTS half
> of this issue needed the forwarded headers, not configuration of its own. What remains is
> that nothing *refuses* a plain-http request: `requiresSecure()` would break every
> loopback-only deployment that has no proxy, so it stays a deployment rule rather than code.

### CSRF — verified, no issue

Every Thymeleaf template that issues `$.ajax` reads `_csrf` / `_csrf_header` from `<meta>` tags and
sets the header. The session chain leaves CSRF enabled; the stateless API chain correctly disables it.

---

## Architecture

### 18. Three HTTP layers over one service layer — **S2**

`controller/` (Thymeleaf), `resource/` (REST for the UI), `api/` (REST for machines) expose
overlapping operations with three different error shapes, three sets of permission constants
(`REST_DELETE_FILE_DETAILS` vs `API_DELETE_FILE_DETAILS` vs `SAVE_NEW_FILE_DETAILS`), and no shared
contract. Deleting a `FileDetails` is implemented once in the service and exposed twice, with
different status codes on failure.

**Partly fixed** in the cleanup pass: the two JSON layers now share one contract — same success
envelope (`ApiResult`), same failure shape (`ProblemDetail`), same status per failure kind — so
deleting a `FileDetails` answers identically through both. What remains is the duplication itself:
two permission constants and two handler methods for one operation. Collapsing them is Phase 2
work, and it needs a decision about whether the pages should call `/api/**` directly.

> **Plan** (2026-12-31), one release with issue 19: a page's JavaScript goes on calling `/resource/**`, a program `/api/v1/**`; they are two
> contracts, and v1 takes a key only. What goes is the second permission for one operation. Each pair is listed first
> (`REST_DELETE_FILE_DETAILS` / `API_DELETE_FILE_DETAILS` and the like), then both handlers name the one verb of issue 19.

### 19. `PermissionEnum` is a hardcoded list of endpoint names — **S2**

~70 constants, each mirroring one handler method, each referenced from a magic string in
`@PreAuthorize("hasAuthority('X') || hasAuthority('ADMIN')")`, each seeded into the `permission`
table by `FileManagementApplication.initialize`. Adding an endpoint means touching the enum, the
annotation string and the seed. Renaming one silently orphans the DB row. Nothing verifies that the
annotation strings correspond to real enum constants.

> **Eased, not fixed, in 1.9.0.** `PermissionNamesTest` now checks the annotation strings (issue
> 84). And the role page groups the permissions (`PermissionGroup`: `FILE_READ`, `FILE_WRITE`,
> `USERS_ADMIN` ...) so that one tick selects a job's worth of them - but only in the browser: a
> role still stores single permissions and every handler still names one, so this changes nothing
> in the data and needs no migration. The coarse verbs of roadmap 2.4 remain the fix, and would
> have to land before PostgreSQL release B or after C (they migrate the `permission` rows).

> **Plan** (2026-12-31), one release, when the permission model is taken up:
>
> 1. A table of every constant to its verb - `PermissionGroup` is the first draft - agreed with the owner before any code.
> 2. A migration: the new rows in `permission`; each role that holds **every** permission of a verb gets the verb. A role that holds some of them is listed
>    for the owner first: it would gain or lose by either answer. API keys the same.
> 3. The handlers name the verb; `PermissionNamesTest` holds them. The old constants stay one release, unassignable, and then go.
> 4. `FixedRole` brings ADMIN and USER to their definition by itself.

### 20. Every `@ManyToOne` is `EAGER` — **S2**

> **Fixed in the architecture pass.** Every association is `LAZY`, `spring.jpa.open-in-view` is off,
> and the queries that feed a converter declare their fetch joins. `FileInfoRepositoryTest` asserts
> with `Hibernate.isInitialized` that the taxonomy chain is resolved and that the audit user is not.

`FileDetails` → `FileInfo` → `MainTagFile` → `FileSubCategory` → `FileCategory` → `GeneralTag`, plus
`createdBy` and `updatedBy` on every one of them. Loading a single `FileDetails` drags in the whole
ancestry and two `User` rows per level. `ModelConverterUtil.convertFileInfoToFileInfoDTO` then walks
that entire graph on purpose, and `getPageFileInfo` calls it once per row.

Fix: `LAZY` everywhere, explicit `@EntityGraph` / fetch-join per use case, and projection DTOs for
list pages.

### 21. Search is `LIKE '%term%'` across the whole graph — **S2**

`FileInfoRepository.findByParameterAndPagination` and
`FileDetailsRepository.getAllPublicFileDetailsPage` OR together six to eight leading-wildcard `LIKE`
predicates spanning four joined tables. No index can serve this; every search is a full scan plus
joins. The abandoned `origin/elasticsearch` branch suggests this was already felt in practice.

Fix: PostgreSQL full-text search (`tsvector` + GIN) as part of the Postgres migration — cheaper than
running Elasticsearch, and enough for this data volume.

> **Fixed in 2.2.0**, with trigram indexes rather than full-text search. By then every search
> compared folded keys (`SearchKey`, 1.8.0) with `REPLACE(key, ' ', '') LIKE '%term%'`, and the file
> list and the public list matched each file against every folder above it through a correlated
> `EXISTS`. On a copy of production's data scaled to 205,000 files and 2,200 folders one such
> search took **73 seconds**; on production's own 1,360 files about 45 milliseconds.
>
> * `V3.2` creates `pg_trgm` (a trusted extension: the database's owner may, no superuser needed)
>   and a GIN trigram index on `replace(column, ' ', '')` for each searched column - the names and
>   descriptions of `file_info` and `file_details`, the name and label of `folder`. The expression
>   is the one Hibernate writes for the queries, character for character, or the planner would not
>   use it.
> * The file list's and the public list's searches are a `UNION` of the ids each arm finds - the
>   name, the description, the files under a matching folder - instead of an `OR` with an
>   `EXISTS`, so each arm is an index scan: **1 to 8 ms** for a selective term on the 205,000
>   files, 70 ms for a three-letter one that matches 34,000, and 370 ms for a single letter that
>   no trigram can narrow (it matches nearly everything). The explorer's, the tree's and the
>   folder searches were single-table `OR`s already, which PostgreSQL answers with a `BitmapOr`
>   of the indexes: 1 to 10 ms. Generic plans - what a prepared statement gets after five runs -
>   were measured too, and stay on the indexes.
> * End to end, over HTTP, signed in: on a copy of production's data every list and search page
>   returned **the same rows as 2.1.0** and was as fast or faster (a file-list search 121-276 ms
>   before, 41-115 ms after); on the 205,000 files a selective search answers in 70-175 ms, a
>   three-letter one in about 430 ms, a single letter in 1.7 s.
> * An empty search no longer goes through the search query at all: `findPageWithFolder`,
>   `findPageWithinFolders` and `findPublicFiles` list without it.
> * What matches is exactly what matched before: the index only narrows the rows, and PostgreSQL
>   checks every candidate against the `LIKE`. The result counts of eleven terms - Latin, Persian,
>   digits, one letter, none - were compared old query against new on production's data: equal.
> * `SearchIndexTest` records the SQL Hibernate writes for every search and asks PostgreSQL for
>   its plan with only bitmap scans allowed: each must use its indexes. An index on a different
>   expression fails five of its six tests - tried.
>
> Full-text search is not this: it matches words and their stems, not fragments of a name
> (`1403` would no longer find `report-1403-final`), and PostgreSQL has no Persian dictionary to
> stem with. It is the tool for the text inside documents, which is Phase 8's.

### 22. `state` / `enabled` are untyped magic numbers — **S2**

`Integer` columns with meanings documented only in a comment on `FileInfoDTO`. `1` ("rule base") is
documented but unreachable — `changeFileInfoState` accepts only `0` and `-1`. No enum, no check
constraint, no DB-level protection against a nonsense value.

> **Still so** (checked 2026-12-31): `STATE_ACTIVE = 0` and `STATE_DISABLED = -1` are written out in `FileService`, `FolderService` and `Trash`, and no
> constraint holds the columns.
>
> **Plan**: first `SELECT state, enabled, count(*) FROM file_info GROUP BY 1, 2`, and the same for `file_details` and `folder`; a value of neither kind is
> decided by a person. Then a migration with `CHECK (state IN (0, -1))` and `CHECK (enabled IN (0, 1))`, and one enum with a converter in place of
> the three constants. `app_user.state` means something else and is left out.

### 23. Services depend on `EntityManager` to fake FK writes — **S3**

> **Fixed in the architecture pass.** `EntityManager` is gone from the service layer;
> `repository.getReferenceById(id)` does the same thing through the repository, and the one raw
> `createQuery` call is now `PermissionRepository.findDistinctByRoleIds`.

`entityManager.getReference(User.class, principalId)` appears in six services purely to set
`createdBy` / `updatedBy` without a `SELECT`. It couples the service layer directly to JPA and
substitutes for the missing auditing infrastructure.

Fix: Spring Data JPA auditing (`@CreatedBy`, `@CreatedDate`, `@LastModifiedBy`, `@LastModifiedDate`
with an `AuditorAware`).

### 24. Timestamps are hand-set `LocalDateTime` — **S2**

> **Fixed in the architecture pass.** `AuditableEntity` writes them with Hibernate's
> `@CreationTimestamp` and `@UpdateTimestamp`, so an update cannot forget to touch `updated_at` —
> which several did.
>
> **The time zone, fixed in 2.2.0.** Until then every timestamp was the wall clock of the server
> that wrote it (`TIMESTAMP(0)` and `LocalDateTime`), which held only because every server had run
> on Iran Standard Time; a host or container left on UTC - the default of both - would have
> written new rows three and a half hours off the old ones, silently. Now:
>
> * **Stored as instants.** `V3.1` makes all 28 timestamp columns `TIMESTAMPTZ(0)`, reading the
>   values already there as `Asia/Tehran` - checked first: the `created_at` of all 1,370 revisions
>   of production-like data matched the modification time of their bytes, read as Tehran time,
>   within five seconds. The named zone, so a time from before 1401 is read with the +04:30 of the
>   summer time Iran then kept. The entities and DTOs hold `Instant`.
> * **Shown in a zone of the installation's choosing**, never the server's:
>   `filemanagement.time-zone` (`FILEMANAGEMENT_TIME_ZONE`, `Asia/Tehran` by default) is the zone of
>   the application's `Clock`. `JalaliDate` renders the server-side pages in it; the pages' scripts
>   get it from a `<meta name="app-time-zone">` and hand it to `Intl.DateTimeFormat`.
> * **Read in it.** The day an API key "expires on" ends at midnight in that zone, not the
>   server's; `LocalDate.now()` and `LocalDateTime.now()` are gone from the code - every "now" is
>   `Instant.now(clock)`.
> * **What changed on the wire**: the JSON of the pages and of the v2 API carries instants
>   (`2026-09-19T13:03:55Z`) where it carried a wall clock without a zone
>   (`2026-09-19T16:33:55`); `Last-Modified` was already GMT. The v1 API carries no times.
> * **Tests**: `MigrationTest` migrates rows written at `V3.0` - after 1401, in the summer of 1400
>   and in its winter - and gets their instants; `JalaliDateTest` shows one instant on a Tehran
>   and on a UTC clock and across the old summer time; `ApiKeyServiceTest` checks where the expiry
>   day ends. The whole suite passes with the JVM on Tehran and on UTC.

`LocalDateTime.now()` written by hand in every create/update method across every service. No time
zone: `LocalDateTime` + MySQL `DATETIME` means the value is ambiguous the moment the server moves or
DST shifts. `updated_at` is set inconsistently — `changeFileInfoState` and `changeFileDetailsState`
never touch it.

Fix: `Instant` / `TIMESTAMPTZ` and JPA auditing.

### 25. Sixty copies of the same logging preamble — **S3**

Every handler opens with four to six lines building `principalId`, `principalUsername`, `logMessage`
and `path`, then calls `globalGeneralLogging.controllerLogging(...)`. This is ~300 lines of pure
duplication that a filter or `@Around` aspect replaces, and it duplicates what `LoggingInterceptor`
already does.

**Partly fixed** in the cleanup pass. `GlobalGeneralLogging` gained
`controllerLogging(principal, request, sourceClass, message)`, which does the whole preamble in one
line, and every handler in `resource/` and `api/` now uses it. The Thymeleaf controllers still carry
the long form; converting them is worth doing with the aspect, not before it.

> **Fixed** in roadmap 2.1 (`525821a`), without the aspect: `LoggingInterceptor` is the one writer
> of the request line, and `controllerLogging` is gone - every handler calls
> `GlobalGeneralLogging.detail(...)` with only what the interceptor cannot know.

### 26. Persian UI strings hardcoded in Java — **S3**

`"لطفا اطلاعات را بطور صحیح وارد نمایید"`, `"اطلاعات با موفقیت ذخیره شد"` and similar are string
literals inside controllers and `FileApi`. No `messages.properties`, no `MessageSource`, no locale
negotiation. The API returns Persian prose to machine clients.

**Narrowed.** `messages.properties` now exists and the templates are fully converted; the API no
longer returns Persian at all, since `FileApi` throws instead of composing sentences. What remains
is the Thymeleaf controllers, which still assign Persian literals to the `message` model attribute
in every `catch`. Converting them means injecting `MessageSource` into eight controllers, which is
the same edit as the logging-aspect work in [issue 25](#25-sixty-copies-of-the-same-logging-preamble--s3) —
worth doing in one pass, in Phase 2.

> **Resolved.** Every sentence a page shows comes from `messages.properties`, through `UiMessages`
> in the controllers and `#{...}` in the templates; no Java source holds a Persian string any more
> except `JalaliDate`'s table of Persian digits, which is data. A refusal a service raises with a
> message code (`InvalidDataException`) reaches a page in Persian and an `/api/**` client in
> English (`GlobalExceptionHandler`).

### 27. No `@ConfigurationProperties` — **S3**

`${file.management.base-dir}` is `@Value`-injected into five separate beans; page sizes into every
controller. Two prefixes coexist (`file.management.*` and `filemanagement.*`). Nothing validates the
values at startup — a missing `base-dir` fails at first upload, not at boot.

> **Fixed since**, not recorded then (checked 2026-12-31): `FileManagementProperties` and a properties record for each feature, one prefix
> (`filemanagement.*`, 2.7.0).

### 28. WAR packaging for an external Tomcat — **S2**

> **Resolved.** `<packaging>jar</packaging>`, `SpringBootServletInitializer` removed. The build
> now produces an executable `target/file-management.jar`. A container image is still open.

`<packaging>war</packaging>` + `SpringBootServletInitializer` + a fixed `finalName`. Workable for the
current deployment, awkward for containers, and it rules out the executable-jar layered-image build
that the rest of the roadmap assumes.

### 29. `ModelConverterUtil` is a 300-line static mapper — **S3**

Untestable in isolation, silently coupled to the eager-fetch decisions in the entities, and it
duplicates field lists that already exist on the DTOs.

> **Fixed in 2.1.0.** One mapper per feature - `UserMapper`, `RoleMapper`, `FileMapper`,
> `ActionHistoryMapper` - each a class of pure functions whose javadoc says which associations
> must be loaded before it is called; `FileNames.withoutExtension` for the helper that was not
> mapping. `MappersTest` checks every field of every mapping with no Spring and no database, and
> that the password never leaves a user. The behaviour is the old one, field for field.

---

## Data & persistence

### 30. `@Table(name = "user")` — a reserved word in PostgreSQL — **S1 for the migration**

`user` is reserved in PostgreSQL (it resolves to `CURRENT_USER`). Every unquoted reference fails.
This is the single largest blocker for the Postgres migration and it touches the entity, all three
migration files, both `JOIN` DAOs and `schema-db/schema.sql`.

Fix: rename the table to `app_user` in a migration and set `@Table(name = "app_user")`. Do **not**
solve it by quoting — quoted mixed-case identifiers are worse to live with.

> **Fixed** in 1.7.0 (PostgreSQL release A, `V2.14`): `RENAME TABLE user TO app_user`, on MySQL,
> ahead of the move. InnoDB re-points all twenty-two foreign keys that referenced `user` and keeps
> their names, their `ON DELETE` rules and the table's own index names - checked on 8.0.36 and 8.4
> before the migration was written, and asserted by `PortableSchemaMigrationTest`, which migrates
> a database holding accounts, a role, a grant and a file to `2.13`, applies the rest, and
> checks the keys by name, table and rule, the columns, the indexes, the rows, and that the
> constraints are still enforced (a dangling reference and a referenced delete refused, a
> cascade still cascading). The entity keeps its name; JPQL still says `FROM User u`. Every other
> table name, and every column name, was checked against PostgreSQL's reserved words: none
> collides.

### 31. Migrations are MySQL-only — **S1 for the migration**

`ENGINE = InnoDB`, `DEFAULT CHARSET = utf8mb4 COLLATE utf8mb4_unicode_ci`, `AUTO_INCREMENT`,
`DATETIME`, `#` line comments (V1.1 — not valid SQL in PostgreSQL), `ADD COLUMN ... AFTER updated_at`.
`flyway-mysql` is a declared dependency.

Fix: a fresh `V2.0` PostgreSQL baseline plus a documented data-copy path, rather than trying to make
V1.0–V1.2 portable.

> **Closed in 2.1.0**, with MySQL itself: `V3.0` is the only baseline, and the MySQL files are in
> git history. Before that - **fixed in 2.0.0** (release B, roadmap 3.4), as planned but numbered `V3.0`: the MySQL history
> moved unchanged to `db/migration/mysql`, and `db/migration/postgresql/V3.0__Baseline.sql` is the
> same schema in PostgreSQL's terms, picked by the driver (`{vendor}`). `SchemaParityTest` holds the
> two to each other; the data copy is `--spring.profiles.active=copy` (`DatabaseCopy`, roadmap 3.5).
> The MySQL files keep their MySQL syntax - they never run on PostgreSQL.

### 32. `schema-db/schema.sql` is a live footgun — **S1**

> **Resolved in Phase 0.** `schema-db/` deleted. Flyway is now the only way the schema is created.

277 lines that begin with `DROP DATABASE IF EXISTS file_management;` and go on to drop
`flyway_schema_history`. It duplicates the Flyway migrations, is not referenced by the build, and
carries no warning. One accidental execution against the wrong connection destroys production and
Flyway's record of it.

Fix: delete it, or move it to `docs/` clearly marked as a local-development reset script.

### 33. Schema and entity mappings disagree — **S2**

> **Fixed in the architecture pass.** The mappings now match the schema in both directions:
> `GeneralTag.tagName` gained the `unique` the schema has, `MainTagFile.tagName` lost the one it
> does not, and the `NOT NULL` columns are marked as such.

* `file_category.general_tag_id` is `NOT NULL` in SQL; the entity's `@JoinColumn` omits
  `nullable = false`.
* `file_details.description` is `NOT NULL` in SQL, but `FileDetails.description` is nullable and
  `FileUploadDTO.fileDetailsDescription` can arrive null on the format/version path.
* `file_info.file_sub_category_id` and `main_tag_file_id` are `NOT NULL` in SQL, unannotated on the
  entity.

`ddl-auto=validate` checks types and existence, not nullability, so these drift silently until an
insert fails at runtime.

### 34. No indexes beyond primary, foreign and unique keys — **S2**

> **Fixed in the architecture pass** by migration `V1.3`, which also adds the composite unique
> constraints the services were checking only in Java.

Nothing on `file_info.file_name`, `file_details(file_info_id, version)`, `file_details.state`,
`file_info.state`, or `action_history(entity_name, entity_id)` — the last of which is the only access
path `ActionHistoryRepository.findByEntityIdAndEntityName` has.

### 35. Paths are denormalised into three places — **S2**

> **Closed in Phase 7 step 4 (`V2.8`).** All four columns are dropped; `file_details.storage_key`
> (roadmap 7.1) is the one record of where a version's bytes are, written at upload and never
> rewritten, and a folder rename moves nothing (`StorageKeyTest.aRenameDoesNotOrphanTheBytes`).

`file_path` (absolute, includes `base-dir`) and `relative_path` on both `file_info` and
`file_details`, plus the directory tree itself. Renaming a category, moving `base-dir`, or migrating
to S3 invalidates the absolute column on every row. Nothing keeps the three in sync.

Fix: store only a storage-neutral key; derive everything else.

---

## Testing, build, operations

### 36. Nothing verifies that the application starts — **S1**

> **Resolved in Phase 0.** `FileManagementApplicationTests.contextLoads` is enabled and runs the full `@SpringBootTest` context against a Testcontainers MySQL.

`FileManagementApplicationTests` has `@SpringBootTest` commented out, `@Test` commented out, and an
empty method body. There is no smoke test. A broken bean graph reaches production undetected.

### 37. Tests require a hand-provisioned MySQL and a Windows path — **S1**

> **Resolved in Phase 0.** `MySqlSupport` starts a MySQL container per JVM; `StorageRootSupport` clears `./target/test-storage/` before and after every test. `./mvnw verify` needs nothing but a Docker daemon. 87/87 green.

`@AutoConfigureTestDatabase(replace = NONE)` plus `src/test/resources/application.properties`
hardcoding `jdbc:mysql://localhost:3306/file_management_test` and
`file.management.base-dir=D:/files/test/`. The suite cannot run on CI, on Linux, or on a second
developer's machine. `FileStorageFileSystemServiceTest.setUp()` called `Files.createDirectory(baseDir)`
unconditionally and fails if a previous run left the directory behind.

Fix: Testcontainers for PostgreSQL, `@TempDir` for the filesystem, MinIO in a container for S3.

### 38. No CI — **S1**

> **Resolved in Phase 0**, then **undone**: `.github/workflows/build.yml` built and tested on JDK
> 21 and 25, with `dependency-review-action` on pull requests and `.github/dependabot.yml` for
> weekly updates - all removed by commit `07b0318` and not replaced. This issue is open again;
> see [issue 83](#83-the-docs-describe-a-ci-workflow-that-was-removed--s3).

No `.github/workflows`, no pipeline of any kind. Nothing builds, tests, or scans dependencies on
push. Given issue 1, that is exactly how a version upgrade disappears without anyone noticing.

> **Deferred by the owner's decision** (2026-09-26), checked 2026-12-31: there is no `.github`.
>
> **When it is wanted**: `git show 07b0318^:.github/workflows/build.yml` as the start; JDK 25 alone; `./mvnw verify` on a runner with a Docker daemon, on each push and
> pull request; the `surefire-reports` kept on a failure; `-Pscale` by hand only. `dependabot.yml` from the same commit. The suite ran in about eleven minutes on the
> owner's machine on 2026-12-30.

### 39. No containerisation — **S2**

> **Resolved in Phase 0.** `compose.yaml` brings up MySQL for local runs. An application image still belongs to Phase 1, when packaging switches from WAR to JAR.

No `Dockerfile`, no `compose.yaml`. Bringing up the application requires manually installing MySQL,
running `schema-db/schema.sql`, and creating Windows directories by hand — as the current README
instructs.

### 40. `logback-spring.xml` hardcodes a Windows path — **S2**

> **Resolved in Phase 0.** `LOG_PATH` now comes from `filemanagement.log.path` / `FILEMANAGEMENT_LOG_PATH` via `<springProperty>`, defaulting to `./logs`.

`<property name="LOG_PATH" value="D:/files/logs" />` with no property placeholder and no profile
override. On Linux the appender silently fails or writes to an unexpected location.

Fix: `${LOG_PATH:-./logs}` sourced from a Spring property, and console-only JSON logging in
containers.

### 41. No Actuator, no metrics, no real health check — **S2**

> **Partly fixed** (roadmap 9.5). `spring-boot-starter-actuator` is in, `health` and `info` are
> exposed, `readiness` and `liveness` are separate groups, and `/actuator/**` has a security
> chain of its own so a probe gets a status rather than `302 /login`. `deployment.md` now points
> operators at readiness instead of at `GET /login`.
>
> **Fixed: metrics** (2026-12-24, roadmap 13.8). `/actuator/prometheus`, behind a token of its own: every request timed by its
> route, the storage port by operation and backend (`TimedBlobStore`), uploads and downloads by channel, the reading queue, the
> disks; and alerts of the application's own ([monitoring.md](monitoring.md)). The database and the storage have been part of
> readiness since issue 104.

`spring-boot-starter-actuator` is not a dependency. `/api/v1/files/health-test` returns a hardcoded
string, requires authentication, and checks nothing — not the database, not the filesystem. There is
no liveness/readiness split, no Prometheus endpoint, no build-info.

### 42. No API documentation — **S3**

No springdoc / OpenAPI. The `/api/v1/files` contract exists only as Java source. External integrators
have to read `FileApi.java`.

> **Fixed since**, not recorded then (checked 2026-12-31): springdoc (roadmap 9.6), with [api-v1.md](api-v1.md) and [api-s3.md](api-s3.md) as the manuals.

### 43. No static analysis, formatting or dependency policy — **S3**

No Checkstyle, Spotless, SpotBugs, ErrorProne, `maven-enforcer`, OWASP dependency-check, or Renovate
config. Formatting is inconsistent across files, and dead imports (issue 10) survive indefinitely.

> **Still so** (checked 2026-12-31): nothing of it is in `pom.xml`.
>
> **Plan**, smallest first: `maven-enforcer-plugin` (Java 25, one version of each dependency); a scan of the dependencies for known
> weaknesses, with CI (issue 38); a formatter only for the files a change touches, or every open branch conflicts.

### 44. Uploads are fully buffered — **S2**

`Files.copy(file.getInputStream(), targetPath)` after Spring has already materialised the multipart
part. The 20 MB cap keeps this survivable; raising it for the S3 work without switching to streaming
multipart upload will put whole files in heap.

> **Resolved in 2.5.1.** A form upload streams: Tomcat writes the part to a temporary file and
> `FileService` streams it through `StorageWriter` to storage, digest and all - nothing reads it
> into memory. **The v2 `PUT` still did**, and worse: it bound the body as a `byte[]`, and the
> multipart cap does not apply to a raw body, so any API key could put a body of any size on the
> heap. It is now read from the request stream into a temporary file (`SpooledRequestBody`),
> bounded by the same cap - refused before reading when `Content-Length` says it is too large, cut
> off at the cap when it says nothing. An upload above the cap is a 413 naming the cap
> (`GlobalExceptionHandler`); it was a 500. The cap and the temporary directory are environment
> variables (`FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`, `_MAX_REQUEST_SIZE`, `_TEMP_DIR`);
> [deployment.md](deployment.md#large-uploads) says what else a 1 GB upload needs - the proxy's
> limit above all. What Phase 4 adds for an object store is in [roadmap 4.3](roadmap.md#43-s3blobstore).

### 45. The `prod` profile writes into the working tree — **S3**

> **Partly addressed in Phase 0.** The path is now `FILEMANAGEMENT_BASE_DIR`-overridable. The in-repo default remains, and is only appropriate for a local run.

`file.management.base-dir=./TempFiles/files/main/` is the committed default while
`spring.profiles.active=prod`. `TempFiles/` is gitignored, so a production run quietly stores user
data in a directory the repository is configured to ignore. There is already an
`offline-first.png` sitting there from a manual test.

> **Still so** (checked 2026-12-31): `filemanagement.base-dir` is `./TempFiles/files/main/` when nothing is set, on `prod` too. The production examples set it.
>
> **Plan**: on `prod` with the filesystem backend, refuse to start without `FILEMANAGEMENT_BASE_DIR`, as it refuses the development key (issue 151); a case in
> `ProductionConfigContractTest`.

### 46. Two paging DTOs per entity, hand-rolled — **S3**

`FileInfoPageDTO`, `FileCategoryPageDTO`, `FileSubCategoryPageDTO`, `GeneralTagPageDTO`,
`MainTagFilePageDTO`, `PublicFileDetailsPageDTO` each re-declare `totalPages`, `pageSize`,
`numberOfElement` and a list. One generic `PageResponse<T>` replaces all six.

> **Fixed since**, not recorded then (checked 2026-12-31): `shared/web/PageResponse`; no `*PageDTO` is left.

---

## Found while building the Phase 0 safety net

These three were invisible until the suite ran on Linux, on a current JDK, and against a full
application context. They are the argument for Phase 0 existing at all.

### 47. `MainTagFileDAO` queried `file_Info`, which does not exist on Linux — **S1**

> **Resolved in Phase 0.** Corrected to `file_info`.

```sql
SELECT COUNT(fi.id) FROM file_Info fi JOIN main_tag_file mtf ON fi.main_tag_file_id = mtf.id WHERE mtf.id = (:id)
```

MySQL's `lower_case_table_names` defaults to `1` on Windows and macOS, where identifiers are folded
and `file_Info` silently resolves to `file_info`. On Linux it defaults to `0`, identifiers are
case-sensitive, and the query fails with `Table 'file_Info' doesn't exist`.

`MainTagFileDAO.isDeletable` is the only caller, and it is reached from
`MainTagFileService.deleteMainTagFile`. So **deleting a main tag threw `BadSqlGrammarException` on
any Linux deployment** and always had; the developer machine could never reproduce it.
`MainTagFileServiceTest` covered the path and passed, because it ran against the same Windows MySQL.

The container in `compose.yaml` sets `--lower-case-table-names=0` so this class of bug now surfaces
locally too.

### 48. Lombok never ran on JDK 23+ — **S1** (build)

> **Resolved in Phase 0.** Lombok pinned to 1.18.48 and declared as an explicit
> `annotationProcessorPaths` entry on `maven-compiler-plugin`.

Two independent problems, both fatal on the JDK 25 installed on the development machine:

1. Spring Boot 3.2.1 pins Lombok 1.18.30, whose processor cannot run on a JDK 25 `javac`.
2. **JDK 23 removed implicit annotation processing.** A processor merely present on the classpath is
   no longer discovered; it has to be requested with `-proc:full` or declared as a processor path.

The symptom is `cannot find symbol: method getId()` on hundreds of lines — every Lombok-generated
accessor in the project. `./mvnw package` could not build this project at all on the machine it is
developed on. Phase 1 must keep the processor path when it moves the parent to Spring Boot 4.1.1.

### 49. The application cannot start without LDAP properties, even with AD disabled — **S2**

> **Resolved in Phase 0.** Both placeholders now default to empty, matching the `enabled:false`
> default already used in the same class.

`ActiveDirectoryCustomAuthenticationProvider` injected
`${filemanagement.auth.ldap.activedirectory.domain}` and `.url` with no defaults, while `.enabled`
had `:false`. Since the bean is a plain `@Component` it is constructed whether or not AD is enabled,
so any deployment that omitted the two LDAP properties failed at startup with
`Could not resolve placeholder`, not with anything that named Active Directory.

Nothing caught it because no test had ever loaded the full application context — see issue 36.

### 50. An empty branch in the file tree looks like a broken one — **S3**

`FileTreeService` sets `expandable = childCount > 0`, and the view renders a non-expandable node
with a disabled twisty. Clicking it does nothing and says nothing, so a category with no
sub-categories, or a tag with no files, is indistinguishable from a tree that has stopped working.
On a data set where most branches are empty the whole view reads as broken.

Fix: keep the node expandable, and on open render an inline empty-folder row. The child count stays
useful as a badge, but it must not be what decides whether the control responds.

---

## Found during the Spring Boot 4 upgrade

Each was exposed by a version hop, which is why the upgrade was done in two steps rather than one.

### 51. `cascade = ALL` on the inverse side of a many-to-many — **S1**

`Permission.roles` and `Role.users` were both `@ManyToMany(mappedBy = ..., cascade = CascadeType.ALL)`.
On the inverse side that means **deleting a permission cascades a remove to every role that holds
it, and deleting a role cascades a remove to every user who has it**. Nothing in production deletes
roles or permissions, so the data loss never happened - but it was one call away.

Hibernate 6.6 made this visible: `RoleServiceTest.tearDown` began failing with
`TransientObjectException`, because the stricter flush checks would no longer tolerate a managed
entity referencing a removed one through a cascading collection.

Fixed by removing the cascade from both inverse sides, and by deleting in foreign-key order in the
tests (`user` owns `user_role`, `role` owns `permission_role`).

### 52. A generated id was read before the cascade had assigned it — **S1**

`FileService.createNewVersionFileDetails` added a new `FileDetails` to the parent's collection,
called `fileInfoRepository.save(fileInfo)`, and then passed `fileDetails.getId()` to the audit log.
The cascade only inserts the child at flush, so on Hibernate 6.6 the id was still `null` and the
call threw `NullPointerException` - meaning **creating a new version of a file failed outright**.

The first attempt at a fix made it worse and is worth recording: adding an explicit
`fileDetailsRepository.save(fileDetails)` *after* `save(fileInfo)` produced a duplicate row. The
parent is already managed there, so `save()` is a `merge()`, and merging a managed parent whose
collection holds a transient child inserts a **copy** of the child - two rows, and a unique-key
violation on `hash_id`.

Fixed by persisting the child directly and not re-saving the managed parent at all: its
`lastVersion` change is picked up by the dirty check.

### 53. Spring Boot 4 splits auto-configuration into per-technology modules — **S1** (build)

`flyway-core` on the classpath no longer brings Flyway's auto-configuration: that lives in
`org.springframework.boot:spring-boot-flyway`. Without it the migrations never ran, and Hibernate's
`ddl-auto=validate` failed the whole context with `missing table [action_history]` - 87 tests
erroring from one root cause.

The test slices moved the same way, both artifact and package:

| Annotation | Was | Now | Module |
|---|---|---|---|
| `@DataJpaTest` | `…boot.test.autoconfigure.orm.jpa` | `…boot.data.jpa.test.autoconfigure` | `spring-boot-data-jpa-test` |
| `@AutoConfigureTestDatabase` | `…boot.test.autoconfigure.jdbc` | `…boot.jdbc.test.autoconfigure` | `spring-boot-jdbc-test` |
| `@AutoConfigureMockMvc` | `…boot.test.autoconfigure.web.servlet` | `…boot.webmvc.test.autoconfigure` | `spring-boot-webmvc-test` |

### 54. Spring Security 7 removals — **S1** (build)

* `DaoAuthenticationProvider` lost its no-arg constructor and `setUserDetailsService`; the
  `UserDetailsService` is now a constructor argument.
* `AntPathRequestMatcher` is gone. Replaced by
  `PathPatternRequestMatcher.pathPattern(...)`, which also takes an `HttpMethod` overload.
* The entry point now issues a **context-relative** redirect to the login page (`/login`) where
  Spring Security 6 issued an absolute one (`http://localhost/login`). Better behaviour behind a
  reverse proxy, but anything asserting the absolute form breaks.

### 55. The logback configuration silently never deleted old logs — **S2**

`maxHistory` sat inside a `SizeAndTimeBasedFNATP` nested in a `TimeBasedRollingPolicy`, where
logback ignores it - so archives accumulated without limit. The console appender also used a
`<layout>`, which a `ConsoleAppender` no longer accepts, and its `<charset>` was discarded.

Rewritten to a single `SizeAndTimeBasedRollingPolicy` with `maxFileSize`, `maxHistory` and
`totalSizeCap`, and an `<encoder>` on the console. Startup is now free of logback warnings.

---

## Found during the cleanup pass

### 56. `findByIdOrUsername(id, null)` matches on a null username — **S3** (latent)

```java
Optional<User> findByIdOrUsername(int id, String username);   // UserRepository
```

is derived to `... WHERE u.id = ? OR u.username = ?`, and JPA renders a null argument as
`u.username IS NULL`. Every caller that has only an id passes `null` for the name — the test log
shows it plainly:

```sql
from user u1_0 where u1_0.id = ? or u1_0.username is null
```

Today `user.username` is `NOT NULL`, so the second branch never matches and the query is merely
misleading. It stops being harmless the moment a nullable name column is introduced, or the same
pattern is copied to one — `findByIdOrCategoryName`, `findByIdOrTagName` and `findByIdOrRoleName`
are all shaped this way.

Fix: two derived methods, or a `@Query` with an explicit `(:username IS NOT NULL AND ...)` guard.
Left alone here because changing lookup semantics is not a cleanup, and every one of these methods
is on a hot path.

### 57. Two "change state" endpoints, two different shapes — **S3**

`PUT /resource/files/file-info/{id}/change-state` takes `{"newState": 0}` in the body.
`PUT /resource/files/file-info/{id}/file-details/{fdId}/change-state/{newState}` takes it in the
path. Same operation, same allowed values, two spellings — a client has to learn both.

The path form is what `file-info-page.html` already calls, so unifying them is a breaking change to
a URL, not a refactor. Do it when the page is rewritten for the tree file manager (Phase 5).

### 58. The API upload answers 200, not 201 — **S3**

`POST /api/v1/files` creates a resource and returns 200 with the created version's DTO. 201 with a
`Location` header is the correct answer, but `/api/v1` is published and the status is part of its
contract, so this is a versioning decision rather than a cleanup. Grouped with the API
documentation work ([issue 42](#42-no-api-documentation--s3)).

### 59. A dead null check on a stream result — **S3**

```java
List<FileDetails> list = fileDetailsList.stream().filter(...).toList();
if (list == null || list.size() == 0) {
    throw new BusinessException("list of same version file is empty!");
}
```

in `FileService.deleteFileDetails`. `Stream.toList()` never returns null, so the first half is dead
and the second would read better as `isEmpty()`. Cosmetic, and inside the most delicate method in
the codebase — worth doing with the tests that already cover version deletion, not on its own.

---

## Found and fixed in the architecture pass

Each of these was found while reviewing the entity, repository, service and controller layers, and
fixed in the same pass. They are recorded because a fix is only obvious once the defect is named.

### 60. Deleting the newest version left `lastVersion` pointing at it — **S1**

`FileInfo.lastVersion` is a denormalised `MAX(version)`. Creating a version raised it; deleting one
never lowered it. Removing the newest version of a file therefore left the column naming a version
that no longer existed: the next upload of that number was rejected as "wrong version for create new
version", so the number could never be reused, and the file page displayed a version that was gone.

Fixed with `FileInfoRepository.recalculateLastVersion` — one `UPDATE ... SET lastVersion = (SELECT
MAX(...))` rather than read-modify-write in Java, so two sessions deleting different versions cannot
each compute a maximum from a stale snapshot and write it back.
`FileServiceTest.aFreedVersionNumberCanBeReused` covers the user-visible consequence.

### 61. A validation whose body was commented out — **S2**

```java
if(!Objects.equals(mainTagFile.getFileSubCategory().getId(), mainTagFileDTO.getFileSubCategoryId())) {
//    throw new InvalidDataException("invalid subCategoryId=" + mainTagFileDTO);
}
```

in `MainTagFileService.updateMainTagFile` — an `if` whose only statement was disabled. A request
naming a different sub-category was accepted and silently ignored, and the same method never updated
`tagNameDescription` even though create set it. Both fixed; moving a tag between sub-categories is
now a 400, because files derive their directory from the sub-category and moving the tag would leave
the stored bytes where the metadata no longer points.

### 62. Two copies of the login principal builder, already drifted — **S1**

`UserService.createUserDetailsFromUser` and `UserDetailsServiceImpl.loadUserByUsername` built
`UserDetailsImpl` from the same two calls — but only one granted the synthetic `ADMIN` authority. An
administrator signing in through Active Directory got it; the same administrator signing in with a
local password did not. There is now one builder, and each provider only decides whether its
mechanism is allowed for that user.

The same path also refused a user with no roles: the permission lookup threw
`ResourceNotFoundException("user don t have any role!")`, which the login translated into
`UsernameNotFoundException`, so a roleless account was rejected with "username not found". A user
with no roles now signs in with an empty authority list.

### 63. The bootstrap shipped a known administrator password — **S1** (security)

`FileManagementApplication.initialize` created the `Admin` account with the literal password
`"admin"`, so every deployment shipped with the same known credentials for an account holding every
permission. It is now `filemanagement.bootstrap.admin-password`; with nothing configured a random
password is generated and logged once, at WARN, on the run that creates the account.

### 64. `@Transactional` on a self-invoked method — **S2**

The same bootstrap was annotated `@Transactional` and called on `this` from the
`CommandLineRunner` lambda. Spring's transaction support is a proxy and a call from inside the bean
does not pass through it, so the annotation did nothing and the seeding ran as a dozen independent
transactions — failing halfway left the database half-seeded with no error the next start could
detect. It is now `DataInitializer`, a bean of its own.

### 65. The profile default carried its own quotes — **S2**

`@Value("${spring.profiles.active:'prod'}")` compared `"'prod'"` to `"prod"`. A deployment that did
not set the property silently skipped the entire bootstrap; it worked only because
`application.properties` always set it explicitly. Now read from the `Environment`.

### 66. Duplicate checks read a collection that can be stale — **S2**

`deleteFileCategory` asked `fileCategory.getFileSubCategories().isEmpty()`, and the child listings
reached the children through the parent the same way. A collection answers from the persistence
context, which can hand back one initialised earlier in the same transaction when it was empty — so
a category that had just gained a sub-category looked empty and passed the delete check. All of them
are now counts and queries against the child table, which is also cheaper.

### 67. Sentinel arguments standing in for "this field did not change" — **S3**

`UserService.updateUser` packed unchanged fields into `""` and `0` and passed all four to
`existsByUsernameOrPersonelCodeOrNationalCodeOrPhoneNumber`, asking the database "is there a user
whose username is the empty string, or whose personnel code is zero". It worked because no such row
exists. It also dereferenced `getPhoneNumber()` on a nullable column, so a user without a phone
number could not be edited at all.

The same shape appeared in `MainTagFileService` (an empty-string description) and in every
`findByIdOr<Name>(id, null)`, where Spring Data renders the null as `IS NULL` — asking for role 5 by
id also asked for "any role whose name is null". All replaced by methods that take one key each.

### 68. The user list page could disagree with its own pager — **S3**

`getAllUserWithSearchPage` and `countAllUserWithSearchPage` each parsed the search term, with
slightly different rules: the row query blanked an all-whitespace term and the count query did not.
Two queries deriving their filter independently is a pager that can contradict the list it pages.
Now one `Page<UserDTO>`.

### 69. A dropdown filled by a paged query — **S3**

Four forms called `getAllFileCategories(defaultElementSize, 0)` to fill the category `<select>`, so
the list silently truncated once a deployment had more categories than the configured page size —
and differently depending on the property. Replaced by `getAllFileCategoriesForSelection()`.

### 70. Duplicate rules were checks, not constraints — **S2**

Every "is this a duplicate?" in the services was a `SELECT` followed by an `INSERT`, which two
concurrent requests can both pass. For a category or a sub-category that also means two rows
claiming one directory on disk. Migration `V1.3` adds the four composite unique constraints; the
in-code checks stay, because they are what turns a violation into a readable 409 rather than a 500.

---

## Found while investigating the file tree (Phase 5)

Reported as: on real data, opening the tree gets heavy as the taxonomy grows, and a file that
provably exists in the database does not appear under its tag. Verified against a live instance
(`docker` MySQL, app on `:8122`) and the current data: category `IMS` (id 5, "سیستم مدیریت
یکپارچه") → sub-category `IMS_Document_System` (id 35, "سیستم مستندات IMS") → tag `HR` (id 146,
"منابع انسانی و پشتیبانی") — the exact path reported — has 49 `file_info` rows correctly linked
(`main_tag_file_id = 146`, all `state = 0`, `enabled = 1`). `FileTreeService.filesOf` and
`countFileWithTagId` both query unconditionally on `main_tag_file.id`, so the data is intact and
the row count the server would report matches the row count it would list. The defect is client-side.

### 71. The tree's "expand" paths fetch one node at a time with no cap, and no level paginates — **S2**

> **Partly fixed.** `expandRoots()` now fires all root categories concurrently
> (`Promise.all`) instead of one `await` per category, and `expandAll()` stops at the main-tag
> level instead of also opening every file and fetching every file's version list — on the
> taxonomy checked above that was the difference between a few dozen requests and one per file.
> **Still open:** none of `subCategoriesOf` / `mainTagsOf` / `filesOf` paginate, so a single very
> large node (a tag with hundreds of files) still returns and renders everything at once. Worth
> revisiting if a tag's file count grows much past what was measured here.

`file-tree.html`'s `init()` calls `expandRoots()`, which `await`s `open()` on every root category
**serially** on every page load — one HTTP round trip per category before the page is idle.
`expandAll()` did the same for the *entire* tree: as each node opens, its children are spliced into
`rows` and the same `while (index < this.rows.length)` loop walks over them too, so it issued one
sequential `fetch()` per category, sub-category, main tag, file **and** version in the whole
taxonomy. On the current data that is not a small number: category 5 alone has 29 sub-categories,
sub-category 35 alone has 29 main tags, and tag 146 alone has 49 files — and every one of those 49
files would also have had its own version list fetched. This is the "gets heavy once there are a lot
of files" report.

### 72. A tree node's `id` is unique only within its own type, and the client used to index rows by `{type, id}` alone — **S3** (latent)

> **Fixed.** `file-tree.html`'s `indexOf(row)` now matches on `row.key` — the string `decorate()`
> already generates once per rendered row with a random suffix — instead of `{type, id}`, so it can
> no longer resolve to the wrong row regardless of what a future node type reuses as `id`.
>
> **Correction after re-reading the code:** this was not actually reachable today. `VERSION` rows
> are the only ones with a non-unique `id` (`FileTreeService.toVersionNode` uses the raw version
> number, and every file's first version is `1`), but a `VERSION` row is never `expandable`, and
> `open()`/`toggle()` refuse to act on a non-expandable row — so `indexOf` was never actually called
> with a `VERSION` row as the argument, and this was not the cause of the reported missing file. It
> is fixed anyway as a latent fragility (the same pattern would misbehave the moment any non-leaf
> node reused an `id` across parents), but the missing-file report itself is better explained by
> issue 71: a failed `load()` during a bulk expand silently re-closed the node
> (`row.open = false` in the `catch`) with only a page-level banner to say so, which a per-row
> `row.error` (added with this fix) now makes visible on the exact node that failed.

`TreeNodeDTO.id`'s own doc comment says "identifier **within its own type**" (`dto/TreeNodeDTO.java`).
That holds for `CATEGORY`/`SUB_CATEGORY`/`MAIN_TAG`/`FILE`, whose `id` is the entity's database
primary key and therefore globally unique — but `FileTreeService.toVersionNode` gives a `VERSION`
node the raw version number (`1`, `2`, …) as its `id`, and every file's first version is `1`.
`file-tree.html`'s `indexOf(row)` — used by `open`, `close` and `load` to find where a row sits in
the flat `rows` array and where to splice its children in or out — matched on
`candidate.type === row.type && candidate.id === row.id` alone, with no reference to which parent
the row belongs to.

### 73. Main tags under `IMS_Document_System` reuse the exact names of unrelated sibling sub-categories — **S2**

> **Partly fixed: candidate (a).** `/files/tree` now has a search box
> (`FileTreeService.search`, `GET /resource/files/tree/search`, permission
> `REST_SEARCH_FILE_TREE`) that matches a file by exact id or a fragment of its name/description
> and returns the full chain of ids and titles down to it (`TreeSearchHitDTO`). Picking a result
> opens category → sub-category → main tag in turn and scrolls to and highlights the file row, so
> finding a file no longer depends on recognising which of several identically-labelled branches
> holds it. Covered by `web/FileTreeSearchTest` against real fixtures (a main tag named `HSED`
> mirroring the reported shape), including that a Persian-numeral query is treated as text rather
> than crashing the id parse. **Not done:** (b) and (c) — the tree still gives no visual cue that
> two nodes share a label, and the `IMS_Document_System` tag names themselves are untouched. Worth
> revisiting once it is clear whether search alone resolves the confusion in practice.
>
> A new permission constant means existing roles that already had `REST_GET_FILE_TREE` do **not**
> automatically get `REST_SEARCH_FILE_TREE` — `FileManagementApplication`'s seeding only inserts
> the row, it does not grant it to any role. Grant it through the roles admin page to whichever
> roles should see the search box (`ADMIN` is unaffected: its `@PreAuthorize` bypass is unconditional).
>
> **The tag side is now in place** (roadmap 7.2 step 2, `V2.4`): a sub-category and a main tag
> both named `HSED` under one general tag are a single tag, carried once by every file under
> either. The two *places* remain distinct — that is the folder tree's job — and nothing reads
> the tags yet, so the tree looks the same until step 3.
>
> **Since Phase 7 step 4 the places can be renamed.** The `IMS_Document_System > HSED` tag folder
> is a folder like any other and can be given a name and a label that tell it apart from
> `IMS > HSED` from the explorer (`REST_RENAME_FOLDER`), without moving a byte: the files' keys
> keep the old directory and their tags follow the new name. Candidate (c) is therefore an
> administrator's decision rather than a code change; (b) — a visual cue on shared labels — is
> still open.

The user reported a second "missing" file after 71/72 (`file_info` id 1578) and it is the same
shape as the first, not a regression: `file_info.id = 1578` has `main_tag_file_id = 136`
("HSED"/"HSED"), which sits under sub-category 35, `IMS_Document_System`. `file_category` `IMS`
(id 5) *also* has a direct sub-category 8, also named "HSED" — a different node entirely, with its
own unrelated tags (`ConsultingCenter`, `Safety`, …). Whoever opens sub-category 8's "HSED" looking
for this file will not find it there; it is three levels deeper, under `IMS_Document_System > HSED`.

This is not a one-off. Query:

```sql
SELECT COUNT(*) FROM main_tag_file mt
JOIN file_sub_category sc ON TRIM(sc.sub_category_name_description) = TRIM(mt.tag_name_description);
```

returns **20** — and sub-category 35 has only 30 main tags in total. `IMS_Document_System` was
evidently built as one tag per department, reusing each department's existing sub-category name
verbatim, so most of its tags are same-labelled twins of an unrelated, shallower branch in the same
tree (the first report — tag 146 "منابع انسانی و پشتیبانی" vs. sub-category 14 "HumanResource" — is
one of these 20 pairs too).

Nothing in `FileTreeService` or `file-tree.html` drops or misplaces these rows — both reported files
are returned correctly by the same query used to build their tag's badge count (verified directly
against the database, see the note at the top of this section). The tree renders exactly what is
asked of it; the ambiguity is that two different nodes in the same tree carry the identical label, and
a label is the only thing the current UI gives a user to navigate by.

Fix direction: this needs a decision, not just a patch. Candidates: (a) a "find in tree" search that
jumps straight to a file by id/name/description regardless of which of several identically-labelled
branches holds it; (b) visually distinguishing a main tag whose label collides with another node
elsewhere in the tree (e.g. a note showing its full path); (c) a data fix that renames the
`IMS_Document_System` tags so they read as "IMS document — HSED" rather than bare "HSED". (a) helps
regardless of which of (b)/(c) is also done, and does not require touching the existing taxonomy data.

---

## Found while building the folder mirror (Phase 6)

### 74. Usernames are not directory-safe, but are destined to become folder names — **S3**

Roadmap 6.7 gives every user a `Home/{username}` folder, and roadmap 6.8 turns every folder into a
real directory. `folder.name` is therefore declared directory-safe — no `.`, no space, no `/`, the
rule `ValidationUtil.checkCorrectDirectoryName` applies to categories and sub-categories.

`UserService.createUser` applies no such rule to a username, and six of the eight usernames in this
installation contain a dot:

```
f.zakeri  h.mirzaeizadeh  a.mahmoodi  s.naseri  h.nikouei  moj.tavakkoli
```

So the user-home folders were **not** created in `V1.5`: the rows would have violated the column's
documented contract on the day they were written, and every one of them would have needed renaming
at 6.8. They would also have been useless in the meantime — a file hangs off a main tag, not a
folder, so nothing could be filed in a home folder until 6.8 anyway.

This has to be decided before 6.7 can land, and it is a product decision as much as a technical one:

* constrain usernames going forward and migrate the existing six (they are login names, so renaming
  them is not free); or
* give `folder` a separate directory-safe `slug`, derived from the name and unique among siblings,
  and let `name` hold whatever the source says. This is the smaller change and it also covers the
  Persian category labels if folders ever take those.

Nothing is broken today. `USER_HOME` and `folder.owner_user_id` exist and are unused.

### 75. Folder access is enforced in the tree only — **S2**

> **Closed.** Enforcement now covers the three surfaces that answer with file content:
> `FileService.getPageFileInfo` pushes the granted tags into the query (never filtering a fetched
> page, which would leave the pager counting rows the caller cannot see),
> `getFileInfoDtoWithFileDetails` refuses a file outside the grants, and `downloadFile` checks the
> tag the version is filed under — through both the UI controller and `FileApi`. With that,
> [issue 14](#14-no-resource-level-authorization--s1) is closed for every authenticated read path,
> as long as `filemanagement.folder-access.enabled` is on.
>
> Two things are deliberately still outside it. The **public** download path
> (`downloadPublicFile`, `permitAll`) is unchanged: it already checks that both rows are public, and
> folder grants describe who may browse the catalogue, not what a published link exposes. And
> **upload** is still gated by the endpoint permission alone — a principal who may create a file can
> still create it under any tag they can name. That is the next one to close.

`FolderAccessService` answers "may this person see this folder". It was first asked only by
`FileTreeService`, which meant the tree was the one place a restricted user could not find a file —
while `FileService`, `FileApi` and the file-list page still answered straight from the taxonomy, so
a principal holding `DOWNLOAD_FILE` could fetch any file by id.

### 76. A folder-access grant does not gate uploading into that folder — **S2**

> **Fixed** (roadmap 9.1). A grant now carries a verb — `READ` or `WRITE` — and
> `FolderAccessService.requireWriteAccess` runs at the top of `createNewFile` and of
> `createNewFileDetails`, which together cover all three upload paths.
>
> The check sits *before* the category/sub-category/tag chain is validated, not after: telling
> somebody who may not write here that their triple is inconsistent would tell them which
> triples are consistent.
>
> The reason it was deferred — that a refused write loses what the user typed — is answered by
> the role page rather than by the service: an administrator can now see and set exactly where
> each role may write. Narrowing the *upload form's* tag list to writable folders is still worth
> doing and is not done here.

`FileService.createNewFile` and both "new version" paths check the endpoint permission
(`SAVE_NEW_FILE`, `API_SAVE_NEW_FILE`) and that the posted category, sub-category and tag describe
one chain — but never that the caller may write *there*. So with folder access switched on, a user
granted one department's folder can still upload into any other department by naming its tag on the
form.

It is the mirror image of [issue 75](#75-folder-access-is-enforced-in-the-tree-only--s2), and the
fix is the same shape: `requireAccess(access, MAIN_TAG, mainTagFileId)` at the top of the three
upload paths. Left out of that change because read and write enforcement fail differently — a read
that is refused shows an empty list, a write that is refused loses whatever the user had typed, so
the upload form needs to stop offering the tags they cannot use before the service starts refusing
them.

---

## Found while building the folder-content endpoint

### 77. An expired session answers a JSON `fetch` with a redirect to the login page — **S3**

> **Fixed.** The browser chain has a second entry point: a request that a script made -
> `X-Requested-With: XMLHttpRequest`, or an `Accept` asking for JSON and not HTML - is answered
> `401` with no `Location`; a person navigating still gets `/login`. The predicate is the one the
> request cache already used (`SecurityConfig.isScriptCall`), so the two behaviours cannot drift.
> On the client, `app.js` registers one jQuery `ajaxError` hook that sends a `401` to `/login`,
> the tree does the same on its `fetch`, and the explorer keeps its in-page message. Pinned by
> `AuthenticationRedirectTest.anExpiredSessionIs401ForAScriptAndTheLoginPageForAPerson` and
> `FolderContentEndpointTest.anonymousScriptCallsAre401NotARedirect` (which asserted the old
> behaviour until now).

The browser chain has one entry point for unauthenticated requests
(`SecurityConfig.formLogin`), and it does not look at whether the request came from a page
navigation or from a script. So a `fetch` to `/resource/**` made after the session has expired is
answered with `302 -> /login`, the browser follows it, and what arrives at the caller is the login
page's HTML with a `200`. `response.ok` is true, `response.json()` then throws
`Unexpected token '<'`, and a screen with no special handling reports it as "loading failed" — the
same misleading symptom vendored assets were moved out of `/webjars/` to avoid.

`SecurityConfig` already distinguishes the two kinds of request, but only for the *request cache*:
`pageNavigation` excludes anything sent with `X-Requested-With: XMLHttpRequest` or asking for JSON,
so that the URL remembered for "return here after login" is never a REST call. The same matcher
would serve as the condition for a second entry point that answers `401` instead of redirecting.

Not fixed here because it is a change to the security chain rather than to one screen, and every
existing page that calls a resource endpoint has the same behaviour today. Asserted as it stands by
`FolderContentEndpointTest.anonymousCallersAreSentToLoginRatherThanRefused`, so a fix will show up
as a failing test rather than as a silent change.

### 78. The v1 delete skipped folder access — **S2**

`FileService.deleteFileDetails` removed a version on the endpoint permission alone. The download,
the file page and a new version were moved onto the file's own `folder_id` in Phase 7 step 3
(reader 3), but the delete was not, so with folder access on, a caller holding
`API_DELETE_FILE_DETAILS` - the shared `api` account - could remove any file in the system,
whatever its grants. The v2 delete was unaffected: `ObjectStoreService.delete` checks the
folder before calling the service.

> **Fixed.** Both forms of the delete (`file-info/{f}/file-details/{d}` and the id-only
> `file-details/{d}`) go through one private method that asks `requireWriteAccess` on the
> file's folder first, failing closed on a folderless file like the other readers.
> `FileApiByIdTest.deleteIsSubjectToFolderAccess`.

---

## Found while removing the taxonomy (Phase 7 step 4)

### 79. A per-folder file-name rule would collide on disk — **S2** (avoided)

The step-4 plan (roadmap 7.4 item 3) moved file-name uniqueness from "per sub-category" to "per
folder", and the first cut of `V2.8` did exactly that: `uq_file_info_name_per_folder` and a
duplicate check on `(folder_id, file_name)`. `FileServiceTest` then wrote the same name under two
sibling tag folders and the second upload failed in `saveByKey` with "file already exists" - the
storage layout is `{category}/{subCategory}/{name}/v{n}/`, with no tag segment, so two files of
one name under sibling tags are one directory on disk, and a delete of either would remove the
other's bytes.

> **Avoided in 1.3.0, closed in 1.4.0.** 1.3.0 kept the rule per sub-category in the application
> with the per-folder index as the schema-expressible half. `V2.9` took the storage decision:
> every file uploaded from then on is stored under `files/{file id}/…`, a directory per
> file, so the per-folder index is the whole rule and the per-sub-category check is gone. (A
> first cut used the *folder's* id; moving a file out then left its bytes behind for a namesake
> to collide with, which is why the directory is the file's own id.) Files stored before keep
> their name-based keys; `files` is reserved as a top-level name so the two layouts cannot meet.

### 80. Web tests that build folders through repositories must flush the path — **S3**

`FolderFixture` saved a folder, set its materialised `path` on the managed entity and returned
it. Inside a `@Transactional` test the dirty check wrote the path before the next query; in a
non-transactional `@SpringBootTest` web test nothing did, and every folder sat in the database
with `path = ''` - the object-store listing then computed keys relative to nothing and the scope
checks passed a key they should have refused. Found by `ObjectStoreApiTest` in the step-4 rewrite.

> **Fixed.** The fixture writes twice, as `FolderService.create` does: insert, then
> `saveAndFlush` with the path. Any future fixture that writes a folder outside a transaction has
> to do the same; the path holds the row's own id, which only the insert assigns.

---

## Found while removing the three fixed levels (1.4.0)

### 81. `base-dir` holds three layouts side by side — **S3** (by design, recorded)

Files stored before `V2.9` sit at `{category}/{subCategory}/{name}/v{n}/`, files stored by
1.4.0 at `files/{file id}/{name}/v{n}/`, and files stored since 1.5.0 at
`files/{shard}/{file id}/{name}/v{n}/` (roadmap 10.1: a thousand ids per shard directory, so
that no directory ever holds a million children). All are read through
`file_details.storage_key`, so nothing is wrong - but a person browsing `base-dir` by hand sees
old files under names that may no longer exist in the tree (renamed since) and newer files
under numbers, flat or sharded by when they were stored. Nothing migrates the older files, on
purpose: moving bytes is the one thing every step of Phase 7 was designed not to do.

> A one-off "relocate" that moves a file's directory under its sharded place and rewrites its
> keys in one transaction would be safe and would leave one layout. Worth doing before Phase 4
> (S3), where one key shape is simpler than three; not before.

### 82. The tree page and the explorer are two views of one thing — **S3**

`/files/tree` (`FileTreeService`, `file-tree.html`) and `/files/explorer`
(`FolderContentService`, `file-explorer.html`) both read the folder table one level at a time and
both search it; the explorer also manages it. With the taxonomy gone the tree page has no job the
explorer does not do, and every change to the tree (`V2.9` touched both) is made twice. Keep it
until the drag-and-drop of Phase 5.2 decides which page it lives on, then remove the other.

### 83. The docs describe a CI workflow that was removed — **S3**

`README.md` (the layout tree), `docs/roadmap.md` (Phase 0 item 4) and issue 38's resolution said
`.github/workflows/build.yml` runs `./mvnw verify` on JDK 21 and 25. Commit `07b0318` removed the
workflow and nothing replaced it; and since 1.4.0 the build targets Java 25 only.

> **The documentation is fixed** (1.5.0): the README's tree no longer lists a workflow directory,
> and roadmap Phase 0 and issue 38 now say the CI was removed. **The gap itself is open** - nothing
> builds, tests or scans dependencies on push, which is how issue 1 happened. Restoring a workflow
> is a decision, not a doc fix: one JDK, `./mvnw verify`, and a Docker daemon for the
> Testcontainers suite.

## Found while adding personal folders (1.5.0)

### 84. The new-user page asks for a permission that does not exist — **S3**

`UserController.createUser` (`GET /users/create`) is guarded by
`hasAuthority('CREATE_NEW_USER')`, but the enum - and therefore the `permission` table - has
`CREATE_NEW_USER_PAGE`, and no constant named `CREATE_NEW_USER`. Nobody but `ADMIN` can open the
form, whatever a role is granted; the `POST /users` behind it correctly asks for `SAVE_NEW_USER`.
Found writing `UserHomeWebTest`, which had to sign in as `ADMIN` to reach the page. The fix is one
word in the annotation (and a look for other handlers whose string drifted from the enum - a
test that reads every `@PreAuthorize` and checks the name against `PermissionEnum` would end the
class of defect).

> **Fixed** in 1.5.0, while the access levels were being gone over: the annotation names
> `CREATE_NEW_USER_PAGE`, which is what the enum and the permission table have, so the page can
> now be granted to a role instead of being administrator-only by accident.
> `PermissionNamesTest` reads every `hasAuthority('X')` in the Java sources **and** the
> templates and checks each against `PermissionEnum`, so this class of drift fails the build
> from now on. It found nothing else.

## Found in production (1.6.1)

### 85. Every Persian-named file downloaded as `download` — **S1**

`FileController.download`, `ShareLinkController.attachment`, `FileApi.downloadFileById` and
`ObjectStoreApi.getObject` each wrote the header by concatenation:
`"attachment; filename=\"" + fileName + "\""`. The name is the one the file was uploaded with
(`FileService.newFileDetails` keeps `getOriginalFilename()`), which here is usually Persian. A
response header may carry ISO-8859-1 only, so Tomcat refuses the value, logs

```
WARNING: The HTTP response header [Content-Disposition] with value [attachment; filename="????? ????.pdf"]
has been removed from the response because it is invalid
```

and sends the response **without** the header. The browser then names the file after the last
segment of the URL - `…/download` - with no extension, from the file page, the explorer, the
public files, a share link and both APIs alike. The bytes were always right; only the name was
lost. It was not new: `main` built the header the same way, and it surfaced once Persian names
became the norm. MockMvc never showed it, because MockMvc has no servlet container to drop the
header.

> **Fixed.** `util/ContentDispositions` is the one place the header is built, through Spring's
> `ContentDisposition` with UTF-8: ASCII from end to end (RFC 6266), the real name
> percent-encoded in `filename*`, and in `filename` a fallback with each non-ASCII character
> replaced by `_`, extension kept. An ASCII name is unchanged in `filename`, so an integration
> that reads that parameter sees what it always did; the PL/SQL clients read only the bytes.
> `ContentDispositionsTest` runs a real Tomcat 11 and shows both halves - the raw header dropped,
> the built one arriving and decoding to the Persian name - and a Persian case on the page,
> v1 and v2 routes checks the header is ASCII only and names the file.

## Found while reviewing the PostgreSQL plan (Phase 3)

### 86. Case-insensitive equality and uniqueness come from the MySQL collation, and Release A plans only for `LIKE` — **S2**

Every table is created `COLLATE = utf8mb4_unicode_ci`, and `docs/schema.md` says why: it makes
the unique constraints compare names case-insensitively. It does more than that, and not only for
`LIKE`. Checked against MySQL 8 with that collation:

| Comparison | MySQL `unicode_ci` | PostgreSQL, default collation |
|---|---|---|
| `'admin' = 'Admin'` | equal | different |
| `'resume' = 'résumé'` | equal | different |
| `'میخواهم' = 'می‌خواهم'` (with and without the zero-width non-joiner) | equal | different |
| `'۱۲۳' = '123'` (Persian digits; Arabic-Indic `١٢٣` alike) | equal, in `LIKE` too | different |
| Arabic `ي` / `ك` against Persian `ی` / `ک` | different | different |

Roadmap 3.3 rewrites the 22 search `LIKE`s with `LOWER(...)` and stops there. After the move, as
planned:

* **Sign-in becomes case-sensitive.** `UserRepository.findByUsernameWithRolesAndPermissions`
  compares `u.username = :username`; whoever signs in today as `admin` for the account `Admin`
  is refused on PostgreSQL. So is `DataInitializer`'s `existsByUsername`, and the role lookups.
* **Every unique name becomes case-sensitive**: `uq_folder_sibling_name`,
  `uq_file_info_name_per_folder`, `uq_tag_group_name`, `uq_tag_name_per_group`,
  `uq_role_role_name`, `uq_user_username`, `uq_user_email`, `uq_content_kind_extension`,
  `uq_upload_policy_rule` and `uq_file_details_version_format` (the extension column). `Report`
  and `report` may then sit side by side in one folder, and `PDF` and `pdf` be two formats of one
  version. The data copies cleanly - it is unique under the looser rule, so under the stricter one
  too; the change is in what is accepted afterwards.
* **`FileInfoRepository.findIdsWhoseTagsDisagreeWithTheFolders`** matches tag names against
  folder names with `IN`: a pair differing only in case agrees on MySQL and disagrees on
  PostgreSQL, so the one check that tags and tree agree would report files that are fine.
* **A Persian name typed with and without the half-space** is one name on MySQL and two on
  PostgreSQL - for uniqueness and for search.

**What Release A has to add**, decided per column rather than globally: for identifiers looked up
by equality (username, role name, tag and folder names), a case-insensitive comparison in the
JPQL, as the `LIKE`s get; in `V3.0`, a unique index on the folded column for each constraint above
that is meant to stay case-insensitive (PostgreSQL has no collation-level equivalent it can also
run `LIKE` against before version 18, whose nondeterministic ICU collations would be the
alternative - and would move the target from 17 to 18). Accent and half-space folding are a
separate decision; nothing here depends on them except search, and issue 21's full-text search is
where they belong. A test on both databases in Release B - `admin` signs in as `Admin`; `report`
is refused beside `Report` - is what proves it.

> **Release A's half is done** (1.7.0), with one change to the plan above: the function is
> `UPPER`, not `LOWER`, on both sides, everywhere. `UPPER` is what Spring Data's `IgnoreCase`
> renders, and two lookups already used it (`findByParentIdAndNameIgnoreCase`, `userHasRole`); one
> function means one functional index per column in `V3.0` serves derived and written queries
> alike. What changed:
>
> * the 21 search `LIKE`s: `UPPER(column) LIKE UPPER(CONCAT('%', :term, '%'))`;
> * sign-in and the username checks (`findByUsernameWithRolesAndPermissions`,
>   `existsByUsernameIgnoreCase`, `findByUsernameIgnoreCase`), the role lookups
>   (`findByRoleNameIgnoreCase`, `existsByRoleNameIgnoreCase`, `findByRoleNameWithPermissions`),
>   the tag lookups (`TagGroupRepository.findByNameIgnoreCase`,
>   `TagRepository.findByGroupIdAndNameIgnoreCase`), the file-name checks
>   (`FileInfoRepository.findByFolderIdAndFileName`, `...WithDetails`) and the format check
>   (`existsByFileInfoAndVersionAndFormat` - the one that also protects bytes: the extension is
>   stored as uploaded, and `report.PDF` beside `report.pdf` at one version are two keys for one
>   file on Windows);
> * `findIdsWhoseTagsDisagreeWithTheFolders` compares `UPPER` names, as `TagMirrorService` looks
>   them up.
>
> Left exact, on purpose: tokens and keys (`api_key.key_id`, `file_share_link.token_hash`,
> `storage_key`, `folder.path`, `app_setting.setting_key`), and the extensions of
> `content_kind` and `upload_policy_rule`, which the code writes lower-case and nothing else can.
>
> **How it was verified.** On MySQL `PortableQueriesTest`, `FormSignInTest` and the case-variant
> service tests pass with or without the change - the collation hides it. So the same tests were
> run against real PostgreSQL 18.4 and 16.14 through a temporary harness (a schema built from the
> entities; not committed - Release B brings the real one): every case-variant test passes; with
> `UPPER` stripped out of the written queries, the eight `PortableQueriesTest` cases that depend
> on it fail there, and only those.
>
> **Release B's half is done** (2.0.0): `V3.0` declares the eight constraints above as unique indexes
> on `upper(column)` under their own names (`SchemaParityTest` lists them as the only intended
> difference), and refuses to run on a database whose `upper()` folds only ASCII. The case-variant
> tests that proved nothing on MySQL alone - `PortableQueriesTest`, `FormSignInTest` and the
> service tests - now run on PostgreSQL 17 in every `-Ddb=postgresql` run, and pass. (Until then
> this paragraph listed those two as still open for release B, and one decision as still open:
> digit, accent and half-space folding, which MySQL's collation did in search and uniqueness and
> PostgreSQL would not - decided in 1.8.0, below.)
>
> **Decided and done in 1.8.0: the normalised copy.** Every searched name and description has a
> folded key beside it - `file_info.search_name` / `search_description`, the same two on
> `file_details`, `folder.search_name` / `search_display_name` - computed by `SearchKey` (NFKD,
> marks, format characters and the tatweel dropped, every decimal digit as ASCII, Arabic `ي` `ى`
> `ك` as Persian, whitespace collapsed, upper case), written by the entities' setters and filled
> for existing rows by the Java migration `V2_17`. The file, folder, tree, explorer and public
> searches compare `REPLACE(key, ' ', '') LIKE %term%` with the term folded the same way, so the
> half-space, a plain space and no space all meet. The key columns are `utf8mb4_bin` on MySQL, so
> the collation adds nothing PostgreSQL would not - and `PortableQueriesTest` now proves the fold
> on MySQL too: a raw term in another case finds nothing. A file or folder name that folds to a
> sibling's is refused as a duplicate (spaces kept: `report 1` and `report1` stay two names); the
> check is the service's, and the exact-name constraints stay the guarantee against a race.
> Accent folding came with it. The user list, roles, tags and tag groups keep `UPPER` only.

### 87. An empty search box is a `NULL` PostgreSQL cannot type — **S1 for the migration**

The four list queries - `FileInfoRepository.search` and `.searchWithinFolders`,
`FileDetailsRepository.searchPublicFiles`, `UserRepository.search` - were written as
`(:search) IS NULL OR column LIKE CONCAT('%', :search, '%')`, and every service turned an empty
box into `null` (`SearchTerms.blankToNull`) to hit the first branch. Hibernate cannot infer a
type for a `null` bound into `CONCAT`, and sends it as binary; MySQL does not care, PostgreSQL
refuses:

```
ERROR: operator does not exist: character varying ~~ bytea
```

So on PostgreSQL every one of those pages failed until something was typed in the box - the file
list, the public files, the user list. It was in the code before release A (the same tests, run
on PostgreSQL against the original queries, fail the same way), and no plan listed it: roadmap
1.3 noted the idiom as a Hibernate 7 risk, and MySQL never showed a symptom. Found by running the
existing repository and service tests against PostgreSQL 18 and 16 while verifying release A.

The textbook fix, `CAST(:search AS String)`, does not travel: Hibernate renders it on MySQL as
`CAST(? AS CHAR)`, whose result takes the connection's collation with the same coercibility as the
column, and MySQL refuses the comparison - `ERROR 1267: Illegal mix of collations
(utf8mb4_unicode_ci,IMPLICIT) and (utf8mb4_0900_ai_ci,IMPLICIT)` (checked on 8.0.36).

> **Fixed** in 1.7.0: "no term" is the empty string, never `null`. The four queries say
> `:search = ''` - a comparison with a string literal, which types the parameter on both
> databases - and their callers pass `SearchTerms.blankToEmpty`. A `null` passed anyway now finds
> nothing on MySQL as well, instead of everything, so a caller that forgets is caught before the
> move rather than on the night. `FileInfoRepositoryTest`, `UserRepositoryTest` and
> `PortableQueriesTest` pin both halves (empty matches all, `null` matches none); the service
> tests that failed on PostgreSQL pass there with the fix. The other parameters checked for
> `NULL` in a query - the integer `:id` and `:searchNumber` - are typed by their comparison with
> an integer column and were run with `null` on PostgreSQL without trouble.

### 88. A user cannot change only the case of their own username — **S3**

`UserService.updateUser` decides whether the username changed with `Objects.equals` - exactly -
and then asks `existsByUsernameIgnoreCase(newUsername)` whether it is taken, without excluding
the user being edited. Renaming `ali` to `Ali` therefore finds `ali` itself and is refused as a
duplicate (409). It is not new with 1.7.0: before it, `existsByUsername` compared through the
MySQL collation and found the same row. Release A kept the behaviour as it was on purpose - it
changes nothing a user can see on MySQL. Found while reviewing release A's lookups.

> **Narrowed in 1.9.0**: only a holder of the ADMIN role may change a username at all
> (`UserService.updateUser`), so this now bites only an administrator. The bug itself is unchanged.

The fix is one query that leaves the edited row out (`existsByUsernameIgnoreCaseAndIdNot`), and
the same for the national code and the phone number, which are checked the same way; the home
folder's rename, which follows, already compares siblings with
`findByParentIdAndNameIgnoreCase` and would find its own folder, so it needs the same care.
`TagGroupService.update` is the pattern: it filters the edited group out of the lookup.

> **Fixed in 2.1.0.** An edit asks whether *another* account holds the username (without regard to
> case), the personnel code, the national code or the phone number
> (`existsBy...AndIdNot`); creating an account asks as before. The home folder's rename already
> left its own folder out. `UserServiceTest` renames `caseuser…` to `CaseUser…` and a home along
> with it, and still refuses another account's name in another case - the first two failed with
> exactly this issue's 409 before the change.

### 89. The upload form answered every refusal with "enter the information correctly" — **S2**

Reported: a Visio drawing (`.vsdx`) uploaded through the form, with the title left as the file's
name, came back with «لطفا اطلاعات را بطور صحیح وارد نمایید» and nothing else. The reason was
known and thrown away twice over:

* the form's `multipartFile` carried a `@ValidFile` constraint, which asked the content catalogue
  while the request was still binding. `.vsdx` is not catalogued, so binding failed - and
  `FileController.saveNewFile` answered *any* binding error with the one generic sentence. The
  upload policy, which has a clear Persian answer naming the kinds this person may upload
  (`upload.refused.typeNotAllowed`), never got to run;
* every `InvalidDataException` from the service - a name with a colon or no extension, no folder
  chosen, the root chosen, bytes that are not what the extension says, a new version under
  another name - was caught and answered with the same sentence.

It also answered a form posted without a file part with a 500: the handler's debug logging read
the file's name before anything checked there was a file (the v1 API had been fixed for this; the
form had not).

> **Fixed** in 1.7.0. `InvalidDataException` may carry a message code beside its English message:
> the pages show the code's Persian text, the API keeps answering the English one. The upload path
> gives one to every refusal a person can fix - `upload.invalid.typeNotRecognised`,
> `contentMismatch`, `name`, `noFile`, `noFolder`, `folderCannotHoldFiles`, `versionName` - and
> `form.fill` names the fields a form is missing. `@ValidFile` and its validator are gone: the
> service runs the one sequence of checks, the policy before the catalogue, so a `.vsdx` now reads
> «نوع فایل .vsdx برای شما مجاز نیست؛ انواع مجاز: pdf, png, ...» - checked with the reported file
> itself. Through the API the same upload is still a 400; its detail now says `is not allowed`
> (the policy) where it said `is not recognised` (the catalogue). `UploadErrorMessagesTest`
> covers each case and that the generic sentence is gone from all of them.

### 90. Four writes to a file checked the endpoint permission and not the file's folder — **S1**

`FileService.deleteCompleteFileById` (the whole-file delete behind `DELETE /resource/files/file-info/{id}`),
`updateFileInfoDescription`, `changeFileInfoState` and `changeFileDetailsState` asked nothing
beyond the `@PreAuthorize` on their endpoints. With folder access on, anybody holding
`REST_DELETE_FILE_INFO` could therefore delete any file in the system by its id - outside every
folder they were granted - and anybody with the description or state permissions could rewrite a
description or make a private file public anywhere. Every other write already checked the file's
folder: uploads and new versions (issue 76), moves, and deleting one version. Found while defining
the fixed USER role, which gives every account the delete and description permissions for its own
personal folder - the gap would have become everybody's.

> **Fixed in 1.9.0.** All four call `folderAccessService.requireWriteAccess(access, fileInfo)`
> before changing anything, as the rest do: WRITE on the file's own folder, an administrator
> passing as everywhere. The tree delete (`FolderTreeDeleteService`) keeps reaching the rows
> through `deleteFileRows`, having judged the folder it removes as a whole. `FileWriteAccessTest`
> covers no grant, a READ grant, a WRITE grant and an administrator for each of the four. With
> folder access off nothing changes: the permissions still decide alone, as they do for every
> other write.

### 91. Anybody who could manage users could make themselves an administrator — **S1**

Holding ADMIN reaches every permission and every folder, and nothing kept a person without it away
from it. `SAVE_UPDATED_USER_ROLE` let its holder give the ADMIN role to anyone - themselves
included; `CHANGE_USER_PASSWORD` let them reset an administrator's password and sign in as them;
`REST_CHANGE_USER_ENABLED` and `REST_CHANGE_USER_LOGIN_TYPE` let them disable an administrator or
tie them to a directory that is down. Each of those permissions was therefore ADMIN in effect, and
the role page did not say so. Nothing stopped the last administrator being disabled or demoted
either, which locks an installation out of its own role and settings pages.

> **Fixed in 1.9.0.** `UserService` refuses every change to an account that holds ADMIN - roles,
> password, enabled, login type, details - and every change that gives or takes ADMIN, unless the
> person making it holds ADMIN too (`requireAdministratorFor`, message `user.adminOnly`); and it
> refuses to disable or demote the last **enabled** administrator (`requireAnotherAdministrator`,
> `user.lastAdministrator`). Ordinary accounts are managed with the ordinary permissions, as
> before. A refusal with a message code now reaches a page in Persian (`GlobalExceptionHandler`),
> so the profile page's switches say why. The role page warns on the three groups whose holders
> can still widen what a role reaches - `USERS_ADMIN`, `ROLES_ADMIN` (any permission and folder to
> any role, their own included) and `API_KEYS_ADMIN` (a key may be given any folder): those are
> trust decisions, not bugs. `AdministratorAccountTest`, `UserEnablingTest`. *(The last two are no longer so: roles and
> keys are changed by administrators only since [issue 154](#154-non-admin-holders-of-roles_admin-or-api_keys_admin-can-escalate-to-full-permissions-and-root-write-access--s1-owasp-a01).)*

### 92. A user form wrote the password it carried to the log — **S1**

`UserController` logged a new or edited user with `"save new user=" + userDTO`, and `UserDTO` is
Lombok `@Data`: its `toString` printed the password in the clear, with the national code and the
phone number. The package logs at `DEBUG` in every profile. Every form handler also logged a failed
binding with `"ValidationError:" + bindingResult`, whose `toString` quotes each rejected value - a
password too short for its rule included. Several records holding secrets would have printed them
the same way the first time one reached a log line: an API key's credential, a share link's token
and password, the bootstrap and truststore passwords.

> **Fixed in 1.9.0.** Handlers log ids and names only (`save new user username=...`); a failed form
> is logged by `GlobalGeneralLogging.invalid` as field and constraint (`password Length`), never a
> value; `UserDTO.password` is `@ToString.Exclude`, and `ApiKeyCreatedDTO`, `ShareLinkDTO`,
> `CreateShareLinkRequest`, `CreatedShareLink`, `Bootstrap` and `ActiveDirectory` print `***` for
> their secrets. Logs written before the fix may hold passwords: rotate the log files, and treat
> any password set through the user pages while `DEBUG` was on as disclosed to whoever reads them.
> `GlobalGeneralLoggingTest`, `SecretsInToStringTest`.

### 93. A list page took any page size from the URL, and three lists queried once per row — **S3**

`/users`, `/files/file-info` and `/files/public-files` passed `page-size` and `page-number` from
the URL to `PageRequest.of` as they came: `page-size=0` or a negative page was a 500, and
`page-size=1000000` a query for a million rows. And three lists cost a query per row: the user
list converted every user's roles and every role's permissions for a page that shows neither, the
tag groups page counted each group's folders and tags separately, and the API key list loaded
each key's creator on its own.

> **Fixed in 1.9.0.** `PageRequests` makes a requested page safe - the default for a missing or
> non-positive size, at most 200 rows, the first page for a negative number - for those three lists
> and the explorer, which had its own copy of the rule. The user list converts no roles
> (`UserDTO` has no role list any more), the tag groups page asks two grouped counts
> (`countFoldersPerTagGroup`, `countTagsPerGroup`), and the key list fetches the creators with the
> keys. `ListQueryCountTest` counts the statements each list prepares, whatever the rows.

### 94. Three permissions that no endpoint checked — **S3**

`ACCESS_HOME`, `PUBLIC_FILE_PAGE` and `DOWNLOAD_PUBLIC_FILE` were offered on the role page, and
held by USER, but their `@PreAuthorize` lines had been commented out: `/` is open by design and
the public pages follow the `/settings/general` switch. Ticking them granted nothing and unticking
them took nothing away - a box that says a role can be kept off the public files when it cannot.

> **Fixed in 1.9.0.** The constants are gone, and `V2.19` deletes their rows (the role links
> first). `@Enumerated(STRING)` cannot load a row whose name is no constant, so the migration and
> the constants go together.

## Found while building PostgreSQL release B (2.0.0)

### 95. Three lists page by a timestamp with one-second resolution and nothing to break ties — **S3**

`FileService.getPageFileInfo` and `getPagePublicFiles` (`FileService.java`, `Sort.by("createdAt")
.descending()`) and `UserService`'s user list (`UserService.java`, the same sort) order a page by
`created_at` alone. The column is `DATETIME` on MySQL and `TIMESTAMP(0)` on PostgreSQL - whole
seconds - so every row written in the same second ties, and a database returns tied rows in
whatever order its plan produces. Across two page requests that order need not be the same: a
file can appear on page 1 and again on page 2 while its neighbour appears on neither. Rare with
people uploading one file at a time; routine with an import or an integration that uploads in a
burst.

Not a PostgreSQL difference as such - MySQL can do it too - but PostgreSQL returns ties in heap
order, which moves as rows are updated, where InnoDB tends to return them by primary key and so
hides it. Nothing in the suite depends on it; found by reading the sorts while checking what the
move could change.

Fix: a tie-breaker in each sort - `Sort.by("createdAt").descending().and(Sort.by("id").descending())`
- which keeps today's order wherever it was defined and makes it total where it was not.

> **Fixed in 2.1.0**, in the three pages and in three more places with the same fault: the tree
> search and the folder search, whose result limit decides which of several tied rows are shown,
> and a record's history (`ORDER BY created_at DESC, id DESC`). `ListOrderTieBreakTest` gives five
> rows one `created_at` and pages through them one at a time: every row once, newest id first.
> Without the tie-breakers all four of its tests failed on PostgreSQL.
>
> **One more, found in 2.2.0**: the explorer's file search paged by `fileName` alone. Names are
> unique inside a folder but not across folders, and a search spans them, so two files named alike
> could come back in either order between two pages. It sorts by name, then id
> (`FolderContentService.pageRequest`).

## Found while building 2.2.0

### 96. `%` and `_` typed into a search box are `LIKE` wildcards — **S3**

Every search binds the folded term into `LIKE CONCAT('%', :term, '%')` (`FileInfoRepository`,
`FileDetailsRepository`, `FolderRepository`), and `SearchKey.forSearch` leaves `%` and `_` as they
are, so they keep their `LIKE` meaning: a search for `%` lists every file (1,360 of 1,360 on
production's data, through the explorer), and `CM_EDU` also finds `CMXEDU`. Hibernate writes the
predicate with `escape ''`, so there is no escape character either.

Not a security problem - every result is still filtered by the endpoint permission and folder
access, and the term is a bound parameter - and nobody has been seen to rely on it. It over-matches,
most visibly on names with an underscore, which uploads keep.

Fix: escape `\`, `%` and `_` in the term (`SearchKey.forSearch`, or beside it) and write
`LIKE CONCAT('%', :term, '%') ESCAPE '\'` in every search; the trigram indexes (`V3.2`) are on the
column's expression and are unaffected. `SearchIndexTest` then checks the new SQL still plans onto
them.

> **Fixed in 2.5.0**, as proposed: `SearchTerms.escapeLike` escapes `\`, `%` and `_` after the term
> is folded and after the "is it empty" decision, and every term `LIKE` declares `ESCAPE '\'` -
> the files, the public files, the explorer, the tree, the folders, the users, and the new file
> history. `SearchWildcardTest` searches each for a name with an underscore that has a look-alike,
> and for a bare `%`; with the escape switched off all three of its tests fail. `SearchIndexTest`
> still finds every search on its index.

### 97. What an API key did was recorded as its creator's doing, with nothing to say a key did it — **S2**

A request made with an API key runs as the key's creator (`ApiKeyAuthenticationFilter`): that
user's id is the principal, so `created_by` on the file and the revision and `action_history.user_id`
on every action were the creator's, and the key's id - carried in the request only for folder
access - was written nowhere. The file page showed an integration's upload as the creator's own,
and after a delete through a key nothing in the database said a key had done it; only the log
(`userId/keyId`) did.

> **Fixed in 2.3.0.** `V3.3` adds `created_by_api_key_id` to `file_info` and `file_details` and
> `api_key_id` to `action_history`, each a foreign key to `api_key` with its index. The key is read
> from the request in one place (`ActingApiKey`) and set where a file and a revision are created
> (`FileService.createNewFile`, `newFileDetails` - the form, v1 and v2 alike) and on every audit row
> (`ActionHistoryService`), so none of the callers can forget it. The file page shows
> «از طریق API با کلید «title»» in place of the creator, the key's title as it is now.
> `ApiKeyAttributionTest` uploads, adds a version and deletes through v1 and v2 with a real
> `Bearer` key, and checks the rows, the audit trail and the page - and that a person's upload
> records no key; four of its five tests fail with the key lookup switched off. Recording
> downloads and a page of one key's activity are in the roadmap (9.2), not done.

### 98. The cut-over set each sequence after the largest id left, so the ids of the last deleted rows are handed out again — **S2**

The copy of 2.0.0 (roadmap 3.5 step 3) moved every identity sequence past the largest id *in the
copied rows*. MySQL's `AUTO_INCREMENT` counter had gone further: past every row ever inserted,
deleted ones included. So the ids of rows deleted above the highest surviving one - typically the
last test uploads before the cut-over - are free again on PostgreSQL, and the next rows get them.

Found in 2.3.0's rehearsal on the local copy: the first upload got `file_info.id = 1581` and
`file_details.id = 1594`, and `action_history` already held a file 1581 and a revision 1594,
created and deleted in MySQL on 2026-09-23. On that copy `file_info_id_seq` and
`file_details_id_seq` stand at 1581 and 1594.

What follows from it:

* **The audit trail joins two files.** `action_history.entity_id` is not a foreign key; the new
  file's history begins with the old file's creation and deletion.
* **A client that kept an old numeric id reaches a new file.** An integration that uploaded, kept
  `fileDetailsId` and deleted the file expects 404 for that id; after the reuse it downloads - or
  deletes - someone else's revision. External ids (UUIDs) are not affected. *Closed for the v1 API
  in 2.4.0, which takes the external ids only; the pages still address rows by number, and the
  audit trail still joins the two files.*
* The bytes are not mixed: the old file's were deleted with it, and a new file is stored under its
  own id with its own name.

Check production, read-only - any row here means ids have been or will be reused:

```sql
SELECT 'file_info' AS t, (SELECT max(entity_id) FROM action_history WHERE entity_name = 'FileInfo') AS max_in_history,
       (SELECT last_value FROM file_info_id_seq) AS sequence
UNION ALL
SELECT 'file_details', (SELECT max(entity_id) FROM action_history WHERE entity_name = 'FileDetails'),
       (SELECT last_value FROM file_details_id_seq);
-- a problem where max_in_history >= sequence
```

Fix: a migration that moves each sequence past the largest id the table *or its audit rows* have
ever held - `setval(seq, greatest(max(id), max(action_history.entity_id)))` per entity - which only
ever moves a sequence forward and is safe to run on any database. Ids already reused on
production, if the check finds any, are listed by comparing the new rows' `created_at` with the
old history rows' and are reported, not rewritten: a client may already hold them.

> **Fixed in 2.5.0**, as proposed: `V3.4` moves each sequence past the larger of its table's
> largest id and the largest id `action_history` names for it, only ever forward - an empty table
> with no history still starts at 1. `MigrationTest` checks all three cases. The v1 API stopped
> taking numbers in 2.4.0; from 2.5.0 the file history follows a file by its external id, so an
> old file's events never appear under a new one that had its number.

## Found in production (2.4.0)

### 99. The share dialog's copy button did nothing over plain http — **S3**

`shareLinkPanel.copy` (`app.js`) called `navigator.clipboard.writeText` and nothing else. The
Clipboard API exists only in a secure context - https, or `localhost` - and production is reached
over plain http on the office network, where `navigator.clipboard` is `undefined`: the call threw,
the catch left `copied` false, and the button did nothing, with nothing to say why. It worked on
every developer machine, which is `localhost`.

> **Fixed in 2.5.0.** `window.appCopy(text, near)` uses the Clipboard API where there is one and
> otherwise the selection copy (`document.execCommand("copy")` on a hidden field placed next to the
> button, so it works inside the dialog), synchronously in the click; the share dialog and the
> external-id button of 2.4.0 both use it. Checked in a browser over the machine's LAN address -
> no secure context, no Clipboard API, as in production: both buttons copied, three times of three.

## Found while building 2.7.0

### 100. A storage failure answers 417 Expectation Failed — **S3**

`FilesystemBlobStore` and `S3BlobStore` turn a failed write, read or delete into a
`BusinessException`, whose `@ResponseStatus` is `417 EXPECTATION_FAILED`. With the object store
unreachable, an upload and a download are therefore 417s (`S3OutageTest` pins it) - a status that
means "your `Expect` header could not be met", which says nothing true to a client and tells a
retrying one (APEX) not to retry. What happened is `503 Service Unavailable`: the request was fine,
the storage behind it is not, and trying again later is right.

Fix: a `StorageUnavailableException` (503, a `Retry-After`) thrown by both stores for an I/O or SDK
failure, `BusinessException` kept for what is really a refusal. It changes what a v1 client sees
for a failure, so it goes with a note in [api-v1.md](api-v1.md) - with Phase 4, before the switch
of 4.4.

> **Fixed in 2.7.1**, as proposed. `StorageUnavailableException` extends `BusinessException` (what
> caught one still does) with its own `503`; `GlobalExceptionHandler` adds `Retry-After: 30` and a
> fixed message - English on `/api/**`, Persian (`error.storageUnavailable`) on the pages - and
> logs the store's own, which names a key. Thrown for every failure of either store; what stays a
> `BusinessException` is a refusal (null bytes, a key that would leave the root). A download whose
> store fails after its headers went out ends as a broken transfer: nothing else is possible then.
> `S3OutageTest` (store stopped), `S3HungStoreTest` (store paused), `FilesystemUnavailableTest`
> (a root that cannot be written). Left as it is: on the filesystem, a share that is not mounted
> makes every file look missing - a 404 per file rather than a 503 - since a missing file and a
> missing disk look alike to `Files.exists`.

### 101. The S3 client has no time limit on a call — **S2**

`BlobStoreConfig.s3Client` sets the connection pool (2.7.0) and nothing else of the HTTP client, so
the AWS SDK's defaults apply: 2 s to connect, 30 s of silence on a socket, four attempts. A store
that accepts connections and then does not answer - a hung volume server, a full disk - holds each
request thread for about two minutes before the error, and so does the readiness check
(`bucketReachable` is a `HeadBucket`). A store that refuses is quick (`S3OutageTest`: under a
second); one that hangs is not tested and not bounded.

Fix: an `apiCallAttemptTimeout` (a few seconds) and fewer attempts for the calls that move no body
- `HeadObject`, `HeadBucket`, `ListObjectsV2`, `DeleteObject(s)` - through a request override, and
the socket timeout alone for the streaming ones, whose length is the file's; a hung-store case in
`S3OutageTest` (a container paused rather than stopped). Before the switch of 4.4.

> **Fixed in 2.7.1.** `filemanagement.storage.s3.timeouts`: the HTTP client's connect (2 s) and
> silence (30 s) limits; a per-attempt (5 s) and total (15 s) limit on `HeadObject`, `HeadBucket`
> at the start, `ListObjectsV2`, `DeleteObject`, `CreateMultipartUpload` and
> `AbortMultipartUpload`; the same on `GetObject`, where it bounds the wait for the headers only -
> a stream read slowly for longer than every limit is not cut off (`S3BlobStoreTest`); one 3 s
> attempt for the readiness check. `PutObject`, `UploadPart`, `CompleteMultipartUpload` and
> `DeleteObjects` keep the silence limit alone - the `HeadObject` before every write is what meets
> a hung store first. `S3HungStoreTest` pauses a store of its own and finds each call a 503 within
> its limit, readiness DOWN within its own, a file page answered at once, and everything back after
> the unpause without a restart; with the limits taken off, the same test fails.

### 102. The S3 client's connection pool was 50, and a download holds one to its end — **S2**

2.6.0 built the `S3Client` with the SDK's default HTTP client: at most 50 connections, 10 s to wait
for one. `S3BlobStore` serves a download as a stream over one `GetObject`, held until the last byte
is sent - so with 50 downloads in progress the 51st waited 10 s for a connection, four times, and
failed after 40 s while the store was idle (reproduced by `S3ConcurrencyTest`). Tomcat serves 200
requests at once.

> **Fixed in 2.7.0.** `filemanagement.storage.s3.max-connections` (`FILEMANAGEMENT_S3_MAX_CONNECTIONS`,
> default 200 - Tomcat's `threads.max`) sizes the pool; `S3ConcurrencyTest` holds 120 downloads open
> and starts one more at once.

### 103. A local object store's settings, secret included, were committed as the defaults — **S1**

Commit `1727a23` (a documentation commit, pushed to `origin/redesign-arch`) changed the shipped
`application.properties` to `filemanagement.storage.backend=${FILEMANAGEMENT_STORAGE_BACKEND:s3}`
with a developer machine's endpoint, bucket, access key and **secret key** as the defaults. Two
consequences: a production start without `FILEMANAGEMENT_STORAGE_BACKEND` would have looked for an
object store on its own `localhost:8333` - refused at the start, or, if one answered, every new
upload written to it while every old file stayed on disk; and the secret is in the repository's
history.

> **Fixed in 2.7.0**: the shipped defaults are back to `filesystem` and empty S3 settings, as
> documented; the machine's values live in its gitignored `application-local.properties`
> (`--spring.profiles.active=prod,local`). **The secret stays in the history**: rotate it in that
> store's `s3.json` if it is used for anything beyond that machine, and never reuse it for
> production's key.

## Found while answering a question about the probes (2026-10-02)

### 104. `/actuator/health/readiness` checks neither the database nor the object store — **S2**

`management.properties` turns the probe groups on (`management.endpoint.health.probes.enabled`)
and says readiness means "the database answers"; `deployment.md` (sections 4 and 5) says readiness
"includes the database" and tells operators to point a load balancer at it; `arch.md`,
`deployment.md` (2.6.0) and `BlobStoreConfig` say the bucket is part of it. None of it is true.
Spring Boot's `readiness` group holds only `readinessState` - the application's own availability -
unless `management.endpoint.health.group.readiness.include` adds more, and nothing does.

Seen on 2026-10-02 with a store of its own, stopped halfway:

| | store up | store stopped |
|---|---|---|
| `/actuator/health` | 200 `UP` | **503 `DOWN`** |
| `/actuator/health/readiness` | 200 `UP` | **200 `UP`** |
| `/actuator/health/liveness` | 200 `UP` | 200 `UP` |

The components that exist, all in the aggregate only: `db` (`isValid()` on a pooled connection),
`blobStore` (`HeadBucket`, s3 only), `diskSpace` (the **working directory**'s disk, 10 MB
threshold - not `FILEMANAGEMENT_BASE_DIR`'s), `ping`, `ssl`, `livenessState`, `readinessState`.

So a load balancer watching readiness, as the documentation says to, keeps sending traffic to an
instance whose database or store is gone. The tests did not see it: `ActuatorTest` checks the
groups answer `UP`, and `S3OutageTest` and `S3HungStoreTest` ask the indicator bean, never the
endpoint.

Fix: `management.endpoint.health.group.readiness.include=readinessState,db,blobStore` (with the
group's membership validated, so a missing indicator stops the start - `blobStore` exists only on
s3, so the filesystem backend needs its own list or an indicator of its own for the storage root);
liveness left as it is - a database that is down is not something a restart fixes, and a liveness
that followed it would restart the application in a loop. Tests on the endpoints themselves: the
database unreachable and the store stopped make readiness `503 DOWN` and leave liveness `UP`. The
documentation's claims are then true as written.

> **Fixed in 2.7.3.** `management.endpoint.health.group.readiness.include=readinessState,db,blobStore`,
> with group membership validated. `blobStore` is one indicator for either backend
> (`BlobStoreConfig`): the bucket's `HeadBucket` on s3, and on the filesystem the root being a
> directory the service may write to (`FilesystemBlobStore.rootUsable`) - not created at the start,
> since on a share that is not mounted that would put files on the wrong disk; the start warns
> instead. `ActuatorTest` takes the root away on the filesystem; `ReadinessProbeTest` pauses a
> store of its own and then stops a database of its own: readiness `503 DOWN` within seconds each
> time, liveness `UP` throughout. Run against the old configuration, both fail. Left as it is: a
> database that is gone holds the check for up to Hikari's connection timeout (30 s) -
> `deployment.md` asks for a probe timeout that counts as DOWN.


## Found in the review of 2026-10-02 (2.7.4)

A review of the whole application for security, access, performance and production readiness,
each area checked by a test rather than by reading alone. What it found nothing in is listed at
the end, with the test that now holds it.

### 105. A password could be tried without limit — **S1**

Neither the sign-in form nor the API's HTTP Basic counted failures: a script could try passwords
against `Admin`, or any local account, as fast as the server answered. Share links have had a lock
since 1.5.0; accounts had none.

> **Fixed in 2.7.4.** `LoginAttempts`, wrapped around the application's one
> `AuthenticationManager` (`LockoutAuthenticationManager`), so the form and HTTP Basic share a
> count: after `filemanagement.auth.lockout.max-failed-attempts` (5) wrong passwords in a row for
> one username it is refused for `lock-minutes` (15), the right password included; the form says
> so (`/login?locked`), the API answers 401 as for any failure. Counted by the name typed, whether
> or not an account has it, so a lock reveals nothing about which names exist; only a wrong
> password counts, not a directory that does not answer; a success forgets the count. In memory -
> one instance, a restart forgets. The price of any lock by name - someone can keep a person locked
> out by failing on purpose, minutes at a time - is written in `deployment.md`. `LoginLockoutTest`.
> Since 2.7.5 the locked names are listed, with the addresses the attempts came from, and one is
> unlocked early from `/settings/locked-sign-ins` ([roadmap 12.1](roadmap.md#121-a-page-of-locked-sign-ins--done-275)) -
> before it, a lock was waited out, or every lock lifted by a restart.

### 106. `REVOKE_SHARE_LINK` showed every share link, to files in folders its holder could not open — **S2**

`/files/share-links` showed whoever held `REVOKE_SHARE_LINK` every link in the system, with its
file's name, version and maker - files in folders that person's folder access does not reach
included - and let them revoke any of them. Everywhere else a name is shown only to whoever may
read its folder (the file history since 2.5.0, the downloads since 2.7.0). And the page had no
paging: every link ever made, expired and revoked ones included, on one page.

> **Fixed in 2.7.4.** The list is scoped by `FolderAccessService.readableFolderIds` in the query
> (`FileShareLinkRepository.findPageWithinFolders`), every link for an unrestricted reader; revoking
> someone else's link asks read access on its file. Fifty a page, newest first, with next and
> previous - a slice, never a count. `ShareLinkWebTest` (a holder with no grant sees and revokes
> nothing of another folder; with the grant, both), `PageQueryCountTest`.

### 107. The file list loaded each file's revisions, one query per row — **S2**

`/files/file-info` converted each row with `FileMapper.toDto`, which also converts every revision
and the creator - neither of which the list shows. Each row was one more query for its revisions
(and one per distinct creator): 6 statements for 3 files, 12 for 9, a hundred more for a page of a
hundred.

> **Fixed in 2.7.4.** `FileMapper.toListDto`: what the list shows and nothing it would load per
> row. `PageQueryCountTest` counts the file list, the public files, the explorer's folder content,
> a file's page and the share links with few rows and with several times as many: the same number
> of statements each.

### 108. No `Referrer-Policy` — **S3**

The pages carried `X-Frame-Options`, `nosniff` and `Cache-Control` (Spring Security's defaults) but
no `Referrer-Policy`, so a request leaving the site from a page would send its full URL - and a
share link's token is in its path.

> **Fixed in 2.7.4**: `Referrer-Policy: same-origin`. `SecurityHeadersTest`.

### 109. A v2 listing reads the bucket's whole subtree on every request — **S2**

`ObjectStoreService.list` loads every file and every revision under the top-level folder (the
bucket), builds each key, filters by `prefix`, sorts and pages - in memory, on every request,
continuation pages included; `max-keys` limits the answer, not the work. Roadmap 9.3 accepted it
at 1,358 files ("right at this size"). With the volume expected - many files, around 100 MB each -
one listing of a large top-level folder is hundreds of thousands of rows loaded per call.

Fix: keys served by an index - the folder's materialised path and the file name ordered in the
query, `prefix` narrowed to the folders it names before anything is read, a page fetched with
`LIMIT` past the continuation key - as roadmap 9.10 already requires of the S3-compatible mode.
Not changed in the review: it is a change of the listing's design, and APEX does not list.

**2.12.0**: the S3 surface's listing (`/s3`, `S3ListingRepository`) is built as this asks - folders
read in key order off `ix_folder_bucket_key_path` a page at a time, measured on 41,000 objects in
`S3ListingScaleTest`. The v2 listing is left as it is, to go with v2 (roadmap 9.10.12).

> **Decided to go with v2, not to be rewritten** (roadmap 9.10.12, step 6; checked 2026-12-31: `ObjectStoreService.list` still gathers the bucket). The conditions
> are those of roadmap 9.10.1. To see whether anybody uses it:
>
> ```sql
> SELECT api_key_id, count(*), max(occurred_at) FROM file_download WHERE channel = 'API_V2' GROUP BY 1;
> ```
>
> and `GET /api/v2/` in the access log, since a listing is no download. Nobody for a month: `ObjectStoreApi`, `ObjectStoreService` and their tests go. Somebody: they get an
> S3 key, whose listing is paged (`S3ListingRepository`).

### 110. An upload holds a database connection while its bytes go to the store — **S3**

The bytes are written inside the upload's transaction (`StorageWriter`, issue 3), so that a
refused or failed upload leaves neither a row nor an object. The price is a pooled connection held
for the transfer from the spooled temporary file to the store: about 15 s for 1 GB to SeaweedFS on
the local network (measured in 2.7.0). The pool is 20 (`FILEMANAGEMENT_DB_POOL_SIZE`): twenty
large uploads at once would make every other request wait for a connection.

Fix, if it is ever seen: a larger pool first; then writing the bytes before the transaction and
recording the row after, with `file_storage_write` still settling a write the row never followed.
Not changed: no such load is expected, and the atomicity is worth more.

> **The plan is [issue 198](#198-slow-storage-and-word-generation-occupy-database-connections--s2--p2)'s** (2026-12-31): the bytes stored before a short transaction, for every way in at once.

## Found while planning the S3-compatible v2 (2026-10-04)

### 111. Write access on a folder lets its holder rename the folder itself — **S2**

What is inside a folder is changed by whoever may write to that folder; the folder itself by whoever
may write to its **parent** - `FolderService.delete` and `move` and `FolderTreeDeleteService.deleteTree`
check the parent. `FolderService.rename` checks the folder itself
(`requireWriteAccess(…, folder)`, `FolderService.java`). So someone granted `WRITE` on `/abc` - to
file documents in it - cannot delete or move `abc`, but can rename it; and on a top-level folder,
change its tag group, which retags every file beneath. A rename is a change to the parent's list of
names, as a delete is.

The rename also changes every key below the folder on the S3 surface (roadmap 9.10), so a grantee of
a bucket's folder could rename what other integrations address.

Fix: `rename` requires `WRITE` on the parent, as `delete` and `move` do (a top-level folder: on the
root, which only ADMIN and an unrestricted reader hold); a test that a `WRITE` grant on a folder can
rename what is inside it and not the folder. Not changed when found: it changes what grantees can do
today, so it is a decision, taken with roadmap 9.10.

> **Fixed** (2026-12-24), decided by the owner: `FolderAccessService.requireChangeAccess`, on the parent; the explorer
> offers rename, move and delete by the same rule (`changeable`), where it offered them to people who would be refused.
> A person who renamed the folder they were granted now asks whoever may write above it.

### 112. Every listing of folders reads a whole level, or the whole tree — **S2**

Files are paged wherever they are listed; folders are not. A level of folders is loaded whole, filtered
by folder access in Java and rendered whole - the explorer (`FolderContentService.childFoldersOf`)
and the tree page (`FileTreeService.folderNodes`) - and the folder-access tree of the role page and
the API key page loads **every folder there is** (`RoleService.getFolderTree`,
`FolderRepository.findAllByOrderByPathAsc`) as one `<select>` each. Harmless at today's hundreds;
the ERP workflow of roadmap 9.10.13 creates a folder per person or company under one parent -
thousands in one level, tens of thousands in the tree - and each of these pages then grows with
it, the grant form to tens of thousands of controls.

**Fixed in 2.11.0** (roadmap [12.4](roadmap.md#124-a-folder-of-thousands-of-folders--done-2110)): a
level is read a page at a time by `FolderLevelService` - the explorer, the tree page and the folder
chooser alike - with folder access in the query and a filter within a level; the access tree renders
the top, the grants and the way to them, and opens the rest on demand without ever dropping a grant
it did not show. Measured on 20,000 children and 100,000 folders (`LargeTreeTest`): the explorer from
1.3 s to 58 ms, the access tree from 1.2 s and 100,005 rows to 33 ms and 5 statements. Issue 109 (the
old v2 listing) stays, with that API.

### 114. A list filtered by folder access sent every readable folder as a parameter — **S1**

Found by roadmap 12.4's measurement (2026-10-06). The file list, its search, the explorer's search,
the history, the download log and the share-link list restricted a reader to their folders by
resolving every folder under each grant (`FolderAccessService.readableFolderIds`, entity by entity)
and binding them into the statement as `IN (?, ?, ...)` - one parameter per folder. A reader granted
a folder with more than 65,535 folders beneath it - the ERP workflow's, one per person - got a 500 on
every one of those pages (`PreparedStatement can have at most 65,535 parameters`), and below that
limit each request loaded every folder of the grant to build the list. The 2.7.4 review's note that
40,000 ids "bind as one array" was not true of these queries.

**Fixed in 2.11.0**: the lists ask the grants themselves - `GrantedFolderPath`, a read-only view over
`user_folder`, `role_folder` through `user_role`, and `api_key_folder` - as
`EXISTS (... folder.path LIKE grant.path || '%')`, through `FolderAccessService.readScope`
(`FolderReadScope`). `readableFolderIds` is gone. `LargeTreeTest` lists all five for a reader granted
100,000 folders, in 4 to 9 statements.

### 113. A revision's storage key carries its title — **S2**

`FileService.newFileDetails` writes a revision's bytes under
`{file directory}/{title}/v{n}/{title}.{ext}` - the directory is the file's id since 1.5.0
(`StorageLayout`), but the title is in the key twice, and before 1.4.0 the folders' names were too.
So the storage and every backup of it name the documents - people, companies, contracts - to whoever
reads them without the database; the title in the key goes stale at the first rename (bytes never
move); and the filesystem's limits (255 bytes per segment, a Persian letter being two) and its
character troubles reach the names people type.

Found with a second defect a careless fix would turn it into: `FileService.directoryOf` takes a
file's directory as the **third parent** of a revision's key, so a shorter key would make the
whole-file delete remove a whole shard.

**Fixed for new revisions in 2.10.0** (roadmap
[12.5](roadmap.md#125-storage-keys-that-say-nothing-new-revisions--done-2100)): the key is
`files/{shard}/{file id}/rev/v{n}/{revision external id}.{ext}`, and a file's directory is read off a
key by its shape in `StorageLayout`, which refuses a key it cannot place - `directoryOf` is gone. The
revisions stored before keep their titles until the move to the object store re-keys them
([12.6](roadmap.md#126-the-existing-revisions-re-keyed--at-the-move-to-the-object-store)).

### 115. An S3 delete of one version deleted the whole file — **S1**

Found while adding `DeleteObjects` (2026-10-07). `DELETE /s3/{bucket}/{key}?versionId=…` ignored the
`versionId`, and every `DELETE` of a key took the file whole: every version, in every format - a
title kept as `deal.pdf` and `deal.txt` lost both to a delete of `deal.txt`. A client removing one old
version (`aws s3api delete-object --version-id`, a lifecycle tool) deleted the document.

**Fixed in 2.12.0**: a key is the title in one format; `DELETE` removes that format's versions and
the file only with its last revision, and with `versionId` that one revision
(`S3ObjectService.delete`, `S3ApiTest.aDeleteTakesWhatItNames`, `deleteRefusals`).

### 116. An S3 request for a sub-resource of an object was taken for the object — **S1**

Found while adding the listing (2026-10-07). The object handlers read the method and the key and
nothing else of the query, so S3's sub-resources ran as the plain operation:
`DeleteObjectTagging` (`DELETE …?tagging`) **deleted the file**, `PutObjectTagging` and
`PutObjectAcl` stored their XML body as a new version of a `.xml` or `.txt` key, `UploadPart`
(`PUT …?partNumber&uploadId`) stored one part as the whole file, `CopyObject` (a `PUT` with
`x-amz-copy-source` and no body) was an empty upload, and `GetObjectTagging` answered the bytes.

**Fixed in 2.12.0**: each handler takes only the parameters it understands (and a pre-signed URL's
`X-Amz-*`) and answers anything else, and a `PUT` with `x-amz-copy-source`, with `501 NotImplemented`;
a `POST` to an object - multipart upload, restore, select - is a 501 too
(`S3Controller.asksWhatIsNotServed`, `S3ListingTest.subResourcesLeaveTheObjectAlone`, which checks
every revision is as it was).

### 117. One key's multipart uploads begun at once passed the bound on uploads in progress — **S2**

Found reviewing 2.14.0 (2026-10-08). `S3MultipartService.create` counted the key's uploads in progress
and then added one, with nothing held between: sixteen `CreateMultipartUpload`s of one key at once,
where `max-open-uploads` was three, began ten. The bound is what limits the server's disk a key can
fill with parts (each upload up to the upload cap), so a key could pass it by asking in parallel.

**Fixed in 2.14.1**: the key's own row is held (`FOR NO KEY UPDATE`, `S3MultipartRepository.lockKey`)
before the count, so one key's uploads begin one after another - the foreign keys' checks on the row
do not wait for it. `S3MultipartLimitsTest.openUploadsAtOnce`.

### 118. A part was taken from a key whose write had been taken away after its upload began — **S3**

Found reviewing 2.14.0 (2026-10-08). The key's access was asked when the upload began and at its
completion, not of each part: a key whose `WRITE` on the folder was withdrawn could go on sending
parts to the server's disk until the upload expired - bounded by the upload cap, and never completed
(the completion is a `PUT`, and is refused) - where S3 asks every `UploadPart`.

**Fixed in 2.14.1**: each part asks `S3ObjectService.preflightPut` first, as the start does;
`AccessDenied`, and nothing of it is written. `S3MultipartTest.accessAskedOfEveryPart`.

### What the review found nothing wrong in - and the test that now holds each

* **Every endpoint states who may call it**: `@PreAuthorize` on every handler but seven that are
  open on purpose (sign-in, the public files, a share link, the error page), each named with its
  reason - `EndpointGuardTest` fails on a new unguarded one.
* **Every permission name in a guard exists** - `PermissionNamesTest`, as before.
* **Every foreign key has an index** (46 of them) - `ForeignKeyIndexTest` fails on a new one without.
* ~~**The readable-folder filter scales**: 40,000 folder ids in one `IN` run (Hibernate binds them as
  one array), so a reader with a large grant is not a failed query.~~ **Wrong, found in 2.11.0**: the
  ids were bound one parameter each, and past 65,535 the statement failed - [issue 114](#114-a-list-filtered-by-folder-access-sent-every-readable-folder-as-a-parameter--s1).
* **No SQL is built from input** (every query is JPQL or parameterised); **no template writes
  unescaped text** (`th:utext`, `innerHTML`: none); **no secret reaches the log** (the share token
  is masked in every logged path; no password, key or token is logged); **no dead code, no `TODO`,
  no swallowed exception, no `System.out`**; every page size from a URL is clamped (`PageRequests`).
* **Kept as decisions, not defects**: `USERS_ADMIN`, `ROLES_ADMIN` and `API_KEYS_ADMIN` can widen
  what a role or a key reaches (issue 91; the last two decided otherwise since, issue 154); the largest classes (`FileService`, 1,057 lines, much of
  it explanation) are cohesive and left whole - splitting them is a refactor with risk and no
  defect behind it.

## Found while building 2.16.0 (2026-10-14)

### 119. The reader's grants as SQL are written out three times — **S3**

`MetadataSearchRepository` (`granted`, `readable`, `scoped`, lines 143-156) and `S3ListingRepository`
(lines 241-257) each keep their own copy of the statement that reads a reader's grants and of the
condition that a folder is under one; 2.16.0 gave the content search and the reports one, in
`folder.domain.ReadScopeSql`. The copies agree today - all three read `GrantedFolderPath.SQL` - but a
change to how a grant covers a folder (issue 114 was one) would have to be made three times, and a copy
missed would let one surface answer differently from the others. Nothing is wrong now.

**To do, when either file is next touched**: call `ReadScopeSql` and delete the copy; the existing
tests of each (`MetadataSearchTest`, `S3ListingTest`) hold the behaviour.

> **Fixed in 2.17.0**, when class grants changed how a grant covers a folder (roadmap Phase 14): both read
> `ReadScopeSql.granted` / `readable` now, and the explorer's folder search `ReadScopeSql.visible` - one
> statement of the grants, one condition, for every native query.

### 120. A failed reading's reason could carry the document's own text — **S2**

Found 2026-10-14, looking into seven readings that failed in production. Tika 4.1 answers a document it
could not finish (a parse out of time, an image Tesseract would not decode) with `422` and the XHTML it had
read so far - the document's metadata and the start of its text. `HttpTikaClient` took an error's body for
Tika's short JSON and kept its first 200 characters in the exception, so the reason stored in
`file_content.reason`, shown on `/settings/content-extraction` and logged by the worker could hold a
document's title, its author or its first line - where a reason never holds any of a document's text.

**Fixed in 2.16.0**: a body that is markup is dropped (`HttpTikaClient.said`), and `V3.14` cuts the markup
off every reason already stored. `HttpTikaClientTest.statuses`, `ContentReasonMigrationTest`.

### 121. A long PDF with a few untrustworthy pages lost its whole reading — **S2**

Found 2026-10-14 on a 330-page report: its text layer was sound on 326 pages, garbage on two
(`TextQuality`), and the two sent the document back to the OCR container with `every-page` - which OCRs
every page, since Tika cannot be asked for some. On two cores that is some 30 seconds a page; Tika's 30
minutes ran out, its `422` propagated, and the reading was `FAILED`: the 326 sound pages lost with it, the
document unsearchable. Its text layer alone is read in ten seconds.

**Fixed in 2.16.0** (`ContentReader`): a PDF is read again only if it has at most
`extraction.reread-max-pages` pages (40), and a reading again that fails - a `422`, a timeout - leaves the
first reading standing, the untrustworthy pages kept as read and said so in the reason; Tika unreachable
still puts the revision back. The same report is now read in ten seconds, every page.
`ContentReaderTest.longDocumentKeepsItsLayer`, `aFailedReadingAgainKeepsTheFirst`.

### 122. A JPEG every viewer shows was refused by Tesseract's decoder — **S3**

Found 2026-10-14 on a newspaper clipping: "Corrupt JPEG data: 78680 extraneous bytes before marker 0xda" -
Leptonica, which decodes the image for Tesseract, treats what libjpeg warns of as an error; Tika answered
`422`. Java decodes the same file, and written again as PNG it is read in three seconds.

**Fixed in 2.16.0**: a JPEG is decoded by the application and sent as a grey PNG (`OcrImage`), up to
36 megapixels; one Java cannot decode, or larger, goes as it came. `OcrImageTest`, against the real image.

### Seen with them, and not a defect of the application

* **After Tika's own time limit, its OCR goes on.** When a document runs out Tika's 30 minutes, Tika
  answers `422` but its forked parser keeps recognising the document's pages for minutes after, and asks
  in the meantime are answered `429` (busy). The worker takes a `429` as Tika unavailable: the revision is
  put back, no attempt spent, and the worker waits (30 s, doubling) - so it costs time, not readings.
  121 makes it rare; nothing else is changed.
* **What OCR cannot read stays `FAILED`, said so**: a handwritten page (Tesseract reads print, not
  Persian handwriting), a scan of 72 dpi, a card on a blank page. Their reason now names these
  ("OCR read no text from 1 page(s): handwriting, a scan too coarse or too faint, ..."), where it guessed
  at a decoder before. A photograph with little text can run out Tesseract's 10 minutes a page and be
  `FAILED` too: once, and nothing in it was searchable.

### 123. A folder search filtered by access after its page: a reader's folder could go unfound — **S2**

Found 2026-10-14 in the content search's folder chooser (2.16.0, before it was deployed): it read the first
75 folders matching the term, by depth and name, and dropped in Java those the reader may not walk into,
showing at most 15 of the rest. A reader of a few personal folders, typing a word thousands of folders
share, saw the first 75 all someone else's - and "no folder by that name", their own folder there.

**Fixed for the chooser in 2.16.0**: `FolderSearchRepository.visibleMatches`, folder access in the
statement (`ReadScopeSql`), the folder named exactly first, two siblings of one label told apart by their
names. `FolderChooserTest` - a reader's folder among a hundred of the same word; 20,000 personal folders,
55-89 ms.

**Fixed for the explorer's folder search too, in 2.16.0** (`FolderContentService.folderHitsOf`, the search
box of `/files/explorer`): it calls `visibleMatches` as the chooser does, then loads the twenty rows with
their tag groups in one statement - the number typed first, the folder named exactly next.
`ExplorerFolderSearchTest` - a reader's folder among a hundred of the same word, a stranger finds none,
a scope still confines; 20,000 personal folders, 110-320 ms. `FolderRepository.searchFolders` is left to
the access tree of the role and key pages, which an administrator edits and which filters nothing.

### 124. A plan test that passes or fails with the table's statistics — **S4**

Found 2026-10-15 in a full `./mvnw verify` (2.16.0): `SearchIndexTest.theFileHistoryIsReadThroughItsIndexes`
failed once and passed alone and in the run before. Its case for one event asks that the plan names
`ix_file_history_event`; with plain index scans allowed, on a `file_history` of a few dozen rows left by the
other tests of the same JVM, the planner may walk `ix_file_history_occurred_at` in order and filter each row
- the cheaper plan for those statistics, and what the test's own comment already says of its case for a name,
which it therefore asks with bitmap scans only. Nothing in the application: the query is the same either
way, and at production's size the event index is the plan. To do: ask the event's case with bitmap scans
only too (`planOfEach(..., true)`), as the name's - a test-only change.

**Fixed in 2.16.0**: the event's case is asked with bitmap scans only, as the name's.

## Found while building 2.17.0 (2026-10-17)

### 125. A statement whose estimate is high is compiled by PostgreSQL's JIT, which can cost more than running it — **S3**

`jit` is on by default in PostgreSQL 18, and a statement whose estimated cost passes `jit_above_cost`
(100,000) is compiled to machine code before it runs - optimised and inlined past 500,000. Building 2.17.0,
the explorer's folder search for a reader with a class grant, at five thousand contracts, ran in ten
milliseconds and took six hundred: 590 of them JIT (`EXPLAIN (ANALYZE)` in `FolderClassScaleTest` while it
was written). The estimate was inflated by correlated subqueries over a CTE the planner thought held a
hundred rows (it held one). 2.17.0 rewrote that condition so its estimate is small
(`ReadScopeSql.grantedWithSignposts`, a set built once); it now takes 25-55 ms. The same release met the estimate's
other face: a second `LIKE` in the readable condition made a reader's folders look so few that the content search
was planned from them (34 s for 0.3) - fixed by leaving the class test out for readers without a class grant and
writing it as `strpos(...) > 0` for the others. Estimates of these conditions decide plans; a change to one is
measured with `-Pscale`.

Nothing here says whether other statements pay the same - the reports and the content search at a
million revisions are the candidates (0.2-2.1 s measured, never broken down). **To do, when measured**:
run the scale tests with `EXPLAIN (ANALYZE)` on their slowest statements, look for a `JIT:` block whose
`Total` is a large part of the time, and decide between `jit = off` for the application's connections
(`options=-c jit=off` in the JDBC URL - common for OLTP, a change to every statement, so its own release)
and rewriting the statements concerned. Not changed in 2.17.0: a setting for every statement is not part of
a feature's release.

### 126. An API key presented and refused is not recorded as an authentication decision — **S3**

2.17.1 records every sign-in decision of a person (`sign_in_event`): the form's, and the v1 API's password. A refused
API key is not: `ApiKeyAuthenticationFilter` and `S3AuthenticationFilter` leave the request unauthenticated and the
chain answers 401, with no row - so a key tried after its revocation, or a stream of made-up keys, shows nowhere but
the access log. OWASP's guidance (and ASVS V7) asks for every authentication decision.

**Fixed** (`V3.22__Sign_in_event_api_key_channels.sql`): `sign_in_event.channel` widened to include `KEY` and `S3`,
`SignInEvent.Reason` adds `UNKNOWN_KEY`, `REVOKED`, `EXPIRED`, `BAD_SIGNATURE` and `MALFORMED`, and both
`ApiKeyAuthenticationFilter` and `S3AuthenticationFilter` record every refusal through `SignInAudit.keyRefused` with
the key id (never the secret) and `user_id = NULL`, leaving successes unrecorded. `ApiKeySignInAuditTest`.

### 127. Two pages list everything they hold, with no pager: the online users, and a file's revisions — **S3**

Found in a review of every list the templates draw (2026-10-18). Every list that grows with use is paged - the
explorer, the file lists, both searches, the histories, the downloads, the users, the share links, the locked
sign-ins, the sign-in history, the reading failures, the metadata queue - or capped with a link to the paged page (a
file page's latest events and downloads; a class's preview and failures; the reading exceptions). Two are not:

* **The online users** (`/settings/online-users`, `OnlineUserService.page`): every signed-in account and every one of
  its sessions, in one table - read from the sessions in memory, so no query grows, but at a few hundred people
  signed in the page is a few hundred rows (and `findOnlineAccounts` an `IN` of as many ids). Fine at this
  organisation's size today; not at a thousand.
* **A file's revisions** (the file page, `file-info-page.html`, `FileInfoDTO.getFileDetailsDTOS`): every revision is
  a card. A file that an integration uploads again and again - the ERP's same contract document, a daily export -
  reaches hundreds of versions, and the page draws them all, with their metadata and readings.

**Fixed**: `OnlineUserService.page` pages accounts (default 30 per page, newest request first, keeping global totals
unchanged) with a name/username search (`OnlineUserController`, `online-users.html`, `OnlineUsersPageTest`); and
`FileService.getFileInfoPage` pages a file's revisions newest 20 per page with older revisions below while always
keeping the current (newest) revision and its metadata shown (`FileController`, `file-info-page.html`,
`FileRevisionsPageTest`). Both verified for fixed query count in `ListQueryCountTest`.

## Found while fixing the tests after 2.18.0 (2026-10-22)

### 128. The file search's folder-name branch reads every matching folder, the bin's included — **S3**

`FileInfoRepository.search` (and `searchWithinFolders`) find a file by a name, a description, or **the name of any
folder above it**: `folder d, folder a WHERE a.depth > 0 AND d.path LIKE a.path || '%'` with `a` matching the term.
The cost grows with how many folders match - each brings the subtree beneath it - and the folders in the recycle bin
are among them: a deleted folder keeps its name, and its holder is depth 1. Their files are left out afterwards by the
outer `path NOT LIKE '/0/%'`, so the answer is right; the work is not. Seen in `TrashScaleTest`: a hundred thousand
holders whose names matched the term made the search's count run for more than eight minutes (the test now names its
holders so they do not match).

**Fixed**: `a.path NOT LIKE '/0/%'` added to the folder-name branch of `FileInfoRepository.search`,
`FileInfoRepository.searchReadable`, and `FileDetailsRepository.searchPublicFiles`, and verified in `SearchIndexTest`
to stay on the folder trigram indexes.

### 129. A file found by its id is sorted among the files whose names hold its digits, and can fall off the page — **S3**

The two file searches that accept an id - the explorer's (`FolderContentService.search`, through
`FileInfoRepository.searchFilesUnder` / `searchFilesUnderReadable`) and the tree's (`FileTreeService.search`,
`searchForTree`) - match `f.id = :id` **or** the digits as a fragment of the name or the description, and order
the lot by file name. Typing `1578` finds file 1578 and every `scale-1578`, `INV-15780`, `1578-contract`; the
file the person asked for by number is wherever its name sorts. The tree answers 20 rows and no more, so with
twenty names that hold the digits and sort first, the file typed by its id is not shown at all; the explorer
pages, and it may be on the second page. The folder hits already put the one typed by number first (issue 123).

Seen while fixing the tests (2026-10-31): `FileTreeSearchTest.findsByExactId` expected exactly one hit, and the
`scale-<n>` files that `WebhookScaleTest` leaves in the fork's database were a second one. The test now picks its
hit out by id; the behaviour is unchanged.

**Fixed**: `FileInfoRepository.searchForTree`, `searchFilesUnder` and `searchFilesUnderReadable` now order by
`CASE WHEN :id IS NOT NULL AND f.id = :id THEN 0 ELSE 1 END ASC, f.fileName ASC, f.id ASC`, putting an exact-id hit
first ahead of name matches. Covered by `FolderContentServiceTest.exactIdMatchIsFirstOnPageZero`,
`FileTreeSearchTest.exactIdSortsFirstAheadOfManyNameMatches`, and `SearchIndexTest`.

## Found while reviewing WebDAV and IMS (2026-12-22)

What that review fixed is described where it applies: [webdav.md](webdav.md), [ims.md](ims.md), [webhooks.md](webhooks.md).
These were found and left.

### 130. An account that must change its password can still use `/api/**` with the old one — **S2**

`ForcePasswordChangeFilter` guards the web pages, and the drive refuses such an account; the HTTP Basic chain of
`/api/**` has neither. An administrator who resets a password and requires a change has not closed the API to whoever
knows the temporary one. Left because it is the owner's decision: an integration that signs in with such an account
stops at once.

**Fixed** (2026-12-22), and further than the title: `/api/**` takes an API key and no password at all, so there is no
password there to be temporary, guessed or shared. S3 took keys only from the start. A password offered is recorded as
refused (`KEY_REQUIRED`) with the name it came with. `LoginLockoutTest`, `SignInHistoryTest`, `RestContractTest`.

### 131. The IMS lists read everything they may show and cut the page in Java — **S2**

`ImsPagination.slice` pages a list already in memory: the documents, audits, CAPA cases, the approved library
(`listVisible`, `listApprovedForViewer`) and the dashboard's figures. The documents and the cases
are read whole from their tables and the reader's scope applied in Java too, so nothing leaks, and the cost grows with
every record of every unit. `listRevisions` also resolves its files one revision at a time. It breaks the
roadmap's rule on lists, and wants page queries with the search in them, and counts for the dashboard.

**Fixed** (2026-12-23), as [roadmap 8.24](roadmap.md#824-the-ims-lists-paged-by-the-database--done-2026-12-23) describes: the scope, the filters, the search, the
order and the page are in the statement (`ImsListQuery`), the dashboard counts, and a document's revisions resolve their
files together. `ImsListEquivalenceTest`, `ImsPagesTest`, `ImsListScaleTest`.

### 132. A request to extend a deadline waits with nobody able to answer it — **S2**

`WorkTaskService.requestExtension` records a `PENDING` request, and no page lists such requests, approves or rejects
one. Today the overseer reads it on the task and extends the deadline themself; the request stays `PENDING`.

**Fixed** (2026-12-22): the inbox and the CAPA case list the requests a person may answer, with approve and reject (a
rejection says why); `ImsTaskOversight` says who that is, and who is told of a new one. The asker is told the outcome. A
later request, a deadline moved directly or the task verified settles one still waiting (`SUPERSEDED`).
`ImsScopeAndLifecycleTest`.

### 133. Replacing a draft whose old file is used elsewhere is refused as a duplicate name — **S3**

When the old file must be kept (another record refers to it), the replacement is stored beside it, and the same name in
the same folder is a duplicate. Renaming the new file before the upload gets past it.

> **Checked 2026-12-31**: so. `DmsDocumentAdapter.retireDraft` leaves the old file when another record names it, when it has more than one
> revision or when it is not hidden; `storeNewDraft` then makes a new one under the same `{code}-{revision}`, and that is a `409`. The person cannot get past it by renaming: `buildUploadFileName` sets the
> name.
>
> **Fix**:
>
> 1. `storeNewDraft` takes the first free name of `{code}-{revision}`, `{code}-{revision}-2`, `-3` ..., each asked with the name held (`FileNameLock`), as
>    `FileService.isDuplicate` compares them.
> 2. `retireDraft` finds the old file by `fileDetailsId`, not by the folder and the base name - otherwise a draft called `-2` is never retired. Its other
>    conditions stay.
> 3. A test: a draft whose file another record names, replaced twice. Both succeed, the file still named stays, the other goes to the bin.

### 134. Superseded and obsolete controlled files are still found by the DMS search — **S2**

Draft IMS files are hidden from the general search; a file whose revision is `SUPERSEDED` or `OBSOLETE` is not marked in
it, so a reader of the folder can open an old procedure and take it for the one in force. To hide or to label them is
the owner's decision.

**Fixed** (2026-12-22): labelled, and still found - «منسوخ» in the explorer, the tree, the file list, the public files,
the content search and on the file's page. `ObsoleteRevisions` is the files' question, `ImsObsoleteRevisions` its
answer: one query per page. A file another revision still uses is not labelled. `ImsWorkflowFixesTest`.

### 135. Persian sentences in Java again — **S3**

[Issue 26](#26-persian-ui-strings-hardcoded-in-java--s3) moved them to `messages.properties`; later work wrote new ones: about 280
lines, most in `AccessReportService`, `UserExcelService`, `ImsControlledDocumentService` and `ImsExcelExportService`.
Some are refusals, some are text stored with a record (a notification's title, an event), which need a decision of their own.
The reasons of the report's "who may reach this folder" moved to `messages.properties` on 2026-12-24 (13.25), and the texts of audits and
corrective action went with them (8.25); the rest stands.

> **Counted again 2026-12-31**: about 230 lines. `AccessReportService` 61, `UserExcelService` 52, `ImsControlledDocumentService` 43,
> `ImsExcelExportService` 21, `ImsFormTemplateService` 15; the rest in small numbers. `TextQuality`'s are data, and stay.
>
> **Fix**, a class at a time, in this order:
>
> 1. **Shown and not stored** - the report, the headings and sheet names of the exports: `UiMessages`, keys `accessReport.*` and `export.*`.
> 2. **Refusals**: `InvalidDataException` with a message code.
> 3. **Read back by the import** (`UserExcelService`): the import must know the old headings too, or a file exported last month is refused.
> 4. **Stored with a record** (a task's title, an event, a description): the text is written from `messages.properties` at that moment, and what is stored
>    stays as it is.
>
> Then a test like `CspTemplatesTest`: no Persian string in Java but in a short list of data classes.

### 136. The access report offers the first 500 folders — **S3**

`AccessReportService.listFolderOptions` stops at 500 rows and does not say so; past that a folder cannot be chosen from
the list. The `folderChooser` component, which the folder webhooks page uses now, reads one level at a time. Since 13.25 "who has access"
is asked of any folder from the explorer, so nobody is without an answer; the report's own list still stops.

> **Checked 2026-12-31**: so (`LIMIT 500`), and the page draws the list in full.
>
> **Fix**: in `settings/access-report.html` the `<select id="folderIdSelect">` gives way to the `folder-chooser` fragment, as in
> `settings/retention.html` - `selectRoot: true`, a hidden `folderId`, the chosen folder's path as `initialTitle`. `AccessReportService.listFolderOptions`, `FolderOption` and the model's `folders` go, and with
> them a query on every opening of the page. A test opens the page with a folder past the five hundredth.

### 137. A draft whose author has left can be corrected by nobody — **S3**

Only its author edits a `DRAFT` revision (`updateDraftRevisionInternal`), an administrator included in "nobody": they may
send it on, not change it. When the author's account is disabled the draft can only be sent as it is or the whole
document withdrawn. Until a draft can be handed to somebody else: switch the account on for as long as it takes.

**Fixed** (2026-12-22): a document coordinator hands the draft to another author from the document's page
(`handOverDraft`), and the managers are notified when a draft's author is disabled. `ImsWorkflowFixesTest`.

### 138. A name with a NUL character took the other sign-in records of its batch with it — **S3**

`SignInRecorder` writes in batches, and PostgreSQL refuses a NUL in a text: one request with such a user name, from
anybody, and the sign-ins recorded beside it were lost. **Fixed** (2026-12-22): it is taken out before the write.
`SignInHistoryTest`.

## Found while redoing the pages of the IMS (2026-12-23)

### 139. A CAPA action given to nobody was in nobody's inbox — **S2**

An action may be added without naming who does it. Its task then had no assignee, so no inbox listed it. **Fixed**
(2026-12-23): it goes to the case's owner. `ImsPagesTest`.

### 140. A role's grant on a unit always covered the units below it — **S2**

The form sent "with the units below" as a checkbox, and the server takes a missing value as yes: with the box
cleared the role still reached every unit below. **Fixed** (2026-12-23): the form always sends the choice.
`ImsPagesTest`. A grant made before this may be wider than was meant: look through the list on
`/ims/settings/org-units`, which says of each whether it covers what is below.

## Found while adding the content security policy and the channel limits (2026-12-23)

### 141. The upload forms refused everything above 20 MB, whatever the server took — **S2**

The upload form and the new-version form compared a file with 20 MB written in their scripts. With
`FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE` raised to 1 GB the server would have taken a larger file and the page never sent it.
**Fixed** (2026-12-23): the page asks the person's own limits, as the server gave them (`appUploadLimit`).
`UploadChannelLimitTest`, and tried in a browser.

### 142. The explorer's check of a folder's name was ignored by current browsers — **S4**

The `pattern` of the name box had `/` and `|` bare inside its brackets, which browsers now refuse (they read a pattern
with the `v` flag) and then check nothing. The server refused such a name all along. **Fixed** (2026-12-23).

## Found while making the large files stream (2026-12-23)

### 143. With a relative temporary directory, forms were written somewhere else — **S3**

Tomcat resolves a relative `spring.servlet.multipart.location` against a temporary directory of its own, not against where
the application runs. With a relative `FILEMANAGEMENT_UPLOAD_TEMP_DIR` - and with none, since its default became
`./TempFiles/upload_temp/` on 2026-09-30 - the start named one directory and every form went to another, usually on the
system drive; the deployment guide still described the older default. An absolute one, as the guide asks for, was never
affected. **Fixed**
(2026-12-23): `UploadMultipartConfig` makes it absolute. `UploadSpaceWebTest`.

### 144. Anybody could have the server write a form to its disk — **S2**

The server writes the files of a form as soon as something reads a parameter of it, and the CSRF check does, before anything
asks who is there: a form with a file, sent to any page by nobody signed in, was written whole - up to the request's cap,
as often as they liked - and only then refused. **Fixed** (2026-12-23): `UploadSpaceFilter` answers it with the sign-in
page and writes nothing. `UploadSpaceWebTest`.

### 145. The import of people from Excel reads the whole workbook into memory — **S3**

`UserExcelService` opened the workbook with POI from the uploaded file, whatever its size up to the server's cap; with the
cap at 1 GB one such file could fill the heap - POI holds 12 to 20 times what the file unpacks to, and a workbook of 31 KB
took 38 MB. Only a person who may create users reaches it. **Fixed** (2026-12-23): 10 MB, packed or unpacked - some 13,000
people - asked before POI opens it; one workbook is in memory at a time, and it is closed before the first person is made.
`UserExcelImportLimitTest`.

### 146. Of the first files sent to a new folder at the same time, all but one failed — **S2**

The first file of a folder makes the folder's tag, inside the transaction that also stores the bytes. A second upload that
arrived before that one committed made the same tag, waited for it at the unique index and then failed with a 500 - its
whole file sent for nothing. With small files the window was milliseconds; with one of several gigabytes it is as long as
the disk takes. Found by `LargeFileScaleTest`. **Fixed** (2026-12-23): the insert is `ON CONFLICT DO NOTHING`, and the tag
that is there is used (`TagRepository.insertUnlessThere`). `UploadSpaceWebTest`. What stays: the second upload is stored
once the first is, so the very first files of a folder go one after another.

### 147. A client that asked before sending never read the refusal — **S3**

The S3 SDKs and curl send `Expect: 100-continue` with a larger body and wait to be told to go on. Tomcat told them so at once,
before the application had looked at the request; a refusal then came while they were sending, and Tomcat closed the
connection on them: "connection aborted" where the answer was `EntityTooLarge` or `ServiceUnavailable`. **Fixed**
(2026-12-23): the go-ahead is sent once the body is read (`UploadMultipartConfig`). `UploadSpaceWebTest`.

### 148. Completing a large S3 upload outlasted the client, which was told the upload did not exist — **S2**

Putting the parts of 5 GiB together took 54 s with the storage on an SSD, and nothing was sent meanwhile. The AWS SDK gives up
after 30 s of silence and sends the completion again; that one waited for the first, found the upload gone and answered
`NoSuchUpload`: the client reported a failure of a file that was stored, and would send the 5 GiB again as a new version.
Found by `LargeFileScaleTest`. **Fixed** (2026-12-23): a completion at work for more than
`filemanagement.s3-api.multipart.keep-alive-seconds` (10) begins its answer and sends a line feed that often, as S3 does; a
refusal after that is an `<Error>` in the `200` (`S3KeepAlive`). `S3KeepAliveTest`. What stays: any other upload is answered
once its file is stored, so its client and the proxy wait that long ([deployment.md](deployment.md#large-uploads)).

## Found while adding retention and monitoring (2026-12-24)

### 149. A file checked out by somebody else answers 500 on the S3 surface — **S3**

`PUT` and `DELETE` through S3 of a file another person has checked out (13.4) are refused, as they should be, but as `500
InternalError`: neither `s3api/S3ExceptionHandler` nor `S3Controller.deleteOne` knows `FileLockedException`, so it falls to their last
handler. Nothing is stored or deleted. The client reads a failure of the server and sends it again - the SDKs, by themselves - and
each try writes a stack trace to the log. It also counts as a failed request for the error-rate alert (13.8).

**Fixed** (2026-12-24), as the owner chose: `409 FileCheckedOut`, a code of this server's own, in both places, and the same for a
multipart completion, whose parts are kept for another try. `AccessDenied` would have said that the key may not write there, which is
not so. `S3ApiTest.aCheckedOutFile`.

## Found while checking the access dialog by hand (2026-12-24)

### 150. A request without a parameter it needs answers 500 — **S3**

`GET /resource/folders/search` without `query` answers `500 Unexpected` and writes a stack trace: `GlobalExceptionHandler` knows a
parameter of the wrong type (`MethodArgumentTypeMismatchException`, a `400`) but not one that is missing
(`MissingServletRequestParameterException`), so it falls to the last handler - on every page, `/resource/**` and v1. No page of the
application sends such a request. A client's mistake reads as a failure of the server, and counts as one for the error-rate alert (13.8).

Fix: answer it as the wrong type is, `400 InvalidParameter` with the parameter's name.

> **Checked 2026-12-31**: so. A missing part of a form (`MissingServletRequestPartException`) does the same.
>
> **Fix**: in `GlobalExceptionHandler`, beside `typeMismatch`, one handler for `MissingServletRequestParameterException` and `MissingServletRequestPartException`: `400`, `InvalidParameter`,
> `error.invalidParameter`, the English detail `missing parameter '<name>'`. The name comes from the code, not from the caller. Three cases in a test: a page, `/resource/folders/search`, `/api/v1`. S3 has its own
> handler and is not touched.

---

## Found in security, data-integrity, performance and architecture audit (2026-12-25)

Full code-level audit covering OWASP Top 10 (2021), access control, data loss/concurrency,
performance/scalability, and architecture across the codebase as of `V3.41`.

### Security and OWASP

### 151. Hardcoded AES-256-GCM master key is the runtime default without a `prod` guard — **S1** *(OWASP A02)*

`application.properties` (line 141) sets `filemanagement.s3-api.secret-encryption-key` to a
git-committed test key (`G+TI2RYViPXVxA3AZeKU2s6tbO07T+nTpNnEPiaJmuU=`). `S3SecretCipher`
(`identity/domain/S3SecretCipher.java`, lines 33-51) accepts it with no warning and no startup
refusal on the `prod` profile, `deploy/app/.env.example` (line 43) leaves
`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY` commented out, and `deploy/app/compose.yaml` does not
require it. Because both S3 API secrets and all webhook signing/auth secrets (`WebhookSecrets`)
encrypt under this key, any production deployment that forgets to override it encrypts all stored
secrets under a public key from the repository history (extends [issue 11](#11-credentials-and-infrastructure-details-are-committed--s1)).

Fix: remove the fallback value from `application.properties`, reject the known development key at
startup whenever the `prod` profile is active, and require `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`
in `deploy/app/compose.yaml` and `.env.example`.

> **Fixed** (2026-12-27, not released). On `prod` the application refuses to start with the development key and says how to make one, for Linux and for Windows; the
> compose file stops without one. Changing the key needs nothing made again: `SecretResealer` encrypts every stored secret again at the start, from the
> development key by itself, from another with `FILEMANAGEMENT_S3_PREVIOUS_SECRET_ENCRYPTION_KEY`. The fallback stays in `application.properties` for
> development, and `ShippedSecretsWarning` says when a server is not on `prod` or has the published database password. A new column sealed under
> this key goes into `SecretResealer`. `S3SecretCipherTest`, `SecretResealerTest`, `ShippedSecretsWarningTest`.

### 152. Uploading a new file bypasses `FILE_PUBLISH` on the web and on API v1 — **S1** *(OWASP A01)*

`PermissionGroup.FILE_PUBLISH` (`REST_CHANGE_FILE_INFO_STATE`, `REST_CHANGE_STATE_FILE_DETAILS`) is
deliberately excluded from `FixedRole.USER_PERMISSIONS` so ordinary users cannot make files public.
However, `FileController.saveNewFile` (`file/web/FileController.java`, lines 230-264; only requires
`SAVE_NEW_FILE`) and `FileApi.saveNewFile` (`file/web/FileApi.java`, lines 108-137; only requires
`API_SAVE_NEW_FILE`) pass `FileService.visibilityOf(publicFile)` directly into
`FileService.createNewFileInternal` (`file/domain/FileService.java`, lines 244-290, 562), which sets
`state = 0` (`STATE_ACTIVE`, public) without checking whether the caller holds
`REST_CHANGE_FILE_INFO_STATE` / `ADMIN`. `save-file.html` (lines 109-116) also renders the
`public-file` checkbox without `sec:authorize`. Any ordinary `USER` or any V1 API key with write
access to one folder can publish files directly to `/files/public-files` and
`/files/public-download/{id}` (unauthenticated when `public-files.anonymous` is enabled, or readable
by every signed-in user outside folder grants otherwise).

> **Operational constraint — do not break live APEX public uploads:** External integrations such as
> **APEX** are currently uploading public files in production through API v1, and this workflow is
> live and required. The fix must preserve APEX's ability to publish public files with zero
> downtime.

Fix:
* **Web UI (`FileController.saveNewFile` / `FileService` / `save-file.html`):** require
  `REST_CHANGE_FILE_INFO_STATE || ADMIN` whenever `publicFile == PUBLIC` on upload, and hide the
  `public-file` checkbox in `save-file.html` with `sec:authorize`.
* **API v1 (`FileApi.saveNewFile` / `api_key`):** add an explicit opt-in capability column
  `api_key.may_publish BOOLEAN NOT NULL DEFAULT FALSE` (matching `may_give_access` in `V3.41`),
  enforce it when an API key uploads with `publicFile == PUBLIC`, and in the Flyway migration
  grandfather existing active `V1` keys (`UPDATE api_key SET may_publish = TRUE WHERE kind = 'V1'`)
  while keeping `DEFAULT FALSE` for all newly created keys so APEX continues uninterrupted on
  upgrade and administrators can untick non-publishing keys in `/api-keys`.

> **Fixed** (2026-12-26, not released) as proposed. The web form asks `REST_CHANGE_FILE_INFO_STATE`, and hides the box without it; v1 asks
> `API_PUBLISH_FILE`, which a key holds when `api_key.may_publish` is on. `V3.42` switches it on for every `V1` key there was, revoked ones
> included, so APEX and every other client go on unchanged; a new key starts without it, and a replacement takes what the old key had.
> The refusal is a `403` that says why (`PublishNotAllowedException`), and nothing is stored. `UploadVisibilityTest`,
> `MigrationTest.keysAlreadyThereMayPublish`, `ApiKeyPageTest`.

> **And a new version** (2026-12-27, not released): one of a public file was public at once, whoever sent it. It is stored unpublished now unless its sender may publish, and
> the public goes on with the version before it. An S3 key never publishes. v1 has no new-version call, so APEX is not concerned.
> `UploadVisibilityTest.aNewVersionOfAPublicFile`.

### 153. IMS confidentiality clearance can be bypassed by coordinators/publishers and leaks metadata via pooled inbox tasks — **S1** *(OWASP A01, A04)*

In `ims/document/domain/ImsControlledDocumentService.java`:
1. Coordinator/publisher mutations (`submitRevisionForReview` L1094-1161, `addApproverStep`
   L1170-1215, `replaceApproverStep` L1225-1286, `removeApproverStep` L1293-1348,
   `returnRevisionToDraft` L1423-1473, `approveRevision` L1493-1530, `generateSignedDocx`
   L1538-1610, `publishRevision` L1624-1694, `markObsolete` L1697-1724) do not check
   `scopeService.hasConfidentialityClearance` (unlike `handOverDraft` L866-869).
2. `createApprovalStepInternal` (L1772-1797) checks only that the assigned approver is enabled, not
   that they hold clearance for `doc.getConfidentiality()`.
3. `readableRevisions` (L306-316) permits reading and downloading any revision listed in
   `approvalStepRepository.readableRevisionIds` without checking `hasConfidentialityClearance`, and
   `DmsDocumentAdapter.openControlled` serves controlled files bypassing DMS folder ACLs. Thus a
   non-`ADMIN` coordinator lacking `IMS_READ_CONFIDENTIAL` / `IMS_READ_HIGHLY_CONFIDENTIAL` can
   assign themselves (or any uncleared user) as an approver and download the confidential file.
4. `sendDraftToImsCheck` (L953-967), `decideApprovalStep` (L1408-1419),
   `enqueueFinalizationForImsManagers` (L1909-1925), and `notifyManagersAndAuthor` (L1930-1940) fan
   out work tasks and notifications carrying `doc.getCode()`, `doc.getTitle()`, comments, and
   `/ims/documents/{externalId}` to all IMS managers/publishers without filtering by
   `hasConfidentialityClearance`, and `listPendingApprovalsForUser` / `listDocumentInboxItemsForUser`
   surface them in `/ims/inbox` and its Excel export.

Fix: enforce `scopeService.requireRead(..., doc.getConfidentiality(), ...)` /
`hasConfidentialityClearance` on every coordinator/publisher mutation, inside
`createApprovalStepInternal`, unconditionally at the start of `readableRevisions` and
`decideApprovalStep`/`updateDraftRevisionInternal`, and filter pooled task/notification recipients
and inbox queries by `hasConfidentialityClearance`.

> **Fixed** (2026-12-26, not released). *The severity was S2 rather than S1*: the roles as shipped give coordinators both clearances, so it took a role made by
> hand to be open. Decided by the owner: naming somebody an approver is not a clearance. Whoever is not cleared for the document is not offered
> in the pickers and is refused as an approver or a draft's new author; reads, decides, coordinates and publishes nothing of it; and gets
> neither a task nor a notification about it ([ims.md](ims.md#3-access-control--organizational-unit-visibility), with the SQL that lists the reviews in progress this would
> stop). `ImsClearanceTest`.

> **The rest of it** (2026-12-27, not released): a document returned to an author no longer cleared gives them neither its task nor its notice, and tells the managers instead; its
> publication tells cleared authors only; and whoever loses the clearance, by their role or by the role's permissions, loses the pooled tasks on what
> they may no longer read. `ImsClearanceTest`.

### 154. Non-`ADMIN` holders of `ROLES_ADMIN` or `API_KEYS_ADMIN` can escalate to full permissions and `ROOT` write access — **S1** *(OWASP A01)*

`RoleService` (`identity/domain/RoleService.java`, lines 77-130, 182-200, 255-275) blocks editing
the fixed roles directly, but `updatePermissionsOfRole`, `updateFoldersOfRole`, and `copyRole` (on
`ADMIN`) perform no subset check against the actor's own authorities or folder grants. Similarly,
`ApiKeyService.create` and `update` (`identity/domain/ApiKeyService.java`, lines 112-160, 274-301,
567-598) accept arbitrary folder IDs without checking the actor's access. Any delegated non-`ADMIN`
user given `ROLES_ADMIN` or `API_KEYS_ADMIN` can grant themselves every assignable permission and
`WRITE` access on `ROOT`, or mint an API key with `WRITE` access to any restricted folder.

Fix: restrict `ROLES_ADMIN` and `API_KEYS_ADMIN` mutations to holders of `ADMIN` only (matching
`UserService.requireAdministratorFor`, username changes, and signature administration, avoiding
fragile cross-feature subset checks across roles, folder grants, class grants, and upload policies).

> **Fixed** (2026-12-26, not released), decided by the owner on 2026-12-25 - until then this was recorded as a decision, not a defect (issue 91, and "Kept as
> decisions" above). Making and changing roles, their grants, class grants and upload policy, and making, changing, renewing, reissuing and
> switching on API keys ask for `ADMIN`. Whoever holds the pages' own permissions sees them read-only; switching a key off and revoking it
> stay with `REVOKE_API_KEY`, since they only take away. `RolePagesTest`, `ApiKeyPageTest`, `FolderClassPagesTest`, `UploadPolicyPageTest`.

> **And in the services** (2026-12-27, not released): the pages' guards alone held it. `RoleService`, `RoleClassGrantService` and `ApiKeyService` ask `RequestAuthority.requireAdministrator`
> themselves, so a new handler that forgets its guard opens nothing.

### 155. Editing a role's permissions leaves revoked authorities active in live sessions — **S1** *(OWASP A01, A07)*

`UserService.updateUserRoles` publishes `RolesChanged`, which `ActiveUserSessions.expireAfterRoleChange`
(`identity/security/ActiveUserSessions.java`, lines 44-47) uses to expire active sessions.
`RoleService.updatePermissionsOfRole` (`identity/domain/RoleService.java`, lines 182-200) publishes
no event, so signed-in holders of that role keep revoked permissions in their session-cached
`UserDetailsImpl` until logout or session timeout.

Fix: publish a role-permissions-changed event in `RoleService.updatePermissionsOfRole` and expire
active sessions for every user holding that role in `ActiveUserSessions`.

> **Fixed** (2026-12-26, not released): `RoleService.RolePermissionsRemoved`, on which `ActiveUserSessions` ends, after the commit, the sessions of whoever held the role -
> not an administrator's, who loses nothing. A permission *added* ends nobody's session. `RolePermissionSessionsTest`.

### 156. S3 pre-signed downloads lack `CSP` and `Content-Disposition: attachment`, and custom content kinds allow browser-active MIME types — **S2** *(OWASP A03, A05)*

`S3Controller.get` (`s3api/S3Controller.java`, lines 184-196) serves stored bytes on the same origin
as the web UI without `Content-Security-Policy: default-src 'none'` (the CSP filter only runs on the
browser chain, not `s3SecurityFilterChain` in `SecurityConfig.java` L393-409) and without
`Content-Disposition: attachment`. In parallel, `ContentKindService.add`
(`file/domain/ContentKindService.java`, lines 131-146) blocks browser-active extensions but checks
`mediaType` only for `type/subtype` syntax, permitting an administrator to register an unlisted
extension (such as `.svgz`, `.mhtml`, `.mht`, `.hta`) with `text/html` or `image/svg+xml`.

Fix: send `Content-Security-Policy: default-src 'none'` and `Content-Disposition: attachment` on
`S3Controller.get`, reject browser-active media types (`text/html`, `image/svg+xml`,
`application/xhtml+xml`, `*javascript*`, `text/xml`, `application/xml`) in `ContentKindService.add`,
and add `svgz`, `mht`, `mhtml`, `hta` to `ContentTypes.BROWSER_ACTIVE`.

> **Fixed** (2026-12-27, not released) as proposed. `S3ApiTest.presignedDownloads`, `ContentKindServiceTest`.

### 157. Webhook SSRF defense-in-depth gaps, default enablement, unbounded response buffering, and missing folder read checks — **S2** *(OWASP A10, A05)*

1. `application.properties` (lines 220-221) defaults `filemanagement.webhooks.enabled=true` and
   `allowed-hosts=*.hnp.local` (contradicting the comment stating webhooks are off by default).
2. `WebhookHosts.allowed` (`webhook/WebhookHosts.java`, lines 21-59) validates only the textual
   hostname without resolving DNS or blocking loopback/link-local/metadata IPs (`127.0.0.0/8`,
   `::1`, `169.254.169.254`, `fe80::/10`, `0.0.0.0`), and host entries without a port permit all
   ports (1-65535); any signed-in user can register personal notification webhooks via
   `POST /notifications/preferences`.
3. `WebhookSender.post` (`webhook/WebhookSender.java`, lines 104-110) uses unbounded
   `BodyHandlers.ofString()`, allowing a malicious or misbehaving receiver to exhaust JVM heap
   (unlike `FolderWebhookDispatcher`, which caps responses at 1 MB).
4. `FolderWebhookService` (`webhook/FolderWebhookService.java`, lines 184-285) checks folder read
   access on `createRule` (line 137) but omits it on `listAllRules`, `toggleRuleEnabled`,
   `deleteRule`, and `exportRulesExcel`.

Fix: default `webhooks.enabled=false` and `allowed-hosts=` (empty); bound response reading in
`WebhookSender` with `BodyHandlers.limiting`; resolve and reject loopback/link-local/unspecified IPs
(and restrict ports unless explicitly allow-listed); enforce folder read checks in
`FolderWebhookService.toggleRuleEnabled` and `deleteRule`.

> **Read again on 2026-12-25**: an SSRF is unlikely as it stands, since the hosts a webhook may call are a closed list (`allowed-hosts`), which the
> entry does not weigh. What is real: the response read without a bound (3) and the missing folder checks (4). Open.

> **Fixed** (2026-12-27, not released): (3) at most 64 KB of an answer is read; (4) the list, the export, switching and deleting keep to the folders the caller may read; and (2) a host that only a
> `*.domain` lets through may not lead to this server or its link's own addresses - one named by itself may, since somebody chose it. *Not
> changed*: (1) webhooks stay on with `*.hnp.local` - it is what 2.19.0 ships, and switching it off would stop those in use; the comment that said
> otherwise is put right. Ports are not limited: the host is what is allowed. `WebhookSenderTest`, `WebhookRulesTest`, `FolderWebhookIntakeTest`.

### 158. IMS form templates allow `ownerUnitId == null` write-scope bypass and `createUnit` accepts `IMS_COORDINATE` — **S2** *(OWASP A01)*

`ImsScopeService.canWrite` (`ims/core/domain/ImsScopeService.java`, lines 71-82) returns `true`
whenever `recordOrgUnitId == null`. Unlike `ImsControlledDocumentService.createInternal`,
`ImsFormTemplateService.createTemplate` (`ims/document/domain/ImsFormTemplateService.java`, lines
207-220) permits a non-`ADMIN` holding `IMS_FORM_TEMPLATE_MANAGE` (even with zero unit grants) to
create, edit, and publish org-wide templates (`ownerUnitId = null`). Separately,
`ImsSettingsController.createUnit` (`ims/core/web/ImsSettingsController.java`, line 95) omits a
method-level `@PreAuthorize` and inherits the class-level guard (`line 36`), allowing
`IMS_COORDINATE` instead of `IMS_SETTINGS_MANAGE || ADMIN` to create org units and mirrored DMS
folders.

Fix: require `ownerUnitId != null` for non-`ADMIN` users in `ImsFormTemplateService.createTemplate`,
require `ADMIN` (or explicit `IMS_COORDINATE`) in `ImsScopeService.canWrite` for `null` units, and
annotate `ImsSettingsController.createUnit` with
`@PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")`.

> **Read again on 2026-12-25**: half of it is no defect. Creating a unit with `IMS_COORDINATE` is documented and meant
> ([ims.md](ims.md), "Cross-unit scope and creation of units"). The template without a unit is real. Open.

> **Fixed** (2026-12-27, not released): a record of no unit is changed by the coordinator (or `ADMIN`) only.

### 159. `DocxTemplateEngine` does not filter external OOXML relationships, VBA macros, or duplicate ZIP entries — **S2** *(OWASP A08)*

`DocxTemplateEngine.validateArchiveSafety` (`ims/document/domain/DocxTemplateEngine.java`, lines
609-658) bounds entry count (`500`), total unpacked bytes (`25 MB`), and path traversal, and POI is
pinned to `6.0.1`. However, it does not reject `word/vbaProject.bin` (embedded VBA macros in a
renamed `.docm`), does not reject `TargetMode="External"` entries in `*.rels` (which POI preserves
during `fill()` / `stampApprovalSignatures()` and can trigger outbound HTTP/SMB NTLMv2 leaks when
opened in Word on Windows), does not track duplicate ZIP entry names in pre-validation, and lowers
`ZipSecureFile.setMinInflateRatio(0.005)` JVM-wide (line 88).

Fix: reject `word/vbaProject.bin`, `TargetMode="External"` relationships (or restrict external
targets to `https:`/`http:` hyperlinks only, never `attachedTemplate`/SMB), and duplicate ZIP entry
names inside `validateArchiveSafety`.

> **Fixed** (2026-12-27, not released): macros and a part named twice are refused in every document; a part fetched from elsewhere is refused in a *template*, when it is uploaded - a link to click is not one. An
> existing document that has one can still be signed. The ratio stays: Word's own files need it, and the size unpacked is bounded beside it. `DocxTemplateEngineTest`.

### 160. `ExcelWorkbookBuilder.guardFormula` omits `-`, leading whitespace/control chars, and headers — **S2** *(OWASP A03)*

`ExcelWorkbookBuilder.guardFormula` (`shared/util/ExcelWorkbookBuilder.java`, lines 134-143)
prefixes only values whose first character is `=`, `+`, or `@`. Values starting with `-` (e.g.
`-HYPERLINK(...)`), leading whitespace/tabs/newlines (`\t=1+1`, ` =1+1`), and header cells (lines
74-80) are not escaped across the 15+ Excel export endpoints.

Fix: guard any cell (including headers) starting with `=`, `+`, `-`, `@`, `\t`, `\r`, `\n`, or whose
first non-whitespace character is `=`, `+`, `-`, `@`.

> **Read again on 2026-12-25**: Excel does not run a text cell of an `.xlsx` as a formula, whatever it begins with; the risk is only in a sheet
> saved again as CSV and opened from there. S3 rather than S2. Open.

> **Fixed** (2026-12-27, not released): the first character that is not white space decides, headers too. A lone `-` and a negative number are left as they are. `ExcelWorkbookBuilderTest`.

### 161. Deployment and transport defaults weaken production hardening — **S2** *(OWASP A05, A07)*

Several runtime and compose defaults are unsafe if not explicitly overridden (relates to [issue 11](#11-credentials-and-infrastructure-details-are-committed--s1)):
* `application.properties`: hardcodes `spring.profiles.active=local` (line 1); sets default DB
  password `:file_management` (line 25, contradicting the comment at lines 21-22); sets default S3
  credentials `file-management` (lines 91-92); sets `filemanagement.webdav.require-https=false`
  (line 201); omits `server.servlet.session.cookie.same-site=lax`.
* `deploy/app/compose.yaml` (line 36) binds `${APP_BIND:-0.0.0.0}:8122` by default and omits
  container hardening (`no-new-privileges:true`, `cap_drop: [ALL]`); combined with
  `server.forward-headers-strategy=native` (which trusts all RFC 1918 private IPs by default), any
  internal host reaching `:8122` directly can spoof `X-Forwarded-For` (audit/lockout IPs),
  `X-Forwarded-Proto: https` (WebDAV HTTPS gate), and `X-Forwarded-Host` (generated share links).
* `deploy/app/.env.example` (line 15) uses `?sslmode=disable` for PostgreSQL.
* `SecurityConfig.java` (line 184) accepts `GET /logout` without CSRF (Logout CSRF), and
  `DataInitializer.java` (lines 254-281) does not set `mustChangePassword = true` on the generated
  bootstrap admin password; `UserService.changeOwnPassword` (lines 285-305) does not invalidate the
  user's other active sessions.

Fix: remove `spring.profiles.active=local` and default DB/S3 passwords from `application.properties`;
default `webdav.require-https=true` and `server.servlet.session.cookie.same-site=lax`; default
`APP_BIND=127.0.0.1`, restrict `server.tomcat.remoteip.internal-proxies` to the real proxy IP, and
harden `deploy/app/compose.yaml`; restrict `/logout` to `POST` with CSRF; set
`mustChangePassword = true` on the bootstrap admin account and expire sibling sessions on
`changeOwnPassword`.

> **Fixed in part** (2026-12-27, not released). Done: `same-site=lax`; signing out by `POST` with its token; the first `Admin` chooses a password at the first sign-in; changing one's own
> password ends the account's other sessions; the container runs without any of root's rights. *Left as shipped, and written down in
> [deployment.md](deployment.md#the-settings-that-must-not-stay-as-they-ship) with what to set*: the profile (`local`, the owner's choice - the start warns, the image and the
> samples set `prod`), `APP_BIND`, `webdav.require-https` and the proxy's address. Each of those, changed in the code, would cut off an
> installation that works. `AuthenticationRedirectTest`, `ForcePasswordChangeTest`.

### 162. Defense-in-depth access, redirect, and input-validation edges — **S3** *(OWASP A01, A03)*

* `AccessShareSql.REACHING` (`folder/domain/AccessShareSql.java`, lines 34-38) does not check
  `org_unit.active`, so deactivating an org unit leaves existing unit shares readable.
* `FileController.java` (line 346) and `FolderWebhookResource.java` (line 29) expose raw internal
  webhook response bodies (up to 1 MB) and exception/HTTP errors to any file reader.
* `UserController.java` (lines 394-396) ignores `@PathVariable("userId")` on `POST /users/{userId}`
  and updates `userDTO.getId()` directly.
* `ImsDocumentController.java` (line 467) and `ImsSignatureController.java` (line 108) check only
  `returnTo.startsWith("/ims")` (permits `/ims/../logout` or `/imsAnything`); `NotificationController`
  (line 77) should also reject `/\`.
* `S3AuthenticationFilter.presigned` (`s3api/S3AuthenticationFilter.java`, lines 136-158) does not
  require `host` in `X-Amz-SignedHeaders` (unlike header auth at line 128).
* `ValidationUtil.isSafeSegment` (`shared/validation/ValidationUtil.java`, lines 56-72) throws NPE
  on `null`, allows Unicode Bidi override characters (`U+202E` RLO) and C1 controls, and does not
  trim spaces before the dot when checking Windows reserved names (`CON .txt`).
* `ContentExtractionService.retryAll` (`content/ContentExtractionService.java`, lines 106-113)
  resets failed extractions globally rather than scoping to the caller's readable folders, and
  `FileContentRepository.failures()` (lines 432-444) omits `fi.search_hidden = FALSE`.

Fix: add `active = TRUE` to `AccessShareSql.REACHING`; restrict raw webhook responses/errors to
`WEBHOOKS_PAGE`; bind/compare `userId` in `UserController`; tighten `returnTo` to `^/ims(/.*)?$`
without `..` or `\`; require `host` in S3 presigned headers; harden `ValidationUtil.isSafeSegment`;
scope `retryAll` and add `fi.search_hidden = FALSE` to `failures()`.

> **Fixed** (2026-12-27, not released), all seven. Of the bidirectional marks only the overrides (`U+202D`, `U+202E`) are refused in a name: Persian needs the others, and Windows puts them there.
> `AccessShareTest`, `ReturnToTest`, `ValidationUtilTest`, `S3ApiTest`, `FolderWebhookIntakeTest`.

---

### Data integrity, data loss and concurrency

### 163. Unlocked `FileInfo` mutations allow recycle-bin resurrection, check-out lock erasure, and version-number races — **S1** *(OWASP A08)*

`deleteCompleteFileById`, `deleteRevision`, and `FileLockService` lock the row via
`FileInfoRepository.lockAndReadFolderPath` (`SELECT ... FOR UPDATE OF fi`), but
`FileService.createNewFileDetailsInternal` (L410-462), `updateFileInfoDescription` (L568-585),
`moveFile` (L596-636), `changeFileInfoState` (L638-655), and `changeFileDetailsState` (L657-675)
load `FileInfo` without `FOR UPDATE`, and `FileInfo` (`file/domain/FileInfo.java`, lines 56-168) has
neither `@Version` nor `@DynamicUpdate`. Because Hibernate emits a full-row `UPDATE file_info`:
1. A new-version upload that reads `FileInfo` before a concurrent delete commits overwrites
   `folder_id` back to the live folder, **resurrecting a binned file** while its `trash_entry` stays
   in the bin.
2. Any unlocked mutation concurrent with `FileLockService.checkOut` silently overwrites
   `checked_out_by` / `lock_token` back to `NULL`.
3. Two concurrent "new version" uploads with different extensions both pass `version == lastVersion + 1`
   and collapse into the same version number; with the same extension the loser fails with a 500
   `DataIntegrityViolationException` instead of 409.

Fix: acquire `lockAndReadFolderPath` (`FOR UPDATE OF fi`) at the start of every mutating `FileInfo`
operation (and add `@Version` + `@DynamicUpdate` on `FileInfo`).

> **Fixed** (2026-12-26, not released). *S2 rather than S1*: with the steps arranged by hand a deleted file came back from the bin and a check-out was wiped, as
> described; in forty races left to themselves no version was doubled. Every change to a file - its description, state, folder, metadata, a new
> version, by the web, v1, S3 and the drive - holds the file's row first (`FileInfoRepository.lockForChange`, `FOR NO KEY UPDATE`) and reads the
> file after it; and `FileInfo` and `FileDetails` write only the columns that changed (`@DynamicUpdate`). No `@Version`: with the row held there
> is nothing left for it to catch. `FileChangeConcurrencyTest`.

> **Read again** (2026-12-27): the fix had gaps. A read made before the lock was still in the persistence context, so what was "read after it" could be the old row
> (`ReadAfterLock` refreshes it); a new file and a new version of one name were not held against each other (`FileNameLock`: 409, not 500). Fixed.
> `FileChangeConcurrencyTest`.

### 164. `StorageSweeper` can permanently delete bytes of a slow live upload — **S1** *(OWASP A08)*

`StorageWriter.write` (`storage/StorageWriter.java`, lines 56-75) commits a `file_storage_write`
note (`REQUIRES_NEW`) before streaming bytes to storage. Under PostgreSQL `READ COMMITTED`, the
upload's `file_details` row is invisible until commit. If a large or slow upload (e.g., multi-GiB S3
transfer or lock wait) exceeds `filemanagement.storage.unfinished-after-minutes` (default 60m,
configurable down to 1m), `StorageSweeper.sweep` (`storage/StorageSweeper.java`, lines 93-132) sees
no matching `file_details` row and calls `blobStore.delete(key)`. When the upload transaction then
commits, the database permanently references deleted bytes.

Fix: track active in-flight storage keys (in-JVM active set + periodic lease/heartbeat column on
`file_storage_write`) so `StorageSweeper` never deletes a key whose writer is still alive.

> **Read again on 2026-12-25**: it takes an upload whose *bytes to the store* take longer than `unfinished-after-minutes` (60) - not one a slow client
> sends, which is received before the note is written. S2 rather than S1. Open.

> **Fixed** (2026-12-27, not released): the sweeper leaves a write that is still under way in this process, however long it takes. One application runs on one store ([target-architecture.md](target-architecture.md)); a second
> beside it would need the lease proposed. `StorageSweeperTest.leavesAWriteUnderWay`.

### 165. `StorageWriter` drops journal notes on ambiguous storage timeouts, and `FilesystemBlobStore.put` is non-atomic — **S2**

`StorageWriter.write` (`storage/StorageWriter.java`, lines 60-68) calls `journal.finish(note)` on
*every* `RuntimeException` from `blobStore.put`. If `S3BlobStore.put` / `completeMultipartUpload`
succeeds server-side but times out before the response arrives (`StorageUnavailableException`), or
if `FilesystemBlobStore.put` fails cleanup after an `IOException`, the bytes stay orphaned in
storage forever because the journal entry was deleted. In addition, `FilesystemBlobStore.put`
(`storage/FilesystemBlobStore.java`, lines 90-107) writes directly to the final path rather than a
sibling temp file + atomic `Files.move` (as `copyIn` does at lines 173-196).

Fix: clear the journal immediately only on `DuplicateResourceException` (existing key belongs to
another revision); leave the note on `StorageUnavailableException` for `StorageSweeper` to settle;
and write via temp file + atomic move in `FilesystemBlobStore.put`.

> **Fixed** (2026-12-27, not released): the note goes at once only when the store certainly holds nothing of the write; otherwise the sweeper settles it, and keeps the note while the store does not
> answer. *`FilesystemBlobStore.put` is left as it is*: the key is new and nothing refers to it before the commit, so half a file under it is never read, and
> its note removes it. `StorageWriterTest`, `StorageSweeperTest`.

### 166. Folder quota can be bypassed under concurrency and when restoring binned folders — **S2**

1. `FolderQuotaService.requireRoom` (`folder/domain/FolderQuotaService.java`, lines 48-91) sums
   current usage without locking the quota-bearing folder row; `N` concurrent uploads or moves under
   `READ COMMITTED` all pass and can exceed the quota by up to `N × quota`.
2. `FolderService.restoreFromBin` (`folder/domain/FolderService.java`, lines 539, 587) checks quota
   with `usageOf(folder)` using the folder's bin path (`/0/...`), which misses files previously
   deleted from that folder (whose `trash_entry.origin_path` holds the pre-delete path) before
   `followOrigins` moves those entries under the new quota-bearing parent.

Fix: lock the nearest quota-bearing folder (`FOR UPDATE` or `pg_advisory_xact_lock`) during quota
checks, and include binned descendants matching the folder's `origin_path` when restoring to a
different quota-bearing parent.

> **Fixed** (2026-12-27, not released): the room is asked again under a lock of the folder with the quota, after the bytes are written and before the commit; and a folder brought back counts what of it is
> still in the bin. `FolderQuotaServiceTest`, `TrashTest.aFolderRestoredUnderAQuota`.

### 167. Materialized paths (`key_path`/`path`/`class_path`) and `file_tag` drift: `UserHomeService.renameHomeOf` bug and missing `folderClassLock` — **S1**

1. **Deterministic bug:** `UserHomeService.renameHomeOf` (`folder/domain/UserHomeService.java`,
   lines 167-189) never calls `tagMirrorService.retagFilesUnder(home)`, leaving every file inside
   `Home/Profiles/{username}` permanently tagged with the old username in `file_tag`.
2. `FolderService.rename` (`folder/domain/FolderService.java`, lines 400-440) and
   `UserHomeService.renameHomeOf` do not acquire `folderClassLock.exclusive()`, so a concurrent
   `create` or `move` can slice `substr(key_path, :oldKeyLength + 1)` with a stale length and corrupt
   `key_path` across the subtree.
3. `FolderClassAssignment.run` (`folder/domain/FolderClassAssignment.java`, line 282) loads `Folder`
   *before* `FolderService.makeTemplate` (line 336) acquires `folderClassLock.shared()`, and
   `makeTemplate` never refreshes it or checks `Bin.holds(folder)`.
4. `FileService.createNewFileInternal` and `moveFile` do not take `folderClassLock.shared()`, so a
   concurrent `Trash.deleteFolder` can move the target folder to `/0/` while a new or moved file
   (even one under Legal Hold) commits into it without `FILE_DELETED` history or retention checks.

Fix: call `tagMirrorService.retagFilesUnder(home)` in `renameHomeOf`; acquire
`folderClassLock.exclusive()` in `rename` and `renameHomeOf`; refresh `Folder` and check
`!Bin.holds(folder)` after locking in `makeTemplate`; acquire `folderClassLock.shared()` in
`FileService.createNewFileInternal` and `moveFile`.

> **Fixed** (2026-12-26, not released), all four. The files of a renamed personal folder are tagged again; a rename that changes a name holds `FolderClassLock`
> exclusively and reads the folder after it (a new label alone waits for nobody); the rules applied read the folder under the lock and refuse
> one in the bin. (4) is not that lock but the target folder's own row, held once the bytes are written: a delete of the folder does not wait for
> a large upload, and an upload that finds it gone is refused, its bytes removed. `FileChangeConcurrencyTest`.
>
> *Files whose owner was renamed before this keep the old tag until their next move or rename*: nothing goes back over them.

> **Read again** (2026-12-27): deleting a folder did not hold the rows below it, so a file could still go into one of them meanwhile. `FolderRepository.lockSubtree` holds them,
> in the order of their ids, and `Folder` writes only the columns that changed. `FileChangeConcurrencyTest`.

### 168. `ON DELETE CASCADE` on `retention_rule.folder_id` can strip retention from binned files — **S2**

In `V3.37__Retention_and_legal_hold.sql` (line 21), `fk_retention_rule_folder` uses
`ON DELETE CASCADE`. If files from folder `A` are binned first and a retention rule is then added to
now-empty folder `A`, deleting and purging `A` sees zero live files, cascades the deletion of the
`retention_rule` row, and allows the next nightly `TrashPurge` to permanently delete those binned
files.

Fix: prevent deleting/purging a folder that carries a `retention_rule` (or whose `retention_rule`
still covers binned entries by `origin_path`), and replace `ON DELETE CASCADE` with `ON DELETE RESTRICT`
(or an explicit retention check in `Trash.deleteFolder` / `TrashPurge`).

> **Fixed** (2026-12-27, not released) in the purge: a folder whose rule still covers a file in the bin is not purged before it, and says so. The constraint stays: with the check there is
> nothing left for it to take. `RetentionTest.aRuleOutlivesItsFolder`.

### 169. Secondary integrity and recovery defects — **S2**

* `TrashRestore.restoreRevision` (`trash/TrashRestore.java`, lines 209-258) does not check
  `fileLockService.requireNotLockedByOther` and does not align `revision.fileName` if the parent
  `FileInfo` was renamed on an earlier restore; `Trash.deleteFolder` (lines 255-269) leaves check-out
  lock columns set on binned files.
* `StorageIntegrityService.verifyOne` (`storage/StorageIntegrityService.java`, lines 318-336) throws
  an uncaught FK violation (`fk_storage_integrity_finding_fd`) if a revision is purged from the bin
  between snapshot and hash verification, aborting the whole scrubbing run as `FAILED`.
* `LegalHolds.removeItem` (`retention/LegalHolds.java`, lines 99, 158-166) searches inside
  `items(holdId)` which has `LIMIT 500`, making older items impossible to remove (false 404) once a
  hold exceeds 500 items.
* Folded-name uniqueness (`search_name`) is enforced only in Java, while DB unique indexes constrain
  `UPPER(file_name)` / `UPPER(name)` (`V3.0`, lines 165, 224), allowing concurrent inserts of
  equivalent Persian spellings (`گزارش‌ها` vs `گزارشها`) to commit duplicates.
* `DownloadRecorder.write` (`file/domain/DownloadRecorder.java`, lines 136-157) drops an entire
  500-event batch if one row fails `batchUpdate` (no per-row fallback).

Fix: enforce lock check and filename sync in `TrashRestore.restoreRevision` and clear locks in
`Trash.deleteFolder`; re-check revision existence before recording a finding in
`StorageIntegrityService`; query `legal_hold_item` directly by `(id, hold_id)` in
`LegalHolds.removeItem`; add DB unique indexes on `(folder_id, search_name)` /
`(parent_id, search_name)` (after data cleanup); add single-row fallback in `DownloadRecorder.write`.

> **Fixed** (2026-12-27, not released), all five. Two spellings of one Persian name at once are kept apart by `FileNameLock` / `FolderClassLock.name` and not by a unique index: names that
> are doubled already would stop the migration. A restored revision whose number was taken in the meantime also failed, on its file name; found by the test and
> fixed. `TrashTest`, `RetentionTest`, `DownloadRecorderTest`.

---

### Performance and scalability

### 170. HikariCP 2-connection pool deadlock on concurrent uploads, S3 `HEAD` under read-only transaction, and IMS POI under `FOR UPDATE` — **S1** *(extends [issue 110](#110-an-upload-holds-a-database-connection-while-its-bytes-go-to-the-store--s3))*

1. Every upload (`FileService`, `S3ObjectService`, `WebDavService`) calls `StorageWriter.write`
   inside an open `@Transactional` transaction (Connection #1), and `StorageWriter` immediately
   invokes `StorageWriteJournal.begin` (`Propagation.REQUIRES_NEW`, Connection #2) while keeping
   Connection #1 checked out for the entire blob upload. With `maximum-pool-size=20`
   (`application.properties`, line 36) and 200 Tomcat threads, **20 concurrent uploads deadlock
   HikariCP** and stall all database traffic for 30s until `SQLTransientConnectionException`.
2. `FileService.toDownload` (`file/domain/FileService.java`, line 1152) runs inside the class-level
   `@Transactional(readOnly = true)` and calls `blobStore.open(key)`, which on S3 executes a
   synchronous `s3.headObject` RPC (timeout up to 15s) while holding a pooled DB connection.
3. `ImsControlledDocumentService.generateSignedDocx` (L1494-1589) acquires `SELECT ... FOR UPDATE`
   and holds both the row lock and DB transaction across blob reads, Apache POI `.docx` XML/image
   stamping, and `StorageWriter` (`REQUIRES_NEW`); `ImsFormTemplateService.submitForm` (L534-570)
   and `attachWordTemplate` (L323-336) similarly hold DB transactions across POI processing and blob
   I/O.

Fix: decouple storage I/O and POI generation from DB transactions — write journal → stream bytes to
`BlobStore` outside any transaction → commit metadata in a short transaction; move `blobStore.open()`
out of `FileService`'s read-only transaction; and run POI `.docx` rendering before acquiring row
locks/transactions in IMS.

> **The deadlock of (1) is fixed** (2026-12-26, not released); the rest is open. It was reproduced first: with a pool of six, 3 of 6 uploads at once
> failed, and 19 of 24. The notes are now written on up to four connections of their own (`JournalConnections`), so an upload takes one connection
> of the pool, never a second. `UploadsAtOnceTest`.
>
> **Still so**: an upload holds that one connection while its bytes go to the store ([issue 110](#110-an-upload-holds-a-database-connection-while-its-bytes-go-to-the-store--s3)),
> so more uploads at once than the pool has connections (20) make the others wait - for each other, not for ever; and (2) and (3) are as
> described. Moving the bytes out of the transaction is a change to every way in, to be done by itself.

> **The fix of 2026-12-26 was wrong, and is made again** (2026-12-27, not released). The notes had connections of their own, and Spring's `JdbcTemplate` kept each until the upload's transaction ended: at
> most four uploads went at once and the fifth waited for the first's bytes. They are written with plain JDBC now and the connection goes back at once
> (`UploadsAtOnceTest.aNoteDoesNotHoldItsConnection`). (2) is fixed too: a download reads its rows in a short transaction and opens the store outside it.
> **Still open**: (3), and an upload's one connection while its bytes go to the store (issue 110).

### 171. Fourteen `@Scheduled` jobs share Spring Boot's single default scheduler thread — **S2**

`SchedulingConfig` (`shared/config/SchedulingConfig.java`, lines 14-18) enables scheduling without
configuring `spring.task.scheduling.pool.size`, leaving Spring Boot's default of **1 thread** for
14 scheduled jobs (`StorageIntegrityScheduler`, `TrashPurge`, `ContentIndexer`, `ContentBackfill`,
`WebhookRuleCache`, `FileLockSweeper`, `StorageSweeper`, `S3MultipartSweeper`, `StorageSnapshotJob`,
`UploadTempFiles`, `WebDavScratchStore`, `WebhookRetention`, `DownloadRetention`, `SignInRetention`,
`ClassPathCheck`). Nightly heavy jobs (`StorageIntegrityScheduler`, `TrashPurge`) starve 1-minute
and 15-minute jobs behind them.

Fix: set `spring.task.scheduling.pool.size=4` (or configure a dedicated `ThreadPoolTaskScheduler`)
and isolate long-running nightly batch jobs from short-interval sweepers.

> **Fixed** (2026-12-26, not released): `spring.task.scheduling.pool.size=4` (`FILEMANAGEMENT_SCHEDULER_THREADS`). A job never runs beside itself; beside each other they do
> what they always could beside a request.

> (2026-12-27, not released) A stop waits up to thirty seconds for a job in the middle of its work, before the connections under it are closed.

### 172. Unauthenticated memory exhaustion and O(N²) CPU burn in `LoginAttempts` — **S1** *(OWASP A04, A07)*

`LoginAttempts.failed` (`identity/security/LoginAttempts.java`, lines 67, 86-106) inserts an entry
into `ConcurrentHashMap<String, Entry> states` for every distinct typed username. Once
`states.size() > 10_000`, `forgetExpired(now)` only removes entries older than `lockMinutes` (15m)
and never evicts unexpired entries or caps size. An unauthenticated flood of >10,000 random
usernames within 15 minutes grows `states` without bound and triggers an O(N) full-map scan on
every subsequent failed login (O(N²) CPU).

Fix: enforce a hard upper bound (bounded LRU / Caffeine cache) with periodic sweep throttling and
per-IP rate limiting.

> **Fixed** (2026-12-26, not released). At most 10,000 names are remembered: past that the ones that no longer count go, then the oldest not locked - in one pass
> for a tenth of them, not at each attempt. A name longer than any account's (150) is refused without asking the database or the directory, and
> kept by its digest. `LoginAttemptsTest`, `LoginLockoutTest`.
>
> No limit by address was added: behind the proxy one address can be a whole office.

> **Read again** (2026-12-27): the fix opened another way. A name longer than any account's was counted, for nothing paid, and five of one locked an entry that is never let go: the table filled
> with them, and a full one no longer counted anybody's. Such a name is refused and not counted, and a full table makes room among the locked ones too. `LoginAttemptsTest`, `LoginLockoutTest`.

### 173. Missing database indexes in `V3.37` and `V3.40` — **S2**

* `V3.37__Retention_and_legal_hold.sql` (lines 65-66): no non-partial index on
  `legal_hold_item (hold_id)` (existing partial unique indexes cannot satisfy `WHERE i.hold_id = :id`
  or `JOIN legal_hold_item i ON i.hold_id = h.id`), and no partial index on active holds
  (`legal_hold (id) WHERE released_at IS NULL`).
* `V3.40__Access_to_one_file_or_folder.sql` (lines 41-47): no non-partial FK indexes on
  `access_share (user_id)`, `(role_id)`, or `(org_unit_id)`, causing sequential scans during
  `ON DELETE CASCADE` on `app_user`/`role`/`org_unit` and in `AccessShareSql.REACHING`.

Fix: add migration `V3.42` creating `ix_legal_hold_item_hold (hold_id, id DESC)`,
`ix_legal_hold_active (id) WHERE released_at IS NULL`, and non-partial FK indexes on
`access_share (user_id)`, `(role_id)`, and `(org_unit_id)`.

> **Fixed** (2026-12-27, not released): `V3.45`.

### 174. N+1 query hotspots, BLOB over-fetching, unbounded loads, DOM Excel buffering, and unbounded webhook queue — **S2**

* `ImsSettingsController.orgUnits` (`ims/core/web/ImsSettingsController.java`, lines 75-82) calls
  `signatureService.listAll()` (`findAll()`), loading every user's up-to-512 KB `byte[] imageBytes`
  BLOB into heap just to display a presence map.
* `WebDavService.addVisibleFolderFiles` (`webdav/WebDavService.java`, lines 742-783) loads up to
  5,000 `FileInfo` rows without `LEFT JOIN FETCH fi.checkedOutBy`, issuing 1 SQL query per
  checked-out file during `PROPFIND`.
* `AccessReportService` (`report/access/domain/AccessReportService.java`, lines 274-553, 841, 1015)
  runs per-grant `peopleOfUnit`, `findByIdWithPermissions`, and subtree count queries (including
  nested queries inside active `RowCallbackHandler` loops), calls `AccessReviewRepository.findAllRecent()`
  loading the entire table just for `.limit(15)`, and paginates all role holders in Java memory.
* `ImsFormTemplateService.listTemplates` / `listVersions` (`ims/document/domain/ImsFormTemplateService.java`,
  lines 149-176) runs `2N+2` and `N+1` queries per listing.
* `TrashPurge` (`trash/TrashPurge.java`, lines 149-160, 202-255, 294-319) checks purge guards one
  file at a time, re-fetches skipped held rows from offset 0 in `purgeExpired`, and runs synchronous
  S3 deletes for up to 1,000 files in `afterCommit`. `DisposalList.dispose` (`retention/DisposalList.java`,
  lines 148-156) re-evaluates the full retention CTE per file in a 200-file batch.
* `ExcelWorkbookBuilder` (`shared/util/ExcelWorkbookBuilder.java`, lines 37, 105-107) builds full
  in-memory `XSSFWorkbook` DOMs into `byte[]` (and `ImsExcelExportService` has no row cap), risking
  heap spikes under concurrent exports; `FolderWebhookDispatcher` (`webhook/FolderWebhookDispatcher.java`,
  line 84) uses an unbounded `Executors.newFixedThreadPool(4)` queue (unlike
  `NotificationWebhookDispatcher`'s `ArrayBlockingQueue(1000)`).

Fix: project signature metadata without `imageBytes`; add `LEFT JOIN FETCH checkedOutBy` for WebDAV;
batch queries and push pagination to SQL in `AccessReportService`, `AccessReviewRepository`,
`ImsFormTemplateService`, `TrashPurge` (cursor pagination + async S3 purge), and `DisposalList`
(single-folder CTE); switch `ExcelWorkbookBuilder` to streaming `SXSSFWorkbook` with row caps; and
bound `FolderWebhookDispatcher`'s queue.

> **Fixed** (2026-12-27, not released): the signatures' list without their images, who holds a check-out in one statement, the last fifteen reviews and no more, the templates' versions and folders asked
> once, and an Excel file whose rows go to the disk as they are written (`SXSSFWorkbook`). *Left*: the folder webhooks' queue holds numbers only, and its rows are in the
> database; the purge and the disposal list ask file by file, at night or for one page.

---

### Architecture and maintainability

### 175. Structural drift: God classes, cross-feature dependency cycles, IMS boundary drift, and layering violations — **S3**

* **God classes:** `ImsControlledDocumentService` (2,103 lines), `AccessReportService` (1,263
  lines), `FileService` (1,219 lines), `WebDavService` (945 lines), `ImsFormTemplateService` (839
  lines), `ReportService` (751 lines).
* **Cross-feature coupling:** 17 mutual 2-node feature cycles (e.g., `file <-> folder`,
  `file <-> storage`, `file <-> trash`, `retention <-> trash`), 95 direct cross-feature repository
  imports bypassing sibling services, and `shared/` depending upward on `identity/`, `file/`, and
  `retention/`.
* **IMS extraction boundary drift (`ImsModuleBoundaryTest`):** `access/domain/AccessShareService`
  (lines 23-24) directly imports `ims.core.domain.OrgUnit` / `OrgUnitRepository` (inbound leakage
  into IMS), while `ImsControlledDocumentService` directly imports `notification`, `task`, and
  `audit` outside `ims/adapter/`.
* **Convention violations (`AGENTS.md`):** `FileDownloadController` (L49) and `WebhookController`
  (L46-47) inject repositories directly; `S3ObjectService.head()` / `revision()` (L367, L394) return
  raw `FileDetails` entities to `S3Controller`; 6 services inject `EntityManager` directly; and
  Java 25 virtual threads (`spring.threads.virtual.enabled=true`) are not yet evaluated for
  I/O-heavy Tomcat/webhook/import paths (`UserExcelService.importUsers` still runs synchronously on
  the HTTP thread).

Fix: split the largest services by responsibility (e.g., document lifecycle / approval / stamping /
inbox; file command vs. query; per-report query services); promote `OrgUnit` to `identity/` (or a
host port) and add automated architecture boundary checks across all features; route controllers
through services and return DTOs from `S3ObjectService`; evaluate virtual threads and background job
execution for large user Excel imports.

> **Open on purpose** (2026-12-27): it is a rebuilding of the packages that changes nothing a user or a client sees, and does not belong in the same release as these fixes.

> **Measured again 2026-12-31**: `ImsControlledDocumentService` 2,201 lines, `FileService` 1,367, `AccessReportService` 1,258, `WebDavService` 968,
> `ImsFormTemplateService` 854, `ReportService` 753.
>
> **Plan**, a pull request each, no behaviour changed, and none while a release waits:
>
> 1. `ImsControlledDocumentService`: the signed copy out first (issue 198 takes it apart anyway), then approval, then the inbox.
> 2. `FileService`: its reading (`downloadFile`, the pages, the searches) from its writing.
> 3. `OrgUnit` from `ims` to `identity`, which `AccessShareService` already uses; `ImsModuleBoundaryTest` then covers `access` too.
> 4. `S3ObjectService.head` / `revision` answer a record, not `FileDetails`; the two controllers lose their repositories.
> 5. A rule for each boundary once it holds, so that it stays.

---

## Found while exporting folders as ZIP (2026-12-26)

### 176. The downloads report leaves out the network drive — **S3**

`ReportService.CHANNELS` (`report/ReportService.java`) is a list written by hand, and `DAV` - the channel `WebDavService` records - was never added
to it: downloads over the drive are in the downloads log and not in the report's counts by channel. (`ARCHIVE`, the channel of the ZIP, was added
with it.)

Fix: read the channels from `DownloadChannel`, with the label of each in `messages.properties`, and a test that every one has it.

> **Fixed** (2026-12-27, not released): the channels are read from `DownloadChannel`. `ReportUnitTest.everyChannelHasAName`.

## Found in the owner's review of the folder ZIP (2026-12-26)

Six things the owner found in the export added the same day. Read against the code, five are so.

### 177. A cancelled ZIP download is counted as a server error — **not so**

The proposal: a client that goes away is answered with an error, and the error-rate check counts it. It is not: Spring wraps the response, a broken connection comes back
as `AsyncRequestNotUsableException`, and `FolderArchiveResponder` ends quietly on it. Seen over a real connection with a receiver that goes away
(`FolderArchiveTransferTest`). Nothing changed.

### 178. A folder renamed while its ZIP is prepared — **S2**

The folder and what is below it were read by two statements, and a rename between them shifted every path in the ZIP, or failed.

> **Fixed** (2026-12-27, not released): one moment of the database for all of it (`REPEATABLE READ`), and a path that does not begin with the folder's is refused, never cut.

### 179. The ZIP held controlled documents that are not published yet — **S2**

A file the folder's own lists leave out (`search_hidden`: a draft of the IMS) was in the ZIP of whoever reads the folder.

> **Fixed** (2026-12-27, not released): it is not in it, and is not called missing. `FolderArchiveTest.whatTheFolderDoesNotShow`.

### 180. No bound on the ZIPs sent at once, and a search made for nothing — **S2**

Two for each person, and no limit for all: enough people held every thread the pages are served with. And whoever reads the whole folder was asked all the same whether something is left out.

> **Fixed** (2026-12-27, not released): sixteen for the server (`FILEMANAGEMENT_FOLDER_ARCHIVE_MAX_CONCURRENT`), `429` with `Retry-After` beyond; the second statement only when something may be
> left out. The `OR` in the statement stays - it is the project's one rule for "readable or given", and fast enough at the bound of 5,000 files.

### 181. The newest of every format is in it, not of the last version only — **S3**

> **As decided**: a file of version 2 in PDF and version 1 in Word gives both, as S3 does. [api-v1.md](api-v1.md#a-folder-as-one-zip) says so.

### 182. Names in the ZIP, and small things — **S3**

> **Fixed** (2026-12-27, not released): a name Windows keeps for a device, or that ends in a dot or a space, is changed; a file named as a folder beside it gets a number; `_INCOMPLETE.txt` is kept free only when
> it is written; `Profiles` is not exported, nor offered; a size limit of nothing stops the start; the path is logged without control characters; and the answer carries
> a content security policy. `FolderArchiveTest`.

## Review of publication, recovery and load (2026-12-30)

**Status updated 2026-12-30** (originally opened at `d7832f7`). The numbers below continue the
catalogue. Priority is the proposed order of work. **P0** means check before release or the next
affected operation, **P1** the next correctness and reliability work, and **P2** the next capacity
and operations work. Severity uses the legend at the top. A follow-up names the earlier issue so
its completed work stays distinguishable from the part still at risk.

These are source findings. A *conditional* entry describes the circumstances to verify in an
isolated test. No production incident, actual disclosure, lost object or measured throughput is
inferred. Java paths below start at `src/main/java/com/hnp/filemanagement/`. Line numbers refer
to the reviewed commit. The tests proposed below are acceptance criteria for future fixes.

| Priority | Issues | Status | Decision |
| --- | --- | --- | --- |
| P0 | 183–184 | **Fixed** (2026-12-30) | Publication of v1 extra formats enforced; search/query/filter logging masked and production log level defaults to `info`. |
| P0 | 185–187 | **Fixed** (2026-12-30) | Revision restore checks origin holds/rules; folder move/restore/reclassification include separately binned origins; folder purge preserves class-only and ancestor-scoped class rules for surviving bin entries. |
| P0 | 188 | **Fixed** (2026-12-30) | `S3PartsBody` streams per-part lengths and MD5 digests while keeping memory bounded and allowing short reads; `S3MultipartService.complete` verifies full completion and aggregate size before committing, rolling back damaged writes and keeping the upload open for repair. |
| P0 | 189 | **Doc fixed** / Open | `docs/backup.md` corrected for master encryption key scope; the plan (a purge that waits, a restore proven and watched) is written, not built. |
| P1 | 190–194, 204 | Open, checked and planned 2026-12-31 | Reconcile physical deletion, concurrent writes, administrator changes and revision identity. 191 is S2. |
| P1 | 195–197 | **Fixed** (2026-12-30) | `V3.46` + unified length contract enforced; format retry version bug & NPE fixed; production deployment/backup docs aligned with contract tests. |
| P2 | 198–203 | Open, checked and planned 2026-12-31 (199 is S3) | Bound work and memory, measure integrity coverage and make audit gaps visible. |

### 183. An additional format of version one inherits publication — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `FileService.newFileDetails` now takes an explicit
> `initialCreation` flag (`true` only from `createNewFileInternal`, `false` from
> `persistNewVersionRow`). Every subsequent format (including on version 1) and new version of a
> public file requires publish authority (`REST_CHANGE_FILE_INFO_STATE`,
> `REST_CHANGE_STATE_FILE_DETAILS`, `API_PUBLISH_FILE`, or `ADMIN`) before being published;
> otherwise the new revision is stored unpublished while previously published revisions stay
> public. The APEX initial-upload contract (`API_PUBLISH_FILE` / `api_key.may_publish`) is
> preserved. `UploadVisibilityTest`.

**What happens.** The fix for issue 152 distinguishes initial publication from subsequent uploads
by `version > 1` in `file/domain/FileService.java:602-607`. An additional format of the first
version is also numbered one (`createNewFormatFileDetails`, lines 496–525). Its row is therefore
active even when its author cannot publish. If the parent is public, both state checks in
`file/persistence/FileDetailsRepository.java:33-40` pass. The audience depends on the public
files setting. `UploadVisibilityTest.aNewVersionOfAPublicFile` covers versions two and three.

**Fix.** Pass the operation explicitly. Only initial creation should use the already authorised
publication decision. Apply the publication policy to every subsequent format and version,
including version one. Preserve the existing APEX creation contract. Review existing public
formats against their history before changing any visibility in bulk.

**Verify.** Extend the visibility tests across initial upload, additional format and new version,
with and without publishing permission. Assert the stored state, public listing and download,
including continued availability of the previously approved format.

### 184. Search text is persisted in application logs — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `logback-spring.xml` now reads `filemanagement.log.level`
> (`FILEMANAGEMENT_LOG_LEVEL`, default `info`) instead of hardcoding `debug`.
> `GlobalGeneralLogging.MASKED_PARAMETERS` masks `search`, `query`, and `filter`
> case-insensitively alongside existing parameters, and handler `detail(...)` lines in
> `FileController`, `UserController`, `FolderResource`, `FileTreeResource`, and `S3Controller`
> no longer echo raw search/query strings. `GlobalGeneralLoggingTest`, `SearchLoggingTest`.

**What happens.** `src/main/resources/logback-spring.xml:40-45` sets the application package to
DEBUG. `shared/web/GlobalGeneralLogging.java:51-58,75-116` masks selected parameters but omits
`search` and `query`. The detail message also includes raw text independently of URL masking.
See `identity/web/UserController.java:92,502`, `file/web/FileController.java:129,336,436`,
`folder/web/FolderResource.java:139` and `folder/web/FileTreeResource.java:70`. A person's name,
identifier or document search can persist in console output, rolling logs and their backups.
This is a separate data path from the form validation fixed in issue 92.

**Fix.** Set an explicit production log level. Record route templates, operation, necessary IDs
and result counts. Omit free text in both path and detail logging, including error paths. Review
access and retention for existing copies. See [OWASP logging guidance](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#data-to-exclude).

**Verify.** Capture DEBUG output in tests of normal search, Excel export and rejected searches
using synthetic markers. Assert neither plain nor URL-encoded markers occur in any log event.

### 185. Restoring a single revision can leave the protection of its origin — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `RetentionProtection.requireRevisionMayMoveTo` compares the
> binned revision's origin path (active folder holds and unexpired retention rules evaluated at that
> revision's creation time) against the locked destination path of its live parent file, called in
> `TrashRestore.restoreRevision` before quota, renumbering, or reattachment. Refusal leaves the bin
> entry, bytes, and history untouched. `RetentionTest.restoringABinnedRevisionPreservesOriginProtection`.

**Conditional.** A revision is in the bin, its live file has moved, and a hold or rule now covers
the original folder. `trash/TrashRestore.java:185` compares protection for a whole file. The
revision branch at lines 221–276 checks the current file, access, checkout, quota and number,
then reattaches the revision without comparing protection. Removing the bin entry removes the
origin used by `retention/RetentionSql.java:21-26`. The restored revision could become deletable
earlier than [the retention contract](access.md#retention-and-legal-hold) permits.

**Fix.** Before renumbering or reattaching, compare the effective original protections and the
locked destination for that revision and its creation time. Preserve each applicable hold and
the longest unexpired retention. Leave the bin entry intact on refusal.

**Verify.** Extend `RetentionTest.aRevisionInTheBin` with a moved parent file and a late folder
hold, then a late rule. Check refusal outside the hold or under a shorter rule, success under
adequate protection, and unchanged bytes, quota and history on refusal.

### 186. Moving or reclassifying a folder can shorten retention for earlier deletions — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `RetentionProtection.requireTreeMayMoveTo` (used by folder
> move and folder restore) and `RetentionProtection.requireClassMayBecome` now include separately
> binned entries whose origin path is rewritten or covered by the changed folder, comparing before
> and after rules/holds at each revision's timestamp without double-counting. `RetentionRules`
> also takes `FolderClassLock.exclusive()` so rule edits serialize cleanly with moves, restores,
> and class changes. `RetentionTest.movingRestoringOrReclassifyingEmptySubtreeProtectsBinnedOrigins`.

**Conditional.** A folder contains only files already deleted separately. A time rule now applies
through an ancestor or class. `retention/RetentionProtection.java:165-209` tests the revisions
physically joined to folders in the subtree. Separately binned revisions are under `/0/`.
A move can then rewrite their `origin_path` through `folder/domain/FolderService.java:605-615`
and `trash/TrashEntryRepository.java:53-57`. A class change can change the matching ancestors
even with the same path. A later purge can see a shorter term. The quota calculation in issue
166 already recognises that separately binned bytes belong to the origin.

**Fix.** Include affected bin origins in the before/after comparison for moves, folder restores
and class changes. Use each affected revision's timestamp. Serialise the comparison with the
origin rewrite and rule changes. Avoid counting a revision twice.

**Verify.** Start with an otherwise empty subtree and a still-protected bin entry. Move the
subtree, restore it elsewhere and change its class in separate tests. A reduction must fail
without changing paths. Equivalent protection and expired terms must still allow the operation.

### 187. Purging a class-bearing folder can remove the basis of a class rule — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `TrashPurgeGuard` now exposes
> `reasonFolderEntryCannotBePurged`, implemented by `RetentionPurgeGuard` via
> `RetentionProtection.reasonFolderPurgeWouldDropProtection` and `RetentionSql.coversExcluding`.
> Before purging a binned folder, `TrashPurge` acquires `FolderClassLock.shared()` and verifies
> that removing all folders in the entry will not drop an active folder legal hold or shorten an
> unexpired folder-scoped, class-only, or ancestor-scoped class rule for any surviving bin entry
> (releasing once expired or when a surviving ancestor preserves the term).
> `RetentionTest.classBearingFolderCannotBePurgedWhileSurvivingBinEntriesDependOnIt`.

**Conditional, follow-up to 168.** A file was binned separately before a class-only rule was
introduced. Its now-empty folder carries the matching class. The purge guard in
`trash/TrashPurge.java:244-249` uses `trash/TrashEntryRepository.java:64-73`, which joins
`folder.id = retention_rule.folder_id`. A class-only rule has no folder ID. Purging that folder
can remove the only class evidence used by `retention/RetentionSql.java:44-47`. The origin
foreign key becomes null on deletion ([schema](schema.md#trash_entry)). A later purge may find
the file unprotected even though the rule still exists.

**Fix.** Before physically removing any folder in the tree, evaluate surviving bin entries
against the classes that would disappear, including rules scoped to a surviving ancestor.
Defer removal while needed or persist sufficient evidence to enforce the remaining term.

**Verify.** Extend the issue 168 test with a class-only rule and a class scoped to an ancestor.
Exercise manual and scheduled purge, including release after expiry and a second matching
ancestor that preserves the term.

### 188. Completion trusts the recorded multipart checksums after staging — **S1** · **P0**

> **Fixed** (2026-12-30, not released): `S3PartsBody` now verifies each staged part's actual byte
> count and MD5 digest while streaming with O(1) memory, rejecting truncation, overshoot, or
> same-length corruption with `InvalidPart` while still permitting short reads for content-type
> header inspection. `S3MultipartService.complete` requires full streaming verification of every
> expected part and matching stored aggregate size before removing the upload row; failures roll
> back the revision, clean up partial storage bytes (`FilesystemBlobStore` / `S3BlobStore` /
> `StorageWriter` journal), and keep the upload open so replacing the damaged part completes with
> the exact original bytes. `S3PartsBodyTest`, `S3MultipartTest`.

**Conditional on staging damage.** `s3api/S3MultipartService.java:196-215,264-288` records a
part's size and digest on receipt. Completion compares supplied tags with database values and
checks that the files exist. `s3api/S3PartsBody.java:57-88` streams the paths without checking
the staged bytes against those values. `file/domain/FileService.java:1324-1329` adopts a
different stored size after a warning. A truncated part, or a same-length change that leaves
the type recognisable, can become a successful revision whose new checksum describes the
damaged bytes. Subsequent scrubbing would agree with that new checksum.

**Fix.** Verify actual per-part lengths and digests while streaming the complete body to
storage. Require all expected parts to finish and the aggregate size to match before committing.
On disagreement roll back the revision, keep the upload available for repair and use the write
journal to clean up incomplete output. Keep memory bounded and allow short reads for type checks.

**Verify.** In a test storage root, simulate truncation and same-length corruption between
receipt and completion. Neither should publish a revision. Replacing the affected part must
allow completion with exactly the original bytes. Include a large valid upload.

### 189. A successful live backup can still miss a referenced object — **S1** · **P0**

> **Code half fixed and documentation updated** (2027-01-01, not released): `V3.47__Storage_removal.sql`
> + `BlobRemovals` / `BlobRemovalWorker` defer physical deletion of purged objects/directories for
> `filemanagement.storage.remove-after-hours` (default `24` hours) so a live backup captured within
> that window always retains every object referenced by the database dump. `BackupCheck` now watches
> for `RESTORE-VERIFIED` markers in completed backup sets (`filemanagement.monitoring.restore-max-age-days`,
> default `35`, `0` disables) and exports `backup.restore.age.seconds`. `docs/backup.md` documents the
> backup capture window, isolated drill switches, and `RESTORE-VERIFIED` workflow (plus earlier
> 2026-12-30 encryption-key corrections). Operational restore drill remains the operators' step.
> `BlobRemovalTest`, `SystemChecksTest.backupRestoreVerified`.

**Conditional, already cautioned in [backup.md](backup.md).** The dump precedes the file
archive or S3 sync. Purging an object between them can leave a valid dump and individually
valid archives with a missing revision. `monitoring/check/BackupCheck.java:62-81` reports
freshness. A recent manifest cannot establish cross-store consistency. Recovery also depends
on retaining the right generation of the master key for the encrypted columns listed in
`identity/domain/SecretResealer.java:27-35`, including webhook and notification settings even
where the S3 API is unused.

**Checked 2026-12-31.** The window is real, and its only cause inside the application is the purge: a delete goes to the bin and
removes nothing, and the sweeper removes only what no revision ever claimed. So a purge that waits before it removes
bytes closes the window without stopping anything.

**Fix.**

1. **In the code, with issue 190**: a purge removes bytes only `filemanagement.storage.remove-after-hours` after it
   commits (24 by default). A set whose files are captured within that time of its dump then holds every object the dump
   names. The script keeps its order: the database first, the files after.
2. **The restore is proven by the application itself**: on the drill instance, a full integrity scan
   (`/reports/integrity`) reads every revision and must end with nothing missing, nothing mismatched, and the revisions
   without a checksum counted. The drill runs with `FILEMANAGEMENT_WEBHOOKS_ENABLED=false`,
   `FILEMANAGEMENT_TRASH_RETENTION_DAYS=0` and `FILEMANAGEMENT_STORAGE_SWEEP_ENABLED=false`, and with the network closed
   to every receiver.
3. **The last proven restore is watched**: after a drill the operator writes an empty `RESTORE-VERIFIED` file into the
   set's directory. `BackupCheck` reads the newest one as it reads `SHA256SUMS`, and warns when it is older than
   `filemanagement.monitoring.restore-max-age-days` (35, for the monthly drill; 0 does not watch it).
4. `docs/backup.md`: the limit of point 1 (the capture ends within `remove-after-hours`), the switches of point 2 in
   §7, the marker in §8. The key generations stay as §7 says.

**Until the code is there**: the backup runs at 01:00, the purge at 03:30; a capture that takes longer than that runs with
`FILEMANAGEMENT_TRASH_RETENTION_DAYS=0`, and nobody purges by hand meanwhile.

**Verify.** Restore into an isolated database and storage prefix with outbound integrations off.
Reconcile every referenced key, byte count and available checksum, count missing checksums,
check that settings open without printing them and record recovery time. Include a purge during
capture in a drill. A missing object must fail verification even with valid archive hashes. In the tests: a purge between the dump and the capture leaves the object in place.

### 190. Physical deletion has no durable retry after purge commits — **S2** · **P1**

> **Fixed** (2027-01-01, not released): `V3.47__Storage_removal.sql` adds the durable `storage_removal`
> queue (`BlobRemovals`, `BlobRemovalWorker`, `RemovalCheck`). `TrashPurge` enqueues `OBJECT` and
> `DIRECTORY` removals inside the purge transaction (so rollbacks leave no row, and committed purges
> survive crashes and outages) with `due_at` offset by `filemanagement.storage.remove-after-hours`
> (default `24`, `0` for immediate eligibility). `BlobRemovalWorker` runs outside DB transactions
> every minute in batches of 100, verifies rows are no longer referenced before touching storage,
> stops immediately on `StorageUnavailableException`, completes idempotently on
> `ResourceNotFoundException`, and retries other failures with backoff (`1m, 5m, 30m, 2h, 6h`).
> `RemovalCheck` (`removal`) reports pending count (`storage.removal.pending`) and warns when any
> row is >24h past `due_at`. `BlobRemovalTest`, `MonitoringTest`, `TrashPurgeBytesTest`.

**What happens.** `trash/TrashPurge.java:216-236,315-346` removes the database entries and
schedules deletion of keys and directories in an in-memory `afterCommit` callback. A crash
after commit can lose the work altogether. A storage exception leaves a log message and the
bytes behind. Normal browsing loses the reference, but storage usage and erasure records can
disagree. `storage/StorageSweeper.java:100-140` settles unfinished writes only.

**Checked 2026-12-31.** As described. A failure is one `ERROR` line that says "remove it by hand", and nothing reads it.
`file_details.storage_key` has no index, so whether a key is still referenced is asked by the row's id, not by the key.

**Fix.**

1. **A table, in the next migration**: `storage_removal` (`id`, `kind` `OBJECT` / `DIRECTORY`, `address`,
   `file_info_id`, `file_details_id` null for a directory, `trash_entry_id`, `requested_at`, `due_at`, `attempts`,
   `last_error`), with an index on `due_at`. No foreign keys: the rows it names are gone.
2. **`TrashPurge.removeAfterCommit` writes rows instead of deleting**: a `BlobRemovals.request(...)` in the purge's own
   transaction and connection (never `JournalConnections`), `due_at` = now + `filemanagement.storage.remove-after-hours`
   (24; 0 for at once). A purge rolled back leaves no row.
3. **A worker** `BlobRemovalWorker`, each minute, 100 rows at a time, oldest `due_at` first, with no transaction open while
   the store answers. For each row: if `file_details` still has `file_details_id` (for a directory, `file_info` still has
   `file_info_id`), it removes nothing, logs an `ERROR` and keeps the row; otherwise `delete` / `deleteDirectory`. Success and
   `ResourceNotFoundException` both delete the row, so two instances or a repeat do no harm. `StorageUnavailableException`
   ends the round. Any other failure counts an attempt and waits 1 min, 5 min, 30 min, 2 h, then 6 h.
   `last_error` is the exception's class, never a path a person wrote.
4. **A `SystemCheck`** `removal`: a warning when a row is more than 24 h past its `due_at`; the rows waiting as a measure.
   The title is `monitoring.check.removal`, and `docs/monitoring.md` names it.
5. **Documents**: the "Purge from the bin" row and "Deletes are not deferred" in `docs/arch.md`; in `docs/backup.md` how long
   erased bytes live on (the wait, the bucket's non-current versions for 30 days, the backups).

Tests that expect the bytes gone after a purge set the wait to 0 and call the worker.

**Verify.** Interrupt processing after commit, restart with the store unavailable, then recover.
Check eventual removal, safe replay, no removal on rollback and survival of unrelated keys. A row whose file is still there removes nothing. A purge of a file and of one of its revisions leaves other files alone.

### 191. The folder used at upload completion may have moved — **S2** · **P1**

> **Fixed** (2027-01-01, not released): `FileService.store` records `folder.path` and `folder.classPath`
> before `storageWriter.write(...)`, acquires `FOR SHARE` via `holdLiveFolder`, refreshes the managed
> `Folder` (and its loaded `FolderClass`) from PostgreSQL, re-checks `requireHoldsFiles`, and when
> `path` or `classPath` changed re-checks write access and re-derives mirrored tags (`tagMirrorService.retag`)
> for new files. `FolderQuotaService.requireStillRoom` refreshes all ancestor folders before and after
> acquiring quota advisory locks so moved-under or concurrently lowered quotas are enforced.
> `FileService.moveFile` and `TrashRestore` hold `FolderClassLock.shared()` before row locks.
> `UploadMoveConcurrencyTest`.

**Conditional, follow-up to 166–167.** In `file/domain/FileService.java:282-339,834-840,1315-1335`
the folder, access decision, tags and initial quota check precede storage I/O. The final
`holdLiveFolder` reads a locked path but only checks whether it is in the bin. A concurrent
move to another live parent can finish in the meantime. `FolderQuotaService.java:90-110,142-147`
then uses the previously loaded folder path to select quota ancestors. The upload can be
charged against the wrong limits or retain old tags. The file restore branch also reads a
destination before locking and discards a changed live path (`trash/TrashRestore.java:170-193`).

**Checked 2026-12-31.** Real, but **S2, not S1**: no byte and no row is lost. What is left wrong is the quota counted, the tags,
and a file in a folder its uploader may no longer write to. The window is the time the bytes take to be stored.
`FileService.moveFile` has the same gap for its target.

**Fix.**

1. **In `FileService.store`**: keep the folder's `path` and `class_path` as strings before `storageWriter.write`. After it,
   `holdLiveFolder` holds the row (`FOR SHARE`, which waits for a move and for a class change, since both rewrite this row) and then
   `entityManager.refresh(folder)` reads it as committed.
2. **When either string changed**, ask again with the folder as it is now: `requireHoldsFiles` (its class may take no
   files), `requireWriteAccess(accessFor(principalId), folder)` unless the upload is a module's (`...Managed`), and
   `tagMirrorService.retag(fileInfo)` for a new file, which the move could not see. A refusal rolls back, and
   `StorageWriter` removes the bytes. Nothing changed: nothing more is asked.
3. **The quota**: `FolderQuotaService.requireStillRoom` works from the refreshed path, and refreshes each quota folder
   after `hold(...)`, so a quota changed meanwhile counts too.
4. **The metadata form is not asked again**: a document that no longer fits is stored and listed as a defect, as S3's
   is. Refusing gigabytes already sent for that is worse.
5. **`moveFile`, and the restore of a file or a revision**, take `FolderClassLock.shared()` first (issue 193). A folder's
   move holds it exclusively, so the target cannot change under them.

An upload does **not** take the class lock at the end: it holds a name or a file's row by then, and the order is the class
lock first ([arch.md](arch.md)). Taken before the bytes, every folder's move would wait for the slowest upload.

**Verify.** Pause a test writer after the first check, commit a move under a different quota and
resume. Check either clean rollback including bytes or correct destination accounting and tags.
Exercise a concurrent restore into a moving folder too. A class changed to a container during the upload refuses it and leaves no bytes.

### 192. Two account changes can leave no enabled administrator — **S1** · **P1**

> **Fixed** (2027-01-01, not released): `RoleRepository.lockAdminRole()` locks the fixed `ADMIN` role
> row (`FOR NO KEY UPDATE`) as the first statement of `UserService.updateUserRoles` and
> `UserService.changeEnabled`, serialising concurrent disables, demotions, and caller-privilege checks
> so at least one enabled administrator always remains. Emergency recovery SQL added to
> `docs/deployment.md`. `AdministratorConcurrencyTest`.

**Conditional, follow-up to 91.** `identity/domain/UserService.java:238-267,334-356,505-510`
checks for another enabled administrator before removing a role or disabling an account.
`identity/persistence/UserRepository.java:115-119` counts other holders. Two concurrent changes
to different accounts can each count the other before either commits. Each operation passes
the single-request guard. This could leave the installation without an enabled administrator.

**Checked 2026-12-31.** As described, and no start repairs it: `DataInitializer.seedAdministrator` makes an `Admin` only when
no account has that name. `updateUserRoles` and `changeEnabled` are the only two ways; the import from Excel only
creates accounts.

**Fix.**

1. **A lock on the role's row**, in `RoleRepository`:
   `SELECT id FROM role WHERE upper(role_name) = 'ADMIN' FOR NO KEY UPDATE`. It waits for another of the same and holds up
   no insert into `user_role`, whose foreign key takes only `KEY SHARE`.
2. **The first statement** of `UserService.updateUserRoles` and of `UserService.changeEnabled`, before the account is
   read. Everything asked after it - who holds ADMIN, who is enabled, whether the caller is still an administrator - is then as
   the change before it committed. Always taken, whatever the account: these are rare, short changes, and one order
   cannot deadlock.
3. A new way to disable an account or to take ADMIN away takes the same lock; say so in `CLAUDE.md` beside issue 91.
4. **The way back**, in `docs/deployment.md`: the `UPDATE app_user SET enabled = 1` and the `INSERT INTO user_role` for a named account, for an
   installation already without an administrator. No migration.

**Verify.** Extend `AdministratorAccountTest` with two independent committed transactions.
Cover two disables, two demotions and one of each. At least one enabled administrator must
remain, and only committed changes should appear in history. An administrator demoted by the first change cannot finish the second.

### 193. A new retention decision can race with the final purge check — **S1** · **P1**

> **Fixed** (2027-01-01, not released): `FolderClassLock` now serialises all retention/hold decisions
> against purges, restores, and file moves in one canonical lock order (`FolderClassLock` first, then
> row locks): `TrashPurge.purge` and `purgeExpired` acquire `shared()` before `entries.findForUpdate`;
> `LegalHolds.holdFolder` and `holdFile` acquire `exclusive()` before `requireStanding`; `TrashRestore.restore`
> reads `TrashKind` via `findKindById` without locking and acquires `exclusive()` (`FOLDER`) or `shared()`
> (`FILE`/`REVISION`) before `findForUpdate`; `FileService.moveFile` acquires `shared()` before
> `lockForChange`. `RetentionPurgeConcurrencyTest`.

**Conditional.** `trash/TrashPurge.java:116-121,160-162,191-219,251-270` locks the trash row
and asks the guards before deleting. `retention/LegalHolds.java:134-157` locks the hold being
edited, and `retention/RetentionRules.java:106-135` modifies rule rows. Neither shares a
decision lock with purge. A rule or hold on a live origin can commit after the last guard read
but before the deletion commits. Under [READ COMMITTED](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-READ-COMMITTED)
an earlier read does not protect the decision against that later write.

**Checked 2026-12-31.** **Half closed by the fix of 187**: `RetentionRules` holds `FolderClassLock` exclusively, and the purge of a
**folder** holds it shared, so a rule cannot come between them. Still open: a rule against the purge of a **file** or a
**revision**, and a legal hold (`LegalHolds.holdFolder`, `holdFile`) against every purge. `FileService.moveFile` asks its retention
without the lock too, so a rule made meanwhile can miss the file.

**Fix.** One lock for all of it, `FolderClassLock`, which the rules, the moves and the class changes already hold exclusively:

1. **`TrashPurge`**: `folderClassLock.shared()` before `entries.findForUpdate`, for every kind, in `purge` and in each
   transaction of `purgeExpired`; the call at line 206 goes. The guards are asked after it, so they see every rule and
   hold committed before.
2. **`LegalHolds.holdFolder` and `holdFile`**: `folderClassLock.exclusive()` first, before `requireStanding`. `place` names
   nothing yet, and `removeItem` and `release` only loosen, so they take nothing.
3. **`TrashRestore.restore`**: the entry's kind read without a lock, then `exclusive()` for a folder and `shared()`
   for a file or a revision, then the entry's row. Never shared first and exclusive later in one transaction: two of those wait
   for each other. This is issue 204 as well.
4. **`FileService.moveFile`**: `folderClassLock.shared()` before `lockForChange`.
5. **A delete to the bin needs nothing**: it removes no byte, and `RetentionPurgeGuard` asks again at the purge, by the
   origin. A disposal is such a delete (`DisposalList`).

A lock is held until the commit, never while bytes are removed (issue 190). While one large folder is purged, a hold or a move
waits for it, as moves do today. The outcome when the purge comes first: the hold stands on the folder, the entry is gone, and
the history has its `FILE_PURGED` before the hold. Say so in `docs/access.md`. No migration.

**Verify.** Coordinate two transactions at the guard boundary. A protection committed first
must preserve the row and its bytes. The reverse order must have an explicit, auditable
outcome. Cover both manual and nightly purge. The same for a file's and for a revision's entry, with a hold on the folder and a hold on the live file.

### 194. A format can take its reference and metadata from different revisions — **S2** · **P1**

> **Fixed** (2027-01-01, not released): `FileDetailsRepository.findByIdAndFileInfoId` verifies the
> format reference revision belongs to the target file before metadata inheritance or any write in
> `FileService.createNewFileDetailsInternal`; new formats inherit metadata from the selected reference
> revision while new versions continue inheriting from `newestRevisionOf(fileInfo)`.
> `FileController.createFileDetailsPage` validates `(fileDetailsId, version)` against the target file
> and pre-fills the format form from `fileMetadataService.ofRevision(fileDetailsId, principalId)`.
> `FormatMetadataInheritanceTest`.

**What happens.** `file/domain/FileService.java:460-464,496-525,617-619` inherits metadata from
the newest revision when no document is supplied, even for an additional format of an older
version. It checks the reference revision by name and version without checking its parent
file ID. File titles are only unique within a folder. The form also starts from current file
metadata (`file/web/FileController.java:511-527`). This can associate a historical format with
a newer document's fields or accept an unrelated same-named reference.

**Checked 2026-12-31.** The metadata half is real, and needs no race: adding a PDF to version 1 of a file at version 3 gives it version
3's document, in the service and in the form. The reference half is harmless today: only `versionName` is taken from it, and it
must be of the same version, so the name is the same `V{n}`. Only the web page adds a format; v1, v2, S3 and the drive add versions.

**Fix.**

1. **The reference is found with its file**: `FileDetailsRepository.findByIdAndFileInfoId(fileDetailsId, fileId)` in place of
   `findById` in `createNewFormatFileDetails`; not found is the same `InvalidDataException`. The comparison of names then
   goes, the comparison of versions stays.
2. **The reference is read before the metadata**: in `createNewFileDetailsInternal`, for `format`, what is inherited is the
   reference's `metadata`; for `version`, `newestRevisionOf(fileInfo)` as now. `metadataForms.accept` is asked of either.
3. **The page** (`FileController.createFileDetailsPage`): for `format`, the reference must be of `fileInfoId` and of
   `version-number` - otherwise a 400 - and the fields start from `fileMetadataService.ofRevision(fileDetailsId, ...)`; for `version`, from
   `ofFile` as now. What a person then types is what is stored.
4. **What is stored already is not changed.** To look at it, the formats whose document differs from the first of their version:

   ```sql
   SELECT d.file_info_id, d.version, d.id, d.file_extension
   FROM file_details d
   JOIN file_details first ON first.file_info_id = d.file_info_id AND first.version = d.version AND first.id < d.id
   WHERE d.metadata IS DISTINCT FROM first.metadata
     AND NOT EXISTS (SELECT 1 FROM file_details e
                     WHERE e.file_info_id = d.file_info_id AND e.version = d.version AND e.id < first.id);
   ```

   Some will differ on purpose; a person decides. No migration.

**Verify.** Use two files with the same title in different folders and two versions with
different metadata. Reject a mismatched reference before writing. Verify the form and service
agree when adding a format to the older version.

### 195. Accepted names and extensions do not fit every destination column — **S2** · **P1**

> **Fixed** (2026-12-30, not released): `V3.46__Widen_extension_and_content_type.sql` widens
> `file_details.file_extension` and `file_history.file_extension` to `VARCHAR(16)` and
> `file_details.content_type` to `VARCHAR(255)` to match `content_kind` and `upload_policy_rule`,
> with matching JPA column mappings and regenerated `docs/schema.md`. `ValidationUtil` defines the
> single length contract (`MAX_FILE_NAME_LENGTH = 100`, `MAX_EXTENSION_LENGTH = 16`,
> `MAX_MEDIA_TYPE_LENGTH = 255`), enforced before DB or storage writes in `FileService`,
> `ContentKindService`, and `TrashRestore` (checking every revision's actual `title + "." + ext`
> rather than a dummy `.x`, and checking restored revision names too) with specific Persian
> validation messages. `FileLengthContractTest`.

**What happens.** `file/domain/ContentKindService.java:53` allows 16 characters for an extension.
`shared/validation/ValidationUtil.java:49-59` checks spelling, and
`file/domain/FileService.java:405-415` uses that result. The [catalogue](schema.md#content_kind)
allows 16 but [file_details](schema.md#file_details) and [file_history](schema.md#file_history)
allow 10. A full revision name is limited to 100 characters. A title that fits on its own can
overflow with the dot and extension. `trash/TrashRestore.java:202-216` checks a replacement title
with a dummy one-letter extension. These mismatches can turn a valid-looking request into a
database refusal.

**Fix.** Define one length contract for the catalogue, title, actual full name, history and
storage. Check every affected format before writing or restoring. Return a specific validation
message. If retaining the longer catalogue limit, widen all dependent columns in a new Flyway
migration and update mappings and generated schema documentation.

**Verify.** Test extensions of 10, 11 and 16 characters and full names of 100 and 101 characters,
including Persian names, custom kinds, history and restore. A refusal must leave no new blob.

### 196. A failed format upload changes the version on retry — **S2** · **P1**

> **Fixed** (2026-12-30, not released): `FileController.createNewFileDetails` now binds
> `@PathVariable("fileInfoId")`, leaves the submitted `FileUploadDTO` intact (removing all
> `version - 1` mutations), handles null/missing `version` without arithmetic on null, and passes
> an explicit `displayVersion` attribute to `new-file-details.html` (for `version`: live
> `lastVersion + 1`; for `format`: the submitted version or referenced revision's version).
> `NewFileDetailsRetryTest`.

**What happens.** `file/web/FileController.java:565-611` subtracts one from the submitted version
on binding and service failures. `templates/file-management/files/new-file-details.html:77-79`
adds it back only for a new version. For a new format, version one becomes zero while the
reference revision stays the same. A corrected retry can fail the version check again. A
missing or unbound version can also be null when the failure branch subtracts one.

**Fix.** Keep the submitted DTO intact. Compute a separate display value for each mode from
the selected revision or current file. Handle a missing number without arithmetic on null.

**Verify.** In MockMvc, reject the first upload for a bad name, duplicate format, lock or quota.
Correct the problem and resubmit the rendered form. Assert the original number, a successful
retry and a useful response for a missing number.

### 197. Deployment instructions disagree on folder enforcement and recovery — **S2** · **P1**

> **Fixed** (2026-12-30, not released): `application.properties`, `deploy/app/.env.example`,
> `docs/deployment.md` (both Linux systemd and Windows WinSW production templates), `docs/arch.md`,
> `docs/access.md`, `FileManagementProperties`, and `FolderAccessService` now all agree on `prod`
> with `FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true` (fail-closed), with any temporary `false`
> migration override isolated as an explicit exception. `docs/backup.md` now accurately documents
> that `StorageSweeper` settles `file_storage_write` journal entries only and does not scan for
> arbitrary unreferenced objects. `ProductionConfigContractTest`.

**What happens.** `src/main/resources/application.properties:1,422` defaults to the local
profile with folder enforcement on. `deploy/app/.env.example` selects production and enables
enforcement. [The sample environment](deployment.md#one-decision-to-make-deliberately-folder-access)
includes an explicit override to false for an initial installation (line 410).
`docs/arch.md:1103` describes false as the default. Copying that override into a live service
makes ordinary users unrestricted at the folder layer (`folder/domain/FolderAccessService.java:74-93`).
Endpoint permissions still apply and API keys keep their own grants. Actual host values are unknown.

**Fix.** Make production examples agree on `prod` and enabled folder enforcement. Isolate any
deliberate initial exception, make it time-limited and alert on it. Also correct the recovery
description in `docs/backup.md:333,486,523`. The sweeper reads journal entries, so arbitrary
extra objects require explicit reconciliation. Keep drill prefixes separate in all cases.

**Verify.** Add a configuration contract test for production examples. Verify effective
settings and a restricted account's expected scope on an isolated deployment. Include an
unreferenced object without a journal row in a recovery drill.

### 198. Slow storage and Word generation occupy database connections — **S2** · **P2**

**Conditional on load, remaining work from 110 and 170.** The separate journal pool in
`storage/JournalConnections.java:34-42,70-92` addresses the original second-connection deadlock.
`file/domain/FileService.java:257-258,338,487,1315-1335` still holds an application transaction
during the write. `ims/document/domain/ImsControlledDocumentService.java:1536` locks the
document before reading and rendering Word content. A slow store can tie up the main pool
(default 20) and delay unrelated requests. No saturation time was measured in this review.

**Checked 2026-12-31.** As described; the work left from 110 and 170. `StorageWriter.write` already works without a transaction, but then
clears its note at once, so it cannot be used before the row exists as it stands.

**Fix.** A release of its own, in two parts. Before it, if connections run short: `FILEMANAGEMENT_DB_POOL_SIZE`.

**The Word copy first** (`generateSignedDocx`, and `publishRevision` when it stamps): it is the smaller, and it holds a document's row too.

1. A read-only transaction collects what the copy is made of: the revision's `fileDetailsId`, `status` and `reviewCycle`, the
   ids and times of the approved steps, the signatures.
2. The file is read and stamped with no transaction, at most two at once (a `Semaphore`; a third waits, then a 503).
3. A short transaction locks the document, reads the same things again and refuses with a 409 if one differs, then stores the
   copy and publishes.

**Then the upload**, every way in (`FileController`, `FileApi`, `ObjectStoreService`, `S3ObjectService`, `WebDavService`,
`DmsDocumentAdapter`):

1. **Ask** (a short read-only transaction): the folder, access, the name, the policy, the quota, the metadata.
2. **Store with no transaction**: `StorageWriter.stage(key, data)` writes the note and the bytes and answers a handle; the key
   stays "under way", so the sweeper leaves it. The key needs the file's id: a new file's is taken from the identity's own sequence, and
   `FileInfo` is inserted with it.
3. **Record** (a short transaction): the locks in their order, everything of step 1 asked again, the row with the
   stored size and checksum, the history, the webhooks, the content queue. `handle.join()` registers today's
   `UndoOnRollback`; a handle closed without it removes the bytes.

The outer `@Transactional` of `S3ObjectService.put`, `ObjectStoreService.put` and the IMS adapter has to go or move inside
step 3: while a caller holds a transaction, step 2 still holds its connection. Issue 191's second question becomes step 3.

**Verify.** With a small pool and deliberately delayed test storage, measure pending connections,
lock wait, unrelated page latency and duplicate submissions. Change the document while a copy
is rendering and ensure a stale copy cannot be published.

### 199. A long run of protected entries makes nightly purge repeatedly scan its prefix — **S3** · **P2**

**Conditional on backlog, follow-up to 174.** `trash/TrashPurge.java:142-181` requests page
zero with a limit increased by the number already skipped. Protected entries restore the budget
and accumulate in a set. Each new read can fetch the same protected IDs again. A large held
prefix therefore creates roughly quadratic row traffic in batches. Lines 199–218 and 251–270
also check guards one file and revision at a time. A single folder can represent many files.

**Checked 2026-12-31.** Smaller than described, so **S3**: a kept entry gives its place in the batch back (`left++`), so it does **not**
keep later ones from being purged. What is read again is ids only: 10,000 kept entries are about half a million ids a night. The guards asked a file and a revision
at a time are the larger cost, for a large folder.

**Fix.**

1. **Page by the key**, in `TrashEntryRepository`: `WHERE deleted_at < :before AND (deleted_at, id) > (:lastAt, :lastId) ORDER BY deleted_at, id`, 100
   at a time, from the last one looked at, whatever became of it. The set `failed` becomes two counters. Each entry is read once a night.
2. **A bound on the time**: the run stops after an hour (`filemanagement.trash.purge-minutes`, 60), says how far it came, and the next
   night goes on from there. The place is kept in memory; after a restart the run begins with the oldest again.
3. **One question for a folder**: `TrashPurgeGuard.reasonTreeCannotBePurged(String holderPath)`, answered by `RetentionPurgeGuard` in one statement
   (`RetentionSql.held` and `covers` over the tree) and by the IMS guard in one over its references. `purgeEntry` asks it in
   place of the loop over the files; a single file or revision is asked as now.

After issues 190 and 193, which change the same method. An index on (`deleted_at`, `id`) only if the plan asks for it.

**Verify.** Seed a long protected prefix followed by eligible entries. Measure rows fetched,
statement count and memory as the prefix doubles. Confirm eligible rows progress and held
entries are reconsidered after release.

### 200. Folder webhook delivery can queue unbounded work and strand pending rows — **S2** · **P2**

**Conditional on slow receivers or worker failure, follow-up to 174.**
`webhook/FolderWebhookDispatcher.java:84-124` uses four workers with an
[unbounded task queue](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Executors.html).
At startup `FileWebhookResponseRepository.findPendingIds` loads the entire pending list.
A failure outside the normal outcome handling is logged by the worker. A pending row can
wait until the next startup. Jobs carry IDs, so backlog size and age matter more than file size.

**Checked 2026-12-31.** As described, with one correction: the start reads the pending rows of the last day only
(`abandonPendingBefore` gives up the older ones), not all there ever were. The other webhooks (13.18) already do this right: `WebhookDeliveryRepository.claim` and
`WebhookDispatcher` are the pattern.

**Fix.**

1. **The next migration**: `file_webhook_response` gains `attempts INTEGER NOT NULL DEFAULT 0` and `lease_until TIMESTAMPTZ(0)`, and an index on `id`
   where `status = 'PENDING'`. The states stay three, so the pages stay as they are.
2. **A claim**: `UPDATE ... SET lease_until = :lease, attempts = attempts + 1 WHERE id IN (SELECT id ... WHERE status = 'PENDING' AND (lease_until IS NULL OR
   lease_until < :now) ORDER BY id LIMIT :free FOR UPDATE SKIP LOCKED) RETURNING id`. `:free` is the senders that are idle;
   the lease is the longest timeout a rule may have (120 s), twice, and a minute.
3. **`FolderWebhookDispatcher`** becomes a `SmartLifecycle` with one thread that claims and four that send. `dispatchAsync` no longer queues a job; it
   wakes the claimer, which otherwise looks each second. Nothing waits in memory, so nothing is refused.
4. **An outcome that could not be written** leaves the lease to run out, and the row is sent again with the same `X-FM-Delivery-Id`. After five
   attempts the claim marks it `FAILED`, for a person to send again. `retryResponse` sets `attempts` to 0. A receiver that answered with
   an error stays `FAILED` at once, as now.
5. `resumePending` keeps only its first half: what is older than a day is given up.
6. **A `SystemCheck`** `folderWebhooks`: a warning when the oldest pending row is older than 30 minutes. `docs/webhooks.md` says "at least once".

**Verify.** Test slow receivers, more jobs than queue slots, a failed outcome write and a restart.
Check bounded memory, visible terminal failures, recovery without another restart and safe replay.

### 201. IMS Excel exports still materialise the full input and output — **S2** · **P2**

**Conditional on result size, follow-up to 174.** `ims/core/domain/ImsExcelExportService.java:48-99`
builds complete DTO and row lists. In the template export the search filters the first sheet,
while the second includes all submissions visible to that user through
`ims/document/domain/ImsFormTemplateService.java:208-220` with `Limit.unlimited()`.
`shared/util/ExcelWorkbookBuilder.java:40,66-119` uses a streaming workbook, but the result is
buffered and copied to a byte array. Large simultaneous exports still occupy heap and temporary
disk. A narrowly filtered workbook can also contain unrelated, authorised submissions.

**Checked 2026-12-31.** As described. `ExcelWorkbookBuilder` serves every export of the application, not the IMS alone, so the first two
steps help all of them.

**Fix.**

1. **The builder**: `ExcelWorkbookBuilder implements AutoCloseable`; `addSheet(name, headers, RowSource)` beside today's, where a
   `RowSource` hands over 500 rows at a time; the widths from the first 100 rows. `close()` disposes of the workbook and its temporary
   files whatever failed before. More rows than a sheet takes (1,048,575) end with a line that says so.
2. **The answer**: `writeTo(Path)` in place of `toBytes()`. The file is written in the upload temporary directory with its room reserved
   (`UploadSpace.reserve`), sent as a `Resource` and removed after the response. At most two exports at once (a `Semaphore`); a third gets a 503 with
   `Retry-After`. `toBytes()` stays for the small ones: roles, units, the import template.
3. **The lists**: `ImsDocumentListService.all` and `allApproved` give a page after a key, and so does
   `ImsFormSubmissionRepository.summaries`. `documentPort.resolveForViewer` is asked for each page.
4. **The second sheet follows the first**: only the submissions of the templates in the first sheet - `summaries` takes their ids. A person who searched for one template
   does not expect every form. With no search it is all of them, as today.

No migration.

**Verify.** Compare both sheets with the documented scope and permissions. Test large results,
concurrent exports, cancellation and a row-writing failure. Check heap bounds and temporary
file cleanup.

### 202. Storage integrity checks can leave older revisions unchecked indefinitely — **S2** · **P2**

**Conditional on growth.** `src/main/resources/application.properties:472-475` leaves scheduled
verification off by default. When enabled with the supplied limits, a daily run checks at most
100 × 50 = 5,000 candidates. `storage/StorageIntegrityService.java:265-339,378-400` advances by
ID until the end, then wraps. If the backlog never drains, older rows get no second pass.
A stop can also be recorded as COMPLETED with a note, and missing reference checksums count
as skipped. A completed window alone gives no bound on the age of the last full verification.

**Checked 2026-12-31.** As described, all of it. `reachedEnd` is set by a short batch even when a stop left part of it unread. A failed run's place is not taken
up either: `resumeCursor` reads completed runs only.

**Fix.**

1. **A pass is a row**, in the next migration: `storage_integrity_pass` (`id`, `started_at`, `finished_at`, `high_water_id`, `cursor_id`, `checked_count`,
   `missing_count`, `mismatch_count`, `skipped_count`); `storage_integrity_run.pass_id`; the state `STOPPED` beside `COMPLETED` and `FAILED`.
2. **A scheduled run goes on with the open pass**, or opens one with `high_water_id` = the largest `file_details.id` now. It reads `id > cursor_id AND id <= high_water_id`,
   so what is uploaded meanwhile is the next pass's, and a pass ends. A full scan by hand is a pass of its own.
3. **`cursor_id` is written after each batch**, as the last id really looked at. The pass is finished only when a batch comes back empty and nobody asked
   it to stop. A stopped or failed run is taken up where it was.
4. **What can be promised**: every revision up to the last finished pass's `high_water_id` was read after its `started_at`. The page shows
   that day, the open pass in percent, and the revisions without a checksum.
5. **A `SystemCheck`** `integrity`, only while the scheduled check is on: a warning when the last finished pass began more than
   `filemanagement.monitoring.integrity-max-age-days` ago (90). The page says how many nights a pass takes at today's
   `max-batches-per-run`, so the operator can set it.

**Verify.** Continuously append more than one window per run. Confirm a fixed pass finishes,
old rows are revisited, skipped rows remain visible and an interruption resumes without
silently skipping the rest of the last short batch.

### 203. Download counts can omit events even after a retry — **S2** · **P2**

**Conditional on overload or database failure.** The non-blocking design in
`docs/arch.md` deliberately tolerates loss. `file/domain/DownloadRecorder.java:102-126` marks
an event as seen before `queue.offer` succeeds. A full queue can drop it and then suppress
a repeat after capacity recovers. Lines 134–168 drain batches and discard them on a transient
database error. These numbers cannot prove a complete audit trail or successful transfer.

**Checked 2026-12-31.** As described. That a download never waits for its record is the design and stays. The counts of what was lost are
kept in memory and only logged.

**Fix.**

1. **The repeat is remembered only if the record was taken**: `recent.putIfAbsent(key, now)` (an old one replaced with
   `replace(key, previous, now)`), so of two at once one goes on; and when `queue.offer` refuses, `recent.remove(key, now)`.
2. **A database that does not answer costs nothing until the queue is full**: a batch refused with anything but a
   `DataIntegrityViolationException` is kept, and tried first the next second; no more is drained until it is written. A stop tries once and
   counts the rest as lost. The refused record of a bad batch is dropped alone, as now.
3. **What was lost is written down**: `file_download_gap` (`from_at`, `to_at`, `lost`, `reason` `QUEUE_FULL` / `REFUSED` / `STOPPED`), in the next migration, one
   row for a run of losses, written when the database answers again.
4. **It is seen**: the downloads report names the gaps in its months; a `SystemCheck` `downloads` warns of one in the last day; `FileMetrics` counts them.

A complete record of every download would need a spool on disk. It is not proposed: nobody has asked these numbers to be proof.

**Verify.** Fill the queue, reject a synthetic event, free capacity and repeat it inside the
window. Assert one accepted event. Exercise simultaneous repeats and database interruption,
checking both report completeness indicators and uninterrupted downloads.

### 204. A purge or a restore of a folder takes its locks in the opposite order to a move — **S3** · **P1**

> **Fixed** (2027-01-01, not released): Fixed together with issue 193. `TrashPurge.purge`,
> `TrashPurge.purgeExpired`, and `TrashRestore.restore` (reading `TrashKind` first via
> `TrashEntryRepository.findKindById` without locking) now acquire `FolderClassLock` before locking
> `trash_entry`, matching `FolderService.move`'s lock order and eliminating AB-BA deadlocks.
> `RetentionPurgeConcurrencyTest.purgeAndRestoreConcurrentWithFolderMoveNeverDeadlock`.

**Found 2026-12-31 by reading, not reproduced.** The order is the class lock first
([arch.md](arch.md), "always the class lock"). `trash/TrashPurge.java:122,164` locks the bin entry and only then, for a
folder, takes `FolderClassLock.shared()` (line 206, since the fix of issue 187); `trash/TrashRestore.java:126,321` locks the
entry and then `FolderService.restoreFromBin` takes the class lock exclusively. `FolderService.move` holds the class
lock exclusively and then updates the entries deleted from beneath the folder (`TrashEntryRepository.followOrigins`).
A folder moved while an entry deleted from beneath it is purged or restored can therefore deadlock. PostgreSQL ends one
of the two: a purge waits for the next night, a person sees an error. Nothing is lost or half done.

**Fix.** With issue 193, point 3 and point 1: the class lock before the entry's row in `TrashRestore.restore`, `TrashPurge.purge` and
`TrashPurge.purgeExpired`. The kind is read without a lock first (`SELECT e.kind FROM TrashEntry e WHERE e.id = :id`); it never changes,
and an entry gone meanwhile is the same 404.

**Verify.** Two transactions, one paused after the entry's row is held and one moving the folder above its origin: both
end, neither with a deadlock.

**Verification of the reviewed baseline.** The ordinary offline Maven verification with
Docker completed successfully on 2026-12-30. Surefire reported 1,955 tests, 1,954 passed,
zero failures or errors and one skipped (`WebDavWindowsTest` requires `dav.windows`).
The scale profile, live Windows drive, backup drill and the new scenarios above were outside
that run.

**Progress on the urgent batch (2026-12-30, not released):**
* **Fixed:** all P0 code issues **183**, **184**, **185**, **186**, **187**, **188** and P1 **195**, **196**, **197** (`V3.46__Widen_extension_and_content_type.sql`, regenerated `docs/schema.md`, and automated tests in `UploadVisibilityTest`, `GlobalGeneralLoggingTest`, `SearchLoggingTest`, `RetentionTest`, `S3PartsBodyTest`, `S3MultipartTest`, `FileLengthContractTest`, `NewFileDetailsRetryTest`, and `ProductionConfigContractTest`).
* **Documentation corrected:** issue **189** (`docs/backup.md` updated for `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY` across all encrypted tables; operational backup quiescing and restore-drill tracking remain open).
* **Usability improvement alongside this batch:** `description` on file creation (`POST /files`, `POST /api/v1/files`) and `fileDetailsDescription` on new versions/formats (`POST /files/file-info/{id}/file-details`) are now optional and normalize to empty string `""` (preserving `NOT NULL` columns and explicit description update validation).
**Progress on the pre-release code batch (2027-01-01, not released):**
* **Fixed:** all Section B pre-release code issues **193**, **204**, **192**, **190** (and the code half of **189**), **191**, **194** (`V3.47__Storage_removal.sql`, regenerated `docs/schema.md`, and tests in `AdministratorConcurrencyTest`, `RetentionPurgeConcurrencyTest`, `BlobRemovalTest`, `UploadMoveConcurrencyTest`, `FormatMetadataInheritanceTest`, `SystemChecksTest`, `MonitoringTest`, `TrashPurgeBytesTest`), plus roadmap **13.27** (`S3Address` on the file page, `FileS3AddressPageTest`).
* **Remaining open from this review:** operational steps for **189** (restore drill) and **11** (rotate old password), and post-release P2 **198–203**.
