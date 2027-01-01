# File Management Backup and Restore

One backup is one **recovery set**. `db.dump` captures the PostgreSQL metadata (`file_info`, `file_details`, folders, permissions, audit history), and `files.tar` captures the matching file bytes. Optional `logs.tar` and deployment configuration files belong to the same set. Restore the database and the files **together**: a dump without its files leaves broken `storage_key` references, and files without that dump leave unreferenced objects on disk or in S3.

On the backup disk a set is a directory. **Off the host it is one object**: archive the completed set directory into a single `SET-ID.tar`, verify its uploaded size, and write `SET-ID.tar.sha256` last so no file archive can reach the backup bucket without its dump (or vice versa):

```text
DEST/SET-ID/                          s3://BACKUP_BUCKET/BACKUP_PREFIX/
  db.dump                               SET-ID.tar          <- the completed set directory
  files.tar                             SET-ID.tar.sha256   <- "<sha256>  SET-ID.tar", written last
  logs.tar            (optional)
  source.txt
  compose.yaml, .env  (when selected)
  SHA256SUMS          (every file above)
```

PostgreSQL keeps the schema and the `storage_key` / `checksum_sha256` columns for every file revision. The file bytes live either on the application host's disk (`FILEMANAGEMENT_STORAGE_BACKEND=filesystem`, under `FILEMANAGEMENT_BASE_DIR`) or in an S3-compatible bucket (`FILEMANAGEMENT_STORAGE_BACKEND=s3`, such as [deploy/seaweedfs](../deploy/seaweedfs/README.md)).

[Topology & rules](#topology) · [Prepare once](#prepare) · [Linux disk](#linux-disk) · [Windows disk](#windows-disk) · [S3 storage](#s3-storage) · [Off-host S3 upload](#off-host-s3) · [Restore](#restore) · [Retention & drills](#retention) · [Debug a run](#debug)

<a id="topology"></a>

## 1. Pick the case that matches this site

| Scenario | Storage backend | Host OS | Section |
|---|---|---|---|
| Database + files on Linux disk (Docker or native service) | `filesystem` | Linux | [§3 — Linux disk](#linux-disk) |
| Database + files on Windows disk (Docker Desktop or WinSW service) | `filesystem` | Windows | [§4 — Windows disk](#windows-disk) |
| Database + files in an S3 bucket (SeaweedFS, MinIO, Ceph RGW, AWS S3) | `s3` | Linux or Windows | [§5 — S3 storage](#s3-storage) |

In every scenario, PostgreSQL may run either in Docker ([deploy/db](../deploy/db/compose.yaml), container `file-management-db`) or as a native service, on the same host or on a dedicated database host.

These rules apply to every case:

- **Leave PostgreSQL running.** Copying `/var/lib/postgresql` or the database container's volume while PostgreSQL is running does **not** produce a consistent backup. Always use `pg_dump -Fc --file=...`.
- **On Windows PowerShell 5.1, never pipe `pg_dump` through `>`.** PowerShell re-encodes stdout and corrupts binary custom dumps. Always pass `--file=...`.
- **Match the major version.** Client tools (`pg_dump`, `pg_restore`, `psql`, `createdb`) must be PostgreSQL **18** to match `postgres:18.7`.
- **Stage in `.partial` and rename atomically.** Write all files into `DEST/SET-ID.partial/`. Rename to `DEST/SET-ID/` only after `pg_restore --list`, `tar -tf`, and `SHA256SUMS` verification succeed.
- **Coordinate a quiet window for live backups.** When backing up a running container or S3 bucket without stopping the application, `pg_dump` and file capture happen at slightly different times: a file uploaded after `pg_dump` is harmless (unreferenced), but a file deleted or purged between `pg_dump` and file capture will be missing from `files.tar`. Schedule backups outside active uploads and before the nightly recycle-bin purge (`FILEMANAGEMENT_TRASH_PURGE_CRON`, default `03:30`).
- **Protect the application master encryption key separately.** Always back up `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY` in your host secrets vault — even when the S3-compatible API (`/s3/**`) is disabled. It encrypts secrets stored across the database (`s3_key`, `webhook`, `folder_webhook`, `user_notification_webhook`, and `otp_setting`; see `SecretResealer`), so without the right key generation those settings cannot be decrypted after a restore. Retain previous key generations alongside older backup sets during key rotation, and avoid bundling live secrets with the backup set unless the destination is encrypted and access-controlled.

<a id="prepare"></a>

## 2. Prepare once

### Confirm paths and database identity

For a Docker deployment ([deploy/app](../deploy/app/compose.yaml)), verify the container's mounts:

```bash
docker inspect --format '{{json .Mounts}}' file-management-app
```

Confirm you are connected to the intended database and check the latest Flyway migration:

```sql
SELECT current_database(), current_user, inet_server_addr(), inet_server_port(), version();
SELECT version, description FROM flyway_schema_history
WHERE success ORDER BY installed_rank DESC LIMIT 1;
```

### Create a dedicated read-only backup role

Create a login role used only by `pg_dump` (replace `file_management` in `ALTER DEFAULT PRIVILEGES` with the actual schema owner if different). Set its password interactively with `\password filemgmt_backup`, never inline in a script:

```sql
CREATE ROLE filemgmt_backup LOGIN;
GRANT CONNECT ON DATABASE file_management TO filemgmt_backup;
GRANT USAGE ON SCHEMA public TO filemgmt_backup;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO filemgmt_backup;
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO filemgmt_backup;
ALTER DEFAULT PRIVILEGES FOR ROLE file_management IN SCHEMA public
    GRANT SELECT ON TABLES TO filemgmt_backup;
ALTER DEFAULT PRIVILEGES FOR ROLE file_management IN SCHEMA public
    GRANT SELECT ON SEQUENCES TO filemgmt_backup;
```

Verify the role by taking a test dump and listing its contents:

```bash
pg_dump -w -h 127.0.0.1 -p 5432 -U filemgmt_backup -d file_management -Fc --file=/tmp/role-check.dump
pg_restore --list /tmp/role-check.dump > /dev/null
rm /tmp/role-check.dump
```

### Store credentials in a `pgpass` file

Never pass `PGPASSWORD` on a command line. Put one line per host in a libpq password file (`hostname:port:database:username:password`):

```text
127.0.0.1:5432:file_management:filemgmt_backup:the-password
```

- **Linux:** save as `/etc/filemgmt-backup.pgpass` and run `chmod 0600 /etc/filemgmt-backup.pgpass`.
- **Windows:** save as `D:\MyApp\secrets\pgpass.conf` and restrict NTFS ACLs to the backup task account and administrators.

Point `PGPASSFILE` at that file in every backup command.

### Destination disk

Place `DEST` on a dedicated disk or mount outside `FILEMANAGEMENT_BASE_DIR` and `POSTGRES_DATA_DIR`. On Linux, verify the mount with `findmnt /backup` and `df -h /backup`. On Windows, use a local drive or UNC path (never a drive letter mapped in an interactive session, which Task Scheduler cannot see).

<a id="linux-disk"></a>

## 3. Database + files on Linux disk

Use this procedure when `FILEMANAGEMENT_STORAGE_BACKEND=filesystem` and the application runs on Linux (either in Docker via [deploy/app](../deploy/app/compose.yaml) or as a native systemd service).

### Run a backup set (Linux)

```bash
#!/usr/bin/env bash
set -euo pipefail

# --- Configuration ---
DEST="/backup/file-management"
PGHOST="127.0.0.1"
PGPORT="5432"
PGDATABASE="file_management"
PGUSER="filemgmt_backup"
export PGPASSFILE="/etc/filemgmt-backup.pgpass"

# Choose ONE mode:
#   Docker app: set APP_CONTAINER="file-management-app" (reads mounts inside the container)
#   Native app: leave APP_CONTAINER="" and set FILES_DIR / LOGS_DIR to host paths
APP_CONTAINER="file-management-app"
FILES_DIR="/opt/file-management/files"
LOGS_DIR="/opt/file-management/logs"

SET_ID="$(date -u +%Y%m%dT%H%M%SZ)"
STAGE="${DEST}/${SET_ID}.partial"
FINAL="${DEST}/${SET_ID}"

mkdir -p "$STAGE"
chmod 0750 "$STAGE"

# 1. Record source metadata
psql -X -w -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE" -Atc \
  "SELECT 'db=' || current_database() || ' version=' || version();" > "${STAGE}/source.txt"
psql -X -w -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE" -Atc \
  "SELECT 'flyway=' || version || ' (' || description || ')' FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1;" \
  >> "${STAGE}/source.txt"

# 2. Dump PostgreSQL (custom format, compressed)
pg_dump -w -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE" \
  -Fc --file="${STAGE}/db.dump"

# 3. Archive files (and optionally logs)
if [[ -n "$APP_CONTAINER" ]]; then
  docker exec "$APP_CONTAINER" tar -cf - -C "$FILES_DIR" . > "${STAGE}/files.tar"
  docker exec "$APP_CONTAINER" tar -cf - -C "$LOGS_DIR" . > "${STAGE}/logs.tar"
else
  # For a native service, stop the service before step 2 if a strict maintenance window is preferred.
  tar -cf "${STAGE}/files.tar" -C "$FILES_DIR" .
  tar -cf "${STAGE}/logs.tar" -C "$LOGS_DIR" .
fi

# 4. Verify archives and write manifest
pg_restore --list "${STAGE}/db.dump" > /dev/null
tar -tf "${STAGE}/files.tar" > /dev/null
tar -tf "${STAGE}/logs.tar" > /dev/null

(
  cd "$STAGE"
  sha256sum db.dump files.tar logs.tar source.txt > SHA256SUMS
  sha256sum --check SHA256SUMS
)

# 5. Promote staged directory to a completed set
mv "$STAGE" "$FINAL"
echo "Local set: ${FINAL}"
```

### Scheduling on Linux (systemd)

Install the script as `/usr/local/sbin/filemgmt-backup` (`chmod 0750`) and run it via a systemd service and timer:

- Add `RequiresMountsFor=/backup` and `AssertPathIsMountPoint=/backup` to the `.service` unit so an unmounted backup disk fails immediately instead of filling the root filesystem.
- Add `After=docker.service` when backing up a Docker container.
- Schedule the `.timer` nightly outside peak hours and before `FILEMANAGEMENT_TRASH_PURGE_CRON` (for example, `01:00`).

<a id="windows-disk"></a>

## 4. Database + files on Windows disk

Use this procedure when `FILEMANAGEMENT_STORAGE_BACKEND=filesystem` and the application runs on Windows (either as a WinSW service or via Docker Desktop).

### Run a backup set (PowerShell 5.1)

```powershell
$ErrorActionPreference = 'Stop'

# --- Configuration ---
$Dest        = 'E:\Backup\file-management'
$PgBin       = 'C:\Program Files\PostgreSQL\18\bin'
$PgHost      = '127.0.0.1'
$PgPort      = '5432'
$PgDatabase  = 'file_management'
$PgUser      = 'filemgmt_backup'
$env:PGPASSFILE = 'D:\MyApp\secrets\pgpass.conf'

# Native paths (used when $AppContainer is empty)
$AppService  = '' # e.g. 'FileManagement' to stop/start a WinSW service during backup
$FilesDir    = 'D:\MyApp\file-management\files'
$LogsDir     = 'D:\MyApp\file-management\logs'

# Docker Desktop container name (leave empty for a native Windows service)
$AppContainer = '' # e.g. 'file-management-app'

$SetId = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
$Stage = Join-Path $Dest "$SetId.partial"
$Final = Join-Path $Dest $SetId

$null = New-Item -ItemType Directory -Path $Stage -Force

$serviceStopped = $false
try {
    if ($AppService) {
        Stop-Service -Name $AppService -Force
        $serviceStopped = $true
    }

    # 1. Record source metadata
    & "$PgBin\psql.exe" -X -w -h $PgHost -p $PgPort -U $PgUser -d $PgDatabase -Atc `
        "SELECT 'db=' || current_database() || ' version=' || version();" |
        Out-File -FilePath (Join-Path $Stage 'source.txt') -Encoding utf8

    # 2. Dump PostgreSQL using --file (NEVER pipe binary pg_dump output in PowerShell 5.1)
    & "$PgBin\pg_dump.exe" -w -h $PgHost -p $PgPort -U $PgUser -d $PgDatabase `
        -Fc --file=(Join-Path $Stage 'db.dump')
    if ($LASTEXITCODE -ne 0) { throw 'pg_dump failed' }

    # 3. Archive files and logs
    $filesTar = Join-Path $Stage 'files.tar'
    $logsTar  = Join-Path $Stage 'logs.tar'

    if ($AppContainer) {
        # Copy binary stdout directly to disk via .NET Process stream
        foreach ($pair in @(
            @{ ContainerPath = '/opt/file-management/files'; OutFile = $filesTar },
            @{ ContainerPath = '/opt/file-management/logs';  OutFile = $logsTar  }
        )) {
            $psi = New-Object System.Diagnostics.ProcessStartInfo
            $psi.FileName = 'docker'
            $psi.Arguments = "exec $AppContainer tar -cf - -C $($pair.ContainerPath) ."
            $psi.RedirectStandardOutput = $true
            $psi.UseShellExecute = $false
            $proc = [System.Diagnostics.Process]::Start($psi)
            $fs = [System.IO.File]::Create($pair.OutFile)
            try { $proc.StandardOutput.BaseStream.CopyTo($fs) } finally { $fs.Dispose() }
            $proc.WaitForExit()
            if ($proc.ExitCode -ne 0) { throw "docker tar failed for $($pair.ContainerPath)" }
        }
    } else {
        & tar.exe -cf $filesTar -C $FilesDir .
        if ($LASTEXITCODE -ne 0) { throw 'tar failed for files' }
        & tar.exe -cf $logsTar -C $LogsDir .
        if ($LASTEXITCODE -ne 0) { throw 'tar failed for logs' }
    }
} finally {
    if ($serviceStopped) {
        Start-Service -Name $AppService
    }
}

# 4. Verify archives and write SHA256SUMS
& "$PgBin\pg_restore.exe" --list (Join-Path $Stage 'db.dump') | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'pg_restore --list failed' }

foreach ($name in 'files.tar', 'logs.tar') {
    & tar.exe -tf (Join-Path $Stage $name) | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "tar -tf failed for $name" }
}

$manifest = foreach ($name in 'db.dump', 'files.tar', 'logs.tar', 'source.txt') {
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $Stage $name)).Hash.ToLowerInvariant()
    "$hash  $name"
}
[System.IO.File]::WriteAllLines((Join-Path $Stage 'SHA256SUMS'), $manifest, [System.Text.UTF8Encoding]::new($false))

# 5. Promote staged directory to a completed set
Rename-Item -LiteralPath $Stage -NewName $SetId
Write-Output "Local set: $Final"
```

### Scheduling on Windows (Task Scheduler)

Register a scheduled task under a dedicated account with **Run whether user is logged on or not**:

| Tab | Setting |
|---|---|
| Triggers | Daily at the agreed quiet window (for example, `01:00`). |
| Actions | Program: `C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe`<br>Arguments: `-NoProfile -NonInteractive -File "D:\MyApp\scripts\filemgmt-backup.ps1"` |
| Settings | **Do not start a new instance.** Set execution timeout longer than a measured run. |

<a id="s3-storage"></a>

## 5. Database + files in S3 storage (`FILEMANAGEMENT_STORAGE_BACKEND=s3`)

When `FILEMANAGEMENT_STORAGE_BACKEND=s3` is enabled, all file bytes live in the configured S3 bucket (`FILEMANAGEMENT_S3_BUCKET`, under optional `FILEMANAGEMENT_S3_PREFIX`) using the exact same `storage_key` paths as the filesystem backend. Only application logs remain on the application host.

### Configure a dedicated read-only AWS CLI profile

Create a read-only S3 key with `s3:ListBucket` and `s3:GetObject` scoped to the application bucket/prefix — **never** reuse the application's read/write key for backups:

```bash
aws configure --profile filemgmt-s3-read
# Required for SeaweedFS, MinIO, and Ceph RGW (path-style URLs):
aws configure set s3.addressing_style path --profile filemgmt-s3-read
```

### Capture the bucket into `files.tar`

Replace step 3 of [§3](#linux-disk) or [§4](#windows-disk) with `aws s3 sync` into a temporary folder inside `$STAGE`, archive it as `files.tar`, and remove the temporary folder:

```bash
S3_SOURCE_URI="s3://file-management-prod/"   # include FILEMANAGEMENT_S3_PREFIX if set
S3_SOURCE_ENDPOINT="http://storage-host:8333" # omit for AWS S3

mkdir -p "${STAGE}/.s3-files"
aws --profile filemgmt-s3-read \
  --endpoint-url "$S3_SOURCE_ENDPOINT" \
  s3 sync "$S3_SOURCE_URI" "${STAGE}/.s3-files" --only-show-errors

tar -cf "${STAGE}/files.tar" -C "${STAGE}/.s3-files" .
rm -rf "${STAGE}/.s3-files"
```

The resulting recovery set (`db.dump`, `files.tar`, `logs.tar`, `source.txt`, `SHA256SUMS`) has the **exact same layout** as a filesystem backup, and every restore step in [§7](#restore) applies unchanged.

### Important notes for S3 storage

- **Never overlap prefixes.** If you also upload completed recovery sets to an S3 backup bucket ([§6](#off-host-s3)), the backup prefix must never overlap the application's storage bucket/prefix. Keep recovery sets isolated from live application objects so restore/sync tools and journal cleanups cannot interfere with one another. (Note: `StorageSweeper` only settles unfinished writes recorded in the `file_storage_write` write journal — it does not scan the bucket for arbitrary unreferenced objects.)
- **SeaweedFS metadata (`filer-db`).** If you run [deploy/seaweedfs](../deploy/seaweedfs/README.md), note that SeaweedFS keeps its own filer metadata in `filer-db`. Backing up through the S3 gateway (`aws s3 sync` above) produces a self-contained portable copy independent of SeaweedFS internals; for full SeaweedFS disaster recovery, also back up `filer-db` as documented in [deploy/seaweedfs/README.md](../deploy/seaweedfs/README.md).
- **Large buckets.** If the bucket is too large to sync into a single nightly tarball on local disk, mirror the bucket incrementally to a separate off-host S3 bucket (with versioning / Object Lock enabled) in the same quiet window as `pg_dump`, and record the mirror timestamp in `source.txt`.

<a id="off-host-s3"></a>

## 6. Off-host upload to an S3 backup bucket (optional)

For any of the cases above, you can ship the completed local set directory to a separate S3 backup bucket as **one tar object plus its SHA-256 sidecar**:

```bash
BACKUP_BUCKET="company-recovery"
BACKUP_PREFIX="file-management/prod"
BACKUP_ENDPOINT="https://objects.site.example" # omit for AWS S3
BACKUP_PROFILE="filemgmt-backup-upload"

# 1. Pack the completed set directory into one outer tar
OUTER_TAR="${DEST}/${SET_ID}.tar"
tar -cf "$OUTER_TAR" -C "$DEST" "$SET_ID"
tar -tf "$OUTER_TAR" > /dev/null

# 2. Upload the outer tar and verify stored ContentLength
LOCAL_SIZE="$(stat -c%s "$OUTER_TAR")"
aws --profile "$BACKUP_PROFILE" --endpoint-url "$BACKUP_ENDPOINT" \
  s3 cp "$OUTER_TAR" "s3://${BACKUP_BUCKET}/${BACKUP_PREFIX}/${SET_ID}.tar" --only-show-errors

REMOTE_SIZE="$(aws --profile "$BACKUP_PROFILE" --endpoint-url "$BACKUP_ENDPOINT" \
  s3api head-object --bucket "$BACKUP_BUCKET" --key "${BACKUP_PREFIX}/${SET_ID}.tar" \
  --query ContentLength --output text)"

if [[ "$LOCAL_SIZE" != "$REMOTE_SIZE" ]]; then
  echo "Upload size mismatch: local=${LOCAL_SIZE} remote=${REMOTE_SIZE}" >&2
  exit 1
fi

# 3. Upload the SHA-256 checksum LAST (its presence confirms a complete upload)
(cd "$DEST" && sha256sum "${SET_ID}.tar" > "${SET_ID}.tar.sha256")
aws --profile "$BACKUP_PROFILE" --endpoint-url "$BACKUP_ENDPOINT" \
  s3 cp "${DEST}/${SET_ID}.tar.sha256" \
  "s3://${BACKUP_BUCKET}/${BACKUP_PREFIX}/${SET_ID}.tar.sha256" --only-show-errors

rm -f "$OUTER_TAR" "${DEST}/${SET_ID}.tar.sha256"
```

Keep the backup upload credentials in a separate profile with write + `s3:GetObject` (for `head-object`) scoped strictly to `${BACKUP_PREFIX}/`.

<a id="restore"></a>

## 7. Restore

Always test a restore in an isolated **drill** environment first (separate database name, separate directories or S3 prefix, separate port, and webhooks/AD disabled). Keep the application stopped until both the database and the files are in place.

### Step 1 — Fetch (if from S3) and verify checksums

If restoring from an off-host S3 backup bucket, download both `SET-ID.tar` and `SET-ID.tar.sha256` and verify the outer tar before extracting:

```bash
aws --profile filemgmt-backup-read --endpoint-url https://objects.site.example \
  s3 cp "s3://company-recovery/file-management/prod/${SET_ID}.tar" "${SET_ID}.tar"
aws --profile filemgmt-backup-read --endpoint-url https://objects.site.example \
  s3 cp "s3://company-recovery/file-management/prod/${SET_ID}.tar.sha256" "${SET_ID}.tar.sha256"
sha256sum --check "${SET_ID}.tar.sha256"
tar -xf "${SET_ID}.tar"
cd "${SET_ID}"
```

Verify the inner manifest on **Linux**:

```bash
sha256sum --check SHA256SUMS
```

Verify the inner manifest on **Windows (PowerShell)**:

```powershell
$ErrorActionPreference = 'Stop'
foreach ($line in Get-Content -LiteralPath SHA256SUMS) {
    $expectedHash, $file = $line -split '\s+', 2
    $actualHash = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLowerInvariant()
    if ($actualHash -ne $expectedHash.ToLowerInvariant()) {
        throw "Checksum mismatch: $file"
    }
}
Write-Output 'All checksums OK'
```

### Step 2 — Restore the PostgreSQL database

Create a fresh empty database with the **UTF-8 and ICU root locale** required by `V3.0`, then restore `db.dump` in a single transaction.

Using host PostgreSQL 18 client tools (Linux or Windows):

```bash
export PGHOST=127.0.0.1 PGPORT=5432 PGPASSFILE=/etc/filemgmt-drill.pgpass

createdb -w -U postgres \
  --template=template0 \
  --encoding=UTF8 \
  --locale-provider=icu \
  --icu-locale=und \
  --owner=file_management \
  file_management_drill

pg_restore -w -U postgres \
  --dbname=file_management_drill \
  --exit-on-error \
  --single-transaction \
  db.dump
```

Or without host tools, using the `file-management-db` container directly:

```bash
docker cp db.dump file-management-db:/tmp/restore.dump
docker exec file-management-db createdb -U file_management \
  --template=template0 --encoding=UTF8 --locale-provider=icu --icu-locale=und \
  file_management_drill
docker exec file-management-db pg_restore -U file_management \
  --dbname=file_management_drill --exit-on-error --single-transaction \
  /tmp/restore.dump
docker exec file-management-db rm /tmp/restore.dump
```

> Do not place `db.dump` in `/docker-entrypoint-initdb.d`. Always restore explicitly into a fresh database. On a brand-new cluster, recreate the `file_management` and `filemgmt_backup` roles before restoring with ACLs.

### Step 3 — Restore the files

#### Linux disk (native or Docker bind mount)

```bash
STAGE=/srv/file-management-drill/files
sudo install -d -m 0750 "$STAGE"
sudo tar --no-same-owner -xf files.tar -C "$STAGE"

# For Docker (deploy/app), UID/GID 1001 owns the mounted directories:
sudo chown -R 1001:1001 "$STAGE"
# For a native systemd service, use the service account instead (e.g. filemgmt:filemgmt).
```

#### Windows disk

```powershell
$ErrorActionPreference = 'Stop'
$stage = 'D:\Recovery\file-management-drill\files'
$null = New-Item -ItemType Directory -Path $stage -Force
& tar.exe -xf files.tar -C $stage
if ($LASTEXITCODE -ne 0) { throw 'Extract failed' }
```

Grant the application service account Modify permission on `$stage`.

#### S3 storage (`FILEMANAGEMENT_STORAGE_BACKEND=s3`)

> **Never point a drill at the production bucket prefix.** Always use an isolated drill prefix or local storage root so test writes, purges, or `StorageSweeper` journal settlements (`file_storage_write`) can never touch production objects.

Unpack `files.tar` locally and either:
- Start the drill with `FILEMANAGEMENT_STORAGE_BACKEND=filesystem` pointing at the unpacked directory (the `storage_key` paths are identical), **or**
- Sync the unpacked files into a dedicated drill prefix before starting the drill application:

```bash
mkdir -p /tmp/drill-files
tar -xf files.tar -C /tmp/drill-files
aws --profile filemgmt-drill --endpoint-url http://storage-host:8333 \
  s3 sync /tmp/drill-files/ s3://file-management-prod/drill/ --only-show-errors
```

Then start the drill with `FILEMANAGEMENT_STORAGE_BACKEND=s3` and `FILEMANAGEMENT_S3_PREFIX=drill/`.

### Step 4 — Verify before returning to service

Connect to the restored database and check schema and file counts:

```sql
SELECT version, description FROM flyway_schema_history
WHERE success ORDER BY installed_rank DESC LIMIT 1;

SELECT count(*) AS files FROM file_info;
SELECT count(*) AS revisions, coalesce(sum(file_size), 0) AS total_bytes FROM file_details;
SELECT id, storage_key, file_size, checksum_sha256 FROM file_details ORDER BY id DESC LIMIT 10;
```

Confirm that sampled `storage_key` files exist under the restored storage root (or S3 prefix) and match `file_size` and `checksum_sha256`. Start one isolated drill instance with outbound/mutating jobs disabled (`FILEMANAGEMENT_WEBHOOKS_ENABLED=false`, `FILEMANAGEMENT_TRASH_RETENTION_DAYS=0`, `FILEMANAGEMENT_STORAGE_SWEEP_ENABLED=false`, `FILEMANAGEMENT_STORAGE_REMOVAL_ENABLED=false`, and outbound network closed to webhook/AD/OTP receivers):

1. Check `GET /actuator/health/readiness` returns `{"status":"UP"}`.
2. Run a full SHA-256 storage integrity scan (`/reports/integrity`): every revision must end with zero missing and zero mismatched objects (and note any legacy revisions without a checksum).
3. Sign in, download an existing file, and upload a test file.
4. Inspect the startup logs for any Flyway, storage, or encryption-key errors.
5. Once the drill passes, touch an empty `RESTORE-VERIFIED` file inside the verified backup set's directory on `DEST` so `BackupCheck` records the drill timestamp ([monitoring.md](monitoring.md#the-backup)).

### Step 5 — Switch back to production

1. Stop writers and switch the database and storage root/prefix together.
2. If restoring onto an S3 bucket or directory that survived an incident (so it still contains objects uploaded after the dump), keep **`FILEMANAGEMENT_STORAGE_SWEEP_ENABLED=false`** while reconciling so `StorageSweeper` does not settle any `file_storage_write` journal rows captured in the dump against live storage. Because `StorageSweeper` reads `file_storage_write` journal entries only and does **not** scan for arbitrary unreferenced objects, reconcile post-backup objects explicitly against `file_details.storage_key` before re-enabling normal operations.
3. Restore `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY` (the exact generation that encrypted that backup) from your secrets store — required for every encrypted column (`s3_key`, webhooks, folder webhooks, user notification webhooks, and OTP header settings), not only when the S3 API is enabled.
4. Keep the previous database and storage copy until rollback is no longer needed.

<a id="retention"></a>

## 8. Retention and drills

- **Live-backup consistency window & erased-bytes lifetime (issues 189, 190):** `TrashPurge` enqueues purged bytes into `storage_removal` with a default delay of `FILEMANAGEMENT_STORAGE_REMOVE_AFTER_HOURS=24` hours before `BlobRemovalWorker` deletes them. As long as file capture finishes within `remove-after-hours` of the database dump, every object referenced in the dump still exists during capture (always keep the order: database dump first, files second). Note that erased bytes therefore remain in storage for `remove-after-hours` (plus any S3 bucket non-current version lifecycle, e.g. 30 days, and retained backup sets).
- **Local retention:** keep at least 7 daily completed sets on the backup disk. Prune only directories that contain a valid `SHA256SUMS` file (never prune `.partial` directories blindly, and never prune if the latest backup or off-host upload failed).
- **Remote S3 retention:** expire old `SET-ID.tar` and `SET-ID.tar.sha256` pairs together, or manage retention with bucket lifecycle rules and Object Lock.
- **Monthly restore drills:** run [§7](#restore) into an empty drill target at least once a month and before every major upgrade, then write an empty `RESTORE-VERIFIED` marker in that completed set's directory. A backup that has never been restored is unverified.

- **Be told when a backup or restore drill is missed:** set `FILEMANAGEMENT_MONITORING_BACKUP_DIRECTORY` to `DEST`. The application alerts when the newest completed set (`SHA256SUMS`) is older than `FILEMANAGEMENT_MONITORING_BACKUP_MAX_AGE_HOURS` (26h) or when the newest `RESTORE-VERIFIED` marker in a completed set is missing or older than `FILEMANAGEMENT_MONITORING_RESTORE_MAX_AGE_DAYS` (35 days; `0` disables) ([monitoring.md](monitoring.md#the-backup)). Its account needs to read `DEST`, never to write there.

<a id="debug"></a>

## 9. Debug a failed run

A run that stops early leaves a `SET-ID.partial/` directory on `DEST`. Its contents show how far the run progressed:

| Contents of `SET-ID.partial/` | Where the run stopped |
|---|---|
| Empty | `psql` failed to connect (check `PGHOST`, `PGPORT`, `PGPASSFILE`, firewall, or permissions). |
| Only `source.txt` | `pg_dump` failed (check role grants from [§2](#prepare) or disk space on `DEST`). |
| `source.txt` and `db.dump` | File archival failed (`docker exec tar`, host `tar`, or `aws s3 sync` credentials/endpoint). |
| All files present, still `.partial` | Verification failed (`pg_restore --list`, `tar -tf`, or `sha256sum --check`). |

Remove leftover `.partial` directories manually once you have diagnosed and fixed the failure.
