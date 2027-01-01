# Roadmap

This began as four goals — restructuring, PostgreSQL, S3 storage and a folder tree. Phase 0 came
first to make the rest safe, and Phases 6–8 grew out of the fourth once it became clear what a folder
tree actually implies. Phase 9 is the one addition from outside that line: machine access, which the
folder tree finally made it possible to scope. Every phase is sequenced to leave the application
working, and to depend only on what came before.

| Phase | Goal | Depends on | Status |
|---|---|---|---|
| 0 | Safety net — CI, smoke test, containerised dev environment | — | **done** |
| 1 | Spring Boot 4.1.1, staying on Java 21 | 0 | **done**; the language level moved to 25 in 1.4.0, on its own, once every host ran a JDK 25 |
| 2 | Architectural restructuring | 1 | **nearly done**: 2.1, 2.2, 2.3 (the two-phase write 1.6.1; per-feature mappers and the package re-slice by feature 2.1.0) and most of 2.4 (issues 8, 12, 13; 14 by Phase 6); left, **together**: one REST surface (issue 18) and coarse permission verbs (issue 19) - both rename permissions and need a migration of their rows |
| 3 | PostgreSQL migration | 1, partly 2, **and 7** | **done**: three releases, the middle one runs on both databases (3.2): release A (1.7.0), release B (2.0.0), the cut-over (2026-09-26, production on PostgreSQL), release C (2.1.0, MySQL removed from the code), then what only PostgreSQL has, `TIMESTAMPTZ` and trigram-indexed search (2.2.0) - all in production, and the MySQL service decommissioned (2026-09-30) |
| 4 | An S3-compatible object store (SeaweedFS, subject to a proof of concept) as the storage backend, in place of the filesystem | 2, 3 | **in progress** (4.7): the backend switch and `S3BlobStore` built (2.6.0); the proof of concept partly done - the lifecycle open (4.5.1); the copy, the backups and the window to come |
| 5 | Folder tree: read-only view, then drag-and-drop | 3, 4 | view **done**; the move it needs **done** (7.2 step 5d, 1.4.0); the drag handlers are what is left |
| 6 | Two-tier authorization: endpoint permissions + inherited folder access | 5.1 | **done**; enforcement switched on per installation, after the grants exist |
| 7 | Nested folders replace the taxonomy; the four levels become tags | 6 | **done** (`V2.8` 1.3.0, `V2.9` 1.4.0): the taxonomy is gone, the folder is the structure at any depth up to a limit, and it is created, renamed, moved and deleted from the explorer |
| 8 | IMS: controlled documents, a form builder and approval workflow; numbering, approval, the inbox and the form templates. Audit and corrective action, added by the specification of 2026-12-17, were built and **taken out again on 2026-12-24** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)) | 7, 13.3 | done, not yet deployed |
| 9 | API keys, an S3-style API v2, Actuator and OpenAPI | 6 | **done** |
| 10 | After 1.4.0: sharded storage, download from the explorer, recursive delete, `Profiles` with a quota, share links | 7, 9 | **done** (1.5.0) |
| 11 | Searching the contents of files: text from documents, OCR of scans and images, drawings and diagrams | 4 (for the backfill) | planned |
| 12 | Bounded additions after 2.7: a page of locked sign-ins (12.1) | - | 12.1 **done** (2.7.5) |

**Phase 7 runs before Phase 3**, which is the one place the numbering does not match the order. It
is worth the inconsistency: Phase 3 writes a fresh PostgreSQL baseline, and writing it after the
four taxonomy tables are gone means not carrying them into a new schema only to drop them again.
Renumbering instead would break every reference in `docs/`, in issue entries and in code comments.

**Already done, outside a phase:** the Active Directory connection is documented with a worked
example in `application.properties` - domain, URL, the `login_type` gate, and why the two
properties default to empty rather than being absent. And the upload policy (`V2.6`): which kinds
of file may be uploaded and how large, system-wide and per role, edited by the administrator -
`docs/arch.md`, "The upload policy". And custom content kinds (`V2.7`): an administrator can add
a file type - extension, media type, byte signature - from a sample the page describes, without a
release - `docs/arch.md`, "The content catalogue".

Phase 0 was not one of those goals, but every later phase is a large refactor of code that had **no**
automated verification at all (issues 36–38). Doing it first is what made the rest safe.

## Where things stand, and what comes next

**Now: production runs 2.16.1** (2026-10-17), and its one-off move has run: every ERP contract's own
files are in its `Documents`, and n8n writes them there. (2.16.0 from 2026-10-17, 2.15.0 from 2026-10-10;
MySQL decommissioned 2026-09-30.)

**Done on 2026-12-23, not released**: **the IMS lists paged by the database**
([8.24](#824-the-ims-lists-paged-by-the-database--done-2026-12-23)), the owner's priority of 2026-12-22 - so the old documents can be
imported in bulk - and **the pages of the IMS redone** ([ui.md](ui.md#the-pages-of-the-ims)). One migration (`V3.34`),
which fills the new search columns. And on the same day: **the content security policy, enforced**
([13.24](#1324-the-csp-header-on-every-page--done-2026-12-23)), and **a limit for each way an upload comes in**
([13.22](#1322-upload-size-limits-by-channel--done-2026-12-23), `V3.35`).

**Done on 2026-12-24, not released**: **a search that finds what is there** ([11.7](#what-the-search-still-misses--117-done-2026-12-24),
`V3.36`), **retention and legal hold** ([13.5](#135-retention-and-legal-hold--done-2026-12-24), `V3.37`), **monitoring and alerts**
([13.8](#138-monitoring-and-alerts--done-2026-12-24), `V3.38`), and who may rename a folder
([issue 111](issues.md#111-write-access-on-a-folder-lets-its-holder-rename-the-folder-itself--s2)). What an operator does at the upgrade:
[deployment.md](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only).

**Next: deploy 2.17.0 - folder classes** ([Phase 14](#phase-14--folder-classes-a-type-on-each-folder-and-access-by-type-2170-agreed-2026-10-17),
[deployment.md](deployment.md#upgrading-from-2161-to-2170--folder-classes)): one migration (`V3.17`) that gives no
folder a class, so nothing changes at the upgrade; then, on the running service, the classes defined, PartyCompany
given its class and the rules applied below it, the roles given their class grants - the steps are in the
deployment guide. The one-off page of 2.16.1 is gone. Alongside: watch `/settings/content-extraction` and the Tika
host, and once the backfill is done measure the tables and look at the failures - what decides whether 11.4 (the
lexicon gate) is wanted.

**Planned for large files** (no release assigned) — [13.21](#1321-large-file-transfers)
the IMS streams and the temporary disk is watched (done 2026-12-23); what is left is resumable uploads for the web and API.

**Assessed on 2026-12-22**, no code and no release assigned: what the content search still misses and in which order to
add it - **done since, on 2026-12-24** ([11.7](#what-the-search-still-misses--117-done-2026-12-24)), and whether to grow towards
managing content ([Phase 15](#phase-15--towards-managing-content-not-only-files--an-idea-assessed-2026-12-22-not-decided-not-started)).

**Done on 2026-12-24**, the owner's priority of that day: **the Persian OCR model chosen in `deploy/tika/.env`, and the model's file itself
checked** ([11.8](#reading-better--118-assessed-2026-12-24-step-2-done), step 2). Not yet on the production host.

**Assessed on 2026-12-24**, no code and no release assigned: reading the text of documents better
([11.8](#reading-better--118-assessed-2026-12-24-step-2-done)), and whether it is a good source for a chat over the documents
([Phase 16](#phase-16--a-chat-over-the-documents-rag--assessed-2026-12-24-not-decided-not-started)).

**Done on 2026-12-24**, to be released with the rest: **who may see a file**
([13.25](#1325-who-may-see-a-file-the-list-of-who-reaches-it-and-files-and-folders-given-to-chosen-readers--done-2026-12-24)) - a file or a folder given to chosen people, roles and units, on the web, the drive, in the search and over API v1, and "who has
access" on both; and **the IMS cut down to its documents and their approval** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).

**Done on 2026-12-26**, to be released with the rest, from the audit of 2026-12-25 ([issues 151-175](issues.md)): 152 (a public upload is a
permission, `V3.42`), 153, 154, 155, 163, 167, 171, 172 and the deadlock of 170; and **a folder as one ZIP**, by its S3 path or its id.

**Done on 2026-12-27**, to be released with the rest: **what was left of the audit, and the owner's own review of the day before**
([issues 151-182](issues.md)): the encryption key (151), the storage notes and their connections (164, 165, 170), quotas (166), the recycle bin and
retention (168, 169), the webhooks, templates, exports and headers (156-162), indexes (173, `V3.45`), memory (174) and the folder ZIP (178-182); and
**an account named by the operator may go on with its password on `/api`** until it has a key, so that the upgrade stops no integration
([deployment.md](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only)). **Left**: the bytes of an upload, and the
IMS's work on Word files, out of the transaction (170, 110) - a change to every way in, by itself; and the packages' structure (175).

**Planned on 2026-12-31**, no code: **the IMS named and widened as document control**
([8.26](#826-the-module-by-what-it-does-from-ims-to-document-control--planned-2026-12-31-not-started)) - the name before the module's first deployment - and **the
Word templates for the whole application** ([8.27](#827-word-templates-for-the-whole-application--planned-2026-12-31-not-started)); the S3 key on a file's page ([13.27](#1327-the-s3-key-on-the-files-page--done-2027-01-01), **done 2027-01-01**). What is to be mended before the release, in order: [issues.md](issues.md#what-is-open-in-order-2026-12-31).

**Planned on 2026-12-17**: **the IMS specification** (built in part, and cut down again: 8.25);
and **spreadsheets handed to n8n** - an upload that starts a workflow and gets its outcome back - mostly
configuration on 2.19.0's webhooks
([13.20](#1320-spreadsheets-handed-to-n8n-an-upload-starts-a-workflow-its-result-comes-back--planned-2026-12-17)).

**Done on 2026-12-26 as well**: **a one-time code at sign-in** (13.23's first half, `V3.43`; OIDC is still for the future,
[13.23](#1323-other-ways-to-sign-in-otp-done-2026-12-26-and-oidc-not-started)) and **metadata forms on folder classes** with the search by range and the list of
records ([13.26](#1326-metadata-with-a-form-and-what-the-search-by-it-still-needs--first-part-done-2026-12-26), `V3.44`).

Written on 2026-12-22, for the release after 2.19.0: **`/api/**` takes an API key only** - every client that signs in
with a password needs its key first ([deployment.md](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only));
superseded and withdrawn IMS files labelled «منسوخ» wherever they are found; the searches and the IMS lists newest
first, with an order to choose; and the IMS document cycle gone through step by step ([ims.md](ims.md#access-inbox-and-recovery)):
no review left in nobody's inbox, no live request left with who can no longer answer it, a request to extend a deadline
approved or rejected (issue 132), and a draft handed to another author when its own has left (issue 137).

2.19.0 is written: **webhooks** (13.18, `V3.21`) - a subscription on a folder (and what is below it, the folder
alone, or a class) is sent each change to its files - an upload, a version, a delete into the bin, a restore, a purge,
a move, metadata - by any way, as an S3-shaped JSON `POST`, signed, at its own pace, tried again for a day, paused by
itself when its receiver is gone; `/settings/webhooks` (`WEBHOOKS_PAGE`). **Off until switched on**, with the hosts it
may call named ([deployment.md](deployment.md#upgrading-from-2180-to-2190--webhooks)); the receiver's manual is
[webhooks.md](webhooks.md).

2.17.2 is written: **a review before production.** A folder made while a class is changed above it - n8n
uploading while an administrator classes the tree - could keep its parent's class path as read before the change,
and with it access a class should no longer give: class changes, moves and the rules applied now hold one advisory
lock (`FolderClassLock`) that folder creation holds shared, and creation reads its parent after taking it
(`FolderClassLockTest` fails without it). A nightly check sets right any class path that disagrees, and says so
(`ClassPathCheck`, 04:10). And two tests that assumed fewer than a hundred accounts in the shared test database
corrected - the classes that commit (signing in, the S3 surface) leave more, and run in one JVM they failed.

2.17.1 is written: **the classes page made easier, and the history of signing in and out.** A class's template takes
rows without saving between ("ردیف دیگر"), a folder of no class (a contract's `Misc`, `V3.18`), never the class itself
in its own list; the page says to make classes bottom up, and a cycle is refused naming the template folder that closes
it. And **`/settings/sign-ins`** (`SIGN_IN_HISTORY_PAGE`, `V3.19`): every sign-in on the form, every refusal - the
form's and the v1 API password's, with why (a wrong password, the one that locked the name, refused while locked,
disabled, the directory down) - every sign-out, every session ended by an administrator or timed out; who, when,
the address, the browser, a session's handle (never its id), never a password. Written off the request as the
downloads are, kept a year (`filemanagement.sign-ins.*`), read newest first a page at a time: 3-4 ms a page at
300,000 events. The order below is unchanged: a week of 2.17.x in use, then the recycle bin.

2.17.0 is written: **folder classes** (Phase 14, `V3.17`) - a class on a folder, with a template of the folders made
in it, a rule for its other subfolders and whether it takes files directly; a new folder's class from its parent's,
by hand, v1 or S3 alike; class grants on roles (read or write, everywhere or within a scope folder) read by every
list, search, report, listing and download through one more row of `GrantedFolderPath` and a `class_path` on every
folder; the rules applied to what exists, previewed first; three pages (`/settings/folder-classes`, a folder's class,
a role's class grants) under four permissions. Measured at five thousand contracts: a class-granted reader's access
140 ms, the file list 150-280 ms, the explorer 70-150 ms, its folder search 25-55 ms (12 s before its condition was
rewritten - issue 125 is what it taught). Issue 119 fixed with it.
2.16.1 is written: **the one-off move of the contracts' own files into `Documents`** - a preview (contracts
whose `Documents` is there, those where it is made first, the files that move, and those that stay because
`Documents` already holds their name), then a run in the background, one contract per transaction, through the
ordinary file move (history, no byte moved), re-runnable until nothing is left.
2.16.0 is written: **reports on the files** (12.9) - thirteen of them at `/reports` (`REPORTS_PAGE`):
totals and each top-level folder, the folders a level at a time, growth by Jalali month with a
projection of when the disk is full, kinds, the largest, versions, uploaders, downloads, cold and
duplicate files, quotas, coverage and integrity - each over the reader's folders, each table as CSV,
a daily count of each top-level folder (`storage_snapshot`, `V3.13`) for a true trend; measured at a
million revisions, 0.2-2.1 s counted afresh, then kept five minutes. And **reading contents corrected**
after seven readings failed in production (issues 120-122): a long PDF is no longer lost to a reading
again that cannot end (a 330-page report: 30 minutes and failed, now 10 seconds and every page), a JPEG
Tesseract refuses is decoded here, and no reason keeps a document's text (`V3.14`). The search's
folder chooser finds a reader's folder among thousands of the same word (access in the statement,
issue 123), the folder named exactly first, two people of one name told apart. And **an upload policy of
a key's own** (12.7, `V3.15`): a key may be kept to its own kinds and sizes; every other key, as before. And **who is
signed in** (`/settings/online-users`): each person's sessions - when, from where, which browser, the last
request - one ended or all of a person's, the next request sent to sign in again; an administrator's by an
administrator only. The explorer's folder search finds a reader's folder among thousands as the chooser does
(issue 123), and **each version's reading** shows on the file's page beside its external id, for whoever looks
after the reading. And **reading a folder's files switched off** (`V3.16`, `SET_FOLDER_CONTENT_READING`): for
a folder and those below it, the nearest setting above deciding; what was read stays found, what comes after
is held back (`EXCLUDED`), and queued as soon as the folder reads again - by a setting or a move; one advisory
lock between the switch and the uploads, so none is left held back in a folder that reads. Measured at
100,000 revisions: 2.5 s to switch off, 2.7 s on again, 7 ms an upload's decision. And **the advanced search** (12.8) - the words inside the files, a folder and those
below it, a fragment of the name, the file's metadata and its folders' above it, kinds, days and the
order, each optional and all together, on the search page (a folder chooser by name, two metadata
forms, "search in this folder" in the explorer) and on API v1; the reader's grants in the query, a
described folder asked only if the reader may read it. Answered one of four ways chosen by two
bounded probes, a revision's pages always read through their key: at 100,000 pages and 10,000
described files 14-45 ms without words, 28-44 the words first, up to 240 the files first, 311 the
newest pages - and 2.15.0's word on every page from 335 ms to 250 (684 to 257 for a reader of half).
2.15.0 is written: **searching the contents of files** (Phase 11.1, 11.2 and the backfill of 11.3,
`V3.12`) - every revision queued as it is stored, read by Tika one at a time on a worker of its own
that nothing waits for and nothing can stop the application for, page by page (OCR in the first
release, a PDF of text and scanned pages in one pass, a text layer stored reversed put right and a
garbage one read again by OCR), searched through a GIN index in the reader's folder scope with each
result's pages and snippets, on the web and API v1, behind two switches off by default.
2.14.1 is written: **a review of 2.14.0** - one key's uploads begun at once now keep to `max-open-uploads`
(issue 117), each part asks the key's access again (118); every multipart case run again with the
bytes in SeaweedFS, and a body cut short of its length shown to store nothing.
2.14.0 is written: **multipart upload on the S3 surface** (9.10 step 5) - `CreateMultipartUpload`,
`UploadPart`, `CompleteMultipartUpload`, `AbortMultipartUpload`, `ListParts`, `ListMultipartUploads`
(`V3.11`): the parts wait on disk in the upload temporary directory, each part's file registered
under the upload's row lock, the completed file stored by the same path as any `PUT`, refused at the
start where that `PUT` would be, bounded by the upload cap as each part arrives, one key's only, an
abandoned upload swept after a day. `aws s3 cp` and `sync` above 8 MB now work without configuration.
2.13.0 is written: **metadata of files and folders** (12.2, 12.3) - a JSON document on each revision
and each folder (`V3.10`), sent with an upload (the form, v1's `metadata`, S3's `x-amz-meta-*`),
shown and edited on the file and folder pages, set afterwards through v1 by external id or folder
id - conditioned, so an integration filling in what is missing never overwrites a person's -
searched by containment through GIN indexes, every change in the history with both documents; and
the queue of folders an upload made that nobody has described.
2.12.0 is written: **listing and deleting many on the S3 surface** (9.10) - `ListObjectsV2` and
`ListObjects` in S3's byte order, by level or whole, paged off a byte-ordered index of the folders'
new `key_path` (`V3.9`) so a page costs what it returns (measured on 41,000 objects), only what the key
may read; `DeleteObjects`; a delete with a `versionId` taking that version alone (issue 115, it took
the file whole); and a sub-resource of an object - `?tagging`, `?acl`, a part, a copy - a 501, where
`DELETE …?tagging` had deleted the file (issue 116). `aws s3 sync` and `rclone sync` can now run.
2.11.0 is written: **a folder of thousands of folders** (12.4) - every level of folders paged in SQL,
with folder access in the query and a filter by name, the access tree of the role and key pages
rendered in part and opened on demand; and **folder access in SQL for every filtered list**
(issue 114: a grant over 65,535 folders made five list pages fail). Measured on 100,000 folders.
2.10.0 is written: **storage keys that name nothing** (12.5) - a new revision's bytes are written under
`files/{shard}/{file id}/rev/v{n}/{revision external id}.{ext}`, the extension in lower case, no title;
a file's directory is read off each key by its shape, and a delete refuses a key it cannot place.
Nothing stored moves (12.6 re-keys it at the move to the object store); a rollback to 2.9.0 is safe.
2.9.0 is written: **the first of the S3-compatible API** (9.10 steps 3-4 in part, 9.11's kind of
key) - an API key is made `V1` or `S3`, an S3 key's secret kept encrypted under
`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`; at `/s3` Signature V4 (headers, pre-signed URLs, every
streamed body form) and `PutObject` (a title already there a new version, `If-None-Match: *` a 412,
missing folders created only by a key that may), `GetObject` / `HeadObject` (with `versionId`),
`DeleteObject`, a folder created and deleted by its `key/` - driven in the tests by the AWS SDK
itself. API v1, and the old v2, unchanged. What is still to come is listed under 9.10.
2.8.0 is written: **the storage copy** (4.4, step 3 of 4.7) - the same jar with
`--spring.profiles.active=storage-copy` copies every revision's bytes from the directory to the
bucket or back, verifying each against its row's SHA-256 before it becomes visible, resumable, with
a prune for what deleted rows left; rehearsed on the development data (1,368 revisions, 3.45 GB).
The service itself is unchanged.
2.7.5 is written: **a page of locked sign-ins** (12.1) - the names 2.7.4's lock holds, with the
addresses the attempts came from, and an unlock per name, so a lock no longer needs a restart.
2.7.4 is written: a review of the whole application - a lock on wrong passwords (issue 105),
share links scoped to the folders their reader may open (106), a file list without a query per row
(107), `Referrer-Policy` (108), each with its test; and two found and recorded for later, the v2
listing's reading of a whole bucket (109) and an upload's connection held during the transfer (110).
2.7.3 is written: readiness checks the database and the storage, as the documentation always
said it did (issue 104). 2.7.2 is written: a password is typed twice, on changing one and on
creating a user.
2.7.1 is written: **a storage failure is a 503 with `Retry-After`** (issue 100), and **a hung
object store costs a request seconds, not minutes** (issue 101) - both tested against a store
stopped and a store paused. 2.7.0 is written: **every download recorded** - who, or which key, from which address, which way -
without a download ever waiting for it (9.2), `file.management.base-dir` retired for
`filemanagement.base-dir`, and the s3 backend tested case by case and through a 1 GB file, which
found and fixed its connection pool (issue 102).
2.6.0 is written: **the storage backend is a setting** - `filesystem`, as always, or `s3`, an
S3-compatible object store (Phase 4, step 2 of 4.7); nothing changes until it is set, and an
installation with files needs the copy of 4.4 before it is switched. 2.5.1 is written too: the upload cap from the environment, uploads of any size never held in memory -
the v2 `PUT` included, which was (issue 44) - and a 413 above the cap
([deployment.md](deployment.md#upgrading-from-250-to-251--the-upload-cap-from-the-environment)). Every
release up to 2.5.0 is deployed. The cut-over's rollback window, announced to 2026-10-10, was
closed early by that decision: the way back from here is a PostgreSQL restore
([deployment.md](deployment.md)), never the MySQL database or a 2.0.0 jar. Phase 3 is done.

What the releases since the cut-over brought, newest first:

* **2.7.1 - when the storage fails**: a 503 with `Retry-After` instead of a 417 (issue 100), on
  both backends; and limits on every call to the object store (issue 101) - a hung store answered
  within seconds, readiness DOWN at once, a slow download never cut off, recovery without a
  restart (`S3HungStoreTest` pauses the store).
* **2.7.0 - who downloaded what** (9.2): `file_download` (`V3.6`), one row per download through
  any of the six ways out - the file page, a preview, the public files, a share link, API v1, v2 -
  with the person or the key, the share link and the client's address, read at `/files/downloads`
  and on a file's page (`FILE_DOWNLOADS_PAGE`). Written off the request, in batches, by a thread of
  its own: a database that hangs and then refuses costs a download nothing (tested); switched by
  `filemanagement.downloads.enabled`, kept `retention-days` (365). With it, the s3 backend tested
  as the filesystem is - every storage test run again on it, and each operation counted object by
  object (duplicates, a race, a rollback, versions, formats, deletes, moves, every download, the
  store going away) - and a 1 GB file up and down through the jar with a 256 MB heap. Found on the
  way: issue 102 (fixed), 100 and 101 (before the switch), 103 (the committed local defaults,
  fixed).
* **2.5.0 - the file history**: one row per thing that happened to a file - uploaded, a version
  or a format added, described, moved, made public or private, a revision or the whole file
  deleted, a share link made or revoked - with who, when, with which API key, and a snapshot of
  the name, the revision, the size and the folders, so it outlives the file (`V3.5`, filled from
  what the database already knew). Three pages read it: the history of every file, a file's own
  history on its page, and an API key's activity (9.2). Beside it: issue 96 (`%` and `_` in a
  search box stand for themselves), issue 98 (`V3.4`, sequences past every id ever used) and
  issue 99 (the share dialog's copy button over plain http).
* **2.4.0**: the v1 API takes the **external ids only** - the PL/SQL clients moved over, and a
  number in a path is refused with a 400 that says so - and `VIEW_FILE_EXTERNAL_ID` shows each
  version's external id on the file page to whoever sets up an integration.
* **2.3.0 - which API key did it** (9.2): `V3.3` records the acting key on the file, on the
  revision and on every audit row, and the file page says «از طریق API با کلید «…»» in the
  person's place.
* **2.2.0 - what only PostgreSQL has** (step 9): every timestamp an instant, shown in
  `filemanagement.time-zone` rather than the server's zone (`V3.1`, issue 24); searches served by
  trigram indexes, 73 seconds to a few milliseconds on 205,000 files (`V3.2`, issue 21).
* **2.1.0 - release C** (step 8): MySQL gone from the code, `V3.0` the baseline, the suite on
  PostgreSQL only; per-feature mappers (issue 29) and the packages sliced by feature (2.3); lists
  ordered by a timestamp break ties by id (issue 95); an administrator can change only the case
  of a username (issue 88).
* **1.9.0** is role administration (`FixedRole`, the three-tab role page, copying a role, issue
  90) with a review of the whole codebase (issues 91 to 94); 1.7.0 is release A
  ([3.3](#33-release-a--what-to-neutralise-on-mysql-first--done-170)); 1.8.0 is steps 2 and 4 of
  the table below.

**The order from here (decided 2026-10-17)** - one large change in production at a time, so that whatever goes
wrong has one cause:

1. **2.17.0 to production, and the classes set up** for the ERP's contracts (deployment.md) - the rules applied to
   one company first, then to all of `PartyCompany`; class grants given to one test account first, then to the
   real roles. Then **a week of use** before anything else large.
2. **2.17.1, small** (a day or two): what that week shows, and the follow-ups of Phase 14 met while setting the
   classes up ([below](#follow-ups-met-while-setting-the-classes-up-for-2171)) - rows added to a class's template
   without saving between, a clearer refusal of a template cycle, a template folder without a class.
3. **2.18.0 - the recycle bin** ([13.1](#131-a-recycle-bin)), with what folder classes add to its design. Until then
   a delete removes the bytes at once, and a wrong click is a restore from the backup - the largest risk still open.

**What comes next**, in the order proposed:

1. **Deploy 2.5.1, 2.6.0 and 2.7.0**, on the filesystem backend as today: one migration (`V3.6`,
   a new empty table). With them the three upload settings and the reverse proxy's limit - IIS's
   is about 28 MB by default ([deployment.md, Large uploads](deployment.md#large-uploads)) - and
   `X-Forwarded-For` from the proxy, which the download records take the address from
   ([2.6.0 → 2.7.0](deployment.md#upgrading-from-260-to-270--who-downloaded-what-and-one-setting-renamed)).
2. **Phase 4, the rest of it** ([the plan](#phase-4--s3-as-a-storage-backend), steps in
   [4.7](#47-the-steps)): the backend switch is built (2.6.0) and SeaweedFS runs locally with the
   bucket made, and the copy tool is written (2.8.0, 4.4). Left, in order: the proof of concept
   finished - **whether SeaweedFS actually carries out the lifecycle rule**
   ([4.5.1](#451-the-lifecycle-rule-stored-not-yet-seen-carried-out), under test since 2026-10-03),
   a restore; then the backup procedure rehearsed and the copy rehearsed on production's own files
   (a first pass may run against production at any time - it only reads); then the window. Done in 2.7.0: the application against a SeaweedFS stack case by case, and a 1 GB
   file through it; in 2.7.1: issues 100 and 101 (a storage failure is a 503, a hung store is
   bounded). An S3-compatible
   API for standard tools is planned separately ([9.10](#910-an-s3-compatible-mode--in-progress-290---2120-authentication-objects-listing)).
   **API v2 S3-compatible, and the API key lifecycle** ([9.10](#910-an-s3-compatible-mode--in-progress-290---2120-authentication-objects-listing),
   [9.11](#911-api-key-lifecycle-renewal-a-replacement-key-and-the-kind-of-key--planned)): v1 unchanged;
   v2 accepting standard S3 clients - upload (a title already there is a new version), download,
   delete, folders created by an upload when the key may - for the ERP attachments filed by n8n.
   9.11 first (days), then 9.10's steps (weeks). With them, **metadata of a file as JSON**
   ([12.2](#122-metadata-of-a-file-as-json--done-2130-the-template-per-folder-left-optional)) - sent with the upload, shown, edited, searched.
3. ~~**Recording downloads** (9.2)~~ - **done (2.7.0)**.
   ~~**A page of locked sign-ins**~~ ([12.1](#121-a-page-of-locked-sign-ins--done-275)) - **done
   (2.7.5)**: deploy it with 2.7.4, so the lock reaches production with its way out.
4. **Phase 11 - searching the contents of files** ([the plan](#phase-11--searching-the-contents-of-files--planned-next-decided-2026-10-08)):
   the pipeline and text documents first (11.1-11.2), the backfill after Phase 4's copy (11.3),
   OCR in the first release with the text documents (decided 2026-10-08), then the text layer's quality gate and the drawings (11.4-11.5). It is also what Phase 8's "full-text search of
   their contents" will use. Wanted before it starts, and can be gathered now: a sample of real
   scans (Persian and English) and of real drawings (DWG and DXF with Persian text), how many
   scanned pages there are, and a Linux host for Tika - separate from the object store's
   ([deployment.md](deployment.md#the-hosts-and-what-each-needs)).
5. **Phase 13 - what a store of documents is expected to have** ([the assessment](#phase-13--before-ims-what-a-store-of-documents-is-expected-to-have-assessed-2026-10-15),
   2026-10-15): a recycle bin first, a backup proven by a restore, then notifications and check-out - which
   Phase 8 stands on - Office documents seen in the browser, a virus scan, a report of access, monitoring.
6. **Phase 8 - IMS**: the documents and their approval are built; what is left is its new name (8.26, step 1), its release and first use. Audit and corrective action were
   taken out on 2026-12-24 ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).
   Beside it and independent of it, **spreadsheets handed to n8n**
   ([13.20](#1320-spreadsheets-handed-to-n8n-an-upload-starts-a-workflow-its-result-comes-back--planned-2026-12-17)):
   configuration on 2.19.0 first, a release only for what its pilot shows is missing.
7. **Issues 18 and 19** - one REST surface and coarse permission verbs - one release of their own,
   whenever the permission model is taken up; both rename permissions and migrate their rows.
8. **Deferred by decision**: CI (step 3 below). And the operational leftovers: the credentials
   still in the git history rotated ([issue 11](issues.md#11-credentials-and-infrastructure-details-are-committed--s1)),
   and the `Admin` password changed on every installation that still has the first one.

**The PostgreSQL migration, as it was ordered** - kept for the record of why each step came where
it did.

**The order from here**, and why each step is where it is. One rule sets most of it: from
release B until release C every migration has to be written twice, once per database, and in the
rollback window between B's cut-over and C none may be added at all. A schema change wanted soon
is therefore cheapest **before** B, where it is written once and lands in the `V3.0` baseline.

| # | Step | Why it is here | Where it is specified |
|---|---|---|---|
| 1 | **Done (1.9.0 in production).** **Deploy 1.9.0** (with 1.7.0 and 1.8.0 in it) and let it run on MySQL for a while - after checking what the USER role holds today, and that folder access is on | the point of release A is that anything it broke shows up while there is no PostgreSQL in the picture; the rollback is a restore, not the old jar. The checksum backfill runs once after the first start and reports what it could not read | [deployment.md, 1.6.1 → 1.7.0](deployment.md#upgrading-from-161-to-170--ready-for-postgresql-still-on-mysql), [1.7.0 → 1.8.0](deployment.md#upgrading-from-170-to-180--checksums-external-ids-and-persian-search) |
| 2 | **Done (1.8.0).** **Real checksums and an external id**: a `checksum_sha256` column (`V2.16`), written on every upload, and a one-off job that reads every existing file and fills it in; in the same migration, `file_details.hash_id` - a random UUID despite its name - renamed `external_id`, and an `external_id` UUID added to `file_info`, so a client can name a file and a revision by something that is neither guessable nor a database row number. The v1 API takes either id and answers both, until the PL/SQL clients have moved over; the integer ids stay for the pages | the checksum: Phase 4 cannot verify that a file survived the copy to S3 without it, and 4.3 assigns the backfill to Phase 3. `StoredBlob` has computed the SHA-256 of every write since 1.6.0; only the column and the backfill are missing. The external id: sequential ids let anyone count the files and walk `/files/public-download/{id}`, and tie every client to this database's numbering. It is a second layer, never the access control - that stays the permission and the folder grant. Both are schema changes, so before B they are one migration instead of two | [issue 7](issues.md#7-hash_id-is-not-a-hash--s2), [4.4](#44-moving-the-bytes-two-passes-and-a-short-window) |
| 3 | **Deferred to the end, by decision** (2026-09-26). **Restore CI**: one workflow, `./mvnw verify` on JDK 25 with a Docker daemon, and the same with `-Ddb=postgresql` | release B's plan was "CI runs the suite twice". Until there is CI, every change in the dual period is tested by hand on both databases - `./mvnw verify` and `./mvnw verify -Ddb=postgresql` - before it is committed; 2.0.0 was | [issue 38](issues.md#38-no-ci--s1), [issue 83](issues.md#83-the-docs-describe-a-ci-workflow-that-was-removed--s3) |
| 4 | **Done (1.8.0).** **Digit, accent and half-space folding**: decided for a normalised copy of each searched column - `search_name`, `search_description`, `search_display_name` on `file_info`, `file_details` and `folder`, written by the entities through `SearchKey` and filled for existing rows by the Java migration `V2_17`. Persian and Arabic digits as ASCII, the half-space and the marks dropped, Arabic `ي`/`ك` as Persian (which MySQL never did), upper case; a search also drops the spaces. A file or folder name that folds to a sibling's is refused as a duplicate | MySQL found `۱۴۰۳` when `1403` was typed and treated a name with and without the half-space as one; PostgreSQL would not. A schema change, so before B | [issue 86](issues.md#86-case-insensitive-equality-and-uniqueness-come-from-the-mysql-collation-and-release-a-plans-only-for-like--s2) |
| 5 | **Only if planned soon**: coarse permission verbs | it migrates the `permission` rows, so before B or after C, never in between | [issue 19](issues.md#19-permissionenum-is-a-hardcoded-list-of-endpoint-names--s2), [2.4](#24-authorization) |
| 6 | **Done (2.0.0).** **Release B (2.0.0)**: migrations moved to `db/migration/mysql/`, the hand-written PostgreSQL baseline `V3.0` (with the `upper(column)` unique indexes, the `varchar_pattern_ops` index on `folder.path`, the seed rows), the PostgreSQL driver and Flyway module, the suite on both databases | the jar that can run on either, chosen by `FILEMANAGEMENT_DB_URL` - nothing is switched yet | [3.4](#34-release-b--the-dual-database-jar--done-200) |
| 7 | **Done (2026-09-26).** Rehearsed on production-like data the same morning (3.6), then carried out in production. One thing went wrong, and it was the configuration: the datasource URL kept MySQL's port when its scheme was changed, and the driver's two errors did not say so - now in the runbook and in [deployment.md](deployment.md#when-it-will-not-start). **Rehearsal, then the cut-over** - the data copied, sequences set, verified, the service pointed at PostgreSQL | the one irreversible-feeling step; taken only when decided, with the rollback window announced | [3.5](#35-copying-the-data), [3.6](#36-production-runbook) |
| 8 | **Done (2.1.0, in production; MySQL decommissioned 2026-09-30).** **Release C (2.1.0)**: MySQL removed, after the rollback window | from here migrations are PostgreSQL-only | [3.2](#32-strategy-one-release-that-runs-on-both-then-a-cut-over-that-is-only-data) |
| 9 | **Done (2.2.0, in production): `TIMESTAMPTZ` and indexed search.** **After C**: `TIMESTAMPTZ`, full-text search (`tsvector`, issue 21), then Phase 4 (S3). As shipped, search is a trigram index on each folded key rather than `tsvector`, which matches words, not the fragments of names people type; full-text search belongs to the contents of documents, in Phase 8 | these use what only PostgreSQL has, and Phase 4 needs step 2 | [issue 24](issues.md#24-timestamps-are-hand-set-localdatetime--s2), [issue 21](issues.md#21-search-is-like-term-across-the-whole-graph--s2), [Phase 4](#phase-4--s3-as-a-storage-backend) |

**Not tied to any order**: Phase 5's drag-and-drop handlers. (The package re-slice, the
per-feature mappers and issue 88 were done in 2.1.0.)

---

## Phase 0 — Safety net — **done**

> Delivered. `./mvnw verify` is green with 87 tests on a machine with nothing but Docker.
> Three previously invisible bugs surfaced in the process — issues
> [47](issues.md#47-maintagfiledao-queried-file_info-which-does-not-exist-on-linux--s1),
> [48](issues.md#48-lombok-never-ran-on-jdk-23--s1-build) and
> [49](issues.md#49-the-application-cannot-start-without-ldap-properties-even-with-ad-disabled--s2),
> the first of which broke tag deletion on every Linux deployment.
>
> Two things were pulled forward out of necessity: Lombok is pinned to 1.18.48 with an explicit
> annotation-processor path (nothing compiled on JDK 25 otherwise), and Testcontainers is pinned to
> 1.21.4 (the version Boot 3.2.1 manages predates Docker context support). Phase 1 must preserve
> both when it moves the parent POM.

**Why first:** the Spring Boot upgrade already disappeared once in a merge without anyone noticing
(issue 1). Nothing in the repository would have caught it.

### What was delivered

1. **Smoke test.** `FileManagementApplicationTests.contextLoads` is a real `@SpringBootTest` again.
2. **Testcontainers for the whole suite.** `support/MySqlSupport` starts one MySQL 8.0.36 container
   per JVM and registers `spring.datasource.*` through `@DynamicPropertySource`;
   `support/StorageRootSupport` clears `./target/test-storage/` before and after every test so the
   existing create-in-setUp / delete-in-tearDown pattern keeps working and no longer breaks after an
   interrupted run. The hardcoded `jdbc:mysql://localhost:3306/file_management_test` and
   `D:/files/test/` are gone.
3. **`compose.yaml`** — MySQL for local runs, with `--lower-case-table-names=0` so identifier-casing
   bugs surface on Windows too. PostgreSQL replaced MySQL in it (Phase 3); the object store of
   Phase 4 has a compose file of its own, `deploy/seaweedfs`.
4. **CI.** `.github/workflows/build.yml` ran `./mvnw verify` on JDK 21 **and** 25 and added
   `dependency-review-action` on pull requests; `.github/dependabot.yml` scheduled weekly updates.
   **Both are gone** - removed by commit `07b0318` and never replaced, so nothing builds or scans
   on push today ([issue 83](issues.md#83-the-docs-describe-a-ci-workflow-that-was-removed--s3)).
   Restoring a workflow is one JDK's worth of work now that the build targets 25 only.
5. **Footguns deleted.** `schema-db/` (issue 32) and `FileDAO` (issue 5).
6. **Secrets out of the repository** (issue 11). `application.properties` reads every value from the
   environment, `FILEMANAGEMENT_DB_PASSWORD` deliberately has no default, the LDAP host is gone, and
   `application-local.properties` is gitignored with an `.example` beside it. `logback-spring.xml`
   takes `LOG_PATH` from the Spring environment instead of `D:/files/logs`.

**Still outstanding from this phase:** the credentials already in the git history have not been
rotated, and the `Admin`/`admin` bootstrap account is unchanged. Both are operational tasks.

**Done when:** `./mvnw verify` passes on a machine with only Docker installed, and CI is green.
✅ 87 tests, 0 failures.

---

## Phase 1 — Platform upgrade — **done**

> Delivered. Spring Boot 4.1.1 on Java 21: Spring Framework 7.0.9, Spring Security 7.1.1,
> Hibernate 7.4.5, Flyway 12.4.0, Jackson 3.1.5, JUnit 6.0.3, Tomcat 11.0.24. 123 tests green,
> every route verified in a browser, and an upload and delete driven end to end over HTTP.
>
> Done in two hops so each failure could be attributed. What actually broke, and why, is recorded
> in [issues 51-55](issues.md#51-cascade--all-on-the-inverse-side-of-a-many-to-many--s1).


**Target: Spring Boot 4.1.1, staying on Java 21.**

Verified against Maven Central at the time of writing — 4.1.1 is the latest stable release
(4.2.0-M1 is a milestone and is not a candidate). It brings Spring Framework 7.0.9,
Spring Security 7.1.1, Hibernate 7.4.5, Flyway 12.4.0, Jackson 3.1.5, Tomcat 11.0.24 and
JUnit 6.0.3.

Spring Boot 4.1.1 declares `java.version` **17** as its baseline, so Java 21 is fully supported.
There is no reason to move the language level in the same change as the framework: keep Java 21,
and raise it later, on its own, if something actually needs it.

This is a **three-major-step jump** from the actual 3.2.1 in `pom.xml` — not the one-step jump the
commit log implies. Treat it as such.

### 1.1 Record what happened to the previous attempt

`b831286` reached Spring Boot 3.5.5; merge `08db773` discarded it. Note this in the upgrade commit
so nobody re-applies the lost change or assumes 3.5.x was ever running.

### 1.2 Step through the intermediate versions

Do not jump straight to 4.1.1. Upgrade to **3.5.16** first (the last 3.5.x), get the suite green,
then to 4.1.1. Each hop has its own release notes and its own deprecation warnings, and a green
build between them tells you which hop broke what.

```xml
<parent>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-parent</artifactId>
  <version>4.1.1</version>
</parent>

<properties>
  <java.version>21</java.version>   <!-- unchanged -->
</properties>
```

### 1.3 Known breakages to expect

| Area | What changes | Files affected |
|---|---|---|
| **Jackson 3** | new `tools.jackson` package root; Jackson 2 is still available as `jackson-2-bom` but the starters default to 3 | REST serialisation across `api/`, `resource/` |
| **Spring Security 7** | `DaoAuthenticationProvider.setUserDetailsService` was deprecated in 6.4 — use the constructor. `AntPathRequestMatcher` is removed in favour of `PathPatternRequestMatcher` | `SecurityConfig`, `ActiveDirectoryCustomAuthenticationProvider` |
| **Spring Security 7** | `AuthenticationManagerBuilder` assembly via `getSharedObject` is discouraged — publish a `ProviderManager` bean instead | `SecurityConfig.authenticationManager` |
| **Hibernate 7** | stricter HQL validation; the `(:search) IS NULL` idiom used in six repositories may need rewriting as `:search IS NULL` or split queries | all `@Query` repositories |
| **Hibernate 7** | `@Data`-generated `toString` recursion becomes more likely to be triggered by the new logging | all entities — fix issue 2 **before** this hop |
| **Servlet 6.1 / Tomcat 11** | `SpringBootServletInitializer` still exists, but external-Tomcat deployment now requires Tomcat 11 | `FileManagementApplication` |
| **JUnit 6** | `junit-jupiter` 6.0.x; `@ExtendWith(SpringExtension.class)` is unchanged but assertions and lifecycle APIs shifted | all tests |
| **Flyway 12** | `flyway-mysql` still required as an explicit dependency | `pom.xml` |
| **Lombok** | Already pinned to 1.18.48 with an explicit `annotationProcessorPaths` entry, because JDK 23+ dropped implicit annotation processing. Keep both when the parent moves. | `pom.xml` |

### 1.4 Order of operations within the phase

1. Fix issue 2 (`@Data` on entities) — do this **before** upgrading, on 3.2.1, where the behaviour
   is understood.
2. 3.2.1 → 3.5.16. Green build.
3. 3.5.16 → 4.1.1. Green build. The language level does not move.
5. Clean up every deprecation warning the hops surfaced.
6. Add `spring-boot-starter-actuator` (issue 41) and `springdoc-openapi-starter-webmvc-ui` 3.1.0
   (issue 42) while the dependency tree is already being touched.
7. ~~Switch `war` → `jar` (issue 28)~~ — **done ahead of this phase**; the container image is
   still outstanding.

**Done when:** `./mvnw verify` is green on Spring Boot 4.1.1 / Java 21 with zero deprecation
warnings, and `/actuator/health` reports the database.

---

## Phase 2 — Architectural restructuring

The design is specified in [target-architecture.md](target-architecture.md). This phase executes it.
Order matters — each step is independently shippable.

### 2.1 Configuration and cross-cutting concerns (low risk, high leverage)

* One `@ConfigurationProperties("filemanagement")` tree replacing all `@Value` injection (issue 27).
* JPA auditing (`@CreatedDate`, `@CreatedBy`, …) replacing hand-set `LocalDateTime.now()` and the
  `entityManager.getReference(User.class, …)` idiom (issues 23, 24). *The timestamps are
  Hibernate's since the architecture pass, and instants in the installation's zone since 2.2.0.*
* An `@Around` aspect or a servlet filter replacing the sixty copies of the logging preamble
  (issue 25), merged with `LoggingInterceptor`.
* `ActionHistory` written by an aspect on annotated service methods rather than by hand.
* One RFC 9457 `ProblemDetail` advice replacing `GlobalApiExceptionHandler`, with correct status
  codes for `AccessDeniedException` and no message leakage (issue 15).
* One generic `PageResponse<T>` replacing the six `*PageDTO` classes (issue 46).
* `messages.properties` + `MessageSource` for the Persian UI strings (issue 26).

### 2.2 The storage port — **done** (1.6.0)

Introduce `BlobStore`, `StorageKey`, `StoredBlob` exactly as specified in
[target-architecture.md](target-architecture.md#the-storage-port), and reimplement
`FileStorageFileSystemService` as `FilesystemBlobStore` behind it — including the path-containment
check that is currently missing (issue 16) and the broken `load` guard (issue 4).

Write the **storage contract test** now, as an abstract JUnit class. `FilesystemBlobStore` is its
only subject until Phase 4 adds a second one.

> **Half of this was pulled forward into
> [Phase 7.1](#71-first-decouple-the-storage-key-from-the-structure--done)**: the `storage_key` column and
> the key → path mapping, because folders cannot become the structure while the structure *is* the
> path on disk. What was left here - the interface itself, the containment check, the guards and
> the contract test - shipped in 1.6.0.
>
> **What shipped**, in `com.hnp.filemanagement.storage`: `BlobStore` (`put`, `open`, `exists`,
> `delete`, `deleteDirectory`), `StorageKey` (a relative path with no leading slash, no
> backslash, no empty or relative segment - the rule every backend shares, so that one key never
> means two objects), `StoredBlob` (the byte count and SHA-256 of what was actually written) and
> `FilesystemBlobStore`. `FileStorageService` and `FileStorageFileSystemService` are gone: their
> path-shaped half — `save(address, file, version, extension)`, `load(...)`, `createDirectory(...)` —
> had no caller left in the application once files were addressed by key, and it was the part an
> object store could never implement. `BlobStoreContractTest` is the abstract class; the
> filesystem contributes a subject and keeps its own test for what is true of a filesystem alone
> (the root's trailing separator, nothing written outside the root, a failed write leaving
> nothing behind).
>
> **Two deviations from the specified interface**, both deliberate: `presignedGet` and `copy` are
> not there. Neither has a caller, and neither can be tested honestly against a filesystem - they
> arrive with the S3 adapter in Phase 4, where the contract test is what they have to satisfy.
> And `deleteDirectory` is on the port although it is not about a single key: a whole-file delete
> needs it, both kinds of store can do it (one walks a directory, the other lists a prefix), and
> leaving it out would put the caller back to knowing which kind of store it holds.
>
> **No change on disk, in the database, or on the wire**: the same bytes at the same keys,
> the same refusals. Every `storage_key` in the production-shaped database was checked against
> the new key rule before the change shipped - 1370 of them, none refused.

### 2.3 Domain restructuring — two-phase write **done** (1.6.1), mappers and re-slice **done** (2.1.0)

* ~~Re-slice packages by feature (`catalog/`, `file/`, `identity/`, `storage/`, `audit/`, `shared/`)~~
  — **done** (2.1.0). As shipped: `audit`, `file`, `folder`, `identity` (with `security/` and
  `bootstrap/`), `settings`, `storage` and `shared` (`config`, `domain`, `exception`, `util`,
  `validation`, `web`); a feature holds `domain/` (entities, services, their DTOs and its mapper),
  `persistence/` (repositories) and `web/` (`*Controller`, `*Resource`, `*Api`). DTOs sit in
  `domain/` rather than `web/` because the services return them - the layering of
  [target-architecture.md](target-architecture.md#layering), where they would not, is issue 18's
  work. Every class moved with its history (a rename, not a rewrite); tests sit in the package of
  what they test. `MessageBundleTest` finds the controllers by annotation now, not by directory.
* Collapse `controller/` + `resource/` + `api/` into a Thymeleaf surface and a single versioned REST
  surface (issue 18). The `/resource/**` endpoints become part of `/api/v1`, called by the pages with
  the session cookie.
* ~~Introduce the two-phase write with `TransactionSynchronization` (issue 3)~~ — **done**
  (1.6.1, `V2.13`).

  > **What shipped.** `StorageWriter` is now the only way into `BlobStore.put`: it commits a note
  > in `file_storage_write` in a transaction of its own *before* the bytes are written, writes
  > them, and registers a `TransactionSynchronization` that removes them again if the transaction
  > rolls back and clears the note whichever way it ended. `StorageSweeper` — the application's
  > one scheduled job — settles the notes nobody was alive to clear against
  > `file_details.storage_key`: bytes a revision claims stay, bytes nothing claims go.
  >
  > **Two deviations from what this line asked for**, both deliberate.
  >
  > *No `status` column on `file_details`.* A status would only ever be observable if the
  > promotion to `ACTIVE` happened in a transaction of its own, after the commit - which opens a
  > window of its own (committed row, unpromoted status) and makes a stored file invisible to
  > every read until a second transaction succeeds. The note is the same knowledge held where it
  > belongs: a row about a write in flight, in a table whose rows all are, rather than a column on
  > a table of files that is `ACTIVE` in every row but the broken ones. It also needs no filter on
  > any read query, which was the other half of that column's cost.
  >
  > *No staging key.* The bytes go to their final key. A staged key promoted on commit has a
  > window between the rename and the commit, so it moves the failure rather than removing it, and
  > it would hide every freshly uploaded file from everything until its transaction committed -
  > including from the request that uploaded it.
  >
  > **The delete path was left as it is**: rows flushed first, bytes removed last, best effort, a
  > failure logged and counted into the audit row. Deferring the removal to after the commit is
  > what issue 3 suggests, and it cannot report what it failed to remove to the operation that
  > asked for it - the tree delete's audit row says how many directories were left behind - nor be
  > observed by a test that rolls back. `docs/arch.md` §5 records the trade.
* `@ManyToOne` → `LAZY` with explicit `@EntityGraph`s, and projection DTOs for the list pages
  (issue 20). ~~Replace `ModelConverterUtil` with per-feature mappers (issue 29)~~ — **done**
  (2.1.0): `UserMapper`, `RoleMapper`, `FileMapper`, `ActionHistoryMapper`, and `FileNames` for
  the one helper that was not mapping at all.

### 2.4 Authorization

* Collapse `PermissionEnum` into coarse verbs (issue 19), with a migration mapping existing
  permission rows onto the new set.
* Add `AccessPolicy` and call it from the domain services — this is what closes the private-file
  disclosure (issue 14).
* Sniff uploaded content with Tika and store the *sniffed* type, not the client's claim (issue 12).
* Force `attachment` except for a render-safe allow-list, add `nosniff` and a CSP (issue 13).
* Fix the Active Directory provider to throw rather than return `null` (issue 8).

**Done when:** one REST surface, one error shape, one storage port, resource-level authorization
enforced in the domain, and the storage contract test green.

---

## Phase 3 — PostgreSQL migration — **done**

> **Run [Phase 7](#phase-7--nested-folders-replace-the-taxonomy) first.** This phase's whole strategy
> is a fresh baseline rather than a portable rewrite (§3.2), and a baseline written while
> `general_tag`, `file_category`, `file_sub_category` and `main_tag_file` still exist would carry
> four tables into a new schema for the sole purpose of dropping them shortly after — along with
> their data migration, their indexes and their foreign keys. Phase 7 also removes the
> `file_path` / `relative_path` columns this phase would otherwise have to translate.
> — Phase 7 is done; this phase can start whenever it becomes a priority.

**Target: PostgreSQL 17** (the driver in the Spring Boot 4.1.1 BOM is `postgresql` 42.7.13).

### 3.1 The blocker

`@Table(name = "user")` (issue 30). `user` is reserved in PostgreSQL. Rename the table to `app_user`
in the migration and update `@Table`. Do not solve it with quoted identifiers.

### 3.2 Strategy: one release that runs on both, then a cut-over that is only data

> Rewritten after 1.4.0. The plan below supersedes the earlier "V2.0 baseline" wording: `V2.x`
> has meanwhile been used by seventeen MySQL migrations (`V1.0`–`V2.10`), so the PostgreSQL
> baseline is **`V3.0`**, and the numbering says which side of the cut-over a file belongs to.

The whole risk of a database move is a release that runs *only* on the new database: if anything
is wrong on the night, there is no way back but a restore. So the move is made in three
releases, and only the middle one is the actual cut-over:

| Release | Runs on | What it does |
|---|---|---|
| **A — neutralise** (a normal 1.x release) | MySQL | every schema and code change that PostgreSQL needs, made *on MySQL* through ordinary `V2.x` migrations, so that the code no longer says anything MySQL-specific |
| **B — dual** (`2.0.0`) | MySQL **or** PostgreSQL, chosen by the JDBC URL | the PostgreSQL baseline `V3.0`, the driver, the vendor-specific Flyway location, the test suite running against **both**; nothing else. This is the jar that is running during the cut-over, and the one that rolls back by changing one property |
| **C — PostgreSQL only** (`2.1.0`) | PostgreSQL | the MySQL driver, `flyway-mysql`, `MySqlSupport` and `db/migration/mysql` go; from here migrations are `V3.x` and PostgreSQL-only (`TIMESTAMPTZ`, full-text search — issues 24, 21 — come *after* this, not with it) |

The window between B going live on PostgreSQL and C is the rollback window. Do not add
migrations during it: every one would have to be written twice.

### 3.3 Release A — what to neutralise on MySQL first — **done** (1.7.0)

Each is an ordinary migration plus a code change, shipped and verified on MySQL, so that the
cut-over changes no behaviour:

| Change | Why | Status |
|---|---|---|
| `RENAME TABLE user TO app_user`; `@Table(name = "app_user")` | `user` is reserved in PostgreSQL (issue 30); quoting it would spread into every native query and every operator's `psql` session | **done**, `V2.14`; all 22 foreign keys follow the table with their names and rules (`PortableSchemaMigrationTest`, on a database that already holds rows) |
| `file_details.file_size INT` → `BIGINT`; the field `Integer` → `long` | issue 6; a type change on MySQL now, so the PostgreSQL baseline is not the first place the entity meets a wider column | **done**, `V2.15` |
| every search `LIKE` on user text becomes `UPPER(column) LIKE UPPER(CONCAT('%', :term, '%'))` (21 places in the repositories; the path-prefix `LIKE`s stay as they are) | MySQL's `utf8mb4` collations compare case-insensitively and PostgreSQL's `LIKE` does not; without this, a search that finds `Report` today stops finding it on `report` after the move. Made on MySQL first so the behaviour is the same on both, and the queries stay JPQL | **done**. `UPPER` rather than the `LOWER` first written here: it is what Spring Data's `IgnoreCase` renders, so one functional index per column serves every lookup |
| equality lookups on names (`username`, role, tag and file names, a format's extension) compare through `UPPER`; each case-insensitive unique constraint is listed for an `upper(column)` index in `V3.0` | the collation makes `=` and every `UNIQUE` on text case-insensitive on MySQL, not only `LIKE`: without this, signing in as `admin` for `Admin` stops working and `Report` and `report` can share a folder ([issue 86](issues.md#86-case-insensitive-equality-and-uniqueness-come-from-the-mysql-collation-and-release-a-plans-only-for-like--s2)) | **done** for the queries; the indexes are release B's |
| an empty search is the empty string, never `NULL`: the four list queries say `:search = ''` | a `NULL` bound into `LIKE CONCAT(...)` has no type PostgreSQL accepts, and every list page failed with an empty box ([issue 87](issues.md#87-an-empty-search-box-is-a-null-postgresql-cannot-type--s1-for-the-migration)); found while verifying this release on PostgreSQL | **done** |
| the one native query (`findIdsWhoseTagsDisagreeWithTheFolders`) checked against PostgreSQL syntax | it is plain SQL-92 (`LIKE CONCAT`, subselects) and should pass unchanged; the check is a test in release B, not a rewrite | **done early**: it runs on PostgreSQL 16 and 18, and now compares names through `UPPER` |
| `# comments`, `ENGINE`, `AFTER`, `AUTO_INCREMENT` in `V1.0`–`V2.13` | left alone: they never run on PostgreSQL (3.4) | - |

Nothing here is user-visible except the case-insensitive search, which is what users already
have.

**How release A was verified.** On MySQL the whole suite, plus `PortableSchemaMigrationTest` (the
two migrations applied to a database that already holds accounts, a grant and a file),
`PortableQueriesTest` (every rewritten query, each name stored in one case and asked for in
another) and `FormSignInTest` (sign-in through the real chain, `admin` for `Admin`). None of the
case tests can fail on MySQL - the collation answers them either way - so they were also run on
**PostgreSQL 18.4 and 16.14** through a temporary harness (a `DataSource` bean pointing at a
throw-away container, the schema built by Hibernate from the entities, the root folder seeded by
hand; not committed): `PortableQueriesTest`, `UserRepositoryTest`, `FileInfoRepositoryTest`,
`FileServiceTest`, `UserServiceTest`, `RoleServiceTest` and `FormSignInTest` - 102 tests - pass,
but for two that assert constraints only the migrations create. With `UPPER` stripped from the
written queries, the eight `PortableQueriesTest` cases that depend on it fail there - every one
but the derived `IgnoreCase` tag lookups and the size and empty-term cases - which is what shows
they test something. That run is also what found issue 87.

**What it leaves for release B, learned on the way:**

* **Write `V3.0` from `schema.md`, not from Hibernate's DDL.** The entities are not the schema:
  `uq_file_info_name_per_folder` and `uq_file_details_version_format` exist only in the
  migrations, and Hibernate's generated DDL made `updated_at` (an `@UpdateTimestamp`) `NOT NULL`
  where every table has it nullable - a seed row without it was refused. `validate` checks
  neither.
* **One support class chooses the database.** A PostgreSQL sibling of `MySqlSupport` cannot
  override `spring.datasource.*` from a subclass - both `@DynamicPropertySource` methods register
  the same keys and the MySQL one won - so the choice (`-Ddb=postgresql`) belongs inside one
  class that starts one container.
* **Digit, accent and half-space folding** is a decision still to take (issue 86): MySQL finds
  `۱۴۰۳` when `1403` is typed, PostgreSQL will not.

### 3.4 Release B — the dual-database jar — **done** (2.0.0)

**Migrations by vendor.** Flyway's `{vendor}` placeholder picks the directory from the driver:

```
src/main/resources/db/migration/
├── mysql/          V1.0 … V2.13, V2.14+ (release A), V2.16 - V2.18 (1.8.0)  ← moved, unchanged
└── postgresql/     V3.0__Baseline.sql
```

```properties
spring.flyway.locations=classpath:db/migration/{vendor}
```

`V2_17__Fill_Search_Keys_And_External_Ids` is a Java migration, in the package `db.migration`;
it moves with the rest, to `db.migration.mysql`. PostgreSQL never runs it - the copy brings the
values it wrote.

`V3.0__Baseline.sql` is the schema **as it stands after release A**, written by hand in
PostgreSQL syntax — `docs/schema.md` is the specification and `spring.jpa.hibernate.ddl-auto=validate`
on start-up is the check. Seed rows (`Home`, `ADMIN`, the permission catalogue, `app_setting`,
the content catalogue) are in it too, so that an empty PostgreSQL boots to a working application
exactly as an empty MySQL does.

| MySQL (as it is) | PostgreSQL `V3.0` |
|---|---|
| `INT AUTO_INCREMENT` | `INTEGER GENERATED BY DEFAULT AS IDENTITY` (the entities use `IDENTITY`; unchanged) |
| `DATETIME` | `TIMESTAMP` — *without* time zone, so `LocalDateTime` keeps its meaning; `TIMESTAMPTZ` is issue 24, a later `V3.x` |
| `TINYINT(1)` / `INT` flags | the one `boolean` field becomes `BOOLEAN`; `enabled` / `state` integers stay `INTEGER` (issue 22 is separate) |
| `ENGINE`, `CHARSET`, collations | dropped; the database is created `ENCODING 'UTF8'` |
| `LIKE` search | as after release A; `tsvector` (issue 21) is a later `V3.x` |
| indexes and constraints | the same set, the same names, so `schema.md` describes both |
| `folder.path` indexed for prefix `LIKE` (every subtree and folder-access query) | the index declared `varchar_pattern_ops`, or the column `COLLATE "C"` - under any other collation PostgreSQL cannot use a B-tree for `LIKE 'prefix%'` and those queries become sequential scans (Phase 6.1 left this to be decided here) |
| case-insensitive unique names | a unique index on `upper(column)` - the expression the queries use - for each constraint listed in [issue 86](issues.md#86-case-insensitive-equality-and-uniqueness-come-from-the-mysql-collation-and-release-a-plans-only-for-like--s2), under its existing name |
| the database's locale | `ENCODING 'UTF8'` with a UTF-8 `LC_CTYPE` (`en_US.utf8`, or ICU): under `C`, `upper()` folds ASCII only, and a name with an accented capital would stop matching |
| the search keys (`search_*`, 1.8.0), `utf8mb4_bin` on MySQL | plain `VARCHAR`, no collation of their own: they are folded in Java, and `=` and `LIKE` on them must compare exactly - which PostgreSQL does under any deterministic collation |
| `external_id` (`VARCHAR(36)`, ascii) | `VARCHAR(36)`, with `uq_file_info_external_id` and `uq_file_details_external_id`; a native `uuid` column is possible but would need a Hibernate type mapping, and buys nothing the index does not |
| `checksum_sha256` | `VARCHAR(64)`, nullable |
| one name per folder by its key (1.8.0) | checked by the services (`existsByFolderIdAndSearchName`, `findByParentIdAndSearchName`); a unique index on `(folder_id, search_name)` and `(parent_id, search_name)` may be added once the rehearsal shows the copied rows have no two names that fold together - MySQL accepted such pairs until 1.8.0 (a name with `ي` beside one with `ی`, for one) |

**Dependencies.** `org.postgresql:postgresql` and `org.flywaydb:flyway-database-postgresql` are
added beside the MySQL pair (removed only in C).

**Tests on both.** `support/DatabaseSupport` (it was `MySqlSupport`) points the application at
the container `support/TestDatabases` starts for the run: MySQL by default, PostgreSQL 17 under
`./mvnw verify -Ddb=postgresql`. Every database-backed test runs on both; the three that are
about MySQL itself are marked `@MySqlOnly` and skipped on a PostgreSQL run - the MySQL migrations
against rows (`PortableSchemaMigrationTest`), the history they left (`VendorMigrationLayoutTest`)
and `schema.md`, generated from MySQL until C (`SchemaDocumentationTest`). `ddl-auto=validate`
failing on either container fails the build.

**One property decides.** `FILEMANAGEMENT_DB_URL=jdbc:postgresql://…` runs the jar on
PostgreSQL; the MySQL URL runs it on MySQL. Nothing else in the environment file changes.

> **What shipped in 2.0.0**, and where it departs from the plan above:
>
> * **The move is invisible to a MySQL already migrated** - the one thing in this release a
>   production database meets. Flyway records a SQL migration by its file name, not its path; the
>   Java `V2_17` is recorded by class name and changed package (`db.migration` to
>   `db.migration.mysql`), and Flyway does not compare that name. `VendorMigrationLayoutTest`
>   writes the old name back into a migrated history and proves the database still validates with
>   nothing to run - and fails if a migration is ever put in `db/migration` itself, where it
>   would silently run on neither database.
> * **`SchemaParityTest`**, which the plan did not have. `validate` checks tables, columns and
>   types and nothing else; a unique index or a cascade left out of `V3.0` would pass it and let
>   in data MySQL refuses. The test migrates a fresh database of each kind and compares their
>   catalogues fact by fact and by name - columns (type, nullability, default, identity), primary,
>   unique and foreign keys (with the delete rule), every index, and the seed rows. The intended
>   differences are listed in it and nowhere else. It was shown to fail on a deliberately
>   removed index and a deliberately dropped cascade.
> * **Timestamps are `TIMESTAMP(0)`**, not `TIMESTAMP`: MySQL's `DATETIME` keeps no fraction of a
>   second, and a bare `TIMESTAMP` would keep microseconds - a value would no longer read back the
>   same on the two.
> * **Every foreign key column has its index on PostgreSQL too.** MySQL creates one silently for
>   any foreign key no other index starts with, named after the constraint; PostgreSQL creates
>   none. `V3.0` declares them under the same names (twenty-four), so a delete and a lookup by a
>   foreign key find the same index on either.
> * **The seed rows are what the migrations leave**, not the permission catalogue and ADMIN:
>   `DataInitializer` writes those at every start, on either database. `V3.0` seeds `Home`,
>   `Profiles` and its tag group, the public-files setting, the default upload policy with its
>   ten kinds, and the fifteen permission rows the migrations inserted with their descriptions -
>   all with the same ids, and every identity moved past them.
> * **`V3.0` refuses a database whose `upper()` folds only ASCII** (created with `LC_CTYPE 'C'`),
>   before creating anything: every case-insensitive unique name rests on it. The check is on what
>   `upper('é')` returns, not on the locale's name, which differs between Linux and Windows.
> * **One difference the suite found, in a test**: MySQL's default isolation is `REPEATABLE READ`,
>   PostgreSQL's `READ COMMITTED`. `StorageSweeperTest` had counted every journal note inside its
>   own transaction; on MySQL that transaction's snapshot hid the note of an upload still in
>   flight, and a count of zero passed by accident. The test now asks for the note it made. No
>   application code depended on the difference: the one read-modify-write that must not race,
>   a share link's download count, takes a row lock on both.
> * **The test container allows 400 connections.** PostgreSQL's default is 100 and MySQL's 151;
>   the suite keeps a dozen Spring contexts cached, each with its pool. Production runs one pool
>   (20, `FILEMANAGEMENT_DB_POOL_SIZE`), well inside PostgreSQL's default.

### 3.5 Copying the data

The bytes on disk do not move — `file_details.storage_key` is relative to `base-dir` and knows
nothing about the database. What moves is the tables, in foreign-key order, with their ids kept
(every id is referenced somewhere: `storage_key` directories, `action_history.entity_id`, the
PL/SQL clients' `file_id` / `file_details_id` columns).

**What the copy is, concretely.** Two databases with the same tables: MySQL full, and a
PostgreSQL on which release B has run once, so that `V3.0` created every table empty with the
same names and columns. Then, table by table, every row is read from MySQL and written to
PostgreSQL **with the same values, its id included**:

```sql
SELECT * FROM file_info ORDER BY id;                                    -- from MySQL
INSERT INTO file_info (id, external_id, file_name, search_name, folder_id, ...)
VALUES (5, '086d6dc8-...', 'فایل راهنمای 1', 'فایل راهنمای 1', 2, ...);    -- to PostgreSQL, in batches
```

The ids must survive because they are written down outside these tables: in the storage keys
(`files/s000/5/...`), in `action_history.entity_id`, and in the PL/SQL clients' own tables
(`file_id`, `file_details_id`). Text, dates and numbers are converted by the two JDBC drivers -
both sides are UTF-8, and `V3.0` declares the types the table below maps. The values 1.8.0 added
are copied as they are, not recomputed: the search keys, the external ids, the checksums. The
Java migration `V2_17` is never run on PostgreSQL; the rows it filled arrive filled.

**The copier: the application's own jar, with one argument** - not a separate script. Decided
over `pgloader` (which needs Linux or WSL beside the Windows host) and over a Python script (a
second language and a runtime to install on the production host, and a path the test suite does
not cover):

```
java -jar file-management.jar --spring.profiles.active=copy
```

> **As shipped in 2.0.0** (`com.hnp.filemanagement.copy`, `DatabaseCopyTest`):
>
> * **It is not the application.** Started as the application, the copy would run everything a
>   start runs against the production MySQL - `DataInitializer`'s reconciliation, the checksum
>   backfill, the sweeper. `FileManagementApplication.main` hands that argument to
>   `DatabaseCopyCommand` instead, which reads the configuration the way the service does (the same
>   `application.properties`, environment variables and external file) through a Spring context
>   with nothing in it, and copies over two plain JDBC connections. Only the command-line argument
>   selects it: an environment variable that said `copy` would turn the next service start into
>   one.
> * **Source**: `spring.datasource.*`, as for the service - it must be MySQL. **Target**:
>   `FILEMANAGEMENT_COPY_TARGET_URL`, `_USERNAME`, `_PASSWORD` - it must be PostgreSQL.
> * **Refusals, before anything is written**: the source not at exactly this jar's last MySQL
>   migration (validated, never migrated - nothing writes to the source); the target not at this
>   jar's PostgreSQL baseline (an empty target is migrated to it by the copier itself, so it need
>   not be started against first); a table on either side the copier does not know
>   (`DatabaseCopy.TABLES`; `DatabaseCopyTest` fails when a migration adds one that is not
>   listed); **a target that already holds a file** - a PostgreSQL in use, after the cut-over for
>   instance, is never emptied because a command was run twice.
> * **All or nothing, in one PostgreSQL transaction**: every table emptied (what `V3.0` seeded,
>   and the administrator a start may have written), every row copied in foreign-key order -
>   `folder` by depth, so a parent always precedes its child whatever their ids - every identity
>   set one past the largest copied id, and every table verified. A failure anywhere, or a table
>   that does not verify, rolls the whole of it back.
> * **Verification is row by row**, not by counts and sums: each table is read back from both
>   sides in primary-key order and every value digested (SHA-256), and a count or a digest that
>   differs fails the copy. It prints one line per table and exits `0` (verified and committed),
>   `1` (did not verify, rolled back) or `2` (refused). The `tools/pg-verify.sql` below is
>   therefore not needed for the data; the application checklist after it is.
> * **Tested against awkward data**: ids with gaps, a child folder whose id is smaller than its
>   parent's, a chain at depth 6, Persian names with the half-space, a four-byte emoji, a
>   three-gibibyte size, a leap-day timestamp, `NULL`s in every nullable column - read back by the
>   test itself, not only by the copier. A value PostgreSQL cannot store (a NUL character in a
>   string, which MySQL accepts) fails the copy and rolls it back whole; the rehearsal is where
>   such a row would be found.

1. **Empty what `V3.0` seeded.** The baseline inserts `Home`, the permission catalogue, the
   settings, so that an empty PostgreSQL boots; the copy brings the production rows for all of
   them, so the seeded ones are removed first (`TRUNCATE ... RESTART IDENTITY CASCADE`, on the
   target only).
2. **Copy in foreign-key order**, so no row arrives before the row it points at (as shipped:
   `DatabaseCopy.TABLES`):

   ```
   app_user → role → permission → permission_role → user_role → tag_group
   → folder (by depth: every parent before its children) → tag → role_folder → user_folder
   → app_setting → content_kind → upload_policy → upload_policy_rule
   → file_info → file_details → file_tag → file_share_link → file_storage_write
   → api_key → api_key_folder → action_history
   ```

   `flyway_schema_history` is **not** copied: PostgreSQL has its own, written by `V3.0`.
3. **Set every identity sequence past the copied ids** - otherwise the first upload after the
   cut-over is given id 1 and fails as a duplicate.
4. **Verify** (above), and refuse to commit on any difference.

The copy is run against a **rehearsal** PostgreSQL first, from a backup, days before; the night
is the rehearsal again. The bytes on disk are not touched at any point: `file_details.storage_key`
is relative to `base-dir` and knows nothing about the database.

**After the copy, the application on PostgreSQL:** starts (`validate` passes), `/actuator/health`
is `UP`, an administrator signs in, the explorer opens the deepest folder, a file stored before
1.4.0 and one after both download, a `v1` download with an API key returns 200, and an upload
lands under `files/…` with the next id.

### 3.6 Production runbook

The production host is Windows (WinSW, [deployment.md](deployment.md)); PostgreSQL 17 runs there
as a service from the EDB installer, or on a separate host — either way reachable only from the
application host and the administrator's workstation (`pg_hba.conf`, the firewall rule beside
the existing one).

**Weeks before.**
1. Release A is in production and has run for a while; searches behave (names compared through
   `UPPER(...)`, files and folders through the folded keys of 1.8.0).
2. PostgreSQL 17 installed: `ENCODING 'UTF8'`, `shared_buffers` at a quarter of RAM,
   `max_connections` above the Hikari pool, `log_min_duration_statement` on. A role
   `file_management` with `CREATEDB` for the rehearsal only, `LOGIN` afterwards. The password goes
   in the environment file as today, never in a script.
3. The nightly backup job gains a `pg_dump -Fc` beside the `mysqldump` it has, and the restore
   is rehearsed once (`deployment.md`, "Backups"). *As done:* the job dumps PostgreSQL only
   from the cut-over on (the MySQL is read-only by then, and its cut-over dump is its backup);
   the dump is proven complete on every run - every table has its data, the archive reads to the
   end - and a restore as the application's account into a new database was checked.
4. **Rehearsal:** restore last night's MySQL backup to a scratch schema, create a new, empty
   PostgreSQL database ([deployment.md](deployment.md#postgresql-the-database-and-the-copy)), run
   the copy against the two (3.5 - it migrates the target and verifies), start the application
   against the result, walk the checklist. Time it. Fix what fails and rehearse again until nothing
   does.

   **A rehearsal instance must not touch the production storage.** It reads the same
   `FILEMANAGEMENT_BASE_DIR` the service does, and a database that is a day old:
   * its sweeper would settle the journal notes the backup caught in flight - and delete the bytes
     of an upload that completed after the backup, which the rehearsal database knows nothing
     about. Start it with `FILEMANAGEMENT_STORAGE_SWEEP_ENABLED=false`;
   * an upload would write into production's `files/` under an id MySQL will hand to a real file
     later, and that file would then be refused as a duplicate; a delete would delete a production
     file. Do the reading checks (downloads) against the production storage, and the writing ones
     (upload, delete) against an instance started with an empty `FILEMANAGEMENT_BASE_DIR` of its
     own;
   * another port (`FILEMANAGEMENT_PORT`), so that it cannot be mistaken for the service;
   * sign in with a temporary administrator created in the rehearsal database only, and drop that
     database afterwards - the night copies into a new one anyway.

   > **Rehearsed on 2026-09-26**, on a development host: the MySQL a copy of a development database
   > holding production-like data (1.5.0's schema, restored from `mysqldump` into a separate MySQL
   > 8.4 and upgraded by starting 2.0.0 on it once, as production was - seven migrations, 1370
   > checksums computed, none missing), the target PostgreSQL 18.4 in Docker. The copy: **22 tables,
   > 11 063 rows, verified, 14 seconds**. An independent comparison, not the copier's own, read every
   > table on both sides: identical row by row, every identity one past its largest id, the same
   > 1370 distinct storage keys and 3 622 726 800 bytes. The application on PostgreSQL: `UP` in 18
   > seconds, `validate` passed, nothing for `DataInitializer` to change; sign-in with the username
   > in another case accepted and a wrong password refused; **all 1370 revisions downloaded through
   > `/api/v1` and every one matched its recorded SHA-256**; an upload with a Persian name and a
   > half-space got the next ids (1581 / 1594) and landed under `files/s001/1581/`, the same name
   > again and a Latin name differing only in case were refused (409), and both deletes removed
   > rows and bytes. The database was then dropped, recreated and copied again (verified, 11 s),
   > and a third copy onto it was refused because it held files. PostgreSQL 18 works as 17 does;
   > the suite runs on 17.

**The night (expect the rehearsal's time plus half).**
1. Announce; stop the service (`winsw stop`) — no uploads during the copy.
2. Final MySQL backup, kept with the date in its name.
3. Create the production PostgreSQL database, new and empty
   ([deployment.md](deployment.md#postgresql-the-database-and-the-copy)) - or drop and recreate
   the rehearsal's. The copy refuses a target that holds a file, so a database in use cannot be
   emptied by mistake.
4. Run the copy (3.5): it migrates the target to `V3.0`, copies, sets the sequences and verifies,
   in one transaction. Exit status `0` and `copy VERIFIED` are the only go-ahead.
5. Point the datasource at PostgreSQL where the service reads it (the environment file, or
   `conf\application.properties`) - **the whole URL, host, port and database, not only the
   scheme**: `jdbc:postgresql://localhost:5432/file_management?sslmode=disable` for a server on the
   same host. Start the service; the log says `Schema "public" is up to date` (at `3.0`).
6. Walk the checklist in 3.5; watch the log for `SQLGrammarException` for the first hour; the
   PL/SQL clients download one file each.
7. MySQL stays up, **read-only** (`FLUSH TABLES WITH READ LOCK` is not persistent — revoke the
   application user's `INSERT, UPDATE, DELETE` instead), for the rollback window.

**Rollback** (any time in the window): stop the service, point the URL back at MySQL, start.
Anything created on PostgreSQL in between is lost — which is why the window is short (two
weeks) and announced. **Two things first, or the rollback breaks uploads**:
1. The files uploaded in the window lost their rows but kept their bytes, under
   `files/…/{id}/` with ids MySQL has not handed out yet. MySQL's counters still stand where the
   cut-over left them, so the first uploads after the rollback would be given exactly those ids -
   and refused, because a stored object is never overwritten. Before starting on MySQL, move its
   counters past what PostgreSQL used, for each table that grew:

   ```sql
   -- on PostgreSQL: SELECT MAX(id) + 1 FROM file_info;  (and file_details, folder, action_history, ...)
   -- then on MySQL, with those numbers:
   ALTER TABLE file_info AUTO_INCREMENT = 1601;
   ALTER TABLE file_details AUTO_INCREMENT = 1614;
   ```
2. List what the window created, for the people who will have to upload it again:
   `SELECT id, file_name, created_by, created_at FROM file_info WHERE id > <file_info's MAX(id) at the cut-over>;`
   on PostgreSQL, before it is left behind. After the window: release C, the MySQL grants and service go, the backup
job drops `mysqldump`, and `deployment.md` describes PostgreSQL only.

**Done when:** release C is in production, the suite runs against PostgreSQL only, the copied
data has been verified with the script, `schema.md` is generated from PostgreSQL, and the MySQL
service is decommissioned. **All of it true since 2026-09-30** (2.5.0 in production, MySQL off).

---

## Phase 4 — S3 as a storage backend

**Target: AWS SDK for Java v2** (`software.amazon.awssdk:bom`, the current 2.x pinned when the
work starts), which talks to S3 and to every self-hosted store that speaks its protocol -
SeaweedFS, Ceph RGW, RustFS, Garage. The plain SDK, not Spring Cloud AWS: five operations do not
need the extra abstraction.

This phase makes the application a **client** of an object store. It has nothing to do with the
v2 API's buckets, which are a view of the folder tree offered to callers
([9.0](#90-first-two-different-things-were-both-called-s3-compatible), [9.10](#910-an-s3-compatible-mode--in-progress-290---2120-authentication-objects-listing)).

### Where this stands (2.6.0)

**The adapter is written; production still stores on the filesystem.** `S3BlobStore` and the
setting that chooses it (`filemanagement.storage.backend`, `BlobStoreConfig`) are in 2.6.0, tested
against SeaweedFS - the storage contract and the whole application (4.7, step 2). What made that a
second implementation and nothing more:

* **One port for every byte** (`BlobStore`, Phase 2): nothing outside `FilesystemBlobStore`
  touches the filesystem, so S3 is a second implementation of five methods and nothing else in
  the application changes. Its promises are `BlobStoreContractTest`, which `S3BlobStore` passes.
* **One opaque key per object** (`file_details.storage_key`), never rebuilt from the folders: a
  rename or a move touches no byte, which is exactly the shape an object store wants.
* **A checksum for every revision** (1.8.0, issue 7): what proves an object arrived whole.
* **Writes that cannot outlive their transaction** (`StorageWriter`, `StorageSweeper`):
  store-agnostic.
* The staging key and the server-side `copy` an earlier draft of this phase planned are
  obsolete: roadmap 2.3 decided on writing to the final key and a journal.

### 4.1 Decisions: one bucket, the keys unchanged

**One bucket for the whole application, one per environment** - `file-management-prod`,
`file-management-staging`, named in `filemanagement.storage.s3.bucket`. Not a bucket per
top-level folder:

* **the storage key is independent of the folders on purpose** (Phase 7.1). With a bucket per
  top-level folder, moving a file from one to another would copy its bytes between buckets -
  the one thing a move must never do here;
* top-level folders are created and renamed by people, from a page; a bucket is created by
  whoever administers the store, under naming rules a Persian folder name cannot meet, and a store
  caps how many there are;
* access policy, encryption, versioning, lifecycle and backup are set once, on one bucket.

**Every object's key is its row's `storage_key`, byte for byte** (still so after 12.5 and 12.6, which
change what the rows hold, not this rule) - `files/s000/123/report/v1/report.pdf`,
and the older layouts' keys as they are. So **no migration and no schema change**: the copy
writes each object where the row already says it is, and switching the backend is a setting.
An optional `filemanagement.storage.s3.prefix` puts the whole key space under a prefix, for a
bucket shared with something else; empty by default.

### 4.2 Versions and formats in the bucket

**Nothing about them changes.** A version and a format are rows, not storage features: each
`file_details` row - one format of one version - has its own `storage_key`, so it is one object:

```
files/s000/123/report/v1/report.pdf     version 1, pdf
files/s000/123/report/v1/report.docx    version 1, docx - another format of the same version
files/s000/123/report/v2/report.pdf     version 2
```

Uploading a version or a format writes a new object and never replaces one (`put` refuses an
existing key, in the contract). Deleting a revision deletes its object; deleting the whole file
deletes the prefix `files/s000/123/` (with the trailing `/` - see 4.3). The file history, the
checksums and the external ids stay in PostgreSQL, where they are today.

**The bucket's own versioning is not the application's versions.** It is switched on as a safety
net - an object deleted or overwritten by mistake, by a person or a bug, can be brought back for
a while (4.5) - and the application never reads it.

### 4.3 `S3BlobStore`

* `put` - computing the SHA-256 and the byte count on the way through, as `FilesystemBlobStore`
  does, and sending `x-amz-checksum-sha256` so a store that checks it refuses a damaged upload.
  **Built (2.6.0) without changing the port:** an object store wants the length before the first
  byte, so up to one part (`part-size-mb`, 16) is read first - a file that ends within it is one
  `PutObject`, a larger one a multipart upload of parts that size, one part in memory at a time.
  A `HeadObject` first keeps "never overwrite" true.
* `open` - `GetObject`, streamed; `exists` - `HeadObject`; `delete` - `DeleteObject`, a 404
  from `HeadObject` first answering `ResourceNotFoundException` as the contract demands.
* `deleteDirectory(prefix)` - `ListObjectsV2` and `DeleteObjects` in batches of 1,000. **List
  with the prefix and a trailing `/`**, or deleting `files/s000/12` takes `files/s000/123` with
  it.
* Path-style addressing (`forcePathStyle(true)`) - every self-hosted store needs it.
* A key that would leave the store's space (`..`, a leading `/`) is refused, as the contract
  requires of every implementation, although a bucket has no directory to escape.

`BlobStoreContractTest` runs against the store chosen in 4.6 in a Testcontainers container,
beside the filesystem.

### 4.4 Moving the bytes: two passes and a short window

**A revision never changes after it is written** - it is created, and one day perhaps deleted.
So almost everything can be copied **while the service runs**, and the maintenance window only
has to catch up. No `TieredBlobStore`, no column saying where each row lives.

1. **The copy tool** - a `storage-copy` profile of the application itself, like the database copy
   of 3.5: it starts no web server, walks `file_details` in id order and, for each row, reads the
   file, checks its SHA-256 against `checksum_sha256`, uploads it to the same key, and verifies
   what the store now holds (size from `HeadObject`, and the checksum - from the store if it keeps
   `x-amz-checksum-sha256`, otherwise by reading the object back). **Above one part the store's
   checksum is composite** (found in 2.7.0, on a 1 GB file: `...=-64`): the SHA-256 of the parts'
   SHA-256s, one after another, then `-n` for n parts - not the file's, so it is never compared with
   `checksum_sha256`. The tool computes the same from the file and the part size it uploads with
   (`S3BlobStoreTest` pins the formula), and compares that; the file's own SHA-256 it checks on the
   way in. Most files are above 16 MB, so this is the common case, not the exception. **Resumable**: an object
   already there with the right size and checksum is skipped. Parallel, with a report at the end
   and a non-zero exit status on any row it could not copy or verify. It copies in both
   directions, which is what makes the rollback below possible.
2. **First pass, service running**: everything.
3. **The window** (minutes): stop the service; a second pass copies only the rows added since the
   first and deletes the objects whose rows were deleted since; a full verification of every row
   against the bucket (count, size, checksum); `filemanagement.storage.backend=s3`; start;
   download a few files, old and new.
4. **Rollback**: the storage directory is left untouched and read-only for a few weeks. Going back
   is the tool run the other way for what was written since, and `backend=filesystem`.
5. After those weeks: the directory is archived and removed from the host.

> **As shipped in 2.8.0** (`storage.copy`; the manual and the runbook are
> [storage-copy.md](storage-copy.md)):
>
> * **It is not the application**, as the database copy of 3.5 was not:
>   `FileManagementApplication.main` hands `--spring.profiles.active=storage-copy` (the argument,
>   never an environment variable) to `StorageCopyCommand`, which reads the service's own
>   configuration through an empty Spring context - no Flyway, no reconciliation, no sweeper, no
>   web server - and logs to `logs/storage-copy/`, never into the running service's file. The
>   rows are read through one small read-only pool; nothing writes to the database.
> * **Three modes, both directions** (`direction=to-s3 | to-filesystem`, no default): `copy` copies
>   what the target lacks and checks what it has, deleting nothing - safe while the service runs;
>   `verify` writes nothing and checks every revision, and counts the objects no row names; `prune`
>   deletes those, only with `confirm=true`, never more than `max-prune` (100), never one a write in
>   flight names (`file_storage_write`, read after the listing and before the rows), never one
>   written within `quiet-minutes` (60). Exit status `0`, `1` (a line in the report for each
>   revision), `2` (refused, nothing touched).
> * **Verified before visible** (`CopyableStore.copyIn`, both stores, `CopyableStoreContractTest`):
>   the bytes are hashed as they are read and the object is made visible only if they hash to the
>   row's `checksum_sha256` - on the filesystem a temporary name renamed into place, in the bucket a
>   `PutObject` carrying the checksum, or a multipart upload whose parts each carry theirs and which
>   is completed only after the whole has hashed right, aborted otherwise; the store must then
>   report the size and the checksum - the object's, or the composite of the parts - that were
>   sent. The verified SHA-256 is kept with the object (`x-amz-meta-sha256`), so a later run
>   recognises a multipart object without reading it back (`deep-verify=true` reads everything
>   anyway). A source whose bytes are not the row's is reported (`SOURCE_CORRUPT`) and not copied.
> * **Why the prune is part of the window, not a tidy-up**: a version number is `MAX + 1`, so
>   deleting a file's latest version and uploading again reuses its key. An object the first pass
>   copied for a revision deleted since would then be in the bucket at the new upload's key, and
>   the upload refused as a duplicate.
> * **Rehearsed** on the development data and a local SeaweedFS (versioning on): 1,368 revisions,
>   3.45 GB - first pass 9 min 20 s with 4 threads, second pass 3 s, verify 6 s, a read-back of
>   every object 3 min 49 s, the way back into an empty directory 4 min 55 s with 8 threads and its read-back 1 min 23 s - byte-identical to the original (`diff -r`); two rows whose files
>   were already missing from the directory reported, as they must be. Tests: `StorageCopyTest` (every scenario on real rows, a real root and
>   SeaweedFS), `StorageCopyCommandTest` (the refusals, end to end), `CopyableStoreContractTest` on
>   both stores - each guard checked by removing it.

### 4.5 The bucket, backups and operations

* **Private**: no public access; the application's credentials allowed only `GetObject`,
  `PutObject`, `DeleteObject` and `ListBucket` on this one bucket.
* **Versioning on**, with one lifecycle rule over the whole bucket: non-current versions
  removed after 30 days, expired delete markers removed, incomplete multipart uploads aborted
  after a day - the safety net of 4.2 (`deploy/seaweedfs/README.md`, "The bucket"). Never an
  `Expiration` in days: it would remove the *current* files - and SeaweedFS stamps it on each
  object as it is written, so taking the rule away later does not save them (its issue #11183).
* **Server-side encryption** where the store offers it.
* **Backups change**: `deployment.md`'s backups copy the storage directory; they become a
  replication or a scheduled mirror of the bucket to a second store or site (`rclone sync`,
  `weed filer.backup`, `mc mirror` - by the store chosen), beside `pg_dump` as now. A restore
  needs the database and the bucket from the same moment, which versioning makes possible.
  **Written (2026-10-02)**: the application's server dumps its database at 01:00 as now, without
  the file step; the object store's server dumps the filer's database and mirrors the bucket at
  02:30 - nightly only what is new, weekly a full pass that moves deletions into a dated folder
  kept 13 months, longer than the oldest dump - since a stored object never changes, a dump is
  consistent with any mirror that has every object it names
  ([deployment.md](deployment.md#on-the-s3-backend--two-servers-one-pair),
  [deploy/seaweedfs](../deploy/seaweedfs/README.md#backups)). **Still to do: a restore rehearsed**
  from it, before the window.
* A `BlobStore` health indicator (`HeadBucket`) in `/actuator/health/readiness` - in the
  aggregate since 2.6.0, in readiness itself only since 2.7.3 (issue 104) - and timers
  tagged `backend=s3|filesystem` on every port operation.
* Later, optionally: downloads by pre-signed URL (`response-content-disposition` set as
  `ContentDispositions` does), taking the bytes off the application. Recording downloads (9.2)
  then happens before the redirect.

### 4.5.1 The lifecycle rule: stored, not yet seen carried out

**Open, and to be settled before the cut-over.** The rule is made (2026-09-30, in the admin UI)
and read back exactly as intended - but that SeaweedFS *acts* on it has not been seen. In
SeaweedFS the rule is carried out by the maintenance worker (`weed worker`, its S3 lifecycle job;
`NoncurrentVersionExpiration` since 4.18), which walks the filer's metadata log - so the
`worker` service of `deploy/seaweedfs` is required, not optional, and the log must reach back
further than the 30 days. If the rule is never carried out, every deleted or replaced file keeps
its bytes forever: the bucket grows by everything ever deleted.

**The test**, on the local stack, in a bucket of its own (`lifecycle-test`) so that nothing real
is involved, with the same rule but `NoncurrentDays` 1:

1. Put `a.txt` twice (the first becomes non-current); put `b.txt` and delete it (a delete marker
   over a non-current version); start a multipart upload of `c.bin` and never complete it.
2. Write down `list-object-versions`, `list-multipart-uploads` and the volume sizes in the admin
   UI.
3. After a day and a little more, and once the admin UI shows the lifecycle job has run: `a.txt`
   has one version; `b.txt`'s old version is gone and then its marker (possibly a run later);
   the multipart upload is gone. After a vacuum (the worker's job, above the garbage threshold of
   0.3) the volume is smaller.

**The outcome goes here and into `deploy/seaweedfs/README.md`.** If the rule is carried out: the
30 days stand, and the check becomes a line in the monthly look at the bucket. If it is not, or
only partly: a scheduled job does it instead - `ListObjectVersions` and `DeleteObject` with the
version id for every non-current version older than 30 days, `AbortMultipartUpload` for anything
a day old - from the `operator` key, run by the host, not by the application.

### 4.6 Which store: a proof of concept first

**The workload**: many files, of every size, averaging about 100 MB - tens of terabytes in a few
years, before versions and formats. So what decides is durability and **how much raw disk a
terabyte costs** (three replicas is 3x; erasure coding 4+2 is 1.5x), then how much operating it
takes. What the application needs of the protocol is small - `PutObject` and multipart upload,
`GetObject` with `Range`, `HeadObject`, `DeleteObject(s)`, `ListObjectsV2` with a prefix,
`HeadBucket`, path style - and every candidate has it.

Checked 2026-09-30:

| Store | Licence, maturity | Redundancy | Versioning, lifecycle, object lock | Operating it | Verdict |
|---|---|---|---|---|---|
| **SeaweedFS** | Apache 2.0; in production use for a decade, one main maintainer and a community | replication for data being written, erasure coding (`ec.encode`) for sealed volumes - revisions never change, so most data ends up erasure-coded | versioning, lifecycle and object lock are there in current releases, but object lock was still being fixed in September 2026 (COMPLIANCE retention accepted and not enforced, issue #11333) | several processes (master, volume servers, filer, S3 gateway), light on memory; filer metadata in PostgreSQL; `vacuum` after deletions | **the choice**, subject to the proof of concept |
| Ceph RGW | LGPL; the most proven and complete (Tentacle 20.2.x, maintained, CVE fixes in 2026) | erasure coding and replication, per pool | all of it, mature; multisite replication | a cluster: 3+ nodes, 16 GB+ RAM each, real expertise to run and to repair | the choice **if** the organisation has, or will have, people who run Ceph - or passes hundreds of terabytes or several sites |
| RustFS | Apache 2.0; MinIO's design rewritten in Rust; **1.0 only on 2026-09-16** | erasure coding inline, in erasure sets and pools like MinIO | versioning, object lock, replication declared production-ready at 1.0 | one binary, a console, the simplest to run | the best fit on paper, too young for an organisation's documents today - **look again in mid-2027** |
| MinIO (community) | AGPL; maintenance mode December 2025, **archived in 2026**: no releases, no fixes, no published builds | erasure coding | all of it | simple | **excluded** - an unpatched storage server; AIStor, its commercial successor, only with a licence |
| Garage | AGPL; small and solid | **replication only** - 3x the disk | **no versioning, no lifecycle, no object lock** | the simplest of all | **excluded** at this volume |

**SeaweedFS for this installation.** Before it is final:
run the contract test against its container; check that it keeps `x-amz-checksum-sha256` (or
settle for reading back in 4.4); check bucket versioning and the lifecycle rules of 4.5 on the
release to be deployed; do not rely on object lock until the release in use enforces it; size the
cluster - three servers, masters on all three, volume servers with the disks, replication `010`
or `001` for what is being written and `ec.encode` for full, quiet volumes; put the filer's
metadata in a PostgreSQL database of its own that is backed up; schedule `vacuum`; upload and
download 1-2 GB files through the application; and rehearse a restore.

**First results (2026-09-30)**, with the compose file in
[deploy/seaweedfs](../deploy/seaweedfs/README.md) - SeaweedFS 4.48, one host, two volume servers,
the filer on PostgreSQL, the admin UI and a maintenance worker - driven by the AWS CLI:
`x-amz-checksum-sha256` **is kept and returned**, so the copy of 4.4 can verify against the store
without reading every object back; versioning with delete markers and the two lifecycle rules of
4.5 work; a multipart upload, `Range`, prefix listing, the per-bucket key scope and the refusal of
anonymous and wrongly signed requests all behave; replication `001` keeps identical bytes on both
servers. Three lessons are in the file: the filer's database needs byte collation (`C`), `weed
admin` needs an explicit `-ip` for its workers to connect, and every bucket takes its own volumes -
a disk needs room for at least six of them. Since done: the contract test against it (4.3,
2.6.0, `S3BlobStoreContractTest`). Still to do: whether the lifecycle rule is carried out
([4.5.1](#451-the-lifecycle-rule-stored-not-yet-seen-carried-out)), the application run against
the real stack, a 1-2 GB file through it, and a restore.

**Phase one runs on one host with one volume server and one data disk** (replication `000`), the
compose file rewritten and verified for it the same day: one copy of every file, so RAID 1 under
the data disk and the scheduled mirror of 4.5 are what stand between a failure and a loss; the
master creates three volumes at a time per collection instead of seven
(`WEED_MASTER_VOLUME_GROWTH_COPY_1`), six to start. A second volume server and replication `001`
are the next step, not a rebuild. The code stays store-neutral - AWS SDK, path style, nothing product-specific
- so the choice can be revisited with `rclone` and a setting.

**Also test RustFS alongside SeaweedFS (added 2027-01-01).** Because `S3BlobStore` stays strictly
store-neutral (AWS SDK v2, path-style addressing, no vendor API), RustFS (1.0.0 GA on 2026-09-16,
Apache 2.0, single binary with inline erasure coding) should be tested against the application in
addition to SeaweedFS before committing long-term — without rushing production onto it until its
production track record matures:

1. Run the S3 test suite (`S3BlobStoreContractTest`, `S3BackendTest`, `S3ScenariosTest`,
   `StorageCopyTest`) against a RustFS container (`TestObjectStores` / dedicated compose stack).
2. Verify `x-amz-checksum-sha256` retention on both single-part `PutObject` and composite
   multipart uploads (`StorageCopy` depends on it to verify without full read-back), plus 1–2 GB
   streaming uploads and `Range` downloads.
3. Verify bucket versioning, `NoncurrentVersionExpiration` lifecycle expiry, incomplete multipart
   cleanup, and a full restore drill — leaving experimental/preview features (S3 Tables, direct
   MinIO on-disk compatibility) disabled and running on a modern Linux kernel (5.15+) with
   explicit concurrency/I/O load testing (`iowait` / Tokio worker tuning) and `WARN`+ log level.

### 4.7 The steps

| # | Step | Schema change |
|---|---|---|
| 1 | Proof of concept of the store (4.6), with the contract test run against it. **Partly done (2026-09-30):** the compose file and its checks, the bucket, versioning and the lifecycle rule made, the contract test on SeaweedFS. **Left:** the lifecycle rule seen carried out (4.5.1), the application on the real stack, a 1-2 GB file through it, a restore; **and** run the same compatibility, checksum, lifecycle, and load checks against **RustFS** alongside SeaweedFS (added 2027-01-01) | - |
| 2 | **Done (2.6.0).** `S3BlobStore`, `filemanagement.storage.backend` and the S3 settings (`BlobStoreConfig`), health indicator, contract test on both backends - the S3 one against a SeaweedFS container, and the whole application on the s3 backend (`S3BackendTest`) | - |
| 3 | **Done (2.8.0).** The `storage-copy` tool, both directions, resumable, verifying - rehearsed on the development data | - |
| 4 | The bucket set up (4.5), the backup procedure written and rehearsed, a full rehearsal of 4.4 on a copy | - |
| 5 | The cut-over window; the directory kept read-only for the rollback weeks | - |

**Done when:** the contract test passes against both backends, production reads and writes the
bucket, every row's object has been verified against its checksum, the backup of the bucket has
been restored once on purpose, and the storage directory is archived.

### Not chosen: a gradual move behind a `TieredBlobStore`

An earlier draft moved the bytes in the background with no window at all: new writes to S3, a
`file_details.storage_backend` column saying where each row lives, and a composite store reading
from the right one. It costs a schema change and a store that knows two backends, and buys
minutes of downtime that the two-pass copy already brings down to a few. Worth reopening only if
the volume grows to where a second pass takes hours.

---

## Phase 5 — From taxonomy to a real folder tree

The read-only tree at `/files/tree` is the first step of this phase and is already in place.

### What the storage model actually is today

Verified against the code and the disk, not the documentation:

| Level | Directory on disk? | Where |
|---|---|---|
| General tag | **no** — it labels a category | — |
| Category | yes | `FileCategoryService.createCategory` → `createDirectory(name, false)` |
| Sub-category | yes | `FileSubCategoryService.createFileSubCategory` → `createDirectory(cat/sub, true)` |
| **Main tag** | **no** — metadata only | `MainTagFileService` has no storage dependency at all |
| File (`FileInfo`) | yes | created lazily by `FileStorageFileSystemService.save` |
| Version | yes | `v1`, `v2`, … |

So the path is `{base}/{Category}/{SubCategory}/{FileName}/v{n}/{file}.{ext}` — a main tag never
appears in it, even though every file must have one.

### 5.1 The tree view — done

`FileTreeService` + `FileTreeResource` + `/files/tree`. It presents category, sub-category **and
main tag** as folders, so the view already speaks the target model. Levels load on demand, which
matters because every `@ManyToOne` here is `EAGER`.

Read-only on purpose: no move, rename or delete. `FILE_TREE_PAGE` and `REST_GET_FILE_TREE` gate it.

### 5.2 Drag and drop

> **Unblocked differently than planned.** The premise below was that a move needs a storage port
> that can express one, because moving a node means moving bytes.
> [Phase 7.1](#71-first-decouple-the-storage-key-from-the-structure--done) removes the premise instead: once
> a stored object is addressed by a key rather than by its place in the tree, a move touches no bytes
> at all and becomes a `parent_id` change plus the one-statement path rewrite in
> [6.1](#61-choosing-how-to-store-the-tree). Do 7.1 first; then only steps 2 and 3 below remain, and
> step 1 is no longer on the critical path.

Needs a *move* operation, which the current storage port cannot express: `FileStorageService` is
path-shaped (`address`, `version`, `extension`) and has no `move`.

Order:
1. ~~`BlobStore.move(from, to)` on the port and both adapters.~~ Replaced by 7.1.
2. ~~`PUT /resource/files/tree/move`~~ **Done** as `PUT /resource/folders/{id}/move` (7.2 step
   5d): one transaction, the subtree's paths and depths rewritten, the tags re-derived, an
   `ActionHistory` row; the explorer's move dialog picks the target with the shared folder
   chooser.
3. Alpine drag handlers on the existing flat row list — it is already an ordered list with a
   `depth` on every row, which is what a drop target needs. The only part left.

### 5.3 Collapsing the taxonomy into folders

Split across two phases in the end. [Phase 6](#phase-6--two-tier-authorization-endpoint-permissions-and-folder-access)
built the `folder` table, because the same table serves both the tree and folder-level access
control and two designs for one table would have been worse.
[Phase 7](#phase-7--nested-folders-replace-the-taxonomy) is the collapse itself: folders become
authoritative, and the four levels become tags.

### 5.4 Known gap in the current view

A node whose `childCount` is zero is rendered with a disabled twisty and no explanation: clicking it
does nothing, so a branch that is simply empty is indistinguishable from a tree that is broken. On
data with empty categories or tags this reads as "the tree does not work"
([issue 50](issues.md#50-an-empty-branch-in-the-file-tree-looks-like-a-broken-one--s3)).

Fix with the rest of the tree work: keep such a node expandable, and on open render an inline
"empty folder" row rather than silently doing nothing.

## Phase 6 — Two-tier authorization: endpoint permissions and folder access

> **6.1–6.6 delivered, enforcement off by default.** `folder` exists as a mirror of the taxonomy
> (`V1.4`), `role_folder` and `user_folder` carry the grants (`V1.5`), the role edit page grants
> folders to a role, and the tree, the file list, the file page and both download endpoints all ask
> both questions. Uploading does not yet (issue 76).
> `filemanagement.folder-access.enabled` is `false` in the shipped configuration: switching it on
> before any grant exists would empty the tree for every non-administrator, so the order is grant
> first, check, then enable.
>
> What the plan below said, and what was actually built where they differ:
>
> * **`folder.created_by` is nullable.** The sketch had it `NOT NULL`, but the backfill has no
>   principal — and on a fresh database the `user` table is still empty when Flyway runs. NULL means
>   "created by a migration".
> * **The mirror is self-healing.** 6.4 accepted that a taxonomy row written straight through a
>   repository has no folder, and left the reconciliation test to catch it. That is still true, but
>   `FolderMirrorService` now also creates any missing ancestor on the spot rather than failing —
>   most existing service tests build fixtures exactly that way, and a mirror that can fail the thing
>   it mirrors is worse than one that converges.
> * **No `Home/{username}` folders yet** (6.7). They could hold nothing — a file hangs off a main
>   tag, not a folder, until 6.8 — and six of the eight usernames in this installation contain a dot,
>   which `folder.name` is documented not to allow. `USER_HOME` and `owner_user_id` stay for 6.8.
>   See [issue 74](issues.md#74-usernames-are-not-directory-safe-but-are-destined-to-become-folder-names--s3).
> * **Granting is in the UI**, as a "دسترسی پوشه‌ها" section on the role edit page rather than a
>   screen of its own: a role already carries what its holder may do, and where belongs beside it.
>   The whole tree is rendered as one indented checkbox list — it is a couple of hundred rows, and
>   the rows come back ordered by `path`, so an ancestor is always above its children. A folder
>   reached through an ancestor is marked "از پوشهٔ بالاتر" rather than offered as another box to
>   tick, because a grant already covers everything beneath it.
> * **No `is_system` flag on roles** (6.7). Still open, as is granting to an individual user —
>   `user_folder` exists and is enforced, but only roles can be granted from the UI.
>
> Verified against the real database: the backfill produced 1 root, 4/4 categories, 34/34
> sub-categories and 148/148 main tags, with no path, depth or parentage disagreeing.

The target is two independent questions, asked in this order:

1. **May this user perform this operation at all?** — the existing `PermissionEnum` per endpoint.
2. **May this user touch *this* folder?** — new, and inherited down the tree.

Both must pass. They are separate because "may upload a file" and "may upload *here*" are
different facts, and today only the first exists: anyone holding `DOWNLOAD_FILE` can download
every file in the system ([issue 14](issues.md#14-no-resource-level-authorization--s1)).

### 6.0 Why this needs a folder table first

Folder access cannot be granted against category / sub-category / main tag: they are three separate
tables with a fixed depth, and a main tag is not even a directory. A grant has to name *one* kind of
thing and inherit down an arbitrary depth.

**Do not wait for the byte migration.** Build `folder` as a mirror of the existing taxonomy, keep
the taxonomy authoritative, and put the ACL on the mirror. Making `folder` authoritative and moving
bytes is a separate, later step that carries all the risk.

### 6.1 Choosing how to store the tree

The access patterns decide this, so they come first:

| Pattern | Frequency | Where |
|---|---|---|
| Children of one node | every folder opened | tree view |
| **Every descendant of a set of nodes** | **every list, every request** | folder ACL filtering |
| Ancestors of one node (breadcrumb) | per page | detail pages |
| Move a subtree | rare, interactive | drag-and-drop |
| Depth of a node | rendering | tree view |

The second row dominates: once folder access exists, *every* file list, search and tree call has to
be restricted to the descendants of the user's granted folders. That query has to be indexable.

| Model | Descendants | Move | Cost |
|---|---|---|---|
| Adjacency list (`parent_id`) alone | recursive CTE per query | one row update | descendant filtering is a CTE inside every list query |
| **Materialised path** | `path LIKE '/1/7/%'` — one index range scan | update the subtree's paths | a denormalised column to keep correct |
| Closure table | plain join | delete + insert `subtree × depth` rows | a second table, and the most write complexity |
| Nested sets | `BETWEEN lft AND rgt` | renumbers a large part of the table | wrong choice as soon as drag-and-drop exists |

**Decision: adjacency list as the source of truth, materialised path as a derived index.**

`parent_id` carries the foreign key and the structural truth - it cannot drift, and it is what
renders one level. `path` exists purely so descendant filtering is a prefix scan instead of a CTE
in every query. Nested sets are ruled out by drag-and-drop; a closure table is defensible but buys
little here, because the tree is shallow and the extra table has to be maintained anyway.

Details that matter and are easy to get wrong:

* **Build the path from ids, not names.** `/1/7/22/` and not `/Home/MainCat/SubCat/`. A rename then
  costs nothing, and only a move rewrites paths.
* **Leading *and* trailing slash.** `/1/7/%` must not match `/1/70/…`; with the trailing slash the
  next character after `/1/7` is `/`, so it cannot.
* **MySQL index limit.** `VARCHAR(1000)` in `utf8mb4` is 4000 bytes and exceeds the 3072-byte index
  limit. The path only ever holds digits and slashes, so declare it
  `VARCHAR(1000) CHARACTER SET ascii` and the whole column indexes cleanly.
* **PostgreSQL collation.** A prefix `LIKE` only uses a B-tree index under a non-C collation if the
  index is declared with `varchar_pattern_ops`. Miss this in Phase 3 and every ACL query silently
  becomes a sequential scan. (`ltree` is the nicer native option but adds an extension dependency;
  decide in Phase 3, not now.)
* **A move is one statement**, and it must run in the same transaction as the `parent_id` change:

```sql
UPDATE folder
   SET path = :newParentPath || id || '/'            -- for the moved node
 WHERE id = :id;
UPDATE folder                                        -- and its subtree
   SET path = :newPrefix || SUBSTRING(path, LENGTH(:oldPrefix) + 1)
 WHERE path LIKE :oldPrefix || '%';
```

* `path` is derived, so add a reconciliation query that recomputes it from `parent_id` and reports
  rows that disagree. Run it in a test and expose it to an admin endpoint.

### 6.2 The table

```sql
CREATE TABLE folder (
    id             INT NOT NULL PRIMARY KEY AUTO_INCREMENT,
    parent_id      INT NULL,
    name           VARCHAR(100) NOT NULL,   -- directory-safe: no '.', ' ' or '/'
    display_name   VARCHAR(200) NOT NULL,   -- the Persian label
    path           VARCHAR(1000) CHARACTER SET ascii NOT NULL,  -- '/1/7/22/'
    depth          INT NOT NULL,            -- derived, kept for cheap ordering
    kind           VARCHAR(30) NOT NULL,    -- ROOT | CATEGORY | SUB_CATEGORY | TAG | USER_HOME
    owner_user_id  INT NULL,                -- set on a personal home folder
    general_tag_id INT NULL,                -- a general tag stays a label, now on a folder

    -- only while the taxonomy is still authoritative; dropped in 6.6
    source_type    VARCHAR(20) NULL,        -- CATEGORY | SUB_CATEGORY | MAIN_TAG
    source_id      INT NULL,

    enabled INT NOT NULL, state INT NOT NULL,
    created_at DATETIME NOT NULL, created_by INT NOT NULL,
    updated_at DATETIME NULL,    updated_by INT NULL,

    CONSTRAINT fk_folder_parent FOREIGN KEY (parent_id) REFERENCES folder (id),
    CONSTRAINT uq_folder_sibling_name UNIQUE (parent_id, name),
    CONSTRAINT uq_folder_source UNIQUE (source_type, source_id)
);
CREATE INDEX idx_folder_path   ON folder (path);
CREATE INDEX idx_folder_parent ON folder (parent_id);
```

`file_info` gains a nullable `folder_id` alongside its existing `file_sub_category_id` and
`main_tag_file_id`, written in parallel and only made authoritative in 6.6.

`uq_folder_source` is what makes the backfill idempotent and the mirror verifiable: exactly one
folder row per legacy entity, so a reconciliation query is a full outer join, not a guess.

### 6.3 Two blockers to clear before the backfill — **already cleared**

> Both were closed by `V1.3` before this phase started: it added
> `uq_main_tag_file_name_per_sub_category` and `uq_file_sub_category_name_per_category`. The
> pre-flight below was run anyway, against the real data, and found nothing to resolve — no duplicate
> sibling names at any level, and no name containing `.`, ` ` or `/`, including main tag names, which
> nothing had ever validated.

Both were found in the current schema and would have made `uq_folder_sibling_name` fail:

1. **`main_tag_file.tag_name` had `@Column(unique = true)` on the entity but no unique constraint in
   the database.** `V1.0__Initial_Setup.sql` declared none, and `ddl-auto=validate` does not check
   unique constraints - so duplicate tag names could already exist. Same class as
   [issue 33](issues.md#33-schema-and-entity-mappings-disagree--s2).
2. **`file_sub_category.sub_category_name` uniqueness lived only in application code**
   (`FileSubCategoryService.checkDuplicate`), per category. Any row inserted another way bypassed it.

So the migration starts with a **pre-flight report**, not with `CREATE TABLE`:

```sql
SELECT tag_name, COUNT(*) FROM main_tag_file GROUP BY tag_name HAVING COUNT(*) > 1;
SELECT file_category_id, sub_category_name, COUNT(*) FROM file_sub_category
 GROUP BY file_category_id, sub_category_name HAVING COUNT(*) > 1;
```

If either returns rows, they are resolved by hand first. Then add the missing unique constraints to
the legacy tables in the same migration, so the problem cannot come back while both structures are
live.

### 6.4 Running it in parallel

The taxonomy stays authoritative. `folder` is a mirror, written in the same transaction as its
source, and read only by the new tree and ACL code.

| | Writes `folder` | Reads `folder` |
|---|---|---|
| `FileCategoryService` create / update / delete | yes | no |
| `FileSubCategoryService` create / update / delete | yes | no |
| `MainTagFileService` create / update / delete | yes | no |
| `UserService.createUser` | yes - creates `Home/{username}` | no |
| `FileTreeService` | no | **yes** |
| Folder ACL | no | **yes** |
| Everything else (upload, download, lists, search) | no | no |

Rules that keep this honest:

* **One writer.** A single `FolderMirrorService` owns every write to `folder`; the three taxonomy
  services call it. Nothing else touches the table, so there is one place to audit.
* **Same transaction.** A mirror write that can fail independently is a mirror that drifts.
* **Reconciliation is a test, not a hope.** A test asserts that the mirror and the taxonomy describe
  the same tree - same count, same parentage, same names, and every `path` recomputable from
  `parent_id`. It runs on every build, against the Testcontainers database.
* **Rollback is `DROP TABLE folder`.** Nothing operational depends on it until 6.6, which is the
  whole point of building it this way.

Known risk: anything that writes the taxonomy without going through those services bypasses the
mirror - a raw `JdbcClient` DAO, a Flyway data migration, or someone using a repository directly.
The reconciliation test is what catches it; keep it running.

### 6.5 Granting access

```sql
CREATE TABLE role_folder (role_id INT, folder_id INT, PRIMARY KEY (role_id, folder_id));
CREATE TABLE user_folder (user_id INT, folder_id INT, PRIMARY KEY (user_id, folder_id));
```

A role therefore carries **both** a set of permissions (`permission_role`, exists) and a set of
folders (`role_folder`, new). A user gets folders from their roles plus any direct grant.

A grant on a folder covers everything beneath it. There is no deny rule and no per-folder verb:
one grant, inherited. Adding "read vs write per folder" later means a column on these tables, not
a new model - but do not add it before something actually needs it.

### 6.6 Enforcing it

Resolve the user's granted path prefixes **once per request** and cache them on the authentication:

```java
record FolderAccess(boolean unrestricted, List<String> grantedPaths) { }
```

* `ADMIN` authority sets `unrestricted = true` and **the folder check is skipped entirely** - no
  `role_folder` rows are needed for the admin role, and no query is issued.
* Otherwise `grantedPaths` is the set of `folder.path` values from `user_folder` and `role_folder`,
  reduced to remove any path that is already covered by a shorter one.

Two enforcement shapes, and the second is the one that is usually forgotten:

| Case | How |
|---|---|
| Single item ("open folder 22", "download file 9") | `AccessPolicy.requireAccess(principal, folderId)` **inside the domain service**, never in the controller |
| Lists (tree children, file list, search) | push the prefixes into the query: `AND (f.path LIKE :p0 OR f.path LIKE :p1 ...)`. Never fetch then filter in Java - the paging counts come out wrong |

> **As built:** the list filter is pushed into the query, but as `mt.id IN (:mainTagIds)` rather than
> a run-time list of `LIKE` predicates. The granted prefixes are turned into the set of readable main
> tags first — one indexed prefix scan per grant, and grants are few and reduced so none is a prefix
> of another — which keeps the list query a fixed, readable piece of JPQL instead of one assembled as
> a string. An empty set short-circuits in Java, because `IN ()` is not valid SQL.
>
> The single-item check comes in two strengths, which this table did not anticipate:
> `requireAccess` for anything that returns content, and `requireVisible` for opening a folder that
> is merely on the way down to a grant.

`FileTreeService` is the first consumer.

> **Changed in the build:** `getRoots()` does *not* return the granted folders. It returns the
> categories the person may read **or walk through**, so a grant in the middle of the tree can be
> navigated down to from the top, exactly as an unrestricted user would reach it. Returning the
> grants themselves as roots was the first design and it was wrong in practice: it made a granted
> sub-folder appear at the top level, which is not where it lives, and it gave two different people
> two differently shaped trees over the same data.

### 6.7 `Home`, per-user folders, and the two system roles

* One `ROOT` folder named `Home`, created by a migration, `parent_id = NULL`.
* `UserService.createUser` also creates `Home/{username}` with `kind = USER_HOME`,
  `owner_user_id = <the new user>`, and inserts a `user_folder` grant - all in the **same
  transaction** as the user, so a half-provisioned user cannot exist.
* Two system roles, marked `is_system` so the UI refuses to delete them:
  * `ADMIN` - every permission, and `unrestricted` folder access by definition.
  * `USER` - the permissions needed to upload into and read one's own folder
    (`CREATE_FILE_PAGE`, `SAVE_NEW_FILE`, `FILE_TREE_PAGE`, `DOWNLOAD_FILE`, `ACCESS_HOME`,
    `REST_GET_FILE_TREE`), and **no** `role_folder` rows - a plain user reaches exactly the
    folders granted to them personally.

Existing users need a backfill migration that creates the missing home folders and grants.

### 6.8 Making `folder` authoritative (last, and the only risky step)

> **Confirmed as the destination.** The taxonomy — general tag, category, sub-category, main tag —
> goes away, and the folder tree becomes the only structure. Everything built before then should be
> shaped so that this is a data migration rather than a rewrite.
>
> **Done ahead of the rest: the tree addresses nodes by folder id.**
> `/resource/files/tree/children?type=CATEGORY&id=26` now names `folder` row 26, not a
> `file_category` row, and the same is true of every id the page holds and every id a search hit
> reports. The taxonomy id never leaves `FileTreeService`.
>
> Two things fall out of it. The access check stopped being a translation — the id in the request
> *is* the thing being authorised, so there is no longer a step where a taxonomy row and a folder
> could disagree. And 6.8 shrinks to dropping the three tables and the two `source_*` columns,
> rather than changing the endpoint, the DTO, the Alpine component and every access check together.
>
> **The one remaining exception is a file**, which has no folder of its own until 6.8 and is still
> addressed by its `file_info` id, authorised through the tag it is filed under. That is the last
> special case in `getChildren`, and it disappears when files become folders.

Drop `file_sub_category_id` / `main_tag_file_id` from `file_info`, retire the three taxonomy tables
and the `source_type` / `source_id` columns.

> **Superseded by [Phase 7](#phase-7--nested-folders-replace-the-taxonomy)**, which does this and
> more: the four levels do not merely stop being structure, they become tags. The sketch here also
> assumed the step must move bytes, "because a main tag has no directory". Phase 7 removes that
> assumption instead — see [7.1](#71-first-decouple-the-storage-key-from-the-structure--done).

---

## Phase 7 — Nested folders replace the taxonomy

The four levels — general tag, category, sub-category, main tag — stop being structure. A folder
tree of arbitrary depth becomes the only structure, and the four levels become **tags**: labels on a
file, not places to put it.

Two things that are one thing today come apart:

| | today | after |
|---|---|---|
| **Where a file is** | category → sub-category → main tag, exactly three levels | one folder, any depth |
| **What a file is about** | the same three levels | tags, many per file |

Half of this is already built. `folder` exists and mirrors the taxonomy, the tree already addresses
every node by folder id, and folder access control is already enforced against it (Phase 6). What
remains is to make `folder` authoritative, attach files to it, and delete the taxonomy.

### 7.0 The decision behind the plan

Should the initial folder tree have the same shape as today's taxonomy?

**Yes.** It already does — that is what the mirror is — and keeping it means the migration changes no
one's mental model on the day it ships. The four levels are turned into tags *as well*, which is
strictly redundant at first (a file's folder path already says its category and sub-category), and
that is accepted on purpose: it preserves every existing way of finding a file while the folder tree
takes over, and the redundant tags can be pruned later at no risk. Reshaping the tree and cutting the
taxonomy in the same change would leave nothing recognisable to compare against if something looks
wrong.

### 7.1 First: decouple the storage key from the structure — **done**

> Shipped as migration `V2.2`. `file_details.storage_key` holds the whole relative location of
> one stored object, backfilled from `relative_path`, and `FileStorageService` gained a
> key-shaped half — `saveByKey`, `loadByKey`, `deleteByKey` — that every read and write of a
> single file now goes through. **No byte moved.**
>
> The backfill is sound because nothing renames a category or a sub-category: both services
> update the *description* only, so the stored location and the location a read used to derive
> were the same string for every existing row. The migration carries the verification query to
> confirm that against real data before deploying, and `StorageKeyTest` asserts it on generated
> data.
>
> The proof of what this buys is `StorageKeyTest.aRenameDoesNotOrphanTheBytes`: a category is
> renamed in the database with no directory touched, and the file still downloads. Before this
> step the read would have looked under the new name and found nothing.
>
> Two things came with it. The new methods resolve against an absolute, normalised root and
> refuse a key that would leave it, so the containment gap the path-shaped methods have is not
> inherited. And `FileStorageFileSystemService`'s own class comment was wrong: it said a
> revision was stored as `<name>-v<version>.<extension>` and that "a version is a file name
> rather than a directory". It never was — `save` has always built `level2Dir + "/v" + version`.

**This is the prerequisite, and the single most important step.** Today the structure *is* the path
on disk:

```
{base-dir}/{Category}/{SubCategory}/{FileName}/v{n}/{file}.{ext}
```

With folders of arbitrary depth and drag-and-drop, every folder move would then mean moving bytes on
disk *and* rewriting the denormalised `file_path` and `relative_path` on two tables. That is exactly
how files get lost.

So: add `file_details.storage_key`, backfill it to each row's current relative path, and let the
filesystem adapter map key → path. **No bytes move.** From that point a folder move is a metadata
change, and three other things fall out of it:

* it is the small, useful half of the `BlobStore` port that [Phase 2](#22-the-storage-port--done-160) wants
  anyway, so it is brought forward rather than duplicated;
* [Phase 5.2](#52-drag-and-drop) (drag-and-drop) stops being blocked on a storage port that can
  express a move;
* **a folder name no longer has to be directory-safe.** It stops being a directory name, so folders
  can be named in Persian — which `folder.name` cannot allow today, and which is also what stands in
  the way of [issue 74](issues.md#74-usernames-are-not-directory-safe-but-are-destined-to-become-folder-names--s3).

### 7.2 The steps

Each is independently shippable, and only the fourth cannot be undone.

| # | Step | Migration | Reverting it |
|---|---|---|---|
| 0 | `file_details.storage_key`, backfilled from `relative_path`; adapter maps key → path — **done** | `V2.2` | an unused column |
| 1 | `file_info.folder_id`, nullable, backfilled to the folder mirroring the file's main tag; written alongside the old foreign keys — **done** | `V2.3` | an unused column |
| 2 | `tag_group`, `tag`, `file_tag`; every file gets a tag per level it sits under — **done** | `V2.4` | `DROP TABLE` |
| 3 | **Reads move to the folder**: tree, upload, file list, search — **done**, one reader per commit: 1 API v2, 2 explorer, 3 folder access on download / file page / list / new version, 4 tree, 5 upload by `folderId` alongside the triple | — | revert the code |
| 4 | `folder_id` `NOT NULL`; drop the old foreign keys, the four taxonomy tables, and `folder.source_type` / `source_id` — **done** | `V2.8` (`V2.5` went to the content-type fix, `V2.6` to the upload policy, `V2.7` to custom content kinds) | ⚠️ **none** |
| 5 | Folder operations: **done** — uploading into a folder from the explorer (5a), create (5b), rename and delete (5c), move (5d, with any depth) | — with step 4; `V2.9` for 5d | — |
| 6 | **Any depth** (`V2.9`, 1.4.0): the three fixed levels become one kind of folder, every folder holds folders and files, a configurable depth limit, files stored by their own id (sharded since 1.5.0) — **done** | `V2.9` | ⚠️ the kinds could be restored from `depth`; files stored since cannot be moved back under names |

> **Step 1 done.** `FileInfo.folder` is set from `FolderMirrorService.folderOf(mainTag)` on every
> upload — get-or-create, so an upload into a tag that was never mirrored heals the mirror rather
> than storing a null. The backfill's own `UPDATE` is what the test runs (cut out of the migration
> file and executed against rows deliberately un-linked), and
> `FileInfoRepository.findRowsWhoseFolderDisagreesWithTheMirror()` is the reconciliation, asked
> on every build. The foreign key is `RESTRICT`, so a folder with files in it cannot be deleted by
> any route. Nothing reads the column: the whole suite, `RestContractTest` included, passed
> without another line changing, which is the test of "no behaviour change". `FileFolderLinkTest`.
>
> **Step 2 done.** `TagMirrorService` is the one writer, shaped like `FolderMirrorService`. A
> file's tags are a function of its taxonomy — category, sub-category and main tag, in the group
> of its general tag — re-derived on upload and on a main-tag rename, the one name that changes.
> The migration's three backfill statements skip what exists, so they double as a repair script,
> and `FileTagTest` runs them (cut out of the file) against files it has stripped of their tags,
> group and all, then runs them again to prove the second pass is a no-op. The v1 API round trip
> is asserted unchanged in the same test. Two things were decided while doing it, both recorded
> in §7.3 below.
>
> **Step 3, reader 1 done — the v2 object store.** `ObjectStoreService` lists a bucket from
> `file_info.folder_id`: the subtree's folders, the files in the readable ones, their versions —
> three queries, and the key is built from the subtree already in hand instead of translating
> each file's tag back to a folder and fetching its ancestry by id. A key resolves to its file by
> `findByFolderIdAndFileName` rather than by sub-category-and-tag. The write path (`put`) still
> creates files through the taxonomy triple; that is reader 5. Two rules set here for every
> reader that follows: a file without a `folder_id` is invisible to the folder read and logged as
> such (`countByFolderIsNull`), never a 500; and equivalence is asserted against the taxonomy
> rows themselves, not against the previous implementation — `ObjectStoreFolderReadTest` builds
> the expected key of every stored version from the category, sub-category, tag and file rows and
> compares. The order for the rest: 2 explorer, 3 folder access in `FileService` (download, list,
> search), 4 tree, 5 upload with `folderId` alongside the triple.
>
> **Step 3, reader 2 done — the explorer.** `FolderContentService` lists a folder's files by
> `findByFolderId`, counts the files of every child by folder id in one grouped query (no more
> splitting children by kind), and searches within `readableFolderIds(access)` ∩ the scope's
> subtree — folder ids, where it used to intersect main-tag ids and then translate each hit's tag
> back to a folder. A hit's folder now arrives with the row (`JOIN FETCH f.folder`), one query
> fewer per page. The `kind == TAG` gate on "can this folder hold files" stays until step 5, since
> uploading still files under a main tag. The class comment's promise — "when `file_info` gets a
> `folder_id`, the two references to `sourceId` go and nothing else changes" — held: the six
> existing tests changed only their fixture, which had inserted a file straight through the
> repository and therefore, like a pre-`V2.3` row, without a folder. `FolderContentFolderReadTest`
> is the oracle test (listing, counts, search, a single-folder grant, the orphan case).
>
> **Step 3, reader 3 done — folder access in `FileService`.** The security-bearing one. A
> download, the file page and a new version or format now ask `requireReadAccess(access, file)`
> / `requireWriteAccess(access, file)` on the file's own folder; the list page filters on
> `readableFolderIds` inside the query (`searchWithinFolders`). The one thing a folder read can
> meet that a tag read could not — a file with no `folder_id` — **fails closed**: refused to any
> restricted principal and logged, still reachable by an administrator, never a 500. This is the
> same rule `holds()` already applied to a taxonomy row with no mirror, for the same reason: it is
> the one place where guessing wrong shows somebody a document they were not granted.
> `FileServiceFolderAccessTest` writes every combination out rather than sampling — no grant,
> administrator, READ and WRITE on a tag, READ and WRITE inherited from the sub-category, READ on
> the parent with WRITE on one child, a grant through a role, and the folderless file — against a
> taxonomy oracle. The existing `FolderAccessEnforcementTest` needed only its fixture linked to a
> folder, as the explorer's had. Uploading a *new* file (`createNewFile`) still checks the tag the
> form named: that is reader 5, where the form learns `folderId`. The tree is reader 4.
>
> **Step 3, reader 4 done — the tree.** `FileTreeService` renders a tag node's children from
> `findByFolderIdOrderByFileNameAsc(folderId)` and counts them with `countByFolderId`; opening a
> file asks `requireReadAccess(access, file)` on the file's own folder; a search hit is placed by
> the file's folder and its two ancestors, all fetched with the search (`searchForTree` now
> fetches `folder → parent → parent` instead of the taxonomy chain, and the labels are the folders'
> display names, which the mirror keeps equal to the taxonomy's). The folder *levels* of the tree —
> categories, sub-categories, tags as nodes — still come from the taxonomy tables with their
> folder ids looked up; that is not a file read and goes with the taxonomy in step 4. The
> `FileTreeSearchTest` fixture needed the same one-line link as the others. `FileTreeFolderReadTest`
> is the oracle test. **Every file read in the application now goes through `folder_id`**; the
> only tag-based *write* left is filing a new document, reader 5.
>
> **Step 3, reader 5 done — uploading by `folderId`.** `FileInfoDTO` gained `folderId`, and the
> taxonomy triple lost its `@NotNull`: `FileService.createNewFile` resolves the target folder
> from whichever the request sent — the folder directly, or the main tag's mirror — then checks
> write access on that folder, then holds whatever else the request said about the place to
> agreeing with it (a `folderId` and a `mainTagFileId` that name different places are a 400, as is
> a folder that is not a tag folder, as is neither). The uniqueness scope is the sub-category the
> *resolved* folder sits in, not a request field — the test caught the first version reading the
> request. Both `POST /api/v1/files` and the web form accept either addressing through the same
> binding; `FileUploadAddressingTest` writes out every combination through the real endpoint,
> including the 403-before-400 ordering. This is the compatibility window §7.4 item 2 asked for:
> the triple stays until step 4, so no integration changes today, and any that wants to can send
> `folderId` now. The upload form itself still shows the three selects; a folder picker belongs
> with the folder operations of step 5.
>
> **Step 3 is done.** Nothing in the application reads a file's place from the taxonomy any more;
> `file_info.main_tag_file_id` and `file_sub_category_id` are still *written*, for the taxonomy
> pages and the uniqueness rule, until step 4 removes them.
>
> **Step 5a done — uploading into a folder from the explorer.** The first thing a person does
> with a folder that is not just looking at it. `FolderContentDTO.writable` says whether the
> folder on screen can be filed into (a tag folder inside a `WRITE` grant); the explorer shows
> "upload here" on it, which opens `/files/create?folderId=`. The form then fixes the target -
> `FileService.uploadTargetOf` resolves the folder to its labels and refuses the same way the
> upload would - and posts `folderId` alone, which reader 5 already accepts. Ordered before rename
> and move on purpose: it needs nothing of the taxonomy to change, while a rename of a *folder*
> would have to flow back into the taxonomy it mirrors until step 4, and a move is something the
> taxonomy forbids outright (a tag cannot change sub-category). Both wait for step 4, after which
> the folder is the only structure and there is nothing to keep in step. `FileUploadAddressingTest`
> covers the page in both modes and `writable` for every grant shape.
>
> **Step 4 done — the taxonomy is gone.** `V2.8` first makes the three things that would fail on
> bad data fail *before* anything is dropped — `folder_id NOT NULL`, the per-folder name index,
> and `folder.tag_group_id` backfilled from each category's general tag and asserted present on
> every `CATEGORY` row — then remaps permissions, drops the columns and the four tables. Two
> facts held onto with care, because the old model made them easy to get wrong: **the tree is
> exactly three levels of folder** (`FolderService.create` derives the kind from the parent and
> refuses a child under a tag folder), and **a general tag is not a folder** — it is the
> `tag_group` a category carries, required on a category and refused everywhere else. Every
> reader of the taxonomy now reads the folder chain (`FolderService.chainOf`), the labels on
> `FileInfoDTO` come from folder names and display names, and a file's tags are derived from its
> three folder names. One rule did *not* move: a file name is unique **per sub-category**, as
> before, because the bytes live at `{category}/{subCategory}/{name}` with no tag segment — a
> first cut made it per folder and collided on disk in the test that writes the same name under
> two sibling tags. The schema can only express the per-folder half, so
> `findByFileNameUnderSubCategory` is checked before every upload (web, v1 and v2) and the
> storage layer's refusal to overwrite a key is the last guard. Deleted: five entities, four
> repositories, five services (`FolderMirrorService` among them), four controllers, four resource
> classes, the readiness report, eight DTOs, four template directories and seven tests; the
> remaining tests were rewritten onto `FolderFixture`, a repository-level chain builder.
>
> **Steps 5b and 5c done — create, rename, delete.** `FolderService` is the one writer of
> `folder`; `POST` / `PUT` / `DELETE /resource/folders` and `GET /resource/folders/tag-groups`
> expose it under four new permissions (`REST_CREATE_FOLDER`, `REST_RENAME_FOLDER`,
> `REST_DELETE_FOLDER`, `REST_GET_TAG_GROUPS`, mapped by `V2.8` onto the roles that held the
> taxonomy's create / update / delete). The explorer shows the three controls where
> `FolderContentDTO.manageable` says the caller holds `WRITE` on the folder on screen. A rename
> re-tags the subtree and moves no byte (`StorageKeyTest.aRenameDoesNotOrphanTheBytes` now
> renames through the service, and proves a later version of the file still lands beside the
> first); a delete takes an empty folder only. `FolderServiceTest`, `FolderManagementTest`.
>
> **Step 6 done — any depth (`V2.9`).** The three fixed levels were the taxonomy's shape kept as
> a rule, and the rule outlived its reason: the day after step 4 the first person to open an empty
> folder asked why it took no folder. Now `kind` is `ROOT`, `FOLDER` or `USER_HOME`; every folder
> below the root holds folders and files alike; `filemanagement.folders.max-depth` (6) is the
> only limit, and it is a limit for people. The decision that made it possible is on disk: a file
> uploaded from here on is stored under `files/{file id}/…`, by the file's own id, so nothing
> above or around it - a folder renamed or moved, the file moved - changes anything, and the
> file-name rule became per folder in fact, closing the per-sub-category workaround of step 4
> (issue 79). Files stored before keep their name-based keys; the two layouts share one root, so
> `files` is a reserved top-level name and the
> migration refuses to run where it is taken. The tags of a file are now one per folder on its
> chain, in the top-level folder's group; the group is still carried at depth 1 only, and a
> rename may change it. The three-level readers - the tree page's node types, the search hit's
> three ids, the upload form's three selects, the labels on the file pages - became one
> `FOLDER` node type, a `folderIds` path, a shared folder chooser (`fragments.html ::
> folder-chooser`, `window.folderChooser`) and a `folderPath`. `FolderService.ancestryOf` loads
> a page's chains in one query off the materialised path, since a chain of any depth cannot be
> fetch-joined.
>
> **Step 5d done — move.** `FolderService.move` rewrites `parent`, `depth` and `path` for the
> subtree in one transaction, keeps the depth limit (the subtree's deepest folder counts),
> refuses the folder's own subtree and a taken sibling name, needs `WRITE` on both parents,
> carries the tag group across (to the top level: the group it came from; below it: none) and
> re-tags the subtree. `PUT /resource/folders/{id}/move` under `REST_MOVE_FOLDER`, mapped by
> `V2.9` onto the roles that may rename; the explorer's "انتقال" opens the folder chooser. No
> byte moves.
>
> **A file moves too.** `FileService.moveFile` / `PUT /resource/files/file-info/{id}/move`
> (`REST_MOVE_FILE_INFO`): `folder_id` and the tags change, nothing else - and because the
> bytes live under the file's own id, nothing is left behind in the folder it came from. The
> explorer's details pane offers it on the selected file, through the same chooser.
>
> **Names are what a file system accepts.** The "no dot, no space" rule was a directory rule
> and directories are ids now: `ValidationUtil` refuses only separators, `<>:"|?*`, control
> characters, dot-names, a trailing dot or space and Windows' reserved names; a file needs an
> extension of letters and digits. Spaces, dots and Persian are fine in folder and file names.
>
> **A folder can be selected and searched for, like a file.** `GET /resource/folders/{id}`
> feeds the details pane (`FolderDetailsDTO`: trail, group, direct and total counts, audit), and
> the search answers `folders` - by id or a fragment of the name or label, within the scope and
> the person's reach, at most twenty - beside the paged file `hits`.
>
> **The public files have a switch.** `app_setting` (`V2.10`) and `/settings/general`: whether
> `/files/public-files` and the public download answer a visitor who is not signed in, decided
> at request time by `PublicFilesAuthorizationManager` in place of the two `permitAll` lines.
> Open by default, as it always was.
>
> **The general tags have their form back.** `/settings/tag-groups` (`TagGroupService`,
> `TAG_GROUP_PAGE` / `SAVE_TAG_GROUP` / `DELETE_TAG_GROUP`): create, rename, re-title, and delete
> while no folder carries the group and no tag sits in it.

Steps 0–2 only added data and changed no behaviour, so they shipped early and sat in production
while step 3 was written. Step 3 is where the application actually changed. Step 4 followed once
step 3 had run in production, because it is the point of no return: `FolderMirrorService`,
`FolderMirrorReconciliationTest`, the three taxonomy services and their pages are deleted.

### 7.3 The tag model

```sql
tag_group (id, name, title)                      -- organisational unit, document type, ...
tag       (id, group_id NULL, name, title, enabled)
file_tag  (file_info_id, tag_id, PRIMARY KEY (file_info_id, tag_id))
```

`tag_group` goes in from the start even if nothing uses it at first: adding it later means migrating
every tag row, and the four levels being collapsed are visibly of different kinds (a general tag is
not the same sort of label as a main tag). `general_tag` becomes a `tag_group`.

A tag name is unique **within its group**, which incidentally closes
[issue 73](issues.md#73-main-tags-under-ims_document_system-reuse-the-exact-names-of-unrelated-sibling-sub-categories--s2):
there can no longer be two different "HSED" in two different branches of one general tag, because a
tag is not a place.

> **As built (step 2), two refinements to the above.** First, uniqueness is per group rather than
> system-wide: with one group per general tag, `IMS / HSED` and some other general tag's `HSED`
> are labels in two different organisational scopes, and merging across them would fold two
> unrelated things into one on the strength of a spelling. `UNIQUE (group_id, name)` is what the
> table says. Second, when several taxonomy rows merge into one tag the title comes from the
> highest level that carries the name (category, then sub-category, then main tag, then the lowest
> id) — deterministic, so the migration's pre-flight query shows exactly what it will write — and
> is not followed afterwards. `V2.4` documents the query that lists every merge before deploying.

### 7.4 What has to be dealt with, and will hurt if it is not

1. **`file_path` and `relative_path` on `file_info` and `file_details`** become lies the first time a
   folder moves. They are dropped in step 4 or derived from the folder — never left to drift
   ([issue 35](issues.md#35-paths-are-denormalised-into-three-places--s2)). — **Dropped** by `V2.8`;
   `storage_key` is the one record of a version's place.
2. **`/api/v1/files` takes a category, a sub-category and a tag.** Step 3 breaks every machine
   integration. It needs a window where the endpoint accepts both the old triple and a `folderId`,
   and the old form is removed only once callers have moved. — **The window is open** (step 3,
   reader 5): both are accepted, the triple is unchanged, and it is removed in step 4 only. —
   **Closed**: since 1.3.0 `folderId` is the only addressing; the triple is ignored.
3. **File-name uniqueness** was expected to move from "per sub-category"
   (`uq_file_info_name_per_sub_category`) to "per folder". — It could not while the storage
   layout was `{category}/{subCategory}/{name}` with no tag segment (1.3.0 kept the
   per-sub-category rule in code, issue 79); **it did** with `V2.9`, which stores new files
   under `files/{file id}/` and so makes the per-folder index the whole rule.
4. **Uploading still does not check folder access**
   ([issue 76](issues.md#76-a-folder-access-grant-does-not-gate-uploading-into-that-folder--s2)). It
   has to be closed before folders become the structure, or a user will file documents into a folder
   they cannot even open. — **Closed** in roadmap 9.1, before step 4.
5. **Old `action_history` rows** reference `FileCategory`, `FileSubCategory` and `MainTagFile` ids
   that will no longer exist. Acceptable for a historical log, but it is a decision to take
   deliberately rather than discover. — **Decided: they stay as they are.** A log of what happened
   is not rewritten to what would have happened; the ids stop resolving and the rows keep their
   text. Recorded in `deployment.md` so nobody rediscovers it.
6. **Folder access grants are unaffected** — they name `folder.id` and always have.

### 7.5 What this unblocks

[Phase 8](#phase-8--ims-controlled-documents-audit-and-corrective-action-forms-and-approval) — document lifecycle, forms and an
approval workflow — all attach to a folder. Building them against the taxonomy first would mean
writing them twice.

**Done when:** a file belongs to a folder and to tags; the four taxonomy tables are gone; a folder can
be created, renamed, moved and deleted without touching a byte on disk; and the file-name rule,
the API contract and upload authorisation have all been moved across rather than left behind.
— **Done** as of 1.4.0.

---

## Phase 8 — IMS: controlled documents, audit and corrective action, forms and approval

A form is filled in, it goes through an approval workflow, and what comes out the other side is a
controlled document — an آیین‌نامه, a procedure, a work instruction. A form builder defines those
forms rather than each one being a hand-written page.

**Widened on 2026-12-17.** The organisation's IMS specification (8.11) asks for more than controlled documents:
audits and their findings, corrective actions and their effectiveness, and after them processes, indicators,
risks, change management and legal requirements - with **audit and corrective action (CAPA) as the first
release**, linked to the documents and revisions already stored here. Sections 8.0 - 8.10 stand as the plan for
controlled documents, forms and approval; 8.11 - 8.23 add the rest, say where the specification and this
application disagree and what is recommended (8.13), and set one order for all of it (8.23).

### 8.0 The thing to understand before designing anything

**This application already manages controlled documents.** The file names are not names, they are
document codes:

```
PR-CLS-LR-001    procedure
WI-HSE-SA-013    work instruction
BL-HRM-JC-001    by-law / آیین‌نامه
```

So an آیین‌نامه is not a new kind of thing. It is a document with a **lifecycle** — draft, under
review, approved, effective, superseded — living in the same tree, with the same versioning, the
same folder access control, the same search and the same audit trail as everything else here.

Building it as a parallel world would mean re-implementing all five. Everything below therefore
attaches to `folder` and to the existing file/version model rather than beside them.

### 8.1 A correction to the obvious framing

"A form for creating an آیین‌نامه" and "a form for editing an آیین‌نامه" should **not** be two form
definitions. One definition per *document type* is enough; what differs between creating and editing
is which workflow starts and whether the result is revision 1 or revision n+1. Two definitions means
two places to maintain the same fields, and by the sixth month they will have drifted and nobody
will know which is authoritative.

### 8.2 Four things that must stay separate

The common failure in this kind of system is collapsing these into one table:

| | What it is | The rule that matters |
|---|---|---|
| **Form definition** | the schema: fields, labels, validation | versioned, and published as a version |
| **Submission** | one filled-in form | pins the definition *version* it was filled with |
| **Workflow** | who decides what, and when | definition versioned; instance pins a version |
| **Controlled document** | the approved output | lives in a folder, has revisions |

### 8.3 The schema

```sql
form_definition             (id, key, document_type, title, status)
form_definition_version     (id, definition_id, version, schema_json, published_at, published_by)

form_submission             (id, definition_version_id, folder_id, data_json,
                             status, created_by, created_at)

workflow_definition_version (id, key, version, definition_json)
workflow_instance           (id, definition_version_id, subject_type, subject_id,
                             current_step, status, started_by, started_at, finished_at)
workflow_task               (id, instance_id, step_key, assignee_role_id, assignee_user_id,
                             status, decision, comment, acted_by, acted_at, due_at)
workflow_event              (id, instance_id, from_step, to_step, action, actor_id, at, comment)

controlled_document         (id, folder_id, code, document_type, title, status,
                             current_revision, effective_from, next_review_at)
document_revision           (id, document_id, revision, submission_id, workflow_instance_id,
                             approved_at, approved_by, file_details_id)
```

`document_revision.file_details_id` is nullable and points at the existing `file_details`: the
rendered PDF of an approved revision is stored and versioned exactly like every other file, rather
than through a second storage path.

### 8.4 JSON or relational?

* **Form schema → JSON.** One column, versioned, and no migration for every new field.
* **Submission data → JSON, plus a few extracted columns** for the handful of values that are
  actually filtered or reported on.
* **Never EAV.** An `(entity, attribute, value)` table is the classic trap here: no types, no usable
  indexes, and every report becomes a self-join per field.

With Hibernate 7 this is `@JdbcTypeCode(SqlTypes.JSON)`. It works on the MySQL 8 in use today and
gets better, not worse, on the `jsonb` that [Phase 3](#phase-3--postgresql-migration--done) brings.

### 8.5 Three decisions that are expensive to get wrong

1. **A submission pins the form definition version.** Pointing at the definition instead means that
   the day a form changes, every document ever filled with the old one renders wrongly. This is the
   same lesson `file_details.version` already encodes.
2. **A workflow instance pins the workflow definition version.** Otherwise editing a workflow breaks
   every case currently in flight, halfway through.
3. **Validation is server-side, from the same definition the form was rendered from**, and the set of
   field types is **closed**: text, number, Jalali date, select, multi-select, checkbox, attachment,
   user picker, folder picker, repeating group. Every new type costs a renderer, a validator and a
   reporting path — so each one is a decision, not a convenience.

### 8.6 Workflow: an engine, or a state machine of our own?

| Hand-rolled is right when | Flowable / Camunda is right when |
|---|---|
| linear, with a few branches | genuine parallel branches, sub-processes |
| approver chosen by role or by folder | delegation, time-based escalation, timers |
| — | business users draw the BPMN themselves |

**Hand-rolled, for this application.** A BPMN engine brings dozens of tables and its own identity
model, and "draft → review → approve → publish" uses almost none of it. Keeping the instance
separate from the versioned definition is what leaves the door open: that shape translates to BPMN
later if the need ever arrives.

#### Editing the workflow from the UI (added 2026-10-28)

The state machine is **data, not code**: a workflow definition is rows - its states, its transitions, who may take
each - so a person with the right permission changes it on a page, without a release. What that page can and cannot
do:

| From the UI, as data | Built once in code, chosen in the UI |
|---|---|
| **States**: added, removed, renamed ("draft, technical review, legal review, approved, published") | **What an action does besides moving the state** - render the PDF, publish into a folder, set the file's metadata, call a webhook (13.18), send a notification (13.3): a closed set of *effect types*, each written, tested and named once, then picked and configured per transition. A new kind is a development |
| **Transitions**: from which state, by which button, to which state ("legal review → reject → draft") | **Guards beyond the simple ones** - anything that would need an expression language is a new guard type, not a field to type code into |
| **Who may take a transition**: a role, or a folder or class grant - the access model of [access.md](access.md), not a third one (8.7) | |
| **Simple guards**: a comment required, an attachment required, two approvals required | |
| **Notifications**: who is told, on which transition | |

**What a state machine does not do, and would bring an engine** (8.6's table): parallel branches, timers and
escalation ("not approved in three days: to the manager"), sub-processes. If they are asked for, the definition
translates to BPMN and an engine (Flowable) takes over - which is why the instance is kept apart from the definition.

**The rules that make editing safe** - with 8.5's second decision, an instance pins its definition's version:

* **A published version is never changed.** Saving an edit makes a **new version**; the page shows the versions and
  which is current.
* **Cases in flight finish on the version they began with**; only new ones take the new version. Removing a state
  from a version that a case is in would strand it - so it is never done to a published version.
* **A version is checked before it is published**: one start state; at least one end state; every state reachable
  from the start; no state without a way out but an end; every transition with someone allowed to take it. Refused,
  each with its message, otherwise.
* **Moving cases to a newer version** is an administrator's, by hand and chosen: the old states mapped to the new,
  each case moved recorded in its history - never automatic.
* Every edit, publication and case moved in `action_history`; a case's history says which version it ran on.

**The page**: the definition as a table of states and of transitions (and a diagram drawn from it, read-only - a
graphical editor like bpmn-js is the engine's, not this one's); a draft version edited, checked, published.

### 8.7 Authorization: do not invent a third model

The two questions from [Phase 6](#phase-6--two-tier-authorization-endpoint-permissions-and-folder-access)
already answer most of this. A document lives in a folder, so "who may see this آیین‌نامه" is a
question that already has an answer.

What is genuinely new is **the right to decide** — being an approver at a step. That is not the right
to see, and it belongs on `workflow_task`, not on the folder grant.

### 8.8 What not to build

* A free-form drag-and-drop layout designer. Constrain it to a simple multi-column grid; arbitrary
  layout is unmaintainable to render, and worse to print.
* Gregorian dates in the interface. Jalali in the UI, `DATE`/UTC in the database.
* Digital signatures in the first version, unless there is a legal requirement — an approval record
  with an audit trail satisfies ISO 9001 §7.5 on its own.

### 8.9 Two gaps in the current model that this phase has to close

1. **A document code is only unique per sub-category** (`uq_file_info_name_per_sub_category`), and in
   [Phase 7](#phase-7--nested-folders-replace-the-taxonomy) that becomes per-folder. A controlled
   document code must be unique **system-wide** and issued centrally, not typed in as a file name.
2. **There is no "superseded".** `state` is `0` / `-1` and nothing more. Controlled documents need an
   effective date, a next-review date, and an obsolete marker so that a withdrawn revision can be
   told from a current one at a glance.

### 8.10 Order of work

1. `controlled_document` + `document_revision` over the folder tree, with no forms and no workflow —
   this alone gives the existing documents a code, a revision and a lifecycle, and is the largest
   gain for the least risk;
2. the form builder, for **one** document type;
3. a linear one-step approval workflow;
4. the remaining document types and multi-step workflows.

**Done when:** a form defined in the builder can be filled in, routed for approval, and — on approval
— produce a numbered revision of a controlled document that lands in the right folder, is visible to
exactly the people the folder grants allow, and leaves an audit trail from submission to approval.

### 8.11 The IMS specification of 2026-12-17

**What arrived.** *IMS SRS and Agent Implementation Guide*, version 2.0 (English edition), written for the
organisation's integrated management system and addressed to the team and to coding agents. It is kept outside this
repository - it quotes a real internal audit report - and is cited below as *SRS §n*.

**What it asks**, in one paragraph: an IMS module **inside this application** (its ADR-IMS-001), not a second
system. This application stays the owner of the tree, the documents, their revisions, the files, their access and
the search; IMS owns its own records - audit programmes and sessions, findings, corrective and improvement cases,
their tasks and effectiveness, and later processes, indicators (KPI), stakeholders, risks, management of change
(MOC), legal requirements and communications. Its golden rule: **a finding, a risk, a KPI or a task is a record, never
a folder or a file**; where it concerns a document it links the document, and for evidence the **exact revision**.
Its first release is **audit and CAPA**, with links to the documents already stored here; document control (codes,
effective and superseded revisions) comes third. Its test fixture is a real report: the internal audit of Dey 1404,
117 rows - 2 major and 44 minor nonconformities, 52 opportunities for improvement, 16 positive observations, 3 rows
that refer to other reports.

**Where it agrees with this phase already**: 8.0's "not a parallel world"; 8.5's pinned versions (a submission pins
its form, an instance its workflow, a finding its revision); 8.8's Jalali interface and no digital signature without
a legal requirement; 8.7's "the right to decide belongs to the task".

**What it adds that 8.0 - 8.10 did not have**: records that are not documents, and access to them by organisational
unit rather than by folder (8.14); tasks with deadlines, extensions, delegation and reminders (8.15); issued reports
and exports (8.16); an import of a legacy report with a person's approval (8.18).

**What it asks first is a gap analysis from the code, before any code.** 8.12 is that analysis.

### 8.12 Gap analysis: what the specification needs, and what is here

REUSE - used as it is; EXTEND - an existing part changed; NEW - built; DEFER - not in the first releases.

| SRS | Needed | Here today | Decision |
|---|---|---|---|
| REUSE-01 | the document tree | `folder` (`Folder`, `FolderService`, `FolderLevelService`), folder classes (Phase 14) | **REUSE**. IMS's processes and organisational units are not the tree, and are not modelled in it |
| REUSE-02, DMS-INT-02 | a document's and a revision's identity, kept through renames and moves | `file_info` / `file_details`, each with an `external_id` (1.8.0); versions and formats; a rename or a move changes no id and moves no byte ([arch.md](arch.md#what-each-operation-touches)) | **REUSE**. A link stores the file's and the revision's ids; resolving one checks that the revision belongs to the file. DOC-AC-09 already holds |
| REUSE-03, DMS-INT-01 | finding a document to link, through access | name search (trigram, `SearchKey`), content search (`ContentSearch`), the advanced search (12.8), the folder chooser | **REUSE** as the link's picker. IMS records are filtered in SQL on their own columns and **never put into the content index** |
| REUSE-04, DMS-INT-04 | document access, everywhere a document is shown | endpoint permissions (`PermissionEnum`), folder and class grants (`FolderAccessService`, `GrantedFolderPath`, `ReadScopeSql`), [access.md](access.md) | **REUSE** for every linked document. The access to IMS records themselves is **NEW** (8.14) |
| REUSE-05, CORE-02 | users, sign-in, roles | `app_user` (`User`; `personel_code` is the HR reference), roles as data (`RoleService`, `FixedRole`), Active Directory, `sign_in_event`, the password policy (13.14) | **REUSE**; the user's organisational unit is **NEW** (CORE-01) |
| REUSE-06, DMS-INT-03 | evidence files: upload, checksum, preview, download | `FileService.store` through `StorageWriter`, the upload policy, SHA-256 and the integrity scrubber (13.2), check-out (13.4), downloads recorded (2.7.0) | **REUSE**: evidence is a file stored in a folder and linked - no attachment store of IMS's own |
| REUSE-07 | a trail of what was done | `action_history` (every mutation), `file_history` (every change to a file), `file_download`, `sign_in_event` | **REUSE** for documents; a record's own history is **NEW** (8.15) |
| REUSE-07, WF-01..14 | tasks, an inbox, deadlines, reminders | none: notifications are 13.3 (planned), the workflow is 8.6 (planned) | **NEW, once, shared** (8.15) - by IMS first, by 8.6's document approval after |
| REUSE-07, REP | reports and exports | `report` (`Report`, `ReportRepository`'s scope in the statement, Jalali months, CSV through `ReportController.quoted`) | the pattern **REUSED**; PDF and `xlsx` exports **NEW** (8.16) |
| REUSE-08 | the interface, migrations, deployment | Thymeleaf, Persian in `messages.properties`, the self-hosted Jalali date picker, Flyway `V3.x`, one jar ([deployment.md](deployment.md)) | **REUSE**: no second application, no second front end |
| WF-07, WF-13, §5.4 | reminders and integration out of the transaction, without duplicates | the outbox and its worker (`WebhookOutbox`, `WebhookDispatcher`: written in the change's transaction, claimed with `SKIP LOCKED`, retried); nightly jobs (`TrashPurge`, `ClassPathCheck`) | the pattern **REUSED** (8.15) |
| CORE-01 | organisational units | none | **NEW** (8.15) |
| CORE-03 | standards, editions, clauses | none | **NEW** (8.15) |
| CORE-04, 05 | basic data with stable keys | none (the content kinds are the only catalogue) | **NEW** (8.15) |
| CORE-06 | codes issued atomically | none - a document code is a file name a person types, unique per folder (8.9) | **NEW** (8.15) |
| CORE-07 | Jalali dates, one time zone, a work calendar | `JalaliDate`, the `Clock` bean's zone (`filemanagement.time-zone`) | **REUSE**; holidays and working days **NEW** |
| CORE-08, §16.3 | other systems | webhooks (13.18), v1, API keys; n8n | **REUSE** for n8n and the ERP; CMMS and TSR **DEFER** until their APIs are known |
| DMS-INT-05, 06 | a revision requested from a task, and its publication seen | none; a new revision is a `REVISION_CREATED` history event | **EXTEND** with controlled documents (8.19); until then IMS reads the revision when a task is verified |
| DMS-INT-07, DOC-AC-04 | a revision used as evidence is never lost | a delete goes to the bin (13.1) and can be restored; `TrashPurge` removes rows and bytes after the retention period, **checking nothing that refers to them** | **EXTEND**: the purge skips what an IMS record links (8.15) - the one change to an existing path in the first release |
| DOC (§8) | effective and superseded revisions, a code unique everywhere, periodic review, obsolescence, distribution | the two gaps of 8.9 | **EXTEND** (8.19), with retention (13.5) |
| AUD-03 | checklists and a question bank | none; the specification calls it a proposal and its source has no question bank | **DEFER** |
| AUD-06 | auditor evaluation | none | **DEFER** to the second audit release, until its scoring rule is decided (TBD-09) |

### 8.13 Where the specification and this application differ - the decisions recommended

The specification says its names and technologies are illustrative and that the repository decides (SRS §1.0,
§16.1). Each row is a recommendation for the IMS owner and this application's owner to accept or change; accepted,
it is the ADR the specification asks for.

| # | Topic | The specification | Recommended | Why |
|---|---|---|---|---|
| 1 | Front end | React, a REST API under `/api/v1/ims` | **Thymeleaf pages**, as every page here; a JSON API only where a machine needs one (KPI measurements from n8n, later), under `/api/v1/ims/...` with v1's conventions (external ids, problem details) | one interface, one security model (session, CSRF), one build; a second front end is a second application |
| 2 | Roles | seventeen named roles | **permissions** in `PermissionEnum`, in `IMS_*` groups; the seventeen become roles an administrator makes by copying (`RoleService.copyRole`); who acts on a record - the session's auditor, the task's assignee - is **participation on the record**, not a role | only `ADMIN` and `USER` are fixed, reset at every start (`DataInitializer.reconcile`); a role means "may use this function", a participation "may act on this one" (8.7) |
| 3 | Workflow | configurable definitions with parallel stages, quorum, escalation (WF-01..14) | **three parts**: (a) the lifecycles of a programme, a session, a finding, a case **fixed in code** - a state, commands, guards - as SRS §7.4 lists them; (b) **one shared task service** - inbox, deadlines, extensions, delegation, reminders, escalation (8.15); (c) 8.6's editable workflow kept for **document approval and forms** | a case's lifecycle is the standard's (ISO's), not a department's choice: as editable data it invites a case stranded by an edit. Quorum is the effectiveness assessment's rule (8.17), escalation the task service's job; neither needs a BPMN engine - 8.6's line holds |
| 4 | Order | audit and CAPA first, document control third | **the same**, on a foundation (8.15); controlled documents (8.10's first step) after | linking a finding to a stored revision needs only ids that exist; controlled documents need policy not yet decided (TBD-10, TBD-11); the organisation's test is its audit report |
| 5 | Persistence | a separate schema, perhaps | **the same schema**, tables prefixed `ims_` (the shared `task` and `notification` without it), one Flyway sequence | one migration history, real foreign keys to `file_info`, `file_details`, `app_user`; a second schema on the same database buys nothing (SRS §16 allows either) |
| 6 | Identifiers | UUID or bigint | **a `bigint` id inside, an `external_id` UUID in every URL and API, a display code beside** (`AUD-1404-003`) | the reason for 1.8.0: sequential ids in URLs let anyone count and walk the records; CORE-06 asks the display code to be separate |
| 7 | Access to records | unit, process and case scope, and confidentiality | **8.14** - a unit tree with grants of the folder grants' shape, and participation | the nearest thing here; one more tree, not a third kind of model |
| 8 | Search | an optional global IMS search | IMS records filtered in SQL on their columns; **nothing added to the content index** | the specification forbids a second index; the content search is the documents' |
| 9 | Signatures | a decision (TBD-23) | none: an approval is a recorded decision (8.8) | until a legal requirement is stated |
| 10 | Switching it off | the DMS works with IMS on or off (NFR-19) | `filemanagement.ims.enabled`, off by default: no menu, the IMS routes 404, its jobs idle; **the purge guard stays on** | the guard protects links already made, whatever the switch says |

### 8.14 Access to IMS records: endpoint permissions, a unit scope, and participation

A finding or a case is not in a folder, so a folder grant cannot say who reads it. Giving each unit a folder to carry
its access was considered and **rejected**: a folder grant means "may read these files", and the same grant would
then mean two things at once.

* **The first tier is unchanged**: a permission per endpoint, `@PreAuthorize` on the handler, `IMS_*` groups on the
  role page. `ADMIN` holds every one of them by itself.
* **The second tier is a unit scope.** `org_unit` carries a materialised `path` as `folder` does;
  `ims_role_unit_grant(role_id, org_unit_id, include_below, verb)` - `READ` or `WRITE`, the unit alone or with every
  unit below it - is a path prefix, as a folder grant is. Every list, count, report, export and autocomplete puts
  the reader's scope **in the statement** (`ImsScopeSql`, written as `ReadScopeSql` is): never a filter in Java,
  never the readable units' ids in an `IN` (issue 114). A record is in the scope of its owner unit and of the units
  it concerns.
* **Participation**: a person named on a record - the lead auditor and auditors of a session, a case's owner, a
  task's assignee, its verifier, a member of an effectiveness committee - reaches that record, read in the same
  statement. A person given a task in another unit's case sees **the task and the summary of the case it needs**,
  never the case whole (SEC-05).
* **Confidentiality**: a record is `ORDINARY`, `CONFIDENTIAL` or `HIGHLY_CONFIDENTIAL`; above ordinary it needs a
  permission (`IMS_READ_CONFIDENTIAL`, `IMS_READ_HIGHLY_CONFIDENTIAL`) **and** the scope.
* **A linked document is always checked as a document**: on the page, in a list, in an export and in an issued
  report, each linked file goes through `requireReadAccess` for the reader. Who may not read it sees «سند محدود» -
  no name, no folder, no snippet, no link (DOC-LINK). Linking needs read access to the revision. **A link grants
  nothing.**
* **Independence** (SEC-06): who carried out a task does not verify it, and does not assess the case's
  effectiveness, where the policy forbids it - a guard in the command, its policy a setting (TBD-07).
* **History is read, never written, by anybody** - an administrator included.

### 8.15 The foundation (IMS-1): what every module stands on

Built once, before audit; the tasks and the notifications are used later by 8.6's document approval too.

| Part | Tables | The rules | Why |
|---|---|---|---|
| **Organisational units** (CORE-01) | `org_unit` (code, name, `parent_id`, `path`, active, effective dates), `app_user.org_unit_id` | edited on `/settings/org-units`; a rename keeps the code; a unit in use is deactivated, never deleted; read from Active Directory's `department` at sign-in **only if** TBD-19 says AD is the source | access (8.14), ownership and every report are by unit |
| **Standards and clauses** (CORE-03) | `ims_standard`, `ims_standard_edition`, `ims_clause` (edition, parent, code, title) | a clause belongs to its edition - a composite foreign key, not only a check in Java; unique (edition, code) | a finding cites "ISO 9001:2015 §7.5"; an edition replaced does not rewrite the old findings |
| **Basic data** (CORE-04, 05) | `ims_lookup` (type, stable key, `label_fa`, `label_en`, active, order) | a value in use is deactivated, never deleted (a restricting foreign key); the Persian labels are **data**, not `messages.properties` | the organisation's lists change without a release; the code tests keys, never labels |
| **Codes** (CORE-06) | `ims_number_sequence` (scope key, last value) | issued by `UPDATE … SET last_value = last_value + 1 … RETURNING` in the record's transaction; a unique constraint on every code; never `MAX() + 1` | two programmes made at once must not share a code (DOC-AC-01); a rollback leaves a gap, which is allowed |
| **Work calendar** (CORE-07) | `ims_holiday` (date, title) | deadlines in working or calendar days, as each rule says (TBD-28); times are `Instant`s, the zone the `Clock`'s, Jalali through `JalaliDate` | a deadline of "ten working days" over Nowruz |
| **Tasks** (WF-03..11) | `work_task` (subject type and id, kind, title, assignee - a user, or a role within a unit -, status, priority, `original_due`, `current_due`, `version`), `work_task_extension`, `work_task_delegation` | statuses `OPEN`, `IN_PROGRESS`, `SUBMITTED`, `VERIFIED`, `RETURNED`, `CANCELLED`; **overdue is computed, never stored**; the original deadline is never changed - an extension is requested, decided and recorded; a delegate acts in their own name, "for" the absent person | one inbox for every module (§5: "no duplicate inbox systems"); package `task`, not under `ims` |
| **The inbox and notifications** (13.3, §5.4) | `notification` (user, kind, subject, link, created, read, a unique `dedupe_key`) | written in the change's transaction; reminders by a job that claims due reminders with `SKIP LOCKED`, unique on (task, kind, offset), so a restart never sends one twice (WF-13); the offsets a setting until TBD-28; the text names the record, its owner and its deadline - never confidential content; e-mail later, through an outbox as the webhooks' | **13.3 is built here**, as part of this step: an inbox nobody else uses would be written twice |
| **Document links** (DOC-LINK, DMS-INT-02) | `ims_document_link` (subject type and id, `file_info_id`, `file_details_id`, purpose `EVIDENCE` / `REQUIREMENT` / `RELATED` / `REMEDIATION_OUTPUT`, `raw_reference`, who, when) | evidence names a revision; a subject-level link may name the file alone; the revision must belong to the file; the linker must read it; a legacy document that cannot be identified is a `raw_reference` and a follow-up task, **never a guess** | the specification's central link, with nothing copied |
| **The purge guard** (DMS-INT-07) | none | `TrashPurge` - by hand and at night - **skips** a file or revision an `ims_document_link` names, says so on the bin page («ارجاع‌شده در IMS») and in the purge's detail; a delete into the bin stays allowed (it can be restored); a link to something in the bin shows «در سطل بازیافت» to whoever may see the bin | evidence pinned to revision 01 must outlive revision 02 and every purge (DOC-AC-04) |
| **A record's history** (WF-06, NFR-08) | `ims_record_event` (subject, command, state before and after, actor, API key, reason, the fields changed before and after as `jsonb`, time) | append-only: no code path updates or deletes a row; every mutation also in `action_history`, as every endpoint here | an approved finding or a closed case must show who changed what and why |
| **Permissions and the switch** | `PermissionEnum` constants in `IMS_*` groups; `filemanagement.ims.enabled` | the four things of every endpoint (CLAUDE.md); a menu «سامانه مدیریت یکپارچه» only when on | NFR-19 |
| **Packages** | `ims.org`, `ims.standard`, `ims.lookup`, `ims.numbering`, `ims.link`, later `ims.audit`, `ims.capa`, ...; `task` and `notification` beside `file` and `folder` | IMS reaches documents through their services - `FileService`, `FolderAccessService`, `FileHistoryService` - never through their repositories | SRS §16: no module reads another's tables |

**Size**: 3 - 4 weeks, of which 13.3 is 4 - 6 days.

### 8.16 Audit (IMS-2)

> **Withdrawn on 2026-12-24** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).

* **The records**: `ims_audit_programme` (code, Jalali year, type `INTERNAL` / `EXTERNAL`, scope, objectives, planned
  range, coordinator, status `DRAFT` → `SUBMITTED` → `APPROVED` → `IN_PROGRESS` → `COMPLETED`, or `CANCELLED`, a
  revision for an approved change) with its units, processes and standard editions; `ims_audit_session` (programme,
  code, units, planned and actual times, status `PLANNED` → `IN_PROGRESS` → `REVIEW_PENDING` → `REPORT_APPROVED` →
  `COMPLETED`, or `CANCELLED`); `ims_auditor` (a user, or an external person), its qualifications, and
  `ims_auditor_assignment` (session, auditor, `LEAD` / `MEMBER`).
* **The finding**: `ims_finding` (session, code, `original_row_number`, type `MAJ` / `MIN` / `OFI` / `PO` /
  `REFERENCE`, units, title, description, the requirement breached, `original_source_text`, status `DRAFT` →
  `SUBMITTED` → `APPROVED`, or `RETURNED` with a reason, or `WITHDRAWN`, reviewer and note, confidentiality);
  `ims_finding_reference` (edition, clause - or the raw text where the mapping is not certain); evidence through
  `ims_document_link`.
* **Rules**: the classification is the auditor's and the lead auditor's, never a rule's; `REFERENCE` is never
  counted as a nonconformity; an approved finding changes only by an **amendment** with a reason, the earlier text
  kept in its history; the finding's status is not its case's (8.17); a session completed is not its cases closed.
* **The issued report**: `ims_audit_report_revision` (session or programme, revision, a **frozen snapshot** as
  `jsonb` - the units', standards' and clauses' names as they were, the row order, the team, the form code
  `FR-PLD-SE-005` and its revision - issued when and by whom, and the file). The rendered report is **stored as a
  file** in a folder the installation names (`filemanagement.ims.report-folder-id`), through `FileService.store`: a
  version per revision, under that folder's grants, in the content search, in the history - no second store. A
  revision after publication needs a reason, and the earlier one stays (AUD-05). The live status of the cases is
  shown beside the report, never inside its snapshot (AUD-AC-07).
* **Exports**: `xlsx` (a streaming writer - a new dependency, decided when this step begins) and PDF. **A PDF in
  Persian is the hard part** (shaping, right to left, mixed digits): the report is rendered as HTML from a Thymeleaf
  template and converted by 13.9's converter (Gotenberg) - one converter for both needs. Until 13.9 is there: `xlsx`,
  and the browser's printing of the HTML page.
* **Pages**: `/ims/audits` (the programmes, a Jalali year's calendar), a programme with its sessions, a session in
  tabs - the record, the team, the findings, the report, the history.
* **Deferred**: checklists (AUD-03) and the auditor's evaluation (AUD-06), until TBD-09.
* **Acceptance**: AUD-AC-01 to 09.

**Size**: 3 - 4 weeks.

### 8.17 Corrective action and improvement - CAPA (IMS-3)

> **Withdrawn on 2026-12-24** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).

* **The case**: `ims_action_case` (code, type `NONCONFORMITY` / `IMPROVEMENT` / ..., severity `MAJ` / `MIN`,
  priority, owner unit and person, the problem, the immediate correction, the review's decision and its reason,
  whether MOC is required, the effectiveness criteria, status, `version`); `ims_action_case_source` (case, source
  type, source id) - **unique on the source** where the policy is one case per finding, so creating a case from a
  finding twice, or on a retry, gives the same case (CAPA-AC-01, AUD-AC-06; TBD-04 says whether several findings may
  share one); `ims_root_cause` (case, author, the author's role, method, text) - each person's analysis kept apart;
  `ims_case_decision`.
* **Its tasks are `work_task`s** (8.15) with the case as subject, and `ims_task_verification` (task, verifier,
  decision, reason, time). **100 % progress is not verified; a task verified does not close its case** (CAPA-AC-03:
  row 113, a major finding with five independent actions).
* **Effectiveness**: `ims_effectiveness_assessment` (case, round, due date, criteria, decision `EFFECTIVE` /
  `INEFFECTIVE` / `NEEDS_REVIEW`, the weighted score computed on the server, who approved), and
  `ims_effectiveness_score` (reviewer, weight, score, comment, absent). Not final while a required score is missing;
  the threshold and the quorum are settings until TBD-08 - never a number assumed.
* **The lifecycle**, as SRS §7.4: `DRAFT` → `SUBMITTED` → `UNDER_REVIEW` → `ACTION_REQUIRED` (or `DEFERRED`, or
  `NO_ACTION_REQUIRED` - generally for an improvement, with a reason and an approval) → `IN_PROGRESS` →
  `PENDING_VERIFICATION` → `PENDING_EFFECTIVENESS` → `CLOSED`; an ineffective result or a reopening → `REOPENED` →
  `ACTION_REQUIRED`, the earlier rounds kept. **Each transition is a command** (`POST /ims/cases/{id}/submit`, ...),
  never an edit of the status (WF-12); each checks its guards on the server and the record's `version` (two people
  at once: the second is told, not overwritten).
* **Closing re-checks everything**: every mandatory task verified or cancelled with a reason, the effectiveness
  approved, the required MOC and document revisions done (CAPA-07). By default a nonconformity is **never closed by
  a "no action" decision** (SRS §7.4, the conservative default).
* **From a finding**: approved `MAJ` and `MIN` → a corrective case; `OFI` → an improvement case for the committee;
  `PO` and `REFERENCE` → none. Automatic or by a button, as TBD-04 decides.
* **Acceptance**: CAPA-AC-01 to 10.

**Size**: 3 - 4 weeks. IMS-2 and IMS-3 may be released together, if the owner wants the first audit to run end to end
in one go (the specification's Phase 2 exit).

### 8.18 The legacy report imported (IMS-4)

> **Withdrawn on 2026-12-24** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).

**Inside the application, never through n8n (13.20)**: the specification asks for the source kept with its hash, a
dry run, a person's mapping and approval, and provenance per row (SRS §21.1) - an import is a record of its own here,
not a workflow somewhere else.

* The source PDF stored as a file in an IMS folder (its SHA-256 is computed as it is stored). Its table **turned into
  a spreadsheet by a person** and checked against the PDF - parsing one report's PDF tables in the application is not
  worth what it costs.
* `ims_import_batch` (kind `LEGACY_AUDIT_REPORT`, the source revision, status `DRY_RUN` → `APPROVED` → `IMPORTED`,
  or `DISCARDED`, the counts, who) and `ims_import_row` (page, `original_row_number`, the raw fields as `jsonb`, the
  mapped ones, warnings, state); unique on (source revision, page, row), so the same report is never imported twice.
* **The dry run** shows the counts by type - expected 117: 2, 44, 52, 16 and 3 - and every unit, standard or clause it
  could not map; a person maps them (the mapping kept for the next report); approved, it is imported in one
  transaction. **Nothing invented**: no root cause, no date of action, no auditor of a row, no closure - what the
  report does not say stays empty, and the cases are opened by people afterwards.
* The report regenerated from the imported rows and compared with the PDF: the order, the texts, the counts.
* Reading `xlsx` needs the same dependency as 8.16's export.

**Size**: a week.

### 8.19 Document control - the gaps only (IMS-5)

8.10's first step, with the specification's DOC requirements:

* `controlled_document` over `file_info` - a code unique **system-wide**, issued by 8.15's numbering in the form
  `<TYPE>-<UNIT>-<SUBUNIT>-<SERIAL>` (`FR-PLD-SE-005`), its type, its owner unit; `document_revision` over
  `file_details` - `DRAFT` → `IN_REVIEW` → `APPROVED` → `EFFECTIVE` → `SUPERSEDED` / `OBSOLETE`.
* **One effective revision per document** - a partial unique index `WHERE status = 'EFFECTIVE'`; a publication
  supersedes and makes effective **in one transaction** (DOC-AC-02, 03); the effective one stays effective until its
  successor is published.
* Periodic review and its reminder through 8.15's tasks; obsolescence keeps the archive; **retention (13.5) with it**.
* A revision **requested from a CAPA task** (DMS-INT-05): `document_request` (`CREATE` / `REVISE` / `OBSOLETE`, the
  reason, the revision it starts from), linked to the task; the task's verification reads the revision's state
  (DMS-INT-06) - the publication tells the case nothing by itself, the verifier decides.
* **Vocabulary**: `REVISION_PUBLISHED` in the file history means *made public* (a public link), not *effective* -
  in Persian «عمومی» and «نافذ», never one word for both.
* Then 8.10's steps 2 - 4: the form builder, 8.6's editable approval, the other document types.

### 8.20 After the first releases (IMS-6 and on)

> **Withdrawn on 2026-12-24** ([8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24)).

Each is its own release, in the owner's order, and each **reuses** 8.15 - its cases are `ims_action_case`s, its
tasks `work_task`s, its documents links, its history `ims_record_event`; none brings an inbox or a store of its own.

* **Processes and SIPOC** (PROC): `ims_process`, `ims_process_version` (pinned by what cites it), its units, its
  documents linked.
* **Indicators** (KPI): a definition, its versions (formula, limits), its periods - one per (indicator, period),
  unique - its measurements and deviations; a missing measurement found by a job is a case's source (`KPI_MISSING`).
  Measurements may come from a sheet through 13.20 - n8n calling `/api/v1/ims/kpi/...` with the sheet's revision as
  the measurement's source - once TBD-13 says where each indicator comes from.
* **Stakeholders, risks and opportunities** (a versioned assessment method), **management of change** (its six
  sections; affected documents as `document_request`s), **legal requirements and compliance**, **communications**,
  **management reports**.
* **CMMS, TSR, the ERP**: `ims_external_reference` (record, provider, external id, the state of the sync) when their
  APIs are known (TBD-20) - a work order closed is never proof of effectiveness.

### 8.21 Decisions: those the repository answers, and those wanted from the IMS owner

**Answered from the code** (the specification asks them because it could not see it):

| TBD | Answer |
|---|---|
| 31 - structure | one Spring Boot jar (Java 25), Thymeleaf, PostgreSQL 18, Flyway, packages by feature ([arch.md](arch.md)) |
| 32 - document and revision ids | `bigint` and an external UUID for each; a revision is a `file_details` row whose bytes never change; the current one is the highest version; a rename or a move changes no id; a delete goes to the bin, a purge removes it after the retention period |
| 33 - approval, inbox, obsolescence, numbering, review, distribution | none of them is there (8.12) |
| 34 - the access model | endpoint permissions, and folder and class grants (`READ` / `WRITE`) on roles, users and keys, inherited down the tree; no access per file; every list, search and download in the reader's scope ([access.md](access.md)) |
| 35 - files, preview, index, notifications | `StorageWriter`, the content queue, the webhook outbox - reused as 8.15 says; notifications do not exist (13.3) |
| 36 - users, organisation, audit trail | users and the trail complete; **no organisational structure** |
| 37 - referenced revisions after a change of access | kept by the purge guard (8.15); shown only to whoever may read them (8.14) |
| 38 - tests, baseline, switches | `./mvnw verify` against containers, `-Pscale` before a release, a switch per feature; **a staging environment is the operators' to name** |

**Wanted from the IMS owner, before the step that needs it** - unanswered, a rule becomes a setting with no default
that pretends to be policy, or the step waits; it is never invented (SRS §24):

| Before | Decisions |
|---|---|
| IMS-1 | TBD-19 (the source of units and who belongs to which - Active Directory or a page), TBD-10 (code formats), TBD-28 (the work calendar, working or calendar days, escalation) |
| IMS-2 | TBD-01 (who approves a programme and a report), TBD-02 (audit types, rescheduling), TBD-24 and TBD-30 (what reports count, who may export), TBD-09 (only for the deferred evaluation) |
| IMS-3 | TBD-03 (MAJ and MIN deadlines), TBD-04 (a case per finding, or merged), TBD-05 (deferring or rejecting an OFI), TBD-06 (root cause method), TBD-07 (verifier independence), TBD-08 (effectiveness quorum, weights, threshold), TBD-16 (when MOC is required - only if it gates a case in the first release) |
| IMS-4 | TBD-25, TBD-26 and TBD-27 (the historical forms, the three referenced reports, the report's start date and clause mapping) |
| IMS-5 | TBD-10, TBD-11 (publication, review, obsolescence, retention), TBD-29 |

### 8.22 Tests

* **The regression the specification asks for (DMS-REG) is mostly this suite already**: `TrashExclusionTest`,
  `FolderClassAccessTest`, `LargeTreeTest`, `ListQueryCountTest`, `SearchIndexTest`, the content search's tests,
  `BlobStoreContractTest`. `./mvnw verify` and `-Pscale` before every IMS release, and the suite run with IMS
  switched on and off.
* **New**: the unit scope against a random tree and an oracle, as `FolderClassAccessTest` does for classes; a linked
  document never disclosed - no name, folder or snippet on a page, a list, an export or an issued report - to a
  reader without its folder; the purge guard; codes issued by many threads at once, none twice; a case created from
  a finding on a retry, once; every lifecycle's transitions, allowed and refused, from one table (SRS §7.4);
  independence; two people on one record (the `version`); a reminder job stopped and started again, nothing sent
  twice; **the Dey 1404 fixture** - a dry run of 117 rows, by type, the three references not counted as findings.
  All with a fixed `Clock`.
* **At size** (`@Tag("scale")`): an inbox and a case list at 100,000 tasks over 500 units, in a reader's scope, the
  statements counted.

### 8.23 The order, and what "done" is

1. **IMS-0, before any code** (days): the owner accepts or changes 8.13 - which then is the ADR - and answers 8.21's
   decisions for IMS-1 and IMS-2; the Dey 1404 report is turned into its spreadsheet.
2. **IMS-1, the foundation** (8.15, with 13.3) - 3 - 4 weeks. Released with IMS switched off in production; the purge
   guard and the inbox are live, and the inbox serves the rest of the application too.
3. **IMS-2, audit** (8.16) - 3 - 4 weeks.
4. **IMS-3, CAPA** (8.17) - 3 - 4 weeks; with IMS-2 as one release, if the owner wants it so.
5. **IMS-4, the legacy report** (8.18) - a week; then the first use: the Dey 1404 report imported and its cases opened
   by the people whose cases they are.
6. **A pilot**: one audit programme through a real cycle, before anything else is built.
7. **IMS-5, controlled documents** (8.19, with 13.5), then 8.10's steps 2 - 4.
8. **IMS-6 and on** (8.20), in the owner's order.

It comes after the release of what is on `feat/document-store` (13.2, 13.4, 13.14), and keeps the rule of
2026-10-17: one large change in production at a time. 13.20 is independent of it, and its step 0 can run first.

**Done when** (the first release): an audit programme is planned, a session held, a finding recorded against an
exact revision of a document already stored here, reviewed and approved, the report issued as a file in its folder;
a case opened from the finding, its tasks done, verified and assessed effective, and the case closed - each step by
the person whose step it is, within their scope, each in the record's history; and the rest of the application
behaves exactly as before with IMS switched off.

### 8.24 The IMS lists paged by the database — **done 2026-12-23**

[Issue 131](issues.md#131-the-ims-lists-read-everything-they-may-show-and-cut-the-page-in-java--s2). The documents, the
approved library, the CAPA cases and the audit programmes were read whole, and the reader's scope, the search, the order
and the page worked out in Java. Nothing leaked; the cost of one page grew with every record of every unit. Now the
query answers one page, the reader's scope in it, as the files' lists do.

**As built.** `ImsListQuery` writes the statement of a list: `readableBy` is `ImsScopeService.ReadScope` as a condition,
`search` the search box, then the filters, the order, the page and its count. `ImsDocumentListService` asks it for the
documents and the library, `ImsCapaService` and `ImsAuditService` for theirs, the dashboard and the Excel files too.
`V3.34` adds `search_key` (code and title folded as `SearchKey` does, by `ImsSearchKey`) with a trigram index. The units a
reader may see go in as **one array parameter**, not by path as planned below: they are the organization's units, already
read for the page, and one parameter however many - what issue 114 was about cannot happen.

`ImsListScaleTest`, 50,000 documents, 20,000 cases and 500 programmes, before and after, in milliseconds (after: the range of three
runs, for an administrator and for a reader of some units):

| Page | Before | After |
|---|---|---|
| Dashboard | 2,067 - 2,602 | 55 - 127 |
| Documents | 762 - 985 | 35 - 89 |
| Documents, a search | 713 - 796 | 26 - 86 |
| Documents, by title | 804 - 1,483 | 56 - 104 |
| Approved library | 638 - 641 | 45 - 66 |
| CAPA cases | 342 - 375 | 34 - 61 |
| Audit programmes | 42 - 46 | 16 - 45 |

The plan it was built from:

| Step | What | Schema |
|---|---|---|
| 1 | **The dashboard counts**: its figures are counted in SQL within the reader's scope, instead of reading every document and case. The smallest step, on a page opened often | none |
| 2 | **The documents, the approved library and the CAPA cases**: units, confidentiality, status, search, order and page in one query with its count; the revision in force joined, not read for all | none expected |
| 3 | **A document's own page**: `listRevisions` resolves the files of all its revisions together, not one by one | none |
| 4 | **The audit programmes**, the same way - few of them, so less pressing | none expected |
| 5 | **The search by folded keys**: code, title and unit name as the files' search does it (`SearchKey`, a trigram index), so that ی/ي and ک/ك are one letter here too | a migration: the key columns and their indexes |

All five as one change.

**The reader's scope is the part to be careful with.** It is `ImsScopeService`'s: own unit, the grants with what is below
them, `IMS_COORDINATE`, the confidentiality clearances, and taking part in the record (a document's author or
coordinator; a case's owner, or whoever opened it). Written as SQL it must admit exactly the same records: the units are
matched in the query by path, never as a list of ids that grows (issue 114). The approved library ignores taking part.

**Done when**

* the old way and the new give the same records in the same order, page by page, for random units, grants, clearances
  and participants (as `FolderClassAccessTest` does for folders) - `ImsListEquivalenceTest`;
* the statements of each page are counted by a test, and do not grow with the records;
* a `scale` test measures the lists and the dashboard over many documents and cases - the figures of today's way are
  taken first, for what it gains is a guess until then;
* the Excel exports go through the same queries: every row, the same scope and filters, and no page.

---

### 8.25 The IMS keeps the documents and their approval — **done 2026-12-24**

**Asked by the owner**: the module is to number the organisation's documents and take them through their approval, and the rest is to go. It had never been
deployed, so nothing was in use.

| Gone | Stays |
|---|---|
| Audits: programmes, sessions, findings, evidence, frozen reports (8.16) | The register of controlled documents, their codes and revisions |
| Corrective action (CAPA): cases, root causes, verification, effectiveness (8.17) | The approval in stages, the return for correction, the signatures on the Word copy, the publication |
| Standards, editions and clauses; lookups; holidays | The units, their members and their roles' grants; the confidentiality |
| Tasks that stood by themselves, their deadline extensions and delegations; links to evidence | The inbox, for what waits in the approval of a document |
| Their permissions, messages, pages, tests and tables (`V3.39`) | The form builder and the Word templates - not asked about either way |

So **8.16, 8.17, 8.18 and 8.20 are withdrawn**, and 8.12 - 8.14, 8.21 and 8.23 as far as they speak of them; they stay above as the record of what was thought.
The code as it was is at the commit `b89df78`.

### 8.26 The module by what it does: from "IMS" to document control — **steps 1–2 done 2027-01-01 (`V3.48`); step 3 deferred to issue 175**

> **Steps 1 and 2 shipped in `V3.48` (2027-01-01).** Package `com.hnp.filemanagement.doccontrol`, routes `/document-control/**`,
> role `DOC_CONTROL_MANAGER` («مسئول کنترل اسناد»), permissions `DOC_CONTROL_*`, setting `document-control.root-folder-id`,
> upload channel `DOC_CONTROL`, and all 10 renamed tables are live; `docs/ims.md` is now `docs/document-control.md`.
> `controlled_document_type` (seeded with `PR`, `WI`, `BL`, `FR`, `PL`, `ST`) and `/document-control/settings/document-types`
> manage custom prefixes, review cycles, active toggles, prefix immutability once in use, and default multi-stage approval
> routes pre-loaded on first-cycle submission (`ControlledDocumentTypeTest`). Step 3 (`org_unit` → `identity`) stays deferred
> to issue 175.

**Asked by the owner**: the module's name and reach made general, while it may still be changed freely - it has never been deployed (production runs 2.16.1, the last migration on `main` is `V3.21`,
and its first migration is `V3.26`).

**Why the name is wrong now.** "Integrated management system" meant audits, findings, corrective action and risks. Those went out with
[8.25](#825-the-ims-keeps-the-documents-and-their-approval--done-2026-12-24). What stayed - a code, revisions, an approval in stages, signatures, publication - is of
use to any unit, and under this name a legal or a personnel unit takes it for somebody else's.

**Step 1: the name, all of it at once.** Before the first deployment: afterwards tables, permissions and addresses are expensive to rename.

| Where | Today | To be |
|---|---|---|
| The menu and the pages | «سامانه مدیریت یکپارچه (IMS)» | «کنترل و گردش اسناد» |
| The fixed role | `IMS_MANAGER`, «مسئول IMS» | `DOC_CONTROL_MANAGER`, «مسئول کنترل اسناد» |
| Addresses | `/ims/**` | `/document-control/**` |
| Tables | `ims_controlled_document`, `ims_document_revision`, ... | `controlled_document`, `controlled_document_revision`, ... |
| Permissions and their groups | `IMS_*` | `DOC_CONTROL_*` |
| Package, classes, messages, settings | `ims`, `Ims*`, `ims.*`, `filemanagement.ims.*` | `doccontrol`, the same without the prefix, `docControl.*`, `filemanagement.document-control.*` |

* **One new migration**, the next number, with `ALTER TABLE ... RENAME` for the tables and their constraints and indexes. `V3.26` - `V3.39` are not touched: development databases have them.
* **What is stored as a value is renamed with it**, or it is lost without an error: `permission` (`IMS_*`), the role's name, the setting `ims.root-folder-id`, the revision's status
  `PENDING_IMS_CHECK`, the task's kind `DOCUMENT_IMS_CHECK`, the size limit of the upload channel `IMS`, the entity names in `action_history`, and the links to `/ims/...` in notifications and tasks.
* **What people made keeps its name — and the dedicated folder mechanism stays**: the module's dedicated root folder in General Settings (`/settings/general`), its deletion protection, read-only guard in ordinary DMS Explorer, automatic hierarchical unit subfolders, and draft hiding (`search_hidden`) stay as they are. Only the setting key (`ims.root-folder-id` → `document-control.root-folder-id`) and UI label are renamed; whatever folder name, codes, and files people already made stay unchanged.
* **Not a name to use**: "automation" or "workflow" («اتوماسیون», «گردش کار») - people expect letters and referrals of those, and there are none here.
* No second address and no old permission is kept, since nobody has them. `docs/ims.md` becomes `docs/document-control.md`; the older sections here stay as they were written.

**Step 2: the kinds of document are settings, not code.** `PR`, `WI`, `BL`, `FR`, `PL` and `ST` are a constant in `ImsControlledDocumentService.VALID_TYPES` and again in the templates, so
a contract or a circular cannot be added without a release. This, more than the name, is what keeps the module to one unit.

* A table `controlled_document_type`: the title, the prefix of its codes, the months between reviews, whether it is in use; the six of today are its first rows, and codes given already do not change.
* **A usual route for each kind** - its stages and approvers - filled in when a document is sent for approval, and still changed there.
* A kind that a document uses is switched off, never deleted. Its prefix cannot change once a code was given by it.

**Step 3: the organisation's units belong to nobody's module.** `org_unit`, its members and its supervisor go to `identity`: giving access to a unit (13.25) uses them already
([issue 175](issues.md#175-structural-drift-god-classes-cross-feature-dependency-cycles-ims-boundary-drift-and-layering-violations--s3)). `ims_role_unit_grant` stays with the documents.

**Not to build now**: a general workflow engine (8.6 stands), or the approval of any file whatever. The second is a real possibility once this is in use, and would start from a file's page; nobody has asked for it yet.

**The order**: step 1 before the release, by itself, with no change of behaviour in it. Step 2 before the release if it can be, since the first real documents will be numbered by it. Step 3 when issue 175 is taken up.

**Done when**: `grep -ri ims` over the code, the messages and the pages finds only the applied migrations; a database at today's version is brought up with documents in every state, and each of them
goes on through its approval; a new kind is added on the page and a document of it is numbered, approved and published.

### 8.27 Word templates for the whole application — **steps 1, 2, 6 done 2027-01-01 (`V3.48`); steps 3–5, 7–8 planned**

> **Steps 1, 2, and 6 shipped in `V3.48` (2027-01-01).** Standalone `com.hnp.filemanagement.wordtemplate` module at
> `/word-templates/**` with `WORD_TEMPLATE_USE` (in `USER`) and `WORD_TEMPLATE_MANAGE`, independent of
> `filemanagement.document-control.enabled`, with its own protected raw-templates root folder `word-template.root-folder-id`
> in `/settings/general` and `WordTemplateTrashPurgeGuard`. Pre-publish validation (`DocxTemplateValidator`) hard-blocks
> unknown placeholders, unclosed/mismatched loops, and dry-run fill errors while surfacing unused schema fields as warnings.
> Generated `.docx` files save directly into real user working folders via normal DMS `FileService` write access/quotas/locks
> using configurable filename patterns (`{{contract_no}}-{{date}}`) and `NEW_OR_VERSION` / `NEW_FILE` modes, with a
> «ساخت از قالب» button in DMS Explorer and template/version provenance shown on `/files/file-info/{id}`
> (`WordTemplateStandaloneAndValidationTest`). Steps 3–5, 7–8 remain planned.

**Asked by the owner**: the Word templates made more general and wider.

**What there is**: a form is defined, a Word file with `{{field}}` is attached to it, a person fills the form in, and a numbered `.docx` comes out. Placeholders in the body, the tables, the headers and
the footers; rows repeated in a table (`{{#group}} ... {{/group}}`); versions, each submission held to the version it was filled with; a starter file made from the form.

**What it cannot do**, looked up in the code on 2026-12-31:

* it lives inside the document module, for those who hold its permissions, and every file it makes goes to one folder, `Forms`; a template's own `target_folder_id` is overwritten and never asked;
* values come from a person typing them, and from seven fixed ones (the code, the title, the date ...). What the system knows already - a contract's party on its folder, a document's revision -
  is typed again;
* a value is put in as it was typed: no thousands separator, no amount in words, no condition, no picture. A Jalali date is not checked;
* publishing does not compare the Word file with the form: a misspelt `{{plcae}}` is found in the finished document;
* its fields are not those of the metadata forms (13.26, `form/FieldType`): the same contract is described twice, in two ways;
* `{{approval_signatures}}` is removed, and the signatures always go to the end.

**What it is to become**: a part of the application by itself (`wordtemplate`), which document control uses as anybody else does.

| # | Step | What then works |
|---|---|---|
| 1 | **Out of the module**: package, tables, pages and permissions of its own (make a template; make a file from one), with its own dedicated root folder for raw `.docx` templates in General Settings (`word-template.root-folder-id`, separate from `document-control.root-folder-id`); a template belongs to a unit or to everybody. With 8.26's step 1, so that the tables are renamed once | any unit has its templates, independent of document control |
| 2 | **The file goes where it belongs**: a folder set on the template, the folder one stands in, or one chosen; the name from a pattern (`{{contract_no}}-{{date}}`); a new file or a new version. «ساخت از قالب» on a folder's page | a letter made in the contract's own folder |
| 3 | **One kind of field**: the types of the metadata forms, with the long text and the repeated rows added; values kept as values (a number, a day, true), not as shown text. What has the same key in the folder class's form is written as the file's metadata | the made file is found by its party, its amount and its end |
| 4 | **Values the system knows**: `{{folder.party}}` (the nearest folder's metadata), `{{file...}}`, `{{document.code}}`, `{{document.revision}}`, `{{user.name}}`, `{{unit.name}}`, `{{today}}`. The form is filled with them, and a person corrects what the template lets them. `{{key}}` means what it does today | nothing typed twice |
| 5 | **More in the Word file**: a value's form (`{{amount\|separated}}`, `{{amount\|words}}`, `{{date\|long}}`); a part shown on a condition (`{{?has_guarantee}} ... {{/has_guarantee}}`); repeated paragraphs, not rows alone; a picture (a logo, a signature, a QR code of the document's address); the signatures where `{{approval_signatures}}` stands | real contracts, minutes and letters |
| 6 | **Checked before it is published**: what the Word file names and the form does not have, what the form asks and the file never uses, a group left open; and a trial with made-up values. An unknown name stops the publication | no `{{...}}` in a signed letter |
| 7 | **PDF** beside the Word file, by the converter of 13.9 | a copy nobody edits |
| 8 | **By a program**: API v1 makes a file from a template with values as JSON, with a switch of its own on the key; and many at once from an Excel file, a row each, in the background | n8n and the ERP make their letters here |

**What must hold.**

* **The person's own access**: a value from a folder is read as whoever makes the file, and a value they may not read is refused, not left blank. The file is stored as any upload: write on the folder, its class, its form, the quota.
* **A closed list** of forms, conditions and sources, written in the manual. No expression language: a template is written by people, and would be a program run on the server.
* **A value is text in the document**, never markup of its own. The checks of a template file stay as they are: its size, its parts, nothing from outside.
* **The work is done outside a transaction**, two at once at most, as [issue 198](issues.md#198-slow-storage-and-word-generation-occupy-database-connections--s2--p2) plans for the signed copy: one way for both.
* **Raw templates vs. generated files (decided 2027-01-01)**: raw `.docx` template files are stored under their own dedicated, protected root folder configured in General Settings (`word-template.root-folder-id`, read-only and non-deletable in ordinary DMS Explorer, separate from `document-control.root-folder-id`), keeping them as real `file_info`/`file_details` rows covered automatically by SHA-256 `IntegrityCheck`, `StorageCopy`, and storage reports. Generated output files are separate ordinary DMS files stored directly in their own working folder (contracts, HR, letters, or a controlled document's folder) — never forced under the templates root or a single `Forms` folder.
* **A made file is held to its template's version**, and what was typed is kept with it (`template_version_id`, `generated_file_info_id`, `generated_file_details_id`, and submitted values), so which template and exact template version produced the file stays clear even after moves, renames, or newer template versions — surfaced on the file page (`/files/file-info/{id}`), with `TrashPurgeGuard` protecting referenced template versions. The values may be personal: never logged.
* Templates that exist go on giving the same document after each step.

**Not to build now**: a Word editor in the browser; Excel and PowerPoint templates (the same names could serve them, once somebody asks).

**The order**: 1 with 8.26, before the release. Then 6, small and wanted at once; 2 - 4, the greater part of the use; 5; 7 after 13.9; 8 last. **To be asked before step 3**: five to ten real Word files of
different units, to see which forms, conditions and pictures they need - step 5 is built from those and not from this list.

## Phase 9 — API keys and an S3-style API v2

Machine access today is one shared account with HTTP Basic and four endpoint permissions. This phase
gives it credentials of its own, scopes those credentials to folders, and puts a second API in front
of them whose shape an integrator already knows.

### 9.0 First: two different things were both called "S3-compatible"

[Phase 4](#phase-4--s3-as-a-storage-backend) makes this application a **client** of S3 — bytes move
to an object store and `BlobStore` reads them back. This phase makes it look like a **server** of S3 —
callers address objects the way they would address them in a bucket.

They point in opposite directions and both were called "S3-compatible". Phase 4's heading was
therefore changed to "S3 as a storage backend", and this one is deliberately named **S3-*style***,
not S3-compatible. §9.4 says exactly how far the resemblance goes.

### 9.1 The prerequisite: folder grants gain a verb — **done**

> Shipped as migration `V2.0`. `role_folder` and `user_folder` carry a `permission` column, both are
> mapped as entities (`RoleFolderGrant`, `UserFolderGrant`) because a join table with a third column
> can no longer be a `@ManyToMany`, `FolderAccess` keeps a readable and a writable path list, every
> upload path calls `requireWriteAccess`, and the role page sets each folder to none / read / write.
> Existing rows became `READ`, which is what they already meant, so nothing changed for anyone.
>
> Two things worth knowing for the steps that follow. **Replacing a role's grants merges rather than
> clears and re-adds** — the key is (role, folder), so removing and re-adding the same folder in one
> transaction puts two objects with one identifier in the persistence context and Hibernate refuses
> the flush. And **the write check runs before the taxonomy chain is validated**, so a refusal cannot
> be used to discover which category/sub-category/tag triples exist.

A grant is one boolean today: `FolderAccess.allows(path)` means "may read". There is no way to say
"may write here", and worse, **uploading is not checked against folder access at all**
([issue 76](issues.md#76-a-folder-access-grant-does-not-gate-uploading-into-that-folder--s2)). An
API key "with write access to a folder" is a sentence the system cannot currently enforce, so this
comes first.

`V1.5` anticipated it in writing:

> Adding "read here, write there" later is a column on these two tables rather than a new model —
> but it is not added before something actually needs it.

Something needs it.

| | |
|---|---|
| Schema | `permission` on `role_folder` and `user_folder` — `READ` or `WRITE`, where `WRITE` implies `READ` |
| Mapping | the two stop being pure join tables: `User.folders` and `Role.folders` become `Set<FolderGrant>`, not `Set<Folder>` |
| `FolderAccess` | two path sets instead of one; `allows` splits into `canRead` and `canWrite` |
| Enforcement | `requireWrite` at the top of the three upload paths, which closes issue 76 |
| UI | the role page's folder checkbox becomes three-state: none / read / write |

Nothing above is specific to API keys. It is the missing half of Phase 6, and the interface needs it
too.

### 9.2 API keys — **done**

> Shipped as migration `V2.1`. A key is `fmk_{keyId}_{secret}`, stored as the id plus a SHA-256
> hash, shown once at creation and never again; it carries a title, a description, an optional
> expiry and its own folder scopes, and is managed on its own screen under
> `/api-keys`. `ApiKeyAuthenticationFilter` sits in front of Basic on the `/api/**` chain and
> authenticates or steps aside — it never writes an error, so a bad key and a bad password
> produce the same 401 from the same entry point.
>
> **A key holds `API_KEY` and `API_HEALTH_TEST`, and nothing else.** The v1 file permissions
> belong to the shared machine account; a key inheriting them would reach every file in the
> system. The health probe is granted so that a newly issued key can be proved to work on the
> day it is issued. The endpoints a key is actually for arrive in §9.3.
>
> **The key id is hex, not base64.** Both halves were base64url at first, and base64url's
> alphabet contains the underscore the credential is split on — so roughly one key in four came
> out unusable, intermittently and only once generated. Anything that becomes part of the
> credential before the separator has to come from an alphabet that cannot contain it.

A section of its own, separate from users, because a key is not a person.

```sql
api_key        (id, key_id, secret_hash, title, description, expires_at NULL,
                enabled, revoked_at, last_used_at, created_at, created_by)
api_key_folder (api_key_id, folder_id, permission)
```

* **The key is `fmk_{key_id}_{secret}`.** The embedded `key_id` is what makes verification a single
  indexed row read rather than a scan of every hash in the table.
* **Only `secret_hash` is stored**, SHA-256, and the plaintext is shown once at creation and never
  again. A random secret has full entropy, so bcrypt buys nothing here and would put a deliberate
  delay on every API request. §9.4 explains why hashing is an option at all.
* **`expires_at` is nullable** — null means it does not expire. `revoked_at` is the separate,
  deliberate kill switch.
* **`last_used_at` is written at most once every few minutes**, not on every call: a read-only API
  that writes a row per request is not a read-only API.
* **`created_by` is not decoration.** `action_history.created_by` is a foreign key to `user`, so
  anything a key does has to be attributable to a person or the audit trail breaks. It is invisible
  in the interface; it exists so the log stays complete.
* **What a key does is recorded as the key's — done (2.3.0).** A key acts in its creator's name,
  so `created_by` and `action_history.user_id` hold that person; since `V3.3` the key is recorded
  beside them - `created_by_api_key_id` on `file_info` and `file_details`, `api_key_id` on
  `action_history`, read from the request (`ActingApiKey`) in the two places a file or a revision
  is created and in `ActionHistoryService`, so no caller can forget it. The file page shows
  «از طریق API با کلید «title»» in the creator's place, the title as the key has it now.
  Still to come, **not started**:
  * ~~**Recording downloads.**~~ — **done (2.7.0)**, in a table of its own rather than as a
    `DOWNLOADED` event of the file history: a download is tens of times as common as a change, and
    kept for a period of its own (`filemanagement.downloads.retention-days`, 365). One row per
    download - the person, or the key and its creator, or nobody (a share link, the public files),
    always the address - through each of the six ways out; written off the request by
    `DownloadRecorder`, so it never slows or fails one. `/files/downloads`, a file's page and the key's
    activity page read it (`FILE_DOWNLOADS_PAGE`).
  * ~~**A key's activity page.**~~ — **done (2.5.0)**: `/api-keys/{id}/activity`
    (`API_KEY_ACTIVITY_PAGE`, in the API keys group), what the key uploaded, added, changed and
    deleted, newest first, read from the file history (`file_history.api_key_id`, indexed), under
    the reader's folder access.
  * The shared v1 account (HTTP Basic) is a user, not a key, and is recorded as that user; telling
    "through the API" apart for it would need a channel column (`WEB` / `API`), left out until
    someone asks the question.
* **A key cannot be scoped to a folder its creator cannot see** (administrators excepted). Without
  that rule, the permission to create keys quietly becomes the permission to reach everything.

### 9.3 The v2 API — **done**

> `ObjectStoreApi` and `ObjectStoreService`. A bucket is a top-level folder, a key is everything
> below it flattened with `/`, and the version is a segment of the key. Listing supports `prefix`,
> `delimiter=/` with `commonPrefixes`, `max-keys` and `continuation-token`; writing appends a
> version and answers with the canonical key it landed on.
>
> **Folder access reaches it without a single new check.** `FolderAccessService.accessFor` reads
> the API key out of the security context and resolves the key's own scopes instead of the
> creator's — so every existing enforcement point became key-aware at once. Threading an
> `apiKeyId` parameter through instead would have meant an extra argument on every service that
> takes a `principalId`, and every one of those is a place to forget it, on a security check,
> silently.
>
> A listing gathers the subtree and sorts it in memory: the key space is derived from the folder
> tree rather than stored, so there is no index to page over. Three queries, and right at this
> size — 1358 files in the whole installation. `file_info.folder_id` and a real key column
> (Phase 7) are what would change that.
>
> **Two things a review found after it was first called done.** The key was sliced out of
> `getRequestURI()`, which is the *raw* request line — so a Persian file name arrived
> percent-encoded and was stored as `%DA%AF%D8%B2…`, on disk and in `file_info`. The key is now a
> `{*key}` capture, which Spring decodes; the lesson is that `getRequestURI()` is never the thing
> to parse a name out of. And because file names are unique per *sub-category* rather than per tag
> folder, a `PUT` under one tag could append a version to the file that owns that name under a
> sibling tag, then answer 404 for the key it had just written — the write access checked was the
> named folder's, the write landed elsewhere. That is now a 409 before anything is stored, as is a
> `PUT` to an explicit `v{n}` (it answered 417 through `BusinessException`; the table below had
> promised 409 all along). Both have tests in `ObjectStoreApiTest`. The OpenAPI document, too,
> had lost its most important entry: the download and the `?metadata` variant share a path and a
> method, a document holds one operation per pair, and springdoc had kept the wrong one. `HEAD` is
> now an explicit handler (answering from the row, not by reading the file and discarding it) and
> the `?metadata` twin is hidden from the document; `OpenApiDocumentTest` asserts the download is
> the `GET` that is described.

Bucket, key, and the five operations an integrator expects:

| Operation | Request |
|---|---|
| List | `GET /api/v2/{bucket}?prefix=&delimiter=/&max-keys=&continuation-token=` |
| Download | `GET /api/v2/{bucket}/{key}` — honours `Range` |
| Metadata | `HEAD /api/v2/{bucket}/{key}`, or `GET …?metadata` for the same as a JSON body |
| Upload | `PUT /api/v2/{bucket}/{key}` |
| Delete | `DELETE /api/v2/{bucket}/{key}` |

**A bucket is a top-level folder.** Not every folder: a bucket cannot contain a bucket, and in S3
there are no folders at all — `a/b/c.pdf` is one flat key and the "folders" are prefixes. Modelling
nested folders as nested buckets would confuse precisely the person this API is shaped for. One
level of buckets, everything below it a prefix.

`folder.name` is already the right thing to name a bucket with: it is documented directory-safe (no
`.`, no space, no `/`) and `uq_folder_sibling_name` makes it unique among siblings — and top-level
folders are all siblings, so it is globally unique. §9.7 covers the one way it deviates from AWS's
naming rules.

**The version is part of the key**, which is the decision taken for this phase:

```
IMS/IMS_Document_System/HSED/BL-HRM-JC-001/v3/BL-HRM-JC-001.pdf
```

The first segment is the bucket and everything after it is the key. That is exactly the layout on
disk today, and it answers "S3 has no versions" without implementing versioning: a version is a path
segment like any other.

**Writing appends a version; it does not overwrite.** In S3 a `PUT` to an existing key replaces it.
Here a file's versions are immutable, which for a document system is the point rather than a
limitation:

* `PUT .../{fileName}/{fileName}.pdf` — no version segment — creates the next version, and the
  response says which one in `x-fm-version`;
* `PUT` to an explicit `v{n}` answers `409`, and so does a file name already taken by a file under
  a sibling tag folder — names are unique per sub-category, and the alternative is a version
  landing somewhere the caller did not name.

`DELETE` on `.../v2/file.pdf` maps onto the existing `deleteFileDetails`: one format of one version,
and removing the last version removes the file.

Responses are JSON rather than S3's XML. There is no real S3 client to satisfy (§9.4), and JSON
keeps v2 consistent with the rest of the API. Familiar headers stay familiar: `ETag`,
`Content-Length`, `Last-Modified`, `Range` / `Content-Range`.

### 9.4 What this is not, stated plainly

**`aws s3 cp` will not work against it, and neither will the AWS SDKs.** Every real S3 client signs
with Signature V4, and implementing SigV4 would mean:

* verifying a four-step HMAC chain over a canonical request, including the chunked
  `STREAMING-AWS4-HMAC-SHA256-PAYLOAD` body format the CLI uses for uploads;
* multipart upload, because the CLI switches to it automatically above roughly 8 MB — without it,
  large uploads simply fail;
* ETag semantics clients verify (MD5 for a single `PUT`; MD5-of-part-MD5s plus `-N` for multipart);
* and **storing every secret reversibly**, because SigV4 is a symmetric HMAC: the server must know
  the plaintext secret to recompute the signature. That single consequence is what lets §9.2 hash
  secrets instead.

The goal is a shape people recognise, not a protocol they can point tooling at. Authentication is
therefore a bearer credential — `Authorization: Bearer fmk_…` — and the documentation must say
outright that this is S3-*style*, so nobody plans an integration around a CLI that will never
connect. If real S3 compatibility is ever wanted it is its own phase, and it starts by making
secrets recoverable - planned in [9.10](#910-an-s3-compatible-mode--in-progress-290---2120-authentication-objects-listing), which since
2026-10-04 turns v2 itself into the S3-compatible surface and retires this one.

### 9.5 Actuator — **done**

> `health` and `info` only, with `readiness` and `liveness` as separate groups, behind an
> `@Order(0)` chain that permits the three health URLs and refuses everything else under
> `/actuator` whether or not it is exposed. Details and component names are off, so the answer is
> `UP` or `DOWN` and nothing more. `deployment.md` was rewritten around it.
>
> **The settings live in `management.properties`, imported by both `application.properties`** —
> because `src/test/resources/application.properties` *shadows* the main file rather than adding
> to it, so anything written only in the main one is absent from every test. The first version of
> this work asserted Spring Boot's defaults and would not have noticed the real configuration
> being wrong.

This closes [issue 41](issues.md#41-no-actuator-no-metrics-no-real-health-check--s2), which was
planned in Phase 1 and never done — `pom.xml` carries no actuator dependency at all.

* Expose `health` and `info`. Never `env`, `beans`, `configprops` or `heapdump`.
* `management.endpoint.health.probes.enabled=true` for the `readiness` and `liveness` groups.
* **`/actuator/**` needs a security chain of its own.** Without one it falls into the browser chain,
  whose form-login entry point answers an unauthenticated probe with `302 /login` — and `GET /login`
  returns `200`, so a health check would report a healthy application with its database down. That
  is the same failure `SecurityConfig` already documents at length for the API chain.
* **[deployment.md](deployment.md) has to be revised with this.** It currently states that no
  actuator exists and builds its whole health-check section on that, recommending `GET /login` for
  liveness and `GET /files/public-files` as the closest thing to a readiness probe. Both become
  wrong the day this ships.

### 9.6 OpenAPI — **done**

> springdoc-openapi 3.1.0, the line that targets Boot 4. Two groups rather than one —
> `v2-object-store` and `v1-files` — because they are two contracts that happen to share a
> prefix, not two versions of one. `/resource/**` is not described: those endpoints belong to
> this application's own screens and change with them, and a test asserts they stay out.
>
> Behind `VIEW_API_DOCS` on the browser chain, not the machine one, so an anonymous visitor is
> sent to the login page rather than being answered with a Basic challenge the browser would
> turn into a native password box. The path is `/api-docs`, not springdoc's default
> `/v3/api-docs`, which is one character away from `/api/**` and would land in the machine
> chain.
>
> **Both halves switch off independently and are tested doing so**, because a property that
> quietly does nothing looks exactly like one that works.
>
> The settings live in `openapi.properties`, imported by both `application.properties` files.
> The test copy *shadows* the main one — same classpath name, and the test copy wins — so
> anything the suite must exercise from the shipped configuration has to be imported rather
> than written in the main file, where it would be silently absent from every test.

`springdoc-openapi` 3.x, whose major version tracks Spring Boot's; pin the current stable release at
implementation time rather than from this document.

* Swagger UI is served from the classpath of the dependency itself, so it works offline. This is
  **not** the `/webjars/` failure mode `ui.md` records — that one depends on Maven having resolved
  an artifact at runtime.
* A `GroupedOpenApi` limited to `/api/**`, so the internal `/resource/**` endpoints the pages use do
  not appear in a document meant for outside callers.
* **Enabled in production, and switchable** — the decision taken for this phase. Two properties
  (`springdoc.api-docs.enabled`, `springdoc.swagger-ui.enabled`) default to on and can be turned off
  without a rebuild, and the UI sits behind its own permission rather than being public.

### 9.7 The question of underscores — and why not to migrate

AWS bucket names may not contain `_` or an uppercase letter. `IMS_Document_System` breaks both
rules. The temptation is an update that rewrites `_` to `-` across the taxonomy.

**Do not.** It buys nothing and costs a great deal:

* nothing here checks those rules, because no real S3 client is the target (§9.4);
* a category or sub-category name **is** a directory name on disk, and it is denormalised into
  `file_info.file_path`, `file_info.relative_path`, `file_details.file_path` and
  `file_details.relative_path`
  ([issue 35](issues.md#35-paths-are-denormalised-into-three-places--s2)). Renaming means moving
  directories *and* rewriting four columns across every row — the exact shape of migration that
  loses files;
* [Phase 7.1](#71-first-decouple-the-storage-key-from-the-structure--done) makes a rename free by
  decoupling the storage key from the structure. Doing it before then is paying full price for
  something that is about to cost nothing.

**Normalise at the boundary instead.** The v2 layer resolves a bucket name case-insensitively and
treats `_` and `-` as equivalent, so `ims-document-system` and `IMS_Document_System` reach the same
folder and nothing stored changes. Two folder names that collide once normalised would be ambiguous
— check for that before shipping, and enforce uniqueness of the normalised form from then on.

### 9.8 The steps

| # | Step | Migration | Independent? |
|---|---|---|---|
| 0 | `permission` on the two grant tables; `FolderAccess` splits; upload gated; role page three-state — **done**, `V2.0` | `V2.0` | prerequisite for 1 |
| 1 | `api_key` + `api_key_folder`; bearer filter on the API chain; the "API keys" page — **done**, `V2.1` | `V2.1` | needs 0 |
| 2 | Actuator, its security chain, and the deployment.md revision — **done** | — | yes |
| 3 | `/api/v2/**` — the five operations, bucket and key resolution, version in the key — **done** | — | needs 1 |
| 4 | springdoc, grouped to `/api/**`, switchable — **done** | — | yes |

Steps 2 and 4 depend on nothing else here and can ship whenever.

### 9.9 What Phase 7 does to this

**Bucket and key names are an external contract, and Phase 7 makes folders renamable and movable.**
A rename changes the keys of everything beneath it, and any caller holding those keys breaks. The
position taken here is a filesystem gateway's — keys follow names, and a rename is a visible,
documented event — rather than inventing a second, immutable key space. If that turns out to be
unacceptable to an integrator, the alternative is an id-based key space alongside the name-based
one, and it is cheaper to add then than to retrofit stability onto names now.

**Done when:** a key can be created with a title, a description and an optional expiry; its secret
is shown once and never again; it reaches exactly the folders it was scoped to and no more; the five
v2 operations work against a bucket with the version in the key; uploading is refused where the
grant is read-only; `/actuator/health` reflects the database; and the API documents itself at a URL
that can be switched off without a rebuild.

### 9.10 An S3-compatible mode — in progress (2.9.0 - 2.12.0: authentication, objects, listing)

> **What 2.9.0 has** (2026-10-05), at `/s3` (`com.hnp.filemanagement.s3api`, the manual is
> [api-s3.md](api-s3.md)):
>
> * **S3 keys** (9.11 item 3): the kind chosen on the key form, the three capabilities of 9.10.8 on
>   it; the access key id (`FM` and 18 characters) and the secret (40) shown once; the secret
>   AES-256-GCM-encrypted under `filemanagement.s3-api.secret-encryption-key`
>   (`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`), the key id its associated data. Migration `V3.7`.
> * **Signature V4** (`SigV4`, `S3AuthenticationFilter`, a chain of its own): the `Authorization`
>   header and pre-signed URLs (at most 7 days), 15 minutes of clock skew, `host` and
>   `x-amz-content-sha256` required among the signed headers; a body whose hash was signed checked
>   against it; `aws-chunked` bodies (`AwsChunkedInputStream`) in all three streamed forms, every
>   chunk's signature chained from the seed and a trailer's checked, `crc32`/`crc32c`/`sha1`/`sha256`
>   trailers compared with the bytes - all of it before anything is stored. The signed path is
>   accepted with or without the `/s3` prefix, so a host of its own can map onto it. A `V1` key is
>   refused here; an `S3` key is refused as a bearer.
> * **The operations**: `PutObject` (9.10.5 and 9.10.6 as written - one transaction, a refused file
>   takes the folders it made with it), `GetObject` / `HeadObject` (`versionId`, `ETag`,
>   `Last-Modified`, the download recorded as `S3`, apart from the old v2's `API_V2`), `DeleteObject` (9.10.7), and a folder's
>   `key/` by `PUT` and `DELETE`. Errors in S3's XML.
> * **Tested** by the AWS SDK for Java v2 against the application (`S3ApiTest`), the decoder on AWS's
>   own published example (`AwsChunkedInputStreamTest`), the cipher (`S3SecretCipherTest`).
>
> **Interim, until the rest of step 3**: a bucket is a top-level folder found by its name, lower-cased
> with `_` read as `-` (`S3ObjectService.bucketName`) - not yet `folder.bucket_name`; the `ETag` is the
> first 32 hex digits of the revision's SHA-256, not an MD5 (9.10.10 item 4); a folder is found by name
> level by level through `uq_folder_sibling_name`, not by `key_path`.
>
> * **Bucket requests** (added after n8n's S3 node, tried by hand, asked `GetBucketLocation` before a
>   download): `ListBuckets`, `HeadBucket`, `GetBucketLocation` (`us-east-1`, named rather than empty -
>   n8n reads the element's text), `GetBucketVersioning` (`Enabled`); `CreateBucket` and `DeleteBucket`
>   a `501 NotImplemented`.
>
> **What 2.12.0 adds** (2026-10-07):
>
> * **`ListObjectsV2` and `ListObjects`** (`S3ListingRepository`): S3's byte order (`COLLATE "C"`),
>   `delimiter=/` (child folders as common prefixes, empty ones too), a prefix matched without case,
>   continuation tokens, `start-after`, `marker`, `encoding-type=url`, `max-keys` up to 1000; a key is
>   a title in one format, listed as its newest version there; only what the key may read, a folder's
>   name where it may pass through. **`key_path`** (`V3.9`, 9.10.10 item 1) on every folder, kept by
>   create, rename and move, and two byte-ordered indexes, so a page reads about as many folders as it
>   returns - measured on 20,000 folders and 41,000 objects (`S3ListingScaleTest`), its order proved
>   against an oracle at page sizes of 1 to 1000 after every key (`S3ListingOrderTest`).
> * **`DeleteObjects`**: up to 1000 keys, each in a transaction of its own, `Quiet`, a body read with
>   no DTD (XXE) and checked against its signature.
> * **`DeleteObject` with `versionId`** deletes that version; without, the key's format's versions -
>   the whole file, every format, before ([issue 115](issues.md#115-an-s3-delete-of-one-version-deleted-the-whole-file--s1)).
> * **A sub-resource is never the object**: `?tagging`, `?acl`, `?uploadId`, `x-amz-copy-source`, a
>   `POST` to an object - a 501, where `DELETE …?tagging` had deleted the file
>   ([issue 116](issues.md#116-an-s3-request-for-a-sub-resource-of-an-object-was-taken-for-the-object--s1)).
>
> **What 2.14.0 adds** (2026-10-08): **multipart upload** (step 5) - as written in 9.10.4: the parts
> wait in the upload temporary directory, an abandoned upload is cleared after a day
> (`expire-hours`), the completed file goes through the same path as any upload. Its `ETag` is the
> one a `PUT` of the same bytes gets, not S3's `md5-of-md5s-N` (the `md5` column of 9.10.4 is still
> to come, for both). Tested through the AWS SDK: parts in parallel and out of order, a part sent
> twice, two completions at once, another key's upload, the cap as parts arrive, the sweep
> (`S3MultipartTest`, `S3MultipartLimitsTest`).
>
> **Still to come**: `ListObjectVersions`, `CopyObject`, `UploadPartCopy`, `x-amz-meta-*`
> (12.2 step 4, done in 2.13.0), `folder.bucket_name`, and two uploads creating one path at once answered as one
> (today the second may fail on the unique name, and is retried by the client). 9.11's renewal and
> replacement key came in 2.11.0. Before a release is used by an integration: `aws`, `rclone`,
> `boto3` and the S3 node of n8n by hand (9.10.11) - `aws s3 sync` and `rclone sync` now among them.
>
> **Next on the S3 surface, deferred by decision (2026-10-08)** - Phase 11 goes first; these two are
> the S3 surface's next steps when it is taken up again:
>
> 1. **An `ETag` that is the object's MD5** (9.10.4's `md5` column). Today it is the first 32 hex
>    digits of the SHA-256: right for telling a change and for `If-Match`, but it looks like an MD5
>    and is not one, and a client that checks an upload by comparing the `ETag` with the MD5 it
>    computed - `rclone` does, for an object sent in one request - finds them differ and may report
>    the transfer corrupt; `rclone check` and `sync --checksum` see every object as changed. The fix:
>    `file_details.md5`, computed beside the SHA-256 as the bytes are written (no second read),
>    backfilled for the revisions stored before as the checksum was (1.8.0), and the `ETag` the MD5
>    of the whole object - a multipart one's too, which S3 would not give but which lets a client
>    check every object the same way. `n8n` and `aws s3 cp` do not check it, which is why it has not
>    been met yet. To be tried with `rclone` itself when built.
> 2. **`CopyObject`** - `aws s3 cp` / `mv` from one key to another on this server, `rclone copyto` /
>    `moveto` server-side: today a 501. Here a copy is a new file (or a new version of the title at
>    the destination) of the same bytes, through the checks of an upload; a move is that copy and
>    the source's delete as S3 deletes - the source's history does not travel with it, unlike the
>    web's move of a file. Written so in api-s3.md when built.

> **Rewritten 2026-10-04**, replacing the plan of a third surface beside v2: **API v1 stays exactly
> as it is; API v2 becomes S3-compatible** - so that standard S3 clients (the S3 node of n8n, `aws`,
> `rclone`, `boto3`, the SDKs) connect to it as they would to any S3 store. The first scope is the
> five things an integration needs: **upload a file, download a file, delete a file, create a
> folder, delete a folder** - and an upload that **creates the folders its key names**, if the key
> is allowed to. What prompted it: an ERP whose attachments (of contracts, statements, ... of
> thousands of people and companies) an n8n workflow is to file here every half hour, under
> `ERP/{person}/{kind}/{document}/`, creating each folder the first time it is needed (the example at
> the end of this section). The credentials it needs first are [9.11](#911-api-key-lifecycle-renewal-a-replacement-key-and-the-kind-of-key--planned).

#### 9.10.1 What stays, what changes

* **API v1** (`/api/v1/**`, `Authorization: Bearer fmk_…`, multipart, JSON) - **unchanged**: the
  APEX clients use it, and every test it has today must pass unchanged at every step below.
* **API v2 today** (`/api/v2/**`, Bearer, JSON, the version as a segment of the key, 9.3) is
  S3-*style*, not S3: no S3 client can talk to it (9.4). It is **replaced** by the S3-compatible
  surface - once step 0 below has shown nothing uses it; if something does, it is kept until that
  client has moved, and the two run side by side.
* **The old v2 is removed only once the S3 surface is proven, never before** (decided 2026-10-05;
  2.9.0 serves both, `/api/v2` and `/s3`). All of these, in this order:
  1. the S3 surface **complete for its clients** - at least multipart upload, `ListObjectsV2`,
     `HeadBucket`/`ListBuckets` (steps 3-5), so nothing that could use v2 is left without a way;
  2. **tried by hand** with `aws`, `rclone`, `boto3` and the S3 node of n8n (9.10.11), and the ERP
     workflow (9.10.13) running on it **in production for at least a month** without a fault
     traced to the surface;
  3. **nothing on v2 for that month**: no `file_download` row with `channel = 'API_V2'` (the S3
     surface records `S3` since 2.9.0, so the two are told apart), no v2 request in the access log
     or the audit trail, every key that used it moved to an S3 key;
  4. then, in a release of its own: `ObjectStoreApi` and `ObjectStoreService` deleted with their
     tests and their OpenAPI group, a request to `/api/v2/**` answered `410 Gone` for one release,
     `API_V2` kept in `DownloadChannel` for the rows that hold it. If any condition fails, v2 stays
     beside `/s3`, unchanged - running both costs nothing but the code.
* **Folders stay real.** A folder here is a row with grants, tags, a label and a depth limit, not a
  prefix. The S3 surface is a view of the tree; nothing about the tree, the storage keys or the
  bytes changes for it.
* **Every rule the application has applies to the S3 surface too**: the content check against the
  extension, the upload policy and the server's cap, the folder access of the key, the file
  history, the download records, deletions only through `FileService`.

#### 9.10.2 Signature V4 - what it is, and why it is the bulk of the work

Every S3 client authenticates with **AWS Signature Version 4**. The key has two halves: an access
key id, public, and a secret access key, which **never travels**. For each request the client
builds a *canonical request* - method, path (URI-encoded exactly as S3 does, segment by segment,
`/` kept), sorted query string, the headers it signs (`host`, `x-amz-date`, `x-amz-content-sha256`,
...), and the SHA-256 of the body - and signs it:

```
string to sign = "AWS4-HMAC-SHA256" \n timestamp \n date/region/s3/aws4_request \n SHA-256(canonical request)
kDate    = HMAC("AWS4" + secret, date)
kRegion  = HMAC(kDate, region)
kService = HMAC(kRegion, "s3")
kSigning = HMAC(kService, "aws4_request")
signature = hex(HMAC(kSigning, string to sign))

Authorization: AWS4-HMAC-SHA256 Credential=AKID/20261004/us-east-1/s3/aws4_request,
               SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=fe5f80f7…
```

The server recomputes the same and compares, in constant time. What it gives: the secret is never
on the wire; a request cannot be altered in transit (the path, the signed headers and the body's hash
are in the signature); a captured request is replayable for 15 minutes at most (`x-amz-date` is
checked); and a URL can carry the signature and an expiry (a *pre-signed* URL: a download link
valid for an hour, without handing out the key).

What it costs here:

* **The server must hold the secret itself**, since HMAC is symmetric - today's keys keep only a
  SHA-256 of the secret, from which no signature can be computed. So an S3 key is a kind of its own
  (9.11): its secret kept **encrypted (AES-GCM) under a master key from the environment**
  (`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`), decrypted only to verify a request.
* **The computation must match the client's bit for bit** - the encoding of a Persian key in the
  path, the order of parameters, spaces in header values, a path a proxy rewrote. Any difference is
  `SignatureDoesNotMatch`.
* **Streamed bodies are signed differently.** `aws` sends an upload in signed chunks
  (`STREAMING-AWS4-HMAC-SHA256-PAYLOAD`), each chunk's signature chained to the previous one; recent
  SDKs send `STREAMING-UNSIGNED-PAYLOAD-TRAILER` with a checksum after the body; some send
  `UNSIGNED-PAYLOAD`. All must be read.

The algorithm is a few hundred lines on Java's own HMAC-SHA256; the work is in getting every detail
exactly right, which is why the tests use AWS's own SDK as the client (9.10.10), never one written
here.

#### 9.10.3 Where it is served, and what a bucket is

* **A host name of its own** - `s3.files.example` - which the reverse proxy maps onto the
  application; S3 clients build every path from the root (`/{bucket}/{key}`), and the root here
  belongs to the pages. Path-style only, one region, `us-east-1`. The signature is verified against
  the path the client sent, whatever prefix the proxy adds (it is given in `X-Forwarded-Prefix`).
* **A bucket is a top-level folder with a bucket name**: a column `folder.bucket_name`, set by an
  administrator on a top-level folder, checked against S3's rules (lower case, digits and `-`, 3 to
  63 characters) and unique. Only a folder with one is a bucket - so a Persian or `IMS_Document_System`
  folder name is never a problem (9.7). The folder `ERP` might be the bucket `erp`.
* **A key is everything below the bucket, flattened with `/`**: the folders' names, then the file's
  name and extension - `P-1234/contracts/C-5678/A-99812-scan.pdf`. No version segment: versions are
  `versionId`s (9.10.5). Folder names are compared as the application compares them (without case,
  and folded: the half-space, Arabic `ي`/`ك`, Persian digits), so two keys that differ only so name
  one folder.

#### 9.10.4 The operations

| S3 request | What it does here |
|---|---|
| `PUT /{bucket}/{key}` (**PutObject**) | uploads a file - a new file, or **a new version of the file of that title** (9.10.5); creates the folders the key names if they are missing and the key may (9.10.6) |
| `PUT /{bucket}/{folder path}/` with an empty body | **creates a folder** - what an S3 client's "Create folder" sends; `x-amz-meta-display-name` (UTF-8, percent-encoded) sets its label |
| `GET /{bucket}/{key}` (**GetObject**) | the latest version, with `Range` (206), `If-None-Match`/`If-Modified-Since` (304); recorded as a download |
| `GET /{bucket}/{key}?versionId=…` | that version |
| `HEAD /{bucket}/{key}` (**HeadObject**) | the same headers, no body - "is it there, how large, which version" |
| `DELETE /{bucket}/{key}` (**DeleteObject**) | deletes the file (9.10.7) |
| `DELETE /{bucket}/{key}?versionId=…` | deletes that version; the last one takes the file with it |
| `DELETE /{bucket}/{folder path}/` | deletes the folder - an empty one; a full one only with `x-fm-recursive: true` (9.10.7) |
| `POST /{bucket}?delete` (**DeleteObjects**) | up to 1,000 of the above in one request, each answered |
| `GET /` (**ListBuckets**), `HEAD /{bucket}`, `GET /{bucket}?location`, `GET /{bucket}?versioning` | the buckets the key may read; versioning answers `Enabled` |
| `GET /{bucket}?list-type=2` (**ListObjectsV2**) | `prefix`, `delimiter=/` with `CommonPrefixes`, `max-keys` (1,000), `continuation-token`, `start-after` - **served by an index**, never by gathering a subtree in memory (issue 109). An empty folder is listed as its marker `{path}/`, as S3 shows one |
| multipart: `POST ?uploads`, `PUT ?partNumber&uploadId`, `POST ?uploadId`, `DELETE ?uploadId`, `GET ?uploadId` | a large upload in parts - `aws` switches to it by itself above 8 MB; the parts wait in the upload temporary directory, an abandoned upload is cleared after a day, and the completed file goes through the same path as any upload |

Answers and errors are S3's XML with S3's status codes: `NoSuchBucket`, `NoSuchKey` (404),
`AccessDenied` (403), `SignatureDoesNotMatch`, `RequestTimeTooSkewed` (403), `InvalidArgument` (400 -
a name, a type or bytes the application refuses, the detail saying which), `EntityTooLarge` (400),
`PreconditionFailed` (412). An `ETag` is the MD5 of the file (some clients compare it with what they
sent; a multipart one is the MD5 of the parts' MD5s and `-N`) - which needs an `md5` column, written
on upload and backfilled like the checksum was.

#### 9.10.5 A file whose title is already there: a new version

**Decided: a `PUT` of a file whose title the folder already holds stores a new version of that
file** - never an overwrite, never an error. It is S3's behaviour on a bucket with versioning on,
and the application's own: versions here are immutable.

* **The title** is the file name without its extension - `A-99812-scan` - compared within the folder
  exactly as the application compares names (`uq_file_info_name_per_folder` on `upper(file_name)`,
  and the folding of 1.8.0: `گزارش‌ها` and `گزارشها` are one title). The lookup must use that same
  comparison: a lookup that missed a folded match would try to create a second file and be refused
  as a duplicate.
* **The extension does not make another file**: `report.docx` after `report.pdf` is version 2 of
  `report`, in docx. A `GET report.pdf` then answers the newest version that has a pdf, a
  `GET report.docx` the newest with a docx; a key whose extension no version has is `404 NoSuchKey`.
  (Adding a second *format* to an existing version - the file page's "new format" - is not an S3
  operation; it stays on the pages and v1.)
* **The answer** says which version was made: `x-amz-version-id` - the revision's external id, which
  `?versionId=` takes back - and `x-fm-version: 3`, the number people see.
* **The same bytes again is still a new version**, as in S3; nothing compares contents. A client
  that must not add one sends a condition:

| Header on the `PUT` | Meaning | When the title exists |
|---|---|---|
| none | store it | **a new version** |
| `If-None-Match: *` | "only if nothing is there" - an HTTP condition, `*` meaning any version at all | **`412 PreconditionFailed`**, nothing stored |
| `If-Match: "<etag>"` | "only if the latest is still the one I saw" | the new version if the ETag is the latest's; `412` otherwise |

`If-None-Match: *` is what makes an integration's retry safe: the ERP workflow sends it with every
attachment, so an attachment it has already filed answers 412 instead of becoming version 2.

#### 9.10.6 Creating folders: a capability of the key

A key may be allowed to create folders, or not - **a capability set on the key** ("may create
folders", 9.11), beside its folder grants. For

```
PUT /erp/P-1234/contracts/C-5678/A-99812-scan.pdf
```

the server, **before writing anything**:

1. walks the key from the bucket down and finds the deepest folder that exists - say the bucket's
   own, `ERP`; `P-1234/contracts/C-5678` is missing;
2. requires a `WRITE` grant of the key on that deepest existing folder (or above it - grants are
   inherited);
3. if any folder is missing, requires the capability "may create folders";
4. checks every missing folder's name (directory-safe, at most 100 characters) and the depth limit
   (`filemanagement.folders.max-depth`);

and only then creates the missing folders and stores the file.

| The key's folders | "May create folders" | `WRITE` on the deepest existing | Answer |
|---|---|---|---|
| all exist | either | yes | the file stored (a new file, or a new version) |
| all exist | either | no | `403 AccessDenied` |
| some missing | **yes** | yes | the folders created, then the file stored |
| some missing | **no** | yes | **`403 AccessDenied`** - *the key may not create folders: P-1234/contracts/C-5678 does not exist* - nothing created |
| some missing | yes | no | `403 AccessDenied` |
| a name or the depth not allowed | either | either | `400 InvalidArgument`, nothing created |

* **All or nothing**: the folders and the file are one transaction. A file refused after the
  folders were made - its bytes not what its extension says, too large, a kind the policy forbids -
  takes the new folders back with it; no empty folder is left behind.
* **Two uploads at once to the same new path** create it once: the second meets the unique index on
  the siblings' names, reads the folder the first made, and carries on.
* **Creating a folder explicitly** (`PUT …/P-1234/` with an empty body) asks the same: `WRITE` on its
  parent and the capability.
* Each folder created is recorded in `action_history` with the key, as one made on the explorer page
  is; the label is the name unless `x-amz-meta-display-name` gives one.

`FolderService.ensurePath(parent, names, principal)` is the one place this is written - the
"mkdir -p" the S3 surface needs, which a v1 endpoint could offer too.

#### 9.10.7 Deleting, and who may

The rule the application already follows: **what is in a folder is changed by whoever may write to
that folder; the folder itself, by whoever may write to its parent** (`FolderService.delete`,
`move` and `FolderTreeDeleteService` check the parent). A key granted `WRITE` on `ERP/P-1234` can
add and remove anything below `P-1234`, but not delete `P-1234` itself. (Renaming does not follow
this rule today - issue 111.)

* **A file**: `DELETE /{bucket}/{key}` deletes **the whole file**, every version, through
  `FileService` - recorded in the file history as every deletion is. It needs `WRITE` on the file's
  folder and the key's capability **"may delete files"**. S3 on a versioned bucket would leave a
  delete marker instead and keep the versions; there are no delete markers here, and that difference
  is written in the documentation of v2. `?versionId=` deletes one version.
* **A folder**: `DELETE /{bucket}/{path}/` needs `WRITE` on the folder's **parent** and the capability
  **"may delete folders"**. An empty folder is deleted. A folder with anything in it is `409` with
  S3's `BucketNotEmpty`-style error - unless the request says `x-fm-recursive: true` (not an S3
  header: a deliberate act), which deletes the tree as the explorer's recursive delete does, bounded
  by `filemanagement.folders.max-delete-files`.
* `aws s3 rm --recursive` therefore deletes a tree's files and leaves its folders, which an empty-
  folder delete then removes - folders here outlive their last file, where S3's prefixes vanish
  with it.
* **A bucket** is never deleted through the S3 surface.

#### 9.10.8 What a key holds, in one table

| | Grants a key's folder access (9.1) | Capabilities on an S3 key (9.11) |
|---|---|---|
| list, download, head | `READ` on the folder | - |
| upload into existing folders (a new file or a new version) | `WRITE` on the folder | - |
| upload creating folders, create a folder | `WRITE` on the deepest existing folder | **may create folders** |
| delete a file or a version | `WRITE` on its folder | **may delete files** |
| delete a folder | `WRITE` on its parent | **may delete folders** |

A key runs as its creator for the audit trail, and is recorded beside them (2.3.0) - an S3 key no
differently.

#### 9.10.9 Where it differs from S3, written in its documentation

* folders are real: they outlive their last file, are created and deleted on purpose, and have a
  depth limit and name rules a key may not break;
* a `PUT` of an existing title adds a version and never replaces bytes - the bucket answers as
  versioned;
* `DELETE` of a file removes it and its versions; there are no delete markers;
* a title is one per folder whatever its extension; extensions select a version's format;
* names are compared without case and folded, where S3 keys are byte-exact;
* the bytes are checked against their extension and the upload policy - a store would take
  anything.

#### 9.10.10 Foundations - built first, changing no API

1. **A folder found by its name through the index**, not by loading every sibling - the v2 of today
   reads all of a folder's children at each level of a key (`ObjectStoreService.requireFolder`), which
   under a folder of thousands of people is thousands of rows per upload. `uq_folder_sibling_name`
   (`parent_id`, `upper(name)`) already serves the lookup.
2. **`FolderService.ensurePath`** (9.10.6).
3. **`folder.key_path`** - the names from the bucket down (`P-1234/contracts/C-5678`), indexed for
   prefix search, rewritten for the subtree on a rename or a move as `folder.path` is: what lets
   `ListObjectsV2` page in key order from an index. A migration.
4. **`file_details.md5`**, written on upload and backfilled - for the `ETag`. A migration.

#### 9.10.11 Tests

* **A real client in the integration tests**: the AWS SDK for Java v2 pointed at the application -
  every operation of 9.10.4, signed headers and pre-signed URLs, the three streamed body forms,
  multipart, `Range`, listing across pages, Persian keys, a title uploaded twice (version 2),
  `If-None-Match: *` (412), a missing path with and without the capability (created / 403, nothing
  left), a refused file after the folders were made (no folder left), two uploads creating one path
  at once, the delete rules of 9.10.7.
* **Security**: a wrong signature, a stale `x-amz-date`, an expired pre-signed URL, a key revoked or
  expired, a key without a grant or a capability, a key of the other kind, keys with `..`, `//` or a
  forbidden character.
* **By hand before each release of it**: `aws`, `rclone`, `boto3` and the S3 node of n8n.
* **v1 untouched**: its tests, unchanged, green at every step.

#### 9.10.12 The steps

| # | Step | What then works | Migration |
|---|---|---|---|
| 0 | Does anything use v2 today - `file_download.channel = 'API_V2'`, the audit trail, the logs | the decision of 9.10.1 | - |
| 1 | The foundations of 9.10.10 | nothing visible; v2 and v1 as before | `key_path`, `md5` |
| 2 | 9.11 - the kind of key, renewal, the replacement key | keys managed as below; S3 not yet selectable | 9.11's |
| 3 | S3 keys (encrypted secret), Signature V4, the host name; `ListBuckets`, `HeadBucket`, `ListObjectsV2`, `GetObject`, `HeadObject`, XML errors | `aws s3 ls`, downloads with any S3 tool | the S3 key's secret, `bucket_name` |
| 4 | `PutObject` with folder creation and versions, folder create and delete, `DeleteObject(s)`, `versionId`, the capabilities on the key page | **uploads from any S3 tool - the ERP workflow** | - |
| 5 | Multipart upload - **done (2.14.0)** | large files from any tool | `V3.11` |
| 6 | The old v2 retired - only when every condition of 9.10.1 holds (the S3 surface complete, proven in production a month, no `API_V2` download that month); the S3 surface's manual is `docs/api-s3.md` (2.9.0) | - | - |

About four to six weeks in all; Signature V4 and the streamed bodies are most of it.

#### 9.10.13 The ERP workflow on it

An n8n schedule, every 30 minutes: the attachments the ERP has that are not yet in its sync table;
for each, the S3 node, with a key that has `WRITE` on the folder `ERP` (the bucket `erp`) and may
create folders:

```http
PUT /erp/P-1234/contracts/C-5678/A-99812-scan.pdf
If-None-Match: *
x-amz-meta-erp-attachment-id: 99812
```

* `P-1234` (the person's or company's code), `contracts`, `C-5678` (the document's) are created the
  first time; the folders are named by **code**, which is unique, stable and directory-safe - the
  people's names, which repeat and change, are labels (`x-amz-meta-display-name` on the folder's own
  `PUT`);
* the file's name carries the attachment's id, so two attachments called `scan.pdf` are two files;
* `200` - filed, the version id written to the ERP's sync table; `412` - filed before, marked so;
  `400 InvalidArgument` - refused (no extension, bytes that are not the type, a kind not allowed),
  logged for a person to look at; `503` - tried again on the next run.

Under a folder of thousands of people the explorer lists every subfolder at once (it pages files, not
folders); grouping by a code range, or paging subfolders, is a decision to take before the first
thousand.

### 9.11 API key lifecycle: renewal, a replacement key, and the kind of key — **done (2.11.0)**, rotation left optional

> **2.9.0 built item 3**: `api_key.kind` (`V1` for every existing row, never changed after), the
> encrypted secret of an `S3` key, and its three capabilities, edited on the key form like its
> folders.
>
> **2.11.0 built items 1 and 2** (2026-10-06), as written below:
>
> * **Renew** (`POST /api-keys/{id}/renew`, `RENEW_API_KEY`): a new last day - or none - for a key
>   that is not revoked; the same secret, so its client works again unchanged; whether it is
>   switched on is left as it was. The list says **expired** (a status of its own) and offers the
>   date beside it. `RENEW API_KEY` in the history, with the date before and after.
> * **Replace** (`POST /api-keys/{id}/reissue`, `REISSUE_API_KEY`): only for a revoked key, and
>   once - a new key id and secret, shown on that render only, carrying the title, description,
>   folder grants, kind and capabilities, and the date if it is still ahead. `api_key.replaced_by_id`
>   (`V3.8`, a check that only a revoked key has one) links the two; the list names each from the
>   other. `REISSUE API_KEY` in the revoked key's history, `CREATE API_KEY` in the new one's.
> * Tested (`ApiKeyLifecycleTest`, `ApiKeyPageTest`): renewal with the same secret, to no expiry,
>   refused for a revoked key and for a date not ahead; a replacement of a V1 and of an S3 key
>   (capabilities, encrypted secret, a passed date dropped), the revoked key never usable again, a
>   key not revoked and a second replacement refused, the schema's check, each endpoint's permission.
>
> Item 4 (rotation with an overlap) stays optional, as decided below.

**Where it stands (2.8.0).** A key stops working in three ways:

| State | How | Reversible today |
|---|---|---|
| disabled (`enabled = 0`) | the on/off button | yes |
| expired (`expires_at` passed) | its date | yes - the edit form changes the date, and `authenticate` reads only the date; nothing on the page says "expired" or offers to renew |
| revoked (`revoked_at`) | revoke | **no, on purpose**: a key that may have leaked must stop being valid, not be parked where it can be switched back on |

**What is added:**

1. **Renew an expired key.** A "renew" action with a new date, and an "expired" state on the keys
   page. The secret stays, so its client works again unchanged. Recorded (`RENEW API_KEY`). Safe:
   expiry means time ran out, not that the key leaked.
2. **A replacement for a revoked key - never the revoked key back.** A key is revoked because its
   secret may be known to someone else; bringing that secret back would bring them back. So
   "issue a replacement" makes **a new key with a new secret**, shown once, carrying over the
   title, the description, the folder grants, the kind and the capabilities. The revoked key stays
   revoked, for the history; `api_key.replaced_by_id` links the two, and the activity page of either
   shows both. The client is given the new secret. Recorded (`REISSUE API_KEY`).
3. **The kind of key, chosen when it is made and never changed**: `V1` - the `fmk_…` bearer of
   `/api/v1` (its secret hashed, unrecoverable) - or `S3` - an access key id and a secret for the S3
   surface (its secret encrypted, as Signature V4 needs). One cannot become the other: a v1 key's
   secret no longer exists to encrypt. **Every existing key becomes `V1`** and keeps working where
   it does today (v1, and the old v2 while it remains); from then on a `V1` key is accepted only on
   `/api/v1`, an `S3` key only on the S3 surface. The `S3` choice is shown but not selectable until
   9.10's step 3; its three capabilities - **may create folders**, **may delete files**, **may delete
   folders** - appear on the form for an `S3` key only.
4. **Optional, decided when it is built: rotation with an overlap.** A new secret for a key that has
   not leaked, the old one still accepted until a chosen date (a week, say), so a client can change
   it without a moment of failure - for keys changed on a schedule.

Each action a permission of its own in the API keys group (`RENEW_API_KEY`, `REISSUE_API_KEY`),
`@PreAuthorize`, recorded in `action_history`, logged by id. Migration: `api_key.kind` (`V1` for every
existing row), `api_key.replaced_by_id`, the capability columns, and for rotation the second secret
and its end. Tests: renewal brings an expired key back with its secret; a revoked key is never usable
again and its replacement carries everything but the secret; a `V1` key refused on the S3 surface and
the reverse; the kind unchangeable; existing keys unaffected. About two to three days.

---

## Phase 10 — After 1.4.0: five bounded additions — **done** (1.5.0)

Five things asked for once 1.4.0 was in use, none of them a redesign, each sized to ship on its
own. They were built in the order below: the first two small and independent, the third what the
fourth needed, the fifth on its own. Every one carried the usual four: a migration where the
schema changed, tests, `docs/arch.md` and `docs/deployment.md`.

**All five shipped in 1.5.0**, with two migrations (`V2.11`, `V2.12`) and six new permissions -
`REST_DELETE_FOLDER_TREE`, `CREATE_USER_HOME`, `SET_FOLDER_QUOTA`, `CREATE_SHARE_LINK`,
`SHARE_LINKS_PAGE`, `REVOKE_SHARE_LINK` - none of them held by anyone until an administrator
grants it. The upgrade is one section of [deployment.md](deployment.md#upgrading-from-140-to-150--sharded-storage-explorer-downloads-and-deletes-personal-folders-share-links).

| Step | What | Schema | Size |
|---|---|---|---|
| 10.1 | Shard the id-based storage layout | none | **done** (1.5.0) |
| 10.2 | Download the latest version from the explorer | none | **done** (1.5.0) |
| 10.3 | Delete a folder with everything in it | none | **done** (1.5.0) |
| 10.4 | `Profiles`: a home folder per user, with a quota | `V2.11` | **done** (1.5.0) |
| 10.5 | Temporary share links | `V2.12` | **done** (1.5.0) |

### 10.1 Shard the id-based storage layout — **done** (1.5.0)

> Shipped as `StorageLayout`: `files/{shard}/{file id}`, the shard `s` and three digits at
> least - the letter so that no shard is ever spelled like a 1.4.0 flat id directory. The
> whole-file delete also learned to remove the id directory itself under either id-based layout,
> so a deleted file leaves no empty directory behind. No migration; the older layouts stay.

**Why.** Since `V2.9` every new file is stored under `files/{file id}/…`
([arch.md](arch.md#5-physical-storage-layout)). The application never lists `files/` — every read and write
goes straight to a key — and NTFS finds one entry among a million without trouble. Everything
around the application does not: Explorer, `dir`, backups, virus scanners and `robocopy` all crawl
or stall on a directory with a million children. This is the standard operational problem with
flat id layouts and has the standard answer.

**What.** One level of thousands between `files/` and the file:

```
files/s000/123/report/v1/report.pdf        id 123      -> 123 / 1000 = 0
files/s001/1234/report/v1/report.pdf       id 1234     -> 1
files/s999/999999/...                      id 999999   -> 999
files/s1000/1000000/...                    id 1000000  -> 1000 (the width grows; nothing pads it away)
```

A million files become a thousand directories of at most a thousand each. The shard is
`id / 1000`, zero-padded to three digits so a listing sorts numerically, behind an `s` so that
it can never be spelled like a flat 1.4.0 id directory (`files/123/` is file 123's, and goes
with it).

**Where.** `FileService.directoryFor(FileInfo)` is the only place that writes the layout; it
becomes `files/{id/1000 padded}/{id}`. Nothing else changes, because nothing else assumes the
shape:

* a revision's place is read back from `file_details.storage_key`, never rebuilt
  (`directoryOf` climbs three segments from the key, which holds for any prefix depth);
* `files` stays the one reserved top-level folder name — the shard sits under it;
* files already stored as `files/{id}` (any installation that ran 1.4.0 before this) keep their
  keys and keep working: three layouts coexist exactly as two do today. **No migration** moves
  them; the key is the record.

**Tests.** A unit test pinning the mapping for ids 1, 999, 1000, 999999 and 1000000; the fixtures
in `TestData.fileDetails` and the storage-layout assertions in `FileServiceTest` follow the new
shape; `StorageKeyTest` gains the three-layout case.

**Docs.** The layout section and the "What each operation touches" table in `arch.md`; a line in
`deployment.md` saying which release began sharding, so an operator reading a disk knows what
they are looking at.

### 10.2 Download the latest version from the explorer — **done** (1.5.0)

> Shipped as planned: `latestFileDetailsId` / `latestFormat` on the content read, chosen by
> creation time then id; a download action on every file row and search hit, and the primary
> button of the details pane; the file page's own link, `DOWNLOAD_FILE`, nothing new on the server.

**Why.** Today a download from the explorer means opening the file page first. The details pane
already knows the file's last version and its formats; it lacks only the id to link to.

**What.** `FolderContentDTO.FileEntry` gains `latestFileDetailsId`: the format of the last
version that was **uploaded last** — ordered by `file_details.created_at`, then id — so a version
with several formats resolves to the one added most recently. The pane gets a "download latest
version" button beside "open the file page", and each row a download action; both point at the
existing `GET /files/file-info/{fileInfoId}/file-details/{fileDetailsId}/download`
(`DOWNLOAD_FILE`, READ on the folder). No new endpoint, no new permission: the file page's link
and this one are the same link.

**How.** One extra query per page of files — the latest revision id for a set of file ids — not
one per row. The button is hidden when the caller lacks `DOWNLOAD_FILE`, as the page's other
controls are.

**Tests.** `FolderContentServiceTest`: two versions, the second with two formats uploaded in a
known order, resolves to the last one; the page test checks the control renders.

### 10.3 Delete a folder with everything in it — **done** (1.5.0)

> Shipped as `FolderTreeDeleteService` behind `REST_DELETE_FOLDER_TREE`, as planned, with one
> refinement: the bytes go *last*, after every row of every file and folder, so that a database
> failure rolls back with the disk untouched (`FileService.deleteFileRows` returns a file's
> address without removing it). The details read gained `totalFolders` for the confirmation.

**Why today refuses.** `FolderService.delete` deletes an *empty* folder only, and the explorer
shows the button only on one: a deliberate first step, because a recursive delete removes bytes
that nothing brings back, and the folder tree shipped without a way to say how much would go.
The folder details pane now shows the direct and total counts, which is that way.

**What.** `DELETE /resource/folders/{id}?recursive=true` under a permission of its own,
`REST_DELETE_FOLDER_TREE`, kept separate so that the right to prune empty folders does not imply
the right to erase a subtree. The explorer's delete button appears on a non-empty folder for a
holder of it, and its confirmation names the totals from the details pane ("this deletes 12
folders and 340 files").

**Rules.** In one transaction:

1. the folder must not be `ROOT` or `USER_HOME` (a home goes only with its user — 10.4);
2. WRITE on the folder; grants are path prefixes, so WRITE on it covers everything below;
3. the subtree is loaded by path prefix (`findSubtree`), its files counted by
   `countBySubtree` — and refused above `filemanagement.folders.max-delete-files` (default
   `1000`) with a 409 that names the count, so one request cannot hold a transaction over a
   million rows; larger trees are deleted in parts;
4. every file goes through the existing whole-file delete (rows, then its directory on disk),
   which already writes an `ActionHistory` row per file;
5. folders are deleted bottom-up (deepest first; grants cascade in the schema), one
   `ActionHistory` row for the tree with its totals.

Old-layout files leave their `{category}/{subCategory}` parent directories behind on disk when
the last file under them goes, as a single delete does today; empty directories are harmless and
a later sweep can remove them.

**Tests.** `FolderServiceTest`: a three-level tree with files at each level is gone, bytes
included, tags and grants with it; the cap refuses; `USER_HOME` refuses; a holder of
`REST_DELETE_FOLDER` alone gets 403 on `recursive=true`.

### 10.4 `Profiles`: a home folder per user, with a quota — **done** (1.5.0)

> Shipped as planned, with two decisions taken: `Profiles` is a kind of its own (`PROFILES`)
> rather than a plain folder, so that the tree refuses to rename, move, delete or fill it by
> hand without special-casing a name; and there is no automatic creation on a sign-in — the
> box on the new-user form (ticked by default) and the button on the user's page are the two
> ways, both an administrator's decision - and a personal folder is a link in the navigation
> rather than a landing page, so signing in ends where it always did. `UserHomeService`,
> `FolderQuotaService`,
> `QuotaExceededException`; `arch.md`, "Personal folders and quotas".

The `USER_HOME` kind and `folder.owner_user_id` have waited for this since `V1.4`
([6.7](#67-home-per-user-folders-and-the-two-system-roles)); this is that step, with a quota.

**Schema (`V2.11`).**

* A top-level folder `Profiles` (kind `FOLDER`, its own tag group), created by the migration if
  no folder of that name exists at depth 1.
* `folder.quota_bytes BIGINT NULL`: a cap on the total size of every revision of every file in
  the subtree; `NULL` means none. On any folder, not only a home — the check is general and
  costs nothing when no ancestor carries one.
* Permissions `CREATE_USER_HOME`, `SET_FOLDER_QUOTA`.
* No `used_bytes` column: usage is `SUM(file_details.file_size)` over the subtree, summed as a
  `long` (the column is a 32-bit `int`, issue 6), computed when needed. A maintained counter would
  have to follow every upload, delete, move and format change, and a drifted counter is worse
  than a slower query.

**`UserHomeService.ensureHome(userId, principalId)`**, idempotent: returns the home if it
exists; otherwise creates `Profiles/{username}` (kind `USER_HOME`, `owner_user_id`, display
name = the user's full name), grants that user WRITE on it directly (so it works with
folder-access on and no role grant), applies `filemanagement.profiles.default-quota-mb`
(`0` = none), and writes an `ActionHistory` row.

**Entry points.**

* The new-user form: a checkbox "create a personal folder" (default ticked), acted on in the
  same transaction as the user, so a half-provisioned user cannot exist.
* The user page: if the user has no home, a "create personal folder" button for the holder of
  `CREATE_USER_HOME`; the home's path, its usage and its quota otherwise, and a field to set or
  change the quota (`SET_FOLDER_QUOTA`) — up or down; lowering it below current usage is allowed
  and simply blocks further uploads until something is removed.
* After login, `/` sends a user who has a home to `/files/explorer?folder={home id}`; a user
  without one lands where they land today. *(Shipped differently, on the user's word: the
  landing page is unchanged for everybody, and the home is an entry in the navigation instead.)*
* Optional, off by default: `filemanagement.profiles.auto-create-on-login=false` — for AD users
  who are never created through the form.

**Quota enforcement.** In `FileService`, before any insert, for a new file, a new version and a
new format: the nearest ancestor of the target folder with a quota — `Profiles/{user}` in the
common case — must have `usage + incoming size <= quota`, else 409 with both numbers. A move of
a file or a folder into a quota-bearing subtree checks the same, with the subtree's size as the
incoming size; a move out never checks. The explorer's folder details show `used / quota` for a
folder that has one.

**Rules for a home.** Name = username, never renamed by hand (display name may be); moved by no
one; deleted only with its user. User deletion (which does not exist today — users are disabled)
stays out of scope; a disabled user's home stays, and an administrator may empty it with 10.3.
Nobody but the migration creates folders directly under `Profiles`: give no one WRITE on it.

**Tests.** `ensureHome` twice is one folder; the grant works with folder-access on; the quota
refuses the byte that crosses it for each of the three upload paths and for a move in; lowering
below usage; the login redirect with and without a home; a home refuses rename, move and delete.

### 10.5 Temporary share links — **done** (1.5.0)

> Shipped as planned, plus the optional download cap (`maxDownloads`) that was left for later,
> and one refinement: the visitor's `GET` is a landing page and the `POST` is the download, so
> that a link previewer or a prefetch never spends a capped link's download.
> `ShareLinkService`, `ShareLinkController`, `ShareLinkResource`; `arch.md`, "Temporary share
> links".

A link to one **version** of a file, valid for a number of minutes, optionally behind a password,
downloadable **without signing in** and outside folder access: the link is the access. Chosen
over a link to the logical file so that a link hands out what its maker saw, not a version
uploaded later. Independent of the `public-files.anonymous` switch, which closes the public
library; this is not the library.

**Schema (`V2.12`).** `file_share_link`: `token` (32 random bytes, base64url, unique — the
whole address; no file id in the URL), `file_details_id` (cascade delete), `expires_at`,
`password_hash` (BCrypt via the application's encoder, or `NULL`), `revoked_at`,
`failed_attempts`, `locked_until`, `created_by`, `created_at`. Permissions `CREATE_SHARE_LINK`,
`SHARE_LINKS_PAGE`, `REVOKE_SHARE_LINK`.

**Properties.** `filemanagement.share-links.max-minutes=1440`, `default-minutes=60`,
`password=OPTIONAL|REQUIRED`. A request above the cap is **silently clamped** to it and the
response returns the real `expires_at`.

**Endpoints.**

* `POST /resource/files/file-details/{id}/share-links` — `CREATE_SHARE_LINK` and READ on the
  file's folder; body `{minutes, password?}`; returns the full URL once (the password is never
  shown again).
* `DELETE /resource/share-links/{id}` — the maker, or `REVOKE_SHARE_LINK` for anyone's.
* `GET /share/{token}` — anonymous, on the public chain. Unknown, expired and revoked are one
  identical 404 page, so a token cannot be probed. With a password: a POST form (CSRF), five
  failures lock the link for fifteen minutes. The download uses the public download's headers
  (`nosniff`, CSP, `inline` only for safe kinds).
* `/files/share-links` — the caller's links (all of them for `REVOKE_SHARE_LINK`), state,
  revoke.

**Audit.** Creation, revocation and every successful download in `action_history`, the download
attributed to the maker with the token's id, since the downloader has no principal.

**UI.** A "temporary link" button in the explorer's file pane and on the file page: version,
minutes (the cap shown), password per the property, then the URL with a copy button.

**Tests.** Expiry with an injected `Clock`; clamping; right, wrong and locked password; revoke;
the version's deletion takes the link; anonymous download; an unknown token is the same 404 as
an expired one.

**Left for later, if asked:** a maximum number of downloads per link; links from the v1 API.

**Done when:** each step's tests are green, the four docs are true, and — for 10.1 — the release
that began sharding is named in `deployment.md`.

## Phase 11 — Searching the contents of files — **11.1, 11.2 and 11.3 done (2.15.0)**

> **Delivered in 2.15.0** (2026-10-08), as the sections below decide, with what building it measured:
>
> * **The corpus** (`src/test/resources/content`, made, never real): a text PDF, one stored
>   reversed, a scanner's garbage layer over a scan, a JPEG 2000 scan, a PDF of a text page and a
>   scanned one, slides, sheets, a letter, a photo - all read through the real Tika image by
>   `TikaEndToEndTest`, each with the units and sources it must give and found on its page.
> * **Search over 100,000 pages** (`ContentSearchScaleTest`): a rare word 30 ms, a word on 1% of the
>   pages 51 ms, a reader of half the folders 43 ms. **A word on every page took 1.2 s with every page
>   ranked, and grew with the archive** - so a query on more than 20,000 pages (`MOST_PAGES_RANKED`,
>   found by a probe stopped at the bound) is answered from the newest 20,000 and the page says so
>   (`limited`, "add a word"): 335 ms, whatever the archive's size; a phrase on every page 405 ms.
>   The reader's scope and the version are applied before the bound, so a reader of a few folders is
>   never answered with nothing. A selective query goes through the GIN index behind a planning
>   fence: without it, the planner started from the reader's folders and tested every page of their
>   files (330 ms for a rare word).
> * **Folding is SearchKey's to the letter** (`ContentFoldingTest`), reduced to letters and digits;
>   building it found that a line break, a control character, was dropped and joined two lines'
>   words - whitespace is asked first, as SearchKey asks it.
> * **The quality rule counts words with a letter**, as the measure of 2026-10-08 did: a page of
>   numbers was otherwise taken for garbage. Run on the fifteen real files it gives the measured
>   verdicts - the Canon PDF's five pages garbage, the automation letter's seven reversed, the rest
>   sound.
> * **The review before production** (2026-10-08) added what the first tests had not asked, and
>   found one bug: **an API key could not search** - a key holds a fixed set of v1 permissions, not
>   its creator's, and `API_SEARCH_FILE_CONTENTS` was not among them (`ContentSecurityTest`, with a
>   real Bearer key kept to its own folder). Also held now: the status page and its retry kept to the
>   reader's folders, every name and text escaped, no form without its token, anything typed into
>   `q`, `page` or `size` answered (`ContentSecurityTest`); the queue statement by statement
>   (`FileContentRepositoryTest`); two workers never reading one revision twice, a reading stopped
>   mid-way put back (`ContentWorkerLifecycleTest`); and under load, 100,000 committed pages and
>   eight people searching at once - median 162 ms, p95 724 ms - the worker's and the status page's
>   queries 2-15 ms (`ContentLoadTest`). A database outage is logged once, not every ten seconds.
> * **Still to come**: the lexicon gate (11.4), drawings (11.5), OpenSearch only if needed (11.6),
>   `ocr.max-pages` (a scan past Tika's 30 minutes is `FAILED`, said so), `tessdata_best` baked into
>   the image (the host mounts it), `tika-core` 4.x in the application (detection only, not needed by
>   this release).

Today a search matches names and descriptions (trigram indexes on folded keys, 2.2.0). This phase
lets it match **what is inside the files**: the text of a PDF or a Word document, the cells of a
spreadsheet, the words on a scanned page or a photographed form, the labels of a Visio diagram, the
title block of a drawing. The design is in
[target-architecture.md](target-architecture.md#searching-the-contents-of-files); the hosts and
their sizes in [deployment.md](deployment.md#the-hosts-and-what-each-needs). What follows is the
order, the decisions behind it, and what is still to be measured.

Its steps are numbered 11.1 to 11.6 (the table below); the sections around them are not numbered,
so that a step and a section never share a number.

### The shape, in one paragraph

Searching and reading are two jobs, done at two times. **Reading** - getting the text out of a file
- happens **after** the upload, in the background, never in the request: a revision committed with
its bytes gets a row in `file_content` saying *pending*, in the same transaction, so a rolled-back
upload leaves none. Workers take pending rows (`FOR UPDATE SKIP LOCKED`), stream the bytes from the
`BlobStore` to **Apache Tika running as a service of its own** (`tika-server`, in Docker, on a host
of its own), and write back the text, or why there is none. **Which tool reads a file is decided
then, by the worker, from the file's detected kind - not at upload** - so switching OCR on later,
or adding a reader for a new kind, is a re-queue of the rows that were skipped, never a re-upload.
**Searching** reads only the database: a `tsvector` of the folded text with a GIN index, scoped by
folder access in the query itself, as every other search is.

### Decisions

* **Every file goes through the same pipeline; OCR is one of its routes, not the pipeline.** The
  worker detects the kind and routes it:

  | Kind | Read by | When OCR is off |
  |---|---|---|
  | PDF with a text layer, Word, PowerPoint, Excel, OpenDocument, RTF, text, HTML | Tika, no OCR | the same |
  | Image (`jpg`, `png`, `tiff`), a PDF page with no text layer | Tika with Tesseract (`fas+eng`) | `SKIPPED` (a PDF: its text pages only, marked partial) |
  | Visio (`vsdx`, `vsd`) | Tika (the shapes' text) | the same |
  | DXF | read in the application, no Tika | the same |
  | DWG | the converter to DXF, then as DXF | the same |
  | Video, archives, anything else | nothing: the name and the metadata only | `SKIPPED` |

* **Two lanes of workers.** A text lane - fast, a few workers - and an OCR lane - slow, as many
  workers as the OCR service has cores. Each worker reads one file at a time; the lanes exist so a
  300-page scan never holds up a hundred Word documents behind it.
* **Tika out of the process.** Its parsers meet whatever people upload; a malformed or hostile file
  (a zip bomb, a PDF that loops) can take all the memory or never return. `tika-server` in forked
  mode restarts its own child, and the application only waits on an HTTP call with a timeout. The
  application keeps `tika-core` (detection) and gains no parser jar.
* **Tika 4.x for the server - decided 2026-10-04.** 4.0 (2026-08) is a rewrite: configuration in
  JSON (`tika-config.json`), Markdown the default output, the metadata keys renamed under `tk:`,
  parsing always in forked JVMs (Tika Pipes - the isolation above, built in), OCR engines named in
  `text-recognizers` (4.1), the 3.x per-request headers removed in favour of presets. 3.x is near
  the end of its support; building 11 on it would mean migrating it soon after. The OCR itself is
  Tesseract's either way. The application's `tika-core` (detection, `ContentTypes`) stays 3.x until
  11.1 - the server is reached over HTTP, so the versions are independent - and moving it to 4.x
  (its `Detector.detect` and `TikaInputStream` changed) is part of 11.1, with the detection tests.
* **Tesseract lives inside the Tika image**, not on the application's host and not as a service:
  Tika runs the `tesseract` binary as a local process. The official `apache/tika:4.1.0-1-full`
  image has it (Tesseract 5.5, Ubuntu 26.04), with a few European languages; Persian is added by a
  small image built on it (`tesseract-ocr-fas`, or `fas.traineddata` from `tessdata_best` - more
  accurate, slower). `tesseract --list-langs` inside it must name `fas` and `eng`. Built and checked
  in `deploy/tika` (2026-10-04).
* **The OCR settings are the server's, chosen by the request's path.** Tika 4 removed 3.x's
  per-request headers (`X-Tika-OCRLanguage`, `X-Tika-PDFOcrStrategy`); each lane's container has its
  own `tika-config.json` (the text lane `text-recognizers: []` and `pages.text: EXTRACT`, the OCR lane
  Tesseract `fas+eng` and `AUTO`), and the variants a worker may ask for are **presets** named in it
  (`/tika/preset/every-page/text`) - vetted once, never configured by a request
  (`allowPerRequestConfig` off). A change of language or strategy is a change of that file and a
  restart of the container, not a rebuilt image.
* **Two Tika containers on the Tika host**: `tika-text` (the plain image, no Tesseract, two cores,
  a few GB) and `tika-ocr` (the image with Tesseract and Persian, the rest of the cores). A flood of
  OCR - the backfill - then never slows the reading of new documents, and an enormous spreadsheet
  that exhausts `tika-text`'s memory does not kill the OCR in progress. Each lane has its own URL.
* **PostgreSQL first, not OpenSearch.** No new store to run, back up and keep in step; the folder
  scoping is SQL the application already writes; a revision's text commits with its status. The
  price is relevance: PostgreSQL has no Persian stemmer, so the `simple` configuration over text
  folded as `SearchKey` folds names (ي/ك, the half-space, digits, case) - whole words and phrases
  match, `کتاب‌ها` does not find `کتاب`. Search goes behind a `ContentSearch` port, so OpenSearch
  with its Persian analyzer can replace it later without touching the callers (step 11.6).
* **Every revision is read; a search finds files.** Results are grouped by file, the latest
  revision first, with a filter for older ones.
* **Pages are kept.** The text of a paged document is stored with where each page starts, so a
  result can say *page 37* and open the preview there (`#page=37`).
* **Bounded everywhere**: the bytes a file may have to be read (a setting), the text kept per
  revision (a few MB), the text indexed (a `tsvector` is at most 1 MB - the first few hundred
  thousand characters), the pages OCR reads, the time one file may take - and what was cut off is
  recorded, never silently dropped.

### The first release as its owner set it - decided 2026-10-08

What the first release must be, as the owner asked it, and how each is met - these win over anything
below that says otherwise:

| Asked | How |
|---|---|
| **A setting that stops the reading** - and the application starting even with Tika unreachable | `extraction.enabled=false`: no worker is started, and nothing calls Tika - not at the start, not later. On, Tika is called by the worker alone, **never at the start**: the application starts whether Tika is up, down or misconfigured |
| **A setting that turns the search page and its API on** | `content-search.enabled`; off, the page and the API answer `404` and no menu shows them. The two are independent (the table below) |
| **Access exact** | the endpoint's permission and the reader's folder access, in the query - "Who sees what" |
| **The page a match is on** | a row per page, slide or sheet - "Where in the file" |
| **In the background, never in the way of the rest** | "The worker" below |
| **One file at a time to Tika**, the next only once the last one's result is known | `extraction.concurrency=1`: one worker thread, one request at a time to either container |
| **Nothing heavy** | one thread; no database connection held while Tika works; bytes streamed, the answer bounded |
| **A worker in trouble never takes the application down; Tika unreachable never crashes it** | "The worker" below |
| **A PDF of text pages and scanned pages read as one file** | one request to `tika-ocr`, page by page - "A PDF with both text and scanned pages" |

**The worker, and why it cannot hurt the rest:**

* **A thread of its own** - a single-thread executor, not the scheduler's shared pool and never a
  request's thread - so `StorageSweeper`, the multipart sweep and the download recorder never wait
  for it, and no page or API call does.
* **Nothing escapes its loop.** An exception reading one file ends that file (`FAILED` after its
  attempts, the reason kept), never the loop; if the loop itself ends, it is started again and says
  so in the log. No error of the worker reaches a request or the application's start.
* **A database connection only for moments**: the claim (`FOR UPDATE SKIP LOCKED`, a lease) and the
  write of the result, each its own short transaction - none while Tika works, so a ten-minute OCR
  holds no connection from the pool.
* **Streamed and bounded**: the bytes go from `BlobStore` to Tika as they are read; the answer is
  read up to `max-text-mb` and the row marked *partial* beyond it. Nothing is held whole in memory.
* **Tika unreachable is not the file's fault**: refused, timed out, `429` or `503` - the file goes
  back to *pending* without spending an attempt, and the worker waits, from 30 seconds doubling to
  10 minutes, then tries again. One warning when Tika is lost and one when it is back - not one per
  file. Readiness shows it as a warning, never `DOWN`.
* **Last in line**: a new upload is read before the backfill; an upload's transaction holds nothing
  of it but the *pending* row.
* **Stopped by the setting** (`extraction.enabled=false` and a restart): the worker never starts; a
  file it was reading when the application stopped is *pending* again when its lease runs out.

### Settings - decided 2026-10-08

Three switches, one under the other, so an installation turns on what it is ready for and nothing
more - and every combination is a state the application runs in, never a half-working one:

```properties
# 1. The search itself: the "search in contents" box, its page and its API. Off: nothing shows it.
filemanagement.content-search.enabled=false
# 2. Reading contents: the workers that give files to Tika. Off: nothing is read; what was read stays searchable.
filemanagement.content-search.extraction.enabled=false
#    and the files stored before 11.1 too, not only those uploaded since (11.3)
filemanagement.content-search.extraction.backfill=false
# 3. Where Tika is, needed once 2 is on - each lane its own URL (deploy/tika)
filemanagement.content-search.tika.text-url=http://tika-host:9998
filemanagement.content-search.tika.ocr-url=http://tika-host:9999
filemanagement.content-search.tika.timeout-seconds=120
filemanagement.content-search.extraction.ocr-enabled=true      # from the first release (2026-10-08)
filemanagement.content-search.extraction.concurrency=1       # files at Tika at once - 1 asked by the owner, 2026-10-08
filemanagement.content-search.extraction.retry-max-wait-minutes=10   # Tika unreachable: from 30 s, doubling to this
filemanagement.content-search.extraction.max-file-mb=200      # larger: SKIPPED, said so
filemanagement.content-search.extraction.max-text-mb=10       # per revision kept; beyond: partial
filemanagement.content-search.engine=postgres                  # 11.6: opensearch
```

| 1 search | 2 reading | What runs |
|---|---|---|
| off | off | nothing - the application as before 11.1; a revision uploaded still gets its *pending* row, so turning reading on later reads it |
| off | on | the workers read; nobody can search yet - the way to fill the index before showing it |
| on | off | search over what has been read; nothing new is read (Tika being moved, say) |
| on | on | both |

**OCR is part of the first release - decided 2026-10-08**: scanned PDFs, photographed forms and
images are a large part of what is filed here, and a search that cannot find them would be taken for
a search that does not work. `ocr-enabled` is on by default and needs `tika.ocr-url` (the `tika-ocr`
container); it is off only for an installation that runs no OCR container, and then those files are
`SKIPPED` with the reason, to be read when it is switched on.

**Nothing here stops the application from starting** (the owner, 2026-10-08 - this replaces the
first plan, which refused to start on a missing URL). Reading on without `tika.text-url` or
`tika.ocr-url`, or with one that is not a URL: the application starts, the worker does not, an error
names the setting once in the log, the status page and readiness say reading is stopped and why.
Tika unreachable is a running state, as above. Only an engine that is not `postgres` is refused -
a typo there is not a state to run in.

### The tables - decided 2026-10-08

**`file_content`** - one row per revision: the queue and the outcome. Written as *pending* in the
transaction that commits the revision (an outbox: a rolled-back upload leaves none); taken by a
worker with `FOR UPDATE SKIP LOCKED` and a lease, so a killed worker's row is taken again when its
lease runs out; cascades with the revision.

| Column | |
|---|---|
| `file_details_id` | the revision - primary key, foreign key, `ON DELETE CASCADE` |
| `state` | `PENDING`, `READING`, `DONE`, `EMPTY`, `SKIPPED`, `FAILED` |
| `lane` | `TEXT`, `OCR` - which workers take it |
| `priority` | 0 a new upload, 1 the backfill - new files are read first |
| `reader` | what read it (`TIKA_TEXT`, `TIKA_OCR`, `DXF`, ...) and `detected_type`, the media type |
| `attempts`, `next_attempt_at`, `lease_until` | retries with a back-off; the lease of the worker holding it |
| `reason` | why `SKIPPED` or `FAILED`, or what made a `DONE` *partial* - never any of the text |
| `partial`, `pages`, `characters` | what was read, and whether a cap cut it short |
| `queued_at`, `read_at` | |

Indexes: `(state, lane, priority, next_attempt_at)` - the queue a worker takes from - and `(state)`
for the counts the status page shows.

**`file_content_page`** - the text, **a row per page** (one row, page 0, for what has no pages):
the unit a search matches and a result points at ("page 37").

| Column | |
|---|---|
| `file_details_id`, `page_number` | primary key; cascades with `file_content` |
| `source` | `TEXT`, `TEXT_REVERSED` (a reversed text layer put right) or `OCR` (from 11.2), `BOTH` - which reading it holds; a result marks an OCR'd page |
| `score` | the share of known words (11.4's quality gate); null before 11.4 |
| `text` | the text as read (NFKC-normalised), for the snippet - a page at most `max-text-mb` in all |
| `search_text` | the text folded as names are folded (`SearchKey`): ي/ك to ی/ک, the half-space removed, digits to ASCII, lower case - what is searched |
| `search_vector` | `tsvector` of `search_text` (`simple`), **GIN-indexed** |

A row per page, not per revision: a `tsvector` holds at most 1 MB, which a whole long document
passes and a page does not; a hit names its page; and 11.4 re-reads a page, not a document.

**`content_lexicon`** (11.4) - `word` (folded), `documents` (in how many trustworthy documents it
appears): what the quality gate scores a page against.

### Searching: what a query matches - measured on PostgreSQL 18, 2026-10-07

PostgreSQL's full-text search is part of it - no extension (`tsvector`, `tsquery`, GIN, `ts_headline`).
Read with the `simple` configuration, Persian is split into words at spaces and punctuation, the
half-space kept inside a word (`می‌روم` one word). On a sample:

| Searched | Found | |
|---|---|---|
| `قرارداد`, `قرارداد اجاره` (any order), `"قرارداد اجاره"` (a phrase), `علی رضایی`, `۱۴۰۳` | yes | as is |
| `کتاب‌ها` (Persian ک) in a text with `كتاب‌ها` (Arabic ك); `میروم` for `می‌روم`; `1403` for `۱۴۰۳` | **no** | **yes once both sides are folded** - why `search_text` is the folded text, and a query folded the same way |
| `کتاب` for `کتاب‌ها`, `کتابخانه` | no | **yes by prefix** (`کتاب:*`) - each word of a query matched as a prefix |
| `کتب` for `کتاب` (a broken plural), `قراداد` (a typo), `روم` inside `می‌روم` | no | no - what OpenSearch would add (11.6) |

So a query is: its words folded, each a prefix (`word:*`), all of them (`&`), a quoted part a phrase
(`<->`); ranked by `ts_rank` over the pages of a file, a file's best page first; the snippet from
`ts_headline` over the page's text, run on the page of results only, after the access filter.

### Where in the file: the page of every match - decided 2026-10-08

**A result says on which pages the words were found**, not only that the file holds them:

```
گزارش-عملکرد-۱۴۰۳.pdf  -  نسخهٔ ۲  -  پوشه: ERP / P-1234
   صفحهٔ ۳   ... بر اساس «قرارداد اجاره» شمارهٔ C-5678 مورخ ...      [باز کردن در صفحهٔ ۳]
   صفحهٔ ۱۷  ... تمدید «قرارداد اجاره» برای سال ...                 [باز کردن در صفحهٔ ۱۷]
   و ۴ صفحهٔ دیگر
```

* **Every matching page is known**: a row per page (`file_content_page`) is what the query matches,
  so the pages are the rows found - in page order, the best-ranked file first. A result shows its
  first few pages (5) with a snippet each, and how many more; the file's page of results lists them
  all.
* **Opened at that page**: a PDF's preview opens with `#page=N` - the browser's viewer goes there. A
  page that matched only through OCR is marked so ("از روی تصویر صفحه").
* **What a page is depends on the format**, and a result says it as the file has it:

  | Format | The unit | A result says |
  |---|---|---|
  | PDF (text or scanned), multi-page TIFF | the page | صفحهٔ ۳۷ |
  | PowerPoint, OpenDocument presentation | the slide | اسلاید ۱۲ |
  | Excel, OpenDocument spreadsheet | the sheet, by name | برگهٔ «خلاصه» |
  | Word, OpenDocument text, RTF, text, HTML | none - a Word file has no pages until printed, they depend on the printer and the fonts | the snippet, no page |
  | An image (JPEG, PNG) | the image | - |

  Tika marks the units in its XHTML output - `<div class="page">` per PDF page, a slide's and a
  sheet's own blocks - and the worker splits the text there; which marks each format really gives is
  checked on the corpus in 11.1, never assumed. A Word file's text is kept as one unit (page 0).
* **On API v1 too**: `GET /api/v1/files/content-search?q=` answers each file with its matching
  `pages` - `[{"page": 37, "unit": "PAGE", "snippet": "..."}, ...]` - and the revision, so a client can
  download it and go there.

### One search, two engines: `ContentSearch` - decided 2026-10-08

Reading and searching are separate, so the engine can change without reading anything again:

* **The text is PostgreSQL's whatever the engine**: `file_content_page` is the record of what was read.
* **Search goes through a port, `ContentSearch`**, as bytes go through `BlobStore`: a query of its
  own (the words, the phrases, the prefix rule, a folder scope, a page) - never SQL or an OpenSearch
  DSL - and results of its own (the file, the revision, the page, the snippet, the rank). The pages
  and API v1 know the port only. `filemanagement.content-search.engine` chooses the implementation:
  `PostgresContentSearch` now; `OpenSearchContentSearch` in 11.6, fed from `file_content_page` (an
  outbox, rebuildable from nothing at any time), with the reader's granted folder paths as a
  filter on a path field.
* **`ContentSearchContractTest`**, which every engine passes, as every store passes
  `BlobStoreContractTest`: what is found, the order of pages within a file, the paging - and above
  all that **a file the reader may not open is never a result, a snippet or a count**, whatever the
  engine.

### AutoCAD drawings

The two formats are different problems.

**DXF is text**: a sequence of group-code / value pairs, read as a stream by a small parser in the
application - no Tika, no library. Taken from it:

* `TEXT` and `MTEXT` - notes and labels; `MTEXT`'s formatting codes (`\P`, `{\fArial|b0;...}`,
  `\~`) stripped;
* `ATTRIB` - the values of block attributes, which is where a **title block** keeps the drawing
  number, title, project, designer and date: the most valuable text in a drawing, and usually
  enough to find it;
* the text inside block definitions and on paper-space layouts, and the text of tables.

Dimension values are left out: numbers by the thousand that would only crowd the index. An XRef
(an externally referenced drawing) is indexed in its own file, not in the one that references it.

**DWG is binary, closed and changes with every AutoCAD release.** Tika reads only its metadata
(title, author, keywords), not the drawing's text. The options:

| Option | Licence | Notes |
|---|---|---|
| **ODA File Converter** - the proposal | free, closed source; **its terms for server use to be checked** | command line on Windows and Linux; DWG of every version to DXF, then read as DXF |
| LibreDWG (`dwg2dxf`) | GPL-3.0 | open, but its coverage of recent versions is incomplete |
| Aspose.CAD for Java | commercial | reads DWG text in process, no conversion |

The worker writes the DWG to a temporary directory, runs the converter with a time limit, reads the
DXF and removes both. It can run on the Tika host, beside `tika-text`, so the application's host
runs no converter.

**A risk to settle on real drawings before promising anything - Persian in AutoCAD:**

* text written in a **TrueType** font (Arial, B Nazanin, ...) is Unicode and reads correctly - in a
  DXF from before AutoCAD 2007 as `\U+0627` escapes or in the drawing's code page (`$DWGCODEPAGE`,
  `ANSI_1256`), both convertible;
* text written in one of the **Persian SHX fonts** common in Iranian drawings is stored as **Latin
  letters** that the font merely draws as Persian - read out, it is `hgsghl`, not `السلام`. It can
  only be recovered with a mapping per font; whether the drawings here use such fonts, and which,
  is the first thing 11.5 finds out.

### A PDF with both text and scanned pages

Tika's `auto` OCR strategy decides **page by page**: a page with a text layer is read as text; a
page with no text, too little, or text in characters that map to nothing is rendered (about
300 dpi) and given to Tesseract.

**One pass, one file - decided 2026-10-08** (one file at a time, nothing heavy): every PDF and every
image goes once to `tika-ocr` with `auto`. A 100-page PDF of 60 text pages and 40 scans is one
request: the 60 text pages read from their text layer in a moment, the 40 scans recognised at about
5 s a page (measured), and one answer with all 100 pages, each marked as read or recognised. A PDF
with no scanned page costs no more there than in the text lane (0.1-0.3 s measured). `tika-text`
reads the rest - Word, Excel, PowerPoint, OpenDocument, RTF, text, HTML. (The first plan read a PDF
twice, its text pages searchable before its scans were done; with one file at a time that is a
second trip for little.)

**The time one file may take**: Tika's own limit in `config/ocr.json` (`totalTaskTimeoutMillis`, 30
minutes - about 350 scanned pages at 5 s) and the client's, a little longer. A scan longer than that
is `FAILED`, "too long to recognise in one pass" - 11.1 checks whether Tika 4.1 can stop at a page
count instead, so that such a file is `DONE` and *partial* rather than failed.

Two caps apply: `ocr.max-pages` (pages recognised per file - beyond it the row is `DONE` and marked
**partial**, "OCR of pages 1-50 of 80", so nobody mistakes it for complete), and a time limit that
grows with the number of pages, not a fixed one. Rendering happens in Tika's child process, a page
at a time; the application holds none of it.

Two things specific to Persian PDFs:

* **A text PDF can read badly**: letters in reverse order, or as Arabic Presentation Forms (the
  joined shapes, `U+FE70`-`U+FEFF`), or - when the font has no Unicode map - as nothing readable.
  The first two are repaired by normalisation (NFKC, and the order put right); the third is what
  `auto` catches as unmapped characters and sends to OCR. **Measured on 2026-10-05: a fourth kind
  neither catches** - letters moved across words, on a page `auto` takes for a sound one - and the
  quality gate that does, in "A text layer that cannot be trusted" below.
* **A page that has text and also an image of text** (a stamp, a pasted scanned table) is not
  recognised under `auto`, since the page has text. Recognising every page catches it, at the full
  cost of OCR on every page; `auto` is the default, the other a setting.

### A text layer that cannot be trusted - measured 2026-10-05

**What was tried.** Six files chosen as "a full-text search should find these easily" - a photo of a
page, three scanned PDFs (1, 1 and 50 pages), two PDFs made from Word (4 and 39 pages) - through
`deploy/tika` (Tika 4.1, Tesseract `fas+eng`, standard model, 2 CPUs), each scored by the share of
its Persian words that are words of a 29,452-word lexicon taken from 150 text PDFs of the
development data:

| File | Its text | Read by | Time | Real words |
|---|---|---|---|---|
| photo (JPEG) | none | OCR | 7.4 s | 89.6% |
| scan, 1 page | none | OCR | 5.6 s | 87.8% |
| scan, 1 page | none | OCR | 3.4 s | 89.8% |
| scan, 50 pages | none | OCR | 129 s - 2.6 s a page | 80.8% |
| Word to PDF, 4 pages | a sound text layer | the text lane, no OCR | 0.2 s | 88.9% |
| Word to PDF, 39 pages | **a text layer partly unreadable** | the text lane, no OCR (`AUTO` saw text) | 0.4 s | 90.0% |

The first five behave as this phase planned. The sixth does not, in two ways `AUTO` cannot see:

1. **Words scrambled in the text layer.** A whole paragraph extracted with its letters out of place -
   `"یتیریمد شنهادیپ"نوشتار حاضر` for `نوشتار حاضر تحت عنوان "پیشنهاد مدیریتی"` - letters moved
   across word boundaries, not merely a word reversed: neither normalisation (NFKC) nor reordering a
   word repairs it. The page has plenty of characters, all of them mapped to Unicode, so `AUTO`
   (`totalCharsPerPage`, `unmappedUnicodeCharsPerPage`) reads it as a good text page. The paragraphs
   after it are sound - the fault is in how a stretch of the page was laid out by the program that
   made the PDF.
2. **Text inside images on text pages.** Most of its pages are dashboards and charts - images with a
   title in text (120-150 characters a page): the text layer has the title, the image has the rest.
   `AUTO` OCRs a page only when its text is poor; these pages have enough to pass.

Read both ways, the same file:

| | Distinct Persian words | `مدیریت`, `تصمیم`, `ریسک`, `تاثیر`, `پیشبرد`, `دستاوردهای` |
|---|---|---|
| The text layer alone | 748 | none found |
| OCR of every page (`ocr-only`, 127 s for 39 pages) | 1,333 | all found |
| **Both** | **1,546** | all found |

**A search on the text layer alone misses about half of this document's words.** The OCR reads the
scrambled paragraph right - `هدف از تهیه نوشتار حاضر تحت عنوان "پیشنهاد مدیریتی" فراهم نمودن اطلاعات
جامع مدیریتی` - and the charts' labels; it has its own errors (English words in images come out as
noise), so neither reading is the better one on its own: their union is what a search should index.

**Decided (to build in 11.4): a quality gate per page, in the application.** OCR of every page of
every PDF would cover this at 2.5 s a page for the whole archive - most of it spent on sound pages.
Instead, after the text lane has read a PDF, page by page:

1. **Score each page** of the text layer: its characters, and the share of its Persian words found in
   the installation's **lexicon** (below).
2. **A page fails** when its share of known words is under a threshold, or when it has little text
   but contains images - both thresholds set in 11.4 from a labelled sample (the six files of
   2026-10-05 among them; on this one the scrambled paragraph and the chart pages must fail, the
   sound pages of the same file must pass).
3. **A document with a failed page goes to the OCR lane**, read with `EXTRACT_AND_OCR` (the
   `every-page` preset). Tika chooses pages by policy, not by number, so the whole document is OCR'd
   - but only documents that failed somewhere, a small part of the archive. (Sending only the failed
   pages - splitting the PDF in the application - is the alternative to weigh in 11.4 if failed
   documents turn out long.)
4. **What is indexed for a failed page is both readings**; for a sound page, the text layer alone.
   `file_content` records, per page, which source it holds (`TEXT`, `OCR`, `BOTH`) and its score, so a
   change of threshold can re-queue exactly the pages it affects, and the search's snippet comes
   from the reading with the better score.

**The lexicon** is the installation's own: the Persian words of documents whose text is
trustworthy - Word, Excel, PowerPoint, OpenDocument, and PDF pages that passed - with how many
documents each appears in, kept in a table (`content_lexicon`), grown as documents are read,
folded as search keys fold (Arabic `ي`/`ك` to Persian, the half-space removed, digits to ASCII).
Seeded from the first pass of the backfill (11.3) over those formats, before any PDF page is judged.
Words in fewer than a few documents do not count as known, so one scrambled document cannot make
its own nonsense look like words.

What it costs: the score is a set lookup per word, nothing beside the parsing; the OCR is spent on
documents that need it. What it does not do: correct a wrong word - a search for a word OCR misread
still misses that page, as with any scan.

#### Measured again on fifteen real files - 2026-10-08

Fifteen files from production's kind of work - eight scanned PDFs (one of 30 pages of JPEG 2000 and
JBIG2 images, one of 13 bilingual forms, one of 16 pages of a procedure), a screenshot, six PDFs with
a text layer, a Word document and a spreadsheet - through the image as deployed (Tika 4.1, the
JPEG 2000 jar, `tessdata_best`'s `fas`, `fas+eng`, 2 CPUs a lane), each routed as 11.2 will route it:

* **Scans read as the 2026-10-05 measure said**: printed text right with a few letters off
  (procedures, minutes, bilingual forms - their part numbers and tags whole), **4.5-5.5 s a page**.
  **Handwriting is not read** - the filled-in fields of a printed form come out as noise, its printed
  labels are found: Tesseract reads print, and nothing in this stack reads a hand.
* **Word, Excel and sound text PDFs: every word right.**
* **Three of the six text-layer PDFs have a text layer `AUTO` trusts and nobody can search** - so the
  gate cannot wait for 11.4:

| PDF | Its text layer | `AUTO` did | What reads it |
|---|---|---|---|
| a scanner's own PDF (Canon) | **garbage** - `roi,rJr*lJ ill.l5` - a non-Unicode font mapped to Latin; plenty of characters, none unmapped | trusted it: no OCR | OCR (the `ocr-only` preset): the letter read right - its sender, account number, address |
| a letter of the office-automation system (iTextSharp) | **every Persian word stored reversed**, the line's words in reverse order - `یلاعت همساب` for `باسمه تعالی`; a search for `شماره` never finds it | trusted it | reversing each word and each line's order: right, but for the `لا` ligature (`الزم` for `لازم`) |
| a proposal from Word 365 | sound but for some paragraphs whose letters moved inside words - `تیوضع` for `وضعیت` | trusted it | OCR of those pages |

**The share of function words tells the first two apart without a lexicon.** Per page, the share of
its words (Persian and English) that are among about fifty function words - `از`, `در`, `به`, `که`,
`را`, `برای`, `the`, `of`, ... - counted once as stored and once with each Persian word reversed
(palindromes, `و` among them, counted in neither):

| Page | Words | Function words as stored | Reversed |
|---|---|---|---|
| sound prose (letters, proposals) | 50-450 | **14-27%** | 0% |
| a sound invoice - a table, mostly numbers | 189 | **3%** | 0% |
| the Canon PDF's garbage | 40-543 | **0%** on every page | 0% |
| the automation letter's reversed text | 167-321 | **0-1%** | **7-13%** on every page |
| the Word page with scrambled paragraphs | 155 | 6% | 0% |

**Decided 2026-10-08: the gate's first two checks are part of 11.2**, measured on these pages; the
lexicon of 11.4 stays for what they cannot see:

1. **A reversed page is repaired, not read again**: reversed function words at least 3% and three
   times those as stored - each Persian word reversed and each line's words put back in order; the
   page is scored again, and one that still fails is OCR'd. The reading is marked
   (`source = TEXT_REVERSED`) so a change of rule can find it.
2. **A page of garbage is OCR'd**: at least 50 words and under 1% function words either way - the
   document goes to the OCR lane with the `every-page` preset, and both readings are indexed for that
   page, as point 4 above says.
3. **What the share cannot tell is 11.4's**: the Word page with some scrambled paragraphs scores 6%,
   above a sound table's 3% - only a lexicon separates them.

The thresholds are a first setting from fifteen files (`content-search.extraction.quality.*`), to be
measured again on the backfill's first thousand PDFs; each page's score is stored, so a new threshold
re-queues exactly the pages it changes.

### Where Tika runs, and on what

**A host of its own** - not the application's, and not the object store's:

* **Isolation.** Tika opens whatever people upload, and parsers have had vulnerabilities over the
  years. A file that exploits one should reach a machine that holds nothing - not the host with
  every file and the store's keys.
* **Contention.** OCR takes every core for hours during the backfill; beside SeaweedFS that is
  slower uploads and downloads for everyone, and Tika's memory evicting the store's disk cache.
* **Life cycle.** Tika holds no data: it is rebuilt, resized for the backfill and shrunk again
  freely. The store's host should change rarely.
* **Nothing is saved by putting them together**: the bytes go store → application → Tika, so Tika
  beside the store saves no traffic.

What it needs, as estimates until the first release (OCR in it) measures real scans on the real host:

| | CPU | RAM | Disk |
|---|---|---|---|
| Text only, no OCR | 2 vCPU | 4 GB | 20 GB |
| **To start: text and everyday OCR** | **4-8 vCPU** | **16 GB** | **50 GB SSD** |
| During the backfill | 8-16 vCPU, for the time it takes | 16 GB | 50 GB SSD |

The memory, for four OCR workers: the system and Docker ~1 GB, Tika's server ~0.5 GB, its child
2-4 GB, four Tesseract processes ~2 GB - 8 GB is the floor, 16 GB comfortable. No GPU: Tesseract
runs on the CPU. No backup: nothing on it is data. `OMP_THREAD_LIMIT=1` in the OCR container, so
each Tesseract uses one thread and the parallelism comes from the workers, as many as the cores
given to `tika-ocr`.

OCR time scales with cores, about 600-1,500 pages per core per hour:

```
hours = scanned pages x seconds a page / (cores x 3600)
        50,000 pages x 4 s / (8 x 3600) ≈ 7 hours;  with 4 cores ≈ 14
```

**The Tika host as it is - 2026-10-08: 2 cores** (first said 4; `nproc` on the host said 2). One file
at a time means one container works at a time, so each may be given the whole host (a `cpus` limit is
a ceiling, not a share):

```properties
# deploy/tika/.env
TIKA_TEXT_CPUS=2
TIKA_TEXT_MEMORY=6g
TIKA_OCR_CPUS=2
TIKA_OCR_MEMORY=8g
```

`pipes.numClients` stays `1` in both configurations: one file at a time needs one parsing fork. One
PDF is recognised a page at a time on about one core, ~5 s a page: 1,000 scanned pages ≈ 1.4 hours,
a backfill of 50,000 ≈ 70 hours behind new uploads. Faster is a setting when wanted:
`extraction.concurrency=2` and `numClients=2` in `config/ocr.json` - on a host of at least 6 cores
(Tika's rule: `numClients x 2 + 2 <= cores`); on 2 cores one file at a time is what it can do.

**Only one host for both, for now?** Possible, with: `cpus` and `mem_limit` on the Tika containers
(half the cores, say); few OCR workers, the backfill at night; Tika on a Docker network of its own,
unable to reach the master, filer, volume or filer database; Tika as a non-root user on a
read-only filesystem; port 9998 on the private interface only, open to the application's address
alone. Moving it to its own host later is one URL in the application's settings.

**`tika-server` has no authentication.** Whoever reaches port 9998 can have it parse anything: bind
it to the private network and let the firewall admit the application's host only, as port 8122 is
kept to the proxy; a TLS proxy in front if the network between the hosts is not trusted. Tika down
is not an outage: rows stay pending, the readiness check warns and does not go DOWN, and reading
resumes when it is back.

### Who sees what: only the documents each person may open

**A content search shows a person exactly the files that person may open - no more.** Not a
result, not a snippet, not a count, not a "3 more files you cannot see": a document's contents
are its contents, and a snippet of a confidential report is the report. The rule is the
download's, word for word, so the two can never disagree:

* **The same three questions as a download.** The endpoint's permission (a new
  `SEARCH_FILE_CONTENTS`, in the files group, ADMIN holding it by itself); the reader's **folder
  access** - every result's file in a folder the reader's grants reach for reading
  (`FolderAccessService.readScope` and `GrantedFolderPath`, the filter every list filtered by folder
  access uses since 2.11.0); and nothing else widens it.
* **Filtered inside the query, never after it.** The search joins `file_content` to `file_info`
  and `folder`, and keeps "the file's folder is under a path the reader is granted" -
  `EXISTS (... folder.path LIKE granted.path || '%')` against `GrantedFolderPath` - in the same
  statement as the text match and the ranking. **Never the readable folders' ids in an `IN`**: this
  plan first said `FolderAccessService.readableFolderIds` and `folder_id IN (readable folders)`,
  which 2.11.0 removed - one bind parameter per folder, so a reader granted a folder of more than
  65,535 folders (the ERP's, one per person) got a 500 on every list filtered so, and below that each
  request loaded every folder of the grant ([issue 114](issues.md#114-a-list-filtered-by-folder-access-sent-every-readable-folder-as-a-parameter--s1)).
  The metadata search (2.13.0, `MetadataSearchRepository`) is the model to follow: the reader's
  granted paths read once in a `MATERIALIZED` CTE, then tested per row. Filtering a page after the fact leaks through its size, its paging and its timing,
  and drops results the reader should have had; the query never sees what the reader may not.
* **Where the file is now, not where it was read.** Access is taken from `file_info.folder_id` at
  search time - the text row carries no folder of its own - so a file moved into a restricted
  folder disappears from everyone else's results at once, and a grant revoked is a grant revoked
  on the next search, with nothing to re-index.
* **Snippets only for rows the reader may open**, and only for the rows of the page shown -
  `ts_headline` runs after the filter, on at most a page of rows.
* **Nothing else grants it.** A public file is in its folder like any other: its contents are
  searchable by those who may read that folder, not by anonymous visitors - the public files page
  stays a list of names. A share link opens one revision to whoever holds the link and puts nothing
  in anybody's search. An administrator, and anybody while folder access is off, sees what they
  can already open: everything.
* **API keys are scoped as for a download**: a key's search sees only the folders the key was
  granted, never all of its creator's (Phase 9).
* **Personal folders** (`Profiles/{username}`) are searched by their owner and by whoever holds a
  grant on them - which is to say, as they are opened.
* **The workers see everything; nobody sees the workers.** Extraction runs without a person and
  reads every file, which is why its output is reachable only through the filtered search: no
  endpoint returns a `file_content` row by id, and the failures page shows file names to those who
  may already open them, and the reason - never the text.

Tests that hold it: a reader with a grant on one folder of two finds only that folder's file, by a
word that appears in both; a file moved into a folder the reader cannot read stops being found; a
revoked grant is a lost result; a key finds only its folders; an anonymous visitor finds nothing; a
snippet never contains a word from a file the reader cannot open; a page of results is the same
number of statements whatever the reader's grants (`ListQueryCountTest`).

### The steps

| Step | What | Schema | Depends on |
|---|---|---|---|
| 11.1 | (`deploy/tika` written ahead of it and run on 2026-10-04: Tika 4.1, the two containers, the image with Persian, the two JSON configurations and their presets; text PDFs and Word read right, scans OCR'd at 2.3-2.5 s a page on 2 CPUs with most words right; the two Persian models compared - on clean pages equal at ~90% of words, on real scans `tessdata_best` 3-4 points better for ~30% more time, `fas+eng` kept over `fas` alone - the details in its README.) **The pipeline**: `file_content` and its states, the outbox row written with each revision, the workers in two lanes, `deploy/tika` (done ahead: the two containers, the Persian image, `tika-config.json` per lane, a README like `deploy/seaweedfs`'s), `tika-core` moved to 4.x and Tika in the suite (Testcontainers), the settings, a page of what failed with a retry | `V3.x` | - |
| 11.2 | **Reading and searching - with OCR from the start** (decided 2026-10-08): Office documents, RTF, text and HTML in the text lane; **every PDF and image in the OCR lane** (`tika-ocr`, `fas+eng`, `auto`): a text page read as text, a scanned one recognised, a PDF of both in one pass ("A PDF with both text and scanned pages"); **one file at a time**, the worker on a thread of its own that nothing waits for ("The first release as its owner set it"), `ocr.max-pages` and the partial mark; the page, slide or sheet of every unit kept; **the text layer's first checks** - a reversed page repaired, a page of garbage OCR'd (decided 2026-10-08, "Measured again on fifteen real files"); a document OCR'd to no text `FAILED`, never `EMPTY`; the `tsvector`, its GIN index, "search in contents" on the file list, the explorer and API v1, **each result with the pages it matched on and a snippet per page**, opened at that page | (11.1's) | 11.1 |
| 11.3 | **The backfill** (`extraction.backfill`): every revision stored before 11.1 queued at priority 1, in batches, read in the text lane behind new uploads, a report at the end. **Not waiting for Phase 4's copy** (decided 2026-10-08: the move to the object store is postponed): read from where the files are now - a file the copy later moves is not read again, its text is the bytes' | none | 11.2 |
| 11.4 | **The text layer's quality gate, by lexicon** ("A text layer that cannot be trusted") - what the function-word checks of 11.2 cannot see, a page partly scrambled: `content_lexicon` grown from the trustworthy documents read by 11.2 and 11.3, each PDF page scored against it, a document with a failed page read again with `EXTRACT_AND_OCR`, both readings indexed for a failed page. Its own release because it needs a lexicon, and the lexicon needs documents read: built on what 11.2 and 11.3 have read. (OCR itself moved into 11.2 on 2026-10-08.) | `content_lexicon` | 11.2, 11.3 |
| 11.5 | **Drawings and diagrams**: first a sample of real drawings - which fonts their Persian is in (the SHX question); then DXF read directly, DWG through the converter, a mapping for each Persian SHX font found; Visio (`vsdx`, `vsd`) checked on real files | none | 11.2 |
| 11.6 | **Only if needed**: OpenSearch behind `ContentSearch` - stems, typo tolerance, better ranking | none | 11.2 |
| 11.7 | **Finding what is there** (**done 2026-12-24**): words anywhere in the file and its name in one box; the half-space, plural endings, `ۀ`/`ة`; "did you mean"; no ranking where the order is a date - all in PostgreSQL ("What the search still misses") | part 2: the folded text written again; part 3: a table of words | 11.2 |
| 11.8 | **Reading better** (assessed 2026-12-24; the choice of the Persian model done that day, the rest not started): headings and tables of Word, Excel and PowerPoint kept; the Persian model chosen in `deploy/tika/.env`; the newer Persian OCR engines measured on our own pages, and taken only if clearly better ("Reading better") | part 1: a column on `file_content_page` | 11.2 |

11.1 and 11.2 ship together - the first useful release: the settings, the tables, the workers in both
lanes, text documents and OCR, the search with its pages on the web and on API v1, behind the
switches (search and reading off by default, OCR on once reading is);
11.3 is switched on in production after it, by a setting; 11.4 is a release of its own once 11.2
and 11.3 have read enough to build its lexicon; 11.5 is optional; 11.6 only if PostgreSQL's matching is not enough.

**11.1 + 11.2, in the order it is built** (one release):

1. `V3.x`: `file_content`, `file_content_page`, their indexes; the settings and their checks at the start.
2. The outbox row with every new revision (all three upload paths - they share `newFileDetails`); a
   revision deleted takes its rows with it.
3. `TikaClient` (HTTP, a timeout, the lane's URL, the body streamed, the answer bounded), the
   worker - one thread, `extraction.concurrency` files at a time (1), `SKIP LOCKED`, the lease, the
   back-off while Tika is unreachable, nothing escaping its loop - and the routing by detected kind; `tika-core` moved to 4.x with the detection
   tests; `deploy/tika`'s image with `tessdata_best`'s Persian model baked in at a pinned checksum (the
   README's recommendation, measured 3-4 points better on real scans).
4. Reading by unit - a PDF's pages, a presentation's slides, a spreadsheet's sheets, the rest whole -
   in the text lane, and every PDF and image in the OCR lane in one pass (the caps, the
   partial mark); each text page scored by its function words - a reversed one repaired, one of
   garbage sent to OCR; folding; `file_content_page` written in one transaction with the row's `DONE`.
5. `ContentSearch` and `PostgresContentSearch`: the query model, the access filter in the query
   (`GrantedFolderPath`), ranking by file, snippets on the page of results; `ContentSearchContractTest`.
6. "Search in contents" on the file list and the explorer (`SEARCH_FILE_CONTENTS`) - each result
   with the pages it matched on, a snippet each, opened at the page - and
   `GET /api/v1/files/content-search` (`API_SEARCH_FILE_CONTENTS`) answering the same pages, paged as
   every list is.
7. A status page (`CONTENT_EXTRACTION_PAGE`): counts per state and lane, the failures with their
   reason and a retry; readiness warns of a stuck queue or an unreachable Tika, never DOWN.
8. Tests (below) - Tika as a container, the corpus, access, statements, the GIN plan; the docs and the
   upgrade notes.

### What has to be true at each step

* **An upload never waits for, and never fails because of, reading its contents.** Tika down,
  slow or failing leaves rows *pending* or *failed* and uploads, downloads and name search exactly
  as they were (the test of 2.7.0's download records, again).
* **The application starts, and stays up, whatever Tika and the worker do**: started with Tika
  stopped, with no URL, with a URL to nowhere; a file that makes the parser throw, hang or answer
  garbage; Tika stopped while a file is at it - each a test, each ending with the application
  answering and the row in a state ("The worker, and why it cannot hurt the rest").
* **Nobody learns from a search what they could not open** - a result, a snippet, a count: only
  files in folders the reader may read, filtered in the query, never after it; public files and
  share links grant nothing here ([Who sees what](#who-sees-what-only-the-documents-each-person-may-open)).
* **Every row ends in a state**: `DONE` (marked *partial* when a cap cut it short), `EMPTY` (read,
  nothing in it - but **a document OCR'd to no text is `FAILED`, "OCR read nothing", never `EMPTY`**:
  a scan has something on it, and Tika answers an image it could not decode as `200` with no text
  and no exception in `rmeta`, the error in its own log only - met with JPEG 2000 scans on
  2026-10-08, deploy/tika README), `SKIPPED` (a kind nothing reads, OCR off, over a cap), `FAILED` (with the reason
  and the attempts, retried with a back-off, then left for the failures page). A `PENDING` row older
  than a day is a stuck worker, and readiness says so as a warning, not a DOWN.
* **A revision deleted takes its text with it**; a file moved or renamed changes nothing (the text
  belongs to the bytes, which do not move).

### Tests

A corpus of real-shaped samples under `src/test/resources/content/` - Persian and English PDFs with
and without a text layer, one mixing both (a word found on its scanned page 2 must be answered as page
2, from OCR), a presentation and a spreadsheet whose words must come back with their slide and sheet, one whose Persian reads in presentation forms, one whose text layer is stored reversed (repaired, found by `شماره`) and one whose text layer is a non-Unicode font's garbage (OCR'd), a scan of JPEG 2000 images (read, not `EMPTY`) - each made for the test, never a real document of the archive, `docx`,
`xlsx`, `pptx`, `vsdx`, a photographed form, a `dxf` with a title block in TrueType and in an SHX
font - each with the words it must yield; Tika as a container, as SeaweedFS is; the worker with
Tika stopped, slow, and given a corrupt file; a cap that marks a row partial; folder access on
results and snippets; `SearchIndexTest` cases for the GIN index; `ListQueryCountTest` for a results
page.

### What the search still misses — 11.7, **done 2026-12-24**

**As built** (`V3.36`; [arch.md](arch.md#searching-the-contents-of-files-2150)) - the review it came from is kept below:

* **One box, the whole file** (step 1): each word is required somewhere in the revision - any page, or the file's name; a name that
  matches ranks first, a page holding every word above pages holding some. A phrase stays within a page.
* **Persian forms** (step 2) are asked by the query (`PersianForms`) and never stored, so a rule added later holds for what is
  already read. `ۀ` and `ة` are folded to `ه`: the names in the migration, the pages' text behind it by `ContentIndexer`, in the
  background, while the application runs.
* **"Did you mean"** (step 3): from the words read (`content_lexicon`), and only when a search for the suggestion finds something
  in the reader's own scope.
* **An order that is not a ranking ranks nothing** (step 4): by date, size or name the files are walked in that order, so "oldest
  first" now begins at the oldest there is.

**Measured** on 100,000 pages (`ContentSearchScaleTest`): a rare word 56-173 ms, on 1% of the pages 90-135, on every page 137-215 in
an order and **584-761 by best match, against 315 before** - names and whole files are asked now, where one page was. **Eight people
at once cost about twice what they did** (`ContentLoadTest`, the release before and this one on the same machine one after the other):
median 258 ms against 133, p95 830 against 530. If that is ever felt, the probes are the first place to look: each word is now counted
on its own (`PostgresContentSearch.planOf`), where all of them were counted once. **Still not measured**: several hundred thousand pages, and a cold cache. **Still not found**: a word the OCR misread, unless "did you mean" is
the way round - an edit distance in the search itself is 13.13.

Asked by the owner: is the content search sound, and is it enough for a production archive of about 100 GB of files
(a database of perhaps 2-3 GB)? **It is sound and fast enough; what it lacks is in what it finds, not in its speed.**

**Speed.** `ContentSearchScaleTest` and `ContentLoadTest` on 2026-12-22, 10,000 files and 100,000 pages: a rare word
39 ms, a word on 1% of the pages 62 ms, a word on every page 315 ms, a phrase on every page 410 ms; eight people at
once, median 120 ms, p95 763 ms. The gigabytes of files do not matter to a search, the pages of text do, and a search
ranks at most 20,000 of them (`MOST_PAGES_RANKED`). **Not measured**: several hundred thousand pages, which is what
2-3 GB may hold (a guess - count `file_content_page` in production), and a cold cache - after a restart, ranking 20,000
pages reads each one's `search_vector` from the disk, which on a slow disk may take seconds. Measure both before 11.7.

**What is not found although it is there.** The first four were tried on PostgreSQL 18 with the query `ContentQuery`
builds; the last three are read from the code:

| Gap | Example | Why |
|---|---|---|
| All the words must be on **one page** | `قرارداد` on page 1 and `حفاری` on page 2: the file is not found | the query is matched against a row of `file_content_page`, a page or a part of one |
| A space and a half-space differ | `کتاب ها` does not find `کتاب‌ها`, nor the other way | the half-space is dropped by the folding, the space splits the word |
| A plural does not find its singular | `قراردادها` does not find `قرارداد` (the other way does, by prefix) | no stemming |
| A typing or OCR error | `قراداد` finds nothing | exact words and prefixes only |
| The file's name is a field of its own | the main box searches the contents only | `q` and `name` are separate conditions, joined by AND |
| `ۀ` and `ة` are not `ه` | `نامۀ` and `نامه` | `U+06C0` decomposes to `U+06D5`, not to `ه`, and `ة` is not mapped - in `ContentFolding` and in `SearchKey`, so in the names' search too |
| A very common word, **oldest first** (or by size or name) | the oldest of the newest 20,000 pages, not the oldest there is | the bound is taken from the newest; the page says the answer is limited, not that its order is |

**Not read at all**, whatever the search does: handwriting, the text of DWG drawings (11.5), files over
`extraction.max-file-mb` (200), and text past `max-text-mb` (10, marked partial). `/settings/content-extraction` says
what failed.

**The steps, in this order** - each ships on its own:

1. **One box, the whole file.** The words asked of the file's name and its contents together, a match on the name ranked
   first; every word required somewhere in the revision, not on one page, a page holding them all ranked above. A quoted
   phrase stays within a page. The name and advanced fields stay as they are.
2. **Persian forms.** In the query: two neighbouring words also asked as one, a word also without its plural ending
   (`ها`, `های`, `هایی`) and as the word and its ending apart. In the folding: `ۀ` and `ة` to `ه`, in `ContentFolding`
   and `SearchKey` alike (`ContentFoldingTest` holds the two together). That changes stored keys: `search_text` is
   written again from `text` in batches - no file is read or OCR'd again - and the names' keys with it.
3. **"Did you mean".** When little is found, the nearest words of the archive by trigram (`pg_trgm`), offered and never
   searched unasked; from a table of the words read, which 11.4's `content_lexicon` would be. A word is offered only
   from files the reader may open: a suggestion must not tell of a document they cannot see.
4. **No ranking where nobody asked for it.** The page's order is newest first since 2026-12-22, yet `ts_rank` is worked
   out for every matching page. Without it a search by date need not read the vectors - which also answers most of the
   cold-cache question - and "oldest first" can take its pages from the oldest.

**OpenSearch (11.6) is still not wanted**: a server and an index to keep in step, for what steps 1-3 give nearly all of.
Ask again if they are not enough, or if the archive grows past a few million pages. Each step gets its cases in
`ContentSearchTest` and `ContentSearchScaleTest`, and keeps the reader's scope in the query, before any bound.

### Reading better — 11.8, assessed 2026-12-24, **step 2 done**

Asked by the owner: what production has read so far aside, should the way text is extracted be improved, how, at what cost, and
is it the right thing to do? **Yes, in two places; not by replacing the whole of it, and not with a GPU now.** A search forgives
a misread word, since a document says most things more than once. An answer made from the text
([Phase 16](#phase-16--a-chat-over-the-documents-rag--assessed-2026-12-24-not-decided-not-started)) does not: one wrong digit in an amount or a date is a
wrong answer.

**What is read today**, from the files measured above (six on 2026-10-05, fifteen on 2026-10-08):

| Kind | Read |
|---|---|
| Word, Excel, a PDF with a sound text layer | every word right; **headings and the columns of tables are lost** - `TikaReading` makes a line of a heading and a space of a cell |
| A printed scan | about nine words of ten, 4.5-5.5 s a page on 2 CPUs |
| Handwriting | not at all |

**The steps** - step 2 is done, first as the owner decided; the others in this order:

1. **Keep the structure of Word, Excel and PowerPoint.** Where Tika's XHTML has headings (`h1`-`h6`), tables, rows and cells, write them as
   Markdown into a column of its own, beside `text`. `text`, `search_text` and the snippets stay as they are, so the search does not
   change. First see on real files what Tika gives for each kind - a presentation's titles, merged cells. New files only; reading an older
   Office file again needs no OCR, and is a choice made later. **Not in it**: the tables of a PDF, which Tika gives as lines of text.
   *Cost*: code only. Of these steps it is worth the most to a chat, for the least.
2. **Choose the Persian model in `.env`** - **done 2026-12-24.** `TIKA_FAS_MODEL` in `deploy/tika/.env` is `standard` or `best`, and names the
   directory `tessdata/<model>/` that `compose.yaml` binds read-only; `ocr.json` stays as it is. `start-ocr.sh` checks the model's SHA-256
   against `models.sha256` before Tika starts, so an empty, a cut-off or an unknown file **stops the container and says which**, where before it
   read every scan as Latin noise with no error. A change takes `docker compose up -d tika-ocr`, and touches only what is read after it.
   How to switch, and how to add a model of one's own: [the README](../deploy/tika/README.md).

   *Measured* on one drawn, noisy page of 144 words: `standard` 133 right in 13.1 s, `best` 126 in 13.8 s. One drawn page decides nothing;
   on real scans `best` read 3-4 points more, for about 30% more time ([the measurements](../deploy/tika/README.md#the-two-persian-models-and-fas-alone-measured)).
   So `standard` stays the default until step 3 measures production's own pages. `PersianModelChoiceTest` starts the real container with
   each model, and with a missing, an empty, a cut-off and an unknown one.

   **It chooses among models of Tesseract's own format only**; the engines of step 3 are programs of their own.
3. **Measure the newer Persian engines, then decide.** Two run on a CPU, inside the organisation, under Apache-2.0:

   | Engine | What its author measured | Against Tesseract, there |
   |---|---|---|
   | [ParisaOCR](https://huggingface.co/givia/ParisaOCR) 0.2 | words found on 32 book pages 97.0%; on 74 harder printed pages 78.7% | 94.7%; 71.1% |
   | [Ketab OCR](https://huggingface.co/iw4p/ketab-ocr) 1.7 | character error on IDPL-PFOD 3.39%, on scanned books 0.65-0.67% | 16.22% on IDPL-PFOD |

   The figures are the authors' own, mostly of books - not of letters with stamps, forms, or Persian mixed with part numbers (ParisaOCR
   misreads 4.8% of the characters of mixed lines). Neither reads handwriting. Both are young, and each is one small project.

   **The measure**: 50-100 pages of production's own kinds - letters, minutes, forms, bilingual procedures, poor scans - typed out right by a
   person; every engine on the same images; words right, **digits and codes counted apart**, tables looked at, seconds a page on the
   Tika host. **The rule**: an engine replaces Tesseract only if it is clearly better on these pages and no worse on digits and on English;
   otherwise Tesseract stays. Taken, it is a container of its own beside `tika-ocr` and a reader of its own in the application, chosen by
   a setting - Tika still reads everything that is not a scan. *Cost*: the software is free; a person's one or two days for the
   pages (an estimate); then the integration.
4. **Large vision models** (PaddleOCR-VL, Qwen3-VL and their like): only if handwriting or scanned tables turn out to matter, and measured the
   same way. They want a GPU for any speed; its price was not looked into. General ones are not better by being larger: on
   Ketab OCR's whole pages PaddleOCR-VL 1.6 misread 20.7% of the characters, against its own 7.0%.

**A cloud service is not proposed**: the documents would leave the organisation, and that Persian is read well was not
confirmed for any. For the scale of it, [Mistral's OCR](https://invoiceextractor.ai/mistral-ocr-pricing) is listed at about $4 for a thousand
pages, by third parties.

**What is already read stays as it is.** Each page says where its text came from (`source`), so the pages of `OCR` and `BOTH` can be found and
read again later - all, or the folders that matter.

### Open questions

* **The OCR budget**: how many scanned pages there are today, and how many a day after - which
  sizes the Tika host for the first release now (OCR is in it): to start, 4-8 vCPU and 16 GB
  ("Where Tika runs, and on what").
* **Persian in the drawings**: TrueType or SHX, and which SHX fonts (11.5).
* **The ODA converter's licence terms** for this use.
* **Whether the text of old revisions is worth keeping** once a newer one exists (11.1 keeps it).

## Phase 12 — Bounded additions after 2.7

Small things asked for once 2.7 was in use, each sized to ship on its own, none a redesign.

| Step | What | Schema | Size |
|---|---|---|---|
| 12.1 | A page of locked sign-ins, to unlock one early | none | small - **done (2.7.5)** |
| 12.2 | Metadata of a file, as JSON: sent with the upload, shown, edited, searched | `file_details.metadata jsonb` | 3-5 days |
| 12.3 | Metadata of a folder, as JSON, completed on the web | `folder.metadata jsonb` | 3-4 days |
| 12.4 | A folder of thousands of folders: every listing of folders paged in SQL | none | **done (2.11.0)** |
| 12.5 | Storage keys that say nothing: a new revision stored under its id, not its title | none | **done (2.10.0)** |
| 12.6 | The existing revisions re-keyed the same way - at the move to the object store, by the storage copy | `legacy_storage_key` | with 4.7, when that move is decided |
| 12.7 | An upload policy of a key's own: the kinds and sizes one API key may upload, as a role's (asked 2026-10-10) | `upload_policy.api_key_id` (`V3.15`) | **done (2.16.0)** |
| 12.8 | An advanced search: the text inside the files, the metadata, a folder and the name, together, on one page and on API v1 | none | **done (2.16.0)** |
| 12.9 | Reports on the files (asked 2026-10-13), **done (2.16.0)**: the size of everything and of each top-level folder, its growth month by month and where it is heading, kinds, versions, uploaders, downloads, cold and duplicate files, quotas, coverage - a page of their own, exportable | `storage_snapshot` (a row a day) | 5-7 days |

### 12.8 An advanced search: the contents, the metadata and a folder together — **done (2.16.0)**

**Done in 2.16.0** - as planned below, with these differences and findings:

* **The folder is chosen by name, not from the tree**: a name typed offers the folders the reader may
  walk into, each with its trail (`GET /files/content-search/folders`). A tree of 20,000 personal
  folders under one is a paged list a person cannot find one in; the explorer's "search in this
  folder" opens the search with the folder it shows. The root, chosen by its id, is everything.
* **Also asked, as cheap as the rest**: kinds (`type`), the days uploaded (`from`, `to` - Gregorian;
  a year before 1900 refused, since `1403-07-01` would ask for everything), and the order (best
  match, newest, oldest).
* **Four ways, two probes** (`PostgresContentSearch.pathOf`): no words - the revisions alone; words on
  at most 20,000 pages - their index first, behind a fence; on more, with the rest leaving at most
  2,000 revisions - those first; otherwise the newest revisions walked back until 20,000 pages.
* **Found at scale, and fixed**: joined as a set, a revision's pages were scanned whole - the planner
  read all 100,000 pages to keep 10,000 (1.3 s), and a kind it misjudged as 50 revisions of 9,000 had
  90,000 pages ranked (2.0 s). The pages are now read per revision through their key behind a fence:
  240 and 311 ms. 2.15.0's own broad search took the same walk: 335 ms to 250, a reader's 684 to 257.
* **Measured** (`AdvancedSearchScaleTest`, 100,000 pages, 10,000 files each with its metadata, ten
  top-level folders each with its own): without words 14-22 ms (a reader of half 14-45); the words
  first 28-44; the files first 66-239 (a reader 132-203); the newest pages 311 - a broad word's probe
  about 130 of that.
* **Tests**: `AdvancedSearchTest` (each part alone, every part together and each left out in turn,
  versions, order and pages, folder access and the chooser, every refusal, the plans),
  `AdvancedSearchPagesTest` (the form kept, the pager's links, escaping, the chooser's JSON, the
  explorer's link, API v1, masking), `MetadataConditionsTest`, `AppScriptTest` (a component of
  `app.js` defined twice - the search's chooser had first taken the upload's name).

The plan, as written before it was built:

Decided 2026-10-10, 2.15.0 running in production. Today the three are apart, and two of them only
halfway:

* **The text inside the files** (2.15.0) is searched on its page and on API v1 - in every folder the
  reader may read, with **no way to keep it to one folder** and the folders below it.
* **Metadata** (2.13.0) is searched **on API v1 only** - `files/search?metadata=&folderMetadata=` and
  `folders/search` - by containment, as a JSON document typed whole. The pages have no form for it
  ("on the all files page: still later", 12.2).
* **A folder** narrows nothing but the explorer's own listing.

What is asked: one search that takes any of them, each optional, all of them required together -
"`اجاره` in the text, in `ERP/P-1234` and below, its metadata `status` = `signed`":

| Part | How | Built on |
|---|---|---|
| words in the text | as now: each a prefix, all on one page, a quoted part a phrase | `ContentQuery`, the GIN index of `file_content_page` |
| a folder, and the folders below it | the file's folder's path beginning with the chosen folder's - the range on `ix_folder_path` the metadata search already uses | `folder.path` |
| metadata of the file | key = value pairs on a form - a key per row, the value as typed, a number as a number - made into the JSON document containment asks; or the JSON whole, for a nested part | `MetadataRules`, `@>` through `ix_file_details_metadata` |
| metadata of a folder above it | the same, held by any folder above the file - "the files of the person whose national code is X" | `MetadataSearchRepository`'s `BELOW_DESCRIBED_FOLDERS` |
| the file's name | as the file list's search, its folded key | `search_name`, the trigram index |
| versions | the latest, or every one | as now |

* **Access as everywhere**: the reader's grants in the query (`GrantedFolderPath`), before any
  bound; a folder chosen that the reader may not read is no results, never an error that says it
  exists. A described folder is asked only if the reader may read it (12.2's rule: no oracle).
* **One query, planned on the most selective part**: the text's GIN index or the metadata's, behind
  the content search's probe and fence (2.15.0) - a word on every page and a rare metadata value must
  not scan the pages; the plans and the times measured at 100,000 pages and 20,000 files as
  `ContentSearchScaleTest` and `MetadataSearchScaleTest` measure theirs. Without words, a search
  by metadata and folder alone answers files, newest first, with no pages.
* **The pages**: the search page grows a folder picker (the explorer's tree, by folder access) and a
  metadata form; the explorer's folder view a "search in this folder" that opens it with the folder
  chosen; each result as now - its pages and snippets when words were asked, its metadata's matching
  keys when a document was.
* **API v1**: `content-search` takes `folderId`, `metadata` and `folderMetadata` (the metadata as v1's
  search takes them, masked in the log as there); `files/search` keeps working as it is.
* **Permissions**: the content search's (`SEARCH_FILE_CONTENTS`, `API_SEARCH_FILE_CONTENTS`) - a search
  without words still needs one of them, since the page is the same; nothing new to grant.
* **Tests**: each part alone and every pair together; a folder chosen outside the reader's grants; a
  described folder the reader cannot read; the plans and the times at scale; the form's metadata
  checked by `MetadataRules` as an upload's is; everything escaped; the API's answers.

### 12.9 Reports on the files — **done (2.16.0)** (asked 2026-10-13)

**Done in 2.16.0**, with the advanced search - as planned below, with these decisions and findings:

* **Who sees what**: `REPORTS_PAGE`, a group of its own; every figure over the reader's folders, rows
  naming only what the reader may see; integrity (over the whole installation) for an unrestricted
  reader only. A page a report (`/reports/{slug}`), so that a view counts only what it shows.
* **Growth**: added and deleted each month from the rows and the history; what was stored at each
  month's end from `storage_snapshot` (V3.13), counted daily by `StorageSnapshotJob` - asked hourly,
  so a day the application was down is counted when it is back. The rate is drawn from the last 90
  days of those counts (least squares), or, until two weeks exist, from what arrived in the last six
  whole months; the projection needs `filemanagement.reports.capacity-gb`. "Bytes removed" cannot be
  told from the history (a deleted file is recorded with its latest size), so deletions are counts.
* **Counts that cost a sort were rewritten**: a file count is `file_info`'s, a level of folders is
  summed per folder before it is rolled up, the months' bounds are cast once - each a factor of two
  to eight at a million revisions. Kinds count each kind's latest revisions; uploaders the files they
  began.
* **Measured** (`ReportScaleTest`, 250,000 files of four versions in a thousand folders, 300,000
  downloads): 0.2-1.3 s a report counted afresh, 1.3-2.1 s for versions, cold and duplicate files; a
  reader of half the archive no slower than an administrator once its scope is planned as wide. Each
  report is then kept five minutes (`cache-minutes`) for the same reader.
* **Exported**: each table as CSV - UTF-8 with a BOM, every cell quoted, numbers raw (bytes in bytes),
  Jalali dates and months in Latin digits, a name that begins as a formula never one.
* **Not built**: charts beyond a bar per row (no chart library is vendored; a download would be
  needed), and a report of the files' growth per person - the uploaders report answers it per period.

The plan, as written before it was built:

A page of reports (`/reports`) - what is stored, where, how fast it grows and what is used - so that
storage is planned before it runs out and the archive is understood without SQL by hand. Every
figure is read from what the application already records: `file_details` (size, kind, version,
`created_at`, `created_by`, `created_by_api_key_id`, `checksum_sha256`), the tree (`folder.path`,
`quota_bytes`), `file_download` (2.7.0), `file_history` (2.5.0), `file_content` (2.15.0).

**The reports**, each a table and, where it helps, a chart:

| Report | What it answers | From |
|---|---|---|
| **Totals** | files, revisions and bytes stored - every version, and the latest only (what deleting old versions would free) | `file_details` |
| **By top-level folder** | each folder below the root (a bucket): its files, bytes and share of the whole, and a level further down by a click | `folder.path`'s first segment |
| **Growth, month by month** | files and bytes added each month, removed each month (`FILE_DELETED`), the net; the last twelve months and a projection: at this rate, when the disk the operator states is full | `file_details.created_at`, `file_history`, `storage_snapshot` |
| **By kind** | each extension's files and bytes - which kinds fill the store | `file_extension` |
| **The largest** | the 50 largest files, and the folders holding the most bytes | `file_size` |
| **Versions** | bytes held by versions older than a file's latest; the files with the most versions | `version`, `last_version` |
| **Who uploads** | files and bytes by person and by API key, a month at a time - the integrations' share beside the people's | `created_by`, `created_by_api_key_id` |
| **Downloads** | downloads a month by channel (page, preview, public, share link, v1, v2, S3); the most downloaded files | `file_download` |
| **Cold files** | files never downloaded, or not for a year - with their bytes: candidates for archiving | `file_download`, `file_details` |
| **Duplicates** | the same bytes stored more than once (one checksum, several revisions) - and the bytes it costs | `checksum_sha256` |
| **Quotas** | each personal folder's use against its quota, the fullest first; those above 90% | `quota_bytes` |
| **Coverage** | metadata: the share of files and folders described, the folders still to describe; contents: the share read, OCR'd, failed (2.15.0) | `metadata`, `file_content` |
| **Integrity** | revisions without a checksum, writes left unsettled (`file_storage_write`) - what should be zero | `checksum_sha256`, `file_storage_write` |

**Decisions to take when it is built:**

* **Who sees what**: a permission of its own (`REPORTS_PAGE`, in a group of its own, not USER's). The
  figures are aggregates over the folders the person may read - the reader's grants in each query
  (`GrantedFolderPath`), as every list - so that a report never names a folder, a file or an uploader
  its reader could not see; an administrator, everything.
* **Growth needs history the tables do not keep**: `created_at` says when bytes arrived, not what was
  stored on a day after deletions. A **daily snapshot** (`storage_snapshot`: the day, each top-level
  folder, its files and bytes, every version and the latest) written by a nightly job makes the
  trend true from the day it starts; before it, the trend is reconstructed from `created_at` and
  `file_history`'s deletions, said so on the page.
* **Never slow**: each report one aggregate query, measured at a million revisions (as
  `LargeTreeTest` and the content search's scale tests measure theirs); the heavy ones (duplicates,
  cold files) from the snapshot or cached for a few minutes, never computed on each page view.
* **Exported**: each table as CSV (Excel opens it, UTF-8 with a BOM for Persian), the time range
  and the folder chosen kept in the link.
* **Dates as everywhere**: Jalali on the page, months as Jalali months, in `filemanagement.time-zone`.

### 12.7 An upload policy of a key's own — **done (2.16.0)**

**Done in 2.16.0**, as planned below: `upload_policy.api_key_id` (`V3.15`, one owner a policy, a key's
going with the key); `effectiveLimitsFor` asks the acting key's own first, the system-wide policy where
it has none - so every key stays as it was until it is given one; the key's create and edit pages carry
the role page's kind picker (shown with `UPLOAD_POLICY_PAGE`, saved with `SAVE_UPLOAD_POLICY` too - a
section posted without it is dropped); a policy that could not be kept is refused before the key is
written; a revoked key's replacement takes its policy; the list marks a key of its own policy.
`ApiKeyUploadPolicyTest` (v1, v2, S3, multipart - a key kept to its kinds and sizes, a key without one as
before), `ApiKeyUploadPolicyServiceTest`, `ApiKeyUploadPolicyPageTest`.

The plan, as written before it was built:

**Today every API key follows the system-wide upload policy** - the kinds and sizes of
`/settings/upload` - on v1, v2 and the S3 surface alike, multipart included
(`UploadPolicyService.effectiveLimitsFor`: a request with a key is given `globalLimits()`). Not its
creator's: a key made by an administrator, or by a person whose role has a policy of its own, uploads
what the system-wide policy allows and nothing else. So one integration cannot be kept to `pdf` and
`jpg` up to 10 MB while another sends spreadsheets: every key may send every kind the system allows.

What is asked: a key's page offers what a role's does - **the system-wide policy** (the default, and
what every existing key keeps, so nothing changes for it), or **a policy of its own**, the kinds ticked
from the catalogue and a size for each, bounded by the server's cap. Built as the role's is:

* the policy stored against the key, as `upload_policy` is against a role (`V3.x`); the system-wide
  policy where it has none;
* `effectiveLimitsFor` asks the acting key's own first - one enforcement point still, so v1, v2, S3
  and the multipart start (`S3MultipartService.maxBytesFor`) all follow it with no change of their own;
* the key's create and edit pages with the role page's kind picker; a change recorded in the action
  history; the key's page shows what it may upload;
* tests: a key kept to its kinds and sizes on each of the three APIs and on a multipart upload, a
  key without one on the system-wide policy, an existing key unchanged by the migration.

### 12.1 A page of locked sign-ins — **done (2.7.5)**

> **Delivered in 2.7.5**, as planned below. `SignInLockController` at `/settings/locked-sign-ins`
> over `SignInLockService`, which reads `LoginAttempts.current()` and fetches the accounts of a
> page of names in one statement (`UserRepository.findSignInAccounts`, with whether each holds
> ADMIN). `LoginAttempts` now keeps per name the latest five distinct addresses - taken from the
> request's `WebAuthenticationDetails`, so the client's behind the proxy - and counts apart the
> attempts its lock refused (`refused`), which never lengthen it. Fifty names a page, the latest
> failure first, never counted. A name no account has is listed and its unlock recorded against
> entity id 0. The unlock is recorded in `action_history` (`UNLOCK SIGN-IN`, with the failures and
> the end of the lock) and logged; one on an account holding ADMIN goes through
> `UserService.requireAdministratorFor`. Tests: `LoginAttemptsTest` (addresses, refusals, what is
> current, unlock, a very long name) and `SignInLockPageTest` (the page and its addresses through
> the form and HTTP Basic, both permissions, ADMIN by ADMIN only, the records, expiry, paging, one
> statement a page) - each guard checked by removing it.

**Why.** Since 2.7.4 five wrong passwords lock a username for fifteen minutes (issue 105). Most
of the time waiting is the answer. Sometimes it is not: a person who must sign in now, an
integration (APEX) that locked its own account with an old password and is fixed, or a name
someone is locking on purpose. Today the only way to lift a lock early is to restart the
application - which forgets every count, everyone's.

**What.**

* `/settings/locked-sign-ins` - the usernames that are locked now, and those with failures counted
  against them: the name, whether an account has it, the failures, the time of the last one, when
  the lock ends, and **the address the attempts came from** (`LoginAttempts` keeps the last few
  addresses per name from then on - the client's, as the download records take it, from
  `X-Forwarded-For` behind the proxy). Newest first; a slice, never a count. A name nobody has is
  listed too: it is how a guessing attack shows itself.
* **Unlock** - one name at a time: its count and its lock forgotten at once. Recorded in
  `action_history` (`UNLOCK SIGN-IN`, the name) and logged, by whom.
* Two permissions, each in exactly one `PermissionGroup`: `LOCKED_SIGN_INS_PAGE` to see,
  `UNLOCK_SIGN_IN` to unlock; ADMIN holds both by itself. **Unlocking an account that holds ADMIN
  asks ADMIN** (`UserService.requireAdministratorFor`, issue 91): otherwise the page would be a way
  round the lock on the accounts it matters most for.
* The page shows what is in memory - this instance's counts since its start. That is said on the
  page; a restart empties it, as it lifts every lock.

**Not in it.** No permanent lock, and no lock by address: both turn a lock into a way to keep
people out for good. An administrator who wants an account kept out disables it (issue 91's page).

**Tests.** A lock appears on the page with its name, failures, end and address; unlock lifts it and
the right password then signs in at once; the page and the button behind their permissions; an
account holding ADMIN unlocked only by ADMIN; the unlock recorded; the page a fixed number of
statements.

### 12.2 Metadata of a file, as JSON — **done (2.13.0)**, the template per folder left optional

> **Built in 2.13.0** (2026-10-07), as written below, with these decisions taken:
>
> * **A new version without metadata**: through v1 and the pages it takes the file's current
>   document (its newest revision's); through the S3 surface it has none, as in S3.
> * **A file's metadata set later** (`PUT file-info/{id}/metadata`, the file page) goes to every
>   format of its newest version, so they never disagree; one revision's has an endpoint and a page
>   of its own. Older versions keep what they were filed with.
> * **Every write may be conditioned** - asked for with the build: `If-None-Match: *` sets a
>   document only where there is none (an integration filling in what is missing never overwrites a
>   person's), `If-Match` only over the one read; both a `412` otherwise. The pages' forms carry the
>   tag they were opened on, so two people do not overwrite each other either.
> * **The history keeps both documents** in `file_history.metadata_before` / `metadata_after`
>   (V3.10) - `detail` could not hold 16 KB; a folder's in `folder_metadata_change`.
> * **S3**: `x-amz-meta-*` with a value beyond ASCII in RFC 2047, as S3 requires (the SDKs cannot send
>   it raw, and the request firewall refuses UTF-8 in a header); S3's 2 KB as `MetadataTooLarge`;
>   `x-fm-metadata` for a whole document; `x-amz-missing-meta` on an answer that leaves keys out.
> * **Search** on v1: `files/search?metadata=&folderMetadata=` (a folder's document holding, any
>   folder above the file) and `folders/search`, through the GIN indexes and `ix_folder_path`, the
>   reader's grants in the query. On the "all files" page: still later.
> * **The queue** (12.3): a folder's children without metadata, newest first, off a partial index -
>   on the web and as `folders/{id}/undescribed`. Without the template (step 5), the explorer marks
>   nothing: a folder is not known to need one.
>
> * **Found by the review before the release, each with its test**: a search by a folder's document
>   answered a reader of the files below it who may not read the folder itself (an oracle for its
>   values - the folder must be readable too); two conditioned writers at once could both pass (the
>   row is now read under a lock first); a number such as `1e999999999` passed the size limit and
>   would be a billion digits written out (refused past 1000 characters); hundreds of short keys made
>   more `x-amz-meta-*` headers than a client takes (50 at most now); a search's document reached the
>   request log in the query string (masked as `metadata=***`); and a tag taken of the stored text
>   differed between the text sent and `jsonb`'s (taken of a canonical form now).
>
> Tested: `MetadataRulesTest` (every rule at its limit), `MetadataConcurrencyTest`, `FileMetadataServiceTest`,
> `FolderMetadataServiceTest`, `MetadataSearchTest` (the plans included), `MetadataApiTest`,
> `S3MetadataTest`, `MetadataPagesTest`.

**Why.** An integration knows things about a document that the file does not say and the folder
does not hold: the ERP's attachment id, the contract's number, the party's code and name, the
document's date - and not the same things for every document. They should arrive with the upload,
stay with the file, be visible, and be searchable: "every attachment of contract C-5678", wherever it
was filed. A fixed column per field cannot serve fields that differ from one sender to the next.

**The decision: a `jsonb` document on each revision.**

```sql
-- V3.x
ALTER TABLE file_details ADD COLUMN metadata jsonb;
CREATE INDEX ix_file_details_metadata ON file_details USING gin (metadata jsonb_path_ops);
```

* **`jsonb`** - any keys per file, no schema change for a new field, stored parsed (not as text), and
  queried by containment (`metadata @> '{"contractNo":"C-5678"}'`) through the GIN index, fast over
  millions of rows. PostgreSQL only, which this application has been since 2.1.0.
* **On the revision (`file_details`), not the file (`file_info`)** - as S3 keeps user metadata per
  object version, and because a version's metadata can differ from the one before it ("signed",
  "amended"). The file's current metadata is its latest revision's; the file page shows it, each
  revision in the list shows its own.
* **A new version without metadata** - proposed, to confirm when it is built: through v1 and the
  pages it **inherits** the latest revision's (what a person filing the next version expects); through
  the S3 surface it is **empty**, as S3 does (what an S3 client expects). Sent metadata always
  replaces, never merges.

**What is accepted** - checked before anything is stored, the upload refused whole otherwise (`400`,
the detail saying which rule; on the S3 surface `InvalidArgument`):

| Rule | Limit | Setting |
|---|---|---|
| a JSON **object** at the top - not an array, a string or a number | - | - |
| size, as UTF-8 | 16 KB | `filemanagement.metadata.max-bytes` |
| nesting | 5 levels | `filemanagement.metadata.max-depth` |
| a key | 1-100 characters, no control characters | - |
| values | any JSON: strings, numbers, booleans, null, arrays, objects | - |

**Sending it.**

* **API v1** - one more, optional, multipart field on the upload; a client that does not send it is
  unaffected (APEX):

  ```
  POST /api/v1/files
  multipartFile = <the file>
  description   = ...
  folderId      = 123
  metadata      = {"entity":"contract","contractNo":"C-5678","party":{"code":"P-1234","name":"..."},"attachmentId":99812}
  ```

  The upload's answer, the file's and revision's JSON, and the search's results carry `metadata`.
  Documented in `docs/api-v1.md` as an addition, the contract otherwise unchanged.
* **The S3 surface (9.10)** - S3's user metadata is flat strings: each `x-amz-meta-{name}` header is
  one key, `x-amz-meta-contract-no: C-5678` → `{"contract-no": "C-5678"}`; a non-ASCII value is
  percent-encoded UTF-8, as S3 clients send it; S3 caps the whole at 2 KB. For nested JSON, one
  header that is not S3's: `x-fm-metadata` with the document base64-encoded. `GET` and `HEAD` answer
  the flat keys as `x-amz-meta-*`, so S3 tools see them. Built with 9.10's step 4.
* **The pages** - an optional "metadata (JSON)" field on the upload form, validated as above.

**Seeing and changing it.**

* **The file page** shows the current metadata as a table (nested values indented), and each
  revision's on its row; values escaped like every value on the page.
* **Editing** - the whole document of one revision replaced - on the file page and through
  `PUT /api/v1/files/file-details/{externalId}/metadata`, behind a permission of its own
  (`EDIT_FILE_METADATA`, in the file-write group, ADMIN holding it by itself) and `WRITE` on the
  file's folder. The bytes of a revision never change; its metadata may.
* **Every change is a file-history event**, `METADATA_CHANGED` (2.5.0's `file_history`), with the
  document before and after in its detail, who, when and with which API key; the upload's own
  metadata is part of `FILE_UPLOADED` / `VERSION_ADDED`.
* **Never logged.** Metadata can hold personal data - a national code, a name. A log line says how
  many keys and how many bytes, never a value; an error says which rule, never the content.
* **Read like the file**: whoever may open the file sees its metadata, through the same folder
  access; nothing about metadata widens or narrows that.

**Searching by it** - the reason to have it:

* `GET /api/v1/files/search?metadata={"contractNo":"C-5678"}` - containment (`@>`), so any part of the
  document can be asked for, nested parts included; through the GIN index; paged as every list is
  (a slice, never a count); only files in folders the key or person may read. A case in
  `SearchIndexTest` that it is planned on the index.
* Later, on the "all files" page: a filter by a key and a value.

**A template per folder** - done 2026-12-26 as forms on folder classes rather than JSON Schema
([13.26](#1326-metadata-with-a-form-and-what-the-search-by-it-still-needs--first-part-done-2026-12-26)). As it was proposed: where documents must carry certain fields - every
contract attachment its `contractNo` and `partyCode` - a JSON Schema attached to a folder and
inherited below it, an upload whose metadata does not satisfy it refused with the schema's message.
The same `jsonb` and validation are what Phase 8's forms need, so it is built once, there or here,
whichever comes first.

**The steps**

| # | What | Size |
|---|---|---|
| 1 | The migration (the column, the GIN index); the `metadata` field on v1's upload and in its answers; the validation and its limits | 1-2 days |
| 2 | The file page's table, the edit and its permission, `METADATA_CHANGED` in the history | 1-2 days |
| 3 | Search by metadata on v1, index-served, scoped by folder access | 1 day |
| 4 | `x-amz-meta-*` and `x-fm-metadata` on the S3 surface | with 9.10's step 4 |
| 5 | (optional) A JSON Schema per folder | 2-3 days, with Phase 8 |

**Tests.** Every limit (an array, 16 KB + 1, depth 6, a long key) refused and nothing stored; a
version inheriting through v1 and not through S3; the history event with both documents; a value never
in the log; a search found through the index, scoped by folder access, paged; the S3 headers both
ways, a Persian value included.

### 12.3 Metadata of a folder, as JSON, completed on the web — **done (2.13.0)**, the template left optional

> Asked for on 2026-10-05, with the S3 surface: **a folder may carry a JSON document of its own -
> what a person knows about it that its name does not say - and it is filled in by a person on the
> web**. The ERP workflow of 9.10.13 is the case: its upload creates `ERP/P-1234/` the first time a
> person's document arrives, and someone then records on the folder who P-1234 is (name, national
> code, the contract's dates, ...). The folder is made by a machine; its description by a person.

**The decision: `folder.metadata jsonb`, the same document as 12.2's** - a JSON object, the same
limits and the same validator (`filemanagement.metadata.*`), one code path for both. Not a table of
key/value rows, for 12.2's reasons. Not inherited by what is below the folder, and not copied onto
the files in it: a search that wants "the files of the folder whose `nationalCode` is X" finds the
folder, then its files (below).

**Completing it on the web.**

* The folder's page shows the document as a table of keys and values, Persian values as they were
  typed, and an "edit" that opens the same rows as a form: a key, a value, add a row, remove one; a
  JSON view for the nested or the typed (a number, a boolean, a list), checked before it is saved.
* **Who may**: a permission of its own, `EDIT_FOLDER_METADATA`, in the folders group, **and** `WRITE`
  on the folder (`FolderAccessService.requireWriteAccess`) - the same pair 12.2 asks for a file. A
  `USER_HOME` folder's by its user and the administrators only; `ROOT` and `PROFILES` take none.
* **What is still to be completed**: a folder created by an upload (9.10.6) starts with none, and the
  explorer marks a folder without one where its parent asks for one (below); a page lists them, newest
  first, scoped by folder access - the queue of what the ERP's uploads left for a person to describe.
* Every change recorded: `action_history` with the folder's id, `FOLDER_METADATA_CHANGED`, the
  document before and after in the record - never in the log (12.2's rule: metadata may be personal).

**A template, optional.** A folder may name the fields its child folders are to carry - a JSON Schema
on `ERP` saying each person's folder has a `fullName` and a `nationalCode` - and the form then offers
those fields, refuses a document that does not satisfy it, and the queue above lists the children that
do not yet. The same schema machinery as 12.2's template and Phase 8's forms, built once.

**Through the APIs.** Read on v1's folder answers and as `x-fm-folder-metadata` nowhere yet - S3 has no
folder objects to carry it; set by a machine only if a later need says so (a `PUT` of `key/` with
`x-amz-meta-*`, behind the key's **may create folders**). The web is where it is written.

**Searching by it**: containment (`@>`) on a GIN index of `folder.metadata`, within the folders the
reader may open; "files of the folders matching" a `UNION` of their ids into the file search, as 2.2.0's
search does for its other sources (`SearchIndexTest` gains its cases).

**The steps**

| # | What | Size |
|---|---|---|
| 1 | The migration (`folder.metadata`, its GIN index); 12.2's validator shared | with 12.2's step 1 |
| 2 | The folder page's table and form, the permission, the history | 1-2 days |
| 3 | The queue of folders to complete; the marker in the explorer | 1 day |
| 4 | Search by folder metadata | 1 day |
| 5 | (optional) A template per folder for its children | with 12.2's step 5 |

**Tests.** The limits refused and nothing stored; editing refused without the permission, without
`WRITE`, on `ROOT`, `PROFILES` and another user's home; the history event with both documents and no
value in the log; a folder created through the S3 surface listed in the queue until it is completed; a
search scoped by folder access, through the index.

### 12.4 A folder of thousands of folders — **done (2.11.0)**

> **Built 2026-10-06 (2.11.0)**, as planned below, and measured on 20,000 children of one folder and
> 100,000 folders in all (`LargeTreeTest`, each listing pinned to its number of statements):
>
> | Listing | Before | Now |
> |---|---|---|
> | the explorer's level | 20,001 rows, 1,315 ms | a page of 100 and the total, 58 ms, 8 statements |
> | the tree page's level | 20,001 nodes, 574 ms | a page of 100 nodes, 48 ms, 7 statements |
> | the access tree of the role and key pages | 100,005 rows, 1,211 ms | the top, the grants and the way to them, 33 ms, 5 statements |
> | the file list, the searches, history, downloads, share links - for a reader granted the wide folder | **a 500**: more than 65,535 bind parameters ([issue 114](issues.md#114-a-list-filtered-by-folder-access-sent-every-readable-folder-as-a-parameter--s1)) | 22 to 75 ms, 4 to 9 statements |
>
> * **`FolderLevelService`** reads a level a page at a time - `uq_folder_sibling_name`'s order, a
>   filter on the folded name and label, the page that holds a given child ("around") - with folder
>   access in the query (`FolderAccess.visibleChildIdsUnder`: every child of a readable folder, only
>   the ones on the way to a grant otherwise). The explorer, the tree page and the folder chooser use
>   it: `/resource/folders/children` takes `folderPage`, `folderSize`, `filter` and `folderAround` and
>   answers `folderPage` and `filter`; `/resource/files/tree/children` answers a page of the level,
>   folders then files (`TreeLevelDTO`), `page`, `size` and `filter` asked.
> * **The access tree** (`FolderGrantTreeService`, `/resource/folder-grants/children` and `/search`,
>   `REST_GET_FOLDER_GRANT_TREE` or either page's own permission) renders the root, the top level,
>   every granted folder and the folders above each; the rest opens a level at a time ("N more
>   folders") or is found by name. Rows are hidden, never removed, so the form still posts the
>   complete selection - tested end to end in a browser on 40,000 folders: grants loaded, closed,
>   searched, saved, exactly what was chosen and nothing else.
> * **Folder access in SQL for every filtered list** (`GrantedFolderPath`, `FolderReadScope`) -
>   issue 114, found by this step's measurement.
> * The explorer's delete buttons are chosen by the folder's totals, and hidden while it is filtered;
>   "expand all" on the tree page stops at 2,000 rows and says so.
> * **Not done, as planned**: a grouping by first letters (not needed with the filter), and
>   `folder.child_count` (a grouped count over a page is 2 statements).


> Raised 2026-10-05: **one folder may hold thousands of folders** - the ERP workflow (9.10.13) makes
> one under `ERP` per person or company, and there are thousands of them, each with its own
> sub-folders. How such a level is shown, and how fast, has to be designed, not left to grow.
> The defect as it stands today is [issue 112](issues.md#112-every-listing-of-folders-reads-a-whole-level-or-the-whole-tree--s2).

**Where it bites today** (2.9.0) - files are paged everywhere (`PageRequests`), **folders nowhere**:

| Where | What it does with a level of N folders |
|---|---|
| the explorer (`FolderContentService.childFoldersOf`) | loads all N, filters them by folder access in Java, counts what is under each with an `IN` of N ids, renders N rows |
| the tree page (`FileTreeService.folderNodes`) | the same, sorted in Java, sent as one JSON array |
| the folder-access tree of the role page and the API key page (`RoleService.getFolderTree`) | **the whole tree** (`findAllByOrderByPathAsc`), one `<select>` per folder - tens of thousands of controls in one form |
| folder pickers (upload, move), the S3 surface's `ListObjectsV2` (9.10, issue 109) | to be checked when this is built; the same rule applies - the S3 listing **holds it since 2.12.0**: a level's folders off `ix_folder_parent_key_path`, a page at a time (`S3ListingScaleTest`, 20,000 children) |

The queries themselves hold up - `uq_folder_sibling_name` (`parent_id`, `upper(name)`) serves a
level in name order, and an `IN` of 40,000 ids runs (2.7.4's review). What does not is loading,
filtering and rendering all of a level on every visit, and a form of the whole tree.

**The decisions:**

1. **A level of folders is paged in SQL, like files**: ordered by `upper(name), id`, a page through
   `PageRequests` (100 by default), with the level's total shown ("2,431 پوشه"). Folder access moves
   into the query - a folder is listed if its path is under a granted path or above one - so a page
   is a page of what the reader may see, not a page filtered afterwards to fewer rows. The counts
   (folders and files under each) are taken for the page's ids only.
2. **A filter within the level**: a box above the list that narrows it by name, served by the folded
   `search_name` and its trigram index restricted to `parent_id` (CLAUDE.md's search rules, a case in
   `SearchIndexTest`) - at thousands, finding `P-1234` is typed, not scrolled.
3. **The explorer shows the folders and the files of a level as two paged lists**, folders first; a
   level with no folders, or with a few, looks as it does now.
4. **The tree page loads a level a page at a time**: "show more" at the end of a long level, and the
   filter of 2; never the whole level in one array.
5. **The folder-access tree becomes lazy**: the top levels, every folder that holds a grant and its
   ancestors open, the rest expanded on demand (the tree page's endpoint), and a search to find a
   folder to grant. **Saving must never drop a grant it did not show** - the form posts the grants it
   changed against the ones it loaded, not "every select on the page"; a test grants under a folder
   that was never expanded and checks the grant survives a save.
6. **Pickers search instead of listing**: choosing a target folder (upload, move) is a search by name
   within folder access, a page of results.
7. **Measured, not assumed**: a generated tree - 20,000 folders under one parent, 100,000 in all -
   in the test database; the first page of that level, the tree page's level and the grant form
   each within a fixed number of statements (`ListQueryCountTest`) and timed against the development
   database before and after.

**Not decided yet**: whether a level that large is also given a grouping by the first characters
of the name (A-C, D-F, ...) for browsing without a term - decided after 1-4 are in use; and whether
`folder.child_count` is kept as a column (not needed while a grouped count over an index is fast).

**The steps**

| # | What | Size |
|---|---|---|
| 1 | The generated tree and the measurements; the statement-count tests, failing | 0.5 day |
| 2 | Child folders paged in SQL with folder access in the query; counts per page; the explorer's two lists and its filter | 2 days |
| 3 | The tree page paged by level, with "show more" and the filter | 1 day |
| 4 | The lazy folder-access tree, saving only what changed | 1-2 days |
| 5 | The pickers as searches; `ListObjectsV2` on the same query (with 9.10's `key_path`) | with 9.10's listing - the listing **done in 2.12.0**, the pickers not yet |

**Tests.** Each listing at 20,000 children: constant statements, a page of the reader's visible
folders only (a grant deep in the tree shows its ancestors, nothing beside them), pages that neither
repeat nor skip under equal names of different case; the filter through its index; the grant form
keeping grants it never displayed.

### 12.5 Storage keys that say nothing: new revisions — **done (2.10.0)**

> **Built 2026-10-06 (2.10.0)**, as decided below with one change: the key keeps the old depth,
> `files/{shard}/{file id}/rev/v{n}/{revision external id}.{ext}` - a constant `rev` where the title
> stood. Releases up to 2.9.0 read a file's directory as the third parent of a key; one segment
> shorter, that parent is the shard, and a whole-file delete in a release **rolled back to** would
> remove a thousand files. At this depth every release reads every key right, and a rollback to
> 2.9.0 is safe. `StorageLayout.keyFor` writes the key; `fileDirectoryOf` and `versionDirectoryOf`
> read a file's and a version's directory off a key **by its shape** (four layouts, each pinned in
> `StorageLayoutTest`), refusing a key of no known shape, one under another file's id, in the wrong
> shard, with an id spelled `0123`, or with an empty or relative segment - before any row is removed.
> A new revision of an older file is written in the new layout under its id directory, and the
> whole-file delete removes every directory its revisions' keys name. The existing revisions keep
> their keys until 12.6.


> Decided 2026-10-05 ([issue 113](issues.md#113-a-revisions-storage-key-carries-its-title--s2)): the
> key a revision's bytes are stored under - on the disk and in a bucket alike - **names nothing a
> person wrote**. Today the directory is the file's id (`files/s001/1582/`, 1.5.0) but the last two
> segments are its title, twice: `files/s001/1582/(لیست اشخاص) 1404-1405/v1/(لیست اشخاص) 1404-1405.xlsx`.

**Why** - the title in the key:

* **is read by whoever reads the storage or a backup of it**, without the database - the names of
  people, companies and contracts the ERP workflow (9.10.13) files here, in every nightly copy;
* **goes stale by design**: a rename never moves bytes (7.1), so the key keeps a title the file no
  longer has, and misleads whoever reads it;
* **brings the filesystem's and the tools' limits into the application's names**: 255 bytes per
  segment on Linux (a Persian letter is two), Windows' path length, the zero-width non-joiner, two
  Unicode forms of one letter, spaces and brackets through `tar`, `rclone` and backup scripts.

**Not a hash of the content either.** Content addressing would share one object between equal files,
and a delete would then need reference counting the whole-file delete, `StorageSweeper` and the
storage copy do not have; the hash is known only once the upload is whole (a write elsewhere, then a
move - on S3 a copy); and the gain on documents, rarely byte-identical, is small. The integrity it
would give is `file_details.checksum_sha256`, which every revision already has.

**The decision**: a new revision's key is

```
files/{shard}/{file id}/rev/v{n}/{revision external id}.{ext}
```

`files/s001/1582/rev/v1/6a6d244c-2d97-463a-b7dd-73546b1409ae.xlsx` (`rev` added when it was built -
the status above says why) - the extension kept (it tells an
operator what the object is, and says nothing of whom), the title nowhere. `StorageLayout` writes it,
as it writes the directory today; nothing else spells it.

* **The extension, in lower case.** Kept because an object restored from a backup then opens by
  itself, a storage with its database lost still holds documents that can be opened, and backup
  rules, size reports and object browsers go by it; the application never reads it - the content
  type and the download's name come from the row. It costs nothing: "this is a PDF" names no one;
  only a catalogued kind is uploaded (1-16 letters or digits, nothing a browser would run), and its
  bytes were checked against it. **Lower case** (`.pdf`, never `.PDF`): today the extension is taken
  as typed (`FileService.getFileExtension`), so one store would hold both spellings; the download's
  name keeps whatever the person typed - only the key is normalised.
* **The revision's external id, not its number.** `v1/4821.pdf` would be shorter, but numbers come
  back: a database restored from an older backup hands out again the ids used after that backup,
  whose bytes are still in the store, and since a write never overwrites, the new upload would be
  refused as a duplicate (ids were reused once already, issue 98). An external id is never handed out
  twice; a file-id directory used again only holds two names that cannot collide.

**What a client sees does not change** - a name is the database's, never the key's: a download is
named from `file_details.file_name`; the S3 surface resolves `bucket/key` through the folder tree and
the folded title (9.10); v1 through the ids. A storage key was never read to find a file, and is not
now: an integration uploads `N8N/(لیست اشخاص) 1404-1405.xlsx` and downloads it by that key, whatever
the bytes are stored under.

**The trap, and the change it forces**: `FileService.directoryOf` finds a file's directory as the
**third parent of a revision's key** - right for `{dir}/{title}/v{n}/{name.ext}`; for the shorter key
above it is **the shard** (`files/s001`), and a whole-file delete would remove a thousand files'
directory. So, with the new key and before it:

1. a file's directory is `StorageLayout`'s to say, from the shape it recognises (each layout the
   application ever wrote: the folder-named one before 1.4.0, 1.4.0's flat ids, the sharded one with
   titles, this one) - no counting of parents anywhere;
2. `deleteDirectory` on an id-based address is refused unless it is exactly `files/{shard}/{id}` of
   that file - a guard in the one place that deletes a tree of bytes, tested with a key of each shape;
3. **a new revision of an older file is written under its id directory in the new shape**, whatever
   its first revision's layout - so one file may hold revisions of two shapes, and the whole-file
   delete removes the id directory **and** each revision's own key (a no-op where the directory
   already took it); the version delete removes the key, and its version directory once empty.

`StorageSweeper` and the storage copy read keys from rows and are unchanged; the S3 backend stores
under the same key (4.1). No migration: every row keeps the key its bytes were written under.

**Tests**: the key of a new file and of a new version holds no part of the title (a Persian one with
brackets and spaces); a rename changes no key; a whole-file delete of a file of each layout, and of
one with revisions of two shapes, leaves nothing of it and every neighbour in its shard; the guard
refuses a shard and another file's directory; both backends.

### 12.6 The existing revisions re-keyed — at the move to the object store

> **Decided 2026-10-06**, replacing the plan of a tool of its own on the disk: the revisions stored
> before 2.10.0 **keep their keys until the files move to the object store** (4.7), and are re-keyed
> then, by the storage copy - the one moment every byte is read, verified and written anyway. Until
> then they keep their title - or, before 1.4.0, the names of their folders - in their path, in every
> backup; every revision written since 2.10.0 has none (12.5).

**Why not now, on the disk**: moving bytes is the most dangerous thing this application does - the
row and the file cannot change in one transaction, and a stop between the two leaves a row naming
bytes that are not there. A tool of its own would need the storage copy's whole discipline (verify
before a row changes, resume, report, reverse) to move every file once on the disk, and the move to
the object store would move them all again; the next incremental backup would see every file as new,
twice. Done once, at the move, it costs nothing more than the move.

**How, when the move is built** (4.4 and 4.7, with `docs/storage-copy.md` changed with it):

1. **The new key is computed, not stored**: `StorageLayout.keyFor(file id, version, revision external
   id, extension)` from the row - deterministic, so the copy, which reads the database and never writes
   it, knows where each revision goes and a rerun computes the same.
2. **The copy writes each revision at its new key** in the bucket, verified against `checksum_sha256`
   as today; a revision already in the new layout is copied to the key it has.
3. **The switch rewrites the rows in the window**: one migration adds `file_details.legacy_storage_key`;
   one statement, in the cut-over's window and the backend switch's transaction, sets it to the old key
   and `storage_key` to the new one for every revision not yet in the new layout - after the copy's
   `verify` has passed for every one. A revision the copy refused (missing bytes, a checksum that does
   not match) keeps its old key, and is reported, as the copy reports it today.
4. **The way back** is the old backend with `storage_key` restored from `legacy_storage_key` - the
   directory is not touched by any of this.
5. Afterwards `StorageLayout` recognises the older shapes only for `legacy_storage_key`, and their code
   paths go once a release has run without one.

**If the move is not made, and the disk is to lose the titles anyway**, this becomes a tool of its own
after all, with the discipline above (copy, verify, row, delete; resumable; a dry run; a CSV; a
reverse) - written then, not now.

**Tests, with the move**: every layout re-keyed through the copy and every object read back at its new
key; the copy's rerun computes the same keys; a refused revision keeps its key; the switch and its
reverse restore every key; downloads, the history and the S3 surface the same before and after.

---

## Phase 13 — Before IMS: what a store of documents is expected to have (assessed 2026-10-15)

An assessment, asked before Phase 8 is begun, of what this application lacks that a document store in
daily use is expected to have - from what is in the code today and from what systems of its kind are
usually asked for once they hold an organisation's records. Nothing here is decided; each step is sized
to ship on its own, and the order below is a proposal. Three of them (13.3, 13.4, 13.5) are what Phase 8
needs underneath it, and are cheaper built first than inside it.

| Step | What | Why now | Schema | Size |
|---|---|---|---|---|
| 13.1 | **A recycle bin**: a delete hides, a restore brings back, a purge after N days removes the bytes | today a delete removes the bytes at once; a wrong click is a restore from the backup | a deletion record (below) | 5-8 days |
| 13.2 | **A backup proven by a restore**, and a periodic check of every revision against its SHA-256 — **scrubber written** (`V3.24`, off by default in `application.properties`, manual trigger + report on `/reports/integrity`) | a backup never restored is a hope; a silent corruption is found only when the file is wanted | `storage_integrity_run`, `storage_integrity_finding` (`V3.24`) | 2-3 days, with Phase 4 |
| 13.3 | **Notifications**: an inbox in the application, e-mail optional | a workflow without "this waits for you" does not move (Phase 8) | `notification` | 4-6 days |
| 13.4 | **Check-out**: a file taken for editing by one person, a new version refused to the others until it is returned — **written** (`V3.25`, auto-expiring locks, sweeper, `CHECK_OUT_FILE`, `FORCE_UNLOCK_FILE`) | two people uploading the next version at once each overwrite the other's work; controlled documents require it | `file_info.checked_out_by/_at/_expires_at`, `lock_token`, `lock_reason` (`V3.25`) | 2-3 days |
| 13.5 | **Retention and legal hold**: a document type kept N years and not deletable before; a hold that stops any delete; a disposal list when the time is up — **done** (`V3.37`, below) | ISO 9001 §7.5 / ISO 27001 records; personal data not kept longer than needed | `retention_rule`, `legal_hold` | 5-7 days |
| 13.6 | **A virus scan of every upload** (ClamAV), as the content reading runs: a queue, its own worker, nothing waiting on it; a file found infected quarantined and its download closed | files arrive from many people and from the ERP, and go out to everyone else | `file_scan` (one row a revision) | 4-5 days |
| 13.7 | **A report of who may reach what**: per folder, person, role and key - the verb and where it comes from; findings; a review signed off — **written** (`V3.30`, `/settings/access`, `ACCESS_REPORT_PAGE`, `ACCESS_REPORT_REVIEW`, privacy-safe Excel export) | every access review and audit asks it; today it is read off the role pages one by one | `access_review` (`V3.30`) | 4-5 days |
| 13.8 | **Monitoring**: metrics out (Micrometer → Prometheus or what the operators use) and alerts - the disk, the reading queue and Tika, the error rate, a failed backup — **done** (`V3.38`, below) | today a problem is seen when somebody opens a page | `system_alert` (`V3.38`) | 2-3 days |
| 13.9 | **Word, Excel and PowerPoint seen in the browser**: converted to PDF by LibreOffice (Gotenberg) in the background, kept beside the revision, shown by the PDF viewer already there | asked for; the one common kind still downloaded to be read | a derived object per revision | 5-7 days |
| 13.10 | **Two-factor sign-in** (TOTP) for the accounts signed in here rather than through Active Directory - `Admin` above all; and the rotation of the credentials still in the git history ([issue 11](issues.md#11-credentials-and-infrastructure-details-are-committed--s1)) | the accounts that can change everything have a password alone | `app_user.totp_secret` (encrypted) | 3-4 days |
| 13.11 | **Day-to-day**: several files uploaded at once, several downloaded as one ZIP (**a whole folder: done** 2026-12-26, on the explorer and [API v1](api-v1.md#a-folder-as-one-zip)), a warning at upload when the same bytes are already stored (the SHA-256 is there), "my recent files" and favourites | small things a person meets every day | `favourite` | 1-2 days each |
| 13.12 | **A watermark and "view only"** for confidential folders: the viewer's name and the time on a preview, the download closed | only when asked; most installations never need it | a folder setting | 3-4 days |
| 13.13 | **A search that forgives OCR's errors** (a letter misread: «مزابای» for «مزایای») - 11.4 / 11.6 | decided on production's failures once the backfill has read everything | none | measured first |
| 13.14 | **A password policy** for local accounts (below) — **written** (`V3.23`, min length, username & common-password check, password history, forced change on next sign-in, self-service `/account/change-password`) | any password is accepted today | `app_user.password_changed_at`, `must_change_password`, `user_password_history` (`V3.23`) | 1-2 days |
| 13.15 | **A recovery plan**: RPO and RTO agreed, a copy off the server, a restore rehearsed (below) | the backup is one half; knowing how long the way back takes is the other | none | with 13.2 |
| 13.16 | **The audit trail out** to the organisation's log system (below) | the records survive the server, and are read beside the network's | none | 2-3 days |
| 13.17 | **Encryption at rest**, the operators' (below) | a disk taken is a disk read | none | the operators' |
| 13.18 | **Webhooks**: a call to n8n or the ERP when a file is uploaded, deleted, restored or moved beneath a folder, as S3's event notifications (below) - **written in 2.19.0** | asked for: n8n lists folders over and over to find what changed | `webhook`, `webhook_delivery` (`V3.21`) | 4-6 days |
| 13.19 | **The folders as a drive in Windows Explorer** (WebDAV): browse, open, save as a new version, drag in and out, delete to the bin - as the person, with their access (below) - **written** | asked for; nothing to install on a computer | `V3.27` (`DAV` channel), `webdav/` filter + scratch store | 6-9 days |
| 13.20 | **Generic folder-to-webhook file push & per-file JSON response**: any file type (Excel, PDF, Word, etc.) uploaded into a watched folder is asynchronously posted as `multipart/form-data` to the configured webhook URL and the returned JSON response is saved directly on the file — **written** (`V3.30`, `/settings/folder-webhooks`, JSON viewer & Retry on file detail page) | asked for (2026-12-17); generalized to all file types with arbitrary JSON response storage | `folder_webhook_rule`, `file_webhook_response` (`V3.30`) | a day, then 3-4 + 2-3 days |
| 13.23 | **Other ways to sign in, chosen by configuration**: a one-time code (OTP) and/or the organisation's own sign-in (OIDC) (below) - asked 2026-12-22; **OTP done 2026-12-26**, OIDC not started | today a password is the only proof, the local one or Active Directory's | to be decided with it (below) | after its questions are answered |
| 13.24 | **The CSP header on every page** (below) - asked 2026-12-22, **to be looked into, not started** | only the inline file previews send one; a page has nothing behind its escaping if a script gets in | none | the review 1 day; the pages after it |
| 13.25 | **Who may see a file**: "who has access" on every folder and file; a file or a folder given to chosen people, roles or units, on the web, the drive, in the search and over API v1, in its real place — **done** (`V3.40`, `V3.41`, below) | a letter arrives for a few people, wherever it is filed; access was a folder's only | `access_share` | asked and built 2026-12-24 |
| 13.27 | **The S3 key on the file's page**: beside each revision's external id on `/files/file-info/{id}`, its bucket and S3 key, with a copy button (below) - asked 2026-12-31, **not started** | who sets up an S3 client, n8n or the ERP has to put the key together by hand from the folders' names | none | half a day |

**The proposed order**: 13.1 (the most risk removed for the least work), 13.2 with the rest of Phase 4,
then 13.3 and 13.4 (Phase 8 stands on them), 13.9 and 13.6 (both the queue-and-worker shape the
content reading already has), 13.7 and 13.8; then Phase 8 - controlled documents first, with 13.5 as
part of them. 13.10 - 13.13 as asked; 13.14 and 13.15 soon after 13.1 (small, and much risk removed for their
size); 13.16 and 13.17 with the operators; 13.18 once 2.18.0 is deployed - it sends the bin's events too. 13.19 with 13.4 (Office will not edit without a lock).
13.20's step 0 as soon as 2.19.0 is in production with webhooks switched on; its later steps after its pilot. **13.3 is
now built inside Phase 8's foundation (8.15)**, not before it, so that the inbox is written once for IMS and for the
rest of the application.

### 13.1 A recycle bin — written in 2.18.0 (2026-10-21; planned 2026-10-18)

**As built, where it differs from the plan below** (the plan is kept as it was agreed):

* **The bin is outside the tree** - a folder of no parent, id 0, path `/0/` - not a system folder under the root. A
  grant on the root, or a class grant of no scope, would have covered a bin under the root; outside it no grant can,
  and lists bounded by the root's path leave it out by themselves. The root is now found by `kind = 'ROOT'`.
* **Each deletion has a folder of its own in the bin** (its holder, named by a UUID), so that two deleted files or
  folders of one name never meet; a revision deleted alone is held by a file made in it.
* **The history keeps `FILE_DELETED` and `REVISION_DELETED`** for the move into the bin (the deletions report counts
  them as before), and adds `FILE_RESTORED`, `REVISION_RESTORED`, `FILE_PURGED`, `REVISION_PURGED`.
* **Share links are not revoked by a delete**: a link to a file in the bin answers nothing, and answers again once it
  is restored, if it has not expired - a revocation a restore could not undo would have been a loss.
* **A revision goes back to its own file only** - its bytes are stored under that file's id, which no other file may
  own - under its number, or as the file's next version when the number was taken meanwhile; a file purged takes the
  bin's revisions of it with it. "Restore a revision as a new file" is not offered.
* **An entry's origin path follows its folder** while that is in the tree (a move rewrites it), so who may restore
  it and the quotas that count it are those of where the folder is now.
* **Permissions**: `TRASH_PAGE` and `RESTORE_FROM_TRASH` (USER holds both), `PURGE_TRASH` (ADMIN). "Empty what is
  older than" offers 7 - 180 days, with a preview.
* **Not built yet**: the upload page's warning that a file of that name was deleted from the folder, and opening a
  folder's entry to restore one file of it alone.
* **Found at size** (`TrashScaleTest`, a bin of 100,000 beside a level of 20,000): a folder's delete recorded each
  file's history with a statement for each folder's title, and a restore - as any move - re-derived each file's tags
  with several statements a file; each statement flushed everything the transaction held, so 20,000 files took hours.
  The titles are now worked out a batch at a time (`FileHistoryService.titlesOf`) and the tags of a subtree from the
  folders and the group's tags read once (`TagMirrorService.retagFilesUnder`) - which a move of a large folder gains
  too.


**Today.** Every delete removes the rows and then the bytes: a file (`FileService.deleteCompleteFileById`), one
revision (`deleteFileDetails` - the last one takes the file with it), an empty folder (`FolderService.delete`), a
folder with everything in it (`FolderTreeDeleteService.deleteTree`). The file history keeps that it happened, nothing
to bring back. The only way back is the backup, and with it the loss of everything since.

**What it becomes.** A delete - by any of the ways below - puts what was deleted in **the bin**: gone from every
list, search, report, listing and API, for everybody, administrators included; its bytes, versions, metadata, history,
external ids and read text kept. It is **restored** from the bin - to where it was, or elsewhere - or **purged**: by
hand, or by itself after `filemanagement.trash.retention-days` (30). Only a purge removes bytes, and nothing comes back
after one.

#### Every way something is deleted, and what it becomes

| Way | Entry point | Becomes |
|---|---|---|
| Explorer / file page: delete a file | `FileResource.deleteFileInfo` → `deleteCompleteFileById` | a **file** entry |
| File page: delete a version or a format | `FileResource.deleteFileDetails` | a **revision** entry; the last revision of a file → a **file** entry |
| v1: delete a revision | `FileApi.deleteFileDetails(ById)` | as above |
| old v2: delete an object | `ObjectStoreApi.deleteObject` → `deleteFileDetails` | as above |
| S3: `DeleteObject` | `S3ObjectService.delete` | a **file** entry - as S3 answers a delete with a delete marker |
| S3: `DeleteObject?versionId=` | `S3ObjectService.delete(…, versionId)` | a **revision** entry |
| S3: `DeleteObjects` | `S3Controller.deleteObjects` | one entry per key, each as above |
| Explorer / S3 `key/`: delete an empty folder | `FolderService.delete` | a **folder** entry (it keeps its metadata, class, grants and settings) |
| Explorer: delete a folder with everything | `FolderTreeDeleteService.deleteTree` | **one folder entry for the whole tree** - restored as one |

Nothing else deletes a file. A user's personal folder, `Profiles` and the root are deleted by nobody, as now.

#### The model: a bin folder, and a record of each deletion - not a flag on every row

A `deleted_at` on `file_info` would have to be remembered in every query that reads files - lists, explorer, both
searches, the reports, the S3 listing, v1, v2, quotas, the public page, share links - and one forgotten is a deleted
file shown, or downloaded. Instead:

* **One system folder, `TRASH`** (a new `FolderKind`, made by the migration under the root, like `Profiles`): what is
  deleted is **moved** into it - a file into it, a folder (with its subtree) under it. It is a system folder: not
  renamed, moved, deleted, classed, granted, listed or chosen as a destination; nothing is uploaded to it.
* **A record of each deletion** - `trash_entry`:

  ```sql
  trash_entry (id, kind 'FILE' | 'REVISION' | 'FOLDER',
               file_info_id, file_details_id, folder_id,          -- what is in the bin; one set, as kind says
               origin_folder_id, origin_path, origin_title,       -- where it was: the folder's id (it may go),
                                                                  --   its path and readable trail at the time
               original_name,                                     -- the name it had there
               deleted_at, deleted_by, deleted_by_api_key, purge_after,
               bytes, files)                                      -- what it holds, for the page and the quotas
  ```

* **A revision deleted alone** cannot be moved by moving its file. It is moved to **a holder**: a file of its own in the
  bin (`file_details.file_info_id` changed to it), named by the entry's id, keeping the revision's external id, read
  text and metadata. While a file has a revision in the bin, its version numbers do not come back down
  (`lastVersion` is the greatest of its own and its binned revisions'), so a restored revision's number is never taken.
* **Why this shape**: a restricted reader never reaches the bin - **no grant covers anything under `TRASH`**
  (`GrantedFolderPath` drops a grant row whose folder or scope lies there; `findGrantsThroughRoles` too) - so every
  list filtered by access leaves it out with no change of its own. What still has to say it is the **unrestricted**
  reader's query (an administrator, or enforcement off): one condition, the bin's path prefix excluded, in each,
  enumerated below and each tested.

#### Where the bin must be left out - the full list

| Surface | Where | How |
|---|---|---|
| Grants of every kind | `GrantedFolderPath.SQL` (four branches), `FolderRepository.findGrantsDirectly/ThroughRoles/OfApiKey` | a grant whose folder (or scope) lies under `TRASH` covers nothing; a class expansion skips folders under it |
| Unrestricted native SQL | `ReadScopeSql.readable` / `visible` (reports, content search, metadata search, folder search, S3 listing, folder reading) | `TRUE` becomes `alias.path NOT LIKE '<trash path>%'` - a literal, the bin's path known at start |
| Unrestricted JPQL lists | `FileInfoRepository` (5), `FileShareLinkRepository`, `ReadableFolders` | the same condition beside `:unrestricted` |
| Explorer levels and tree | `FolderLevelService`, `FileTreeService`, `FolderContentService` | the root's level never lists `TRASH` |
| A file or folder asked for by id | file page, both downloads, v1 by external id, S3 `GET`/`HEAD`, a folder's page | in the bin: answered as not found (404) - the same as a file the reader may not read, so a deletion tells an integration nothing more |
| Public files | the public page and download | a public file in the bin is not shown or served |
| Share links | `ShareLinkService` | revoked at the delete, recorded as such; not revived by a restore |
| Content search | its queue and results | the text is kept (a restore needs no reading again) but never answered - the scope leaves the bin out; the worker skips revisions in the bin |
| Reports, storage snapshot | `ReportRepository`, `StorageSnapshotJob` | the bin is no top-level folder of a report; the totals report adds "in the bin" (files, bytes) |
| Metadata queue, chooser, grant trees | undescribed folders, the search's folder chooser, the role and key grant trees, the move destinations | the bin offered nowhere |

#### Restoring

* **Who**: whoever may write in the folder it came from - as access stands now, folder grants and class grants alike,
  and whoever holds `ADMIN`. The bin page lists exactly those entries.
* **To where it was**, by default: the origin folder, under the original name, the entry's own version numbers and
  external ids. Recorded `FILE_RESTORED` (or a folder's), with who and from which entry.
* **When that cannot be**, the restore asks, and never decides alone, never overwrites, never merges:
  * the origin folder is gone (purged) - choose another folder;
  * the origin folder is in the bin itself - restore it first (the page says which entry), or choose another folder;
  * the name is taken there now (a file uploaded under it since - a new file, with new ids) - restore under another
    name (proposed: `name (restored)`) or into another folder;
  * the folder's class refuses it - a file into a container-only folder, a folder whose name the parent's class
    refuses - choose a subfolder or another folder;
  * the quota above the destination has no room - refused, saying how much;
  * the reader may not write there - refused.
* **A revision** goes back to its file, under its own number. If its file is in the bin, the file is restored first;
  if its file was purged, the revision is restored as a new file of its own, in a folder chosen.
* **A folder** goes back with its subtree, its metadata, class, grants and settings as they were; its class path is
  rewritten for where it lands, as a move's is.
* **Ids**: the file's and every revision's external id answer again on v1 and v2 once restored; S3 finds the key again.

#### Purging

* **By hand**, on the bin page, by whoever holds `PURGE_TRASH` - an entry, or every entry older than a date (a preview
  of how many and how many bytes first).
* **By itself**, every night: every entry past its `purge_after` (`deleted_at` + `retention-days`; `0` never purges by
  itself). A batch of entries per transaction, resumable; a failure leaves the entry for tomorrow and is logged.
* **What a purge does**: what a delete does today - the rows, then the bytes after the commit through the same paths
  (`StorageLayout` directories, best-effort, the sweeper as the safety net) - and records `FILE_PURGED` /
  `FOLDER_PURGED`. The download records and the history stay; the read text and the metadata go with the rows.

#### Quotas

What is in the bin still occupies the disk: an entry counts against **the quota of the folder it came from** (its
`origin_path`) until it is purged - otherwise deleting would be a way round a quota - and the quota's page says how
much of the usage is in the bin. `FolderQuotaService.usageOf` adds the entries whose origin lies below the quota
folder (an index on `origin_path`).

#### What else changes, and what does not

* **The same name after a delete**: an upload - by any way, S3 `PUT` included - under the name of a deleted file makes
  **a new file** (version 1, new ids): the deleted one is no longer in that folder. The upload page warns when a file
  of that name was deleted from this folder in the retention period, and offers its restore; it never decides.
* **Folder classes**: a folder in the bin keeps its class, but nothing under `TRASH` is covered by any grant - a
  class grant included - and the signposts skip it. Restoring rewrites its class path under the destination, asks the
  destination's class rules, and takes `FolderClassLock` as a move does.
* **History and audit**: `FILE_TRASHED`, `FILE_RESTORED`, `FILE_PURGED`, `REVISION_TRASHED/RESTORED/PURGED`,
  `FOLDER_TRASHED/RESTORED/PURGED` in `file_history` (a folder's for each file it held); every action in
  `action_history`; the download records untouched.
* **The storage copy, the backups**: a file in the bin still has its bytes and its rows - the copy copies it, a backup
  holds it, a restore of the database brings the bin back with it. Nothing to change.
* **Deleting a tree is now a move**: no bytes removed, so `filemanagement.folders.max-delete-files` bounds the purge's
  batches, not the delete.
* **Rollback to 2.17.x**: the older code shows `TRASH` as an ordinary top-level folder, to administrators only (it
  holds no grant), and deletes at once again. Nothing is lost; back on 2.18.0 the bin is the bin.

#### Permissions and settings

* `TRASH_PAGE` - the bin page: the entries one may restore, and restoring them. With the delete permissions in the
  role page's file group, as deleting without being able to undo is the worse half.
* `PURGE_TRASH` - purging by hand; the administrators' by default.
* `filemanagement.trash.retention-days` (`30`; `0` never purges by itself).

#### The page (`/files/trash`)

Newest first, a page at a time: what (a file, a revision, a folder and how many files and bytes it holds), where it
was (its trail), who deleted it and when (a person, or a key), when it is purged by itself. Filtered by who deleted,
the kind, the folder it came from. Per entry: restore (with a destination chooser when it is asked), purge. A folder
entry opens to show what it holds - level by level, each level paged through `FolderLevelService` as the explorer is
(a tree in the bin may hold 20,000 folders) - a file or a subfolder of it restorable alone into a folder chosen. The
list itself is keyset-paged on `(deleted_at, id)`, as the sign-in history is: a bin of 100,000 entries opens as fast
as one of ten.

#### Steps (one release, 2.18.0)

1. `V3.20`: the `TRASH` folder, `trash_entry` (indexes: `deleted_at`, `purge_after`, `origin_path`
   `varchar_pattern_ops`, `deleted_by`), `FolderKind.TRASH` everywhere system folders are named.
2. The exclusion: `GrantedFolderPath`, the grant queries, `ReadScopeSql`, the JPQL lists, the explorer, by-id reads -
   and **`TrashExclusionTest` first**: a file, a revision and a folder tree in the bin, asked of every surface by an
   administrator, a folder-granted reader, a class-granted reader and an API key - nothing found, nothing served.
3. Deleting into the bin, every way of the table above, each recording its entry and its history.
4. Restoring, with every case of "when that cannot be" refused by its message; the destination chooser.
5. Purging, by hand and nightly, resumable; the bytes after the commit.
6. Quotas counting the bin; the upload page's warning.
7. The page, its permissions, its messages.
8. Tests: everything above, the races (a delete during an upload into the same folder, a restore during a move of its
   destination - `FolderClassLock`), and a scale case (`TrashScaleTest`: a bin of 100,000 files, a tree of 20,000
   deleted and restored, every list's statements and time unchanged for a reader with and without grants).

**Size**: 6-9 days. Nothing else in the same release.

### 13.5 Retention and legal hold — **done 2026-12-24**

Package `retention`, `V3.37` (`retention_rule`, `legal_hold`, `legal_hold_item`); what it refuses and to whom is in
[access.md](access.md#retention-and-legal-hold). The decisions taken:

* **A rule is over folders, folder classes, or a class beneath a folder** - a class is the nearest thing here to "a document type" -
  and the longest one over a file holds. A shorter rule for one folder does not loosen a longer one above it.
* **Counted from the day each revision was stored**, not from a date in its metadata: that date a person may change.
* **Nothing is deleted because its time is up.** A disposal list, a person who chooses, the recycle bin, and then the bin's own days.
* **Asked in one place, `RetentionProtection`**, by each way a file leaves - so S3, WebDAV, the APIs and the pages refuse alike.
  Moves are asked too, or a file would be moved out of its rule and then deleted.
* **An administrator is refused as well.** To delete, the rule is shortened or the hold released, and that is in the action history.

Measured with 200,000 files in 20,000 folders (`RetentionScaleTest`): 3-10 ms to ask for a file, 6 ms for a folder, 1.1-1.9 s a page of
the disposal list. **Not in it**: a second person's approval of a disposal; a retention counted from an event (the end of a contract);
IMS records, which are guarded by the module's own rules (8.19) and by whatever rule covers their folder.

### 13.7 The access report: who may reach what, and why — planned in full (2026-10-18)

**Today.** Access is the union of four sources - a person's own grant, their roles' folder grants, their roles'
class grants, and (for an integration) a key's own grants - plus the permissions their roles hold, plus two ways
round it (public files, share links). Each is right where it is set, and nowhere is it added up: "who can open
contract 98-001?" is answered by opening every role, and "what can Ali reach?" by signing in as a copy of him
([access.md](access.md#checking-what-someone-reaches)). Every access review an auditor asks for (ISO 27001 A.5.15 -
A.5.18: access granted by need, and reviewed) starts there.

**What it becomes.** One page, `/settings/access`, that answers the five questions an audit asks - each answer
**with its reason**: not only "Ali writes in `PartyCompany/1234/Contract`" but "through the role «قراردادها», a class
grant on «قرارداد», within `PartyCompany`". It reads the grants as they are stored - nothing is expanded into a table,
nothing copied, so it is never out of date.

#### The five questions

| # | Question | Asked from | Answers |
|---|---|---|---|
| 1 | **Who may reach this folder?** | a folder's page ("who has access" button), or the report with a folder chosen | every person and every key that reaches it, a page at a time, the verb, and each reason: own grant on X, role R's grant on X (an ancestor or itself), role R's class grant on C within S. With folder access off: "everyone holding the permission" in a banner, not a list of every account |
| 2 | **What may this person reach, and do?** | a user's page, or the report with a person chosen | their roles; the permissions they hold and the role each comes from; every grant that applies to them, its verb, its source, and how many folders it reaches (a class grant: how many folders of the class within its scope); ADMIN said once, at the top - "everything, no grant read" |
| 3 | **What does this role give, and to whom?** | the role page, or the report | its permissions, folder grants, class grants, upload policy; its holders (paged) |
| 4 | **What may this key reach?** | the key's page, or the report | its grants, verbs, capabilities (create folders, delete files, delete folders), upload policy, kind, expiry, last use, who made it |
| 5 | **What is open outside folder access?** | the report | public files (count, by folder); live share links - the revision, who made it, expiry, password or not, downloads left - newest first, paged |

#### Findings - what a review should look at first

A tab of its own, each line a count and a link to the rows behind it (paged):

* holders of `ADMIN`, and of each permission that changes access (`SAVE_ROLE`, the grant pages, `SET_FOLDER_CLASS`,
  the user pages);
* accounts disabled or locked that still hold roles with grants (harmless while disabled - and a grant back the
  day they are enabled);
* accounts with grants that have not signed in for N days (`sign_in_event`, 2.17.1; N from the page, 90 proposed);
* keys never used, unused for N days, expired or past their renewal, and keys made by an account now disabled;
* grants on the root or on a bucket - "everything below" - listed by role and key;
* roles that nobody holds, and roles whose grants are all `WRITE` (often a copy made in a hurry);
* share links with no expiry or no password, and public files in folders no role reads (exposed by the flag alone);
* `filemanagement.folder-access.enabled` off - at the top of every tab: "access is by permission alone".

#### A review signed off

ISO 27001 asks not only that access be reviewed but that the review be on record. On a role, a key, or the report
as a whole: **"reviewed"** - by whom, when, a note - kept in `access_review` (`subject_kind`, `subject_id`,
`reviewed_by`, `reviewed_at`, `note`). The findings tab says which roles and keys have not been reviewed in N days
(180 proposed). Nothing is changed by a review; a grant is still changed on its own page.

#### How it is computed - and what it never does

* **Question 1 needs no scan.** A folder's ancestors are its materialised path (at most `max-depth` ids), so the
  grants that cover it are the grant rows on those ids (`user_folder`, `role_folder`, `api_key_folder`), plus the
  class grants whose class is in its `class_path` and whose scope is one of those ancestors (or none). Roles then
  become people through `user_role`, paged. One statement, the same predicates `GrantedFolderPath` uses - a test
  asserts the report and `FolderAccess` agree for every folder of a random tree (as `FolderClassAccessTest` does).
* **Question 2 lists grants, not folders.** A grant on `PartyCompany` reaches 40,000 folders; the report says the
  grant and the count (one indexed count per grant: `path LIKE`, or `class_path` and `path LIKE` for a class grant),
  and "show the folders" opens a paged list through `readScope` - never every folder read into memory.
* **The report reads every grant, so it shows the names of folders the reader may not open.** That is its purpose,
  and why its permission is an auditor's, not a manager's: `ACCESS_REPORT_PAGE`, administrators' by default.
  Every report asked is recorded in `action_history` (whose access, or which folder, was looked at) - an access
  review is itself access.
* **Every list on the page is paged** - the holders of a role, the people reaching a folder, a grant's folders, the
  share links, each finding's rows: a role may have a thousand holders and a grant forty thousand folders. Sizes
  through `PageRequests`; the counts asked once, never by reading the rows.
* **A CSV of each question**, cells through `ReportController.quoted`, written as it is read (a stream), never
  built whole in memory; the person's name and username only, never
  their national code, phone or e-mail.

#### Steps (one release)

1. Question 1 (`AccessReport.whoReaches`) and its agreement test against `FolderAccess` - the hard part, and the
   most asked.
2. Questions 2 - 4: one query per question, the counts per grant.
3. Question 5 and the findings.
4. The page, the buttons on a folder's, user's, role's and key's pages, the CSV, `ACCESS_REPORT_PAGE`.
5. `access_review` (`V3.x`) and the "not reviewed" finding.
6. Tests: each question for a person with own, role, class and scoped class grants; ADMIN; folder access off; a key;
   a disabled account; the agreement test; a scale case (20,000 folders under one grant, 1,000 accounts, 50 roles -
   each question under 200 ms).

**Size**: 4-5 days (it was 2-3 days before the class grants and the sign-in history gave it more to say).

### 13.8 Monitoring and alerts — **done 2026-12-24**

Package `monitoring`, `V3.38` (`system_alert`); [monitoring.md](monitoring.md) is the operators' guide. The application watches its disks,
its store, the reading of contents, the share of failed requests and the backup once a minute, and tells the holders of
`MONITORING_PAGE` in their inbox; `/actuator/prometheus` gives the same numbers and the times of requests and of the store to whoever
holds its token. The alerts are its own rather than Prometheus's, so that a site without Prometheus has them too. **Not in it**: e-mail or SMS
(a person's own webhook carries an alert out), the database's and the object store's disks, and the application being down,
which something outside has to notice.

### 13.14 - 13.17 Further, found in the review of 2026-10-18

What a standard deployment of a document store also has, and this one does not yet - each small, none blocking:

* **13.14 A password policy for local accounts — written (`V3.23`)**: local accounts (`login_type` 0 or 1; Active Directory-only accounts `login_type = 2` are exempt) enforce configurable minimum length (default 12), reject passwords containing the username or matching the built-in offline common-password/sequence rules, block reuse of the current or last N passwords (`user_password_history`, default 5), track `app_user.password_changed_at`, and support `app_user.must_change_password` enforced by `ForcePasswordChangeFilter` with self-service rotation at `/account/change-password`.
* **13.15 A recovery plan written and rehearsed** - the RPO (how much may be lost: the time between backups) and the
  RTO (how long until it serves again) agreed with the owner, written in [deployment.md](deployment.md); a copy of
  the backups off the server (another building, or an object store elsewhere); a restore onto a clean machine
  rehearsed once a year and timed. With 13.2; no code.
* **13.16 The audit trail out** - sign-ins, downloads, permission and grant changes, deletions sent as they happen to
  the organisation's log system (syslog / a SIEM), as one JSON line per event, so they survive the server and can be
  correlated with the rest of the network. A setting, off by default; the events are already recorded off the
  request - this adds a writer. 2-3 days.
* **13.17 Encryption at rest** - the database's disk and the file store's: BitLocker (or LUKS) under both, or the
  object store's server-side encryption once on S3 (Phase 4). The operators', not the code's; written in
  [deployment.md](deployment.md) as a requirement with how to check it. The S3 keys' secrets are encrypted already.

Already recorded elsewhere, and part of the same picture: CI ([issue 38](issues.md#38-no-ci--s1)), the credentials in
the git history (13.10, [issue 11](issues.md#11-credentials-and-infrastructure-details-are-committed--s1)), an API
key refused is not a sign-in event ([issue 126](issues.md#126-an-api-key-presented-and-refused-is-not-recorded-as-an-authentication-decision--s3)),
the JIT's cost ([issue 125](issues.md#125-a-statement-whose-estimate-is-high-is-compiled-by-postgresqls-jit-which-can-cost-more-than-running-it--s3)).

### 13.18 Webhooks: a call to another system when something happens in a folder — written in 2.19.0 (2026-10-31; planned 2026-10-28)

**What it is.** What S3 calls *event notifications* (MinIO: *bucket notifications*): a subscription on a part of a
bucket - "everything under `mybucket/folder1/`, uploads only, `.pdf` only" - and every time such a thing happens
there, the store POSTs a JSON describing it to an address. AWS sends it to a queue (SQS, SNS) or a function (Lambda);
MinIO straight to a webhook. Whoever receives it - n8n, the ERP - knows at once, rather than listing the folder over
and over to find what changed.

**Why it belongs in the application, not in the store.** The keys the store holds (`files/s000/123/rev/v1/….pdf`)
name nothing a person sees, and an upload by the form or v1 never touches an S3 surface at all; SeaweedFS's own
notifications would speak of objects no one recognises. The application has what a notification needs, already in
one place: **every change to a file, by any way - the form, v1, v2, S3, the recycle bin - records a `file_history`
event through `FileHistoryService.record`, in the transaction of the change.** That is where a notification is
born; and the outbox it needs is a pattern this application already runs (the content reading's queue, the download
records).

#### A subscription (`webhook`)

| Field | What |
|---|---|
| name | for the page |
| url | the address POSTed to - refused unless its host is allowed (below) |
| scope | **a folder, and everything beneath it at any depth** - as a grant covers. Or a **folder class** (Phase 14), optionally within a folder: "every contract's Documents" |
| only this folder | off by default; on, only what happens directly in the scope folder, not beneath it |
| events | which of the events below |
| suffix | optional: `.pdf`, `.docx` - the file's extension, without case |
| signing secret | made by the application, shown once (as an API key's is), stored encrypted - see "Two secrets" |
| destination auth | optional: a header of the receiver's own (`X-API-Key: …`) or Basic credentials - stored encrypted |
| enabled | a subscription paused keeps its deliveries waiting, sends none |

**What a scope covers, worked through** (subscription on `mybucket/folder1`, the default):

* `mybucket/folder1/file.txt` uploaded - yes; `mybucket/folder1/folder2/folder3/file.txt` - **yes, any depth**, as an
  S3 prefix filter matches every key beginning with it; with "only this folder", only the first.
* **`folder1` renamed or moved later: the subscription follows it.** It names the folder by its id, not by text -
  where an S3 prefix filter, being text, stops matching after a rename. The event's key is the folder's key as it
  is when the event happens.
* A file **moved in** from elsewhere is no upload: it is `fm:ObjectMoved`, sent to a subscription on where it went
  (and to one on where it left, as "moved out") if that event is chosen.
* Something in the **recycle bin** matches nothing: it is outside every folder. Its delete, restore and purge are
  events of where it was.

#### The events

| Event | Name in the payload | From |
|---|---|---|
| a new file, a new version, a new format | `s3:ObjectCreated:Put` | `FILE_UPLOADED`, `VERSION_ADDED`, `FORMAT_ADDED` |
| a file deleted (to the bin), a revision deleted | `s3:ObjectRemoved:Delete` | `FILE_DELETED`, `REVISION_DELETED` |
| restored from the bin | `fm:ObjectRestored` | `FILE_RESTORED`, `REVISION_RESTORED` |
| purged for good | `fm:ObjectPurged` | `FILE_PURGED`, `REVISION_PURGED` |
| moved | `fm:ObjectMoved` (from and to) | `FILE_MOVED` |
| metadata changed | `fm:MetadataChanged` | `METADATA_CHANGED` |

The names a client of S3 knows where S3 has one, `fm:` where it has none. Folder events (made, renamed, moved,
deleted) are a second step: they are in `action_history`, not `file_history`.

#### The payload

The shape of an S3 event, so that n8n and any S3 tooling read it as one - `Records[0].eventName`, `eventTime`,
`s3.bucket.name` (the top-level folder), `s3.object.key` (its key path and the file's name), `size`, `versionId` (the
revision's external id), `sequencer` - and the application's own beside it: the file's and the revision's external
ids, the folder's readable trail, who did it, with which API key. **Never** the file's content, and **never a
metadata value**: a document may be personal (the rule of `MetadataRules`); a receiver that needs it asks v1 for it,
with a key of its own.

#### Delivery: an outbox, and a worker

* **The outbox** (`webhook_delivery`): a row per subscription an event matches, written by `FileHistoryService.record`
  **in the transaction of the change**. An upload that rolls back sends nothing; one that commits is delivered -
  at least once, never lost to a crash between the commit and the call.
* **Matching costs an upload nothing measurable**: the subscriptions are few, held in memory (refreshed when one
  changes), and matched on the event's folder path (a prefix test, as grants are) and, for a class scope, its
  `class_path`.
* **The worker** sends, on threads of its own, never in a request's way: a POST, a 10-second timeout, no redirect
  followed. A failure is tried again after 1 minute, 5, 30, 2 hours, then every 6 hours to 24 hours after the event;
  then it is `FAILED`, kept, and sent again from the page by hand.
* **Headers**: `X-FM-Event-Id` (the same on every retry - a receiver drops a second copy by it), `X-FM-Event`,
  `X-FM-Signature`, and the destination's own auth if set.
* **Order is not promised** between events (a retry overtakes); `eventTime` and `sequencer` say which came first.
* Deliveries are kept `filemanagement.webhooks.retention-days` (30), and removed every night.

#### Two secrets - which is whose

* **The signing secret is the application's**: made when the subscription is made, shown once, given to the receiver.
  Every request is signed with it - `X-FM-Signature: t=<time>,v1=<HMAC-SHA256 of time.body>` - so that a receiver can
  tell a call is really from here and not from someone who found its address; the time in it stops a recorded call
  being played again. Checking it is **the receiver's choice**: a receiver that does not check still receives.
* **The destination's auth is the receiver's**: when the receiver itself asks for credentials - n8n's webhook node set
  to *Header Auth* or *Basic Auth*, an API gateway's key - they are typed into the subscription and sent with every
  call. For n8n inside the network this is the simplest: a key in n8n's Header Auth, the same key in the
  subscription; checking the HMAC in n8n takes a Code or Crypto node more.
* Both stored encrypted, as the S3 keys' secrets are (AES-256-GCM, the master key); neither ever logged, nor shown
  again; the signing secret replaced by a button, with the old one valid an hour more.

#### Security

* **Not a way out to anywhere** (SSRF): a URL's host must be in `filemanagement.webhooks.allowed-hosts`; `https`
  only, but for hosts allowed with `http` there (n8n inside the network); no redirect followed; the address resolved
  and checked again at each call.
* **Who**: subscriptions are made and seen with a permission of their own (`WEBHOOKS_ADMIN`), administrators' by
  default - a subscription sends the names of a folder's files out, whoever may read the folder.
* Every change to a subscription in `action_history`; the payload and the secrets never in the log.

#### The page (`/settings/webhooks`)

The subscriptions; one made or changed, its folder chosen with the folder chooser, a class from the classes; **send a
test event**; its deliveries newest first, a page at a time - event, status, the receiver's answer code, attempts,
next attempt - and a failed one sent again; a subscription paused and resumed.

#### Steps (one release, after 2.18.0 is verified and deployed)

1. `V3.x`: `webhook`, `webhook_delivery` (indexes: due deliveries by `next_attempt_at`; a subscription's by time).
2. The subscriptions, the matching in memory, the outbox row from `FileHistoryService.record` - and the test that a
   rollback leaves none.
3. The worker: the POST, the signature, the destination's auth, the retries, `FAILED`, the nightly removal.
4. The page, `WEBHOOKS_ADMIN`, the messages, the test event.
5. Tests: every event by every way (form, v1, v2, S3, the bin); a scope's depth, "only this folder", a suffix, a class
   scope, a folder renamed and moved; the signature checked against a receiver in the test (a local HTTP server);
   retries and `FAILED`; a host not allowed refused; nothing of a metadata value in a payload; and at size - ten
   thousand uploads matched against a hundred subscriptions without the uploads slowing.

**Size**: 4 - 6 days.

#### As written (2.19.0, 2026-10-31)

The plan above, with what the owner decided and what writing it found. The receiver's manual is
[webhooks.md](webhooks.md); turning it on, [deployment.md](deployment.md#upgrading-from-2180-to-2190--webhooks).

* **`http` as well as `https`** - the owner's decision: the receivers are inside the network. The allowlist is what
  keeps a subscription from being a way out (or in) to anywhere; the body is signed either way. Redirects are never
  followed, and the host is checked again at every send - one taken off the list is called no more.
* **The settings a subscription has** (asked for when the steps were agreed): the scope - `SUBTREE` (the folder and
  everything below, the default), `FOLDER` (that folder alone), `CLASS` (the folders of a class, anywhere or below a
  folder); the events; extensions; **a name pattern** (`*`, `?`, without case); **people only or API keys only**;
  **API keys whose events are never sent** - the loop guard; the receiver's credential (a header, or Basic); and **its
  own pace** - at most so many a minute (a bucket of ten seconds' worth), so many at once, and **paused by itself**
  after so many failures in a row (`AUTO`), what follows waiting for a person to resume it.
* **A switch, off by default** (`filemanagement.webhooks.enabled`): off, nothing is queued - the outbox returns before
  any work - and nothing is sent; subscriptions can still be made, and the page says it is off. The dispatcher's
  threads exist only while it is on. The outbox costs nothing either while no subscription exists.
* **The outbox** is `WebhookOutbox.queue`, called at the end of `FileHistoryService.record` - the one funnel; a move
  is recorded with where it came from (`recordMove`) so that a subscription on the folder it left hears of it. The
  subscriptions are read into memory **by a statement**, not through the entities (a transaction's persistence
  context may hold an older row), read again at the first use after a change commits and every minute (another
  instance's change); the matching tests a folder's materialised path and class path as text - a million events
  against a hundred subscriptions in memory, no statement. A delivery is inserted only while its subscription
  exists: a cache a minute behind another instance's delete never fails an upload.
* **One record per object**: an event about a revision has one; one about the whole file - deleted, restored,
  purged, moved - one per format, each at its latest version, as S3 would send one per key.
* **The bin**: nothing in it matches - also a purge recorded at a folder that has since gone to the bin itself.
* **Retries**: 1 min, 5 min, 30 min, 2 h, 6 h, 6 h, 6 h - eight attempts, all within a day; `410 Gone` at once; then
  `FAILED`, sent again from the page, one or all. A test event is one attempt, and no failure of the subscription.
* **`retention-days`** (30): how long a **finished** delivery is kept for its page; one still waiting that long is given
  up with them. It says nothing about files.
* **Folder events** stay a second step, as planned. Renaming or moving a folder changes the keys of everything below
  it **without an event**: a receiver names a file by `fm.file.externalId`, never by its key ([webhooks.md](webhooks.md)).

**The risks, and what answers each** (the review of 2026-10-30):

| Risk | Answered by |
|---|---|
| A loop: the receiver writes back where it listens, and is sent its own write | the excluded API keys (and the extension and name filters); said on the page and in webhooks.md |
| A flood: a folder of 20,000 files deleted at once is 20,000 deliveries | each subscription's own pace and concurrency; the senders a fixed pool; a slow receiver holds only its own sends |
| A dead receiver: retries for ever, a queue that only grows | eight attempts within a day, then `FAILED`; paused by itself after a run of failures; finished rows removed after the retention, waiting ones given up |
| Duplicates and order | at least once by design: `X-FM-Event-Id` to drop a repeat, `historyId` / `sequencer` to order |
| A way into the network (SSRF), or out of it | the allowlist at save and at send, no redirect followed, no user in a URL, a port in the allowlist when wanted |
| A leak: secrets, metadata, the log | both secrets AES-GCM under the master key, sealed to their subscription and column, shown once, never logged nor in the action history; no metadata value nor content in a body; the action history drops a URL's query |
| A bug in the shared funnel fails every upload | the outbox returns at once while off or unsubscribed; matching in memory; a delivery for a deleted subscription is skipped, not an error; a sender's failure is the delivery's, never the change's |
| Load on the application | a connection only for the claim and the outcome, none while a receiver answers; `SKIP LOCKED` across instances; the scale test (`WebhookScaleTest`) |
| A key changes on a rename | no event, documented: name a file by its external id |

**Tests** (`webhook` package, 54, and the scale one): the matching (`WebhookRulesTest`: the three scopes at any
depth, the bin, a move from either side, the filters, the allowlist, the signature); every event by its way, the
bin's included, the scopes on the real tree, a folder renamed and moved, a class, the filters and the loop guard, a
paused subscription, one deleted behind the cache (`WebhookOutboxTest`); sending to a real HTTP server here - the
signature checked as a receiver checks it, both credentials, the retry schedule to `FAILED`, `410`, a day's limit, the
pause by itself, a redirect, a timeout, a closed port, a host off the allowlist, a test event, a rotated secret, a
retry by hand, a lease run out, the retention (`WebhookDeliveryTest`); a rollback queues nothing and the real
dispatcher sends what commits, at its pace (`WebhookCommitTest`); every refusal by its code, the secrets encrypted,
the action history (`WebhookServiceTest`); the pages (`WebhookPagesTest`); switched off (`WebhooksOffTest`).
`WebhookScaleTest` (`-Pscale`), measured 2026-10-31: a hundred subscriptions, two matching - a million events matched
in memory in 12.5 s (12 µs an event); **ten thousand uploads, each committed on its own, 48 ms each against 57 ms for a
thousand with no subscription** (the baseline ran first, cold: the outbox costs an upload nothing measurable); the
20,000 deliveries sent one after another to a receiver on the same machine in 136 s; over 200,000 rows the newest page
5 ms, a page after a cursor 2 ms, the counts 36 ms, a claim 3 ms. A test that held its subscriptions uncommitted in one
long transaction lost them to the every-minute refresh after a minute - the test, not the code: subscriptions commit.

**The real test** (2026-10-31): the jar against a PostgreSQL of its own, a receiver on the machine checking every
signature, five subscriptions made on the page (a folder and below, a folder alone, by extension, one failing, one on
moves; a header `Authorization: Bearer ...`, Basic). Uploads by v1, a move, metadata, a delete, a restore and a purge
from the bin page: each subscription sent exactly its events, every signature valid, both credentials as typed, no
metadata value in a body, nothing secret in the log; the failing one paused itself after three, was changed and
resumed on the page, and sent what had waited. 700 uploads eight at a time: an upload as fast with subscriptions
matching as without (p50 247 against 255 ms - HTTP Basic's password hash is most of it). Two things it found, both
fixed, each with a test:

* **The dispatcher slept a second whenever every send a subscription may have at once was in flight**, so a
  subscription sent its `concurrency` a second, not its `rate_per_minute` (2.3 a second at 600 a minute). It now wakes
  when a send ends, and asks one statement which subscriptions have anything due (`withDue`) before claiming - an idle
  queue costs one statement a second, whatever the number of subscriptions (`WebhookCommitTest.throughput`: forty in
  1.1 s, not twenty).
* **A kept-alive connection the receiver had closed** failed three deliveries in 1,400 with no answer at all; their
  retry came a minute later. A send that gets no answer - not a timeout - is now made once more at once, on a new
  connection (`WebhookSenderTest`). Again 700 uploads: 1,400 delivered, none retried, none twice, the last 31 s after
  its upload - the pace of 600 a minute, as set.
* A receiver slower than the timeout: given up after it, said on the page ("no answer within 5 s"), not tried twice at
  once.

### 13.19 The folders as a drive in Windows Explorer (WebDAV) — written (planned 2026-10-28)

**As built:** Mounted at `/dav/**` inside a dedicated stateless Spring Security filter chain (`davSecurityFilterChain`, `@Order(0)`) with a custom `StrictHttpFirewall` allowing RFC 4918 verbs (`PROPFIND`, `PROPPATCH`, `MKCOL`, `COPY`, `MOVE`, `LOCK`, `UNLOCK`). Authenticated via HTTP Basic through the shared lockout-protected `AuthenticationManager` (refusals recorded in `sign_in_event` under channel `DAV`, `V3.27`), HTTPS-enforced when `filemanagement.webdav.require-https=true` (the shipped default is `false`; set it in production), and gated by `WEBDAV_ACCESS` (group `WEBDAV`, granted to `ADMIN` and opt-in for other roles; kept out of `USER`). Every operation enforces existing endpoint permissions, folder/class grants, upload policies, and quotas; writes always create new DMS revisions (never overwrite); deletes move to the Recycle Bin (`REST_DELETE_FOLDER_TREE` required for non-empty folders); `GET` logs downloads under `DownloadChannel.DAV`; `LOCK`/`UNLOCK` bridge directly to `FileLockService` (13.4) with `423 Locked` on conflicts; Windows Explorer 0-byte `PUT`s and Microsoft Office safe-save temp/lock files (`~$*`, `~WRL*.tmp`, etc.) are isolated in `WebDavScratchStore` per user and swept hourly; authorized users see a copyable drive URL and setup guide on their profile page. Verified by `WebDavEndToEndTest` and `WebDavHttpsAndScratchTest`.

> **HTTP vs. HTTPS note for Windows Explorer (`WebClient`):** Connecting over plain `http://` is supported by setting `filemanagement.webdav.require-https=false` on the server; however, Windows Explorer's built-in `WebClient` service refuses Basic Auth over `http://` by default (`The folder you entered does not appear to be valid`). For local/intranet HTTP testing on Windows, set `HKLM:\SYSTEM\CurrentControlSet\Services\WebClient\Parameters\BasicAuthLevel` from `1` to `2` and restart the `WebClient` service (other WebDAV clients such as Cyberduck, WinSCP, RaiDrive, macOS Finder, and Linux `davfs2` work over HTTP without registry changes). For production, serve `/dav/**` behind HTTPS (e.g., Nginx/IIS with an organization CA certificate) so Windows clients connect with zero client-side registry changes and encrypted credentials. See [docs/webdav.md](webdav.md).

**What is asked.** What document stores of this kind offer: the folders seen in Windows Explorer as a drive - opened,
a file dragged in, one dragged out, one deleted, a Word document opened and saved where it is - without the web page.

**How others do it, and which fits here.**

| Way | What it is | Here |
|---|---|---|
| **WebDAV** | HTTP with a few more methods (`PROPFIND` lists, `PUT` stores, `MKCOL` makes a folder, `MOVE`, `COPY`, `DELETE`, `LOCK`). Windows has a client built in: Explorer → *Map network drive* → `https://files.example/dav/` is a drive `Z:`; Office opens and saves on it. Nextcloud, SharePoint (of old), Alfresco do this | **chosen**: nothing to install, and every rule of the application stays in its way |
| SMB (`\\server\share`) | a Windows file share | no: it would read the disk, where files are stored by their ids - and every rule (folder access, classes, versions, the bin, the history) would be bypassed |
| A sync client (OneDrive, Nextcloud Desktop) | a program on each computer showing the folders in Explorer, files fetched when opened | the best to use and a product of its own to build; not now |
| A drive over the S3 surface (rclone, Mountain Duck, S3 Browser) | a program on the computer mounting the S3 surface as a drive | works today, but with an S3 key - an integration's credential, with the key's own grants, not a person's: for an administrator or one or two people, not for everyone (a note below) |

#### What it is to a person

* The drive's root lists the top-level folders the person may see; a folder lists its folders and files - exactly
  what the explorer shows them: their folder grants, their roles' and class grants, the signposts on the way.
* **Signed in as themselves**: their username and password, local or Active Directory, as on the sign-in form - every
  sign-in and refusal a `sign_in_event` (channel `DAV`), locked out by the same counter. A permission of its own,
  `WEBDAV_ACCESS`, besides the file permissions each operation already asks.
* **A file is its latest version**: `report.pdf` is the newest revision of `report` in that format; a file with two
  formats is two names, `report.pdf` and `report.docx`.
* **Saving over a file is a new version** - never an overwrite: the S3 surface's rule (roadmap 9.10.5), the same code.
* **Deleting is to the recycle bin**; a folder deleted with everything beneath it needs `REST_DELETE_FOLDER_TREE`, as
  on the page.
* **Moving and renaming** are the explorer's moves (`FolderService.move`, `FileService.moveFile`) - class rules,
  quotas, write on both sides; copying a file is a new file.
* Everything else as by every other way: the upload policy, the quotas, the history (who, from where, `DAV`), the
  download records (channel `DAV`), the content queue, the metadata kept on a new version.

#### What makes it work with Windows and Office - the hard part

* **The Windows client's limits**, written in the operators' guide with how to change them: it sends credentials only
  over HTTPS (the proxy holds the certificate, as now); it refuses a file above 50 MB unless
  `HKLM\SYSTEM\CurrentControlSet\Services\WebClient\Parameters\FileSizeLimitInBytes` is raised (to the upload
  policy's cap); it is slow when "Automatically detect settings" is on in the proxy settings; the `WebClient` service
  must be running.
* **How Office saves** - a lock file `~$report.docx`, a temporary `~WRL1234.tmp` written whole, the original renamed
  away and the temporary renamed to it - must be **one new version** of `report.docx`, not a deleted file and a new
  one: the history and the external ids stay the file's. The temporary and lock files live in a scratch area of the
  person's, outside the tree (as the bin is), never listed to anyone else, removed after a day; a `MOVE` of a
  temporary onto a file is a new version of it.
* **`LOCK` / `UNLOCK`**: Office will not edit without them. A lock is a token with a timeout, held in the database (a
  restart keeps it), refused to anyone else while it lasts - which is what roadmap 13.4's check-out is: one lock,
  shown on the file page, released by its holder or an administrator. Built together, or 13.4 first.
* **`PROPFIND` of depth 1 only** - `infinity` refused, as servers do - and a level of tens of thousands (the ERP's
  folder per person) is listed whole by the protocol, which cannot page: past
  `filemanagement.webdav.max-listing` (5,000) a level answers with the first ones and a note file saying so, and a
  drive is better mapped deeper (`/dav/ERP/PartyCompany/1234/`).
* `PROPPATCH` (Windows sets times on a file) answered and ignored; `OPTIONS` names the methods and `DAV: 1, 2`.

#### How it is built

* **Its own small server, as the S3 surface is** (`/dav/**`, a controller of the methods above, a `PROPFIND`
  multistatus written by hand) - not a library from outside: the few that exist are old, and none would know the
  folder access, the versions or the bin. Where the S3 surface already answers the same question (a key to a file
  and format, a `PUT` that is a new version, a listing in the reader's scope), the code is shared, with a person's
  access in place of a key's.
* **Security**: HTTP Basic over HTTPS only; no session, no cookie (so no CSRF to guard); never anonymous; the
  password never logged; `/dav` refused with 403 on plain HTTP from anywhere but the proxy.

#### Steps

1. The read half: sign-in, `OPTIONS`, `PROPFIND`, `GET`, `HEAD` - a drive to browse and copy from. Shippable alone.
2. The write half: `PUT` (new file, new version), `MKCOL`, `DELETE` (to the bin), `MOVE`, `COPY`.
3. Office: the scratch area, `LOCK` / `UNLOCK` (with 13.4), the save sequence as one version.
4. The page: on the user's profile, how to map the drive, the address to type, the registry setting for files over
   50 MB; `WEBDAV_ACCESS` on the role page; the operators' section in `deployment.md`.
5. Tests: the `litmus` WebDAV suite against it (in a container, as Tika is); every method against folder access as a
   person, a class grant, a read-only grant; Office's save sequence replayed from a recording; a level of 20,000
   (`LargeTreeTest`'s); the history, the download records, the bin. And by hand on Windows 10 and 11 and with Word and
   Excel, before the release - written as a checklist.

**Size**: 6 - 9 days; step 1 alone 2 - 3.

**Meanwhile, for one or two people**: the S3 surface mounted as a drive (rclone `mount`, Mountain Duck) with an S3
key granted the folders they need - written up in `docs/api-s3.md` when asked; never a key per person for everyone.

### 13.20 Spreadsheets handed to n8n: an upload starts a workflow, its result comes back — planned (2026-12-17)

**The need.** People upload Excel files - a list to import, a sheet of figures, a batch of rows for the ERP - and
each one should start an n8n workflow that reads it and does something with it: writes rows into another system,
checks them, makes a report. Whoever uploaded it wants to know, afterwards, whether it was done and what was wrong
with the rows that were not.

**Most of it is already here, and the first step is configuration, not a release.** 2.19.0's webhooks
([13.18](#1318-webhooks-a-call-to-another-system-when-something-happens-in-a-folder--written-in-2190-2026-10-31-planned-2026-10-28))
send an upload in a folder, by any way, to an address, signed, at least once; v1 gives n8n the exact revision's bytes
by its external id and lets it write a result back into the revision's metadata, conditioned; the file page shows
that metadata, and the advanced search (12.8) finds files by it. What is missing is a **record** of the processing
(today it would be a person-editable document), a **button** to ask for it again, and **telling the person** -
each a small step below, built only if the pilot shows it is wanted. The order is deliberate: a release written
before anyone has used the configured flow would guess at what the status page needs.

#### Step 0 - the flow, configured on 2.19.0 (no release)

| Part | What | Why so |
|---|---|---|
| **The folders** | one folder per kind of operation, e.g. `Imports/<operation>/Inbox` and `Imports/<operation>/Results`; with several of them, a folder class (Phase 14) `ImportOperation` with that template | the subscription, the grants and the results all follow the folder; a class lets one subscription cover every operation's `Inbox` |
| **n8n's key** | an API key of its own (`V1`), granted `READ` on `Inbox` and `WRITE` on `Results`, with `API_DOWNLOAD_FILE`, `API_GET_METADATA`, `API_SET_METADATA` and `API_SAVE_NEW_FILE`; and an upload policy of its own (12.7) for what it writes back | what n8n did is recorded as n8n's (2.3.0) and can be told from a person's; a key reaches nothing it was not granted |
| **The subscription** | `/settings/webhooks`: scope the `Inbox` (or the class), events `FILE_CREATED` and `REVISION_CREATED`, extensions `xlsx, xls, csv`, **n8n's own key under "not the events of these API keys"** | a new version of a sheet is processed like a new sheet; n8n's own uploads and metadata writes never come back to it ([the loop](webhooks.md#a-loop)) |
| **The operators** | `filemanagement.webhooks.enabled=true`; n8n's host in `filemanagement.webhooks.allowed-hosts` (`http` allowed for it inside the network) | webhooks are off until switched on, and call no host that was not named |
| **n8n: receive** | a Webhook node (POST, raw body), the signature checked ([webhooks.md](webhooks.md#checking-it-is-genuine)) or the subscription's Header Auth, a repeat dropped by `X-FM-Event-Id` (n8n's data table or its database), and **an answer at once** - the work after it | delivery is at least once and times out after 10 s; a slow answer is a retry, and a retry is a second run |
| **n8n: read** | the bytes of **the revision the event names**: `GET /api/v1/files/file-details/{fm.file.objects[].revisionExternalId}/download` - never the latest, never by key | a newer version uploaded meanwhile must not be processed in this one's name; a folder renamed meanwhile changes every key below it, never an external id |
| **n8n: process** | *Extract From File* (xlsx), the sheet's header row checked against the operation's template, the rows validated, the work done; binary data on disk (`N8N_DEFAULT_BINARY_DATA_MODE=filesystem`) | a large sheet held in n8n's memory is what makes n8n fall over, not the application |
| **n8n: the target** | written idempotently - upserted by the revision's external id and the row's number | a repeated delivery, a retried run or a sheet uploaded twice must not write its rows twice |
| **n8n: answer back** | the outcome into the revision's metadata under one key, read first and written with `If-Match` (below); rows refused, if any, as a sheet `<name>-errors.xlsx` uploaded to `Results` with the source revision's external id in its metadata | the metadata `PUT` replaces the whole document: without `If-Match`, n8n would erase what the person typed when uploading |

**The outcome in the metadata** - one key per operation, so that two workflows on one file do not overwrite each
other, and only a summary:

```json
{
  "processing": {
    "salary-import": {
      "status": "DONE",
      "finishedAt": "2026-12-17T08:00:00Z",
      "rows": 120,
      "refused": 3,
      "errorsFile": "6d0e…",
      "run": "n8n execution 48213"
    }
  }
}
```

`status` one of `RUNNING`, `DONE`, `DONE_WITH_ERRORS`, `REJECTED` (the sheet is not the operation's template),
`FAILED` (the workflow broke). **Never a row's content** - a cell may hold a national code or a salary, and
metadata is shown on the file page to whoever reads the folder (the rule of `MetadataRules`); refused rows go into
the errors file, which sits in `Results` under the grants that folder has. The files still waiting are found by the
advanced search: `Inbox`, with `{"processing":{"salary-import":{"status":"FAILED"}}}`. A file never answered for
has no such key, and no search finds an absence - which is one reason for step 1.

**What this flow does not promise, said to the people who use it**: the order of two uploads (a later sheet can be
processed first - `fm.historyId` says which came first, if order matters to the operation); processing at once (a
retry waits a minute, then five, up to a day); an answer while uploading (the sheet is accepted first and checked
after - a wrong template is `REJECTED` in its metadata, not refused at the upload).

**The pilot**: one operation, one `Inbox`, the people who asked for it, two weeks; then what they missed decides
which of the steps below come, and in what order.

#### Step 1 - a record of the processing, not a document anyone may edit (if the pilot keeps it)

**Why**: in the metadata the outcome is a document a person with `WRITE` on the folder can change on the file page -
`DONE` typed over `FAILED` - and nothing in the list says a file failed without opening it or searching.

* `V3.x`: `file_processing` - one row per revision and **operation**: `file_details_id`, `operation` (a key, e.g.
  `salary-import`), `status` (`REQUESTED`, `RUNNING`, `DONE`, `DONE_WITH_ERRORS`, `REJECTED`, `FAILED`), the
  counts, a message for the person (at most 500 characters, never a row's content), `result_file_id`, the receiver's
  run id, `requested_at`, `updated_at`, `updated_by_api_key_id`; unique on (`file_details_id`, `operation`).
* v1: `PUT /api/v1/files/file-details/{fileDetailsId}/processing/{operation}` - n8n reports a status; permission
  `API_REPORT_PROCESSING`, `WRITE` on the revision's folder (`folderAccessService.requireWriteAccess`); a status
  never goes back from a final one except by a new request (step 2). `GET` of the same, and of a file's every
  operation.
* Recorded in the file's history (`FileEvent.PROCESSING_REPORTED`, through `FileHistoryService.record`) - which is
  **not** a `WebhookEvent`, so reporting a result sends nothing.
* Shown: on the file page, a row per operation with its status and the errors file; in the explorer, a mark on a
  file whose latest revision failed or was rejected; a page `/files/processing` of what failed, by folder, a page
  at a time, in the reader's scope (`ReadScopeSql`), never read whole.
* The metadata convention of step 0 kept working: an installation that never calls the new endpoint loses nothing.

#### Step 2 - "send for processing" on a file (if people need to ask again, or to choose the operation)

**Why**: today a sheet is processed only when it is uploaded. A sheet that failed because the target system was
down, or a sheet in a folder that is not an `Inbox`, has no way to be sent but uploading it again - a new version
with the same bytes, which says nothing true about the file.

* A subscription may declare **operations** it offers (a key and a Persian label: `salary-import`, «ورود حقوق»);
  a file a subscription matches shows its operations as a button on the file page.
* Pressing it records `FileEvent.PROCESSING_REQUESTED` through `FileHistoryService.record` - the one way an event is
  born ([13.18](#1318-webhooks-a-call-to-another-system-when-something-happens-in-a-folder--written-in-2190-2026-10-31-planned-2026-10-28),
  CLAUDE.md) - and a new `WebhookEvent.PROCESSING_REQUESTED` (`fm:ProcessingRequested`) carries `fm.request`:
  the operation, who asked, and the revision. Sent only to the subscription that offers that operation.
* The four things every endpoint has: `REQUEST_PROCESSING` in `PermissionEnum` (in the webhooks' group),
  `@PreAuthorize`, `actionHistoryService.saveActionHistory`, a `globalGeneralLogging.detail` with the revision's id;
  and `WRITE` on the file's folder - the request makes another system act in the file's name.
* A request already waiting or running for the same revision and operation is refused, not queued twice.
* With step 1, the request writes the row as `REQUESTED`; without it, only the event.

#### Step 3 - telling the person who uploaded it (with 13.3)

**Why**: the person who uploaded a sheet should not have to come back and look. This needs 13.3's inbox, and is
written with it rather than before it: an e-mail sent from here today would be a second notification system to
remove later.

* When step 1's status becomes final, a notification to the revision's uploader - or to who asked (step 2) - with
  the file, the operation, the status and the link to the errors file; never the message of a refused row.
* A notification per final status, never per retry: the notification's key is (revision, operation, status).

#### Not planned, and why

* **Refusing a wrong sheet at the upload itself.** It needs a spreadsheet reader in the application (Apache POI;
  `tika-core` detects a type and reads nothing), a template per folder, and a decision per operation of what
  "wrong" means - and it puts a spreadsheet parser in the upload's request, which nothing else does. n8n already
  checks the template and says `REJECTED`. Revisit only if a rejected sheet costs more than an upload again.
* **The kinds of file per folder** (only `xlsx` in an `Inbox`). The upload policy is system-wide, per role or per
  key (12.7), never per folder. A per-class kind list belongs to Phase 14's follow-ups if it is asked for; the
  subscription's extension filter already keeps anything else from n8n.
* **Rows of a sheet as records in this application.** This application stores documents; it does not become the
  database of what is in them. The data of IMS (Phase 8) is imported inside the application, with a dry run and a
  person's approval (8.18), never through this flow - the specification asks for provenance n8n does not keep.

#### Tests (for steps 1 and 2)

Step 1: a status reported by a key without `WRITE` on the folder refused; a final status not overwritten but by a
new request; the history event recorded and **no** webhook delivery for it; the failed list in a reader's scope at
20,000 files (`LargeTreeTest`'s shape) without a query per row (`ListQueryCountTest`); the explorer's mark costing
no statement per row. Step 2: the request through every check (permission, folder access, a request already
waiting); the delivery to the subscription offering the operation only, with `fm.request`; a rollback of the
request leaving no delivery; a payload carrying no metadata value.

**Size**: step 0 - a day with the person who writes the n8n workflow; step 1 - 3-4 days; step 2 - 2-3 days; step 3 -
a day, on top of 13.3.

### 13.21 Large file transfers

**Parts 1 to 4 done 2026-12-23; resumable uploads (part 5) not started.** How it works now is
[arch.md](arch.md#receiving-a-file), what an operator sets [deployment.md](deployment.md#large-uploads).

* **The IMS streams**: `ImsContent` in, a `Resource` out; what POI works on is bounded at 25 MB, packed or unpacked. Its
  downloads take ranges now and are recorded like every other's.
* **The temporary disk is watched**: `UploadSpace`, `UploadSpaceFilter`, `UploadTempFiles`; `UploadSpaceTest` and
  `UploadSpaceWebTest` (every way in on a full disk, one refused beside one arriving, an upload cut off).
* **Tried with real sizes**: `LargeFileScaleTest` (`-Pscale`), across 2 and 4 GiB and up to 5 GiB.
  With a heap of 800 MB for the server and the client together, temporary directory and storage on one SSD, the time until
  the file is stored:

  | | Size | Time | Speed | Heap in use after it |
  |---|---|---|---|---|
  | IMS document, upload | 5 GiB | 153 s | 35 MB/s | 245 MB |
  | IMS document, download | 5 GiB | 31 s | 171 MB/s | 150 MB |
  | S3, in parts of 512 MiB | 5 GiB | 198 s | 27 MB/s | 246 MB |
  | v1, v2 and the drive at once | 3 x 2 GiB | 133 s | 48 MB/s | 389 MB |
  | v2, a new version | 4 GiB | 118 s | 36 MB/s | 373 MB |
  | written to an object store (SeaweedFS) | 2 GiB | 71 s | 30 MB/s | 191 MB |

  Every checksum is the one of the bytes sent, and no database connection is held while a file arrives or is downloaded.

  **The disk decides** (measured again 2026-12-26, one build, two disks): the three at once took 114 s with both directories on a SATA SSD and
  1001 s on a 2.5" hard disk, the new version of 4 GiB 75 s and 369 s (other work on the
  hard disk at the time is not ruled out). Each file is written twice, to the temporary directory and to the
  storage, and several at once make a hard disk seek between them. Where large files come in at the same time, put
  `FILEMANAGEMENT_UPLOAD_TEMP_DIR` on another disk than the storage, an SSD if there is one.
* **What it found**: issues [146](issues.md#146-of-the-first-files-sent-to-a-new-folder-at-the-same-time-all-but-one-failed--s2),
  [147](issues.md#147-a-client-that-asked-before-sending-never-read-the-refusal--s3) and
  [148](issues.md#148-completing-a-large-s3-upload-outlasted-the-client-which-was-told-the-upload-did-not-exist--s2), all fixed.

**Left**: part 5; by hand, a file of several gigabytes from Windows Explorer and Office through the real proxy; a disk that
fills for a reason outside the application. The import of people from Excel is bounded since
([issue 145](issues.md#145-the-import-of-people-from-excel-reads-the-whole-workbook-into-memory--s3)).
As it was planned:

1. **Share the existing upload infrastructure** - *done for the drive*: `SpooledRequestBody` for its PUT, streams for COPY,
   MOVE and Office's temporary files. Its test at the sizes below: done.
2. **Keep the network transfer outside the database transaction.** Check authorization and declared
   length first. Stream to private temporary storage with a bounded buffer and a 64-bit byte counter,
   enforcing the limit even without a reliable Content-Length. Before commit, recheck permissions,
   folder and class grants, IMS protection, quota, upload policy, locks and the target revision.
   Use the existing FileService and StorageWriter path for validation, checksum, history and events.
3. **Bound temporary storage.** Account for concurrent uploads, per-user usage and free disk space.
   Clean up on completion, disconnect, rejection or rollback. Recover abandoned files after restart
   without removing active transfers. A failed transfer must leave the previous version intact.
4. **Separate IMS storage from processing.** Stream evidence, attachments and controlled documents.
   Set independent processing limits for Word templates, signing and Excel parsing, including expanded
   document size and memory consumption.
5. **Later, resumable uploads for the web and API.** Evaluate reuse of S3 multipart staging. Support
   owner-bound sessions, retryable parts, progress, expiry, cancellation and idempotent completion.
   Recheck authorization and total size when assembling the file. Publish one revision and one set of
   events. Standard WebDAV clients can continue to use PUT.

**Acceptance.** Exercise new files, replacements, copies and concurrent transfers across the 2 GiB and
4 GiB boundaries, including a 5 GiB file on a capable client. Measure heap, temporary disk and database
connection use during slow uploads. Test disconnects, disk exhaustion, restart, permission revocation
and competing edits. Verify checksums and the absence of partial revisions or duplicate webhooks.
Test Windows Explorer and Office separately. Document Windows WebClient, proxy and timeout limits.

### 13.22 Upload size limits by channel — **done 2026-12-23**

**Done**, before 13.21 rather than after it: a limit is what protects the server until the IMS streams. The table
`upload_channel_limit` (`V3.35`), the card on `/settings/upload`, `UploadChannel` and
`UploadPolicyService.largestBodyBytes()` ([arch.md](arch.md#the-upload-policy)); `UploadChannelLimitTest` tries each
channel at its limit and one byte above, with and without a declared length, and a multipart upload by its sum. A resumable
upload, when there is one, is its channel's. As it was asked:

Allow administrators to lower the maximum file size independently for the
web UI, REST v1, REST v2, WebDAV, S3 and IMS. Each unset channel inherits the global file ceiling.
Existing installations retain their current limits until an override is configured.

* Resolve the channel on the server from the trusted entry point. Carry it through shared services,
  internal copies, Office saves and multipart completion. A client cannot select a more permissive
  channel by supplying a header or form field.
* Centralize the decision in the upload policy. The effective file limit is the smallest of the global
  ceiling, the channel limit and the existing effective limit for the file type and acting user or
  API key. Keep existing role combination rules. Apply channel ceilings to administrators too.
  Folder quotas, denied file types and IMS processing limits still apply independently.
* Apply the limit to the complete file, including the sum of S3 or resumable upload parts. Check both
  declared and received sizes. Keep HTTP request limits separate and allow room for multipart overhead.
  Show the effective limit and its source to administrators. Audit changes and give users a clear
  size error in the format expected by their client.

**Example for tests only.** With a 5 GiB global ceiling, S3 could inherit 5 GiB, the web UI allow
1 GiB and WebDAV 500 MiB. A user limited to 100 MiB for PDF still gets at most 100 MiB on all three.
Test each channel at the limit and one byte above it, including omitted lengths, multipart completion,
new revisions, stricter API keys and installations with no overrides.

### 13.23 Other ways to sign in: OTP (done 2026-12-26) and OIDC (not started)

**What was built** (`V3.43`): the code comes by the organisation's own sending service - an address, a header and a text set by an administrator at `/settings/otp`, posted as
`{"phone", "content", "email", "personelCode", "type": "opt"}` - for the accounts it is switched on for, each with a phone or an e-mail (both optional and
unique). Off, everybody signs in as before and the accounts keep their option. How it works is in [arch.md](arch.md#authentication), how to switch it on in
[deployment.md](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only). Not built: recovery codes - an administrator takes the option off an
account, or the operators suspend it - and an authenticator application (13.10). What follows is as it was asked.

To be possible in the future, either or both, switched on by configuration; with neither, sign-in stays as it is.

* **OTP**: a code asked after the password. An authenticator application's code (TOTP) is
  [13.10](#phase-13--before-ims-what-a-store-of-documents-is-expected-to-have-assessed-2026-10-15) and needs nothing from
  outside; a code by SMS or e-mail needs a sender the organisation runs, a limit on how often one is sent, and is weaker.
  Codes are used once, a wrong one counts towards the lock-out, and there are recovery codes and an administrator's reset.
* **OIDC**: the person signs in at the organisation's identity provider (Keycloak, AD FS, Entra ID) and comes back signed
  in, through Spring Security's `oauth2Login` - the authorization code flow with PKCE. The provider then asks for its own
  second factor, so 13.10 is not needed for those accounts.

What either must keep: a sign-in, a refusal and a sign-out are `sign_in_event`s; the lock-out, the end of a session and
the forced sign-out still work; `Admin` can still sign in here with a password when the provider is down; `/api/**` is
untouched, it takes an API key only. The drive (WebDAV) signs in with HTTP Basic, which can carry neither a code nor a
redirect: it needs an answer of its own before a second factor is made compulsory.

To decide first: which provider, if any; which claim names an account here (an unchangeable id, not the e-mail); whether
an unknown person is given an account or refused; whether the provider's groups give roles, or roles stay managed here;
who must use a second factor; and what becomes of the direct Active Directory sign-in.

### 13.26 Metadata with a form, and what the search by it still needs — **first part done 2026-12-26**

**Done** (`V3.44`, [arch.md](arch.md#metadata-forms-after-2190)): a form of typed fields for a folder class's folders and one for its files, warning or compulsory; the fields on every page
that takes metadata; `PATCH`; the search by a range of numbers or days; the list of a class's records by its fields, with what is defective, and as Excel.

**Before the release**: measure at scale (`MetadataFormScaleTest`, `-Pscale`). Its first run, over 20,000 contracts and 100,000 files, took a minute for "the files of
contracts ending in these days"; the statement was rewritten (`MetadataRange.below`), its plan is pinned by `MetadataSearchTest`, and **it has not been timed since**; nor have the
records and the defects.

**Next, for the search by metadata** - none started, in the order proposed:

1. **Part of a text, through an index**: the records find `party` by a part of it by reading each document of the class. The values as folded text in the two value tables with a trigram
   index, asked for in the searches too.
2. **Sort by a field**, and a sum below the list: the contracts by their end, the amounts of one party.
3. **Saved searches**, a person's own or given to a role, and from them **a reminder**: "a contract ends in 30 days" in the inbox, by webhook.
4. **The records of one folder**, not the whole class; and the counts of each choice beside the filter.
5. **One party, one spelling**: a field whose values come from a list kept here or in the ERP, by code - so a search for a company finds all of its documents.

### 13.27 The S3 key on the file's page — **done 2027-01-01**

**Done (2027-01-01):** `S3Address` (`folder/domain`) is the single shared calculation used by `S3ObjectService`, `WebhookPayloads`, and `FileService.getFileInfoPage` (with zero extra queries per page or per revision). Under `VIEW_FILE_EXTERNAL_ID` or `ADMIN`, `/files/file-info/{id}` displays the S3 bucket and key beside each revision's external id with separate copy buttons and a note explaining `versionId` and key mutability; `file_details.storage_key` is never exposed. Verified end-to-end with Persian names and folder renames against `/s3` in `FileS3AddressPageTest`.

On a file's page (`/files/file-info/{id}`) each revision shows its external id with a copy button. Beside it, the page is to show
where an S3 client finds the same file:

* **The bucket and the key**, each with its own copy button, since a client asks for them apart: `erp` and
  `P-1234/contracts/C-5678/scan.pdf`. The bucket is the top-level folder's name as `S3ObjectService.bucketName` writes it; the key is
  `folder.key_path`, the file's name and the revision's extension, as `S3ListingRepository` lists it ([api-s3.md](api-s3.md#buckets-and-keys)).
* **It is not `file_details.storage_key`**, which says where the bytes are and is nobody's address: it is never shown.
* **One key for all versions of a format**: the key alone reads the newest one. An older one is read with `versionId`, which is the external id
  already shown; a line on the page says so.
* **It changes when a folder or the file is renamed or moved**; the external id does not. The page says that too, so that nobody
  keeps the key where the id belongs.
* **Who sees it**: as the external id, `VIEW_FILE_EXTERNAL_ID` or `ADMIN`; no new permission. A person who was only given the file (13.25) sees no
  folder's name in it that the page does not already show them.

It is worked out in one place that the page, the webhooks' body and the listing agree with, and without a query per revision. A test: the key
the page shows, asked of `/s3`, answers with that file - with a Persian name, and after its folder was renamed.

### 13.24 The CSP header on every page — **done 2026-12-23**

**Done, enforced from the start**, with `FILEMANAGEMENT_CSP_MODE=report-only` for whoever wants to look first
([deployment.md](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only)). Scripts in the pages
carry a nonce, the `on...` attributes are listeners, Alpine is its CSP build ([ui.md](ui.md#what-the-content-security-policy-asks-of-a-page)),
and reports go to `POST /csp-report` and from there to the log ([arch.md](arch.md#the-content-security-policy)). Every kind of
page and its buttons were driven in a browser with the policy on. **Left**: styles still take `'unsafe-inline'`, which
Alpine's `x-show` needs; and with OIDC (13.23) `form-action` must name the provider if a sign-out posts to it. As it was
planned:

`Content-Security-Policy` tells the browser which scripts, styles and frames a page may load. Spring Security sends the
other protective headers already (`X-Frame-Options`, `nosniff`, HSTS over https; `Referrer-Policy` is set in
`SecurityConfig`); only the inline file previews send a CSP (`default-src 'none'`).

What stands in the way, counted on 2026-12-22: scripts written in the page in 12 templates, 34 `onclick` / `onchange` /
`onsubmit` attributes in 14, and Alpine.js in 21, whose ordinary build evaluates its expressions and so needs
`'unsafe-eval'` (its CSP build does not, but takes simpler expressions). Nothing is loaded from another site.

1. Send `Content-Security-Policy-Report-Only` and record what it would have blocked, for some weeks of ordinary use. The
   report endpoint is open to anybody: its size and rate are limited, and an address in a report may hold a share token.
2. What costs nothing, enforced at once: `object-src 'none'`, `base-uri 'self'`, `frame-ancestors` as `X-Frame-Options`
   is today, `form-action 'self'` (with OIDC of 13.23, a sign-out that redirects to the provider is tested against it).
3. The scripts out of the pages, or a nonce on each; the `on...` attributes turned into listeners; then Alpine's CSP build.
4. `script-src 'self'` enforced, with the PDF and image previews, the explorer and the IMS forms tried in a browser.

### 13.25 Who may see a file: the list of who reaches it, and files and folders given to chosen readers — **done 2026-12-24**

**Asked by the owner.** A document arrives from a company and is filed under that company, here and in the ERP. Who may see it? Those it is
addressed to - and which unit that is cannot be told from where it is filed. The same may be wanted of any file or folder. And of any of
them: which people, groups and units have access?

**What belongs here and what does not.** Who may see the document is this application's. The course of a letter - its registration number, its referrals and
answers - is the ERP's or the office automation's, and is not built here.

**What it does, and its rules**, are in [access.md](access.md#one-file-or-folder-given-to-somebody); what a client calls in
[api-v1.md](api-v1.md#access-given-to-people).

**Decided with the owner:**

| Question | Decision |
|---|---|
| Where what is given appears | **in its real place**, web and drive alike: the folders above it by name only, and in its folder that file alone. The names of those folders are seen - the price of it: where a folder's name is itself a secret, a file is not given from there |
| The network drive | the same as the web |
| The APIs | **access is given and taken back over v1 too** (asked while it was built; the plan had left it out). A key itself still reaches the folders it was granted and nothing else, on v1, v2 and S3 |
| A folder as well as a file | yes, with everything below it, for reading |

**As built, and where it differs from the plan:**

* **One table for files and folders**, `access_share` (`V3.40`), not `file_recipient` for files only.
* **A folder given is one more row of `GrantedFolderPath`**, so the searches, the lists, the reports and the drive answer it as they answer a role's grant. **A file given is
  a check of its own** (`requireOpenAccess`), called by name where a reading is meant; `requireReadAccess` was not widened, so what was forgotten stays closed.
* **The three planned steps came together**: found by the file list, the explorer, the tree, the content and metadata searches from the first day. `FolderReadScope.shares`
  and `files` say whether the reader has any; for everybody else each statement is, to the letter, what it was.
* **A person's own switch on each key** (`V3.41`): every v1 key holds the same fixed permissions, so without it each key made to file documents could also open them to anybody.
* **"Who has access" and the access report read one set of statements** (`AccessGrantReader`), and the report's reasons moved from Java to `messages.properties` with it.

**Measured** (`AccessShareScaleTest`, 100,000 files with a page of text each in 2,000 folders, milliseconds, 2026-12-24 on a developer's machine that was running
other things as well):

| | all of it, by a folder grant | nothing given | 100 files given | 5,000 | 20,000 | 20,000 to a role of 5,001 people |
|---|---|---|---|---|---|---|
| The file list | 235 | 9 | 83 | 197 | 223 | 260 |
| The file list, searched | 231 | 10 | 80 | 241 | 282 | 257 |
| The explorer's search | 108 | 14 | 74 | 210 | 221 | 230 |
| The explorer, a folder of 2,000 folders | 72 | - | 48 | 131 | 117 | 114 |
| The content search, a word on every page | 681 | 18 | 366 | 614 | 827 | 819 |
| The content search, a rare word | 713 | 14 | 115 | 284 | 300 | 237 |
| Shared with me | 5 | 5 | 15 | 70 | 138 | 138 |

"Who has access" to a file given to that role: 40 ms. The measuring found two faults that no other test showed, both mended: *a grant or a file given* written with an `OR`
read every grant again for each file (over eight seconds for a person given a hundred files), and is a union of ids now; and the planner took the files given for folders given,
and spent seconds compiling the statement (five seconds at 20,000), until each join said which of the two it wants.

**What stays true of it**: taken back is at once on the server; a copy already downloaded, or kept by Windows' own cache, is not taken back.

**Not in it**: hiding a file from who reads its folder (a deny - it would change the rule everything else stands on), write access to a single file, and recipients outside the
organisation (they have no account; a share link is for them). Whether the ERP or the office automation holds a letter's recipients is still to be found out:
whichever does calls the API.

---

## Phase 14 — Folder classes: a type on each folder, and access by type (2.17.0, agreed 2026-10-17)

**The need.** The ERP files each company's contracts through n8n as
`ERP/PartyCompany/<company>/Contract/<number>/`, a contract's own documents in `Documents/` and its
statements in `ContractState/<n>/` (the files moved there once by 2.16.1). The contracts department is to
read every contract's `Documents` and nothing else; finance every `ContractState`. A folder grant covers
one folder and what is beneath it, so that is one grant per contract, by hand, for ever - thousands. The
tree has one axis (company, then contract); the department works across it. What it lacks is the second
axis, the **type** of a folder - and a grant on a type.

**The model, as agreed step by step with the owner (2026-10-17).**

* A **class** (`folder_class`) is a folder's type: a name, a title, and three settings that are the class's,
  never a folder's - so two hundred companies are set once:
  * **container only** - files are refused directly in a folder of the class (on the web, v1, v2, S3,
    multipart, a move); its subfolders hold them. Files already there stay, and take new versions.
  * **its template** (`folder_class_child`): names, each with a label and a class. When a folder of the
    class is made - by a person, v1 or n8n through S3 - these are made in it at once, each with its class,
    and theirs in them.
  * **any other child**: a subfolder whose name is not in the template is made *without a class*, made
    *with a given class* (the containers: whatever is made under `Contract` is a contract), or *refused*.
* A folder carries **at most one class** (`folder.class_id`). **Nothing has a class until somebody gives it
  one**: after the upgrade every folder behaves exactly as before.
* A new folder's class comes **from its parent's class, never from its name alone**: a name in the parent
  class's template takes that child's class (compared as siblings' names are - folded); any other name
  follows the parent class's rule. A folder whose parent has no class has none. So
  `PartyCompany/<company>/Contract/<number>/Documents/x.pdf` sent by n8n for a company that does not exist
  yet makes the company (class `Company`, from `PartyCompany`'s rule), its `Contract` (from the company's
  template), the contract (from the container's rule), its `Documents` and `ContractState` (from the
  contract's template) - all in the upload's transaction, all or none.
* **A class grant** (`role_class_grant`): a role, a class, `READ` or `WRITE`, and optionally a **scope
  folder**. It covers a folder that lies within the scope (everywhere without one) and that has the class,
  or lies beneath a folder that has it. Grants **add up and never take away**: a person reaches what any
  folder grant or class grant gives. Roles only - not a person directly, not an API key (a key keeps its
  own folder grants); the fixed roles refuse them as they refuse everything.
* What changes a class is an administrator's by default: the classes themselves (`FOLDER_CLASSES_PAGE`,
  `SAVE_FOLDER_CLASS`, `DELETE_FOLDER_CLASS`), a folder's class and applying the rules to what exists
  (`SET_FOLDER_CLASS`, with write access on the folder) - giving a folder a class gives it to whoever
  holds a grant on that class. A class grant is a role edit (`SAVE_UPDATED_ROLE`).

**How access stays one answer everywhere, and fast.** Every list, search, report and listing asks "is this
folder under one of the reader's grants?" through `GrantedFolderPath`. A class grant is one row there too -
its scope's path (`/` without one) and its class. A folder carries **`class_path`**, the classes of the
folders above it and its own (`/3/9/`), derived like `key_path`: written at creation, rewritten for a
subtree by a move or a change of class, checked by `findRowsWhoseClassPathDisagrees`, and repaired at
start if a rollback left it behind. So the test stays one condition per grant row - `path LIKE g.path || '%'
AND class_path LIKE '%' || g.class_key || '%'` (`class_key` is empty for a folder grant) - and a role with
one class grant is one row, not one per contract: thousands of contracts cost a reader nothing per row.
In Java, `FolderAccess` takes a class grant as the paths it covers (the folders of the class within the
scope, and the scope itself when it lies beneath one) - the same set, needed to show the folders on the way
to them in the explorer - kept sorted, so each check is a lookup, not a scan. `FolderAccessConsistencyTest`
asks both, over a generated tree, for every folder.

**Rolling it out on what exists.** "Apply to what is below" on a folder: each folder below a classed one
that has no class gets the one the rules give it, and each classed folder gets the template folders it is
missing - shown first as counts (and what does not fit the rules), then run in the background a folder at a
time, re-runnable. A folder that has a class keeps it.

**As built (2.17.0), three decisions the plan above did not make.**

* **`class_path` is written by SQL only** after a folder is made (`updatable = false`): a move or a change of class
  rewrites it with one statement from the database's own values (`FolderRepository.rewriteClassPaths`). The random
  trees of `FolderClassAccessTest` found why - a folder read before a statement rewrote its subtree wrote the old
  value back on its next flush, and access is read off it. `ClassPathRepair` sets it right at every start, for what
  a rollback to 2.16.x made or moved meanwhile.
* **The folders on the way to a class grant are one set per statement** (`ReadScopeSql.grantedWithSignposts`): the
  ids on the paths of the folders of the class - a path names every folder above it. Asked folder by folder, the
  explorer's search took 12 s at five thousand contracts, then 0.6 s of which 0.59 was JIT (issue 125); now 25-55 ms.
* **A reader without a class grant runs the statements of 2.16** (`FolderReadScope.classes`): the grants read without
  class rows and the condition without the class test. Written as a second `LIKE`, that test made PostgreSQL think a
  reader's folders a two-hundredth of what they were, and plan the content search for a reader of half the folders
  from them - 34 s where it took 0.3 (`ContentSearchScaleTest`). For a reader with one it is `strpos(class_path,
  class_key) > 0`, estimated sanely: the same search by class 38-294 ms.
* **The role grants and the class grants are one statement** (`FolderRepository.findGrantsThroughRoles`), so a
  request still resolves its access in two, as `LargeTreeTest` pins - the class grants as the paths they cover,
  kept sorted in `FolderAccess` (each check a lookup among five thousand).

### Follow-ups met while setting the classes up (for 2.17.1) — **done (2.17.1)**

Found by the owner on the first use of the classes page (2026-10-17); none changes what a class does. All four are in
2.17.1 - the template folder without a class included (`V3.18`), and the class itself left out of its own template's
list, which is what produced the cycle in the first place:

* **Rows added to a template without saving between.** The form offers a class's own template folders and three
  empty rows; a fourth means saving and editing again. An "add a row" button, unbounded (the server's cap stays 50).
* **A clearer refusal of a template cycle.** The message names the class; it should name the template folder that
  closes the cycle, and say what to do - make that folder's class first, lower down. The usual cause: a class made
  before the classes of its template, its own name the only one in the list, and chosen.
* **A hint above the form**: classes are made from the bottom up - a template names classes that already exist.
* **A template folder without a class** (decide when doing it - it is a convenience, not a need): today each template
  folder must name a class, so a folder made only for order (a contract's `Misc`) needs an empty class of its own.
  Allowing none makes the folder unclassified - reached only through grants above it; `FolderClassRules`,
  `makeTemplate`, `FolderClassAssignment.compute` and the cycle check each learn a template folder of no class.

**Not in 2.17.0**, each a step of its own when asked: a page of everything of one class ("all contracts"),
the class as a condition of the advanced search, a queue of folders left without a class, class grants for
API keys, the access report (13.7). The tag mirror (`tag`, `file_tag`) is untouched.

---

## Phase 15 — Towards managing content, not only files — **an idea, assessed 2026-12-22; not decided, not started**

Asked by the owner: should this become a content management system, by what path, and for what?

**The answer: an internal portal and enterprise content management, yes; a website builder, no.** What is hard in the
first is already here - versions, folder and class access, approval (Phase 8), search in the contents, metadata, the
recycle bin, an audit trail, an API, webhooks. Themes, plugins and page layout are a product of their own that ready-made
tools do better, and none of it helps the people who use this one.

| Step | What | What it is for | Builds on |
|---|---|---|---|
| 15.1 | **A page as a kind of document**: text written in an editor here, kept as a file's revision - its folder, versions, access, search and approval are a file's | a knowledge base, guides, frequently asked questions, a procedure read on the screen | files, Phase 11 |
| 15.2 | **Publishing**: from a date, until a date, "I have read this" recorded for each person, the list of who has not | announcements, circulars, IMS documents made known to those they bind | notifications, Phase 8 |
| 15.3 | **Kinds of content with fields of their own**, and a form to fill them | contracts, minutes, projects | metadata (12.2, 12.3), folder classes (Phase 14), the forms of Phase 8 |
| 15.4 | **A read-only API of what is published** | the company's website, APEX, a mobile application - each drawing it in its own way | API v1, keys |

**What must hold.**

* **Text a person writes is cleaned on the server** against a list of allowed tags before it is stored, and again when
  shown: a page with a script in it runs as whoever opens it. Today a document's text is never written as HTML
  (`th:text`), and 15.1 would be the first exception.
* **What is public is served apart from the internal application** - 15.4 answers published content only, to a key kept
  to it - so that a mistake in a folder grant cannot publish a document.
* A page is a file: no second store, no second model of access, no second history.

**Not to build**: themes, plugins, a drag-and-drop page builder, several people typing in one document at once (an
office server beside this one, if that is ever wanted).

**When.** After the present release and the IMS module are settled in use, and after 11.7, which every step here leans
on. Then 15.1 alone, for one unit, as a trial; the rest only if that unit uses it.

---

## Phase 16 — A chat over the documents (RAG) — **assessed 2026-12-24; not decided, not started**

Asked by the owner: is what this application reads for its search a good source to embed later, for a chat bot that answers from the
documents? **Yes: the text is here, nothing needs to be read or recognised again to begin.** What it lacks is below.

**What is ready**

* `file_content_page.text` is the text **as read**. It is what to embed - never `search_text`, which is folded for comparing.
* A PDF is kept page by page, a presentation by slide, a workbook by sheet: an answer can name the file and the page.
* `source` tells text from OCR, so an answer resting on a scan can say so.
* The version, the folder, the metadata and who may read stand beside every text, and a purge removes it.

**What is missing**

| | What | Why |
|---|---|---|
| 16.1 | **Passages**: a text cut into parts of a few hundred words, at headings and paragraphs, each with its file, version and page | a Word document is kept as one text, a page may hold several subjects |
| 16.2 | **Structure** - [11.8](#reading-better--118-assessed-2026-12-24-step-2-done), step 1 | without its columns a table is a row of numbers, and an answer from it a guess |
| 16.3 | **The reading measured** - 11.8, steps 2 and 3 | what OCR misread, the chat repeats with confidence |
| 16.4 | **Which documents**: the latest version only; no superseded or withdrawn IMS revision; none that failed, was cut short or is in the bin | an answer from an old procedure is worse than none |
| 16.5 | **Embeddings** in this PostgreSQL (`pgvector`, which the server has to have installed), written behind the reading as `ContentIndexer` works; each with the model and version that made it, since changing the model means making all of them again | access, deletion and versions stay in one place; a store of vectors beside it would have to be kept in step |
| 16.6 | **Both searches together**: by meaning, and today's by words | by meaning finds "maternity leave" where the text says "holiday for mothers"; by words is the better one for a contract's number, a code, a name |
| 16.7 | **Asked as the person who asks** | below |

**The one that must not be got wrong is 16.7.** API v1 takes a key, and a key reaches the folders it was granted, whoever is behind it: a
chat given one key would show each person whatever the key can read. So the search for passages runs here, with the person's own scope in the statement and before any bound
(`GrantedFolderPath`), as every search does - the chat a page of this application, or a service that proves who is asking. Never
by reading passages with a wide key and leaving it to the model to hold back.

**If the chat is outside** it needs from the API what it lacks today: the full text of a page (`content-search` answers a snippet), and
an event for "this file has been read" - the webhooks tell of an upload, before its text exists.

**Models**: if documents must not leave the organisation, the embedding model and the one that answers both run inside it. An
answer always names the files and pages it came from, and a question nothing was found for is answered so. Neither questions nor passages are logged.

**The order**: 11.8's step 2, then its step 1; then a trial of 16.1, 16.4 - 16.7 on **one** folder of sound text documents, with thirty to fifty real questions
whose right answers a person has written down; the rest of the archive only if that trial answers them well.

---

## Cross-cutting acceptance criteria

Nothing in this roadmap is finished until, for every phase:

* `./mvnw verify` is green in CI with no hand-provisioned infrastructure;
* the smoke test proves the context starts;
* no secret is committed;
* `/actuator/health` reflects the real state of the database and the blob store;
* the phase's entries in [issues.md](issues.md) are struck off, and any newly discovered ones added;
* every list a page draws that grows with use is paged, or capped with a link to the paged page - a size from a URL
  through `PageRequests`, never a list read whole to be cut in Java (issue 127 holds the two that are not yet).

---
