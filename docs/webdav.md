# WebDAV Network Drive (`/dav/**`)

> RFC 4918 Class 2 WebDAV surface exposing the DMS folder tree as a native network drive in
> **Windows Explorer**, **Microsoft Office**, **macOS Finder**, and **Linux** (roadmap 13.19).
> Zero client software to install, 100% self-hosted, and every DMS rule stays in the request path.

---

## 1. What It Does and Guarantees

Mounting `https://<your-host>/dav/` gives authorized users a regular drive letter (for example `Z:`)
backed directly by the application's services rather than raw filesystem access:

| Action in Explorer / Office | What happens inside `file-management` |
|---|---|
| Browse folders | `PROPFIND` lists only folders reachable through the user's **folder grants and class grants** (`FolderAccess`), or on the way to a file given to the user by itself: there that file alone is listed, at its real path, for reading only - a `PUT`, `LOCK`, `MOVE` or `DELETE` is a `403` ([access.md](access.md#one-file-or-folder-given-to-somebody)). Ungranted folders are hidden and return `404`. The Recycle Bin (`/0/`) is never listed. |
| Drag / upload a new file | `PUT` runs `FileService.createNewFile`: enforces `SAVE_NEW_FILE`, folder `WRITE` access, upload policy (allowed content kinds & size limits), quotas, SHA-256 checksums, history, webhooks, and content indexing. Windows Explorer's initial 0-byte placeholder `PUT` is staged privately until real bytes arrive. |
| Save edits to an existing file | **Never overwrites.** Every `PUT` (and every Microsoft Office safe-save) calls `FileService.createNewFileDetails` to create a **new version** (`v+1`), keeping the same `file_info.id`, `external_id`, previous revisions, audit trail, and share links. |
| Open a Word / Excel file for editing | `LOCK` acquires an exclusive check-out lock via **`FileLockService` (roadmap 13.4)** so other web and WebDAV users cannot upload conflicting versions (`423 Locked` on WebDAV, `409 Conflict` on web UI). `UNLOCK` releases the lock on close. |
| Office temporary & lock files (`~$*`, `~WRL*.tmp`, `*.wbk`, `Thumbs.db`, `.DS_Store`) | Routed to **`WebDavScratchStore`**, an isolated per-user scratch directory under `upload-temp-dir/webdav-scratch/u-{userId}/f-{folderId}/`, each under a digest of its name. Never visible to other users, never saved in DMS, bounded per user (`scratch-quota`, then `507`), and swept hourly after retention expires. |
| Delete a file or folder | **Moves to the Recycle Bin** (`FileService.deleteCompleteFileById` / `FolderTreeDeleteService`). Deleting a non-empty folder additionally requires `REST_DELETE_FOLDER_TREE`. What a retention rule or a legal hold keeps is refused with `409` - a delete, and a `MOVE` out of where it is kept ([access.md](access.md#retention-and-legal-hold)). |
| Download / open a file | Streams bytes through `BlobStore` and records the download under `DownloadChannel.DAV` (visible in `/reports/downloads`). |
| Failed sign-in attempts | Authenticated through the shared lockout-protected `AuthenticationManager` and recorded in `/settings/sign-ins` under channel `DAV` (`V3.27`). |

---

## 2. End-User Guide: Connecting Your Computer

### Finding your drive URL

Sign in to the web application and open your **Profile page** (click your name in the top bar).
If your account has WebDAV access, a **«اتصال به عنوان درایو شبکه (WebDAV)»** card displays your
ready-to-copy drive URL (for example `https://files.example.org/dav/`) along with quick steps.

### Local Windows HTTP test

The registry controls the Windows client. The server independently checks
`filemanagement.webdav.require-https`. For an isolated test with the packaged JAR, run
`java -jar target/file-management.jar --server.address=127.0.0.1 --server.port=18122 --filemanagement.webdav.require-https=false`.
Avoid starting another instance against the same database. In a separate PowerShell window use

```powershell
net.exe use '\\127.0.0.1@18122\DavWWWRoot\dav' * /user:YOUR_USERNAME /persistent:no
Get-ChildItem -LiteralPath '\\127.0.0.1@18122\DavWWWRoot\dav'
net.exe use '\\127.0.0.1@18122\DavWWWRoot\dav' /delete
```

Stop the application with Ctrl+C. The normal application port is 8122. Use HTTPS for network access.

### Windows 10 / 11 (File Explorer)

1. Open **File Explorer** (`Win + E`) and select **This PC** in the left sidebar.
2. Click **Map network drive** (in Windows 11: click the `⋯` menu on the toolbar → *Map network drive*).
3. Choose a drive letter (e.g. `Z:`).
4. In **Folder**, paste your drive URL:
   ```text
   https://files.example.org/dav/
   ```
5. Check **Reconnect at sign-in** and **Connect using different credentials**, then click **Finish**.
6. Enter your `file-management` **username and password** (Active Directory or local account).

**Command-line alternative (PowerShell / Command Prompt):**

```powershell
net use Z: https://files.example.org/dav/ /persistent:yes
```

> [!TIP]
> You can also map a specific subfolder directly, e.g. `https://files.example.org/dav/Engineering/Projects/`.

### Editing directly in Microsoft Word & Excel

1. Double-click any `.docx` or `.xlsx` file on the mapped drive (`Z:`).
2. Office sends an RFC 4918 `LOCK`, which checks out the file in `file-management`. In the web UI,
   other users immediately see the locked banner showing your username and lock expiry.
3. Press **Ctrl+S** as many times as needed. Office's temporary files (`~$report.docx`, `~WRL0001.tmp`)
   stay in your private scratch area, and each save commits **one clean new DMS version** while keeping
   your lock active.
4. When you close Word/Excel, Office sends `UNLOCK`, releasing the check-out lock automatically.
5. If another user currently holds the lock, Office opens the file **read-only** (`423 Locked`).
   If someone forgets to close a document or leaves their workstation locked, locks expire
   automatically (`filemanagement.locks.*`) or an administrator with `FORCE_UNLOCK_FILE` can unlock
   the file from the web UI.

### macOS (Finder)

1. In **Finder**, press `Cmd + K` (*Go → Connect to Server*).
2. Enter `https://files.example.org/dav/` and click **Connect**.
3. Sign in with your username and password. macOS `._*` and `.DS_Store` metadata files are absorbed
   automatically into your private scratch area and never clutter DMS folders.

### Linux (GNOME Files / `davfs2`)

* **Desktop (GNOME Files / Nautilus):** Press `Ctrl + L`, enter `davs://files.example.org/dav/`, and sign in.
* **Mount via `davfs2`:**
  ```bash
  sudo mount -t davfs https://files.example.org/dav/ /mnt/dms
  ```

---

## 3. Administrator Guide: Permissions, Configuration & Monitoring

### Granting WebDAV access

The drive uses the web explorer's folder visibility and operation permissions. An ancestor
needed to reach a personal folder can be opened without disclosing its files or sibling homes.
A user's direct grant on `Profiles/<username>` is sufficient for that subtree. Never grant
the entire Profiles folder to fix one account. Accounts requiring a password change must
first complete it on the website. IMS-managed folders reject direct writes, including temporary
Office files. Explorer displays each format of a document separately. Moving or deleting
one of several formats would affect all of them, so these requests return `409`. Use the
web explorer to move or delete the entire document. A temporary file remains private and the final upload passes through FileService,
including byte validation, quota, versioning and lock checks.

WebDAV access is **opt-in**: the built-in `USER` role does **not** include `WEBDAV_ACCESS` by default
(guarded by `PermissionGroupTest`), while `ADMIN` receives it automatically on startup.

1. Open **Roles** (`/roles`), select or create a role, and enable the **«وب‌داو (درایو شبکه)»**
   permission group (`WEBDAV_ACCESS`).
2. Ensure the role also has the standard file/folder permissions appropriate for its users:
   * **Read-only drive users** need `WEBDAV_ACCESS`, the web explorer permission (`REST_GET_FOLDER_CONTENT` or `FILE_EXPLORER_PAGE`), `DOWNLOAD_FILE` and `READ` folder/class grants.
   * **Editors (upload, new versions, Office locking, folder creation, delete to bin):**
     add `SAVE_NEW_FILE`, `SAVE_NEW_FILE_DETAILS`, `REST_CREATE_FOLDER`, `REST_RENAME_FOLDER`,
     `REST_MOVE_FOLDER`, `REST_MOVE_FILE_INFO`, `REST_DELETE_FILE_INFO`, `REST_DELETE_FOLDER`,
     and `CHECK_OUT_FILE` + `WRITE` folder/class grants.
   * **Deleting non-empty folders from Explorer:** additionally grant `REST_DELETE_FOLDER_TREE`
     (only to trusted roles).

### Configuration properties

All properties live in `application.properties` and can be overridden with environment variables
(see also [deploy/app/.env.example](../deploy/app/.env.example)):

| Property | Env Variable | Default | Meaning |
|---|---|---|---|
| `filemanagement.webdav.enabled` | `FILEMANAGEMENT_WEBDAV_ENABLED` | `true` | Enables `/dav/**` (`false` returns `404` and hides the profile drive card) |
| `filemanagement.webdav.require-https` | `FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS` | **`false`** | Set `true` in production to refuse plain HTTP with `403`. The servlet container must establish `request.isSecure()` through TLS or a trusted reverse proxy. Restrict access to the backend and overwrite forwarded headers at the proxy. Use HTTP only for isolated development. |
| `filemanagement.webdav.max-listing` | `FILEMANAGEMENT_WEBDAV_MAX_LISTING` | `5000` | Maximum entries returned by one `PROPFIND Depth: 1`; appends `_MORE_ITEMS_TRUNCATED.txt` if capped so Explorer never freezes on huge folders. |
| `filemanagement.webdav.scratch-retention-hours` | `FILEMANAGEMENT_WEBDAV_SCRATCH_RETENTION_HOURS` | `24` | Hours before abandoned Office/OS scratch files are deleted by the hourly sweeper. |
| `filemanagement.webdav.scratch-quota` | `FILEMANAGEMENT_WEBDAV_SCRATCH_QUOTA` | `5GB` | The most one user's temporary files may hold together; past it an upload of a temporary file answers `507 Insufficient Storage`. |
| `filemanagement.webdav.default-lock-seconds` | `FILEMANAGEMENT_WEBDAV_DEFAULT_LOCK_SECONDS` | `3600` | Default RFC 4918 `LOCK` timeout in seconds when the client omits `Timeout`. |

### Auditing & monitoring

* **Failed sign-ins & lockouts:** `/settings/sign-ins` — filter by channel **WebDAV (`DAV`)**. Repeated
  bad passwords share the same lockout counter as web form login and `/api/**`.
* **Downloads:** `/reports/downloads` — filter by channel **WebDAV (`DAV`)**.
* **File changes & locks:** Every file upload, version, move, delete, check-out, and check-in appears
  in `action_history` and the file's revision/event history.

---

## 4. Windows Workstation (GPO) & Reverse Proxy Setup

### Windows workstation requirements

1. **HTTPS with a trusted certificate:** Windows' built-in `WebClient` refuses HTTP Basic credentials
   over plain `http://` by default. Serve `/dav/` over HTTPS using a certificate signed by your
   internal Active Directory CA (or a public CA).
2. **`WebClient` service:** Ensure the Windows `WebClient` service is set to **Automatic** and running
   (`services.msc` → `WebClient`, or push via Group Policy).
3. **Files larger than 50 MB:** Windows `WebClient` caps WebDAV transfers at 50 MB by default. Raise
   the cap to 4 GB on workstations (manually or via GPO Registry preference):
   ```text
   Key:   HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Services\WebClient\Parameters
   Value: FileSizeLimitInBytes (REG_DWORD) = 0xffffffff
   ```
   Restart the `WebClient` service afterward (`Restart-Service WebClient`).
4. **Preventing slow first open in Explorer:** In Windows *Internet Options → Connections → LAN settings*,
   uncheck **Automatically detect settings** (WPAD). When enabled, Windows performs a slow proxy probe
   before WebDAV requests.

### Reverse proxy configuration

Your reverse proxy **must** pass through RFC 4918 methods (`OPTIONS`, `PROPFIND`, `PROPPATCH`, `MKCOL`,
`COPY`, `MOVE`, `LOCK`, `UNLOCK`, `GET`, `HEAD`, `PUT`, `DELETE`), forward `X-Forwarded-Proto: https`
and `Destination`, disable request buffering for large uploads, and match `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`.
The drive may have a lower limit of its own (`/settings/upload`); a file above it is answered `413`, which Explorer shows
as a file too large. When the server has no temporary room for a file - several large ones arriving at once - it answers
`507 Insufficient Storage`: try again when they are done ([deployment.md, Large uploads](deployment.md#large-uploads)).

**Nginx:**

```nginx
location /dav {
    proxy_pass http://127.0.0.1:8122;
    proxy_http_version 1.1;
    proxy_set_header Host              $host;
    proxy_set_header X-Real-IP         $remote_addr;
    proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header Destination       $http_destination;
    client_max_body_size               1025m;
    proxy_request_buffering            off;
    proxy_read_timeout                 300s;
}
```

**Caddy:**

```caddyfile
files.example.org {
    reverse_proxy 127.0.0.1:8122
}
```
*(Caddy terminates TLS automatically, sets `X-Forwarded-Proto: https`, streams request bodies, and
forwards all RFC 4918 methods and headers out of the box.)*

**IIS (ARR / URL Rewrite):** Enable `Allow unlisted verbs` in Request Filtering (or explicitly allow
`PROPFIND`, `PROPPATCH`, `MKCOL`, `COPY`, `MOVE`, `LOCK`, `UNLOCK`), ensure the IIS WebDAV Publishing
module is **not** bound to the proxied site (so IIS does not intercept `/dav/**`), set
`maxAllowedContentLength` to match `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`, and forward
`X-Forwarded-Proto: https`.

---

## 5. Architecture & RFC 4918 Method Mapping

All WebDAV code lives in `com.hnp.filemanagement.webdav`:

* `WebDavFilter` — runs inside `davSecurityFilterChain` directly after Spring Security's
  `AuthorizationFilter`, avoiding `HttpServlet`'s standard-verb-only 501 dispatch wall while keeping
  full Spring Security authentication, authorization, and `StrictHttpFirewall` protection.
* `WebDavService` — maps every RFC 4918 verb onto existing DMS services (`FolderService`,
  `FolderAccessService`, `FolderTreeDeleteService`, `FileService`, `FileLockService`, `DownloadAudit`).
* `WebDavScratchStore` — per-user private temp/lock area under `UploadTempDirectory/webdav-scratch/`
  with an hourly scheduled expiry sweeper.
* `RememberedCredentials` (`identity.security`) — HTTP Basic sends the password with every request, and one folder
  opened in Explorer is dozens of them, each a deliberately slow BCrypt check. A right password is remembered for
  five minutes as a keyed digest, in memory only. The account itself is read again on every request: a changed
  password, a disabled or locked account, and every permission and folder grant take effect on the next one. A
  wrong password is never remembered.
* `WebDavXml` — builds RFC 4918 `207 Multi-Status`, `LOCK`, `PROPPATCH`, and `<D:error>` payloads
  using the standard JDK StAX `XMLStreamWriter` and Spring's RFC 3986 `UriUtils.encodePathSegment`.
* `WebDavProperties` & `WebDavNavHelper` — typed `@ConfigurationProperties` and profile-card visibility helper.

| Method | Behaviour & Status Codes |
|---|---|
| `OPTIONS` | `200 OK`, `DAV: 1, 2`, `MS-Author-Via: DAV`, full `Allow` list |
| `PROPFIND` | `Depth: 0` or `1` → `207 Multi-Status`; `Depth: infinity` → `403` (`<D:propfind-finite-depth/>`) |
| `PROPPATCH` | `207 Multi-Status` (acknowledges Windows/Office property probes cleanly) |
| `GET` / `HEAD` | `200 OK` with `ETag`, `Last-Modified`, `Content-Length`; `GET` records `DownloadChannel.DAV` |
| `PUT` | New file → `201 Created`; existing file → new DMS version (`204 No Content`); 0-byte new file or Office temp name → private scratch (`201`/`204`); locked by another user → `423 Locked`; a parent that is missing **or hidden** → `409` (the same answer, so a name is not disclosed); over the size cap → `413`; over the scratch quota → `507` |
| `MKCOL` | `FolderService.create` → `201 Created`; the name is taken → `405`; the parent is missing or hidden → `409` |
| `COPY` | Copies latest revision to destination (`201`/`204`); respects `Overwrite: F` (`412 Precondition Failed`) |
| `MOVE` | Handles Office safe-save (`DMS → scratch` backup + `scratch → DMS` atomic new version), folder rename/move, and file moves retaining the name and history. Renaming a stored file returns `409` because the web service has no file rename operation |
| `DELETE` | Deletes scratch files directly; moves DMS files and folders to the Recycle Bin (`204 No Content`) |
| `LOCK` | Acquires or refreshes check-out lock via `FileLockService.checkOut` (`200 OK` + `Lock-Token`); conflict → `423 Locked` |
| `UNLOCK` | Verifies lock holder & token and calls `FileLockService.checkIn` (`204 No Content`) |

**Not served**: `Range` and conditional requests (`If-None-Match`, `If-Match`). A `GET` always answers the whole file,
so a client that seeks inside a large video downloads all of it.

---

## 6. Troubleshooting

| Symptom | Cause & Fix |
|---|---|
| Windows Explorer *"The folder you entered does not appear to be valid. Please choose another."* on `http://localhost:8122/dav` | Two settings affect HTTP. (1) When enabled, `filemanagement.webdav.require-https=true` rejects plain `http://` with `403 WebDAV requires HTTPS` (logged as a `WARN`). (2) On Windows, the built-in `WebClient` service refuses HTTP Basic authentication over plain `http://` by default (`BasicAuthLevel = 1`). **Production fix:** terminate TLS at Nginx/Caddy/IIS and connect to `https://files.example.org/dav`. **Local development fix only:** start the app with `FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS=false`, set `HKLM\SYSTEM\CurrentControlSet\Services\WebClient\Parameters\BasicAuthLevel` (`REG_DWORD`) to `2`, and run `Restart-Service WebClient` (as Administrator), then map `http://localhost:8122/dav/`. |
| `403 Forbidden` with body `WebDAV requires HTTPS` | Client connected over plain HTTP while `filemanagement.webdav.require-https=true`, or reverse proxy did not send `X-Forwarded-Proto: https`. Check proxy headers and `server.forward-headers-strategy=native`. |
| `403 Forbidden` with empty body | Authenticated user lacks `WEBDAV_ACCESS` (or `ADMIN`), lacks a required operation permission (e.g., `REST_DELETE_FOLDER_TREE` when deleting a non-empty folder), or only has `READ` folder grant on a write operation. |
| `401 Unauthorized` loop in Windows Explorer | Wrong password (check `/settings/sign-ins` for `DAV` lockout), or Windows `WebClient` is refusing Basic auth over an untrusted/plain-HTTP URL. |
| Folder is missing or returns `404` | The user has no `READ`/`WRITE` folder or class grant on that folder. |
| Windows Explorer error `0x800700DF` ("file size exceeds limit") | Raise `FileSizeLimitInBytes` in the Windows `WebClient` registry key above 50 MB and restart `WebClient`. |
| Word opens file read-only / `423 Locked` | Another user currently holds the check-out lock (`13.4`). Inspect the file page in the web UI; wait for release/expiry or have an admin with `FORCE_UNLOCK_FILE` unlock it. |
| `_MORE_ITEMS_TRUNCATED.txt` appears in a folder | The folder contains more than `filemanagement.webdav.max-listing` items (default 5,000). Use the web UI search/explorer for massive folders or raise the limit carefully. |

---

## 7. Automated Test Coverage

* [WebDavWindowsTest.java](../src/test/java/com/hnp/filemanagement/webdav/WebDavWindowsTest.java) uses Windows WebClient, a loopback server on a random port and disposable accounts. Run `.\mvnw.cmd test "-Dtest=WebDavWindowsTest" "-Ddav.windows=true"` on a Windows machine already configured for local HTTP Basic with Docker running. The test removes its own mapping afterwards.
* [WebDavEndToEndTest.java](../src/test/java/com/hnp/filemanagement/webdav/WebDavEndToEndTest.java) — `OPTIONS`, HTTP Basic auth & `SignInAudit` (`DAV`), folder grants (`READ` vs `WRITE` vs hidden), `Depth: infinity` rejection, `PROPPATCH`, Windows Explorer 0-byte staging, non-overwriting versioning, `DownloadChannel.DAV`, `MKCOL`/`COPY`/`Overwrite: F` (`412`)/`MOVE`/`DELETE` to Recycle Bin, `REST_DELETE_FOLDER_TREE` gate, full Microsoft Office safe-save & `LOCK`/`UNLOCK`/`423 Locked` replay, scratch isolation, and profile drive card visibility.
* [WebDavHttpsAndScratchTest.java](../src/test/java/com/hnp/filemanagement/webdav/WebDavHttpsAndScratchTest.java) — `require-https=true` enforcement (`403` plain HTTP, a raw forwarded header alone is insufficient, `200`/`207` on secure requests), Office/OS temp-name classification, per-user isolation, and expired-file sweeping. Also the per-user scratch quota.
* [RememberedCredentialsTest.java](../src/test/java/com/hnp/filemanagement/identity/security/RememberedCredentialsTest.java) — what a remembered password may skip, and everything that ends it.
