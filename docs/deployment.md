# Running the Application as a Service — Windows and Linux

The application is a single executable JAR. Everything below is about making it start with the
machine, restart when it dies, write its logs somewhere a person can find them, and keep its two
halves of state — the PostgreSQL rows and the files on disk — backed up as the pair they are.

For how the application is built, see [arch.md](arch.md); for the commands and the working
agreement, [AGENTS.md](../AGENTS.md).

---

## Before anything else

| | |
|---|---|
| Java | **25** (`<java.version>` in `pom.xml`). A JRE is enough to run; the JDK is only needed to build |
| PostgreSQL | 17 or 18, with ICU ([creating the database](#creating-the-database-and-its-account)) |
| Artifact | `target/file-management.jar` — `<finalName>` is the artifact id, so the name has no version in it and the service definition does not change every release |
| Listens on | `8122` by default (`FILEMANAGEMENT_PORT`) |
| Profile | **`prod`, set by you** (`SPRING_PROFILES_ACTIVE=prod`): the jar ships with `local` ([the settings](#the-settings-that-must-not-stay-as-they-ship)) |

**Build on a machine with network access and deploy the JAR.** The target host needs neither Maven
nor a route to a repository mirror, and should not have one.

```bash
./mvnw clean package
# target/file-management.jar
```

**A JDK and a network route to a Maven mirror are the whole list.** Node is not needed to build,
and `node_modules/` can be absent: the Tailwind stylesheet is compiled by hand during development
and its output is committed, so the build has no front-end step at all. A test
(`UiResourceTest.nothingInTheBuildRequiresNode`) fails if that ever stops being true — see
[ui.md](ui.md) for why it is arranged this way.

### The artefact is a fat jar

`target/file-management.jar` is a Spring Boot **executable ("fat") jar**: the application, every
dependency (`BOOT-INF/lib/`, about a hundred of them) and the embedded Tomcat, launched by
`org.springframework.boot.loader.launch.JarLauncher`. `java -jar file-management.jar` is the whole
runtime. There is no `war`, no application server to install, no `lib/` directory to ship beside
it, and no classpath to assemble — the `spring-boot-maven-plugin` `repackage` goal builds it so,
and `pom.xml` says so explicitly. Copy one file.

### Configuring it from outside the jar

The jar carries `application.properties` with defaults, and every setting that must differ per
installation reads an environment variable (`FILEMANAGEMENT_DB_PASSWORD`, `FILEMANAGEMENT_BASE_DIR`,
…). Environment variables are the primary way, and both service definitions below set them. But
a properties file **beside the jar** works too, and is sometimes tidier — Spring Boot reads, in
this order, each one overriding the one before:

| Where | Notes |
|---|---|
| `application.properties` inside the jar | the shipped defaults |
| `./application.properties` | directly beside the jar |
| `./config/application.properties` | a `config/` directory next to the jar — the conventional place |
| `./config/*/application.properties` | any subdirectory of `config/`, for splitting settings across files |
| `--spring.config.additional-location=file:D:/somewhere/` | anywhere else, given on the command line |
| environment variables that are a **property's own name**, in capitals with `_` | `SPRING_DATASOURCE_URL`, `FILEMANAGEMENT_BASE_DIR` |
| `--property=value` on the command line | highest |

> **A `FILEMANAGEMENT_*` variable does not always win over a file.** The packaged file reads it
> (`spring.datasource.password=${FILEMANAGEMENT_DB_PASSWORD:…}`), so a file beside the jar that gives that property a value
> replaces the line, and the variable is then read by nobody - **without a word in the log**. This holds wherever the two names differ:
> the database (`FILEMANAGEMENT_DB_*`), the port, the encryption key and the store (`FILEMANAGEMENT_S3_*`), the upload sizes and directory,
> Active Directory, Tika, the metrics token. Where the variable is the property's own name (`FILEMANAGEMENT_BASE_DIR`,
> `FILEMANAGEMENT_LOG_PATH`, `FILEMANAGEMENT_API_PASSWORD_ACCOUNTS`) the variable wins. So: **each setting in one place only.**

Three things to know before relying on a file:

* **`./` is the working directory, not the jar's directory.** Both service definitions set it
  explicitly (`WorkingDirectory=` / `<workingdirectory>`); a `config/` beside the jar is only found
  if the service starts there.
* **An external file overrides property by property**; it does not replace the packaged one. Put
  only what differs in it. The packaged `spring.config.import` (the actuator and OpenAPI settings)
  still applies.
* **Profile-specific files work the same way**: `./config/application-prod.properties` is read
  because `prod` is the active profile, and `application-local.properties` beside the jar is read
  if you start with `--spring.profiles.active=prod,local` (the repository ships an `.example`).

So a Windows installation can be laid out as `D:\MyApp\file-management\config\application.properties`
holding the database URL, the directories and the port, with the password alone in an `<env>`
entry — or everything in `<env>`. Either is fine; do not do both for the same key (above: which one wins
depends on the key).

### The settings that must not stay as they ship

Do this **before** the first start. Every setting has two names, and either will do: the environment variable (the
service's `<env>`, `/etc/file-management.env`, `deploy/app/.env`) or the property, in the `config/application.properties`
beside the jar. **Set each in one place**: given in both, [which one counts depends on the setting](#configuring-it-from-outside-the-jar).

**1. Without these a server is wrong or open.** The first four are asked of every production server; the fifth of one that an
older integration calls.

| Variable | Property | What to give it |
|---|---|---|
| **`SPRING_PROFILES_ACTIVE`** | `spring.profiles.active` | `prod`. The jar ships with `local`, on which the public development key is accepted and the start does not check the folders' paths. The Docker image sets it |
| **`FILEMANAGEMENT_DB_URL`**, `FILEMANAGEMENT_DB_USERNAME` | `spring.datasource.url`, `.username` | `jdbc:postgresql://HOST:5432/file_management?sslmode=disable` (`sslmode=require` over a network) and the account that owns the database |
| **`FILEMANAGEMENT_DB_PASSWORD`** | `spring.datasource.password` | that account's password. The default is published in this repository; the start warns while it is used |
| **`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`** | `filemanagement.s3-api.secret-encryption-key` | [a random key](#making-the-random-values), made once. It encrypts every secret kept in the database: S3 keys, webhooks' secrets, the one-time code's sender. **On `prod` the application does not start with the development key** |
| `FILEMANAGEMENT_API_PASSWORD_ACCOUNTS` | `filemanagement.api.password-accounts` | *empty*, or the account an integration such as Oracle APEX still signs in with, until it has an API key ([the upgrade](#upgrading-from-2190-to-the-next-release--the-api-takes-a-key-only)) |

**2. Where things are kept, and how much is taken** - each has a default that starts, and none is right for a server:

| Variable | Default | Why it matters |
|---|---|---|
| `FILEMANAGEMENT_BASE_DIR` (`filemanagement.base-dir`) | `./TempFiles/files/main/` | Where every uploaded file is written. The default is inside the working tree, **and `TempFiles/` is in `.gitignore`** — so on a real host the data lands in a directory the repository deliberately ignores ([issue 45](issues.md#45-the-prod-profile-writes-into-the-working-tree--s3)) |
| `FILEMANAGEMENT_LOG_PATH` (`filemanagement.log.path`) | `./logs` | Same problem: relative to the working directory |
| `FILEMANAGEMENT_STORAGE_BACKEND` (`filemanagement.storage.backend`) | `filesystem` | Where the bytes are: `filesystem` (under `FILEMANAGEMENT_BASE_DIR`) or `s3` (an object store, with `FILEMANAGEMENT_S3_ENDPOINT`, `_BUCKET`, `_ACCESS_KEY`, `_SECRET_KEY`). **Switching an installation that already has files needs the copy first** ([2.5.1 → 2.6.0](#upgrading-from-251-to-260--an-object-store-as-the-backend-if-chosen)) |
| `FILEMANAGEMENT_TIME_ZONE` (`filemanagement.time-zone`) | `Asia/Tehran` | The zone the pages show times in and the day an API key expires on is read in (2.2.0). Leave it unless the people using the system are elsewhere; the database stores instants and the server's own zone is never used for either. An unknown zone stops the start |
| **`FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`** (`spring.servlet.multipart.max-file-size`) | `20MB` | **Set it: `1GB`.** The largest file the server takes; everything above it is a 413. The proxy in front must allow as much ([Large uploads](#large-uploads)) |
| **`FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE`** (`spring.servlet.multipart.max-request-size` and `server.tomcat.max-swallow-size`) | `21MB` | **Set it: `1025MB`** - a little above the file cap, for the form's other fields |
| **`FILEMANAGEMENT_UPLOAD_TEMP_DIR`** (`spring.servlet.multipart.location`) | `./TempFiles/upload_temp/`, below the working directory | **Set it: `D:\MyApp\file-management\upload-tmp`.** Every upload is written here while it arrives; it needs room for all the uploads in flight at once - ten 1 GB uploads, 10 GB. Created at the start if missing |
| `FILEMANAGEMENT_UPLOAD_TEMP_MIN_FREE` (`filemanagement.upload.temp-min-free`) | `500MB` | What uploads leave free on that disk: an upload that would take it is refused with "try again later" ([Large uploads](#large-uploads)). Raise it when the system or the database shares the disk |
| `FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD` (`filemanagement.bootstrap.admin-password`) | *(empty)* | The `Admin` account's password, used once: on the first start against an empty database, when `DataInitializer` creates the account. With nothing set it generates a random password and prints it **once**, at WARN, to the console and to `app_log.log` under `FILEMANAGEMENT_LOG_PATH` - see [finding it](#4-confirm-it-is-actually-up) below. Miss that line and the account is unusable. The first sign-in asks for a new password, and changing the variable later changes nothing: the account exists |

> **`FILEMANAGEMENT_BASE_DIR` with or without a trailing separator - both work, since 1.1.0.**
> The storage service used to concatenate strings (`baseDir + address + "/" + …`), so
> `/srv/file-management/files` without the slash produced `/srv/file-management/filesIMS/…`. Worse,
> from 1.1.0 half of it resolves paths properly (uploads, downloads) while the other half still
> concatenates (deleting a whole file): with `E:\FileManagementSystem\files\main` an upload landed
> in `main\IMS\…` and the delete of that same file looked in `mainIMS/…` and answered 404. The
> constructor now appends the separator when it is missing, so both halves name the same root.
> Write it with the separator anyway; it is what every example here shows. The path-containment
> check ([issue 16](issues.md#16-no-path-containment-check-at-the-storage-boundary--s2)) is a
> separate matter and still Phase 2.

**3. Only if the site uses it** - everything else can stay as it ships:

| For | Variables |
|---|---|
| An object store instead of a directory | `FILEMANAGEMENT_STORAGE_BACKEND=s3`, `FILEMANAGEMENT_S3_ENDPOINT`, `_BUCKET`, `_ACCESS_KEY`, `_SECRET_KEY` (these two are the store's, and not the encryption key above) |
| Active Directory | `FILEMANAGEMENT_AD_ENABLED=true`, `_AD_DOMAIN`, `_AD_URL` (`ldaps://…`), `_AD_TRUSTSTORE`, `_AD_TRUSTSTORE_PASSWORD` ([below](#active-directory-behind-a-load-balancer-with-self-signed-certificates)) |
| Reading files' contents and scans | `FILEMANAGEMENT_TIKA_TEXT_URL`, `FILEMANAGEMENT_TIKA_OCR_URL`; without Tika, `FILEMANAGEMENT_CONTENT_EXTRACTION_ENABLED=false` |
| Webhooks | `FILEMANAGEMENT_WEBHOOKS_ALLOWED_HOSTS`: the hosts that may be called, by name (ships as `*.hnp.local`); nobody uses them: `FILEMANAGEMENT_WEBHOOKS_ENABLED=false` |
| The network drive | `FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS=true` where the site has https - it signs in with a password; not used: `FILEMANAGEMENT_WEBDAV_ENABLED=false` |
| Prometheus | `FILEMANAGEMENT_METRICS_TOKEN`: a random value; empty, nobody reads the metrics |
| Watching the backup | `FILEMANAGEMENT_MONITORING_BACKUP_DIRECTORY` |
| A proxy that is neither on this host nor on a private address | `SERVER_TOMCAT_REMOTEIP_INTERNALPROXIES`: a regular expression of its address. Without it the application takes every visitor for the proxy, and https for http |

**The same in one file**, for whoever prefers it to the environment - `config/application.properties` beside the jar, readable by the
service's account alone. **Take the same settings out of the environment** (`<env>`, `/etc/file-management.env`):

```properties
spring.profiles.active=prod
spring.datasource.url=jdbc:postgresql://localhost:5432/file_management?sslmode=disable
spring.datasource.username=file_management
spring.datasource.password=<the database password>
filemanagement.s3-api.secret-encryption-key=<the 44 characters>
filemanagement.base-dir=D:/MyApp/file-management/files/
filemanagement.log.path=D:/MyApp/file-management/ProdLog
spring.servlet.multipart.location=D:/MyApp/file-management/upload-tmp
spring.servlet.multipart.max-file-size=1GB
spring.servlet.multipart.max-request-size=1025MB
server.tomcat.max-swallow-size=1025MB
# Only while an integration still signs in to /api with a password:
filemanagement.api.password-accounts=
```

(Forward slashes: in a `.properties` file a backslash is an escape and `D:\MyApp` is not that path.)

Every variable and its default is in `application.properties` inside the jar, with a comment; the Docker stack's are in
`deploy/app/.env.example`.

### Making the random values

**The encryption key** (`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`) is exactly 32 random bytes in base64: 44 characters, ending in `=`.

```bash
# Linux, or Git Bash on Windows
openssl rand -base64 32
```

```powershell
# Windows PowerShell - nothing to install
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

**A password, or the metrics token**: the same with 24 bytes.

```bash
openssl rand -base64 24
```

```powershell
$b = New-Object byte[] 24; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

(`Get-Random`, which this page used to show, is not made for secrets.) Then set it - an example of each:

```ini
# /etc/file-management.env (Linux) and deploy/app/.env (Docker): the value as it is, no quotes
FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY=<the 44 characters>
```

```xml
<!-- FileManagement.xml (Windows service) -->
<env name="FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY" value="<the 44 characters>"/>
```

```properties
# config/application.properties beside the jar, on either
filemanagement.s3-api.secret-encryption-key=<the 44 characters>
```

Make the key **once for the installation**, not per server start or per upgrade; keep a copy in a password manager, **apart
from the database's backups**: whoever has both can read the secrets, and whoever has the backup without it cannot use them.
To change it, see [the S3 keys' master key](#the-s3-keys-master-key-290).

### The directories the service owns

Both are relative to the **working directory** the service starts in unless set to absolute paths,
which is why every service definition below sets the working directory explicitly. A service that
starts in `C:\Windows\System32` will happily create `C:\Windows\System32\TempFiles` and nobody will
find it again.

| Path | Holds | Back up? |
|---|---|---|
| `FILEMANAGEMENT_LOG_PATH` | `app_log.log` and `archived/` | No — rotated daily / 10 MB, 10 kept |
| `FILEMANAGEMENT_BASE_DIR` | every uploaded file, as `files/s{id ÷ 1000}/{file id}/rev/v{n}/{revision external id}.{ext}` since 2.10.0 (older files keep their own layout, the title in it) - on the `filesystem` backend; on `s3` the same keys are objects in the bucket | **Yes, with the database** |

> **The file directory and the database must be backed up together.** The rows and the bytes are
> only meaningful as a pair: `file_info` and `file_details` hold the paths, never the content. A
> restore of one without the other leaves rows pointing at files that are gone, or files nothing
> references. See [Backups](#backups--one-job-both-halves).

### Large uploads

The server's cap on one file is **20 MB** unless it is set. Four variables:

| Variable | Default | Meaning |
|---|---|---|
| `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE` | `20MB` | the largest file the server takes - `500MB`, `1GB`. The upload policy's per-kind limits sit under it, the ADMIN role may upload up to it, and a v2 `PUT` is bounded by it too. Above it: `413`, with the cap in the answer |
| `FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE` | `21MB` | the whole request - the file plus the form's other fields, a few hundred bytes; keep it a little above the file cap (`1025MB` for `1GB`) |
| `FILEMANAGEMENT_UPLOAD_TEMP_DIR` | `./TempFiles/upload_temp/` | where an upload is written while it arrives |
| `FILEMANAGEMENT_UPLOAD_TEMP_MIN_FREE` | `500MB` | what uploads leave free on the disk of that directory |

**A lower limit for one way in** - the web pages, v1, v2, the network drive, S3, the IMS - is set in the application, on
`/settings/upload`, and holds at once. It can only be lower than `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`; an empty box is
that cap.

> **Set the first three on every installation that takes large files** - production included:
>
> ```ini
> FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE=1GB
> FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE=1025MB
> FILEMANAGEMENT_UPLOAD_TEMP_DIR=D:\MyApp\file-management\upload-tmp
> ```
>
> In `FileManagement.xml` they are three `<env>` entries ([the service definition](#2-the-service-definition));
> on Linux, three lines of `/etc/file-management.env`. And raise the proxy's limit with them
> (below) - without it, the proxy refuses what the application would take.

**Memory does not grow with the cap; the temporary directory does.** Nothing holds a file in
memory: Tomcat writes a form's file part to a temporary file as it arrives (a v2 `PUT` is written
to the same directory), and the application streams it from there to storage, computing its
SHA-256 on the way - the IMS too, its evidence and controlled documents included. So the heap stays as it is
(tried with 800 MB: files of 5 GB, and three of 2 GB at once), and the temporary directory needs room for every upload in flight at once: ten simultaneous 1 GB
uploads need 10 GB there. A finished or refused upload's temporary file is deleted at once. **If the storage is on the
same disk, an upload needs twice its size for the moment it is copied**: give the temporary directory a disk of its own
where files are large.

Two things are still worked on in memory and bounded for it: a Word file that is filled, stamped or signed (25 MB,
packed or unpacked - a larger one is stored and downloaded like any other, and signing it is refused in words), and a
signature's image (512 KB).

**When the temporary disk has no room**, an upload is refused before it is written, instead of all of them failing
together on a full disk: what is free, less `FILEMANAGEMENT_UPLOAD_TEMP_MIN_FREE`, less what the uploads in progress have
yet to write. Beside an upload of theirs in progress, a person's next one may take at most half of the room that is left.
The person reads a sentence in Persian; v1 and v2 answer `503` with `Retry-After: 60`, S3 `503 ServiceUnavailable`, the
drive `507`. The log says how it stood:

```text
no temporary room for 5368709120 more bytes in D:\MyApp\file-management\upload-tmp: 6442450944 free, 524288000 kept free, 2147483648 awaited by 2 uploads
```

Parts of a multipart S3 upload wait in the same directory until it is completed, and count as used. What a killed
process left there is removed at the next start and, once it is a day old, by the hour - in the directory that
`FILEMANAGEMENT_UPLOAD_TEMP_DIR` names, and only the uploads' own files.

**When `FILEMANAGEMENT_UPLOAD_TEMP_DIR` is not set**, it is `TempFiles/upload_temp/` below the directory the service runs
in (`<workingdirectory>`, `WorkingDirectory=`) - the disk the application is installed on, which may be the system drive or
the one the database is on. **The start says which directory it is**, in one line of `app_log.log`:

```text
uploads are written to D:\MyApp\file-management\upload-tmp while they arrive (FILEMANAGEMENT_UPLOAD_TEMP_DIR)
```

Up to 2.19.0 forms did not follow a relative directory, this default included: Tomcat wrote them below a temporary directory
of its own, under `java.io.tmpdir` - for a Windows service somewhere in `C:\Windows`, the system drive
([issue 143](issues.md#143-with-a-relative-temporary-directory-forms-were-written-somewhere-else--s3)).

The directory is created at the start if it does not exist, and the start stops
with the reason if the service account cannot write to it - rather than the first upload failing.
It must not be inside `FILEMANAGEMENT_BASE_DIR`, and it is not backed up.

The storage directory needs the space as well, of course, and a quota on a personal folder counts
every revision.

**The reverse proxy has its own limit, and it is usually the one that refuses first**:

* **IIS**: `maxAllowedContentLength` (request filtering) is **30,000,000 bytes by default** - about
  28 MB. Raise it in the site's `web.config`, and ARR's proxy time-out with it, so a slow upload is
  not cut off halfway:

  ```xml
  <system.webServer>
    <security>
      <requestFiltering>
        <requestLimits maxAllowedContentLength="1100000000" />  <!-- bytes: a little above 1 GB -->
      </requestFiltering>
    </security>
  </system.webServer>
  ```

  and in IIS Manager, *Application Request Routing Cache* → *Server Proxy Settings* → *Time-out*:
  several minutes (600 seconds for 1 GB over a slow link).
* **nginx**: `client_max_body_size 1100m;`, `proxy_request_buffering off;` (otherwise nginx
  writes the whole upload to its own temporary file before passing it on - twice the disk, and the
  application sees nothing until the end), and `client_body_timeout`, `proxy_send_timeout`,
  `proxy_read_timeout` of several minutes.

**The answer comes after the file is stored, not after its last byte is sent.** The copy from the temporary directory to
the storage takes some 11 to 16 seconds for a GB on an SSD, and several times that on a hard disk that holds both; a proxy or an
integration that gives up sooner reports a failure of a file that is then stored. Give both a read timeout for the largest
file expected. Only an S3 multipart completion tells its client that it is still at work
(`FILEMANAGEMENT_S3_MULTIPART_KEEP_ALIVE_SECONDS`, 10).

A refused upload is not always the application's 413 page: when the proxy refuses it, the proxy
answers; and when a request is above `FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE`, Tomcat reads no more of it than that
and the browser may report a reset connection instead. Both mean the same thing - the file is larger than a
limit on the way.

**A download of a large file** streams from storage and honours `Range`, so a client can resume;
nothing to set.

### One decision to make deliberately: folder access

`filemanagement.folder-access.enabled` decides whether folder-level access control is enforced
(roadmap [Phase 6](roadmap.md#phase-6--two-tier-authorization-endpoint-permissions-and-folder-access)).

It ships **on** (`FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true`, fail-closed) across `application.properties`, `deploy/app/.env.example`, and every production service sample below. **`false` lets
everybody who may read files read all of them**: never copy `false` into a live service.

**Create the folder grants before inviting non-administrator users.** With it on and no `role_folder` rows, every
non-administrator sees an empty tree and an empty file list — the model fails closed, which is
correct and also indistinguishable from "the application is broken" if you were not expecting it.
The order is: sign in as `Admin`, grant folders on the role edit page, and verify what each role reaches.
If you must temporarily run an initial migration from an older ungranted installation with
`FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=false`, treat it as a short, explicitly tracked exception
(the role page warns loudly while it is off) and switch it back to `true` immediately once grants are verified.

Two things that are easy to miss when you do turn it on:

* a role needs `FILE_TREE_PAGE` to reach the tree at all;
* an API key used on `/api/v1/files` reaches the folders it was granted, whatever this switch says.

---

# Linux — systemd

## 1. User, directories, permissions

A dedicated unprivileged account. The service never needs root: it binds 8122, not 443.

```bash
sudo useradd --system --home /opt/file-management --shell /usr/sbin/nologin filemgmt
sudo mkdir -p /opt/file-management/{files,logs,upload-tmp}
sudo cp file-management.jar /opt/file-management/app.jar
sudo chown -R filemgmt:filemgmt /opt/file-management
sudo chmod 750 /opt/file-management
```

## 2. The environment file

Keep secrets out of the unit file: a unit is world-readable, an environment file does not have to be.

```bash
sudo install -o root -g filemgmt -m 640 /dev/null /etc/file-management.env
sudo nano /etc/file-management.env
```

```ini
# /etc/file-management.env  — chmod 640, owned root:filemgmt
SPRING_PROFILES_ACTIVE=prod

FILEMANAGEMENT_DB_URL=jdbc:postgresql://localhost:5432/file_management?sslmode=disable
FILEMANAGEMENT_DB_USERNAME=file_management
FILEMANAGEMENT_DB_PASSWORD=<a real password>

# The files. It must exist: it is not created for you.
FILEMANAGEMENT_BASE_DIR=/opt/file-management/files/
FILEMANAGEMENT_LOG_PATH=/opt/file-management/logs
FILEMANAGEMENT_PORT=8122

# Only on the very first boot, to avoid hunting for the generated password in the log.
FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD=<a real password>

# Required: encrypts the secrets kept in the database. Made once - see "Making the random values".
FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY=<the output of: openssl rand -base64 32>

# An integration that still signs in to /api with a password (Oracle APEX before it has a key). Empty: keys only.
FILEMANAGEMENT_API_PASSWORD_ACCOUNTS=

# Uploads up to 1 GB, waiting on the data disk while they arrive - set all three.
# See "Large uploads", and raise the proxy's limit with them.
FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE=1GB
FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE=1025MB
FILEMANAGEMENT_UPLOAD_TEMP_DIR=/opt/file-management/upload-tmp

# Enforced (true) in production: non-administrators reach only granted folders.
# Never set false on a live server except as a brief, audited migration exception.
FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true

# Active Directory — off unless the site uses it. See "Active Directory behind a load balancer".
FILEMANAGEMENT_AD_ENABLED=false
FILEMANAGEMENT_AD_DOMAIN=
FILEMANAGEMENT_AD_URL=
FILEMANAGEMENT_AD_TRUSTSTORE=
FILEMANAGEMENT_AD_TRUSTSTORE_PASSWORD=
FILEMANAGEMENT_AD_VERIFY_HOSTNAME=true
FILEMANAGEMENT_AD_VERIFY_CERTIFICATE=true
```

`systemd` does **not** expand shell syntax in these files. `A=$B` is the literal string `$B`, and
quotes become part of the value. Write plain literals.

On the Active Directory block specifically, two failures that point somewhere else:

* **`FILEMANAGEMENT_AD_DOMAIN` is the UPN suffix, not the domain controller's hostname.** The bind is
  `username@<domain>`, so it has to be the suffix Active Directory itself accepts. Wrong here, every
  user gets an ordinary *invalid credentials* error and it reads as a password problem.
* **A user must already exist in the `app_user` table** (`user` before 1.7.0). AD verifies the
  password; it does not create accounts. `app_user.login_type` then decides which backend may
  accept that account — `0` either, `1` local only, `2` AD only.

### `ldaps://` — "Connection to LDAP server failed", and what is actually failing

Plain `ldap://…:389` sends every password across the network in the clear; `ldaps://…:636` is
what production should use. But it adds a TLS handshake to the login, and when that handshake
fails the log says only

```
InternalAuthenticationServiceException: Connection to LDAP server failed
  Caused by: CommunicationException: simple bind failed: <host>:636
    Caused by: SocketException: Connection or outbound has closed
```

— every user is refused, and nothing in that message says *why* the TLS layer gave up. The JVM
is the client here, and it is the JVM's rules that decide. Three causes cover nearly every case:

1. **The host in the URL is not the name on the domain controller's certificate.** The JVM
   verifies that the hostname matches the certificate (endpoint identification is on by default
   for LDAPS). A certificate on a DC names that DC — `dc01.site.example` — and a URL that uses the
   **domain** name (`ldaps://site.example:636`, which DNS answers with any DC) fails the check,
   whereas `ldap://` on the same name worked because there was no certificate to check. Use a
   DC's fully-qualified hostname, exactly as it appears in the certificate's Subject Alternative
   Names.
2. **The certificate is not trusted.** Domain controllers usually carry a certificate from the
   organisation's own CA, which the JVM does not know. Import that CA's certificate (not the DC's
   own, which rotates) into a truststore beside the jar and point the JVM at it:

   ```powershell
   keytool -importcert -alias corp-ca -file corp-root-ca.cer `
     -keystore D:\MyApp\file-management\config\truststore.p12 -storetype PKCS12 -storepass changeit
   ```

   then, in `<arguments>` before `-jar`:
   `-Djavax.net.ssl.trustStore=D:\MyApp\file-management\config\truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12`.
   A file beside the jar rather than the JDK's own `cacerts`: the JDK gets upgraded, and its
   `cacerts` goes with it.
3. **The domain controller only offers TLS 1.0 / 1.1**, which the JDK has disabled for years.
   The fix belongs on the DC (enable TLS 1.2); re-enabling old TLS in the JVM is the wrong side.

**Find out which before changing anything.** Start the jar once by hand with handshake
debugging and try one login:

```powershell
& "…\java.exe" -Djavax.net.debug=ssl:handshake -jar file-management.jar
```

The reason appears in plain words in that output — `No subject alternative DNS name matching …`
(cause 1), `PKIX path building failed` / `unable to find valid certification path` (cause 2), or
`protocol_version` / `handshake_failure` (cause 3). Or, without the application, inspect what the
DC presents: `openssl s_client -connect dc01.site.example:636 -showcerts`.

Meanwhile, `FILEMANAGEMENT_AD_URL=ldap://dc01.site.example:389` restores logins exactly as they
worked before — with the password on the wire in the clear, so as a stopgap only.

### Active Directory behind a load balancer, with self-signed certificates

The usual production shape is not one controller with a public certificate. It is a domain name
(`site.example`) that DNS answers with any of several controllers, each with its own self-signed
certificate, and not all of them necessarily listening on 636. Configured naïvely as
`ldaps://site.example:636` that fails three ways at once: the name is not on any certificate, no
certificate is trusted, and a controller without 636 turns some logins into a wait for a TCP
timeout. The provider is built for exactly this shape; the settings map onto it one to one.

**1. List the controllers, not the balancer.** JNDI takes a space- or comma-separated list and
tries each in order until one connects, so the application does its own fail-over:

```
FILEMANAGEMENT_AD_URL=ldaps://dc01.site.example:636 ldaps://dc02.site.example:636 ldaps://dc03.site.example:636
```

A controller that does not listen on 636 refuses the connection in milliseconds and the next is
tried; one that is down but not refusing is bounded by `FILEMANAGEMENT_AD_CONNECT_TIMEOUT_MS`
(default 5 s) instead of the operating system's twenty-odd seconds. Put the controllers most
likely to be up first. Do **not** mix `ldap://` into the list to cover a controller without TLS:
every login that fails over to it sends the password in the clear, and the start-up log warns
about any `ldap://` entry for that reason. Fix that controller instead.

**2. Pin the certificates.** Export each controller's certificate once and put them in one
PKCS12 beside the jar. On a machine that can reach the controllers:

```powershell
# one per controller; -servername matters when a controller carries several names
openssl s_client -connect dc01.site.example:636 -servername dc01.site.example -showcerts </dev/null `
  | openssl x509 -outform PEM > dc01.cer
keytool -importcert -noprompt -alias dc01 -file dc01.cer `
  -keystore D:\MyApp\file-management\config\ad-truststore.p12 -storetype PKCS12 -storepass <password>
```

or, on the controller itself, export the certificate from the local machine store
(`certlm.msc` → Personal → Certificates → the one issued to the controller → Export, without the
private key, DER or Base-64). If the controllers' certificates were issued by an internal CA,
import that CA's certificate instead — one entry, and it survives the controllers' renewals.
Then:

```
FILEMANAGEMENT_AD_TRUSTSTORE=D:\MyApp\file-management\config\ad-truststore.p12
FILEMANAGEMENT_AD_TRUSTSTORE_PASSWORD=<password>
```

The JVM's own `cacerts` is not touched, and nothing goes on the command line. Self-signed
certificates expire and get replaced: when a controller's changes, logins through that
controller start failing over to the others (the log shows the handshake failure) until its new
certificate is imported. Put "re-export after renewing a DC certificate" wherever that renewal
is tracked.

**3. Only if you must use the balancer name:** `FILEMANAGEMENT_AD_URL=ldaps://site.example:636`
works with `FILEMANAGEMENT_AD_VERIFY_HOSTNAME=false` — the hostname check is switched off, and
*only* that check. The certificate is still verified against the truststore, and since the
truststore holds nothing but the controllers' own certificates, that verification is what proves
which server answered. Without a truststore the switch is refused at start-up: encryption to a
server whose identity nothing checks is not worth having. Prefer step 1 anyway; a balancer in
front of LDAP adds a hop and hides which controller misbehaved.

**4. Or verify nothing.** `FILEMANAGEMENT_AD_VERIFY_CERTIFICATE=false` accepts any certificate
and any name — exactly what a Python `ldap3` client does with `ssl.CERT_NONE`, and the reason
such a script "just works" against the same controllers. Logins then succeed against anything
that speaks TLS on 636, including a machine on the path pretending to be a controller, which
would read every password. The connection is encrypted; the other end is unverified. Take it
as a conscious decision on a network you consider closed, not as the fix for a handshake error
whose real cause is one export command away (step 2). The start-up log says so, in capitals.

**What the start-up log says**, so this can be checked without a login attempt:

```
Active Directory TLS trust: D:\MyApp\file-management\config\ad-truststore.p12 (PKCS12)
Active Directory authentication: domain=site.example, servers=ldaps://dc01.site.example:636 ldaps://dc02.site.example:636, connect timeout 5000 ms, read timeout 10000 ms
```

plus a WARN line per `ldap://` server and one if hostname verification is off.

## 3. The unit

```ini
# /etc/systemd/system/file-management.service
[Unit]
Description=File management application
# Wants=, not Requires=: PostgreSQL usually lives on this host, but if it moves to another machine the
# unit must still start and wait rather than refuse.
Wants=postgresql.service network-online.target
After=postgresql.service network-online.target
# Do not give up after repeated fast failures: a database down for twenty minutes must not leave
# the application dead once it comes back.
StartLimitIntervalSec=0

[Service]
Type=simple
User=filemgmt
Group=filemgmt
WorkingDirectory=/opt/file-management
EnvironmentFile=/etc/file-management.env

ExecStart=/usr/bin/java -Xms256m -Xmx1g -Dfile.encoding=UTF-8 -Duser.timezone=Asia/Tehran \
          -jar /opt/file-management/app.jar

# Restart on any exit including a clean one — a clean exit here means something stopped the
# application, and this service has no reason to end on its own.
Restart=always
RestartSec=10s

ProtectSystem=full
ProtectHome=true
PrivateTmp=true
NoNewPrivileges=true
ReadWritePaths=/opt/file-management

# Logback already writes a rotated file under FILEMANAGEMENT_LOG_PATH. The journal keeps only what
# the JVM prints before Logback starts.
StandardOutput=journal
StandardError=journal
SyslogIdentifier=file-management

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now file-management
sudo systemctl status file-management
sudo journalctl -u file-management -f
```

## 4. Confirm it is actually up

Three probes, and they answer different questions. **Point a load balancer at readiness**, not at
the other two.

```bash
# Readiness: can it serve traffic? UP only when the database answers AND the storage does - the
# bucket on s3, the storage root (a writable directory) on the filesystem. What a load balancer
# acts on.
curl -sS http://localhost:8122/actuator/health/readiness    # {"status":"UP"}

# Liveness: is the process alive? A DOWN here is what a restart fixes - so nothing outside the
# process is in it: a database that is down is not fixed by a restart.
curl -sS http://localhost:8122/actuator/health/liveness     # {"status":"UP"}

# The aggregate: everything above, plus the working directory's free disk space.
curl -sS http://localhost:8122/actuator/health              # {"status":"UP"}

# Which build is actually running - the question to ask after every upgrade.
curl -sS http://localhost:8122/actuator/info
```

| Check | In readiness | In the aggregate | What it asks |
|---|---|---|---|
| `db` | yes | yes | a pooled connection answers `isValid()` |
| `blobStore` | yes | yes | s3: the bucket answers a `HeadBucket` within `FILEMANAGEMENT_S3_TIMEOUT_HEALTH_SECONDS` (3 s); filesystem: `FILEMANAGEMENT_BASE_DIR` is a directory the service may write to |
| `readinessState` | yes | yes | the application's own state: started, not shutting down |
| `livenessState` | no - it is liveness, alone | yes | the process is not broken beyond what it can recover from |
| `diskSpace` | no | yes | more than 10 MB free where the service started - the working directory, not the storage root |

A DOWN is `503` with `{"status":"DOWN"}`. Two things for whoever sets the probe up:

* **Give it a timeout of five seconds or more, and count a timeout as DOWN.** A store that hangs
  answers DOWN in three seconds; a database that is gone can take up to the pool's connection
  timeout (Hikari's 30 s) before the check gives up.
* **On the filesystem backend the storage root must exist before the first start** - it is not
  created for you (on a share that is not mounted, creating it would put new files on the wrong
  disk); until it exists readiness is DOWN and `app_log.log` says so at the start.

Until 2.7.3 readiness held only the application's own state and stayed UP with the database or
the storage gone (issue 104); anything that watched it then saw nothing.

The three health URLs need no credential, so a probe does not need one either. They answer `UP` or
`DOWN` and nothing else: component names and failure reasons are switched off deliberately, in
`management.properties`, because whoever can reach the port should not be able to read the shape of
the inside of the process. **When something is DOWN the reason is in the log**, not in the response.

Everything else under `/actuator` answers 403, whether or not it has been exposed - `/actuator/prometheus` too, unless the metrics
token is set and sent ([monitoring.md](monitoring.md#the-metrics-for-prometheus)).

> **Do not use `GET /login` as a health check.** It renders without touching the database, so it
> answers 200 with the database down - which is how a load balancer comes to send traffic to an
> application that cannot serve any. It was the best substitute available before the actuator
> existed; it is not one now.

On the first boot, find the generated administrator password if you did not set
`FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD`:

```bash
grep -n "random password was generated" /opt/file-management/logs/app_log.log
# or, when it ran under systemd:
journalctl -u file-management | grep "random password was generated"
```

The line reads `A random password was generated for the "Admin" account: ...`. It is printed
**once**. If it has scrolled out of a rotated file, the account has to be reset in the database.
**Sign in as `Admin` and change the password straight away**: the generated one stays in that log
file, in the clear, for as long as the file and its archives are kept, and anyone who can read the
logs can read it.

## 5. Upgrades

```bash
sudo systemctl stop file-management
sudo cp file-management.jar /opt/file-management/app.jar
sudo chown filemgmt:filemgmt /opt/file-management/app.jar
sudo systemctl start file-management
```

**Take a database backup first.** Flyway applies any new migration on the next boot, and a migration
is not undone by putting the old JAR back — the old code then meets a schema it does not know.
`ddl-auto=validate` turns that into a refusal to start rather than silent damage, which is the
failure you want, but it is still a stopped application.

### Upgrading from 1.0.0 to 1.1.0

This is not a jar swap. 1.1.0 carries the Spring Boot 4 upgrade, eight migrations
(`V1.3` to `V2.4`), fourteen new permissions and folder-level access control. Read this section
to the end before stopping the service; the whole upgrade is one stop-start, but three of the
steps happen *before* it and two *after*.

**Before — on a copy of the production database, or read-only against it:**

1. **Java 21 on the host**, as before — 1.0.0 already required it. `java -version` on the
   target, not on your machine.

2. **Confirm what Flyway thinks is applied.** The plan below assumes `V1.0`–`V1.2`:

   ```sql
   SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
   ```

3. **`V1.3` adds four unique constraints and fails, cleanly, if existing rows violate one.** Find
   them first; each query must return nothing:

   ```sql
   SELECT file_category_id, sub_category_name, COUNT(*) FROM file_sub_category
   GROUP BY file_category_id, sub_category_name HAVING COUNT(*) > 1;

   SELECT file_sub_category_id, tag_name, COUNT(*) FROM main_tag_file
   GROUP BY file_sub_category_id, tag_name HAVING COUNT(*) > 1;

   SELECT file_sub_category_id, file_name, COUNT(*) FROM file_info
   GROUP BY file_sub_category_id, file_name HAVING COUNT(*) > 1;

   SELECT file_info_id, version, file_extension, COUNT(*) FROM file_details
   GROUP BY file_info_id, version, file_extension HAVING COUNT(*) > 1;
   ```

   Names compare case-insensitively (the tables collate `utf8mb4_unicode_ci`), so `HSED` and
   `hsed` under one parent are a duplicate. Resolve any hit in the application *before* the
   upgrade; a failed migration leaves Flyway stopped with the version marked failed, and the
   service will not start until it is repaired.

4. **`V2.4` merges same-named taxonomy rows into one tag.** This is by design (roadmap 7.3) but
   it is a decision about real data, so look at it: the pre-flight query at the top of
   `V2.4__Add_Tags.sql` lists every name that will become a single tag and which rows it comes
   from. Nothing is deleted or renamed — the folders stay distinct — but know what it will do.

5. **Back up the database and the file directory together** ([Backups](#backups--one-job-both-halves)).

**The upgrade:** stop, replace the jar, start. Watch the log for `Successfully applied 8
migrations` and for the `seeded 14 new permission(s)` line from `DataInitializer`. If Flyway
fails, the application does not start and the database is exactly as far as the last successful
migration — restore the backup, fix the cause, try again.

**After — with the service up:**

6. **Verify the backfills.** Each of these must return nothing; they are the same queries the
   migrations document and the test suite runs on every build:

   ```sql
   -- V1.4: every category, sub-category and main tag has exactly one folder
   SELECT 'category' AS kind, c.id FROM file_category c
     LEFT JOIN folder f ON f.source_type = 'CATEGORY' AND f.source_id = c.id WHERE f.id IS NULL
   UNION ALL
   SELECT 'sub_category', sc.id FROM file_sub_category sc
     LEFT JOIN folder f ON f.source_type = 'SUB_CATEGORY' AND f.source_id = sc.id WHERE f.id IS NULL
   UNION ALL
   SELECT 'main_tag', mt.id FROM main_tag_file mt
     LEFT JOIN folder f ON f.source_type = 'MAIN_TAG' AND f.source_id = mt.id WHERE f.id IS NULL;

   -- V2.2: the storage key is the relative path
   SELECT id FROM file_details WHERE storage_key <> relative_path OR storage_key = '';

   -- V2.3: every file is in the folder that mirrors its main tag
   SELECT fi.id FROM file_info fi LEFT JOIN folder f ON f.id = fi.folder_id
   WHERE fi.folder_id IS NULL OR f.source_type <> 'MAIN_TAG' OR f.source_id <> fi.main_tag_file_id;
   ```

   and the `V2.4` verification query from the top of `V2.4__Add_Tags.sql`.

7. **Grant the new permissions.** `DataInitializer` inserts a `permission` row for every new
   constant but grants none of them to any role — `ADMIN` bypasses the check and needs nothing.
   On the roles page, give:

   | To whom | Permissions |
   |---|---|
   | anyone who should browse | `FILE_TREE_PAGE`, `REST_GET_FILE_TREE`, `REST_SEARCH_FILE_TREE`, `FILE_EXPLORER_PAGE`, `REST_GET_FOLDER_CONTENT`, `REST_SEARCH_FOLDER_CONTENT` |
   | whoever looks after API keys | `GET_ALL_API_KEY_PAGE`, `CREATE_API_KEY_PAGE`, `SAVE_NEW_API_KEY`, `UPDATE_API_KEY_PAGE`, `SAVE_UPDATED_API_KEY`, `REVOKE_API_KEY` - since the release after 2.19.0 only an administrator makes or changes one; anybody else sees them and revokes |
   | whoever reads the API documentation | `VIEW_API_DOCS` (`/swagger-ui/index.html`) |

   `API_KEY` is not for people: every API key carries it and no user should.

8. **Folder access on upgrade from 1.0.** In 1.1.0 `FILEMANAGEMENT_FOLDER_ACCESS_ENABLED`
   defaulted to `false`; in current releases it defaults to **`true`** (fail-closed). When
   upgrading a legacy 1.0 installation that has no `role_folder` grants yet, grant folders to each
   role on its edit page as `Admin` (or temporarily set `FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=false`
   only while creating and verifying grants), then keep it set to `true` — see
   [the decision above](#one-decision-to-make-deliberately-folder-access). With it on and no
   grants, every non-administrator sees an empty tree.

**What users will notice on day one**, with folder access still off: the file explorer and tree
menu entries (once granted), a preview button on the file page, Jalali dates, and the API keys
screen. `/api/v1/files` is unchanged. `/actuator/health` answers without a credential (for the
load balancer); everything else under `/actuator` is refused.

**Rollback.** Put the 1.0.0 jar back **and** restore the pre-upgrade database backup in the same
operation: the old code's Flyway sees eight migrations it does not know and refuses to start,
and the old schema validation would refuse the new columns anyway. A rollback after users have
uploaded files loses those uploads — which is why the pre-flight above exists.

### Upgrading from 1.1.0 to 1.2.0

A jar swap with three migrations and a handful of behaviour changes worth knowing about. Take the
database backup first, as always. Watch the log for `Successfully applied 3 migrations` and for
the `seeded 5 new permission(s)` line.

1. **`V2.5` rewrites `file_details.content_type`** from the file extension, for the nine
   accepted kinds. Nothing structural; the verification query is at the top of
   `V2.5__Normalise_Content_Type.sql` and must return nothing afterwards. **`V2.6` adds the
   upload policy** - two small tables, and a system-wide row seeded with the nine kinds the form
   always offered, each at 20 MB, so nothing changes until somebody edits it. **`V2.7` adds
   `content_kind`**, empty: the custom file types an administrator may add later.

2. **Uploads are judged by their bytes.** The type a client declares is ignored; the extension
   must be one of `pdf png jpg jpeg docx xlsx pptx mp4 mp3 txt`, and the first bytes must match
   it. An integration that uploads a renamed file, or a `.html` / `.svg` / `.xml`, gets a `400`
   whose `detail` says which rule it broke - it always should have. Downloads are served with
   the extension's type, `nosniff`, and a `Content-Security-Policy`; `?inline=1` is honoured only
   for PDF, images, text, mp4 and mp3.

3. **Active Directory logins answer with a reason.** A disabled account is refused as disabled
   and is no longer re-tested against its local password. An account marked local-only (`login_type
   = 1`) is handed to the local provider. If the directory is unreachable, local accounts -
   the administrator's included - can still sign in, and the outage is in the log at `ERROR`;
   previously an unreachable directory locked everyone out.

4. **`/api/v1/files` uploads that still send `fileCategoryId` / `fileSubCategoryId` /
   `mainTagFileId` get a `Deprecation: true` response header** and a log line. They still work;
   the header and the log are how you find out who has not moved to `folderId` before Phase 7
   step 4 removes the triple - see [the 1.3.0 pre-flight](#upgrading-from-120-to-130--phase-7-step-4). The
   delete and the download gained id-only routes (`/api/v1/files/file-details/{id}`, same
   permissions), and **the v1 delete now checks folder access** on the file's folder, as the
   download always did: with folder access on, the `api` account can only delete inside the
   folders it holds a `WRITE` grant on. **An API key is now scoped to its grants whether or not
   folder access is on** - before, with the flag off, a key reached every folder. If you have
   keys in use with the flag off, check their grants before upgrading; a key without grants
   will reach nothing.

5. **Every storage path is checked to lie inside `base-dir`** before it is touched. No change for
   data the application wrote; a row whose path somehow climbed out would now be refused rather
   than acted on.

6. **Set `server.forward-headers-strategy=native`** if your external `application.properties`
   overrides the shipped one - it is in the shipped file - and check that the proxy sends
   `X-Forwarded-Proto` ([section 9](#9-windows-firewall)).

7. **Grant the new permissions** to whoever manages settings (`ADMIN` needs nothing):
   `UPLOAD_POLICY_PAGE` and `SAVE_UPLOAD_POLICY` unlock `/settings/upload` - which kinds of file
   may be uploaded and how large, for the whole system - and the same table on each role's edit
   page for a role's own policy. Until edited, every role is governed by the system-wide policy,
   which starts as the old behaviour. The catalogue also grew: `gif csv doc xls ppt zip rar 7z`
   can now be *allowed*, but are not until you tick them. `CONTENT_KIND_PAGE`,
   `SAVE_CONTENT_KIND` and `DELETE_CONTENT_KIND` unlock `/settings/content-kinds`, where a file
   type the catalogue lacks can be added from a sample - the page says what the sample is
   (extension, media type from its bytes, the first bytes as hex) and prefills the definition.
   A type added there still has to be ticked in the upload policy before anyone may upload it.

**Rollback:** the 1.1.0 jar starts against the 1.2.0 database, since `V2.5` changed data and not
structure - but the content types it rewrote stay rewritten, which is harmless.

### The S3 keys' master key (2.9.0)

An S3 key's secret cannot be stored as a hash, as a v1 key's is: Signature V4 needs the secret itself
to check a request. So it is stored encrypted (AES-256-GCM), under one **master key** per
installation, which is never in the database. Without it no S3 key can be made or used; v1 keys need
none.

> **The value in the committed `application.properties` is a development key.** It is in the git history, so whoever can
> read the repository has it, and with a copy of the database every secret in it. **On the `prod` profile the application
> refuses to start with it** since the release after 2.19.0, saying how to make one.

**Make it once**, with either command of [Making the random values](#making-the-random-values): `openssl rand -base64 32`, or the
PowerShell line on Windows.

**Set it** - one of these, never in a file that is committed:

* the environment file (section 2): `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY=<the value>`;
* or the `application.properties` beside the jar:
  `filemanagement.s3-api.secret-encryption-key=<the value>` (the same file, `chmod 640`, as the
  database password).

Restart. A wrong value - not base64, or not 32 bytes - stops the start with a message naming the
setting; it never starts half-working.

**Changing it** needs nothing done again: no S3 key is made anew, no webhook's secret typed in. At the start every secret still
under the key before is encrypted again under the new one, and the log says how many
(`encrypted 3 secrets in api_key.secret_encrypted under the current master key`).

* *From the development key* (an installation that never set one): set the new key, restart. That is all.
* *From a key of your own*: set the new one **and** the old one as `FILEMANAGEMENT_S3_PREVIOUS_SECRET_ENCRYPTION_KEY`, restart, look for that
  line, and take the second variable out again. Until then, a secret neither key opens is named in the log and left as it is.

Take a database backup first: a jar older than this release knows one key only.

**Keep a copy** apart from the database's backups (a password manager, a sealed note) - a database restored without it
has S3 keys nobody can use. **Lost**, every S3 key must be made again and its new secret given to its client. The same value on
a restored or a copied installation makes its S3 keys work there too.

### Upgrading from 2.19.0 to the next release — the API takes a key only

Not released yet; what is decided so far. **In short, before the upgrade:** the encryption key, the profile, and the clients that
call the API.

**The start asks for two settings.** Set `SPRING_PROFILES_ACTIVE=prod` (the jar ships with `local` now) and an encryption key of the
installation's own ([Making the random values](#making-the-random-values)): **on `prod` it does not start with the development key**, and
says so in the log. S3 keys and webhooks made under that key go on working; nothing is typed in again.

**The clients of `/api/v1` and `/api/v2`** (Oracle APEX, the PL/SQL packages, n8n). The addresses, the parameters and the answers
are what they were. What changed is the credential: **the API takes an API key, and a user name with a password no more.**

1. **Which does yours use?** Look at its request. `Authorization: Bearer fmk_…` (in APEX, a header set in `g_request_headers`): it has a
   key, and **nothing has to be done**. `p_username` and `p_password` in `apex_web_service.make_rest_request`, `Authorization: Basic …`, or
   `UTL_HTTP.SET_AUTHENTICATION`: a password. The running 2.19.0 can be asked too - who downloaded over the API without a key:

   ```sql
   SELECT username, count(*), max(occurred_at) FROM file_download
   WHERE channel IN ('API_V1', 'API_V2') AND api_key_id IS NULL AND occurred_at > now() - interval '90 days'
   GROUP BY username;
   ```

   It shows downloads only: a client that only uploads is found by its request.
2. **It uses a password, and can be changed now**: make it a key at `/api-keys` - the folders it needs, with write if it uploads or
   deletes, and an expiry that suits - and send `Authorization: Bearer fmk_…` in place of the password. **A key works on 2.19.0
   already**, so this is done and tested before the upgrade.
3. **It uses a password, and cannot be changed yet**: name its account when you upgrade, and it goes on as it is:

   ```ini
   FILEMANAGEMENT_API_PASSWORD_ACCOUNTS=apex_client
   ```

   Its permissions, its folders and its upload policy are the ones it has on 2.19.0, and a public upload stays allowed. Only the names in the list may do this;
   everybody else's password is refused unread. An account that must choose a new password, or is asked for a one-time code, is
   refused. The start warns while the list is not empty: give the client its key when you can, and empty it.
4. **After the upgrade**, send one upload, one public upload if it makes any, one download and one delete from the client. A client
   that was forgotten gets `401`, and `/settings/sign-ins` shows it with the name it used: name that account as in 3 and restart.

**With a key the upload policy differs**: a password follows the roles of its account, a key follows the system-wide policy or its own
(`/settings/upload`, the key's page) - check that the kinds and sizes the client sends are allowed there. The `API_*`
permissions given to a role no longer open anything.

What people will notice: a file whose IMS revision was superseded or withdrawn carries «منسوخ» in the explorer, the
searches and its page; the searches and the IMS lists show the newest first, with an order to choose.

**The content security policy.** Every page now tells the browser to run only this application's own scripts. Nothing has
to be set. A proxy in front that writes something into the pages (a banner, a monitoring script) would see it stopped,
and so would a browser extension that adds a script; the log then says, for example:

```
content security policy: script-src-elem stopped cdn.example.org on /ims
```

To look first and stop nothing, start with `FILEMANAGEMENT_CSP_MODE=report-only`, use the application for a week or two,
read those lines (`content security policy:`), and then take the variable out. The default is `enforce`; `off` sends no
header. If a page misbehaves after the upgrade, `report-only` and a restart give it back at once.
**If the proxy sends a `Content-Security-Policy` of its own, take it out there**: a browser applies both.

**The ways in have limits of their own** (`V3.35`, an empty table): nothing changes until one is set on
`/settings/upload` ([Large uploads](#large-uploads)).

**The temporary disk is watched** (no migration): uploads leave 500 MB of it free, or what
`FILEMANAGEMENT_UPLOAD_TEMP_MIN_FREE` says. On a disk that has less than that now, **every upload would be refused** -
look at the free space of the disk that holds `FILEMANAGEMENT_UPLOAD_TEMP_DIR` before the upgrade. Where that is relative,
or not set, forms are written below the directory the service runs in from now on: they went to
Tomcat's own temporary directory, on the system drive, before ([issue 143](issues.md#143-with-a-relative-temporary-directory-forms-were-written-somewhere-else--s3)).

**Who may rename a folder.** Renaming one now asks for write access on the folder **above** it, as moving and deleting it already
did (issue 111). A person granted write on one folder alone can no longer rename that folder - only what is in it.

**The search** (`V3.36`). The names are put right in the migration, in one pass over the folders and the files. The text of the pages is worked
through afterwards, in the background, for a third of each minute at most; no file is read or recognised again, and the application is in
use meanwhile. Until a file has had its turn, a word written with `ة` or `ۀ` in it, and "did you mean", may miss it. To see how much is left:

```sql
SELECT count(*) FROM file_content WHERE state = 'DONE' AND indexed = 0;
```

**A one-time code at sign-in** (`V3.43`; off until an administrator switches it on at `/settings/otp`).

1. Set the address, the header and its value, and the text (`{code}` in it is the code). The value of the header is stored encrypted with
   `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`.
2. Send the test, and only then switch it on. The server must reach that address; only an administrator can name it.
3. On a person's page, their phone or e-mail and then «ورود با کد». With the setting off nobody is asked, whatever their page says; switched on again, those
   who had it are asked again.
4. **Whoever is asked for a code cannot use the network drive** while the setting is on - Windows has nowhere to type one.
5. **Keep one administrator without it**, or know the way back: `FILEMANAGEMENT_AUTH_OTP_SUSPENDED=true` and a restart, for when the sending service is down.

| Variable | Default | |
|---|---|---|
| `FILEMANAGEMENT_AUTH_OTP_SUSPENDED` | `false` | nobody is asked for a code - an emergency |
| `FILEMANAGEMENT_AUTH_OTP_VALIDITY_SECONDS` | `120` | how long a code is good |
| `FILEMANAGEMENT_AUTH_OTP_RESEND_SECONDS` | `60` | before another can be asked for |
| `FILEMANAGEMENT_AUTH_OTP_TIMEOUT_SECONDS` | `10` | how long the sending service is waited for |

**Metadata forms** (`V3.44`). Nothing is asked of anybody until a form is defined on a folder class. The migration goes once through every document of metadata
there is, to list its numbers and days for the searches by range: with hundreds of thousands of documents, minutes. Define a form as «فقط هشدار» first, look
at «فهرست بر اساس متادیتا» for what is missing, tell the integrations that upload there ([api-v1.md](api-v1.md#metadata-forms)), and only then make it
compulsory: **from that moment an upload over v1 without the fields is refused**. The page's permission, `METADATA_RECORDS_PAGE`, is no part of `USER`.

**A public upload is a permission** (`V3.42`, a switch on API keys; issue 152). Before, whoever could upload could make the file public as they did.

* **API clients (APEX) change nothing.** The migration switches «عمومی کردن فایل هنگام بارگذاری (public-file)» **on for every `V1` key there is**, so a
  client that sends `public-file=1` goes on with the same key and the same request. After the upgrade: send one public upload from APEX and
  see it on the public files page; then open `/api-keys` and take the switch from the keys that never publish. **A key made from now on starts
  without it** - tick it, or its public uploads are `403`. *A client that signs in with a password today gets a key before the upgrade (above): a key made on
  the running version is one the migration switches on.*
* **People need `REST_CHANGE_FILE_INFO_STATE`** (the group «انتشار عمومی»), which `USER` does not hold. Without it the upload form has no public box.
  Give it to the roles whose people publish.

```sql
-- After the upgrade: which keys may publish, and which of them have in fact stored a public file
SELECT k.id, k.title, k.enabled, k.may_publish,
       EXISTS (SELECT 1 FROM file_info f WHERE f.created_by_api_key_id = k.id AND f.state = 0) AS has_public_files
FROM api_key k WHERE k.kind = 'V1' ORDER BY k.title;
```

**Roles and API keys are an administrator's** (issue 154). Whoever holds the role or key pages' permissions without `ADMIN` sees them, read-only, and can
still switch a key off or revoke it. If somebody who is not an administrator makes keys or roles today, decide who does it from now on.

**A permission taken from a role signs its holders out** (issue 155), once, as taking the role from a person already did. Not when one is added.

**IMS confidentiality** (issue 153): an approver, coordinator or publisher without the clearance no longer opens or decides a confidential document. **If reviews
are in progress, run the clearance audit query before the upgrade ([document-control.md](document-control.md)) and give each person it lists the
clearance, or replace them.

**A folder as one ZIP** - on the explorer for whoever downloads files, and on [API v1](api-v1.md#a-folder-as-one-zip). Nothing to set. Its bounds are 2 GB, 5,000
files and two at once for one person or key (`FILEMANAGEMENT_FOLDER_ARCHIVE_MAX_SIZE`, `…_MAX_FILES`, `…_PER_USER`); it takes no room on the
disk, and a request thread for as long as it is sent. A proxy in front must pass it on as it comes, as it does any large download
(`proxy_buffering off`, or room for it in the proxy's temporary directory), and must not end it by a short read timeout.

At most 16 are sent at once, whoever receives them (`…_MAX_CONCURRENT`): more would take the threads the pages are served with.

**The network drive is on** (`/dav`, `FILEMANAGEMENT_WEBDAV_ENABLED`), for administrators only until a role is given `WEBDAV_ACCESS`. It signs in with a
password on every request: set `FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS=true` where the site has https, or switch it off ([webdav.md](webdav.md)).

**New passwords follow a policy** - 12 characters, not the user name, not a common one, not one of the last five
(`FILEMANAGEMENT_AUTH_PASSWORD_*`). A password somebody has already goes on working.

**Smaller things somebody may notice.** Signing out is a button and no longer an address (`GET /logout` goes to the first page). Changing one's own password
signs the account out everywhere else. **A new version of a public file, sent by somebody who may not publish** - over S3 always - is stored unpublished, and the public goes on
with the version before it. `Admin` made at a first start chooses a new password at the first sign-in. A Word template with macros, or with a
part fetched from elsewhere, is refused. A file downloaded over S3 in a browser is saved, never shown.

**Threads and connections** (issues 170, 171): up to four database connections more than `FILEMANAGEMENT_DB_POOL_SIZE`, while files are uploaded - count them
where the account's connections are limited; and four threads for the scheduled jobs instead of one (`FILEMANAGEMENT_SCHEDULER_THREADS`).

**To go back** to 2.19.0 after `V3.42` is what it is after any migration: the old jar beside the database backup taken before.

**Retention and legal hold** (`V3.37`, empty tables): nothing is kept, and nothing refused, until a rule or a hold is made on
`/settings/retention`. Four permissions - see, change the rules, change the holds, dispose - which only ADMIN holds at first
([access.md](access.md#retention-and-legal-hold)).

**One file or folder given to somebody** (`V3.40`, an empty table; `V3.41`, a switch on API keys, off for each). Nobody's access changes at
the upgrade. Two permissions reach every account with USER: to see who has access where one may write, and to see what was shared with
oneself. **To give access is a permission of its own** (`GIVE_ACCESS`, the group «دادن دسترسی به یک فایل یا پوشه») which only ADMIN holds: give it
to the roles that should. An integration that should do it gets the switch on its key's page. It works only where
`FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=true` - otherwise everybody reads everything as it is ([access.md](access.md#one-file-or-folder-given-to-somebody)).

**The IMS keeps the documents and their approval only** (`V3.39`). The migration **drops** the tables of audits, findings, corrective actions,
standards, lookups, holidays and standalone tasks, with their permissions and notifications. The module was never in production, so nothing is
lost there; an installation that tried it on a test database loses those records (a file that was evidence stays).
`FILEMANAGEMENT_IMS_REPORT_FOLDER_ID` does nothing any more: take it out if it is set.

**Tika's scan container chooses the Persian model** (`deploy/tika`, by itself, not with the jar): `TIKA_FAS_MODEL` in its `.env`, `standard` or
`best`, and a model file that is empty or not the known one stops the container instead of reading scans as Latin noise. The files move to
`tessdata/standard/` and `tessdata/best/`; the steps are in [its README](../deploy/tika/README.md).

**Monitoring** (`V3.38`) is on by itself: administrators get a notification when a disk has less than 15% free, the storage or Tika does
not answer, or too many requests fail. **A disk that is already below 15% raises an alert in the first minute.** Two things are off until set
([monitoring.md](monitoring.md)):

* the backup is watched once `FILEMANAGEMENT_MONITORING_BACKUP_DIRECTORY` names where the sets are;
* Prometheus reads `/actuator/prometheus` once `FILEMANAGEMENT_METRICS_TOKEN` holds a long random string. It is a secret: the
  environment file, not the unit.

### Upgrading from 2.18.0 to 2.19.0 — webhooks

A jar swap with **one migration**, `V3.21`: two empty tables, `webhook` (the subscriptions) and `webhook_delivery`
(what is to be sent, and what was). Nothing that exists changes. **Take the database backup first**, as for every
migration. **Webhooks ship switched off**: until the steps below, nothing is queued and nothing is sent - an upload
costs exactly what it cost.

What it is: a subscription on a folder - and everything below it, that folder alone, or the folders of a class -
says which events of its files to send where; each matching change is `POST`ed there afterwards, signed, as JSON
shaped like an S3 event notification. The receiver's manual is [webhooks.md](webhooks.md).

**Turning it on**, in this order:

1. **The hosts a subscription may call** - nothing else is accepted, now or at each send, so that a subscription is no
   way into the rest of the network:

   ```
   FILEMANAGEMENT_WEBHOOKS_ALLOWED_HOSTS=n8n.internal.example,erp-gw.internal.example:8443
   ```

   Each entry `host` (any port), `host:port`, or `*.domain` (any host below it). `http` is accepted as well as
   `https` (n8n inside the network); the body is signed either way. Redirects are never followed.
2. **The master key** of the S3 keys (`FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY`, [above](#the-s3-keys-master-key-290))
   must be set: a subscription's secrets are kept encrypted under it. Without it the page says so and makes none.
3. **The switch**, and a restart:

   ```
   FILEMANAGEMENT_WEBHOOKS_ENABLED=true
   ```

   The log says `webhooks started: 4 sender(s), 2 allowed host(s)`.
4. **One test subscription first**: Settings → وب‌هوک‌ها, a folder of little traffic, the receiver's test address;
   **رویداد آزمایشی** must say it arrived (a status 2xx). For n8n: a Webhook node, POST, Header Auth with a key of its
   own - the same key in the subscription's credential (a header, e.g. `X-Api-Key`) - and copy the signing secret
   shown once if the workflow checks it ([webhooks.md](webhooks.md#checking-it-is-genuine)). Upload a file there and
   see it arrive; then the real subscriptions.
5. **A receiver that writes back** into the folder it listens to (n8n storing a converted file): put its API key in
   the subscription's "not the events of these API keys", or it is sent its own uploads.

Settings, all optional:

```
FILEMANAGEMENT_WEBHOOKS_ENABLED=false
FILEMANAGEMENT_WEBHOOKS_ALLOWED_HOSTS=
FILEMANAGEMENT_WEBHOOKS_RETENTION_DAYS=30
FILEMANAGEMENT_WEBHOOKS_THREADS=4
FILEMANAGEMENT_WEBHOOKS_TIMEOUT_SECONDS=10
FILEMANAGEMENT_WEBHOOKS_RATE_PER_MINUTE=60
FILEMANAGEMENT_WEBHOOKS_CONCURRENCY=2
FILEMANAGEMENT_WEBHOOKS_PAUSE_AFTER=20
```

* **`retention-days`**: how long a delivery is kept once it is finished - delivered, or given up - for its page, the
  log of what was sent; removed every night at 03:20. A delivery still waiting after that long (its subscription
  paused a month, its receiver gone) is given up and removed with them. `0` keeps them for ever. It says nothing about
  the files.
* `threads`: deliveries sent at once over every subscription; `0` sends none (they wait).
* `timeout-seconds`: how long a receiver has to answer.
* `rate-per-minute`, `concurrency`, `pause-after`: what a new subscription is offered; each has its own.

What the application does with them:

* A failure is tried again after 1 minute, 5, 30, 2 hours, then every 6 hours: eight attempts within a day; a
  `410 Gone` ends it at once. Then `FAILED`, sent again from the page by hand.
* A subscription that fails `pause-after` times in a row pauses itself (`AUTO` on the page, a warning in the log);
  what happens meanwhile waits. **Resume** sends it.
* Several instances of the application share the queue safely (`FOR UPDATE SKIP LOCKED`); a subscription changed on
  one is read by the others within a minute.
* Never logged: a body, a secret, a credential. The log says a delivery's id, its subscription's and why it failed.

**The permissions**: `WEBHOOKS_PAGE`, `SAVE_WEBHOOK`, `DELETE_WEBHOOK` (the role page's group "وب‌هوک‌ها") -
ADMIN's from the start, nobody else's. A subscription sends the names of a folder's files out, whoever may read the
folder; give them to a role with that in mind.

**The disk**: a delivery is its body (a kilobyte or two) and a row - a thousand uploads a day to two subscriptions
is about 2,000 rows a day, 60,000 at the default retention.

**Backups** take the two tables with the rest; the subscriptions' secrets in them open only with the master key.

**Rollback to 2.18.0.** Put the 2.18.0 jar back; the tables stay unused, and nothing is sent. What was waiting is sent
when 2.19.0 is back, unless it has been longer than the retention.

### Upgrading from 2.17.2 to 2.18.0 — the recycle bin

A jar swap with **one migration**, `V3.20`: a folder of its own for the bin - id 0, `/0/`, outside the tree - and an
empty table, `trash_entry`. Nothing that exists changes. **Take the database backup first**, as for every
migration.

What changes for people:

* **Every delete goes to the bin** - a file, one revision, an empty folder, a folder with everything in it; from the
  explorer, the file page, v1, v2 and the S3 surface alike. Nothing is removed: the rows, the bytes, the versions,
  the ids, the metadata, the history, the grants and the read text stay. What was deleted is found by nobody - not
  in a list, a search, a report, the explorer, the S3 listing, by its id on v1 or v2 (a 404), on the public files
  page, or through a share link - an administrator included.
* **Sidebar → Files → سطل زباله** (`/files/trash`, `TRASH_PAGE`): what was deleted from the folders the person may
  write in, newest first. **Restore** puts it back where it was; **restore elsewhere** chooses another folder or
  another name - asked when the folder it came from is gone or in the bin itself, or when its name is taken there
  now. A revision goes back to its own file only, under its own number, or as the file's next version when its
  number was taken meanwhile. Share links that have not expired answer again.
* **Purge** (`PURGE_TRASH`, administrators by default) removes an entry for good, rows and bytes - one, or every
  one older than a number of days, after a preview. Nothing comes back after it.
* **Every night at 03:30** entries older than `filemanagement.trash.retention-days` (30) are purged, at most
  `purge-batch` (2000) a night, each on its own; `0` purges nothing by itself.
* **Quotas** count what is in the bin against the folder it was deleted from until it is purged: deleting does not
  free a personal folder's quota - purging does. Ask an administrator to purge, or wait the retention.
* The fixed role USER gains `TRASH_PAGE` and `RESTORE_FROM_TRASH` at the start (every account: deleting without being
  able to undo is the worse half); `PURGE_TRASH` is ADMIN's, and given to another role on the role page.

Settings, all optional (`application.properties`, or the environment):

```
FILEMANAGEMENT_TRASH_RETENTION_DAYS=30
FILEMANAGEMENT_TRASH_PURGE_BATCH=2000
FILEMANAGEMENT_TRASH_PURGE_CRON=0 30 3 * * *
```

**The disk.** Deleted bytes stay until purged: budget for the retention's worth of deletions. The reports' quota
figures count the bin as the quotas do; the totals and the storage snapshot do not count it.

**Backups and the storage copy** are unchanged: the bin is rows and bytes like any others, copied and backed up
with them, and a restore of the database brings the bin back with it.

**Rollback to 2.17.2.** Put the 2.17.2 jar back; the migration stays (its table is unused there). The older code
sees the bin's folder as a second folder of no parent: **its explorer then refuses to start** ("the folder tree must
have exactly one root") - so a rollback is the jar **and** the pre-upgrade database backup, as for any migration.
Whatever was deleted after the upgrade is in that backup's past; take a backup of 2.18.0's database first if it may
be wanted. Only while the bin is empty (`SELECT count(*) FROM trash_entry` is 0) may the jar alone go back, after
`DELETE FROM folder WHERE id = 0 AND NOT EXISTS (SELECT 1 FROM folder WHERE parent_id = 0);`.

### Upgrading from 2.17.1 to 2.17.2 — folders made while a class changes

A jar swap, **no migration**. A change of a folder's class, a move and the rules applied below a folder now hold one
lock that making a folder holds too (shared, so uploads still make folders side by side): a folder made by n8n at
the moment an administrator changes a class above it is made with the change, never with the class path from before
it. Every night at 04:10 a check sets right any class path that disagrees with the classes above it and logs a
warning if it set one - none is expected. Nothing to configure.

### Upgrading from 2.17.0 to 2.17.1 — the classes page made easier, and the history of signing in and out

A jar swap with **two migrations**: `V3.18` lets a class's template folder have no class (no row changes), and
`V3.19` adds an empty table, `sign_in_event`. Nothing that exists changes.

* **The classes page**: a template takes as many rows as wanted ("ردیف دیگر"), a template folder may be "بدون طبقه",
  the class being edited is not offered in its own template, and the page says to make classes bottom up.
* **The history of signing in and out** at **`/settings/sign-ins`**, under a new permission, `SIGN_IN_HISTORY_PAGE`
  ("تاریخچهٔ ورود و خروج") - the administrators' at the next start, anybody else's when a role is given it. It
  records from the start on: every sign-in on the form, every refusal on the form and of the v1 API's password,
  every sign-out, every session ended from the online-users page or by disabling an account, every session that
  timed out. Never a password, never a session's id.
* **Two settings, neither needed**:

  | Setting | Default | |
  |---|---|---|
  | `FILEMANAGEMENT_SIGN_INS_ENABLED` | `true` | false records nothing; what is recorded stays |
  | `FILEMANAGEMENT_SIGN_INS_RETENTION_DAYS` | `365` | older records are removed every night at 03:50; `0` keeps them for ever |

  The address and the browser are personal data: keep them no longer than the purpose needs - a year is what
  most audit policies ask of authentication records.
* The address is the client's when the reverse proxy sends `X-Forwarded-For` (as the download records need
  already, [2.6.0 → 2.7.0](#upgrading-from-260-to-270--who-downloaded-what-and-one-setting-renamed)).

### Upgrading from 2.16.1 to 2.17.0 — folder classes

A jar swap with **one migration**, `V3.17`: three new tables (`folder_class`, `folder_class_child`,
`role_class_grant`) and two columns on `folder` - `class_id`, empty, and `class_path`, `'/'` for every folder.
**No folder has a class after it, so every folder, grant, upload and listing behaves exactly as before**
until somebody defines a class and gives it to a folder. The one-off page of 2.16.1
(`/settings/contract-documents`) is gone, as it said it would be.

* **Four new permissions** (roadmap Phase 14), the administrators' at the next start and anybody else's when a
  role is given them on the role page: `FOLDER_CLASSES_PAGE`, `SAVE_FOLDER_CLASS`, `DELETE_FOLDER_CLASS`
  ("تعریف طبقه‌های پوشه") and `SET_FOLDER_CLASS` ("طبقه دادن به پوشه‌ها"). Giving a folder a class gives it to
  every role granted that class: keep `SET_FOLDER_CLASS` to the administrators unless decided otherwise.
* **`filemanagement.folders.max-depth`**: a class's template makes folders as its folder is made, and is refused
  past the limit. The ERP's tree reaches `ERP/PartyCompany/<company>/Contract/<number>/ContractState/<n>/` -
  depth 7 - so the setting is at least 7 there already; nothing to change.
* **A rollback to 2.16.1** is possible: it does not know the new tables and columns, ignores the class grants
  (whoever reached a folder only through one loses it - the safe direction) and makes or moves folders without
  keeping `class_path`; on the way back to 2.17.0 `ClassPathRepair` sets it right at the start, logging how many.

**Setting the classes up for the ERP's contracts** - on the running service, as an administrator, in this order
(the order matters: a template names classes that must exist first):

1. **Settings → طبقه‌های پوشه** (`/settings/folder-classes`): define, bottom up -

   | Class | Container only | Template | Other subfolders |
   |---|---|---|---|
   | اسناد قرارداد (`documents`) | no | — | without a class |
   | صورت وضعیت (`statement`) | no | — | without a class |
   | ظرف صورت وضعیت‌ها (`statements`) | yes | — | take صورت وضعیت |
   | قرارداد (`contract`) | yes | `Documents` → اسناد قرارداد, `ContractState` → ظرف صورت وضعیت‌ها | refused |
   | ظرف قراردادها (`contracts`) | yes | — | take قرارداد |
   | شرکت (`company`) | yes | `Contract` → ظرف قراردادها | without a class |
   | ظرف شرکت‌ها (`companies`) | yes | — | take شرکت |

   Template names are what n8n writes in the keys (`Documents`, `ContractState`, `Contract`), compared
   without case.
2. **The explorer → `ERP/PartyCompany` → طبقه → تنظیم**: give it **ظرف شرکت‌ها**.
3. On the same page, **«اعمال قاعده‌ها روی پوشه‌های زیر این پوشه» → پیش‌نمایش**: nothing is written. It counts the
   folders below, those that will take each class, the template folders that will be made (`ContractState` and
   `Documents` where a contract lacks them), and lists the folders that do not fit (a subfolder of a contract
   other than `Documents` and `ContractState`). Settle those by hand if they matter - move them into `Documents`,
   or leave them without a class: nobody reaches them through a class.
4. **اجرا**: the classes are set in one transaction, then each folder's missing template folders in one of its
   own, in the background; the page shows the progress. Run the preview again: nothing left to do. It may be
   run again any time - it never changes a class a folder has.
5. **The roles** (role page → «دسترسی بر اساس طبقهٔ پوشه»): the contracts department **read** on اسناد قرارداد,
   finance **read** on صورت وضعیت or on ظرف صورت وضعیت‌ها, each everywhere or within a scope such as
   `ERP/PartyCompany/1234`. Check with one person of each: the explorer shows them the companies and the
   contracts as the way down, and inside a contract only their folder.
6. From then on a file sent by n8n directly to a contract (`.../<number>/x.pdf`) is refused - n8n writes to
   `.../<number>/Documents/` since 2.16.1 - and so is a folder the contract's class does not name.

### Upgrading from 2.16.0 to 2.16.1 — the contracts' own files moved into `Documents`, once

A jar swap, **no migration**. It brings one page, for one job, done once by an administrator and taken
out again in the release after: **`/settings/contract-documents`** (the role `ADMIN` alone - no
permission of its own, nothing to give a role).

**Why.** n8n files the ERP's contracts in the bucket `ERP` as `PartyCompany/<PartyCompanyId>/Contract/<ContractNumber>/<file>`,
the statements beside them in `<ContractNumber>/ContractState/...`. A grant on a contract folder covers
everything beneath it, so access could not give a contract's documents without its statements. Since
2026-10-17 n8n writes a contract's own files to `<ContractNumber>/Documents/<file>`; this page moves
what it wrote before the same way, so that every contract holds folders only.

**What it does**, under the folder named in its form (`ERP/PartyCompany`): for each
`<company>/Contract/<contract>/` (names compared without case) with files directly in it,

* uses the contract's `Documents` folder when it is there, or makes it;
* moves each of those files into it - the ordinary move: **no byte and no stored key moves**, the
  external ids, versions and metadata stay, a `FILE_MOVED` event in each file's history, the content
  search's queue settled;
* **leaves a file whose name `Documents` already holds** where it is, and lists it - nothing is
  overwritten;
* touches nothing else: `ContractState` and everything below a contract, files in a company's other
  folders, contracts without files of their own.

The S3 key of a moved file changes (`.../<ContractNumber>/x.pdf` becomes `.../<ContractNumber>/Documents/x.pdf`);
the ERP does not read the files back, so nothing it holds breaks. Folders deeper than
`filemanagement.folders.max-depth` are not made by this: `Documents` sits where `ContractState` does,
already allowed.

**The steps:**

1. Take the database backup (as for every upgrade), then swap the jar.
2. Confirm n8n writes contract files to `.../<ContractNumber>/Documents/` - otherwise what it sends during
   and after the run lands in the contract again (a second run would collect it).
3. Open `/settings/contract-documents`, keep `ERP/PartyCompany`, **Preview**: nothing is written. It
   counts the contracts, those with files of their own - split into those whose `Documents` is there
   (only moved) and those whose `Documents` is made first - the files that will move, and the files
   that will stay, listed with their contract.
4. Settle the listed ones by hand if they matter (rename one of the two, or delete the duplicate).
5. **Start**: the browser asks once more, with the counts. The run goes on in the background, one
   contract at a time, each in a transaction of its own - the page refreshes itself every five seconds
   with how many contracts are done, files moved, `Documents` made, files left and contracts that failed
   (the reason is in the log, `contract documents move`). Uploads go on meanwhile.
6. **Preview again**: "files that will move" should be 0. Anything a failure or a restart left is
   moved by running it again - a run only finds what is still there; the progress is held in memory
   and lost with a restart, nothing else is.

On a copy of the data first, if there is one: it times the run and shows the listed files before
production does. Measured in the tests only (a handful of contracts), not yet at production's thousands.

### Upgrading from 2.15.0 to 2.16.0 — the advanced search, and reports on the files

A jar swap with **four migrations**: `V3.13`, a new, empty table (`storage_snapshot`); `V3.14`, which cuts
off the document text Tika's error answers left in the reasons of failed readings (issue 120); `V3.15`, a
column on `upload_policy` for a key's own policy - no row is added, so **every key uploads exactly as
before** until it is given a policy of its own on its page (roadmap 12.7); `V3.16`, three empty columns on
`folder` for whether its files are read for the search, and one more reading state (`EXCLUDED`) - no row is
changed, so **every folder is read as before** until somebody switches one off. Nothing else that exists
changes.

* **The advanced search** (roadmap 12.8): the search page and API v1's `content-search` take a folder,
  a name, the file's and its folders' metadata, kinds and days beside the words; whoever holds
  `SEARCH_FILE_CONTENTS` or `API_SEARCH_FILE_CONTENTS` has it at once. It follows
  `filemanagement.content-search.enabled` as the search did - off, the page and the endpoint stay a 404.
* **The reports** (roadmap 12.9) at `/reports`, under a new permission, **`REPORTS_PAGE`** - the
  administrators have it at the next start, anybody else when a role is given it (the role page,
  "گزارش‌ها"). Each is counted over the folders its reader may read.
* **Three settings, none needed** (the environment file or `application.properties`):

  | Setting | Default | |
  |---|---|---|
  | `FILEMANAGEMENT_REPORTS_CAPACITY_GB` | `0` | the space given to the files, in GB; set it, and the growth report says when, at its rate, it is full |
  | `FILEMANAGEMENT_REPORTS_SNAPSHOT_ENABLED` | `true` | the daily count of each top-level folder - the growth report's true history, from the first day on |
  | `FILEMANAGEMENT_REPORTS_CACHE_MINUTES` | `5` | how long a report is kept for the same reader before it is counted again |

* **The first day's count** runs within the hour after the start - one aggregate over every revision,
  a second or two at a million - and once a day after that, a few rows a day. Until there are two
  weeks of them, the growth report's rate is drawn from what arrived, and says so.

* **Reading contents, corrected** (issues 121, 122): a long PDF with a few untrustworthy pages is no longer
  lost to a reading again that cannot end, and a JPEG Tesseract's decoder refuses is read. One new setting,
  none needed: `FILEMANAGEMENT_CONTENT_EXTRACTION_REREAD_MAX_PAGES` (40) - the longest PDF read again by OCR
  when part of its text layer is garbage.
* **After the start, read the failed readings again**: `/settings/content-extraction`, «همه را دوباره بخوان» -
  those that failed for these reasons are then read; what OCR cannot read (handwriting, a coarse scan) fails
  again, now said so.
* **Who is signed in** at `/settings/online-users`, under two new permissions in the group «کاربران آنلاین»:
  **`ONLINE_USERS_PAGE`** (the page) and **`END_USER_SESSION`** (ending a session, or all of a person's) - the
  administrators have both at the next start. Ending a session sends that browser to the login page on its
  next request; the account stays as it was. Each session's address is the one the proxy reports
  (`X-Forwarded-For`, as the downloads take it). Every session ends with the restart of the upgrade itself,
  as with every release - everyone signs in again.
* **An ended session now lands on the login page**, with «نشست شما پایان یافته است» - a disabled account's
  sessions too, which got a line of English text before.
* **Each version's reading on the file's page**, beside its external id, for whoever holds
  `CONTENT_EXTRACTION_PAGE` - nothing to set.
* **Reading a folder's files can be switched off** - for a folder and every folder below it, at
  `/files/folders/{id}/content-reading` (the explorer's folder details link to it) - under a new permission,
  **`SET_FOLDER_CONTENT_READING`** (group «خواندن متن فایل‌های یک پوشه»), with write access to the folder;
  ADMIN has it at the next start. Switched off, what was read stays read and found; what is uploaded from
  then on, and what was still waiting, is held back (`EXCLUDED` on the status page). Switched on again,
  what was held back is queued and read. A folder below one switched off can be switched on again. The
  status page lists every folder with a setting of its own. **A candidate from the first days**: the
  personal folders, if what they hold (identity documents) should not be searchable by their contents.

Rolling back to 2.15.0 is the jar swap; `storage_snapshot` stays, unread, and is filled again where it
left off when 2.16.0 returns. `V3.14` changed reasons only; 2.15.0 reads them as they are.

### Upgrading from 2.14.1 to 2.15.0 — searching the contents of files

A jar swap with **one migration, `V3.12`**: two new, empty tables (`file_content`, `file_content_page`).
**Everything new is off by default** - the application behaves as 2.14.1 until it is switched on, and
**nothing here can stop it from starting**: Tika stopped, unreachable or misconfigured, the
application starts and runs; reading waits and says why (the log, `/settings/content-extraction`, a
`warning` in `/actuator/health`, which stays `UP`).

* **Every revision uploaded from now on is queued** for reading, whatever the switches - one row each,
  nothing read until reading is on.
* **To switch it on**, in this order:
  1. **Tika** on its own host (deploy/tika, its README): the image with Persian and the JPEG 2000
     decoder, the two containers, the firewall letting **only the application's host** reach 9998 and
     9999 (tika-server has no authentication).
  2. **Reading**: `FILEMANAGEMENT_CONTENT_EXTRACTION_ENABLED=true`,
     `FILEMANAGEMENT_TIKA_TEXT_URL=http://<tika-host>:9998`, `FILEMANAGEMENT_TIKA_OCR_URL=http://<tika-host>:9999`,
     and a restart. One file at a time (`FILEMANAGEMENT_CONTENT_EXTRACTION_CONCURRENCY`, 1); the status
     page shows what was read, what waits and what failed - with a retry, for after Tika's image is
     put right.
  3. **The search**: `FILEMANAGEMENT_CONTENT_SEARCH_ENABLED=true`, and the permission
     `SEARCH_FILE_CONTENTS` (group "search in the contents of files") given to the roles that should
     have it - **USER does not hold it**; `API_SEARCH_FILE_CONTENTS` for an integration; the status page
     is `CONTENT_EXTRACTION_PAGE`, its retry `RETRY_CONTENT_EXTRACTION`. ADMIN holds them all.
  4. **The files stored before 2.15.0**, every version: `FILEMANAGEMENT_CONTENT_EXTRACTION_BACKFILL=true` -
     queued 500 at a time behind the new uploads, newest first. At about 5 s a scanned page on one
     core, 50,000 scanned pages take some 70 hours; text pages a fraction of a second.
* **Turning reading off** (`..._ENABLED=false` and a restart) stops it; what was read stays searchable.
  The search off makes its page and API a 404.
* **Room in the database**: the text of a revision is kept, folded beside it with its index - about
  three times the text read, so a few KB a typical page - an estimate, to be measured on the archive
  once the backfill has read a first thousand files (`SELECT pg_total_relation_size('file_content_page')`).

**Rollback** is the 2.14.1 jar: it reads neither table, and nothing else changed.

### Upgrading from 2.13.0 to 2.14.0 — multipart upload on the S3 surface

A jar swap with **one migration, `V3.11`**: two new, empty tables for the uploads in progress
(`s3_multipart_upload`, `s3_multipart_part`). Two optional settings,
`filemanagement.s3-api.multipart.expire-hours` (24) and `max-open-uploads` (20).

* **`aws s3 cp`, `sync` and `rclone` send a file above 8 MB in parts now** - and it works: a client
  configured with a raised `multipart_threshold` (or `--s3-upload-cutoff`) to avoid the `501` it got
  before may drop it.
* **The parts wait in the upload temporary directory** while an upload is in progress. **Set
  `FILEMANAGEMENT_UPLOAD_TEMP_DIR`** (section 1) if it is not set yet: Tomcat's own directory is new at
  every start, so a restart in the middle of a large upload would lose its parts (the client then
  sends the file again). Room for it: each upload in progress may hold up to the upload cap, a key up to
  20 of them at once; an abandoned one is removed after a day.
* **Nothing else changes** for v1, the pages or a single `PUT`.

**Rollback** is the 2.13.0 jar: it reads neither table. Uploads in progress at the time are lost -
their clients send the files again - and their parts stay in `s3-multipart/` until removed by hand
or by 2.14.0's next start.

### Upgrading from 2.12.0 to 2.13.0 — metadata of files and folders

A jar swap with **one migration, `V3.10`**: a `metadata` column (`jsonb`, empty) on `file_details`
and on `folder`, their GIN indexes, a partial index for the folders without one, two columns on
`file_history` and a new table `folder_metadata_change`. Every column is added empty, so it takes
seconds whatever the size of the database. Two settings, both optional:
`filemanagement.metadata.max-bytes` (16384) and `max-depth` (5).

* **Six new permissions**, seeded at the start and held by ADMIN: `EDIT_FILE_METADATA` and
  `EDIT_FOLDER_METADATA` (with `FOLDER_METADATA_QUEUE_PAGE`) for the people who describe files and
  folders on the web; `API_GET_METADATA`, `API_SET_METADATA`, `API_SEARCH_METADATA` for the v1
  account, which must be given them on the role page to use the metadata endpoints. A bearer API key
  holds them by itself, under its folder grants.
* **Nothing a client does changes**: an upload without metadata is as before; the file page shows a
  metadata section, empty until one is written.
* **S3 clients' `x-amz-meta-*` are kept** from now on (they were ignored); a value beyond ASCII must
  be RFC 2047, as S3 requires ([api-s3.md](api-s3.md#metadata-2130)).

**Rollback** is the 2.12.0 jar: it ignores the new columns and table. Metadata written meanwhile
stays in the database, unused, and is there again when 2.13.0 returns.

### Upgrading from 2.11.0 to 2.12.0 — listing on the S3 surface, and its deletes made exact

A jar swap with **one migration, `V3.9`**, and no setting. `V3.9` adds `folder.key_path` - each
folder's names below its top-level folder, the S3 surface's key prefix - fills it for every folder in
one statement, and builds two indexes on it; on a database of tens of thousands of folders it takes
seconds, and holds writes to `folder` while it runs. Nothing else is touched.

* **S3 clients can list** (roadmap 9.10): `aws s3 ls`, `aws s3 sync`, `rclone ls` / `sync`, n8n's
  *Get Many* - in S3's order, a page costing what it returns, only what the key may read
  ([api-s3.md](api-s3.md#listing)); and `DeleteObjects` (`aws s3 rm --recursive`).
* **An S3 delete takes only what it names**: a `DELETE` of `deal.txt` removes the versions in `txt`,
  no longer `deal.pdf` with them; one with a `versionId`, that version alone
  ([issue 115](issues.md#115-an-s3-delete-of-one-version-deleted-the-whole-file--s1)). A client that
  relied on a delete taking every format must delete each.
* **A sub-resource of an object is a `501`**: `?tagging`, `?acl`, a part of a multipart upload, a
  `CopyObject`, a `POST` to an object - each had been taken for the object, `DELETE …?tagging`
  deleting the file ([issue 116](issues.md#116-an-s3-request-for-a-sub-resource-of-an-object-was-taken-for-the-object--s1)).
* **Every start on the `prod` profile checks `key_path`** and sets any folder's that disagrees with
  its names, with a warning naming how many - none, normally (`KeyPathRepair`).

**Rollback** is the 2.11.0 jar: it reads nothing of `V3.9` and ignores the column. While it runs it
does not keep `key_path`, so folders renamed or moved then are left with stale ones - which the first
start of 2.12.0 again sets right before it serves a request. Nothing else is needed either way.

### Upgrading from 2.10.0 to 2.11.0 — folders of thousands, and folder access in SQL

A jar swap with **one migration, `V3.8`** (`api_key.replaced_by_id`, roadmap 9.11), and no setting.
Three new permissions are seeded at the start and held by ADMIN: `REST_GET_FOLDER_GRANT_TREE` (nobody
else needs it - the role page and the API key page reach the same endpoints with their own
permissions), and `RENEW_API_KEY` and `REISSUE_API_KEY`, to be granted to whoever manages keys (an administrator only, since the
release after 2.19.0).

* **API keys** (roadmap 9.11): an expired key is shown as such and renewed from the list, with its
  secret unchanged; a revoked key gets a replacement - a new key and secret carrying its title,
  folders, kind and capabilities - never itself back.

* **Every level of folders is paged** (roadmap 12.4): the explorer, the tree page and the folder
  chooser show 100 folders at a time with the level's total, a "more" for the rest and a filter by
  name; the role page and the API key page render the folders that hold a grant and the way to them,
  and open the rest on demand. Nothing about a grant changes: what the pages post is what they did.
* **A reader granted a very large subtree can use the lists again**: the file list, the searches,
  the history, the download log and the share-link list failed with a 500 for anyone whose grants
  covered more than 65,535 folders ([issue 114](issues.md#114-a-list-filtered-by-folder-access-sent-every-readable-folder-as-a-parameter--s1));
  they now ask the grants in SQL. Below that size they are faster and their answers unchanged.
* `/resource/files/tree/children` now answers `{nodes, page, filter}` instead of an array - the tree
  page is its only client in this application; a script of its own that called it reads `.nodes`.

**Rollback** is the 2.10.0 jar; nothing it reads changed.

### Upgrading from 2.9.0 to 2.10.0 — storage keys that name nothing

A jar swap; **no migration, no setting**. What changes is where a **new** revision's bytes are
written: `files/s{id ÷ 1000}/{file id}/rev/v{n}/{revision external id}.{ext}`, the extension in lower
case, where 1.5.0 - 2.9.0 wrote the title twice (`…/{file id}/گزارش ماهانه/v1/گزارش ماهانه.pdf`). So
the storage, and every backup of it, no longer names the documents to whoever reads it without the
database (roadmap 12.5, issue 113).

* **Nothing already stored moves.** Each row keeps the key its bytes were written under, and keeps
  working; a new version of an older file is written in the new layout, under the file's id
  directory - so for a while one file's revisions may sit in two directories, each on its row. The
  existing files are re-keyed when the files move to the object store (roadmap 12.6), not before.
* **Nothing a client sees changes**: a download is named from the row, the S3 surface and v1
  resolve names through the database as before. Backups are unchanged - new files are new files.
* **Deletes now read a file's directories off every revision's key, by its shape**, and refuse a key
  of no known shape or one under another file's id - the delete fails and the file is left whole - rather
  than remove whatever the key's third parent happens to be.

**Rollback** is the 2.9.0 jar, and it is safe with files uploaded under 2.10.0: the new key keeps the
depth of the old (`rev` stands where the title stood), so 2.9.0's delete still finds the file's own
directory, never the shard. A file that, under 2.10.0, gained a version beside an older layout's
would, deleted under 2.9.0, leave that version's bytes behind - an orphan, never a loss.

### Upgrading from 2.8.0 to 2.9.0 — S3 keys and the S3-compatible API

A jar swap with **one migration, `V3.7`**: `api_key` gains its kind (`V1` for every existing key, which
keeps working exactly where it did), an S3 key's encrypted secret and its three capabilities. API v1
and the old v2 are unchanged. What is new is `/s3`, an S3-compatible surface
([api-s3.md](api-s3.md)) that only an `S3` key reaches.

**Nothing to set to keep the service as it was.** To make S3 keys, one value in the environment file
(section 2), never in a file that is committed:

```
FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY=<openssl rand -base64 32>
```

made and kept as [the S3 keys' master key](#the-s3-keys-master-key-290) says.

**The proxy**: `/s3/**` is proxied like the rest; S3 clients are pointed at
`https://files.example/s3` (path-style, region `us-east-1`). A host of its own
(`s3.files.example` mapped onto `/s3/`) works too - the signature is checked against the path with or
without `/s3`. The proxy must pass `Host`, the body and `Content-Encoding: aws-chunked` unchanged, and
must not buffer a limit below the upload cap.

**Rollback**: the 2.8.0 jar; `V3.7` stays (2.8.0 ignores its columns). S3 keys made under 2.9.0 are
then unusable until 2.9.0 is back.

### Upgrading from 2.7.5 to 2.8.0 — the storage copy, inside the jar

A jar swap; no migration, and **the service does exactly what 2.7.5 did**. What is new is a command
the same jar runs when asked - the copy of the files into the object store and back
([storage-copy.md](storage-copy.md)). Nothing runs it
by itself: only the command-line argument `--spring.profiles.active=storage-copy` does, never a
setting or an environment variable.

**Rollback** is the 2.7.5 jar alone.

### Upgrading from 2.7.4 to 2.7.5 — a page of locked sign-ins

A jar swap; no migration. **Deploy it with 2.7.4** (or instead of it): 2.7.4 brings the lock on
wrong passwords, and this release the way to lift one early without a restart
([roadmap 12.1](roadmap.md#121-a-page-of-locked-sign-ins--done-275)).

* **`/settings/locked-sign-ins`** ("ورودهای قفل‌شده" in the menu, under users and access): every
  username locked by wrong passwords, or with failures still counted - the name, the account it
  belongs to (or that none does, which is how someone guessing names shows itself), the failures,
  the last of them, the end of the lock, the attempts the lock refused since, and the last five
  addresses the attempts came from. The addresses are the client's only if the proxy sends
  `X-Forwarded-For` - the same setting the download records need
  ([2.6.0 → 2.7.0](#upgrading-from-260-to-270--who-downloaded-what-and-one-setting-renamed)).
* **Unlock**, per name: its failures and its lock forgotten at once, recorded in `action_history`
  (`UNLOCK SIGN-IN`) and in the log (`sign-in unlocked: username=[...]`). **An account holding
  ADMIN is unlocked by an administrator only.**
* **Two new permissions**, in a role-page group of their own ("ورودهای قفل‌شده"):
  `LOCKED_SIGN_INS_PAGE` to see the page and `UNLOCK_SIGN_IN` to unlock. ADMIN holds both by itself;
  give them to whoever answers "I cannot sign in".
* What the page shows is the memory of the running service since its start, as it says: a restart
  still empties it and lifts every lock.
* **The menu**: someone given only "برچسب‌های عمومی" (`TAG_GROUP_PAGE`) or only "تنظیمات عمومی"
  (`GENERAL_SETTINGS_PAGE`) now sees the link to it; the section around the links left both out.

**Rollback** is the 2.7.4 jar alone.

### Upgrading from 2.7.3 to 2.7.4 — a review: sign-in attempts, share links, a faster file list

A jar swap; no migration, no new permission. From a review of the whole application
([issues 105 to 110](issues.md#found-in-the-review-of-2026-10-02-274)):

* **Wrong passwords lock a username** (issue 105): five in a row, on the sign-in form or the API's
  HTTP Basic - one count for both - and the name is refused for fifteen minutes, the right password
  included. The form says so; the API answers 401. A success forgets the count; a restart forgets
  every count. Settings, both optional:

  | Variable | Default | |
  |---|---|---|
  | `FILEMANAGEMENT_AUTH_MAX_FAILED_ATTEMPTS` | `5` | wrong passwords in a row before the name locks |
  | `FILEMANAGEMENT_AUTH_LOCK_MINUTES` | `15` | how long it stays locked |

  Two consequences to know: **an integration whose stored password is wrong** - an APEX job after a
  password change - now locks its account after five tries and keeps it locked while it retries;
  the log says `sign-in locked ... username=[...]`. And anyone can lock a known username for fifteen
  minutes by failing on purpose; that is the price of a lock by name, and it never lasts longer.
  **To lift a lock early**, 2.7.5's page of locked sign-ins; on 2.7.4 alone, only a restart of
  the service - which lifts every lock at once.
  API keys are not counted - a key is a random 256-bit value, not a password.
* **`REVOKE_SHARE_LINK` sees the links to files it may read** (issue 106), not every link in the
  system; revoking someone else's link asks the same. Whoever holds ADMIN, or anyone while folder
  access is off, still sees them all. The page is fifty links at a time, newest first.
* **The file list is one query per page, not one per file** (issue 107).
* **`Referrer-Policy: same-origin`** on every page (issue 108).

**Rollback** is the 2.7.3 jar alone.

### Upgrading from 2.7.2 to 2.7.3 — readiness means what it says

A jar swap; no migration, no permission, no setting.

**`/actuator/health/readiness` now checks the database and the storage** (issue 104) - the bucket
on `s3`, the storage root on the filesystem. Before, it checked only the application's own state:
with the database or the store gone it still answered `UP`, and a load balancer watching it - as
section 4 has always said to - kept sending people to an instance that could serve nothing.
Liveness is unchanged, and stays out of it on purpose.

Before starting it:

* **`FILEMANAGEMENT_BASE_DIR` must exist** and be writable by the service account. It always has in
  production; a fresh installation that relied on the first upload creating it now shows readiness
  `DOWN` until it is created - `app_log.log` says so at the start.
* **Whatever watches readiness** - a load balancer, IIS ARR's health test, monitoring - now sees a
  DOWN when the database or the storage is gone: what it was always meant to see. Give the probe a
  timeout of five seconds or more and count a timeout as DOWN ([section 4](#4-confirm-it-is-actually-up)).

**Rollback** is the 2.7.2 jar alone.

### Upgrading from 2.7.1 to 2.7.2 — a password is typed twice

A jar swap; no migration, no new permission, nothing to set. The two forms that set a password -
**changing a user's password** and **creating a user** - ask for it a second time ("تکرار رمز
عبور"). Two that differ are refused with «رمز عبور و تکرار آن یکسان نیستند.» and change nothing;
the page also says so as it is typed, and the change-password form will not submit until they
match. The server's check is the one that counts. Nothing changes for Active Directory accounts,
whose password this application never holds, or for the APIs, which set none.

**Rollback** is the 2.7.1 jar alone.

### Upgrading from 2.7.0 to 2.7.1 — a storage failure is a 503, and a hung store costs seconds

A jar swap; no migration, no new permission, nothing to set.

* **A storage failure answers `503 Service Unavailable` with `Retry-After: 30`** (issue 100), on
  the pages and on both APIs - a full disk or an unwritable `FILEMANAGEMENT_BASE_DIR` on the
  filesystem, an object store that does not answer on `s3`. It was `417 Expectation Failed`, which
  tells a client it asked wrongly and should not retry. **Tell whoever maintains the APEX
  integration**: a `503` is worth retrying, and an upload answered `503` was not stored.
  ([api-v1.md](api-v1.md#errors)). The page shows «فضای ذخیرهٔ فایل‌ها موقتاً در دسترس نیست».
* **On the `s3` backend, a store that hangs costs seconds, not minutes** (issue 101). Under the
  AWS SDK's defaults a store that took the connection and then said nothing held each request for
  about two minutes, and enough such requests held every request thread - the whole application
  stopped, not only the downloads. Now a call that moves no body is limited per attempt and in all,
  a download waits a limited time for its first byte (then only silence is limited, so a slow
  download of a large file is never cut off), and the readiness check gives up after one short
  attempt. The defaults need no setting; to change them:

  | Variable | Default | |
  |---|---|---|
  | `FILEMANAGEMENT_S3_TIMEOUT_CONNECT_SECONDS` | `2` | to open a connection |
  | `FILEMANAGEMENT_S3_TIMEOUT_READ_SECONDS` | `30` | of silence on an open connection - the only limit a transfer has |
  | `FILEMANAGEMENT_S3_TIMEOUT_ATTEMPT_SECONDS` | `5` | one attempt of a call that moves no body; a download's wait for its first byte |
  | `FILEMANAGEMENT_S3_TIMEOUT_CALL_SECONDS` | `15` | such a call in all, retries included - what a hung store costs a request |
  | `FILEMANAGEMENT_S3_TIMEOUT_HEALTH_SECONDS` | `3` | the readiness check, one attempt |

**Rollback** is the 2.7.0 jar alone: no schema and no setting changed.

### Upgrading from 2.6.0 to 2.7.0 — who downloaded what, and one setting renamed

One migration (`V3.6`, a new table `file_download` - quick, it starts empty); take the backups as
always. **Before starting it, check the storage root's name**:

* **`file.management.base-dir` is gone.** The root is `filemanagement.base-dir` - or, as every
  service definition here already sets it, `FILEMANAGEMENT_BASE_DIR`. An installation that still
  sets the old name anywhere (an external `application.properties`, an `application-local.properties`,
  a `-D` argument) **stops at the start**, saying what to rename and to which directory it pointed:
  otherwise it would have started, ignored the old name and written every new upload under the
  default directory, beside the real files. `FILEMANAGEMENT_BASE_DIR` needs nothing.

What is new:

* **Every download is recorded** - the file, the revision, the time, who (the person signed in,
  the API key and its creator, or nobody for a share link and the public files) and **the address
  it came from**, and which way: the file page, a preview, the public files, a share link, API v1
  or v2. `/files/downloads` lists them with filters (file, username, address, channel, API key,
  dates), a file's page shows its latest 20, and an API key's activity page links to the key's.
  Grant **`FILE_DOWNLOADS_PAGE`** to whoever should see them (`ADMIN` needs nothing); like the
  file history, a reader sees only the downloads of folders their folder access reaches.
* **A download never waits for its record and never fails because of it.** The record is queued
  in memory and written by a thread of its own once a second, in batches, outside the request's
  transaction; a database that is slow or down costs a download nothing (tested with it hanging
  and then refusing). What can be lost is said plainly: the last second's records if the process
  is killed, and the records of a database outage. A `HEAD`, the later ranges of a PDF preview and
  the same download again within a minute are not recorded twice.
* **Two settings**, both optional:

  | Variable | Default | |
  |---|---|---|
  | `FILEMANAGEMENT_DOWNLOADS_ENABLED` | `true` | `false` records nothing and starts no writer; the pages still show what was recorded before |
  | `FILEMANAGEMENT_DOWNLOADS_RETENTION_DAYS` | `365` | Records older than this are removed every night at 03:40 (in `FILEMANAGEMENT_TIME_ZONE`), in batches; `0` keeps them for ever |

* **The address is the client's only if the proxy says so.** Behind IIS/ARR or nginx the
  application records the address from `X-Forwarded-For`, which it honours from loopback and
  private addresses only ([section 9](#9-windows-firewall)); make sure the proxy sends it. Two
  consequences: without the header every download is recorded from the proxy's address; and a
  client that reaches port 8122 directly *from a private address* could write any address it
  likes into that header - one more reason not to open 8122. To trust the proxy alone, set
  `server.tomcat.remoteip.internal-proxies` to its address (a regular expression, e.g.
  `127\.0\.0\.1`).
* **An address is personal data.** One year is the default because it answers "who took this
  file" for a year; set the retention to what your policy allows.
* **On the `s3` backend only**: `FILEMANAGEMENT_S3_MAX_CONNECTIONS` (default `200`). A download
  holds a connection to the store until its last byte is sent; 2.6.0 had the AWS SDK's own pool of
  50, so the 51st download at once waited 40 seconds and failed while the store was idle. Keep it
  at least `server.tomcat.threads.max` (200 unless you changed it).

**Rollback** is the backup restored and the 2.6.0 jar, in the same operation ([Rollback](#7-rollback));
what is lost is the download records since. No setting has to be taken back: `FILEMANAGEMENT_BASE_DIR`
is what 2.6.0 reads too.

### Upgrading from 2.5.1 to 2.6.0 — an object store as the backend, if chosen

A jar swap; no migration, and **nothing changes unless it is asked for**: the files stay on the
filesystem, under `FILEMANAGEMENT_BASE_DIR`, as before.

What is new is the choice. `FILEMANAGEMENT_STORAGE_BACKEND=s3` stores the bytes in an
S3-compatible object store instead - SeaweedFS (`deploy/seaweedfs`), Ceph RGW, MinIO or S3 - with:

```ini
FILEMANAGEMENT_STORAGE_BACKEND=s3
FILEMANAGEMENT_S3_ENDPOINT=http://storage-host:8333
FILEMANAGEMENT_S3_BUCKET=file-management-prod
FILEMANAGEMENT_S3_ACCESS_KEY=<the application's key in the store>
FILEMANAGEMENT_S3_SECRET_KEY=<its secret>
# optional: FILEMANAGEMENT_S3_REGION (us-east-1), FILEMANAGEMENT_S3_PATH_STYLE_ACCESS (true),
#           FILEMANAGEMENT_S3_PREFIX (none), FILEMANAGEMENT_S3_PART_SIZE_MB (16),
#           FILEMANAGEMENT_S3_MAX_CONNECTIONS (200, since 2.7.0),
#           FILEMANAGEMENT_S3_TIMEOUT_* (since 2.7.1 - see 2.7.0 → 2.7.1)
```

**Do not switch an installation that has files** until they have been copied into the bucket
(roadmap 4.4 - the copy tool is the next step, not part of 2.6.0). The rows keep their keys; the
new backend looks every one of them up in the bucket, and an old file that is not there is a 404.
On a new installation, or a copy of one for testing, switch freely.

The start with `s3` checks the bucket and stops with the reason if a setting is missing, the
bucket does not exist, or the key is refused; `app_log.log` then says either `files are stored on
the filesystem, under ...` or `files are stored in the S3 bucket ... at ...`. With `s3` the bucket
is part of `/actuator/health/readiness` - since 2.7.3; before it, of the aggregate
`/actuator/health` only (issue 104).

### Upgrading from 2.5.0 to 2.5.1 — the upload cap from the environment

A jar swap; no migration. Take the backups as always. **Before starting it, add the three upload
variables** to `FileManagement.xml` - the cap stays 20 MB without them, and uploads keep waiting on
the system drive:

```xml
<env name="FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE" value="1GB"/>
<env name="FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE" value="1025MB"/>
<env name="FILEMANAGEMENT_UPLOAD_TEMP_DIR" value="D:\MyApp\file-management\upload-tmp"/>
```

and raise IIS's `maxAllowedContentLength` and ARR's time-out ([Large uploads](#large-uploads)).
After the start, `app_log.log` has the line `uploads are written to D:\MyApp\file-management\upload-tmp
while they arrive` - the check that the variables were read.

* **The upload cap is set in the environment now**: `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`
  (default `20MB`, as before), `FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE` (default `21MB` - it was
  `20MB`, which refused a file of exactly the cap once the form's other fields were counted) and
  `FILEMANAGEMENT_UPLOAD_TEMP_DIR`. Nothing to do to keep 20 MB. To raise it, read
  [Large uploads](#large-uploads) first: the reverse proxy's limit has to rise with it, and IIS's
  default is about 28 MB.
* **A file above the cap is answered 413**, with the cap in the sentence, on the pages and on both
  APIs; it was a 500 with the generic error.
* **A v2 `PUT` is bounded by the same cap** and no longer held in memory (issue 44). A v2 client
  that sent bodies above 20 MB - which the policy then refused anyway - now gets a 413 before the
  body is read.

### Upgrading from 2.4.0 to 2.5.0 — the file history

**Two migrations**, run by the first start, both under a second on production's data (0.2 s on a
copy of it):

* `V3.4` moves each identity sequence past every id its table or `action_history` has ever used
  (issue 98): the ids of rows deleted before the cut-over are never handed out again. Its
  `NOTICE` lines in the log name each sequence it moved.
* `V3.5` creates `file_history` and fills it from what the database already knows: every file and
  revision there is (its upload, versions and formats - exact, from their own rows), what
  `action_history` recorded about them after they were made (moves, descriptions, public/private,
  share links), and the files it records as deleted - by number and date and who, but **without a
  name**, which was never recorded before 2.5.0. From the upgrade on, every event carries
  everything.

**Before the start**: the backup - it is the rollback, as for every release that migrates.

**After the start**:

* **Give the new permissions** on the role page: "تاریخچهٔ فایل‌ها" (`FILE_HISTORY_PAGE` - the history
  page, and each file's history on its page) to whoever audits files, and "فعالیت‌های کلید"
  (`API_KEY_ACTIVITY_PAGE`, in the API keys group) to whoever manages integrations. ADMIN has both.
* Check the history was filled:

  ```sql
  SELECT event, count(*) FROM file_history GROUP BY event ORDER BY 2 DESC;
  SELECT count(*) FROM file_history WHERE file_name IS NULL;   -- files deleted before 2.5.0
  ```

**What people will notice**: a "تاریخچهٔ فایل‌ها" entry in the menu and a history section on each
file's page, for those given the permission; a `%` or `_` typed into a search box now finds only
names that contain it (issue 96); the share dialog's copy button works over plain http (issue 99).

**For the clients**: nothing changes ([api-v1.md](api-v1.md)).

**Rollback** is the backup restored and the 2.4.0 jar, in the same operation ([Rollback](#7-rollback)).

### Upgrading from 2.3.0 to 2.4.0 — the v1 API takes the external ids only

**No migration, and nothing to configure.** Two changes, one of which a client sees:

* **Every v1 path takes the external ids only.** The PL/SQL clients have moved to them; a request
  that still sends a number in `{fileInfoId}` or `{fileDetailsId}` is now `400 InvalidParameter`,
  whose `detail` says the parameter takes the external id - nothing is looked up, downloaded or
  deleted. Routes, fields, answers and headers are otherwise what they were ([api-v1.md](api-v1.md)).
  **Before deploying, make sure no client still sends a number**: in the application log of the
  last days, a v1 path whose id segment is all digits is one
  (`/api/v1/files/file-details/1234/download`); 2.3.0 answered it, 2.4.0 will refuse it. A client
  found late gets its mapping from the SQL in [api-v1.md](api-v1.md#a-client-that-still-holds-numbers).
* **A new permission, `VIEW_FILE_EXTERNAL_ID`** - on the role page as its own group, "دیدن شناسهٔ
  خارجی نسخه‌ها". It shows each version's external id on the file page, with a copy button; nobody
  sees it without it. ADMIN has it from the first start, with no migration, as every new
  permission; give it to the role of whoever sets up integrations.

**What the start says**: nothing new - `Schema "public" is up to date. No migration necessary.`, and
the new permission row inserted by the start-up.

**Rollback** is the 2.3.0 jar alone: no schema changed. The permission row stays, unused by 2.3.0.

### Upgrading from 2.2.0 to 2.3.0 — which API key did it

**One migration**, `V3.3`, run by the first start: three nullable columns with their foreign keys
and indexes (`file_info.created_by_api_key_id`, `file_details.created_by_api_key_id`,
`action_history.api_key_id`). It adds, rewrites nothing, and takes well under a second. Deploy it
after 2.2.0; take the backup first - it is the rollback.

**What the start says**: `Migrating schema "public" to version "3.3 - Record the acting api key"`,
then `now at version v3.3`.

**What people will notice**: a file or a revision an integration uploaded with an API key shows,
on the file page, «از طریق API با کلید «…»» in place of the person who created the key - the
key's title as it is now, so renaming a key renames it there too. Everything uploaded before the
upgrade keeps showing its creator: which key did it was never recorded, and is not guessed. Uploads
through the shared v1 account (HTTP Basic) show that account, as before.

**For the clients**: nothing changes, in v1 or v2 ([api-v1.md](api-v1.md)).

**Check after the start**, once an integration has uploaded something:

```sql
SELECT k.title, count(*) FROM file_details d JOIN api_key k ON k.id = d.created_by_api_key_id GROUP BY k.title;
SELECT k.title, h.action, count(*) FROM action_history h JOIN api_key k ON k.id = h.api_key_id GROUP BY 1, 2;
```

**Rollback** is the backup restored and the 2.2.0 jar, in the same operation ([Rollback](#7-rollback)).

### Upgrading from 2.1.0 to 2.2.0 — instants and indexed search

The first release that uses what only PostgreSQL has (roadmap step 9). **Two migrations**, both run
by the first start: `V3.1` makes every timestamp an instant (issue 24) and `V3.2` indexes the
searches (issue 21). On a copy of production's data they took 0.3 seconds (8 seconds on the same
data scaled to 205,000 files); the service is stopped for the upgrade anyway. Deploy it **after 2.1.0**, never in its place while the MySQL rollback window
is open. *(Deployed; MySQL decommissioned on 2026-09-30 - the window no longer applies.)*

**Before the start**

1. **The backup**, as always - and here it is the rollback: once `V3.1` has run, 2.1.0 no longer
   starts on this database (Flyway refuses a history with migrations it does not know).
2. **Nothing to configure** for an installation in Iran. `FILEMANAGEMENT_TIME_ZONE` exists
   ([the settings](#the-settings-that-must-not-stay-as-they-ship)) and defaults to `Asia/Tehran`.
3. **Only if the database's owner is not the account the application connects as** - one made by
   a superuser and granted to it, not the way [below](#creating-the-database-and-its-account)
   creates it: `V3.2` creates the `pg_trgm` extension, which the owner may do without being a
   superuser (it is a *trusted* extension) and another account may not. Create it first, as the
   owner or a superuser; the migration then finds it there:

   ```sql
   \c file_management
   CREATE EXTENSION IF NOT EXISTS pg_trgm;
   ```

**What the start says**, in order:

```
Migrating schema "public" to version "3.1 - Timestamps with time zone"
Migrating schema "public" to version "3.2 - Trigram search indexes"
Successfully applied 2 migrations to schema "public", now at version v3.2
```

**What `V3.1` does to the times already there.** Every timestamp so far is the wall clock of the
server that wrote it, and every server so far ran on Tehran time (the service definition passes
`-Duser.timezone=Asia/Tehran`); the migration reads each value as Tehran time and stores the
instant it was - with the +04:30 of the summer time Iran kept until 1401 for the times before
then. Checked before it was written: the time recorded for every one of 1,370 revisions of a
production-like copy matched the modification time of its bytes, read as Tehran time. Nothing
the pages show moves.

**What people will notice**

* **Searching is fast**: the file list, the public list, the explorer and the tree search through
  indexes. On production's 1,360 files a search took about 45 ms; on 205,000 it took 73 seconds
  and now takes a few milliseconds. What a search finds is unchanged.
* **Times are the same times.** A server or container on UTC would now show them right too:
  `-Duser.timezone` in the service definition decides only the log's timestamps from here on.
* The explorer's search, paged by name, no longer repeats or skips a file when two files in two
  folders share a name (issue 95).

**For the clients**: the v1 API carries no times and does not change ([api-v1.md](api-v1.md)). The v2
API's JSON gives `lastModified` as an instant in UTC (`2026-09-19T13:03:55Z`) where it gave the
server's wall clock without a zone (`2026-09-19T16:33:55`); the `Last-Modified` header was already
GMT.

**Check after the start**, with `psql` as the application's account:

```sql
SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 2;  -- 3.2, 3.1: t
SELECT count(*) FROM information_schema.columns
 WHERE table_schema = 'public' AND data_type = 'timestamp without time zone'
   AND table_name <> 'flyway_schema_history';                                             -- 0
SELECT count(*) FROM pg_indexes WHERE indexname LIKE '%\_trgm';                          -- 6
```

`psql` shows a `timestamptz` in its session's zone (`SHOW timezone;`): `SET timezone = 'Asia/Tehran';`
to read them as the pages do.

**Rollback** is the backup restored and the 2.1.0 jar, in the same operation
([Rollback](#7-rollback)). No setting has to be taken back.

### Upgrading from 2.0.0 to 2.1.0 — PostgreSQL only

Release C (roadmap 3.2): MySQL is gone from the code. **A jar swap with no migration** and nothing
to configure; take the database backup first, as always, and watch the start for
`Schema "public" is up to date. No migration necessary.`

* **Deploy it after 2026-10-10**, when the rollback window of the cut-over closes. Until then the
  way back to MySQL is the 2.0.0 jar with the MySQL URL - 2.1.0 has no MySQL driver and no MySQL
  migrations, and cannot start on MySQL at all. Keep the 2.0.0 jar until the MySQL is gone.
  *(Deployed; the window was closed early and MySQL decommissioned on 2026-09-30.)*
* **The baseline moved** inside the jar, from `db/migration/postgresql/V3.0__Baseline.sql` to
  `db/migration/V3.0__Baseline.sql`, byte for byte. Flyway records a migration by its file name
  and checksum, not its path, so the history of 2026-09-26 validates as it is. A
  `Validate failed` at the start means the jar is not the one built from this release: stop, put
  2.0.0 back, report it - nothing will have been changed.
* **The copy tool is gone** (`--spring.profiles.active=copy`): it did its one job on the night of
  the cut-over. If `copy-to-postgresql.ps1` is still on the host, delete it - it holds both
  databases' passwords.
* **What people will notice**: lists that page by date - the files, the public files, the users -
  no longer show a row twice or skip one when several were written in the same second (issue 95),
  and a record's history is always in the same order. An administrator can change only the case
  of a username (`ali` to `Ali`), which was refused as a duplicate of itself (issue 88).
* Nothing changes for the PL/SQL clients ([api-v1.md](api-v1.md)).

**Rollback** is the 2.0.0 jar, on the same PostgreSQL: no schema, no data and no setting changed.

**After it, the MySQL** can be decommissioned: [MySQL - decommissioned (2026-09-30)](#mysql---decommissioned-2026-09-30).

### Upgrading from 1.9.0 to 2.0.0 — able to run on PostgreSQL, still on MySQL

PostgreSQL release B (roadmap 3.4). **A jar swap with no migration** and nothing to configure: on
the MySQL it is deployed to, 2.0.0 does what 1.9.0 did. What it adds is the ability to run on
PostgreSQL instead, chosen by `FILEMANAGEMENT_DB_URL` alone - which production does not use yet;
the move itself is a separate, announced night (roadmap 3.6). Take the database backup first, as
always, and watch the start for `Schema ... is up to date. No migration necessary.`

* **The migrations moved** from `db/migration` to `db/migration/mysql` inside the jar, and the Java
  one (`V2_17`) to another package. Flyway notices neither: it records a SQL migration by its file
  name and does not compare a Java one's class name - a database migrated by 1.9.0 validates as it
  is, with nothing to run (`VendorMigrationLayoutTest`). If the start ever reports
  `Validate failed` after this upgrade, stop, put 1.9.0 back, and report it: nothing will have
  been changed.
* **The PostgreSQL driver is in the jar**, unused while the URL is MySQL's.
* **One new way to run the jar**, for the cut-over night only: `--spring.profiles.active=copy`
  copies the MySQL database into a PostgreSQL one and verifies it
  ([below](#postgresql-the-database-and-the-copy)). It is not the service and does not start it;
  the service's arguments must never contain that profile.

**Rollback** is the 1.9.0 jar: no schema, no data and no setting changed.

### Upgrading from 1.8.0 to 1.9.0 — fixed roles, a tabbed role page, and a folder check on four writes

One small migration, `V2.19`, which deletes three permissions nothing checked (below); otherwise a
jar swap. Take the database backup first, as always. What changes:

* **ADMIN and USER become fixed.** Both are defined in code and can no longer be edited on the
  role page. USER - what every new account is given - is: read, write and delete files, manage
  folders, make share links; which folders is decided by folder access, so with it on (the
  default) a USER holder reaches only their personal folder and whatever else they are granted.
  ADMIN is everything, and now also shows it: the role holds every permission, and its holders
  may upload **every file type the application recognises, up to the server's size cap**,
  whatever the upload policy says - a custom type added later on the content-kinds page
  included, the moment it is added. **At the first start** each role is brought to that
  definition. If USER held anything more - a permission it is not given, a folder grant, an
  upload policy of its own - that is first copied into a new role, `USER_PREVIOUS`, which
  everybody holding USER is given as well. **Nobody can do less after the upgrade than before
  it.** Whatever ADMIN held beyond its definition (folder grants, an own upload policy) is simply
  dropped: its holders already reach everything. The start logs it at WARN:

  ```
  fixed role USER held more than its definition; kept in new role USER_PREVIOUS (...) and given to its N holder(s) - review it on the role page
  fixed role USER brought to its definition: ... permission(s), removed [...]
  ```

  Then open the roles page, look at `USER_PREVIOUS`, keep it, trim it, or remove it from the
  people who should not have it.

  **This is done by the application at every start, not by a Flyway migration**, on purpose:
  a migration runs once, and the two things ADMIN must always have keep growing after it. So:

  | When | What reaches ADMIN, and how |
  |---|---|
  | a release adds a permission (`PermissionEnum`) | the start seeds its row and, in the same transaction, gives it to ADMIN (`DataInitializer.reconcile`) - no migration, nothing to click |
  | an administrator adds a file type on the content-kinds page | ADMIN's holders may upload it at once, up to the server's cap (`UploadPolicyService.administratorLimits`, computed on every upload) - nothing stored, nothing to migrate |
  | the server's cap (`spring.servlet.multipart.max-file-size`) is raised | ADMIN's limit follows it on the next start |

  Other roles get neither automatically: a new permission is ticked for them on the role page,
  and a new file type is allowed in the upload policy.

  To see beforehand what USER holds today:

  ```sql
  SELECT p.permission_name FROM permission p
  JOIN permission_role pr ON pr.permission_id = p.id
  JOIN role r ON r.id = pr.role_id WHERE UPPER(r.role_name) = 'USER' ORDER BY 1;
  SELECT f.name, rf.permission FROM role_folder rf JOIN folder f ON f.id = rf.folder_id
  JOIN role r ON r.id = rf.role_id WHERE UPPER(r.role_name) = 'USER';
  ```

  **One thing to decide deliberately**: USER now carries the permissions to delete files and
  folders. With folder access **on** that is limited to what each person may write - their own
  folder. With folder access **off** (`FILEMANAGEMENT_FOLDER_ACCESS_ENABLED=false`) permissions
  decide alone, and every account could delete any file. Check the setting before deploying.
* **A folder check on four writes** (issue 90): deleting a whole file, changing a description,
  and making a file or a version public or private now need WRITE on the file's folder, like every
  other write. With folder access on, somebody who used to do these outside their folders through
  the endpoint permission alone is now refused (403); an administrator is not affected.
* **The role page is three tabs** - permissions, folder access, upload policy - each saved on its
  own. The permissions tab groups the permissions: ticking a group ticks all of its permissions.
  **Roles can be copied** (the roles list and the role page); the new permission for that,
  `COPY_ROLE`, is seeded at the start and has to be given to any role other than ADMIN that should
  have it.
* **Only an administrator changes a username.** Someone who may edit users but does not hold the
  ADMIN role sees the field read-only and is refused if they post a change.
* **Only an administrator touches an administrator** (issue 91): giving or taking the ADMIN role,
  and resetting the password of, disabling, editing or changing the login type of an account that
  holds it, now needs ADMIN as well as the page's permission. And the last enabled administrator
  can be neither disabled nor demoted - make a second one first. Before deploying, check that the
  people who manage users hold ADMIN if they are meant to manage administrators too:

  ```sql
  SELECT u.username FROM app_user u JOIN user_role ur ON ur.user_id = u.id
  JOIN role r ON r.id = ur.role_id WHERE UPPER(r.role_name) = 'ADMIN' AND u.enabled = 1;
  ```
* **Passwords no longer reach the log** (issue 92). Earlier versions wrote a new or edited user's
  password to the application log at `DEBUG`, which the package logs at in every profile. After
  the upgrade, **delete or rotate the old log files**, and consider any password set on the user
  pages while they were written as seen by whoever could read them.
* **Three permissions are gone** (issue 94): `ACCESS_HOME`, `PUBLIC_FILE_PAGE` and
  `DOWNLOAD_PUBLIC_FILE`, which no endpoint checked - `/` is open, and the public files follow the
  switch on `/settings/general` as before. `V2.19` deletes their rows; nothing anybody could do
  changes. **Do not roll back to an older jar without restoring the backup**: an older jar seeds
  them again at its start, which is harmless, but a restore is the rollback this procedure names.
* **Lists take at most 200 rows a page**, whatever `page-size` a URL asks for, and a nonsensical
  one is the default instead of an error page (issue 93). `filemanagement.default.element-size`
  is no longer read; an environment file that still sets it is ignored.
* **For the PL/SQL clients, one addition and nothing to change:** `GET
  /api/v1/files/file-info/{fileInfoId}/download` downloads a file by the file's own id - its
  latest version, or `?version=` / `?format=` - by number or by external id; and every v1
  download now carries `X-File-*` headers saying which revision it served, with its SHA-256.
  [api-v1.md](api-v1.md) is the guide for moving the clients to the external ids, one at a time.

**Rollback** is the 1.8.0 jar: nothing in the schema changed. Roles the start created
(`*_PREVIOUS`) and the reset of the fixed roles stay; 1.8.0 lets them be edited by hand again.

### Upgrading from 1.7.0 to 1.8.0 — checksums, external ids and Persian search

Roadmap steps 2 and 4, the last schema changes planned before PostgreSQL release B. A jar swap
with **three migrations** (`Successfully applied 3 migrations` at the start; **five** when coming
straight from 1.6.1, which is fine - they run in order). Take the database backup first, as always.
Rehearsed on a copy of a development database holding real rows: the migrations took under a
second, and the checksum of every revision matched `sha256sum` of its file.

* **`V2.16`** renames `file_details.hash_id` to `external_id` (with its unique index) and adds
  the new columns, empty: `file_details.checksum_sha256`, `file_info.external_id`, and the search
  keys (`search_name`, `search_description`, `search_display_name` on `file_info`,
  `file_details` and `folder`). **`V2_17`**, a Java migration, fills them for every existing row:
  the search keys, a random UUID for every file, and for every revision its old `hash_id` kept
  (lower-cased) where it already was a UUID - and replaced by a new one where it was not, which is
  what the oldest revisions hold (the first code stored the file name there). **`V2.18`** makes
  them required. MySQL rebuilds the three tables for the last step: seconds for thousands of rows,
  during which the service is not yet up. Anything outside the application that reads
  `file_details.hash_id` by name has to say `external_id`. How many revision ids will be replaced
  can be seen beforehand:

  ```sql
  SELECT COUNT(*) FROM file_details
  WHERE hash_id NOT REGEXP '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$';
  ```

* **After the start, the checksums of existing files are read back once, in the background**
  (`ChecksumBackfill`). The service answers requests meanwhile; the backfill reads every stored
  byte once, so on a large store expect disk activity for a while. The log says what it does:

  ```
  checksum backfill: 1234 revisions to read
  checksum backfill: 50 computed so far, up to revision id=...
  checksum backfill finished: 1234 computed; 0 revisions still without a checksum
  ```

  A revision whose file is missing on disk is logged at WARN with its id and key, left without a
  checksum, and counted in the summary - worth reading: it is a file the service already cannot
  serve. A restart carries on with what is still empty. To choose when the reading happens, set
  `FILEMANAGEMENT_STORAGE_CHECKSUM_BACKFILL_ENABLED=false` and turn it on for a later start. To
  check the result:

  ```sql
  SELECT COUNT(*) FROM file_details WHERE checksum_sha256 IS NULL;
  ```

  `0`, or exactly the number of revisions the log reported missing.
* **What people will notice: search finds Persian however it was typed.** `۱۴۰۳` and `1403`,
  a word with the half-space, without it or with a plain space, and the Arabic `ي` and `ك` for the
  Persian `ی` and `ک` - which MySQL itself never matched. And a **file or folder name that differs
  from one already in the folder only by those** - the half-space, the digits' script, `ي`/`ی`,
  an accent - **is refused as a duplicate**. A space still counts: `report 1` and `report1` remain
  two names. Names already stored are left as they are.
* **For the PL/SQL clients, nothing changes unless they want it to.** The upload answers three
  more fields - `fileExternalId`, `fileDetailsExternalId`, `checksumSha256` - beside the ones they
  read today. Every path that takes an id now takes the number or the external id (a UUID); the
  numbers keep working *(until 2.4.0, which takes the external ids only)*. Moving the clients to the external ids is recommended, at their own pace:
  they are not guessable and do not depend on this database's numbering. A malformed id is the
  same `400` as before.

**Rollback is not the old jar**: 1.7.0 finds no `hash_id` and refuses to start. Restore the backup
taken before the upgrade, with the 1.7.0 jar - or, with the service stopped, undo the three
migrations by hand (rehearsed: the three tables come back exactly as 1.7.0 left them; the
revision ids `V2_17` replaced stay replaced, and nothing outside ever saw the old values):

```sql
ALTER TABLE file_details
    CHANGE COLUMN external_id hash_id VARCHAR(300) NOT NULL,
    RENAME INDEX uq_file_details_external_id TO uq_file_details_hash_id,
    DROP COLUMN checksum_sha256,
    DROP COLUMN search_name,
    DROP COLUMN search_description;
ALTER TABLE file_info
    DROP INDEX uq_file_info_external_id,
    DROP COLUMN external_id,
    DROP COLUMN search_name,
    DROP COLUMN search_description;
ALTER TABLE folder
    DROP COLUMN search_name,
    DROP COLUMN search_display_name;
DELETE FROM flyway_schema_history WHERE version IN ('2.16', '2.17', '2.18');
```

### Upgrading from 1.6.1 to 1.7.0 — ready for PostgreSQL, still on MySQL

The first of the three PostgreSQL releases (roadmap 3.2, release A): everything PostgreSQL will
need, done on MySQL, with **no change in behaviour** on MySQL. A jar swap with **two
migrations**; take the database backup first, as always, and watch the start for
`Successfully applied 2 migrations`.

* **`V2.14` renames the table `user` to `app_user`.** `USER` is a reserved word in PostgreSQL. The
  rows, the ids, the twenty-two foreign keys that point at it and its indexes all stay as they
  are; only the name changes. **Anything outside the application that reads the table by name
  has to say `app_user` from now on** - a report, a view in another schema, a script. The
  restore check below already does. The PL/SQL clients are not affected: they reach the
  application over HTTP and never name a table.
* **`V2.15` widens `file_details.file_size` to `BIGINT`.** Every existing value fits unchanged.
  MySQL rebuilds the table for this - seconds for a few thousand rows, during which uploads
  wait.
* **Pre-flight**: the rename fails only if a table named `app_user` already exists. This must
  return `0`:

  ```sql
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = DATABASE() AND table_name = 'app_user';
  ```

* **Nothing users can see changes on MySQL.** Signing in and searching already ignored case,
  because the MySQL collation does; the queries now say so themselves, so that PostgreSQL will
  give the same answers
  ([issue 86](issues.md#86-case-insensitive-equality-and-uniqueness-come-from-the-mysql-collation-and-release-a-plans-only-for-like--s2)).
  An empty search box still lists everything
  ([issue 87](issues.md#87-an-empty-search-box-is-a-null-postgresql-cannot-type--s1-for-the-migration)).
* **One thing users will notice, and it is a fix**: a file with a Persian name now downloads
  under its own name, from the file page, the explorer, the public files, a share link and both
  APIs. It used to be saved as `download`, without an extension, because Tomcat dropped the header
  that carried the name
  ([issue 85](issues.md#85-every-persian-named-file-downloaded-as-download--s1)). The log line
  `The HTTP response header [Content-Disposition] ... has been removed` stops appearing.
* **A new file is private unless the upload asks otherwise** - a change people will notice. The
  web form has a "public" box, unticked; the v1 API publishes only with `public-file=1` (or
  `true`), where it used to publish unless it was sent `0`. Private means one thing: the file is
  not on the public files page and `/files/public-download/...` does not serve it. Every
  signed-in download - the file page, the explorer, both APIs, a share link - works as before.
  **For the PL/SQL clients:** a function that sends no `public-file` now stores private files.
  Their downloads are unaffected; only if those files must also appear on the public files page
  does it need to send `public-file=1`. Files already stored keep whatever they were.
* **A refused upload says why**, where it used to say only «لطفا اطلاعات را بطور صحیح وارد نمایید»:
  the type and the types allowed, a name that cannot be stored, no folder chosen, and so on
  ([issue 89](issues.md#89-the-upload-form-answered-every-refusal-with-enter-the-information-correctly--s2)).
  For the API only the wording of one detail changes: a type nobody may upload is still a 400,
  now reading `file type .x is not allowed; allowed: ...`.
* **And one addition**: the file page has a "نمایش در فایل اکسپلورر" button, and a successful
  upload's message links to the new file's page and to the same place - the explorer opened on the
  file's folder, at the page that lists it, with the file selected. Nothing to configure: it is
  shown to whoever holds the explorer's own permission (`FILE_EXPLORER_PAGE`).

**Rollback is not the old jar.** Unlike 1.6.1, the 1.6.1 jar cannot start on the migrated
schema: `ddl-auto=validate` looks for `user` and refuses. Roll back by restoring the backup taken
before the upgrade, together with the 1.6.1 jar. Undoing the two migrations by hand is possible
only while no file larger than 2 GiB has been stored (none can be, under the 20 MB cap), and
only with the service stopped:

```sql
RENAME TABLE app_user TO user;
ALTER TABLE file_details MODIFY COLUMN file_size INT NOT NULL;
DELETE FROM flyway_schema_history WHERE version IN ('2.14', '2.15');
```

### Upgrading from 1.6.0 to 1.6.1 — bytes that cannot outlive their row

A jar swap with **one migration** (`V2.13`) and no change to anything an operator can see. Take
the database backup first, as always; watch the start for `Successfully applied 1 migration`.

* **`file_storage_write` is a new table**, and it is empty except while an upload is running. A
  row is written just before an upload's bytes are and removed as soon as its transaction ends,
  so a row that is still there after a minute is a write whose request never finished - which
  until now was invisible. Nothing else reads it.
* **What it fixes**: an upload whose commit failed used to leave its bytes on disk with no row
  pointing at them, and the key stayed taken, so re-uploading that same version was refused as a
  duplicate of something nothing could read. Now the bytes go with the transaction
  ([issue 3](issues.md#3-storage-writes-are-not-atomic-with-the-database--s1)).
* **One scheduled job now runs**, every fifteen minutes, and it is the application's only one. It
  settles writes older than an hour against the file table: bytes a revision claims are kept,
  bytes nothing claims are removed. In the log:

  ```
  removed orphaned bytes at key=files/s000/9081/report/v1/report.pdf: no revision claims them
  ```

  That line is the recovery working, not a fault - but it names a file that was lost before this
  release, so it is worth reading the ones that appear in the first days. `storage sweep failed`
  is a fault, and the job comes back in fifteen minutes regardless.
* **To switch it off** - to watch it before it deletes anything - set
  `filemanagement.storage.sweep-enabled=false` in the external `application.properties`. The
  notes then accumulate and can be read with
  `SELECT * FROM file_storage_write ORDER BY created_at;`. Nothing else changes behaviour;
  `filemanagement.storage.unfinished-after-minutes` (default 60) is how old a write must be
  before the job considers it abandoned.

* **The connection pool is now twenty**, up from Hikari's default of ten
  (`spring.datasource.hikari.maximum-pool-size`, or `FILEMANAGEMENT_DB_POOL_SIZE`). An upload
  holds its own connection while the bytes are written and needs a second one for a moment to
  write the note; ten simultaneous uploads could otherwise each hold one and wait for the other
  until the wait timed out. (Twenty could too: since the release after 2.19.0 the note has a pool of its own, issue 170.) Twenty idle MySQL connections cost nothing, but the account must be
  allowed them - `max_connections` on the server is 151 by default, which is ample.

**Rollback** is the 1.6.0 jar: it ignores `file_storage_write` entirely, so the table can stay
where it is. It is the older behaviour that comes back, not a data change.

### Upgrading from 1.5.0 to 1.6.0 — the same application, rebuilt inside

A jar swap with **no migration, no new permission and no change to anything an operator can
see**: the same bytes at the same paths, the same URLs, the same answers. What changed is
internal (roadmap 2.1 and 2.2) and two small things on the screen:

* **Every setting this application owns is now declared in one place** and validated at start
  (`FileManagementProperties`). No name changed - `filemanagement.default.page-size` and
  `file.management.base-dir` are still spelled exactly as they were, and an external
  `application.properties` that sets them keeps working. What is new is that a nonsensical value
  (a page size of 0, a depth of 0, a share-link cap of 0) now **stops the start** with a message
  naming the setting, rather than being carried into the hundredth request.
* **The storage layer is one port** (`BlobStore` / `FilesystemBlobStore`). Keys, paths, bytes and
  refusals are unchanged; every key in a production-shaped database was checked against the new
  key rule before this shipped. A root written with or without a trailing separator has meant the
  same directory since 1.1.0 and now cannot mean anything else - nothing concatenates a path any
  more.
* **The request log is one line per request** (`--> POST /resource/folders … to FolderResource#createFolder`
  and `<-- … 201`), instead of the handler's own line plus a duplicate from the interceptor. A
  grep for the old `[GlobalGeneralLogging-Controller]` prefix finds the handler's *detail* lines
  only; the request line is now `-->` / `<--`. Nothing but `DEBUG` logging changes.
* **On the screen:** the users list shows each account's state and offers enable/disable in the
  row (`REST_CHANGE_USER_ENABLED`, the permission that already existed), and **disabling an
  account now ends the sessions it already has** rather than only refusing the next sign-in. The
  upload form fills in the file title from the chosen file's name while the field is untouched.

**Rollback** is the 1.5.0 jar, with nothing to undo: no schema change, no data change.

### Upgrading from 1.4.0 to 1.5.0 — sharded storage, explorer downloads and deletes, personal folders, share links

A jar swap with two migrations (`V2.11`, `V2.12`). **Take the database backup first**, as
always: this release is not rolled back by putting the old jar back (below). Watch the log for
`Successfully applied 2 migrations` and, on the same start,
`seeded 1 new permission(s): [REST_DELETE_FOLDER_TREE]` - the five other new permissions come
from the migrations themselves. None of the six is held by anyone until an administrator grants
it.

**Before:** one look, which changes nothing if it comes back empty:

```sql
SELECT f.id, f.name, f.kind, (SELECT COUNT(*) FROM file_info fi WHERE fi.folder_id = f.id) AS files
FROM folder f WHERE f.depth = 1 AND LOWER(f.name) = 'profiles';
```

`V2.11` creates a top-level folder named `Profiles` for the personal folders. If one already
exists - made by hand - the migration **adopts** it instead: its kind becomes `PROFILES`, the
folders it holds stay, and from then on nothing can be created, renamed, moved or deleted in
it by hand. It **refuses to run** while that folder holds files directly (`files` above
greater than zero), because a `PROFILES` folder lists no files and they would vanish from the
explorer with no way to move them: move the files out or rename the folder first (from the
explorer, on 1.4.0), then start 1.5.0 again. If adoption is not what you want at all, rename
the folder first.

**What changes:**

1. **Storage is sharded.** A file uploaded from 1.5.0 on is stored under
   `{base-dir}/files/{shard}/{file id}/…`, the shard being `s` and the id divided by a thousand
   (`files/s000/123/`, `files/s001/1234/`, `files/s999/999999/`, `files/s1000/1000000/`), instead of
   flat under `files/{file id}/`. The application never lists that directory, so this is not for
   it: it is so that Explorer, `dir`, the backup job and a virus scanner never meet a directory
   with a million children. Files stored by 1.4.0 flat under `files/{id}/`, and files stored
   before 1.4.0 under folder names, stay exactly where they are and keep working — a version's
   `storage_key` is what is read, never a shape. A `base-dir` that saw all three releases holds
   three layouts side by side; reading one by hand, `files/s000/…` is 1.5.0, `files/123/…` is
   1.4.0, anything else is older. Also from 1.5.0, deleting a file stored under `files/` removes
   its whole id directory, not only the `{name}/` directory inside it.

2. **The explorer downloads.** Every file row, every search hit and the details pane offer the
   file's latest revision - the format of the latest version uploaded last - through the same
   download the file page has, under `DOWNLOAD_FILE`. Nothing to configure.

3. **A folder can be deleted with everything in it.** A new permission,
   `REST_DELETE_FOLDER_TREE`, separate from `REST_DELETE_FOLDER` (empty folders only) on
   purpose: grant it to the roles that should be able to erase a subtree, and to no other. The
   explorer shows "delete with contents" on a full folder to a holder, asks with the counts,
   and removes rows first and bytes last - and a directory that cannot be removed (locked, or
   already missing) never undoes the delete: it is logged with its address, named in the audit
   row, and left as an orphan to remove by hand. One call is bounded by
   `filemanagement.folders.max-delete-files` (default `1000`; `FILEMANAGEMENT_FOLDERS_MAX_DELETE_FILES`):
   a larger tree is refused with the count and is deleted in parts. Raise it only knowing that
   one request then holds one transaction and one pass over the disk for that many files.

4. **Personal folders and quotas.** The new-user form has a box, ticked by default, that
   creates `Profiles/{username}` with the user - a folder the user has `WRITE` on directly,
   whatever their roles and whether or not folder access is switched on; the user's page has
   a button for a user made without one, and a field for the folder's quota (megabytes, blank
   for none), which can be raised or lowered at any time. Nothing is created on a sign-in:
   whether a person gets a folder is decided on one of those two screens. Signing in still
   lands where it always did; a user who has a folder gets a "my folder" entry in the menu
   (when they may open the explorer). Grant `CREATE_USER_HOME` and
   `SET_FOLDER_QUOTA` to the roles that manage users. `filemanagement.profiles.default-quota-mb`
   (`FILEMANAGEMENT_PROFILES_DEFAULT_QUOTA_MB`, default `0` = none) is the quota a new folder
   starts with; a quota caps every revision of every file anywhere beneath the folder, on
   every upload and every move in, and an upload over it is refused with the numbers - in
   the forms in Persian, on the APIs as a 409. Homes are never renamed by hand (they follow
   the username), moved or deleted; a disabled user's home stays, to be emptied with "delete
   with contents" if wanted.

5. **Temporary share links.** A person who may read a file can hand out a link to one of its
   revisions - `/share/{token}` - that downloads **without a sign-in**, whatever the
   public-files switch says and whatever the visitor may otherwise see: the link is the access.
   Grant `CREATE_SHARE_LINK` (make one, revoke one's own; the button is in the explorer's file
   pane and on the file page's revision rows), `SHARE_LINKS_PAGE` (one's own links, with a
   revoke) and `REVOKE_SHARE_LINK` (every link) deliberately. The installation's limits are
   properties: `filemanagement.share-links.max-minutes` (default `1440`; a longer request is
   clamped to it), `default-minutes` (`60`), `password` (`OPTIONAL`, or `REQUIRED` to refuse a
   link without one), `max-failed-attempts` (`5`) and `lock-minutes` (`15`) - each with a
   `FILEMANAGEMENT_SHARE_LINKS_*` environment name. The URL a maker is shown is built from the
   request that made it: behind a reverse proxy, make sure the proxy forwards the public scheme
   and host (`X-Forwarded-*`, `server.forward-headers-strategy`), or the link will name the
   internal address. Only a hash of the token is stored; a lost link cannot be recovered, only
   revoked and remade. Every download is an `action_history` row on the maker.

**Rollback** is the pre-upgrade backup plus the 1.4.0 jar, not the jar alone: `V2.11` adds a
column 1.4.0 does not know (harmless) and a folder of a kind it does not know (`PROFILES`),
which 1.4.0 cannot read - the explorer's root listing would fail on it. Files uploaded on
1.5.0 under the sharded layout stay readable on 1.4.0 after the restore, as far as the restored
rows know them. The seeded permission rows are harmless.

### Upgrading from 1.3.0 to 1.4.0 — folders of any depth

A jar swap with two migrations (`V2.9`, `V2.10`). Take the database backup first, as always.
Watch the log for `Successfully applied 2 migrations`; the new permissions are inserted by the
migrations themselves, so no `seeded` line follows.

**Before:** a JDK 25 on the host, and one check, which the migration also makes and refuses
to run on. 1.4.0 is compiled for Java 25 (`-release 25`); on a JDK 21 the jar fails at start
with `UnsupportedClassVersionError ... class file version 69.0`. Install Temurin 25 (LTS) beside
the 21, point the service's `<executable>` and `JAVA_HOME` at it (the WinSW section below), and
only then swap the jar. The check:

```sql
SELECT id, name FROM folder WHERE depth = 1 AND LOWER(name) = 'files';
SELECT COUNT(*) FROM file_details WHERE storage_key LIKE 'files/%';
```

Both must be empty. `files/` is where every file uploaded from 1.4.0 on is stored — by the
file's own id, not by any name — and it shares `base-dir` with the old layout. A top-level
folder of that name has to be renamed first (from the explorer, on 1.3.0).

**What changes:**

1. **The tree has no fixed levels any more.** Every folder below `Home` takes folders and files
   alike, down to `filemanagement.folders.max-depth` (default 6; set it in
   `application.properties` or `FILEMANAGEMENT_FOLDERS_MAX_DEPTH`). The explorer offers "new
   folder" wherever the limit allows, "upload here" on any folder but `Home`, a new "انتقال"
   (move) for the folder on screen and for a selected file, each picking its target with a
   folder chooser, and a details pane and search for folders. Existing folders keep their
   places; only their `kind` becomes `FOLDER`. **Names are no longer restricted to
   "no dot, no space"**: a folder or file name may hold spaces, dots and Persian; what is still
   refused is what a file system refuses (`/ \ < > : " | ? *`, a trailing dot or space, `CON`
   and its kin), and a file still needs an extension of letters and digits.

2. **New files are stored under `{base-dir}/files/{file id}/…`** (1.5.0 adds a shard
   directory between the two). Files stored before stay where they are and keep working — a
   version's `storage_key` is what is read, never a name. A backup of `base-dir` now has two
   layouts side by side; that is expected. Renaming or
   moving a folder, or moving a file, changes **nothing** on disk and no stored key, only
   `folder` / `file_info` rows and the derived tags; the exact effect of every operation on the tree, the keys and the
   bytes is tabulated in [arch.md](arch.md#what-each-operation-touches). The consequence for a
   backup is unchanged and worth repeating: the directory tree is not a mirror of the folder
   tree, so `base-dir` without the database is a heap of files nobody can place.

3. **A file name is unique per folder.** The per-sub-category rule that 1.3.0 kept because of the
   old disk layout is gone: the same name under a sibling folder is another file.

4. **Grant `REST_MOVE_FOLDER`** to whoever should move folders — the migration gives it to every
   role that holds `REST_RENAME_FOLDER`. The tag-group settings page (`/settings/tag-groups`,
   the general tags' form) is behind `TAG_GROUP_PAGE`, `SAVE_TAG_GROUP` and `DELETE_TAG_GROUP`;
   `ADMIN` needs nothing.

5. **The public files can be closed to visitors.** `V2.10` adds `app_setting`, seeded open, so
   nothing changes until an administrator unticks "نمایش و دانلود فایل‌های عمومی بدون ورود" on
   `/settings/general` (`GENERAL_SETTINGS_PAGE` / `SAVE_GENERAL_SETTINGS`; `ADMIN` needs
   nothing). Off, a visitor is sent to the login form and the login form loses its public-files
   link; anyone signed in still sees the page. Takes effect on the next request.

6. **The upload form asks for the target with a folder chooser** instead of three selects; the
   file pages show the folder path instead of category / sub-category / tag. Nothing changes
   for `/api/v1/files` or `/api/v2`: `folderId` may now be any folder below the root, and a v2
   key may have any number of folder segments (including none - a file directly in the bucket).

**Rollback:** restore the database backup and start the 1.3.0 jar; files uploaded on 1.4.0 are
under `base-dir/files/` but not in the restored database. `V2.9` changes one column's values
and adds permissions, so on a database that has run it the 1.3.0 jar would fail on the unknown
`FOLDER` kind — the backup is the way back.

### Upgrading from 1.2.0 to 1.3.0 — Phase 7 step 4

**This is the one upgrade in this project that a restored backup is the only way back from.**
`V2.8` drops the four taxonomy tables (`general_tag`, `file_category`, `file_sub_category`,
`main_tag_file`), the columns that pointed at them, and the `file_path` / `relative_path`
columns. The 1.2.0 jar does not start against the 1.3.0 database. Every earlier migration added
alongside the old structure; this one removes it.

The migration is ordered so that everything that can fail on the data fails **before the first
`DROP`**, and a database that is not ready is left exactly as it was. Still: check first, back up,
then upgrade.

**Before (pre-flight):**

1. **Folder access is on, and has been, with the grants you mean.** After step 4 the folder
   grants are the only structure; there is no taxonomy to fall back on. If
   `filemanagement.folder-access.enabled` is still `false`, turn it on and run 1.2.0 with it for
   long enough to know the grants are right. This is the step that cannot be checked by a query.

2. **Every file has a folder.** Must return zero (the `V2.3` backfill; its `UPDATE` can be re-run
   by hand if not):

   ```sql
   SELECT COUNT(*) FROM file_info WHERE folder_id IS NULL;
   ```

3. **Every category has a tag group.** Both must return nothing. The first names a category
   whose general tag has no `tag_group` row of the same name (re-run the `V2.4` backfill); the
   second names a category folder with no general tag at all, which only a row edited by hand
   can produce:

   ```sql
   SELECT f.id, f.name FROM folder f JOIN general_tag gt ON gt.id = f.general_tag_id
     LEFT JOIN tag_group g ON g.name = gt.tag_name WHERE g.id IS NULL;

   SELECT f.id, f.name FROM folder f WHERE f.kind = 'CATEGORY' AND f.general_tag_id IS NULL;
   ```

4. **No two files share a name inside one folder.** On data the application wrote this is empty
   by construction (a folder is narrower than a sub-category, whose rule stays); the query is
   here for anything moved behind the services:

   ```sql
   SELECT folder_id, file_name, COUNT(*) FROM file_info
   GROUP BY folder_id, file_name HAVING COUNT(*) > 1;
   ```

5. **No integration still uploads by the triple.** Every 1.2.0 upload that sent
   `fileCategoryId` / `fileSubCategoryId` / `mainTagFileId` without `folderId` logged one line
   with a fixed marker; over a period that covers every integration's schedule this must find
   nothing:

   ```powershell
   Select-String -Path "D:\MyApp\file-management\logs\*.log" -Pattern "v1-upload-by-triple"
   ```

   ```bash
   grep -r "v1-upload-by-triple" /var/log/file-management/
   ```

   After the upgrade a v1 upload without `folderId` is a `400` whose `detail` names the
   parameter; the triple is ignored if sent. The folder that stood for a tag is the `folder_id`
   the integration already looked up while 1.2.0 was running - do that lookup **before** this
   upgrade, because `source_id` goes with `V2.8`:

   ```sql
   SELECT id AS folder_id, source_id AS main_tag_file_id FROM folder WHERE source_type = 'MAIN_TAG';
   ```

   The response (`fileId`, `fileDetailsId`), the delete and download routes, and the credential
   (Basic or Bearer) are unchanged.

6. **Back up both halves** - the database and `base-dir` - and keep the backup until the new
   version has run for as long as you need to trust it.

**The upgrade:** stop, replace the jar, start. Watch the log for `Successfully applied 1
migration`; no `seeded ... permission(s)` line follows, because `V2.8` inserts the four new
permissions itself so that it can map them onto roles. If `V2.8` fails, the log names the statement: it is one of the four checks above, the
database is untouched, and the 1.2.0 jar starts again as before.

**After:**

1. **The taxonomy pages are gone** (`/file-categories`, `/file-sub-categories`, `/main-tags`,
   `/general-tags`, and the taxonomy section of the sidebar). The tree is managed from the
   explorer: *new folder*, *rename* and *delete folder* appear on a folder the person holds
   `WRITE` on. A category (a folder under `Home`) is created with a tag group - the label group
   that used to be called a general tag - chosen from the existing ones or named anew; nothing
   below a category carries one. The tree is three levels deep and stays so: a tag folder holds
   files, not folders. Renaming moves no byte; deleting takes an empty folder only.

2. **Permissions were re-mapped by the migration.** Roles that held the taxonomy's create
   permissions now hold `REST_CREATE_FOLDER` (and `REST_GET_TAG_GROUPS`); the update ones,
   `REST_RENAME_FOLDER`; the delete ones, `REST_DELETE_FOLDER`. The 27 taxonomy constants and
   every role's rows for them are deleted - a permission row whose name is not in the enum would
   break the login of anyone holding it. Check the roles that manage the tree hold the three,
   and `FILE_EXPLORER_PAGE`.

3. **A file name is unique per sub-category, as before** - not per folder. The bytes of every
   file under a sub-category live at `{category}/{subCategory}/{name}/`, with no tag segment, so
   a second file of the same name under a sibling tag is refused (`409`), on every upload route.

4. **The `action_history` rows that name category, sub-category and main-tag ids stay as they
   are.** They are a log of what happened; the ids in them no longer resolve to anything, and
   that is accepted rather than rewritten (roadmap 7.4).

5. **A category created from the explorer has no directory until its first upload** -
   `saveByKey` creates the parents. Nothing to do; noted because the taxonomy pages used to
   create the directory on the spot.

**Rollback:** restore the database backup and start the 1.2.0 jar. Files uploaded after the
upgrade are on disk under `base-dir` but not in the restored database; keep the 1.3.0 database
backup too if you need to recover them.

---

# Windows — WinSW

Windows has no supervisor for a plain `java -jar`, and `sc.exe create` pointed at `java.exe` does
not work: a Windows service must talk the Service Control Manager protocol and the JVM does not, so
the service registers and is then killed after 30 seconds for never reporting that it started. Task
Scheduler starts the process but nothing restarts it when it dies.

**WinSW** wraps the process and registers it properly. Use **v3 in bundled mode**: the WinSW
executable is renamed for the service, and an XML file with the same base name sits beside it.
Download `WinSW-x64.exe` from a v3 release on GitHub (`winsw/winsw`); v3 is self-contained and
needs no .NET Framework on the host, which v2 did. Rename it to `FileManagement.exe`.

## 1. Layout

```text
D:\MyApp\file-management\
│
├── FileManagement.exe          ← the renamed WinSW executable, NOT the application
├── FileManagement.xml          ← the service definition; base name must match the .exe
├── file-management.jar         ← the Spring Boot fat jar - the whole application
├── config\                     ← optional: application.properties with the settings that differ
│   └── application.properties     from the shipped defaults (see "Configuring it from outside the jar")
│
├── logs\                       ← WinSW's own capture: .out.log / .err.log / .wrapper.log
├── ProdLog\                    ← the application's own app_log.log and archived\
├── upload-tmp\                 ← FILEMANAGEMENT_UPLOAD_TEMP_DIR — uploads while they arrive
└── files\                      ← FILEMANAGEMENT_BASE_DIR — every uploaded file; make it before the first start
```

> **`logs\` and `ProdLog\` are different things and both matter.** WinSW captures what the JVM
> prints on stdout/stderr, which once Logback starts is almost nothing. The application's own log is
> `ProdLog\app_log.log`. When something fails at startup the answer is in
> `logs\FileManagement.wrapper.log`; when something fails at runtime it is in `ProdLog\app_log.log`.
> Looking in the wrong one is an hour lost.

A relative path in a setting is taken from `<workingdirectory>`, which is why that element is not optional. `ProdLog\` and
`upload-tmp\` are created when missing; **`files\` is not**, and until it exists readiness is DOWN.

## 2. The service definition

`FileManagement.xml`, beside `FileManagement.exe`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<service>
    <id>FileManagement</id>
    <name>File Management</name>
    <description>File management - Spring Boot application</description>

    <!-- An absolute path on purpose: a service must not depend on an interactive user's PATH.
         When the JDK is upgraded, this and JAVA_HOME below both have to change. -->
    <executable>C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot\bin\java.exe</executable>
    <arguments>-Xms256m -Xmx1g -XX:+ExitOnOutOfMemoryError -Dfile.encoding=UTF-8 -Duser.timezone=Asia/Tehran -jar "D:\MyApp\file-management\file-management.jar"</arguments>
    <workingdirectory>D:\MyApp\file-management</workingdirectory>
    <env name="JAVA_HOME" value="C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot"/>

    <env name="SPRING_PROFILES_ACTIVE" value="prod"/>
    <!-- Required: encrypts the secrets kept in the database. Made once - see "Making the random values". -->
    <env name="FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY" value="the 44 characters"/>
    <!-- An integration that still signs in to /api with a password (Oracle APEX before it has a key). Empty: keys only. -->
    <env name="FILEMANAGEMENT_API_PASSWORD_ACCOUNTS" value=""/>
    <env name="FILEMANAGEMENT_DB_URL" value="jdbc:postgresql://localhost:5432/file_management?sslmode=disable"/>
    <env name="FILEMANAGEMENT_DB_USERNAME" value="file_management"/>
    <env name="FILEMANAGEMENT_DB_PASSWORD" value="a real password"/>
    <!-- The files. It must exist: it is not created for you. -->
    <env name="FILEMANAGEMENT_BASE_DIR" value="D:\MyApp\file-management\files\"/>
    <env name="FILEMANAGEMENT_LOG_PATH" value="D:\MyApp\file-management\ProdLog"/>
    <env name="FILEMANAGEMENT_PORT" value="8122"/>
    <!-- Enforced (true) in production: non-administrators reach only granted folders.
         Never set false on a live server except as a brief, audited migration exception. -->
    <env name="FILEMANAGEMENT_FOLDER_ACCESS_ENABLED" value="true"/>
    <!-- Uploads up to 1 GB, waiting on D: rather than under C:\Windows while they arrive.
         Set all three; see "Large uploads" - and raise the proxy's limit with them. -->
    <env name="FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE" value="1GB"/>
    <env name="FILEMANAGEMENT_UPLOAD_MAX_REQUEST_SIZE" value="1025MB"/>
    <env name="FILEMANAGEMENT_UPLOAD_TEMP_DIR" value="D:\MyApp\file-management\upload-tmp"/>
    <!-- Who downloaded what (2.7.0): on by default, kept a year. Optional. -->
    <env name="FILEMANAGEMENT_DOWNLOADS_ENABLED" value="true"/>
    <env name="FILEMANAGEMENT_DOWNLOADS_RETENTION_DAYS" value="365"/>

    <startmode>Automatic</startmode>

    <logpath>D:\MyApp\file-management\logs</logpath>
    <log mode="roll-by-size">
        <!-- WinSW reads sizeThreshold in KB, so this is ~10 MB per file. -->
        <sizeThreshold>10240</sizeThreshold>
        <keepFiles>10</keepFiles>
    </log>

    <!-- Escalating backoff. A database down for twenty minutes must not become a restart storm,
         and must not leave the application dead once it comes back. -->
    <onfailure action="restart" delay="10 sec"/>
    <onfailure action="restart" delay="30 sec"/>
    <onfailure action="restart" delay="60 sec"/>
    <resetfailure>1 hour</resetfailure>

    <stoptimeout>30 sec</stoptimeout>
</service>
```

### Why each JVM argument is there

| Argument | Reason |
|---|---|
| `-Xms256m -Xmx1g` | This application holds no large caches, and no upload is held in memory - a file streams from a temporary file to storage, whatever the cap ([Large uploads](#large-uploads)) |
| `-XX:+ExitOnOutOfMemoryError` | A JVM that has hit `OutOfMemoryError` is not reliably usable. Exiting turns an invisible sick process into a visible failure the service recovery can act on |
| `-Dfile.encoding=UTF-8` | Every user-visible string here is Persian, and so are most document titles in the database |
| `-Duser.timezone=Asia/Tehran` | **Only the log's timestamps.** Since 2.2.0 the database stores instants (`TIMESTAMPTZ`) and the pages show them in `FILEMANAGEMENT_TIME_ZONE` (`Asia/Tehran` by default), whatever the JVM's or the server's zone. Leaving the flag out changes nothing stored or shown - only the times in `app_log.log`, which would follow the server's zone |

**Set the profile**, in `<env>` as above or on the command line: the jar ships with `local`. On `prod` alone does the start
refuse the public development key and put right the folders' derived paths. (Up to 2.19.0 the jar shipped with `prod`: a
service that never named one changes profile with the upgrade unless it is set.) Application arguments go **after**
`-jar "…jar"` inside `<arguments>`; JVM flags go before it:

```xml
<arguments>-Xms256m -Xmx1g … -jar "D:\MyApp\file-management\file-management.jar" --spring.profiles.active=prod,local</arguments>
```

### Where the secrets go

Three places work; pick one per setting.

1. **`<env>` entries in `FileManagement.xml`**, as above. Simplest, and what the file shows.
2. **`D:\MyApp\file-management\config\application.properties`** — read automatically because the
   service's working directory is `D:\MyApp\file-management`. Holds any property, in the same
   names as the packaged file (`spring.datasource.password=…`, `filemanagement.base-dir=…`). No
   flag is needed. Details in [Configuring it from outside the jar](#configuring-it-from-outside-the-jar).
3. **`application-local.properties` beside the jar**, activated with
   `--spring.profiles.active=prod,local` in `<arguments>`. The repository ships
   `application-local.properties.example`; the real file is gitignored.

Whichever file holds the database password, restrict it to the service account and administrators:

```powershell
icacls "D:\MyApp\file-management\FileManagement.xml" /inheritance:r `
  /grant "Administrators:(R,W)" "SYSTEM:(R)"
# and the same for config\application.properties if the password lives there
```

If the service runs as a dedicated account rather than `LocalSystem` (add `<serviceaccount>` to
the XML), grant that account read on the files instead of `SYSTEM`, plus modify on `files\`,
`upload-tmp\`, `ProdLog\` and `logs\`.

## 3. Install and start

Run PowerShell **as Administrator**.

```powershell
cd "D:\MyApp\file-management"
.\FileManagement.exe install
.\FileManagement.exe start
.\FileManagement.exe status
```

## 4. Commands

| Action | Command |
|---|---|
| Install | `.\FileManagement.exe install` |
| Start | `.\FileManagement.exe start` |
| Stop | `.\FileManagement.exe stop` |
| Restart | `.\FileManagement.exe restart` |
| Status | `.\FileManagement.exe status` |
| Re-read the XML without reinstalling | `.\FileManagement.exe refresh` |
| Uninstall | `.\FileManagement.exe uninstall` |
| Force-terminate a wedged wrapper | `.\FileManagement.exe dev kill` |

`refresh` updates the registered service properties from the XML without an uninstall/install cycle
— but a change that affects the **running child process** (arguments, JVM flags, environment, the
JAR path) still needs a restart to take effect. A change to `config\application.properties` needs
only `restart`; the XML did not change, so no `refresh`.

`dev kill` is a troubleshooting fallback, never the normal stop. Stop first, uninstall second:
removing the executable or XML while the service is still registered leaves an entry Windows cannot
clean up.

## 5. Confirm it is actually up

The same three probes as on Linux - readiness is the one that includes the database and the
storage, and the one a load balancer should watch ([what each checks](#4-confirm-it-is-actually-up)):

```powershell
(Invoke-WebRequest http://localhost:8122/actuator/health/readiness -UseBasicParsing).Content   # {"status":"UP"}
(Invoke-WebRequest http://localhost:8122/actuator/health/liveness  -UseBasicParsing).Content   # {"status":"UP"}
(Invoke-WebRequest http://localhost:8122/actuator/info             -UseBasicParsing).Content   # which build is running
```

No credential is needed for the three health URLs. Do not use `GET /login` as a check: it renders
without touching the database and answers 200 with the database down.

First boot, if no admin password was set:

```powershell
Select-String -Path "D:\MyApp\file-management\ProdLog\app_log.log" `
  -Pattern "random password was generated"
```

## 6. Deploying a new JAR

```powershell
cd "D:\MyApp\file-management"

.\FileManagement.exe stop

# Back up the JAR you are replacing — this is what a rollback needs.
Copy-Item ".\file-management.jar" ".\file-management.jar.bak" -Force

# Copy the new build in as file-management.jar, then:
.\FileManagement.exe start
Get-Content ".\ProdLog\app_log.log" -Tail 100 -Wait
```

> **Take a database backup before this, not after** — same reason as the Linux section.

## 7. Rollback

```powershell
.\FileManagement.exe stop

# Keep the failed build rather than deleting it; you will want it to diagnose.
Move-Item ".\file-management.jar" ".\file-management.jar.failed" -Force
Move-Item ".\file-management.jar.bak" ".\file-management.jar" -Force

.\FileManagement.exe start
```

A rollback is only safe if the migrations have not moved. If they have, restore the database backup
taken before the upgrade, in the same operation.

## 8. When it will not start

Work through the logs in this order — each answers a different question.

```powershell
cd "D:\MyApp\file-management"

# 1. Did WinSW manage to launch anything at all?
Get-Content ".\logs\FileManagement.wrapper.log" -Tail 200

# 2. What did the JVM print before Logback took over?
Get-Content ".\logs\FileManagement.err.log" -Tail 200

# 3. What did the application itself say?
Get-Content ".\ProdLog\app_log.log" -Tail 200
```

Then reproduce it outside the service, which separates "WinSW is misconfigured" from "the
application cannot start":

```powershell
& "C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot\bin\java.exe" `
  -Dfile.encoding=UTF-8 -jar "D:\MyApp\file-management\file-management.jar"
```

## 9. Windows firewall

Only if browsers reach 8122 directly. With a reverse proxy in front, **do not open 8122 at all** —
the proxy connects over loopback.

The proxy is also where TLS ends. The application speaks plain HTTP on 8122 and is meant to be
reached only through a proxy (IIS with ARR, nginx, or the load balancer) that holds the
certificate, listens on 443 and forwards to `127.0.0.1:8122` with the standard headers -
`X-Forwarded-Proto`, `X-Forwarded-For`, `X-Forwarded-Host`. The application honours those
headers from loopback and private addresses (`server.forward-headers-strategy=native`) - the
client's address in `X-Forwarded-For` is the one the download records keep (2.7.0) - and once
it knows a request came in over https it marks the session cookie `Secure`, redirects to `https://`
after login, and sends `Strict-Transport-Security` on its own. An API key's Bearer header and the
drive's HTTP Basic alike cross the wire in the clear on any hop that is not TLS, which is the whole reason for the
rule above about not opening 8122.

```powershell
New-NetFirewallRule -DisplayName "File Management 8122" -Direction Inbound -LocalPort 8122 `
  -Protocol TCP -Action Allow -Profile Domain,Private
```

---

## Moving the files to the object store

**The whole of it is in [storage-copy.md](storage-copy.md)** - the tool, its settings, its report,
what to do with each problem it reports. In short, roadmap
[4.4](roadmap.md#44-moving-the-bytes-two-passes-and-a-short-window): the same jar (2.8.0 or later)
with one argument copies every revision's bytes into the bucket while the service runs, verifying
each against its row's checksum; a short window copies what came since, removes what was deleted
since, verifies, and switches the service to `s3`; the directory is kept read-only for the way back.

Run it on the application's host, from the service's directory, with the service's environment
plus the five `FILEMANAGEMENT_S3_*` the service will use after the switch
([storage-copy.md, 3](storage-copy.md#3-running-it)):

```bat
java -jar file-management.jar --spring.profiles.active=storage-copy --filemanagement.storage-copy.direction=to-s3
```

| When | Step | Command (added to the one above) |
|---|---|---|
| before, service running | first pass; settle every problem it reports | - |
| | optionally, verify | `--filemanagement.storage-copy.mode=verify` |
| the window | database dump; **stop the service** | |
| | second pass | - |
| | prune, listing; then with `--filemanagement.storage-copy.confirm=true` | `--filemanagement.storage-copy.mode=prune --filemanagement.storage-copy.quiet-minutes=1` |
| | verify - exit status `0` | `--filemanagement.storage-copy.mode=verify` |
| | `FILEMANAGEMENT_STORAGE_BACKEND=s3` and the `FILEMANAGEMENT_S3_*` in the service's definition; start; download, upload, delete | |
| | the directory read-only | |
| the way back | stop; copy back, prune, verify with `--filemanagement.storage-copy.direction=to-filesystem`; `filesystem`; start | [storage-copy.md, 9](storage-copy.md#9-the-way-back) |

Its log is `storage-copy\app_log.log` under `FILEMANAGEMENT_LOG_PATH` (`logs` unless set), never
the service's; each run writes a CSV report beside it. Exit status `0` verified, `1` something to
look at (in the report), `2` refused with nothing done.

## The hosts, and what each needs

With the object store (Phase 4) and, later, the reading of file contents (Phase 11), the system is
three hosts. Each does one kind of work, and the reasons they are kept apart are below the table.

| Host | Runs | CPU | RAM | Disk | Backed up |
|---|---|---|---|---|---|
| **Application** (today's Windows server) | the jar, behind IIS/ARR | as today | as today | the upload temporary directory (room for the uploads in flight) and logs | the configuration; the database with PostgreSQL's job |
| **Object store** - Linux, Docker | SeaweedFS from [deploy/seaweedfs](../deploy/seaweedfs/README.md): master, volume, filer, S3, filer database, admin, worker | **4 vCPU** | **8-16 GB** | **the data** - sized below, on RAID | yes: the filer database and a mirror of the bucket |
| **Tika** - Linux, Docker - *Phase 11, planned* | `tika-text` and `tika-ocr` (Tesseract, Persian), the DWG converter | **4-8 vCPU**, more for the backfill | **16 GB** | 50 GB SSD, temporary files only | no: nothing on it is data |

Docker on Linux for both new hosts (Ubuntu 24.04 LTS, say): Docker Desktop on Windows is a
development tool, not a server.

### The object store's host

SeaweedFS needs little CPU or memory; **its resource is the disk**. Files average around 100 MB, so
they are few for their size, and the indexes the volume server keeps in memory stay small - even a
few million chunks are tens of MB.

| Container | CPU | RAM | |
|---|---|---|---|
| master | very little | ~0.5 GB | which volume is where |
| volume | low to moderate | 1-2 GB | the bytes; an in-memory index per volume |
| filer and S3 | moderate under load | 1-2 GB | the S3 requests, streaming and checksums |
| filer database (PostgreSQL) | low | 1-2 GB | the names - metadata only |
| admin and worker | low; more during vacuum | ~0.5 GB | maintenance, the lifecycle job |

Memory beyond that is not wasted: the system uses it to cache the disk.

**The disk:**

```
usable space ≈ data × (1 + the share kept as old versions) × 1.4
```

* *data*: every file today, plus two to three years of growth;
* *old versions*: versioning is on, and the lifecycle rule keeps a replaced or deleted object 30
  days - usually a small share;
* *1.4*: room that is not the data's - space freed by a delete returns only after a vacuum, and
  every bucket needs free volume slots to grow into (`6 × VOLUME_SIZE_LIMIT_MB` at least at the
  start; the README says why - running out of slots is "No writable volumes", seen in 4.6).

For example, 3 TB today and 1 TB a year, for two years: 5 TB × 1.4 ≈ **7 TB usable**.

* **RAID 1 or RAID 10 under the data.** Phase one has replication `000`: every file is on one disk,
  once. RAID is not a backup - the mirror of the bucket to a second store is
  ([Backups](../deploy/seaweedfs/README.md#backups)) - but without it one failed disk is lost files.
* **Disks**: HDD is acceptable for the data - large files are read and written in sequence; the
  filer database and the volume indexes are better on SSD.
* **Network**: 1 Gbit/s at least, about 110 MB/s for all transfers together - enough for everyday
  use and for the copy of roadmap 4.4.

### The Tika host

Two kinds of work with different needs: reading text (Word, Excel, text PDFs) is light, and wants
memory more than CPU - an enormous spreadsheet can take a few GB; OCR is CPU and little else, an
estimated 2-6 s per A4 page in Persian on one core, a few hundred MB per Tesseract process. The
sizes in the table are estimates until Phase 11's step 11.4 measures real scans on the real host;
the arithmetic, the two-container layout and the backfill sizing are in
[roadmap Phase 11, "Where Tika runs, and on what"](roadmap.md#where-tika-runs-and-on-what).
To try Tika on real files before the application uses it: [deploy/tika](../deploy/tika/README.md) -
Tika 4.1, the two containers, Persian OCR included; tried on 2026-10-04 (its README has what it
found - scans at about 2.5 s a page on 2 CPUs).

### Why three hosts, not two

**Tika does not go on the object store's host**, and not on the application's:

* **Isolation.** Tika parses whatever people upload, and document parsers have had vulnerabilities
  over the years. A file that exploits one should land on a machine holding nothing - not on the
  host that holds every file and the store's keys.
* **Contention.** OCR takes every core for hours during the backfill. Beside SeaweedFS that is
  slower uploads and downloads for every user; beside the application, slower pages.
* **Life cycle.** Tika keeps no data: it is rebuilt, enlarged for the backfill and shrunk again at
  will. The store's host should change rarely, and only carefully.
* **No traffic is saved** by putting Tika beside the store: the bytes go store → application →
  Tika either way.

**If only one host is available for both for now**: limit the Tika containers (`cpus`,
`mem_limit` - half the cores, say); few OCR workers, the backfill at night; Tika on a Docker network
of its own that cannot reach the master, volume, filer or filer database; Tika as a non-root user on
a read-only filesystem; its ports on the private interface only. Moving it to its own host later is
one URL in the application's settings.

### What may reach what

| From | To | Port | Why |
|---|---|---|---|
| clients | the reverse proxy | 443 | everything people and integrations use |
| the reverse proxy | the application | 8122 | loopback, or the application's host only ([section 9](#9-windows-firewall)) |
| the application | the object store's S3 | 8333 | every byte (`FILEMANAGEMENT_S3_ENDPOINT`) |
| the application | Tika | 9998, 9999 | `tika-text`, `tika-ocr` - **nobody else**: `tika-server` has no authentication |
| the operator | the store's admin UI | 23646 | through an SSH tunnel; it listens on loopback |
| the backup job | the object store's S3 | 8333 | the mirror, with the `operator` key |

Everything else between them closed. If the network between the hosts is not trusted, TLS in front
of S3 and of Tika.

## MySQL - decommissioned (2026-09-30)

Production has run on PostgreSQL since 2026-09-26 ([below](#postgresql-the-database-and-the-copy)),
and from 2.1.0 on the application cannot use MySQL at all. The rollback window, announced to
2026-10-10, was closed early: **MySQL is switched off**, and the way back from here is a PostgreSQL
restore, never the MySQL or a 2.0.0 jar. What was done - kept as the record, and as the steps for
any other host that still runs it:

1. Keep the last MySQL dump - the one taken on the night of the cut-over - with the backups, as the
   record of the data before the move; it restores into MySQL only.
2. Stop the service and take it off automatic start:

   ```powershell
   Stop-Service MySQL80
   Set-Service MySQL80 -StartupType Disabled
   ```

   ```bash
   sudo systemctl disable --now mysql
   ```
3. Remove it when nothing else on the host uses it - the installer's own uninstaller, and the data
   directory after that. Nothing of this application reads it.

---

## PostgreSQL: the database and the copy

From 2.0.0 the jar runs on PostgreSQL (17 or 18) as well as on MySQL; which one is the datasource
URL. **Production moved to PostgreSQL on 2026-09-26** (roadmap 3.6), and MySQL was decommissioned
on 2026-09-30. This section is what that plan referred to - and still how a new installation's
database is made: how the PostgreSQL database and
its account are created, what goes into the configuration, and how the copy is run. Nothing here is
done on the MySQL.

### Creating the database and its account

The application connects as **an account of its own that owns one database and nothing else** -
never as `postgres`, and never as the account a Docker image creates from `POSTGRES_USER`, which is
a superuser. A superuser can drop every database on the server and read any file the server can;
the application needs to create tables in one database and read and write its rows.

Connect as a superuser. On a server installed as a service (the EDB installer on Windows, a package
on Linux):

```bash
psql -U postgres -d postgres
```

On a server in a Docker container - the `POSTGRES_USER` of the compose file is that superuser, and
`-d postgres` is the maintenance database every server has:

```bash
docker exec -it file-management-postgres psql -U file-management -d postgres
```

Then, once:

```sql
-- 1. The account the application signs in as. A long random password: it lives in the service's
--    environment, nobody types it.
CREATE ROLE file_management LOGIN PASSWORD 'a long random password';

-- 2. Its database, owned by it.
CREATE DATABASE file_management
    OWNER file_management
    TEMPLATE template0
    ENCODING 'UTF8'
    LOCALE_PROVIDER icu ICU_LOCALE 'und';

-- 3. Nobody else may connect to it (every role may connect to a new database by default).
REVOKE CONNECT, TEMPORARY ON DATABASE file_management FROM PUBLIC;
```

That is all the granting there is: **`OWNER` is the grant.** The owner of a database may create
tables in its `public` schema (since PostgreSQL 15, nobody else may) and owns every table it
creates, so Flyway, running as this account, creates the schema, and the application reads and
writes it - with no `GRANT` on tables, sequences or schemas to keep in step with each migration. The
account can do nothing in any other database, and holds no role attribute beyond `LOGIN` (not
`SUPERUSER`, not `CREATEDB`, not `CREATEROLE`).

Line by line:

* **`TEMPLATE template0`** is required for the next two clauses: a database copied from `template1`
  must keep `template1`'s encoding and locale.
* **`ENCODING 'UTF8'` and a locale whose `upper()` folds more than ASCII are required**, not
  preferences: every name that must be unique without regard to case - usernames, role names,
  folder and file names - is held unique on `upper(column)`, and under the `C` locale `upper('é')`
  is still `é`. The first migration checks exactly that and refuses to run otherwise, before it
  creates anything (`this database's LC_CTYPE (...) folds ASCII only`).
* **`LOCALE_PROVIDER icu ICU_LOCALE 'und'`** - ICU's root locale - is the recommendation: it
  behaves the same on Windows and Linux, folds case over all of Unicode, and sorts names the way
  MySQL's `utf8mb4_unicode_ci` did (`a < b < B < آ < ب`). Checked on PostgreSQL 18.4: `upper('é')`
  is `É`, and `REPORT` is refused beside `Report`. A server built without ICU refuses the clause;
  then leave it out and give a UTF-8 libc locale instead (`LC_COLLATE 'en_US.utf8' LC_CTYPE
  'en_US.utf8'` on Linux; on Windows, the installer's locale with `ENCODING 'UTF8'`), which the
  first migration checks all the same.
* **Names with a hyphen** (`file-management`, as a compose file may name them) are legal but must be
  written in double quotes everywhere in SQL - `CREATE DATABASE "file-management" OWNER
  "file-management" ...`, `\c "file-management"` - and plainly in a JDBC URL
  (`jdbc:postgresql://localhost:5434/file-management`). An underscore spares the quoting.

To check what was created - as the new account, in its own database:

```bash
psql -U file_management -d file_management -h localhost \
     -c "SELECT current_user, current_database(), upper('é'), current_setting('server_encoding')"
```

```
 current_user    | current_database | upper | current_setting
 file_management | file_management  | É     | UTF8
```

**Reaching it.** A server on the application host needs nothing more. A server elsewhere must let
the application host in, and only it: one line in `pg_hba.conf`,

```
host    file_management    file_management    10.0.0.5/32    scram-sha-256
```

(the application host's address), `listen_addresses` in `postgresql.conf` including an address
that host can reach, a reload (`SELECT pg_reload_conf();`), and the firewall rule beside MySQL's.
A Docker container publishes its port instead (`ports: - "5434:5432"`); bind it to `127.0.0.1`
(`"127.0.0.1:5434:5432"`) when the application runs on the same host, so that nothing else can
reach it.

### What goes into the configuration

Three values, in the same place the MySQL ones are today - the service definition's environment
(WinSW `<env>`, [above](#2-the-service-definition)) or the external `config\application.properties`
([Configuring it from outside the jar](#configuring-it-from-outside-the-jar)):

| Setting | Environment variable | Value |
|---|---|---|
| `spring.datasource.url` | `FILEMANAGEMENT_DB_URL` | `jdbc:postgresql://localhost:5432/file_management?sslmode=disable` - host, **port** and database as created; see below for `sslmode` |
| `spring.datasource.username` | `FILEMANAGEMENT_DB_USERNAME` | `file_management` |
| `spring.datasource.password` | `FILEMANAGEMENT_DB_PASSWORD` | the password of `CREATE ROLE` |

In `config\application.properties` that is:

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/file_management?sslmode=disable
spring.datasource.username=file_management
spring.datasource.password=a long random password
```

**Write the whole URL, not only its scheme.** Changing `jdbc:mysql` to `jdbc:postgresql` and keeping
the rest points the PostgreSQL driver at MySQL's port - which is what happened on the night of the
cut-over, and what the errors `An error occurred while setting up the SSL connection` and
`Protocol error. Session setup failed` mean ([When it will not start](#when-it-will-not-start)).

**`sslmode`.** Without it the driver asks for TLS first and falls back to plain if the server has
none (`prefer`). With PostgreSQL **on the same host**, `?sslmode=disable` is right: the connection
never leaves the machine, so TLS protects nothing, and the service's JVM options for Active
Directory's LDAPS (`-Djavax.net.ssl.trustStore...`) stay out of the database connection. With
PostgreSQL **on another host**, do the opposite - `?sslmode=verify-full`, with the server's CA in
the service account's `%APPDATA%\postgresql\root.crt` (or `sslrootcert=` in the URL) - so the
password never crosses the network in the clear and the server is the one it claims to be.

Nothing else changes: the driver is chosen from the URL, Flyway picks `db/migration/postgresql`
from it, and Hibernate its dialect. The pool stays at 20 connections
(`FILEMANAGEMENT_DB_POOL_SIZE`; and up to four more for the notes of the uploads, since the release after 2.19.0), well inside
PostgreSQL's default `max_connections` of 100. **Do
not** set these before the cut-over night: the service would start on an empty PostgreSQL. On that
night they are set in step 5 of roadmap 3.6, after the copy.

Do not start the service against this database before the copy, either: the copy prepares it
itself, and refuses a database that already holds a file.

**The copy** - on the night, with the service stopped, from a console on the application host.
*This is the 2.0.0 jar's*: it did its job on 2026-09-26, and 2.1.0 no longer carries it (release
C). It is kept here as the record of how production moved.

```powershell
# The source: the MySQL, exactly as the service's definition has it.
$env:FILEMANAGEMENT_DB_URL      = "jdbc:mysql://localhost:3306/file_management"
$env:FILEMANAGEMENT_DB_USERNAME = "file_management"
$env:FILEMANAGEMENT_DB_PASSWORD = "the MySQL password"
# The target: the new PostgreSQL database.
$env:FILEMANAGEMENT_COPY_TARGET_URL      = "jdbc:postgresql://localhost:5432/file_management"
$env:FILEMANAGEMENT_COPY_TARGET_USERNAME = "file_management"
$env:FILEMANAGEMENT_COPY_TARGET_PASSWORD = "the PostgreSQL password"

& "C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot\bin\java.exe" -Dfile.encoding=UTF-8 `
    -jar "D:\MyApp\file-management\file-management.jar" --spring.profiles.active=copy
echo "exit status: $LASTEXITCODE"
```

Run it from `D:\MyApp\file-management` if the MySQL password lives in
`config\application.properties` rather than the environment: the copy reads the configuration the
way the service does.

It checks both databases before writing anything, then - in one PostgreSQL transaction - creates
the schema if it is not there, copies every table with its ids, moves every identity past them, and
compares every row of every table on both sides. The last lines say what happened:

```
  ok       folder: MySQL 188 row(s), PostgreSQL 188 row(s)
  ok       file_info: MySQL 1358 row(s), PostgreSQL 1358 row(s)
  ...
copy VERIFIED: every table identical on both sides; the identities are past the copied ids
exit status: 0
```

| Exit status | Meaning | What to do |
|---|---|---|
| `0` | copied, verified, committed | go on with the runbook |
| `1` | copied but a table did not verify; **rolled back**, the target is as it was | do not cut over; the line marked `MISMATCH` names the table |
| `2` | refused, or failed part-way and rolled back; nothing was written | read the reason: the source not at this release's schema, the target already holding files, a table the copy does not know, a value PostgreSQL cannot store |

The MySQL is only read. The files on disk are not touched: `file_details.storage_key` is relative to
`FILEMANAGEMENT_BASE_DIR` and means the same on either database.

---

## Backups — one job, both halves

The data lives in **two places and neither is complete without the other**: the rows in the
database - PostgreSQL since the cut-over of 2026-09-26 - and the uploaded files under
`FILEMANAGEMENT_BASE_DIR`, laid out as
`files/s{id ÷ 1000}/{file id}/rev/v{n}/{revision external id}.{ext}` since 2.10.0 - nothing a person
wrote - and, for older files, `files/s{id ÷ 1000}/{file id}/{FileName}/v{n}/{file}.{ext}` (1.5.0 -
2.9.0), `files/{file id}/…` (1.4.0) or `{Category}/{SubCategory}/…` before it. `file_details.storage_key`
holds the *path*, never the content, and it is the only record of where a file's bytes are: the
directory tree says nothing about where a file is filed. A backup of the database alone restores
a system in which every download is a broken reference; a backup of the files alone is a pile of
anonymous bytes that nothing can place.

**Both halves, one run, restored as the pair they were taken as.**

> **MySQL is decommissioned** (2026-09-30). Its last dump, taken on the night of the cut-over,
> is kept with the backups as the record of the data before the move; it restores into MySQL only.
> The scripts below dump PostgreSQL.

> **On the `s3` backend** (`FILEMANAGEMENT_STORAGE_BACKEND=s3`, 2.6.0) the second half is the
> bucket on the object store's own server, not the directory: the database is dumped here as
> below, and the bucket is mirrored by a job on that server, after the dump -
> [On the `s3` backend](#on-the-s3-backend--two-servers-one-pair). To be rehearsed with a restore
> before production moves (roadmap 4.7, step 4).

### Order: database first, then files

The service stays up during a backup, so someone may upload a file between the two steps. The order
decides how that upload ends up incomplete — and only one answer is survivable:

| Order | The file uploaded mid-backup | Result |
|---|---|---|
| **Database, then files** | Its row is not in the dump; its bytes are in the archive | **Orphan file — harmless** |
| Files, then database | Its row is in the dump; its bytes are not | **Broken reference — data lost** |

Note that this application has **no orphan sweep**: an orphan file stays on disk until somebody
removes it. That is a tidiness problem, where the other order is a data-loss problem.

### The dump, and one command that silently corrupts it

> **Never pipe a dump through PowerShell.**
> ```powershell
> pg_dump ... | Out-File db.sql   # WRONG - corrupts the dump
> ```
> A PowerShell pipe carries **text**, not bytes: the output is re-encoded, a BOM is prepended and
> line endings become CRLF. On a database full of Persian text the result is a plausible-looking
> file that fails on restore, and you find out on the day you need it. Let `pg_dump` write the file
> itself with `--file=<path>`.

`--format=custom` is the format to take: compressed, restored with `pg_restore`, and readable in
parts (`pg_restore --list` shows its table of contents, which is how the scripts below prove it
complete). `pg_dump` takes one consistent snapshot of the whole database without blocking the
service - it holds nothing heavier than what a `SELECT` holds - so no downtime is needed. The
encoding is the database's own, UTF-8; there is no client character set to get wrong.

`pg_dump` must be of the server's major version or newer: the PostgreSQL 18 client dumps a 17
server, not the other way round. Use the one installed with the server.

### Linux

```bash
# /usr/local/bin/file-management-backup.sh
#!/usr/bin/env bash
# -e stops on error, -u on an unset variable, pipefail on a failure mid-pipe. Without these a
# failed step is skipped in silence and the job still reports success.
set -euo pipefail

APPFILES=/opt/file-management/files
DEST=/backup/file-management
KEEP_DAYS=30
DB_NAME=file_management

stamp=$(date +%F_%H%M%S)
RUN="$DEST/$stamp"
PREV=$(find "$DEST" -mindepth 1 -maxdepth 1 -type d -name '20*' | sort | tail -n 1)

mkdir -p "$RUN"
exec > >(tee -a "$RUN/backup.log") 2>&1
echo "run $stamp — previous: ${PREV:-none}"

# 1) Database first. The password comes from the .pgpass file (chmod 600), never the command
#    line - anything passed as an argument is visible in the host process list. pg_dump writes
#    the file itself, in the custom (compressed) format pg_restore reads.
PGPASSFILE=/opt/file-management/.pgpass pg_dump \
    --host=127.0.0.1 --port=5432 --username=file_management_backup --dbname="$DB_NAME" \
    --format=custom --no-password --file="$RUN/db.dump"

# 2) Files second. --link-dest makes an unchanged file a hardlink to the previous run's copy
#    instead of a second copy of the bytes: the folder is still a complete tree, at the cost of
#    only the day's difference. $RUN and $PREV must be on the same filesystem.
if [ -n "$PREV" ] && [ -d "$PREV/files" ]; then
    rsync -a --delete --link-dest="$PREV/files" "$APPFILES/" "$RUN/files/"
else
    rsync -a --delete "$APPFILES/" "$RUN/files/"
fi

# 3) Prove the dump is complete now, not on the day it is needed: every table in its table of
#    contents has its data, and the whole archive reads to the end (a truncated or damaged one
#    fails here).
tables=$(pg_restore --list "$RUN/db.dump" | grep -c ' TABLE public ')
data=$(pg_restore --list "$RUN/db.dump" | grep -c ' TABLE DATA public ')
if [ "$tables" -lt 20 ] || [ "$data" -ne "$tables" ]; then
    echo "dump is incomplete: $tables table(s), data for $data"; exit 1
fi
pg_restore --file=/dev/null "$RUN/db.dump"

# 4) Rotation — whole run folders.
find "$DEST" -mindepth 1 -maxdepth 1 -type d -name '20*' -mtime +"$KEEP_DAYS" -exec rm -rf {} +

echo "BACKUP OK $stamp — $RUN"
```

```text
# /opt/file-management/.pgpass  - chmod 600, owned by the user the timer runs as
# host:port:database:user:password
127.0.0.1:5432:file_management:file_management_backup:a real password
```

Give the job its own read-only account ([below](#the-backup-account)).

**A systemd timer, not cron.** The timer records the last run's status, sends output to the journal,
`Persistent=true` makes up a run the machine was off for, and `Type=oneshot` prevents two copies
overlapping.

```ini
# /etc/systemd/system/file-management-backup.timer
[Unit]
Description=Daily file-management backup at 01:00

[Timer]
OnCalendar=*-*-* 01:00:00
Persistent=true
RandomizedDelaySec=5m

[Install]
WantedBy=timers.target
```

### Windows

Everything the script needs is in the block at the top: the same database URL and files
directory the service runs with (copy them from `conf\application.properties` or the WinSW
`<env>` block), a backup account and its password, and where the runs go. Nothing else has to
exist beforehand - no `pgpass` file.

```powershell
# D:\MyApp\scripts\backup-file-management.ps1
$ErrorActionPreference = 'Stop'

# ---------------- settings ----------------------------------------------------------------
$PgBin      = 'C:\Program Files\PostgreSQL\18\bin'           # pg_dump.exe / pg_restore.exe of the server's version
$DbUrl      = 'jdbc:postgresql://localhost:5432/file_management?sslmode=disable'   # the service's spring.datasource.url, verbatim
$DbUser     = 'file_management_backup'                       # a read-only account - see below
$DbPassword = 'a real password'
$Backend    = 'filesystem'                                   # 's3' once the files are in the object store - see "On the s3 backend"
$AppFiles   = 'D:\MyApp\file-management\files'               # the service's FILEMANAGEMENT_BASE_DIR
$Dest       = 'D:\Backup\file-management'                    # where every run goes, one folder each
$KeepDays   = 7
# ------------------------------------------------------------------------------------------

# The same URL the service uses, taken apart - so the backup can never quietly point at a
# different database from the one the service writes to.
if ($DbUrl -notmatch '^jdbc:postgresql://([^:/?]+)(?::(\d+))?/([^?]+)') {
    throw "cannot parse DbUrl, expected jdbc:postgresql://host:port/database - $DbUrl"
}
$DbHost = $Matches[1]
$DbPort = if ($Matches[2]) { $Matches[2] } else { '5432' }
$DbName = $Matches[3]

$stamp = Get-Date -Format 'yyyy-MM-dd_HHmmss'
$Run   = "$Dest\$stamp"
New-Item -ItemType Directory -Force -Path $Run | Out-Null
Start-Transcript -Path "$Run\backup.log" | Out-Null

try {
    # 1) Database first. pg_dump writes the file itself (--file): nothing passes through a
    #    PowerShell pipe, which would re-encode it. The password reaches pg_dump through
    #    PGPASSWORD, an environment variable of this process only - never the command line,
    #    which the process list shows.
    $dump = "$Run\db.dump"
    $env:PGPASSWORD = $DbPassword
    try {
        & "$PgBin\pg_dump.exe" --host=$DbHost --port=$DbPort --username=$DbUser --dbname=$DbName `
            --format=custom --no-password --file=$dump
        if ($LASTEXITCODE -ne 0) { throw "pg_dump failed with $LASTEXITCODE" }
    }
    finally {
        Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    }

    # 2) Files second, into this run's own folder - a full copy. On the filesystem backend only:
    #    on s3 the bytes are on the object store's server, copied by its own job after this dump
    #    ("On the s3 backend", below).
    #    /E copies the tree including empty directories. Not /MIR: the destination is new,
    #    so there is nothing to mirror away, and /MIR on a fresh folder only invites a typo
    #    in $Run to delete something else. /MT:8 uses eight threads.
    if ($Backend -eq 'filesystem') {
        robocopy $AppFiles "$Run\files" `
            /E /R:2 /W:5 /MT:8 /NP /NDL /NFL /LOG:"$Run\robocopy.log"
        # robocopy reports 0-7 for success and 8+ for a real failure, so it cannot be tested like
        # an ordinary command. Reset the code or the next check inherits it.
        if ($LASTEXITCODE -ge 8) { throw "robocopy failed with $LASTEXITCODE" }
        $global:LASTEXITCODE = 0
    }

    # 3) Prove the dump is complete now, not on the day it is needed. A dump cut short by a
    #    lost connection or a full disk has the right name and a plausible size. So: every table
    #    in its table of contents must have its data, and the whole archive must read to the end
    #    (pg_restore renders it to a scratch file; a truncated or damaged archive fails here).
    $list = & "$PgBin\pg_restore.exe" --list $dump
    if ($LASTEXITCODE -ne 0) { throw "pg_restore cannot read the table of contents of $dump" }
    $tables = @($list | Select-String -SimpleMatch ' TABLE public ').Count
    $data   = @($list | Select-String -SimpleMatch ' TABLE DATA public ').Count
    if ($tables -lt 20 -or $data -ne $tables) { throw "dump is incomplete - $tables table(s), data for $data" }
    $check = "$Run\db-check.sql"
    & "$PgBin\pg_restore.exe" --file=$check $dump
    if ($LASTEXITCODE -ne 0) { throw "the dump does not read to the end - $dump" }
    Remove-Item $check
    if ((Get-Item $dump).Length -lt 10KB) { throw "dump is implausibly small - $((Get-Item $dump).Length) bytes" }

    # 4) Rotation - whole run folders.
    #    Age comes from the folder NAME, not its timestamp: a directory's LastWriteTime changes
    #    whenever anything inside it does. A name that does not parse is left alone, so nothing
    #    unexpected in this directory is ever deleted - including the run this script is writing.
    $cutoff = (Get-Date).AddDays(-$KeepDays)
    Get-ChildItem $Dest -Directory | Where-Object {
        $parsed = [datetime]::MinValue
        [datetime]::TryParseExact($_.Name, 'yyyy-MM-dd_HHmmss', $null,
            [Globalization.DateTimeStyles]::None, [ref]$parsed) -and $parsed -lt $cutoff
    } | Remove-Item -Recurse -Force

    Write-Output "BACKUP OK $stamp - $Run"
    Stop-Transcript | Out-Null
    exit 0
}
catch {
    Write-Output "BACKUP FAILED: $_"
    Stop-Transcript | Out-Null
    exit 1      # non-zero, so Task Scheduler records it as failed
}
```

Each run produces one folder:

```text
D:\Backup\file-management\2026-09-16_010000\
├── db.dump          the database, one consistent snapshot (pg_dump, custom format)
├── files\           every uploaded file, the tree as it is under FILEMANAGEMENT_BASE_DIR (filesystem backend only)
├── backup.log       everything the script printed, with its start and end times
└── robocopy.log     what was copied (filesystem backend only)
```

**The script holds the database password, so restrict it** to the account the task runs as and
administrators; and give the job its own read-only account rather than the application's:

```powershell
icacls "D:\MyApp\scripts\backup-file-management.ps1" /inheritance:r `
  /grant "Administrators:(R,W)" "SYSTEM:(R)"
```

#### The backup account

Read-only, and not the application's. As a PostgreSQL superuser:

```sql
CREATE ROLE file_management_backup LOGIN PASSWORD 'a long random password';
-- Reads every table, view and sequence, including tables a later migration adds (PostgreSQL 14+).
GRANT pg_read_all_data TO file_management_backup;
-- The database was closed to everyone but its owner (REVOKE CONNECT ... FROM PUBLIC).
GRANT CONNECT ON DATABASE file_management TO file_management_backup;
```

`pg_read_all_data` reads every database on the server; on a server that holds other databases
too, grant this one alone instead - `GRANT USAGE ON SCHEMA public`, `GRANT SELECT ON ALL TABLES IN
SCHEMA public` and `ALL SEQUENCES`, and `ALTER DEFAULT PRIVILEGES FOR ROLE file_management IN
SCHEMA public GRANT SELECT ON TABLES` (and `ON SEQUENCES`) so that tables a migration adds later
are covered. Checked on PostgreSQL 18.4: the dump taken by such an account restored, as the
application's account, into a new database with the same counts, every table owned by the owner,
and every identity continuing where it stood.

Run it once by hand before scheduling it and read `backup.log`; the first run is the one that
finds a wrong path or a refused login, and it should find it while somebody is watching.

> **Save this script as ASCII, or as UTF-8 *with* a BOM.** Windows PowerShell 5.1 assumes the system
> ANSI code page for a `.ps1` with no BOM, so a UTF-8 file saved without one is decoded as
> Windows-1252. An em dash then becomes `â€”`, whose last character `”` **PowerShell accepts as a
> string delimiter** — one em dash inside a double-quoted string ends it early and the rest of the
> file misparses, with errors that point at the end of the file rather than the cause. The script
> above is deliberately pure ASCII.

```powershell
$action = New-ScheduledTaskAction -Execute 'powershell.exe' `
    -Argument '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "D:\MyApp\scripts\backup-file-management.ps1"'
$trigger = New-ScheduledTaskTrigger -Daily -At 01:00
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -ExecutionTimeLimit (New-TimeSpan -Hours 4)

Register-ScheduledTask -TaskName 'File Management Backup' `
    -Action $action -Trigger $trigger -Settings $settings
```

> **A job that fails every night looks exactly like one that succeeds every night** — until the day
> you need it. Add a second task that checks each morning that today's dump exists and is a
> plausible size.

### On the `s3` backend — two servers, one pair

Once the files are in the object store, the two halves of a backup live on **two servers**, and
the job that takes them is two jobs:

| Server | Holds | Backed up by | When |
|---|---|---|---|
| **The application's** (Windows) | the jar, its configuration, **the application's PostgreSQL** | the script above, **without its file step** - `$Backend = 's3'` | 01:00, as now |
| **The object store's** (Linux, Docker) | SeaweedFS: **the bucket's bytes** and **the filer's database** (which object is in which chunk) | `backup-storage.sh` from [deploy/seaweedfs](../deploy/seaweedfs/README.md#backups) | 02:30 |
| **A third place** - a NAS, a backup server; never either of the two above | the dumps and the mirror of the bucket | - | - |

The rule of this section stands - database and bytes, as one pair - and on two servers it is kept
by two facts of this application rather than by a snapshot of both at one instant:

* **A stored file never changes and its key is never reused.** A new version is a new object
  under a new key. So a dump of the database taken at moment X is consistent with **any** copy
  of the bucket that holds every object that existed at X - extra objects are orphans, harmless.
* **The bytes are in the store before their row is committed** (`StorageWriter`): an object a
  dump's row names was already in the bucket when the dump began.

Which gives the two rules the jobs follow:

1. **The bucket is copied after the database dump has finished** - the same order as on the
   filesystem, across two servers. The application's dump starts at 01:00 and takes minutes; the
   store's job starts at 02:30. A dump that ever takes longer than an hour is a reason to look,
   and to move the 02:30 - the Windows script's log says how long each run took. (Stronger, if the
   margin ever worries you: the Windows script starts the store's job itself over SSH once its
   dump has passed its checks - Windows' own OpenSSH client and a key allowed to run that one
   command.)
2. **The copy of the bucket never loses an object a kept dump still names.** A file deleted the
   morning after a dump is still a row in that dump. So the nightly copy only **adds** what is new
   (`rclone copy`); the weekly pass that does carry deletions over **moves** them into a dated
   `deleted/` folder instead of removing them (`rclone sync --backup-dir`), and that folder is
   kept as long as the oldest dump that may be restored - **13 months**, since a monthly dump is
   kept for 12 (below). The cost is what is deleted in a year, kept a year.

Because nothing changes once written, the bucket needs **one mirror, not a copy per night**: each
night copies only that day's new objects, minutes even when the total is terabytes.

**For now, without a third place**: the store's host can back itself up onto its own backup disk
with nothing but Docker - `weed backup`, from the image it already runs, copies every volume
incrementally and consistently while SeaweedFS runs, after the filer's dump, at the same 02:30
([deploy/seaweedfs, "For now: on this host"](../deploy/seaweedfs/README.md#for-now-on-this-host-with-nothing-but-docker-weed-backup)).
It keeps one copy of each volume, so a deleted object is in it for as long as versioning keeps it -
30 days: the application's dumps restorable with it are those of the last 30 days, not 13 months.
And on the same host it does not survive losing the host; it is the step before the `rclone` job,
not instead of it.

**On the Windows script** (above), one setting changes at the switch: `$Backend = 's3'` - the
dump is taken as before and the file step is skipped.

(On a Linux application server, the same: step 2's `rsync` only while the backend is
`filesystem`.)

**`FILEMANAGEMENT_BASE_DIR` after the switch.** It stays, read-only, for the rollback weeks
(roadmap 4.4) - the way back is the copy tool run the other way. Keep the last filesystem backup
taken before the switch until those weeks are over; nothing is added to the directory after it,
so there is nothing new to back up.

**Retention, both servers together:**

| What | Daily | Weekly | Monthly |
|---|---|---|---|
| The application's dump (Windows) | 7, local | 12, NAS | 12, off-site |
| The filer's dump (store's host) | 30, on the backup place | - | with the application's monthly, off-site |
| The bucket | one mirror, updated nightly | - | the mirror copied off-site monthly |
| Deleted objects (`deleted/`) | kept 13 months - longer than the oldest dump | | |

**Restoring on `s3`** - the database to the moment chosen, the store from its mirror:

1. **Stop the application.**
2. **The database**: as in [Restoring](#restoring), step 2 - unchanged.
3. **The store**, by what was lost:
   * *The whole store host*: a new host with deploy/seaweedfs, the bucket created with versioning
     and the lifecycle rule as at the first start, then the mirror copied in - the main mirror
     **and every `deleted/` folder** (objects the restored dump may still name; the rest are
     orphans): [the README, "Restoring the store"](../deploy/seaweedfs/README.md#restoring-the-store).
   * *Only the filer's database* (the volumes intact): its dump restored, then the mirror copied
     in, which adds only the objects written after that dump.
4. **Check that every row has its object** - the one check that matters, below.
5. **Start**, and download a few files, old and new.

**Every row has its object.** On the store's host (Linux), with the application's keys exported
from its database and copied across - `psql` on the application's server:

```powershell
& "C:\Program Files\PostgreSQL\18\bin\psql.exe" --host=localhost --username=file_management `
    --dbname=file_management --tuples-only --no-align `
    --command="SELECT storage_key FROM file_details ORDER BY 1" --output=db-keys.txt
```

```bash
# on the store's host; prefix the keys if FILEMANAGEMENT_S3_PREFIX is set
rclone lsf -R --files-only store:file-management-prod | sort > bucket-keys.txt
tr -d '\r' < db-keys.txt | sort > db-keys.sorted
comm -23 db-keys.sorted bucket-keys.txt > missing.txt
wc -l < missing.txt        # must be 0: a row whose bytes are not in the bucket
```

Keys in the bucket and not in the database are the harmless orphans. The copy tool of roadmap 4.4
will do this check, with sizes and checksums, as its *verify*; until then, this is it.

**The monthly drill on `s3`**: the same as [below](#the-monthly-drill), into a throwaway SeaweedFS
(a compose project of its own, on other ports) and a scratch database: a dump from last week, the
mirror copied in, the check above at zero, one file downloaded through a scratch application.
Write down how long the copy-in took - with terabytes it is the recovery time, and it is hours.

### Off this machine

> **A backup on the same disk is not a backup.** A failed disk takes the data and the backup
> together, and ransomware encrypts the destination drive first.

| Cycle | Copies | Where |
|---|---|---|
| Daily run folders | 30 on Linux (hardlinks), 7 on Windows (full copies) | Local backup disk |
| Weekly — move one run folder | 12 | NAS or a second server |
| Monthly — move one run folder | 12 | Off-site |

Back up the **environment file** too (`/etc/file-management.env`, or the WinSW `<env>` block),
separately and encrypted. It holds the database password; putting it in the same archive that goes
off-site means anyone who obtains that archive owns the live system.

---

## Restoring

Take the dump and the file archive **from the same run**. If you are restoring because something
broke, copy the current state aside first — a broken system sometimes holds data the backup does not.

1. **Stop the service.** A running application keeps writing, and Flyway may apply a migration
   mid-restore.

2. **Restore the database.** Recreating it is the reliable way - a restore over a live schema leaves
   whatever the dump does not mention. As a PostgreSQL superuser, with the service stopped (a
   database with a connection open cannot be dropped):
   ```sql
   DROP DATABASE file_management;
   CREATE DATABASE file_management OWNER file_management TEMPLATE template0
       ENCODING 'UTF8' LOCALE_PROVIDER icu ICU_LOCALE 'und';
   REVOKE CONNECT, TEMPORARY ON DATABASE file_management FROM PUBLIC;
   GRANT CONNECT ON DATABASE file_management TO file_management_backup;
   ```
   Then restore **as the application's own account**, with `--no-owner`: every table then belongs
   to that account, which is what Flyway needs to run the next migration on it.
   ```powershell
   $env:PGPASSWORD = 'the file_management password'
   & "C:\Program Files\PostgreSQL\18\bin\pg_restore.exe" --host=localhost --port=5432 `
       --username=file_management --dbname=file_management `
       --no-owner --no-privileges --exit-on-error `
       "D:\Backup\file-management\2026-09-27_010000\db.dump"
   Remove-Item Env:PGPASSWORD
   ```
   ```bash
   PGPASSWORD='the file_management password' pg_restore --host=127.0.0.1 --username=file_management \
       --dbname=file_management --no-owner --no-privileges --exit-on-error \
       /backup/file-management/2026-09-27_010007/db.dump
   ```
   A `db.sql` from before the cut-over is a MySQL dump, and restores into MySQL only:
   `mysql -u root -p --default-character-set=utf8mb4 file_management < db.sql`, into a database
   recreated `CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci`.

3. **Restore the files** to whatever `FILEMANAGEMENT_BASE_DIR` points at.
   ```bash
   rsync -a --delete /backup/file-management/2026-09-11_010007/files/ /opt/file-management/files/
   chown -R filemgmt:filemgmt /opt/file-management/files
   ```
   ```powershell
   robocopy "D:\Backup\file-management\2026-09-11_010007\files" `
            "D:\MyApp\file-management\files" /MIR
   ```

4. **Start, and watch it come up.** `ddl-auto=validate` means a successful boot is itself proof that
   every entity matches the restored schema. A `Migration checksum mismatch` here means the dump and
   the JAR are from different versions — restore the matching pair rather than editing
   `flyway_schema_history`.

5. **Verify.** A restore nobody checked is a guess.

### Verifying a restore

```sql
SELECT 'file_info', COUNT(*) FROM file_info
UNION ALL SELECT 'file_details', COUNT(*) FROM file_details
UNION ALL SELECT 'folder',       COUNT(*) FROM folder
UNION ALL SELECT 'app_user',     COUNT(*) FROM app_user;   -- `user` for a jar older than 1.7.0

SELECT version, description, success
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 3;   -- 3.0 on PostgreSQL
```

Then check that every stored version has its file. `storage_key` is the path under
`FILEMANAGEMENT_BASE_DIR`, exactly as written - it is the only record of where the bytes are:

```sql
SELECT id, storage_key FROM file_details ORDER BY id;
```

**Rows with no file must be zero.** Files with no row are the harmless orphans from the order table
above.

Finally, sign in and download one file through the interface: it is the only check that exercises
row, path, bytes, permissions and service together.

### The monthly drill

Most organisations that lose data had backups. What they did not have was evidence those backups
could be restored. Once a month, half an hour:

1. Take a run folder from **last week**, not the newest — this tests rotation too.
2. Restore it into a scratch database.
3. Run the count queries above and compare them with that day's figures.
4. Spot-check a few paths against the file archive of the same date.
5. Drop the scratch database, and **write down the date, which backup, how long it took, and what
   was wrong**. That duration is your real recovery time, and the drill is the only way to know it.

---

## Local password policy, SHA-256 integrity scrubber, and file check-out locks

### Local password policy (roadmap 13.14)

Applies to local accounts (`login_type` `0` or `1`); Active Directory-only accounts (`login_type = 2`) follow the domain policy.

| Variable | Default | Meaning |
|---|---|---|
| `FILEMANAGEMENT_AUTH_PASSWORD_POLICY_ENABLED` | `true` | Enforce password policy on local account creation and password changes |
| `FILEMANAGEMENT_AUTH_PASSWORD_MIN_LENGTH` | `12` | Minimum password length (1–128) |
| `FILEMANAGEMENT_AUTH_PASSWORD_HISTORY_SIZE` | `5` | Number of previous passwords remembered in `user_password_history` and blocked from reuse (`0` disables history) |
| `FILEMANAGEMENT_AUTH_PASSWORD_REJECT_USERNAME` | `true` | Refuse passwords containing the account's username (case-insensitive) |
| `FILEMANAGEMENT_AUTH_PASSWORD_REJECT_COMMON` | `true` | Refuse common/trivial passwords (offline built-in list, single-character repetitions, straight runs) |

Administrators can flag **must change password on next sign-in** when creating an account or resetting its password; signed-in local users are redirected to `/account/change-password` until they set a compliant new password.

### Periodic SHA-256 integrity verification (roadmap 13.2)

Streams stored revisions through `BlobStore` (filesystem or S3) and verifies each blob's SHA-256 against `file_details.checksum_sha256`, recording runs in `storage_integrity_run` and defects (`MISSING`, `MISMATCH`, `READ_ERROR`) in `storage_integrity_finding`. Results and an on-demand trigger (`RUN_INTEGRITY_CHECK` or `ADMIN`) appear on `/reports/integrity`.

| Variable | Default | Meaning |
|---|---|---|
| `FILEMANAGEMENT_STORAGE_INTEGRITY_CHECK_ENABLED` | **`false`** | Scheduled background scrubber is **off by default** so background storage I/O starts only when explicitly opted in |
| `FILEMANAGEMENT_STORAGE_INTEGRITY_CHECK_CRON` | `0 0 2 * * *` | Cron schedule in `FILEMANAGEMENT_TIME_ZONE` |
| `FILEMANAGEMENT_STORAGE_INTEGRITY_CHECK_BATCH_SIZE` | `100` | Revisions read per batch (1–1000) |
| `FILEMANAGEMENT_STORAGE_INTEGRITY_CHECK_MAX_BATCHES_PER_RUN` | `50` | Maximum batches per scheduled run; resumes from `last_file_details_id` and wraps back to `0` at end |

### File check-out / check-in locks (roadmap 13.4)

Exclusive edit locks (`CHECK_OUT_FILE`, granted to `USER` and `ADMIN`) block conflicting writes, moves, metadata edits, and deletes (HTTP `409 Conflict`) while leaving downloads and previews open. Every lock carries an expiry so an abandoned lock (e.g., a user on leave) automatically releases both lazily on the next access and via a background sweeper (`FILE_LOCK_EXPIRED`). Holders of `FORCE_UNLOCK_FILE` or `ADMIN` can break an active lock early with an audit reason (`FILE_FORCE_UNLOCKED`).

| Variable | Default | Meaning |
|---|---|---|
| `FILEMANAGEMENT_LOCKS_DEFAULT_HOURS` | `24` | Default check-out duration in hours when none is specified |
| `FILEMANAGEMENT_LOCKS_MAX_HOURS` | `168` | Maximum allowed check-out or extension duration in hours (7 days) |
| `FILEMANAGEMENT_LOCKS_SWEEP_EVERY_MINUTES` | `15` | Background sweep interval for clearing expired locks |

### WebDAV network drive (`/dav/**`, roadmap 13.19)

Exposes the DMS folder tree as an RFC 4918 Class 2 WebDAV drive so Windows Explorer (*Map network drive* → `https://<host>/dav/`) and Microsoft Office can browse, open, edit, and save files directly — with every save creating a new DMS version (never overwriting), every delete moving to the Recycle Bin, every `LOCK`/`UNLOCK` backed by `FileLockService` (13.4), and Microsoft Office temp/lock files (`~$*`, `~WRL*.tmp`, etc.) isolated in a per-user private scratch area under `upload-temp-dir/webdav-scratch/`.

| Variable | Default | Meaning |
|---|---|---|
| `FILEMANAGEMENT_WEBDAV_ENABLED` | `true` | Enable or disable `/dav/**` (returns `404` when `false`) |
| `FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS` | **`false`** | **Set `true` in production.** Refuses plain-HTTP requests with `403`; honours TLS terminated at a reverse proxy via `X-Forwarded-Proto: https`. HTTP Basic sends the password with every request, so over plain HTTP anyone on the path reads it |
| `FILEMANAGEMENT_WEBDAV_MAX_LISTING` | `5000` | Maximum items returned by a single `PROPFIND Depth: 1`; appends `_MORE_ITEMS_TRUNCATED.txt` if capped |
| `FILEMANAGEMENT_WEBDAV_SCRATCH_RETENTION_HOURS` | `24` | Retention window before abandoned Office/OS scratch files are swept hourly |
| `FILEMANAGEMENT_WEBDAV_SCRATCH_QUOTA` | `5GB` | The most one user's Office/OS temporary files may hold together, on the upload directory's disk |
| `FILEMANAGEMENT_WEBDAV_DEFAULT_LOCK_SECONDS` | `3600` | Default RFC 4918 `LOCK` timeout in seconds when the client omits a `Timeout` header |

**Windows client notes (GPO / IT administration):**

* **HTTPS is mandatory** for Windows' built-in `WebClient` service (Microsoft blocks HTTP Basic over plain HTTP by default). Publish `/dav/` through your HTTPS reverse proxy with a certificate trusted by Windows machines (e.g., your internal CA).
* **Ensure the `WebClient` service is running** on Windows workstations (`services.msc` → `WebClient` → Automatic / Started).
* **Files larger than 50 MB on Windows Explorer:** Windows `WebClient` defaults to a 50 MB download/upload cap. Raise it via Group Policy or Registry:
  `HKLM\SYSTEM\CurrentControlSet\Services\WebClient\Parameters\FileSizeLimitInBytes` (DWORD, e.g., `0xffffffff` for 4 GB), then restart `WebClient`.
* **Slow first open in Explorer:** Uncheck *Automatically detect settings* in Windows *Internet Options → Connections → LAN settings* (Windows probes WPAD before each WebDAV call if left enabled).
* **Reverse proxy forwarding:** Forward all RFC 4918 verbs (`OPTIONS`, `PROPFIND`, `PROPPATCH`, `MKCOL`, `COPY`, `MOVE`, `LOCK`, `UNLOCK`, `GET`, `HEAD`, `PUT`, `DELETE`), the `Destination`, `Depth`, `Overwrite`, `Lock-Token`, `Timeout`, `If`, and `X-Forwarded-Proto` headers, and match the proxy's body size limit to `FILEMANAGEMENT_UPLOAD_MAX_FILE_SIZE`.
* **Access control:** Only accounts with `WEBDAV_ACCESS` (permission group *وب‌داو (درایو شبکه)*) or `ADMIN` can connect; `USER` does **not** hold it by default. Users with access see a ready-to-copy drive URL and setup instructions on their profile page.

For full end-user instructions (Windows Explorer, Microsoft Office, macOS, Linux), reverse proxy examples (Nginx, Caddy, IIS), and troubleshooting, see [docs/webdav.md](webdav.md).

---

## When it will not start

| Symptom | Cause |
|---|---|
| `Port 8122 was already in use` | A previous instance is still running — usually the result of starting the JAR by hand and then starting the service |
| `Migration checksum mismatch` | The JAR's migrations disagree with `flyway_schema_history`; the JAR and the database are from different versions |
| `Schema-validation: missing table/column` | `ddl-auto=validate` doing its job: the JAR is older than the database, or a migration did not run |
| Service starts then stops immediately, no application log | Almost always the working directory: it cannot create the log directory. Check `WorkingDirectory` / `<workingdirectory>` |
| Starts, but every upload fails | `FILEMANAGEMENT_BASE_DIR` does not exist, is not writable, or does not end with a separator |
| Uploads over ~20 MB rejected | `spring.servlet.multipart.max-file-size` — 20 MB by default |
| Every non-administrator sees an empty tree | `filemanagement.folder-access.enabled=true` with no grants made yet |
| Cannot sign in as `Admin` on a fresh install | The generated password was printed once at WARN on first boot; search `app_log.log` for "random password was generated" |
| Persian text renders as `????` | MySQL: the connection or the dump negotiated `latin1` - check `--default-character-set=utf8mb4` and the database collation. PostgreSQL: the database is not `UTF8`, which the first migration refuses; check `SHOW server_encoding` |
| `An error occurred while setting up the SSL connection`, and with `sslmode=disable` `Protocol error. Session setup failed` | **The URL's port is not PostgreSQL's.** Both are the driver meeting another protocol on that port - typically MySQL's `3306`, left in the URL when only `jdbc:mysql` was changed to `jdbc:postgresql`. It happened on the night of the cut-over. Take host, port and database from the URL the copy used, and check which process listens: `Get-NetTCPConnection -LocalPort 5432 -State Listen` |
| `password authentication failed for user` | The password in the configuration. In a `.properties` file a backslash is an escape character: a `\` in the password is written `\\` |
| `no pg_hba.conf entry for host ...` | PostgreSQL on another host, with no line in `pg_hba.conf` for the application host, database and account - [Creating the database and its account](#creating-the-database-and-its-account) |
| `permission denied for database` / `database ... does not exist` | The database name in the URL; or `REVOKE CONNECT ... FROM PUBLIC` run on a database the account does not own |
| `this database's LC_CTYPE (...) folds ASCII only` | The first migration refusing a database created with the `C` locale. Recreate it as [Creating the database and its account](#creating-the-database-and-its-account) says |

### Emergency recovery: restoring an administrator account

The application serialises role changes and account disables on the fixed `ADMIN` role row so normal operation can never remove the last enabled administrator (issue 192). If an installation is ever left without an enabled administrator due to direct database edits or a broken import, restore one directly in PostgreSQL (replace `'Admin'` with the target account's `username`):

```sql
UPDATE app_user
SET enabled = 1
WHERE upper(username) = upper('Admin');

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM app_user u, role r
WHERE upper(u.username) = upper('Admin')
  AND upper(r.role_name) = 'ADMIN'
ON CONFLICT DO NOTHING;
```

---

## Related

- [arch.md](arch.md) — how the application is built, and what the configuration keys do
- [document-control.md](document-control.md) — Document Control («کنترل و گردش اسناد»), configurable document types, standalone Word (`.docx`) templates, workflows, and configuration
- [monitoring.md](monitoring.md) — what the application watches about itself, its alerts, and its metrics for Prometheus
- [webdav.md](webdav.md) — WebDAV network-drive end-user, Windows GPO, and reverse-proxy guide
- [issues.md](issues.md) — known defects, including [45](issues.md) (`base-dir` concatenation)
- [roadmap.md](roadmap.md) — where this is going; Phase 3 replaces MySQL with PostgreSQL and Phase 4
  moves file storage to S3, both of which change this document
- [AGENTS.md](../AGENTS.md) — the working agreement, including the commands
