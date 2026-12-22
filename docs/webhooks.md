# Webhooks — what a receiver is sent, and how to check it

Since 2.19.0 (roadmap 13.18) the application can call another system - n8n, the ERP - when something happens to the
files of a folder, instead of that system listing the folder over and over to find what changed. This is the
receiver's manual: what arrives, how to tell it is genuine, what to do with a repeat, and what is not promised. How
a subscription is made is at the end; the operators' part (switching it on, the allowed hosts) is in
[deployment.md](deployment.md#upgrading-from-2180-to-2190--webhooks).

## What arrives

One `POST` per event and subscription, `Content-Type: application/json`, with these headers:

| Header | What |
|---|---|
| `X-FM-Event` | the event, as in the table below (`FILE_CREATED`, ...); `TEST` for the page's test button |
| `X-FM-Event-Id` | the event's id - **the same on every retry and for every subscription the event was sent to**: drop a second copy by it |
| `X-FM-Delivery-Id` | this subscription's delivery of it (also the same on a retry) |
| `X-FM-Signature` | `t=<unix seconds>,v1=<hex>` - see "Checking it is genuine" |
| `User-Agent` | `file-management-webhook/1` |
| yours | the subscription's own credential, if it has one: a header you named (`X-Api-Key: ...`, `Authorization: Bearer ...`), or `Authorization: Basic ...` |

Answer **any 2xx**, quickly (within `timeout-seconds`, 10 by default) - do the work after answering if it is long.
Anything else - another status, a redirect (never followed), no answer in time, no connection - is a failure and the
delivery is tried again (below).

### The events

| `X-FM-Event` | `Records[].eventName` | When |
|---|---|---|
| `FILE_CREATED` | `s3:ObjectCreated:Put` | a new file uploaded |
| `REVISION_CREATED` | `s3:ObjectCreated:Put` | a new version of a file, or a new format of a version |
| `FILE_DELETED` | `s3:ObjectRemoved:Delete` | a file deleted (into the recycle bin) - also each file of a folder deleted with everything in it |
| `REVISION_DELETED` | `s3:ObjectRemoved:Delete` | one version or format deleted (into the bin) |
| `RESTORED` | `fm:ObjectRestored` | a file or a revision brought back from the bin - also each file of a folder restored |
| `PURGED` | `fm:ObjectPurged` | removed from the bin for good (by hand, or the nightly purge) |
| `MOVED` | `fm:ObjectMoved` | a file moved to another folder - sent to a subscription on where it left **and** on where it went |
| `DESCRIPTION_CHANGED` | `fm:DescriptionChanged` | the file description changed |
| `METADATA_CHANGED` | `fm:MetadataChanged` | a revision's metadata document replaced |

Every way of making the change is covered - the form, v1, v2, the S3 surface, the recycle bin - because every one of
them records the file's history, and the history is where an event is born. **Not sent**: a folder made, renamed,
moved or deleted empty (no file changed); a file published, a share link - the history keeps
those for itself. Anything in the recycle bin is in no folder, so nothing that happens there is sent; its delete,
restore and purge are events of the folder it was deleted from.

### The body

The shape of an S3 event notification, so that what reads MinIO's or AWS's reads this - with one record per object
the event touched - and an `fm` block of what only this application knows:

```json
{
  "Records": [{
    "eventVersion": "2.1",
    "eventSource": "fm:file-management",
    "eventTime": "2026-10-31T08:00:00.123Z",
    "eventName": "s3:ObjectCreated:Put",
    "userIdentity": { "principalId": "n8n-user" },
    "s3": {
      "s3SchemaVersion": "1.0",
      "configurationId": "ERP contracts",
      "bucket": { "name": "erp", "arn": "arn:aws:s3:::erp" },
      "object": {
        "key": "PartyCompany/A1/Contract/C1/Documents/Report+1.pdf",
        "size": 48213,
        "versionId": "5dcce572-9767-4822-946b-d20d752f7a6a",
        "sequencer": "00000000000A1F33"
      }
    }
  }],
  "fm": {
    "eventId": "6d807364-0cce-4fb0-938e-f769fc49eac6",
    "event": "FILE_CREATED",
    "fileEvent": "FILE_UPLOADED",
    "historyId": 663347,
    "occurredAt": "2026-10-31T08:00:00.123Z",
    "file": {
      "externalId": "8a16e6f1-8ec2-4e57-8bb3-684427a801d2",
      "name": "Report 1",
      "objects": [{ "key": "PartyCompany/A1/Contract/C1/Documents/Report 1.pdf", "version": 1, "format": "pdf",
                    "size": 48213, "revisionExternalId": "5dcce572-9767-4822-946b-d20d752f7a6a" }]
    },
    "folder": { "id": 812, "title": "ERP / PartyCompany / A1 / ...", "bucket": "erp",
                "keyPrefix": "PartyCompany/A1/Contract/C1/Documents/" },
    "movedFrom": null,
    "actor": { "username": "n8n-user", "apiKeyId": 4 },
    "webhook": { "id": 3, "name": "ERP contracts" }
  }
}
```

* **`s3.bucket.name`** is the top-level folder as the S3 surface names it (lower case, `_` as `-`); **`s3.object.key`**
  its folders below it and the file's name with its extension - URL-encoded as S3 writes it (a space a `+`); `fm.file.objects[].key`
  is the same key as it reads.
* **`versionId`** is the revision's external id - what v1 and v2 name a revision by; `fm.file.externalId` the file's.
* **An event about the whole file** - `FILE_DELETED`, `RESTORED` of a file, `PURGED` of a file, `MOVED` - has **one
  record per format**, each at its latest version (a `.docx` and a `.pdf`: two records). An event about a revision has
  one.
* **`MOVED`** carries `fm.movedFrom`: the folder it left (`id`, `title`, `bucket`, `keyPrefix`) and the `keys` it had
  there, in the order of the records.
* **The key is the key when the event happened.** A folder renamed or moved afterwards changes the keys of everything
  beneath it, and no event is sent for that: name a file by `fm.file.externalId`, never by its key, if you keep it.
* **Never in a body**: the file's bytes, its text, or a metadata value - a document may be personal; read it with
  v1 (`GET .../metadata`), with a key of your own, if you need it. The folder's title and the file's name are in it:
  a subscription sends the names of a folder's files to its receiver, whoever may read the folder.
* The JSON is stored in PostgreSQL before it is sent, and sent as stored: its keys may come in another order than
  above, and without the spaces. Parse it; never compare it as text.

## Checking it is genuine

`X-FM-Signature: t=1793433600,v1=13509c71...` - `v1` is the hex of an **HMAC-SHA256, under the subscription's signing
secret, of `t`, a dot, and the raw body** exactly as received. After the secret is rotated there are two `v1` for an
hour, one under each secret: accept the request if **any** of them matches. Refuse one whose `t` is far from now
(five minutes, say) - a recorded request played again later.

The signing secret (`whsec_...`) is shown **once**, when the subscription is made or its secret rotated. Checking it is
the receiver's choice: a receiver that does not check still receives. A receiver inside the network can rely on the
subscription's own credential instead (n8n's *Header Auth*), and check the signature as well where it matters.

**n8n**: a Webhook node (POST, *Raw Body* on), then a Code node:

```javascript
const crypto = require('crypto');
const secret = $env.FM_WEBHOOK_SECRET;               // the whsec_... shown once
const header = $json.headers['x-fm-signature'];
const raw = Buffer.from($binary.data.data, 'base64').toString('utf8');   // the raw body
let t = null; const v1 = [];
for (const part of header.split(',')) {
  const [k, v] = part.split('=');
  if (k === 't') t = v; else if (k === 'v1') v1.push(v);
}
const expected = Buffer.from(crypto.createHmac('sha256', secret).update(t + '.' + raw).digest('hex'));
const fresh = Math.abs(Date.now() / 1000 - Number(t)) < 300;
const matches = s => s.length === expected.length && crypto.timingSafeEqual(Buffer.from(s), expected);
if (!fresh || !v1.some(matches)) {
  throw new Error('not from the file management system');
}
return [{ json: JSON.parse(raw) }];
```

**Java**:

```java
Mac mac = Mac.getInstance("HmacSHA256");
mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
String expected = HexFormat.of().formatHex(mac.doFinal((t + "." + rawBody).getBytes(UTF_8)));
boolean genuine = v1s.stream().anyMatch(v -> MessageDigest.isEqual(v.getBytes(UTF_8), expected.getBytes(UTF_8)));
```

## Repeats, order, and what is not promised

* **At least once.** A delivery is written in the same transaction as the change - a change that rolls back sends
  nothing, one that commits is sent even if the application stops a moment later - and sent afterwards. A receiver
  that answered after the sender gave up waiting is sent it again. **Drop a repeat by `X-FM-Event-Id`.**
* **Not in order.** Deliveries are sent several at a time, and a retry overtakes; `fm.historyId` (and the
  `sequencer`, the same number in hex) says which event came first, for the same installation.
* **Tried again** after 1 minute, 5, 30, 2 hours, then every 6 hours - eight attempts within a day of the event; a
  `410 Gone` ends it at once. Then the delivery is `FAILED`, kept, and sent again from the page by hand (one, or every
  failed one of the subscription).
* **Paused by itself** after `pause after` failures in a row (20 by default): a receiver gone for a day is not knocked
  on for ever. What happens meanwhile waits in the queue; resumed from the page, it is sent.
* **Not kept for ever**: a delivery finished - sent, or given up - is removed after `retention-days` (30); one still
  waiting that long (a subscription paused a month) is given up and removed. A receiver down longer than that has to
  list what it missed.

## A loop

A receiver that writes files back into the folder it listens to - n8n uploading a converted PDF where the original
arrived - is sent its own upload, and may react to it again. Give the receiver an API key of its own and put that key
in the subscription's **"not the events of these API keys"**: its own changes are never sent to it. Or narrow the
subscription by extension or by a name pattern so its own files do not match.

## Making a subscription

Settings → **وب‌هوک‌ها** (`/settings/webhooks`, `WEBHOOKS_PAGE` to see, `SAVE_WEBHOOK` to make and change,
`DELETE_WEBHOOK` to delete; administrators' by default):

| Field | What |
|---|---|
| name | for the page; unique |
| address | `http` or `https`, on a host the operators allowed (`filemanagement.webhooks.allowed-hosts`) - nothing else is accepted, now or at each send |
| where | **this folder and every folder below it** (any depth); **this folder alone**; or **the folders of a class** (Phase 14) - anywhere, or only below a folder chosen. A subscription names its folder by id: renamed or moved, it follows it |
| what | the events; optionally only some extensions (`pdf, docx`), a name pattern (`invoice-*.pdf`: `*` any run, `?` one character, without case, on the name with its extension), people only or API keys only, and API keys whose events are never sent (the loop guard) |
| credential | none, a header of the receiver's (its name and value), or Basic (a user and a password) - kept encrypted, never shown again; left blank on a change, it stays |
| pace | at most so many a minute (60), at once (2), and paused by itself after so many failures in a row (20) |

Its row on the list says whether it sends, what waits and what failed; **رویداد آزمایشی** sends a test event at once
(no record, `X-FM-Event: TEST`) and says what the receiver answered; **ارسال‌ها** lists its deliveries, newest first,
with the receiver's last answer and the next attempt; **رمز امضای تازه** makes a new signing secret, signing with
both for an hour.

---

## Folder File-Push Webhooks & Stored JSON Responses (roadmap 13.20)

In addition to event-only webhooks above, administrators can configure **Folder File-Push Webhooks** at
Settings → **وب‌هوک‌های ارسال فایل پوشه** (`/settings/folder-webhooks`, gated by `WEBHOOKS_PAGE` / `SAVE_WEBHOOK` /
`DELETE_WEBHOOK`).

### Event Webhooks (`/settings/webhooks`) vs. Folder File-Push Webhooks (`/settings/folder-webhooks`)

| Aspect | Event Webhooks (`/settings/webhooks`, 13.18) | Folder File-Push Webhooks (`/settings/folder-webhooks`, 13.20) |
|---|---|---|
| **What is sent** | Lightweight JSON event metadata only (file name, IDs, size, folder, actor). **Never sends file bytes.** | **Actual uploaded file bytes** (`multipart/form-data`, any file type: PDF, Excel, Word, images, etc.) plus metadata form fields. |
| **Trigger events** | Any selected file lifecycle event: created, new version/format, renamed, moved, deleted/trashed, restored, metadata updated, etc. | File uploads only: creating a new file or uploading a new version/format inside the target folder (and optionally its subfolders). |
| **Receiver response** | Only HTTP status and failure diagnostics are recorded for delivery tracking; response payloads are not attached to the file. | **The receiver's JSON response is stored directly on the file revision** (`file_webhook_response.response_json`) and displayed on the file detail page (`/files/file-info/{id}`). |
| **Delivery model** | Outbox queue with 8 scheduled retries, rate limiting, concurrency cap, and auto-pause; requires `filemanagement.webhooks.enabled=true` and `allowed-hosts`. | Asynchronous post-commit dispatch with per-file **Retry** button on the file detail page (requires an allowed host). |
| **Typical use case** | **Event notification** — notify external systems that a file changed, moved, or was deleted so they can react via API. | **Direct file processing pipeline** — push any uploaded file to n8n, OCR, AI, invoice/contract parsers, or ERP services and attach the returned JSON result to that file. |

### How it works

1. **Configure a folder rule (`folder_webhook_rule`, V3.30):** choose any target folder (optionally including all
   descendant subfolders via `include_subfolders`), the destination webhook URL, optional custom authentication header
   (e.g., `Authorization: Bearer ...` or `X-API-Key`), optional HMAC-SHA256 signing secret, and request timeout
   (5–120 seconds).
   * The URL host must match `filemanagement.webhooks.allowed-hosts` both when
     saving the rule and immediately before every dispatch. Redirects are disabled (`Redirect.NEVER`).
2. **Any file type is supported:** whenever **any file** (Excel `.xlsx`, PDF, Word `.docx`, image, archive, etc.) is
   uploaded into the watched folder — either as a new file (`FileService.createNewFile`) or a new version/format
   (`FileService.createNewFileDetails`) — a `file_webhook_response` row is queued in `PENDING` state inside the upload
   transaction and dispatched asynchronously after commit (`TransactionSynchronization.afterCommit`).
3. **Multipart HTTP POST payload:** `FolderWebhookDispatcher` streams the stored bytes from `BlobStore` and posts a
   `multipart/form-data` request containing:
   * File part `file` with the original filename and detected `Content-Type`.
   * Form metadata fields: `fileInfoId`, `fileExternalId`, `fileDetailsId`, `revisionExternalId`, `fileName`, `version`,
     `folderId`, `folderName`, `folderPath`, `ruleId`, `ruleName`, `uploadedBy`, `checksumSha256`.
   * Delivery headers: `X-FM-Delivery-Id`, `X-FM-Rule-Id`, `X-FM-File-Id`, `X-FM-Revision-Id`, plus optional
     `X-FM-Timestamp` and `X-FM-Signature: sha256=<hex>` when a signing secret is configured.
4. **JSON response stored directly on the file (`file_webhook_response`):**
   * On HTTP `2xx`, the receiver's JSON response body is validated, pretty-formatted, and saved directly in
     `response_json` with status `SUCCESS` (empty `2xx` bodies are recorded as `{"ok": true, "httpStatus": <code>}`;
     plain-text `2xx` bodies are wrapped as `{"httpStatus": <code>, "body": "..."}` so `response_json` is always valid
     JSON).
   * On non-`2xx` or network errors, `status` is set to `FAILED` with `http_status`, `error_message`, and any JSON error
     payload preserved.
5. **Viewing and retrying:**
   * The **File Detail Page** (`/files/file-info/{id}`) displays all stored JSON responses for that file with rule name,
     version, status badge, HTTP status, Jalali timestamp, formatted JSON block, and a **Retry** button
     (`POST /settings/folder-webhooks/files/{fileInfoId}/responses/{responseId}/retry`, requiring `SAVE_NEW_FILE`,
     `SAVE_WEBHOOK`, or `ADMIN` plus folder `WRITE` access).
   * Authenticated JSON lookup is also available at `GET /resource/folder-webhooks/files/{fileInfoId}` (requiring
     `FILE_INFO_PAGE` or `ADMIN` plus folder `READ` access).
   * Rules can be exported to Excel at `GET /settings/folder-webhooks/export.xlsx`.

### Secrets, access and restarts (V3.33)

* **Stored encrypted.** A rule's signing secret and its authentication header, and a personal notification
  webhook's secret, are sealed with the master key (`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`), each for its own row
  and purpose. Without the key a rule with a secret is refused. What an earlier release stored as plain text still
  works, and `WebhookSecretSealer` seals it at the first start that has the key; a backup taken before then
  still holds it, so replace a secret that matters. **Losing the key loses the secrets**: those deliveries fail until
  the rule is made again.
* **A rule is for a folder its creator can read.** `SAVE_WEBHOOK` alone does not send another folder's files out.
* **A restart does not lose a delivery.** What was still `PENDING` is sent at the next start if it is under a day old,
  and marked `FAILED` if older, to be retried by hand. A receiver may therefore see one delivery twice:
  `X-FM-Delivery-Id` is the same both times.

## Optional delivery conditions (V3.31)

Both screens accept inclusive minimum and maximum sizes in bytes, one actor role and one
organizational unit. Leave fields blank for unrestricted matching. Multiple extensions are
alternatives, e.g. `xlsx,xls`. All selected conditions must match. The actor is the account
performing the operation, including the account behind an API key. Unit matching is exact.
Retries preserve original actor attribution. An empty host allowlist blocks outbound delivery.

For Excel files of 1–5 MiB from Finance, enter `xlsx,xls`, `1048576`, `5242880` and select Finance.
Select a role as well to require membership in that role. On the event screen select upload,
new revision, description, metadata or deletion events as needed. For a whole-file event, the
latest revision of at least one format must satisfy extension and size together. The normal
event JSON still describes the whole file. No file bytes are sent for a deletion.

On the multipart screen choose all uploads, new files only or new versions/formats only.
The receiver gets the matching revision as a streamed multipart upload. Responses above
1,000,000 bytes fail delivery. Only failed deliveries of enabled rules still covering the
file can be retried. The upload transaction commits independently of receiver availability.
