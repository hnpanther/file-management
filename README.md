# File Management

A Spring Boot web application for managing files: uploading them into a folder tree, creating
new **versions** and alternative **formats** of the same logical file, publishing a subset of them
publicly, handing out temporary links to individual revisions, and downloading them again — with
a per-endpoint permission model, folder-level access control and a full audit trail.

Files are stored on the local filesystem; metadata lives in PostgreSQL. A small REST API
(`/api/v1/files`) exists for programmatic access, with API keys.

> **Status.** This branch (`redesign-arch`) is being restructured. Before adding features, read
> [docs/issues.md](docs/issues.md) — several of the entries there are things you will otherwise
> trip over. The plan is in [docs/roadmap.md](docs/roadmap.md).

## Documentation

| Document | What it covers |
|---|---|
| [docs/arch.md](docs/arch.md) | How the application is built **today** — domain model, layers, security, storage layout, request flows |
| [docs/schema.md](docs/schema.md) | Every table, column, key and index as it stands after all migrations — generated from the migrated database and checked on every build |
| [docs/issues.md](docs/issues.md) | Catalogued defects, security risks and technical debt, with file references |
| [docs/target-architecture.md](docs/target-architecture.md) | The architecture being migrated to |
| [docs/roadmap.md](docs/roadmap.md) | Sequenced plan: platform upgrade → restructuring → PostgreSQL → S3 |
| [docs/storage-copy.md](docs/storage-copy.md) | The storage copy: moving the files from the directory to the object store and back - settings, report, runbook |
| [AGENTS.md](AGENTS.md) | Conventions and guardrails for anyone (human or AI) changing this code |

## Requirements

* **Java 25** — the build targets 25 (`-release 25`) on Spring Boot 4.2.0; a JDK 25 on every host
* **Docker** — required to run the tests, optional for running the application
* **PostgreSQL 17 or 18** to run the application. `compose.yaml` provides one
* Maven — use the bundled wrapper, no local install needed

## Running locally

### 1. Database

```bash
docker compose up -d
```

That starts PostgreSQL 18 on `127.0.0.1:5434` - the port the default `spring.datasource.url`
expects - with the `file_management` database and user already created, UTF-8 with ICU's root
locale. Flyway creates the tables on first application start. For your own PostgreSQL, create the
database and its owner account as [docs/deployment.md](docs/deployment.md#creating-the-database-and-its-account)
says - nothing else is needed.

### 2. Configuration

Every setting is an environment variable with a default that suits a developer's machine. **Two defaults are secrets that anybody
who can read this repository knows** - the database password and the key that encrypts the secrets kept in the database. A
server sets its own: [what must be set, and how to make a key](docs/deployment.md#the-settings-that-must-not-stay-as-they-ship).

```bash
export FILEMANAGEMENT_DB_PASSWORD=file_management
export FILEMANAGEMENT_BASE_DIR=D:/LocalStorage/Project/Data/main/
export FILEMANAGEMENT_LOG_PATH=D:/LocalStorage/Project/Data/logs
```

Or copy `src/main/resources/application-local.properties.example` to
`application-local.properties` (gitignored) and run with the `local` profile:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=prod,local
```

With `prod` in the list the start asks for an encryption key of your own - the example file says how to make one.

`FILEMANAGEMENT_BASE_DIR` **must already exist**; with or without a separator at its end is the same. The application makes
its own directories underneath it.

### 3. Run

```bash
./mvnw spring-boot:run
```

The application listens on **http://localhost:8122**.

The `prod` and `local` profiles seed the permission table, the `ADMIN` and `USER` roles, and -
on the first start against an empty database - an administrator account, **`Admin`**. There is no
default password:

* set one before that first start with `FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD=<your password>`
  (the property `filemanagement.bootstrap.admin-password`, shown commented out in
  `application.properties`), or
* leave it unset, and a random password is generated and printed **once**, as a WARN line, to the
  console and to `logs/app_log.log` (`FILEMANAGEMENT_LOG_PATH`):

  ```bash
  grep "random password was generated" logs/app_log.log
  ```

Sign in and change it at once - a generated password stays readable in the log file. The setting
is read only while no `Admin` account exists; it does not change the password of one already
created.

### 4. Build a deployable artefact

```bash
./mvnw clean package
```

Produces `target/file-management.jar`, a self-contained executable:

```bash
java -jar target/file-management.jar
```

On a server: [docs/deployment.md](docs/deployment.md) (Linux and Windows services), or the Docker stacks in
[deploy/deploy.md](deploy/deploy.md).

## Running the tests

```bash
./mvnw verify
```

**A running Docker daemon is the only requirement.** The suite starts its own throwaway PostgreSQL
through Testcontainers and uses `./target/test-storage/` as the storage root, so there is nothing
to provision and nothing machine-specific to configure.

Over eight hundred tests: unit tests that need nothing, repository tests against a real PostgreSQL,
service tests through the real Spring beans, web tests through the real security chain, and a
few that read the repository's own sources (every `hasAuthority` names a real permission; the
externalised templates hold no Persian). The shared plumbing lives in
`src/test/java/com/hnp/filemanagement/support/`; the kinds are tabulated in
[docs/arch.md](docs/arch.md#12-tests).

## Concepts

**The folder tree.** Files are filed in folders, to any depth up to a configured limit (six):

```
Home → Folder → Folder → … → FileInfo → FileDetails
```

A name is what a file system accepts — spaces, dots and Persian are fine; separators,
`< > : " | ? *`, a trailing dot or space and the names Windows reserves are not — and it is
unique among its siblings. A top-level folder carries a `TagGroup` - a label group, not a
folder - and every file's tags are the names of the folders above it, in that group. Files are
stored by their own id, so the tree is created, renamed, moved and deleted from the file
explorer without a byte moving on disk.

**Personal folders.** `Home/Profiles/{username}`, made when a user is created (a ticked box on
the form) or later from the user's page — an administrator's decision either way. The user has
`WRITE` on their own folder, and it may carry a quota in megabytes, changed at any time, which
caps everything stored beneath it.

**FileInfo vs FileDetails.** A `FileInfo` is the *logical* file — "the Q3 report". A `FileDetails`
is one concrete artefact of it: a specific version in a specific format. Uploading `report.pdf`
creates one `FileInfo` and one `FileDetails` (v1, pdf). Uploading `report.docx` as a *format* of v1
adds a second `FileDetails` at the same version. Uploading a revised `report.pdf` as a *version*
adds a `FileDetails` at v2 and bumps `FileInfo.lastVersion`.

An uploaded file name must match the `FileInfo` name and end in an extension of letters and
digits; what may be in the rest of it is the folder rule above.

**Public vs private.** `FileInfo.state = 0` is public, `-1` is private. A file is downloadable
without authentication (`/files/public-download/{id}`) only when both its `FileInfo` and its
`FileDetails` have `state = 0` — and only while the administrator leaves the public pages open
to visitors (a run-time setting on `/settings/general`).

**Temporary share links.** Anyone who may read a file can hand out a link to one of its
revisions: `/share/{token}`, valid for a number of minutes (capped by a property), optionally
behind a password, optionally for a number of downloads. It works without signing in — the link
is the access — and stops working when it expires, is revoked, or runs out. Only a hash of the
token is stored.

**Permissions.** Authorities are fine-grained per-endpoint constants from `PermissionEnum`, granted
through roles. A user in a role named `ADMIN` additionally receives the synthetic `ADMIN` authority,
which satisfies every check.

**Active Directory.** Optional, off by default:

```properties
filemanagement.auth.ldap.activedirectory.enabled=true
filemanagement.auth.ldap.activedirectory.domain=your.domain
filemanagement.auth.ldap.activedirectory.url=ldap://your-dc
```

`User.loginType` controls which backend may authenticate a given account: `0` either, `1` local
database only, `2` Active Directory only.

## Storage layout

```
{base-dir}/files/s{id ÷ 1000}/{file id}/{fileNameWithoutExtension}/v{version}/{fileName}.{ext}
```

By the file's own id, sharded a thousand to a directory, so that no rename or move touches a
byte and no directory ever holds a million children. Files stored by older releases keep their
keys: `files/{file id}/…` (1.4.0) and `{Category}/{SubCategory}/…` before it — three layouts
under one root, all read through `file_details.storage_key`, which is the only record of where
the bytes are. The directory tree is **not** a mirror of the folder tree; a backup is the
database **and** `base-dir` together.

## Configuration reference

| Property | Default | Meaning |
|---|---|---|
| `server.port` | `8122` | |
| `spring.profiles.active` | `local` | `local` and `prod` seed permissions, roles and the admin user |
| `filemanagement.bootstrap.admin-password` | *(none)* | the `Admin` account's password on the first start of an empty database (`FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD`); unset, a random one is printed once to `app_log.log` |
| `spring.datasource.*` | — | PostgreSQL connection (`FILEMANAGEMENT_DB_URL`, `_USERNAME`, `_PASSWORD`) |
| `spring.jpa.hibernate.ddl-auto` | `validate` | schema is owned by Flyway |
| `filemanagement.storage.backend` | `filesystem` | where the bytes are: `filesystem` (under the storage root below) or `s3`, an S3-compatible object store (`FILEMANAGEMENT_S3_ENDPOINT`, `_BUCKET`, `_ACCESS_KEY`, `_SECRET_KEY`; see [deployment.md](docs/deployment.md#upgrading-from-251-to-260--an-object-store-as-the-backend-if-chosen)) |
| `filemanagement.base-dir` | `./TempFiles/files/main/` | storage root of the filesystem backend (`FILEMANAGEMENT_BASE_DIR`); unused on `s3` except by the copy to it. Named `file.management.base-dir` until 2.7.0 - the old name now stops the start |
| `filemanagement.time-zone` | `Asia/Tehran` | the zone the pages show times in (`FILEMANAGEMENT_TIME_ZONE`); the database stores instants, and the server's own zone is never used |
| `spring.servlet.multipart.max-file-size` | `20MB` | per-file upload cap (`FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`, e.g. `1GB`); above it a 413. Uploads stream, so memory does not grow with it - see [deployment.md, Large uploads](docs/deployment.md#large-uploads) |
| `spring.servlet.multipart.max-request-size` | `21MB` | per-request cap (`FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE`), a little above the file cap |
| `spring.servlet.multipart.location` | `./TempFiles/upload_temp/` | where an upload is written while it arrives (`FILEMANAGEMENT_UPLOAD_TEMP_DIR`) |
| `filemanagement.upload.temp-min-free` | `500MB` | what uploads leave free on that disk (`FILEMANAGEMENT_UPLOAD_TEMP_MIN_FREE`); past it an upload is refused, to be tried again later |
| `filemanagement.default.page-size` | `30` | rows per page in list views (at most 200) |
| `filemanagement.folder-access.enabled` | `false` | whether a person's folder grants are enforced as well as their permissions (API keys are always scoped) |
| `filemanagement.folders.max-depth` | `6` | how deep the tree may go below `Home` |
| `filemanagement.folders.max-delete-files` | `1000` | the most files one "delete this folder with everything in it" may remove |
| `filemanagement.profiles.default-quota-mb` | `0` | the quota a new personal folder starts with; `0` for none |
| `filemanagement.share-links.max-minutes` | `1440` | the longest a share link may live; a longer request is clamped to it |
| `filemanagement.share-links.default-minutes` | `60` | its validity when the maker does not say |
| `filemanagement.share-links.password` | `OPTIONAL` | `REQUIRED` refuses a link without a password |
| `filemanagement.downloads.enabled` | `true` | whether each download is recorded - who, from which address, which way (`FILEMANAGEMENT_DOWNLOADS_ENABLED`); never slows or fails a download |
| `filemanagement.downloads.retention-days` | `365` | how long a download record is kept; removed nightly, `0` keeps them for ever (`FILEMANAGEMENT_DOWNLOADS_RETENTION_DAYS`) |
| `filemanagement.storage.s3.timeouts.*` | connect `2`, read `30`, attempt `5`, call `15`, health `3` (seconds) | how long a call to the object store may take, so a hung store costs a request seconds (`FILEMANAGEMENT_S3_TIMEOUT_*`; 2.7.1) |
| `filemanagement.storage.s3.max-connections` | `200` | connections to the object store at once; each download in progress holds one - at least the server's request threads (`FILEMANAGEMENT_S3_MAX_CONNECTIONS`) |
| `filemanagement.storage.sweep-enabled` | `true` | whether the scheduled sweep of unfinished byte writes runs |
| `filemanagement.storage.sweep-every-minutes` | `15` | how often it runs |
| `filemanagement.storage.unfinished-after-minutes` | `60` | how old a byte write must be before it is treated as abandoned |
| `filemanagement.auth.lockout.max-failed-attempts` | `5` | wrong passwords in a row before a username is locked, on the form and on the WebDAV drive alike (`FILEMANAGEMENT_AUTH_MAX_FAILED_ATTEMPTS`; 2.7.4) |
| `filemanagement.auth.lockout.lock-minutes` | `15` | how long it stays locked, the right password included (`FILEMANAGEMENT_AUTH_LOCK_MINUTES`) |
| `filemanagement.auth.ldap.activedirectory.enabled` | `false` | |

The full list, including the share links' lock settings, is in
[docs/arch.md](docs/arch.md#11-configuration).

## REST API

`/api/v1/files`, stateless. An API key as `Authorization: Bearer fmk_…` — a key
reaches only the folders it was granted, whether or not folder access is enforced for people.
Requires the matching `API_*` permission or `ADMIN`.

| Method | Path |
|---|---|
| `GET` | `/api/v1/files/health-test` |
| `POST` | `/api/v1/files` — multipart; stored private unless `public-file=1` (or `true`) |
| `DELETE` | `/api/v1/files/file-info/{fileInfoId}/file-details/{fileDetailsId}` |
| `GET` | `/api/v1/files/file-info/{fileInfoId}/file-details/{fileDetailsId}/download` |
| `DELETE` / `GET` | `/api/v1/files/file-details/{fileDetailsId}`, `.../download` — the same two by the revision's id alone |

Full endpoint inventory, including the UI's own `/resource/**` endpoints, is in
[docs/arch.md](docs/arch.md#endpoint-inventory).

## Supported upload types

`pdf`, `txt`, `docx`, `xlsx`, `pptx`, `jpeg`, `png`, `mp4`, `mp3`.

Validation currently trusts the `Content-Type` the client sends — see
[issue 12](docs/issues.md#12-file-type-validation-trusts-the-client--s1).

## Repository

```
├── docs/                 architecture, issues, roadmap
├── compose.yaml          PostgreSQL for local runs
├── src/main/java/        application code
├── src/main/resources/
│   ├── db/migration/     Flyway migrations — the only source of schema (V3.0 onward)
│   ├── templates/        Thymeleaf views
│   └── static/           CSS and the public landing page
├── src/main/java/…/      one package per feature: audit, file, folder, identity,
│                         settings, storage, shared - each with domain/, persistence/, web/
└── src/test/java/
    ├── support/          Testcontainers and storage-root plumbing
    └── …                 each test in the package of what it tests
```
