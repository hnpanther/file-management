# Monitoring and alerts

What the application watches about itself, who it tells, and how Prometheus reads its numbers (roadmap 13.8). Everything
here works without Prometheus: the alerts are the application's own.

## What is watched

Once a minute, on a thread of its own (`SystemMonitor`), each of these is looked at. The last look, the alerts that stand and
the last fifty that are over are on **پایش سامانه** (`/settings/monitoring`).

| Check | An alert when | Severity |
|---|---|---|
| **Disk** (`disk`) - where the files are (filesystem backend), where uploads are received, the log | less than `disk-warn-percent` (15%) of it is free; less than `disk-critical-percent` (5%) | warning; critical |
| **Storage** (`storage`) | the bucket, or the directory, does not answer - as readiness asks it | critical |
| **Reading of contents** (`reading`) | it should run and does not; Tika has not answered for `tika-down-minutes` (15); a new file has waited `reading-stuck-hours` (24) | warning |
| **Failed requests** (`errors`) | of the requests of the last `error-window-minutes` (5), at least `error-percent` (5%) and at least `error-minimum` (10) were answered with a 5xx | warning |
| **One-time codes** (`otp`) | the last codes could not be sent: whoever is asked for one cannot sign in; or the emergency switch (`FILEMANAGEMENT_AUTH_OTP_SUSPENDED`) was left on. No message is sent to find out | critical; warning |
| **Backup** (`backup`) | the newest completed set (`SHA256SUMS`) is older than `backup-max-age-hours` (26), there is none, the directory cannot be read, or (when `restore-max-age-days > 0`) no `RESTORE-VERIFIED` marker exists in a completed set within `restore-max-age-days` (35) | warning |
| **Deferred storage removal** (`removal`) | any row in `storage_removal` is still unfinished more than 24 hours past its `due_at` | warning |

**Not seen from here**: the database's disk and the object store's, unless they are the application's own; a proxy; and the
application itself being down - watch `/actuator/health/readiness` from outside for that
([deployment.md](deployment.md#4-confirm-it-is-actually-up)).

## Who is told

Every active account holding `MONITORING_PAGE` - administrators hold it by themselves - gets a notification in its inbox, and
by the webhook it has set for itself on **اعلان‌ها**: when an alert is raised, when it becomes critical, once a day while it
stands (`remind-hours`), and when it is over. An alert is over when it has not been found for five minutes, so one good minute
between two bad ones is not told twice. Alerts are kept in `system_alert`: a restart neither forgets one nor tells it again.
Each is a line in the log too (`alert disk:storage raised, WARNING: ...`).

## The settings

All under `filemanagement.monitoring`; as environment variables, the names in `application.properties`. None of them can stop
the application from starting: a number out of range is brought into it.

| Property | Variable | Default |
|---|---|---|
| `enabled` | `FILEMANAGEMENT_MONITORING_ENABLED` | `true` |
| `metrics-token` | `FILEMANAGEMENT_METRICS_TOKEN` | empty: nobody reads the metrics |
| `disk-warn-percent`, `disk-critical-percent` | `FILEMANAGEMENT_MONITORING_DISK_WARN_PERCENT`, `..._DISK_CRITICAL_PERCENT` | `15`, `5` |
| `reading-stuck-hours`, `tika-down-minutes` | `FILEMANAGEMENT_MONITORING_READING_STUCK_HOURS`, `..._TIKA_DOWN_MINUTES` | `24`, `15` |
| `error-window-minutes`, `error-percent`, `error-minimum` | `FILEMANAGEMENT_MONITORING_ERROR_WINDOW_MINUTES`, `..._ERROR_PERCENT`, `..._ERROR_MINIMUM` | `5`, `5`, `10` |
| `backup-directory`, `backup-max-age-hours`, `restore-max-age-days` | `FILEMANAGEMENT_MONITORING_BACKUP_DIRECTORY`, `..._BACKUP_MAX_AGE_HOURS`, `..._RESTORE_MAX_AGE_DAYS` | empty: not watched; `26`; `35` (`0` disables restore check) |
| `remind-hours` | `FILEMANAGEMENT_MONITORING_REMIND_HOURS` | `24`; `0` never |
| `retention-days` | `FILEMANAGEMENT_MONITORING_RETENTION_DAYS` | `365`; `0` for ever |

### The backup

The backup is a script outside the application ([backup.md](backup.md)), so what is watched is what it leaves. Name `DEST`, the
directory of the sets, in `backup-directory`: a set counts when it holds `SHA256SUMS`, which the script writes last, by the time
of that file; a `*.partial` does not count. When `restore-max-age-days` is greater than `0` (default `35`), `BackupCheck` also
looks for a `RESTORE-VERIFIED` file inside completed sets (written by the operator after a restore drill passes) and alerts when
none exists or the newest one is older than `restore-max-age-days`. The service only reads the directory, and its account must be able to.
Backups kept on another machine are watched the same way through anything the script leaves here: a directory with an empty
`SHA256SUMS` (and `RESTORE-VERIFIED` after a drill), touched once the copy has been verified there.

## The metrics, for Prometheus

`GET /actuator/prometheus` answers whoever sends `Authorization: Bearer <metrics-token>`, and nobody else (`403`). The token
is a secret of its own: an account or an API key opens nothing here, and it opens nothing else. Make a long random one, and
let the proxy keep the address inside the network all the same.

```yaml
scrape_configs:
  - job_name: file-management
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: /etc/prometheus/file-management.token
    static_configs:
      - targets: ["files.example.org:8122"]
```

| Metric | What |
|---|---|
| `http_server_requests_seconds` | every request: count and time, by `uri` (the route, never the address with its ids), `method`, `status`, `outcome` - how long an upload or a download takes is here |
| `filemanagement_uploads_bytes` | revisions stored and their sizes, by `channel` (`web`, `api_v1`, `api_v2`, `dav`, `s3`, `ims`, `internal`); one that was rolled back is not counted |
| `filemanagement_downloads_total` | downloads, by `channel` |
| `filemanagement_storage_operations_seconds` | what the store takes, by `operation` (`put`, `open`, `exists`, `delete`, `deleteDirectory`), `backend` and `outcome`; an `open` is until the first byte |
| `filemanagement_disk_free_bytes`, `filemanagement_disk_total_bytes` | by `part`: `storage`, `temp`, `log` - two on one disk are one, named by the first |
| `filemanagement_storage_up`, `filemanagement_reading_tika_up` | `1` or `0` |
| `filemanagement_reading_pending`, `filemanagement_reading_oldest_age_seconds` | the reading queue |
| `filemanagement_requests_failed_percent`, `filemanagement_backup_age_seconds`, `filemanagement_backup_restore_age_seconds`, `filemanagement_storage_removal_pending` | as the checks see them |
| `filemanagement_alerts` | how many problems each check has now, by `part`, the check |
| `filemanagement_monitoring_last_look_time_seconds` | when the application last looked: old, the numbers above are old too |

and what Spring Boot adds: `jvm_*`, `hikaricp_*`, `process_*`, `system_*`, `tomcat_*`. The numbers of the checks are those of the last
look, so reading the metrics asks neither the database nor a disk. No metric names a file, a folder or a person.

Rules worth having beside the application's own alerts, since it cannot tell of its own absence:

```yaml
groups:
  - name: file-management
    rules:
      - alert: FileManagementDown
        expr: up{job="file-management"} == 0
        for: 2m
      - alert: FileManagementNotLooking
        expr: time() - filemanagement_monitoring_last_look_time_seconds > 600
      - alert: FileManagementProblem
        expr: filemanagement_alerts > 0
        for: 10m
```

## Watching one more thing

A new check is a component that implements `SystemCheck` in `monitoring/check`: a key, and a look that answers its readings, its
problems and its numbers. The monitor finds it, and the page, the alerts and the metrics follow; its title is
`monitoring.check.<key>` in `messages.properties`. A look is cheap and changes nothing. `SystemChecksTest` holds what each check
calls a problem, `MonitoringTest` the life of an alert, `MetricsEndpointTest` who reads the metrics.
