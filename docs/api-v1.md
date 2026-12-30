# API v1 — the guide for a client

The machine-facing API the PL/SQL (Oracle APEX) clients call: upload a file, download a revision,
delete a revision, since 2.13.0 read, set and search the metadata of files and folders - and, after 2.19.0, [say who may read a file or a
folder](#access-given-to-people) and [take a folder as one ZIP](#a-folder-as-one-zip). This is the contract as a client sees it. **Since 2.4.0 every path takes the
external ids only** - the clients moved over from the numbers, and the numbers are refused. How it is built is in [arch.md](arch.md#6-http-layers); the S3-style
API for API keys is v2, also there.

## Signing in

**`Authorization: Bearer fmk_…`**, an API key (`/api-keys`), which reaches only the folders it was granted. Nothing
else signs in, in v1 or v2: since the release after 2.19.0 a user name and a password (HTTP Basic) are `401`, right
or wrong, and are not even compared - unless the operator named that account for the time it takes to move
([`FILEMANAGEMENT_API_PASSWORD_ACCOUNTS`](deployment.md#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only)). A client that still sends them is on `/settings/sign-ins` with the name it used
and «API فقط با کلید API در دسترس است». The `API_*` permissions are the keys' own; given to a role they open nothing here.

A request without a key is `401` with a `WWW-Authenticate: Bearer` challenge, never a redirect to
the login page. `GET /api/v1/files/health-test` answers `hello from endpoint` - a liveness probe
that also proves the key still works.

## Two ids for everything

Every file and every revision (one version in one format) has two ids:

| | the number | the external id |
|---|---|---|
| file | `fileId` | `fileExternalId` |
| revision | `fileDetailsId` | `fileDetailsExternalId` |
| looks like | `42` | `3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d` |
| given | at upload, forever | at upload, forever (since 1.8.0; files stored before were given one then) |

**Every path segment that takes an id takes the external id**, a UUID in any case - and since
2.4.0 nothing else. From 1.8.0 to 2.3.0 it took either, while the clients moved over; they have.
The external id cannot be guessed or counted through, does not depend on this database's
numbering, and is never given to another row - a number can be, once its row is deleted
([issue 98](issues.md#98-the-cut-over-set-each-sequence-after-the-largest-id-left-so-the-ids-of-the-last-deleted-rows-are-handed-out-again--s2)).
It is a name, not a permission: the folder check is the same.

A segment that is not a UUID - **a number included** - is `400` with `"title": "InvalidParameter"`,
naming the parameter and not echoing the value; for a number, the `detail` adds that the parameter
takes the external id (`invalid value for parameter 'fileDetailsId': it takes the external id (a
UUID), not the numeric id`). An external id no file or revision has is `404`.

The numbers are still **answered**: the upload returns `fileId` and `fileDetailsId` beside the
external ids, a delete answers the revision's number as `id`, and every download sends
`X-File-Details-Id`. They are for a client's own records and logs; they cannot be sent back.

## Endpoints

| Method | Path | Permission | Answers |
|---|---|---|---|
| GET | `/api/v1/files/health-test` | `API_HEALTH_TEST` | `200`, text |
| POST | `/api/v1/files` (multipart) | `API_SAVE_NEW_FILE` | `200` and the ids (below) |
| GET | `/api/v1/files/file-details/{fileDetailsId}/download` | `API_DOWNLOAD_FILE` | the revision's bytes |
| GET | `/api/v1/files/file-info/{fileInfoId}/file-details/{fileDetailsId}/download` | `API_DOWNLOAD_FILE` | the same; the file's id is only checked for its form |
| GET | `/api/v1/files/file-info/{fileInfoId}/download` (`?version=`, `?format=`) | `API_DOWNLOAD_FILE` | the file's latest version, or the one named (1.9.0) |
| DELETE | `/api/v1/files/file-details/{fileDetailsId}` | `API_DELETE_FILE_DETAILS` | `200` `{"outcome":"DELETED"}`; the last revision takes the file with it |
| DELETE | `/api/v1/files/file-info/{fileInfoId}/file-details/{fileDetailsId}` | `API_DELETE_FILE_DETAILS` | the same; the two must name the same file, or `404` |
| GET | `/api/v1/files/file-info/{fileInfoId}/metadata` | `API_GET_METADATA` | the file's metadata - [Metadata](#metadata-2130) |
| PUT | `/api/v1/files/file-info/{fileInfoId}/metadata` | `API_SET_METADATA` | set, replace or clear it |
| GET, PUT | `/api/v1/files/file-details/{fileDetailsId}/metadata` | the same two | one revision's |
| GET | `/api/v1/files/search?metadata=…&folderMetadata=…` | `API_SEARCH_METADATA` | files by their metadata, or their folders' |
| GET, PUT | `/api/v1/folders/{folderId}/metadata` | `API_GET_METADATA`, `API_SET_METADATA` | a folder's metadata |
| PATCH | the three metadata addresses above | `API_SET_METADATA` | change some keys and leave the rest - [Metadata forms](#metadata-forms) |
| GET | `/api/v1/metadata-forms`, `/api/v1/folders/{folderId}/metadata-form` | `API_GET_METADATA` | the fields a folder's documents must or should carry |
| GET | `/api/v1/metadata-forms/{folderClass}/{file or folder}/defects` | `API_SEARCH_METADATA` | what does not fit its form |
| GET | `/api/v1/folders/{folderId}/undescribed` | `API_GET_METADATA` | its children without metadata, newest first |
| GET | `/api/v1/folders/search?metadata=…` | `API_SEARCH_METADATA` | folders by their metadata |
| GET, POST | `/api/v1/files/file-info/{fileInfoId}/access` | `API_GET_ACCESS`, `API_GIVE_ACCESS` | who was given the file; give it to a person, a role or a unit - [Access](#access-given-to-people) |
| DELETE | `/api/v1/files/file-info/{fileInfoId}/access/{shareId}` | `API_GIVE_ACCESS` | take it back |
| GET, POST | `/api/v1/folders/{folderId}/access` | the same two | the same, of a folder and everything below it |
| DELETE | `/api/v1/folders/{folderId}/access/{shareId}` | `API_GIVE_ACCESS` | take it back |
| GET | `/api/v1/folders/archive?path=bucket/folder/…` | `API_DOWNLOAD_FILE` | the folder and everything below it as one ZIP, by its path - [A folder as one ZIP](#a-folder-as-one-zip) |
| GET | `/api/v1/folders/{folderId}/archive` | `API_DOWNLOAD_FILE` | the same, by the folder's number |

The paths keep their parameter names, and **`{fileInfoId}` is the file's external id
(`fileExternalId`), `{fileDetailsId}` the revision's (`fileDetailsExternalId`)**. For example,
`DELETE /api/v1/files/file-details/9a0b1c2d-3e4f-4a5b-9c6d-7e8f9a0b1c2d`.

### Upload

`POST /api/v1/files`, `multipart/form-data`:

| Field | |
|---|---|
| `multipartFile` | the file; its name is the stored name, and must carry an extension |
| `description` | optional (stored as empty string when omitted) |
| `folderId` | the folder, by number; required |
| `public-file` | `1` or `true` to list it on the public files page, **with a key that may publish** ([below](#a-public-upload)). **Anything else, absent included, keeps it private** (since 1.7.0; before, it was public unless `0`) |
| `metadata` | optional (2.13.0): what is known about the document that it does not say, as a JSON object - `{"contractNo":"C-5678","party":{"code":"P-1234"}}`. Checked as [Metadata](#metadata-2130) says; a document the rules refuse refuses the upload, and nothing is stored |

**Which kinds and sizes may be uploaded.** The system-wide upload policy (`/settings/upload`) - unless the key has a policy
of its own (2.16.0, roadmap 12.7: chosen on the key's page, the kinds and a size for each), and then that
alone. Whoever made the key: not its creator's roles', and an administrator's key is no exception. A
kind the policy does not allow, or a file above its size, is a `400` whose `detail` names it.

#### A public upload

After 2.19.0, `public-file=1` asks for a switch on the key: «عمومی کردن فایل هنگام بارگذاری (public-file)» on the key's page
(`/api-keys`), which an administrator ticks. Without it the upload is refused and nothing is stored:

```json
{ "title": "PublishNotAllowedException", "status": 403, "detail": "… public-file …" }
```

* **A key made before the upgrade has it already** - every `V1` key there was, whether or not it had ever published. Its client changes
  nothing. Take it from the keys that never publish.
* **A key made after the upgrade does not**, until it is ticked. A replacement for a revoked key takes what the old one had.
* An upload without `public-file`, or with `0`, never asks for it.
* `403` here is a setting, not a passing failure: sending the same request again is refused again.

#### What an upload answers

```json
{
  "fileId": 42,
  "fileDetailsId": 97,
  "fileExternalId": "3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d",
  "fileDetailsExternalId": "9a0b1c2d-3e4f-4a5b-9c6d-7e8f9a0b1c2d",
  "checksumSha256": "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
  "fileName": "report.pdf",
  "fileExtension": "pdf",
  "contentType": "application/pdf",
  "description": "...",
  "metadata": {"contractNo": "C-5678", "party": {"code": "P-1234"}}
}
```

`metadata` is in the answer when the upload sent one (2.13.0).

The first two fields are as they always were; the three in the middle arrived in 1.8.0 and are
only additions, so a client that reads fields by name is unaffected. **Keep
`fileDetailsExternalId`** (and `fileExternalId`, to download a file's latest version): they are
what the downloads and the deletes take. Refusals: `400` for a type
the uploader may not store, a file larger than their limit, bytes that are not what the
extension says, a name that cannot be stored or a missing field (the `detail` says which);
`409` for a name the folder already holds (compared the way the search folds names: `گزارش‌ها`
and `گزارشها` are one name).

### Downloading by the file's id

`GET /api/v1/files/file-info/{fileInfoId}/download` - for a client that keeps the file's id and
not a revision's:

* **the version**: the file's latest, unless `?version=N` names another;
* **the format**: the version's only one, unless `?format=pdf` picks one (without case, `.PDF`
  too). A version with several formats and no `?format=` is `400`, and the `detail` lists them -
  it never picks one for you;
* a version or a format the file does not have is `404`, and the `detail` says what it has
  (`its latest is 3`, `it has: docx, pdf`); `?version=0` is `400`.

### What every download answers

The bytes, as an attachment under the stored name (`Content-Disposition` with an RFC 6266
`filename*`, so a Persian name arrives intact), the type the extension says, and which revision
was served:

| Header | |
|---|---|
| `X-File-External-Id` | the file's external id |
| `X-File-Details-Id` | the revision's number |
| `X-File-Details-External-Id` | the revision's external id |
| `X-File-Version` | its version |
| `X-Checksum-SHA256` | lower-case hex SHA-256 of the stored bytes - absent only for a revision stored before 1.8.0 that the start-up backfill could not read |

A client can compare `X-Checksum-SHA256` with the SHA-256 of what it received. A **`HEAD`** to
any download answers the same headers, with the file's size as `Content-Length`, and no body -
the server does not read the file for it.

A person can read a revision's external id off the file page too, with a copy button, when their
role holds `VIEW_FILE_EXTERNAL_ID` (the group "دیدن شناسهٔ خارجی نسخه‌ها"; ADMIN holds it) - for
setting up an integration by hand.

### Metadata (2.13.0)

A **document of metadata** is a JSON object: what an integration knows about a document - the ERP's
attachment id, a contract's number, a party's code and name - or about a folder, such as who
`ERP/P-1234/` is. Any keys; values of any JSON type, nested. One per **revision** of a file (a file's
is its newest revision's, and a new version sent without one through v1 or the pages takes it),
one per **folder**.

| Rule | |
|---|---|
| an object at the top | an array, a string or a number is refused |
| size | at most 16 KB as compact UTF-8 (`filemanagement.metadata.max-bytes`) |
| depth | at most 5 levels of objects and arrays, the document itself the first (`max-depth`) |
| keys | 1-100 characters, no control character; a key given twice is refused |
| numbers | kept as written (never rounded), at most 1000 characters written out - `1e999999` is refused |
| none | `{}` - sent, it clears the document |

A refused document is `400`; the `detail` names the rule, never the content. Metadata is read with
the file or folder: `READ` on its folder; it is written with `WRITE` there. A personal folder's is
its own user's; the root and `Profiles` take none. **It is never logged**, and every change is in
the file's history (or the folder's) with the document before and after.

**Reading** answers the document and its tag, also in the `ETag` header:

```http
GET /api/v1/files/file-info/3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d/metadata

200  ETag: "4c1e…"
{"fileId": 42, "fileExternalId": "3f2b…", "fileDetailsId": 97,
 "fileDetailsExternalId": "9a0b…", "version": 3, "fileExtension": "pdf",
 "metadata": {"contractNo": "C-5678"}, "etag": "\"4c1e…\""}
```

`metadata` is `null` for none. A folder's: `GET /api/v1/folders/{folderId}/metadata` -
`{"folderId", "name", "metadata", "etag"}`.

**Writing** is a `PUT` of the document as the body (`Content-Type: application/json`): on a file it
goes to every format of its newest version; on a revision to that one; on a folder to the folder.
**Conditioned, so nothing is overwritten unknowingly:**

| Header | The write is done only… | Otherwise |
|---|---|---|
| `If-None-Match: *` | where there is no document yet - **filling in what is missing** | `412`, nothing changed |
| `If-Match: "<etag>"` | if the document is still the one read | `412`, nothing changed - read again |
| neither | always: a plain replacement, recorded | |

Two writers at once are taken one after the other: the second waits for the first and then answers to
what it wrote - two integrations both filling in what is missing never both write it. The tag is of
the document itself (keys sorted, no space), so the one read back is the one to send.

So an integration that adds metadata to files or folders created without it - by their external id,
or the folder's id - sends `If-None-Match: *`, and never overwrites what a person has written since:

```http
PUT /api/v1/files/file-info/3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d/metadata
If-None-Match: *
Content-Type: application/json

{"source": "erp", "attachmentId": 99812}
```

```http
PUT /api/v1/folders/1234/metadata
If-None-Match: *
Content-Type: application/json

{"fullName": "علی رضایی", "nationalCode": "0012345678"}
```

The answer is the document as stored, its new tag, `changed` (false when it was the same document),
and the revisions written. An empty body is `400`: clearing is `{}`, never an accident.

**Searching** is by containment: a hit holds every key asked for, with that value - a nested part
or an array member included; values compare exactly (`"1500"` is not `1500`):

```http
GET /api/v1/files/search?metadata={"contractNo":"C-5678"}
GET /api/v1/files/search?folderMetadata={"nationalCode":"0012345678"}
GET /api/v1/folders/search?metadata={"nationalCode":"0012345678"}
```

(the query parameter URL-encoded; the request log shows it as `metadata=***`.) `metadata` matches a file's current document; `folderMetadata`
any folder above the file, at any depth - "every document of the person whose national code is X" -
and only a folder the caller may read itself: a key granted `ERP/P-1234/contracts/` alone cannot find
the files there by `P-1234`'s document; both may be given. Only what the caller may read, newest first, `page` from 0 and `size` up to 200,
answered as `{"items": [...], "page", "size", "hasNext"}` - no total. Served by indexes, whatever the
number of files.

**What is still to be described**: `GET /api/v1/folders/{folderId}/undescribed` lists the folder's
children without metadata, newest first, paged the same way - the person folders the ERP's uploads
made under `ERP`, before anyone has written who each is.

**Ranges** (after 2.19.0): `metadataRange` and `folderMetadataRange`, beside or instead of the two above and on the folders' search and
the [content search](#searching-the-text-of-files-and-the-rest-2150-2160) too - keys whose number or day lies between two ends, both included, either left out:

```http
GET /api/v1/folders/search?metadataRange={"end_date":{"from":"2027-01-01","to":"2027-02-28"}}
GET /api/v1/files/search?metadata={"status":"signed"}&metadataRange={"amount":{"from":1000000}}
```

At most ten keys. An end is a number or a day, `2027-01-10` or in Jalali `1405/10/20`. Only a key at the top of the document is found so, and
only where its value is a number, a day, or text that is wholly one of them.

### Metadata forms

After 2.19.0, an administrator can give a **folder class** a form for the metadata of its folders and another for the files below them: the keys,
the kind of each, which are compulsory. **Without a form nothing here changes.** With one, an upload, a new version with metadata, a `PUT` and a
`PATCH` are held to it:

* **`WARN`**: whatever fits or not is stored; what does not is on the list of defects.
* **`REQUIRE`**: what does not fit is a `400`, nothing stored, with **every** field at fault in `fields`:

```json
{ "title": "MetadataFormException", "status": 400,
  "detail": "the metadata does not fit the form of its folder's class: contract_no is required; amount is not a number",
  "fields": [ {"key": "contract_no", "title": "شماره قرارداد", "problem": "REQUIRED", "message": "…"},
              {"key": "amount", "title": "مبلغ", "problem": "NOT_NUMBER", "message": "…"} ] }
```

Branch on `problem`; `message` is English, for a log, and `title` is the field's name as people see it. A value sent is never repeated. A key the form does not name is accepted. A value that means the
form's kind is stored as that kind: `"1500"` in a number field as `1500`, `1405/10/05` in a date field as `2026-12-26` - so the document in the
answer may differ from the one sent. An upload without `metadata` at all is held to the form as well.

**What to send** is read before the upload. The form of files is that of the nearest folder above that has one:

```http
GET /api/v1/folders/1234/metadata-form

{"folderId": 1234,
 "files":  {"folderClass": "documents", "title": "مدارک", "of": "FILE", "mode": "REQUIRE",
            "fields": [{"key": "kind", "title": "نوع سند", "type": "CHOICE", "required": true, "options": ["اصل", "کپی"]}]},
 "folder": null}
```

`files` is for a file in that folder, `folder` for the folder's own document; `null` where there is none.

**`PATCH`** changes some keys and leaves the others (a JSON merge patch, RFC 7396: a key with `null` is taken out), on a file, a revision or a
folder, with `If-Match` as a `PUT` has:

```http
PATCH /api/v1/folders/1234/metadata
Content-Type: application/json

{"end_date": "2027-03-01", "note": null}
```

**What does not fit**, a page at a time, of what the key may read - for an integration that puts right what was there before the form:
`GET /api/v1/metadata-forms/contract/folder/defects` answers `{"items": [{"id", "problems": [{"key", "title", "problem", "message"}], …}], "page", "size", "hasNext"}`.

### Searching the text of files, and the rest (2.15.0, 2.16.0)

`GET /api/v1/files/content-search?q=...` - files by the text inside them, read by Apache Tika: a PDF's
pages (a scanned page's words too, by OCR, Persian and English), a Word document, the slides of a
presentation, the sheets of a spreadsheet. Needs `API_SEARCH_FILE_CONTENTS` - an API key holds it
by itself, as it holds the download - and a `404` while the installation has the search switched off.
Only files the caller may read are found - a key, only in its own folders.

| Parameter | |
|---|---|
| `q` | the words: every one required, each somewhere in the file - on any of its pages, or in its name - as the beginning of a word (`کتاب` finds `کتاب‌ها`); a plural finds its singular, and `کتاب خانه` finds `کتابخانه`. A part in double quotes is a phrase: its words in that order, on one page, in no other form. Arabic `ي`/`ك`, `ة`/`ۀ`, Persian or Arabic digits and the half-space make no difference. At most 200 characters, 12 words |
| `name` | a fragment of the file's name, compared as the file list compares it (2.16.0): case, the half-space and Arabic letters make no difference, `%` and `_` are characters |
| `folderId` | the folder, by number, **and every folder below it** (2.16.0). A folder the caller may not read is no results, as one that does not exist is |
| `metadata` | a JSON object the revision's metadata must hold (2.16.0) - each key with that value exactly; `"1500"` finds `1500` and the other way round, `"true"` the boolean; a key `a.b` finds `{"a.b": ...}` and `{"a": {"b": ...}}`. At most 10 keys; checked as an upload's metadata is |
| `folderMetadata` | the same, held by the file's folder or any folder above it (2.16.0) - "the files of the person whose national code is X". A folder the caller may not read itself is never matched |
| `metadataRange`, `folderMetadataRange` | the same two by a range of numbers or days ([Ranges](#metadata-2130), after 2.19.0) |
| `type` | kinds, by extension - `pdf`, or `pdf,docx`, or the parameter repeated; at most 20 (2.16.0) |
| `from`, `to` | the days the revision was uploaded in, `yyyy-MM-dd`, **Gregorian**, in the installation's time zone; `to` included. A year before 1900 is a `400` - a Jalali date (`1403-07-01`) is not read as the year 1403 (2.16.0) |
| `sort` | `relevance` (the default: the best match first, newest without words), `newest`, `oldest` (2.16.0) |
| `allVersions` | `true` to search every version of a file; otherwise its latest version (every format of it) |
| `page`, `size` | a page at a time, `size` at most 200 (20 by default) |

Every parameter is optional, and those given are all required together; at least one of `q`, `name`,
`folderId`, `metadata`, `folderMetadata`, `type`, `from` or `to` - none is a `400`. Without `q` the
answer is the files themselves, newest first, with no pages.

```json
{"items": [{"fileId": "0b6f...", "fileNumber": 41, "fileName": "report", "fileDetailsId": "7c1e...",
            "fileDetailsNumber": 97, "version": 2, "latestVersion": true, "extension": "pdf",
            "folderId": 12, "folderName": "P-1234", "folderTrail": ["ERP", "P-1234"], "nameMatched": false, "matchedPages": 5,
            "pages": [{"page": 3, "unit": "PAGE", "label": null, "source": "TEXT",
                       "snippet": "... بر اساس قرارداد اجاره شماره ...", "matches": [[12, 7]]}],
            "metadata": {"status": "signed"}}],
 "page": 0, "size": 20, "hasNext": false, "limited": false, "didYouMean": null}
```

* `pages` - the first three pages the file matched on, in page order; `matchedPages` counts them all.
  A file found by its name alone has none: `nameMatched` is `true`, `pages` empty, `matchedPages` `0`.
  `unit` is `PAGE` (a PDF's page, from 1), `SLIDE`, `SHEET` (its name in `label`) or `WHOLE` (a document
  without pages, `page` 0). `source` says where the text came from: `TEXT`, `TEXT_REVERSED` (a text layer
  stored backwards, put right), `OCR` (recognised from the page's image - a word or two may be off), or
  `BOTH`.
* `snippet` is a few lines of the page; `matches` the `[offset, length]` of each word found in it.
* `folderTrail` - the folders from the top down to the file's (2.16.0). `metadata` - what the
  revision's metadata holds for the keys `metadata` asked, as text; `{}` when none was asked.
* `limited: true` - with `sort=relevance`, the words are on more than 20,000 pages, and the results come from the newest of
  them: add a word to narrow the search. In any other order nothing is left out.
* `didYouMean` - when little was found, the same words with what looks misspelled put right, if a search for them finds
  something the caller may read; otherwise `null`. It is offered, not searched.
* A file is found only once its text has been read - minutes after an upload, longer for a long scan.
  `q` empty, or nothing in it a word: `400`.

### Errors

Every failure is an RFC 9457 problem document, `application/problem+json`:

```json
{ "type": "…", "title": "InvalidDataException", "status": 400, "detail": "…", "instance": "/api/v1/…" }
```

`detail` is English and meant for a log, not for a person. A client should branch on the status
code - `400`, `401`, `403` (no permission, or no access to that file's folder), `404`, `409`,
`412` (a metadata write whose condition failed), `429` (too many ZIPs at once), `413` (above the upload cap - the server's, or the lower one an administrator set for v1), `503` - and not on
the wording, which may change.

**`503 Service Unavailable` means "send it again later"** (2.7.1): the request was fine, and the
file storage behind it did not answer, or the server has no temporary room for the file while others are being sent
(`title` `UploadSpace`) - with a `Retry-After` header in seconds (`30`, `60`). An upload
answered 503 was not stored: no row, no file; sending it again is safe. Before 2.7.1 the same
failure was `417 Expectation Failed`, which reads as the client's mistake and is not worth retrying.

## Access given to people

After 2.19.0. **Which person, which role or which unit of the organisation may read one file, or one folder** - said by the system that knows:
the one that files a letter knows whom it is addressed to. It files the letter where it belongs and gives it to those people, who then open
it on the web, in the network drive and in the search, though they do not read its folder. The rules are in
[access.md](access.md#one-file-or-folder-given-to-somebody).

| To | `recipientType` | `recipient` | Who that is |
|---|---|---|---|
| one person | `PERSON` | the username | that account, while it is enabled |
| a group of people | `ROLE` | the role's name | whoever holds the role, at the moment of reading. **A role is this system's group**: there is no other kind |
| a unit of the organisation | `UNIT` | the unit's code | the unit's own people; with `"includeSubUnits": true` those of the units below it too |

Names and codes are compared without case. One request gives to one recipient: for three people and a unit, send four.

### Before the first call

1. An administrator ticks «دادن دسترسی فایل و پوشه به شخص، نقش یا واحد سازمانی» on the key's page. It is off for every key, old and new; without
   it all six requests below are `403`.
2. The key holds `WRITE` on the file's folder, or on the folder itself - what it needs to file something there anyway.
3. The installation enforces folder access (`FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true`). Where it does not, everybody reads everything already:
   the requests are answered as usual, and change nothing for anybody.

### The six requests

| | A file (its `fileExternalId`) | A folder (its number) and everything below it, now and later |
|---|---|---|
| give | `POST /api/v1/files/file-info/{fileInfoId}/access` | `POST /api/v1/folders/{folderId}/access` |
| who was given it | `GET /api/v1/files/file-info/{fileInfoId}/access` | `GET /api/v1/folders/{folderId}/access` |
| take back | `DELETE /api/v1/files/file-info/{fileInfoId}/access/{shareId}` | `DELETE /api/v1/folders/{folderId}/access/{shareId}` |

The body of a `POST`, `Content-Type: application/json`, the same for a file and a folder:

| Field | | |
|---|---|---|
| `recipientType` | required | `PERSON`, `ROLE` or `UNIT`, in capitals |
| `recipient` | required | the username, the role's name or the unit's code |
| `includeSubUnits` | optional | for a unit: the units below it too. Not sent is `false`; for a person or a role it means nothing |
| `expiresAt` | optional | when it ends, in the future, an ISO-8601 instant (`2027-03-20T20:30:00Z`). Not sent, or `null`: no end |
| `note` | optional | why, at most 500 characters; the recipient reads it in the notification |

### Examples

**A file to one person, until a time:**

```bash
curl -X POST "https://files.example.org/api/v1/files/file-info/3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d/access" \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -d '{"recipientType": "PERSON", "recipient": "a.rezaei", "expiresAt": "2027-03-20T20:30:00Z", "note": "نامهٔ شمارهٔ ۱۲۳۴"}'
```

```json
201
{"id": "0d1c7a52-…", "recipientType": "PERSON", "recipient": "a.rezaei", "recipientTitle": "علی رضایی",
 "includeSubUnits": false, "expiresAt": "2027-03-20T20:30:00Z", "ended": false, "note": "نامهٔ شمارهٔ ۱۲۳۴",
 "givenBy": "admin", "givenByKey": "ERP", "givenAt": "2026-12-24T09:12:03Z"}
```

**The same file to a group** - everybody who holds the role `ACCOUNTANTS`, for good:

```json
{"recipientType": "ROLE", "recipient": "ACCOUNTANTS"}
```

**A folder to a unit and the units below it** - `POST /api/v1/folders/1234/access`:

```json
{"recipientType": "UNIT", "recipient": "FIN", "includeSubUnits": true}
```

**Who was given it** - `GET …/access` answers an array of the same objects, newest first, those that have ended too (`"ended": true`); `[]` for
nobody:

```json
[{"id": "7be0…", "recipientType": "UNIT", "recipient": "FIN", "recipientTitle": "امور مالی", "includeSubUnits": true, …},
 {"id": "0d1c…", "recipientType": "PERSON", "recipient": "a.rezaei", "recipientTitle": "علی رضایی", …}]
```

It is what was **given to this file, or to this folder** by a request like the one above or on the page. It is not everybody who can read it: who
reads a file through its folder - a role's grant, a class, a folder given further up - is not in it. The whole answer is for people, in the
dialog «دسترسی‌ها» of the file's page and of the explorer.

**Taking it back** - with the `id` of the share, not the recipient's name; `204`, and `404` once it is gone:

```bash
curl -X DELETE "https://files.example.org/api/v1/files/file-info/3f2b1c4d-…/access/0d1c7a52-…" -H "Authorization: Bearer $KEY"
```

**From Oracle APEX**, after an upload: `fileExternalId` is in the upload's answer. (The key is read from an application item here to keep the
example short; a Web Credential, `p_credential_static_id`, is the better place for it.)

```sql
DECLARE
  l_body   CLOB;
  l_answer CLOB;
BEGIN
  APEX_JSON.initialize_clob_output;
  APEX_JSON.open_object;
  APEX_JSON.write('recipientType', 'PERSON');
  APEX_JSON.write('recipient', :P1_USERNAME);
  APEX_JSON.write('note', :P1_LETTER_NO);
  APEX_JSON.close_object;
  l_body := APEX_JSON.get_clob_output;
  APEX_JSON.free_output;

  APEX_WEB_SERVICE.g_request_headers.DELETE;
  APEX_WEB_SERVICE.g_request_headers(1).name  := 'Authorization';
  APEX_WEB_SERVICE.g_request_headers(1).value := 'Bearer ' || :G_FILES_KEY;
  APEX_WEB_SERVICE.g_request_headers(2).name  := 'Content-Type';
  APEX_WEB_SERVICE.g_request_headers(2).value := 'application/json; charset=utf-8';

  l_answer := APEX_WEB_SERVICE.make_rest_request(
      p_url         => 'https://files.example.org/api/v1/files/file-info/' || :P1_FILE_EXTERNAL_ID || '/access',
      p_http_method => 'POST',
      p_body        => l_body);

  IF APEX_WEB_SERVICE.g_status_code NOT IN (200, 201) THEN
    raise_application_error(-20001, 'access was not given: ' || APEX_WEB_SERVICE.g_status_code || ' ' || SUBSTR(l_answer, 1, 500));
  END IF;
END;
```

### What it does, exactly

* **`201` the first time, `200` when this recipient had it already**: the same share (the same `id`), now with the end, the note and
  `includeSubUnits` just sent - a field left out is cleared, not kept. So a request may simply be repeated, and an end is moved, or a share that
  has ended opened again, by sending it anew.
* **For reading only**: open, see the versions, preview, download. Never to change, delete or give on.
* **It only adds.** Whoever reads the folder reads the file still; there is no request that keeps somebody out. To file something only a few may
  read, file it in a folder only the integration and the administrators reach, and give it from there.
* **Membership is asked at every reading**: who joins the role or the unit later is in, who leaves is out. A share stops at its `expiresAt` by itself.
* It belongs to the file, not to a version: later versions are included, and a moved file keeps it. A folder given covers what is filed below it later.
* The people a new share reaches get a notification. Giving and taking back are in the file's history, under the key.
* **Never for a key**: a key reaches the folders it was granted, whoever made it, and nothing it was "given".

| Refused | |
|---|---|
| `400` | no enabled account with that username, no role with that name, no active unit with that code (the `detail` says which); no `recipientType` or `recipient`, or a type that is none of the three; an `expiresAt` that is past or not an instant; a note above 500 characters; the root or `Profiles`; a folder's number nobody has, as everywhere in v1 |
| `403` | the key's switch is off, it has no `WRITE` there, or the folder is one the IMS keeps |
| `404` | no such file, or it is in the recycle bin; on a `DELETE`, no such share on this file or folder |
| `409` | the same recipient was given it at the same moment by somebody else - send it again |

## A folder as one ZIP

After 2.19.0. "The statements of company X": one request, one ZIP of a folder and everything below it - by the path an S3 client would
name it by, or by the folder's number. Any `V1` key may, for the folders it can read; there is nothing to switch on. On the web it is the button
«دانلود پوشه (ZIP)» of the explorer.

```bash
curl -f -o statements.zip -H "Authorization: Bearer $KEY" -G \
  "https://files.example.org/api/v1/folders/archive" --data-urlencode "path=contracts/Company X/Statements/"

curl -f -o statements.zip -H "Authorization: Bearer $KEY" "https://files.example.org/api/v1/folders/1234/archive"
```

`path` is `bucket/folder/folder` - the bucket as S3 names it, or the top-level folder's own name; `s3://bucket/…` is taken too, and the last `/` may
be left out. **URL-encode it**: a Persian name or a space must not go raw.

**What is in it**

* the newest version of every file, in each of its formats: a file with a `pdf` and a `docx` gives both, **also when one of them
  was last changed in an earlier version than the other** (version 1 in `docx`, version 2 in `pdf`), as over S3. An older version of the same format is not in it;
* a controlled document of the IMS that is not published yet is not in it, as it is not in the folder's own list;
* under the folder's own name, with the folders below it as they are: `Statements/2026/01.pdf`. A folder without files is not in it;
* **only what the key may read.** Where that leaves files out, the ZIP says so - it holds `Statements/_INCOMPLETE.txt` - and so does the answer.

| Header | |
|---|---|
| `Content-Disposition` | the folder's name, `.zip` (a Persian name arrives intact) |
| `X-Archive-Files` | how many files are in it |
| `X-Archive-Complete` | `false` when files were left out because the key may not read them; otherwise `true` |

**There is no `Content-Length`**: it is made while it is sent, so its size is not known before (a file's text is compressed; a PDF, an Office file and
an image go in as they are). For the same reason it cannot be resumed - a `Range` is ignored - and if something fails half way
**the connection is cut**, without the ending a ZIP has: `curl` exits with an error, and the piece does not open. A client looks at how the
transfer ended, not only at the `200` it began with. Give the client a timeout that fits the folder - some 100 MB a second at the very best, usually what the network carries. A `HEAD` answers the same headers and
no body: ask it first to know whether the ZIP will be whole.

| Refused, before anything is sent | |
|---|---|
| `400` | no `path`; the root; a folder with no file the key may read; more than 5,000 files, or more than 2 GB (`FILEMANAGEMENT_FOLDER_ARCHIVE_MAX_FILES`, `…_MAX_SIZE`) - the `detail` says which: take its subfolders one by one |
| `403` | by the number: a folder the key does not see |
| `404` | by the path: no such folder, or one the key does not see - the answer does not tell which |
| `429` | this key is receiving two already (`FILEMANAGEMENT_FOLDER_ARCHIVE_PER_USER`), or the server is sending sixteen (`…_MAX_CONCURRENT`): send it again after the seconds in `Retry-After` |

Every file in it is a download of its own in the downloads log - channel `ARCHIVE`, under the key.

In APEX, `APEX_WEB_SERVICE.make_rest_request_b` answers the ZIP as a `BLOB`:

```sql
l_zip := APEX_WEB_SERVICE.make_rest_request_b(
    p_url              => 'https://files.example.org/api/v1/folders/archive?path='
                          || UTL_URL.escape('contracts/Company X/Statements/', TRUE, 'UTF-8'),
    p_http_method      => 'GET',
    p_transfer_timeout => 600);
```

## A client that still holds numbers

The move to the external ids (1.8.0 to 2.3.0) is done, and since 2.4.0 a number in a path is a
`400`. A client, or a row, that was missed shows up as that `400` with `it takes the external id`
in the `detail`. The `HEAD` that used to turn a number into its external ids takes the external
id itself now, so the mapping for the rows such a client stored comes from the database, read
once by an administrator:

```sql
SELECT fd.id AS file_details_id, fd.external_id AS file_details_external_id,
       fi.id AS file_id, fi.external_id AS file_external_id
FROM file_details fd JOIN file_info fi ON fi.id = fd.file_info_id;
```

For a client that stores only a file per record and always wants its current content, keep
`fileExternalId` and download with `file-info/{fileExternalId}/download` - the latest version,
whatever it is when the request is made.

## Changes that concern a client, by release

| Release | |
|---|---|
| after 2.19.0 | **an API key only**: HTTP Basic is refused on `/api/**`, v1 and v2. Give the client a key **before** the upgrade - nothing else in its requests changes. One that cannot be changed yet goes on with its password while its account is named in `FILEMANAGEMENT_API_PASSWORD_ACCOUNTS` |
| after 2.19.0 | **the content search finds more**: words anywhere in the file and in its name, Persian plurals and `ة`/`ۀ`; `nameMatched` and `didYouMean` are new in its answer, and `matchedPages` may be `0`. **A `409` on a delete** now also means the file is kept by a retention rule or a legal hold: do not retry it |
| after 2.19.0 | **access given to people**: `…/access` on a file and on a folder - new, for a key switched on for it. Nothing else changes |
| after 2.19.0 | **`public-file=1` asks for a switch on the key** ([A public upload](#a-public-upload)). Every key there was has it, so no client changes; **a key made afterwards needs it ticked**, or its public upload is `403` |
| after 2.19.0 | **metadata forms**: once an administrator makes one compulsory for a folder class, an upload there without what it asks is `400` with `fields` ([Metadata forms](#metadata-forms)) - until then nothing changes. New: `PATCH` on metadata, `metadataRange` in the searches, the forms and their defects |
| after 2.19.0 | **a folder as one ZIP**: `folders/archive?path=` and `folders/{folderId}/archive` - new. Nothing else changes |
| 2.16.0 | **an upload policy of a key's own**: a key may be given its own kinds and sizes on its page; a key without one follows the system-wide policy as before. **The advanced search**: `content-search` takes `name`, `folderId`, `metadata`, `folderMetadata`, `type`, `from`, `to` and `sort`, `q` no longer required, and answers `folderTrail` and `metadata`. A client of 2.15.0's search is unaffected |
| 2.15.0 | **search in contents**: `GET content-search` above - new, needs `API_SEARCH_FILE_CONTENTS`. Nothing else changes |
| 2.13.0 | **metadata**: an optional `metadata` field on the upload, `metadata` in its answer; the metadata endpoints, conditioned writes and search above; `412` for a failed condition. Nothing else changes - a client that sends none is unaffected |
| 1.6.x | the id-only forms (`file-details/{id}/download`, `DELETE file-details/{id}`); `folderId` on the upload |
| 1.7.0 | a Persian file name arrives intact; **uploads private unless `public-file=1`**; a refused upload says why in `detail` |
| 1.8.0 | external ids and `checksumSha256` in the upload's answer; every id segment takes the external id |
| 1.9.0 | `file-info/{id}/download` by the file's id, with `?version=` and `?format=`; the `X-File-*` and `X-Checksum-SHA256` headers on every download; deleting or changing a file checks the file's folder (issue 90) |
| 2.7.1 | **a storage failure is `503` with `Retry-After`**, no longer `417`: retry it. Nothing else changes |
| 2.7.0 | nothing. (Every download is recorded - with the API key used and the client's address.) |
| 2.5.0 | nothing. (What a client uploads, changes or deletes appears in the file history, under the API key it used.) |
| 2.4.0 | **every path takes the external ids only**: a number in `{fileInfoId}` or `{fileDetailsId}` is `400 InvalidParameter`, saying the parameter takes the external id. Routes, methods, fields, answers and headers are otherwise unchanged - the numbers are still answered |
| 2.3.0 | nothing. (What a request made with an API key uploads or deletes is now recorded as that key's, and the file page names the key.) |
| 2.2.0 | nothing: the v1 API carries no times. (The v2 API's JSON now gives `lastModified` as an instant in UTC - `2026-09-19T13:03:55Z` rather than the server's wall clock `2026-09-19T16:33:55`; see [deployment.md](deployment.md#upgrading-from-210-to-220--instants-and-indexed-search).) |
| 2.1.0 | nothing |
| 2.0.0 | nothing: the same API whichever database runs behind it. When the service moves to PostgreSQL, every id and external id a client holds is copied unchanged, and the next id continues after the largest one |
