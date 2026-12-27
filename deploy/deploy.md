# Deployment Guide

This directory contains self-contained Docker Compose stacks for running **file-management** and its supporting services. Each stack manages its own `.env` file (copied from `.env.example`, never committed) so components can run on a single host or be split across separate machines.

## Stacks Overview

| Directory | Service(s) | Required | Default Port(s) | Notes |
|---|---|---|---|---|
| [db/](db/) | PostgreSQL 18.7 | Yes | `5432` (loopback) | Application database, initialized with UTF-8 and ICU root locale (`und`) |
| [app/](app/) | File Management (Java 25 / Spring Boot) | Yes | `8122` | Web UI, REST APIs, and S3-compatible endpoint |
| [seaweedfs/](seaweedfs/) | SeaweedFS + filer PostgreSQL | Optional | `8333` (S3), `23646` (admin UI, loopback) | S3-compatible object storage backend (`FILEMANAGEMENT_STORAGE_BACKEND=s3`); see [seaweedfs/README.md](seaweedfs/README.md) |
| [tika/](tika/) | Apache Tika 4.1 (`tika-text`, `tika-ocr`) | Optional | `9998` (text), `9999` (OCR) | Document text extraction and Persian/English OCR; see [tika/README.md](tika/README.md) |

## Prerequisites

- Docker Engine 24+ and Docker Compose v2 (`docker compose`)
- Network access to Docker Hub and Maven Central on the **build** machine (production hosts can load prebuilt images offline; see [Offline Image Transfer](#offline-image-transfer))
- Persistent storage for PostgreSQL data and uploaded files (or SeaweedFS volumes)

---

## Building Docker Images (`docker build`)

Two stacks build custom images from Dockerfiles in this repository: **app** and **tika**. Both can be built directly with `docker build` (useful for CI pipelines or pushing to a private registry) or through `docker compose build`.

### 1. Application Image (`deploy/app/Dockerfile`)

`deploy/app/Dockerfile` is a multi-stage build:
1. **Build stage** (`eclipse-temurin:25-jdk`): downloads Maven dependencies and builds the executable Spring Boot fat JAR (`target/file-management.jar`).
2. **Runtime stage** (`eclipse-temurin:25-jre`): installs `curl` (for the healthcheck), creates the unprivileged `filemgmt` user (UID/GID `1001`), and copies the JAR.

> **Important:** The Docker build context **must be the repository root** (`.`), because the Dockerfile copies `.mvn/`, `mvnw`, `pom.xml`, and `src/`.

Build from the repository root:

```bash
# Default tag used by deploy/app/compose.yaml
docker build -f deploy/app/Dockerfile -t file-management/app:latest .

# Or tag with a specific release version (set APP_IMAGE_TAG=2.19.0 in deploy/app/.env)
docker build -f deploy/app/Dockerfile -t file-management/app:2.19.0 .
```

Alternatively, build through Docker Compose:

```bash
cd deploy/app
docker compose build
```

### 2. Apache Tika Image (`deploy/tika/Dockerfile`)

`deploy/tika/Dockerfile` extends `apache/tika:<TIKA_VERSION>-full` by installing Persian Tesseract language data (`tesseract-ocr-fas`) and the JPEG 2000 decoder (`jai-imageio-jpeg2000`, verified by SHA-256) needed by PDFBox for scanned PDFs. One image serves both `tika-text` and `tika-ocr`.

The build context is `deploy/tika`. The image tag expected by `deploy/tika/compose.yaml` is `file-management/tika:${TIKA_VERSION:-4.1.0-1}-fas`.

Build from the repository root:

```bash
docker build \
  -f deploy/tika/Dockerfile \
  --build-arg TIKA_VERSION=4.1.0-1 \
  -t file-management/tika:4.1.0-1-fas \
  deploy/tika
```

Or build from inside `deploy/tika`:

```bash
cd deploy/tika
docker build \
  --build-arg TIKA_VERSION=4.1.0-1 \
  -t file-management/tika:4.1.0-1-fas \
  .
```

Alternatively, build through Docker Compose:

```bash
cd deploy/tika
docker compose build
```

Verify that both Persian (`fas`) and English (`eng`) OCR languages are present in the built image:

```bash
docker run --rm --entrypoint tesseract file-management/tika:4.1.0-1-fas --list-langs
```

### Offline Image Transfer

If the target server has no internet access, build on a machine with network access and transfer the images as tarballs:

```bash
# On the build host
docker save -o file-management-app.tar file-management/app:latest
docker save -o file-management-tika.tar file-management/tika:4.1.0-1-fas
docker pull postgres:18.7 && docker save -o postgres-18.7.tar postgres:18.7

# On the target host
docker load -i postgres-18.7.tar
docker load -i file-management-app.tar
docker load -i file-management-tika.tar
```

---

## Deploying the Stacks

Start the dependencies first, then the application.

### 1. Database (`deploy/db`)

```bash
cd deploy/db
cp .env.example .env
```

Edit `.env` and set a strong `POSTGRES_PASSWORD` (for example, `openssl rand -base64 24`) and an absolute `POSTGRES_DATA_DIR` for production (such as `/srv/file-management/db`). If the application runs on a different host, set `POSTGRES_BIND` to the database host's private IP and restrict port `5432` via firewall.

Start PostgreSQL 18.7:

```bash
docker compose up -d
docker compose ps
```

> The compose file passes `--encoding=UTF8 --locale-provider=icu --icu-locale=und --locale=en_US.utf8` to `initdb`. Do not remove this: Flyway migration `V3.0` requires Unicode case-folding via `upper()`.

### 2. Object Store (`deploy/seaweedfs`, optional)

Only needed when setting `FILEMANAGEMENT_STORAGE_BACKEND=s3`. Follow [seaweedfs/README.md](seaweedfs/README.md) to configure `.env` and `s3.json`, start the stack, and create the bucket before starting the application.

### 3. Content Extraction (`deploy/tika`, optional)

Only needed when enabling content search and text/OCR extraction. Follow [tika/README.md](tika/README.md) to configure `.env`, build the image, and start `tika-text` and `tika-ocr`.

### 4. Application (`deploy/app`)

```bash
cd deploy/app
cp .env.example .env
```

Edit `.env` and configure at minimum:
- `FILEMANAGEMENT_DB_URL` — `jdbc:postgresql://host.docker.internal:5432/file_management?sslmode=disable` if PostgreSQL runs on the same host, or the database server's private IP/hostname.
- `FILEMANAGEMENT_DB_USERNAME` and `FILEMANAGEMENT_DB_PASSWORD` — matching `deploy/db/.env`.
- `FILES_DIR`, `LOGS_DIR`, `UPLOAD_TEMP_DIR` — absolute paths on the data disk for production.
- `FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD` — optional password for the initial `Admin` account on a fresh database (if left empty, a random password is generated once and logged at `WARN` level).
- `FILEMANAGEMENT_S3_SECRET_ENCRYPTION_KEY` — **required**; `docker compose` stops without it. Made once and kept apart from the backups: `openssl rand -base64 32`, or in Windows PowerShell `$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)`.
- `FILEMANAGEMENT_API_PASSWORD_ACCOUNTS` — only for an integration (Oracle APEX) that still signs in to `/api` with a password: its account's name, until it has an API key.
- `APP_BIND` — `127.0.0.1` when the reverse proxy runs on the same host.

Everything that can be set, what must be, and why: [docs/deployment.md](../docs/deployment.md#the-settings-that-must-not-stay-as-they-ship).

On Linux hosts, ensure the host directories are writable by UID/GID `1001` (`filemgmt` inside the container):

```bash
mkdir -p /srv/file-management/files /srv/file-management/logs /srv/file-management/upload-tmp
chown -R 1001:1001 /srv/file-management/files /srv/file-management/logs /srv/file-management/upload-tmp
```

Build (if not already built/loaded) and start the application:

```bash
docker compose up -d --build
```

Verify readiness and build metadata:

```bash
curl -fsS http://127.0.0.1:8122/actuator/health/readiness   # {"status":"UP"}
curl -fsS http://127.0.0.1:8122/actuator/info
```

If `FILEMANAGEMENT_BOOTSTRAP_ADMIN_PASSWORD` was left empty on the first start, retrieve the generated password from the logs and change it immediately after signing in:

```bash
docker compose logs app | grep "random password was generated"
```

---

## Upgrades and Backups

- **Back up database and files together.** `file_info` and `file_details` rows reference keys in `FILES_DIR` (or the S3 bucket). Restoring one without the other leaves broken references or orphaned files. See [docs/backup.md](../docs/backup.md) for Linux disk, Windows disk, and S3 backup/restore procedures.
- **Take a database backup before every application upgrade.** Flyway applies new migrations automatically on startup and does not roll them back if an older image is started afterward.
- For reverse-proxy configuration (IIS / nginx upload limits and `X-Forwarded-*` headers), Active Directory LDAPS setup, and non-Docker service installation, see [docs/deployment.md](../docs/deployment.md).
