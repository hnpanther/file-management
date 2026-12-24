# Database schema

The database as it is **now** — every table, column, key and index — after all migrations have
run. PostgreSQL only since release C (2.1.0): `src/main/resources/db/migration/V3.0__Baseline.sql`
is the baseline every database starts from, and the only thing that changes the schema is the next
`V3.x` beside it; this file is the present, so nobody has to replay them in their head.

**The table section below is generated, not written.** `SchemaDocumentationTest` migrates a fresh
PostgreSQL with Flyway, reads its catalogue (`information_schema`, and `pg_index` / `pg_constraint`
for expression indexes and which index is a key), renders it, and fails the build if what is
committed here differs. When a migration changes the schema, regenerate and commit both together:

```bash
./mvnw test -Dtest=SchemaDocumentationTest -DargLine=-Dschema.doc.write=true
```

**Where it differs from the MySQL the application ran on until 2026-09-26** - so that nothing below
reads as an accident: timestamps keep whole seconds, as MySQL's `DATETIME` did, and are
`timestamptz(0)` - instants - since `V3.1` (2.2.0, issue 24); ids are identities; the one flag is a `boolean`; a name MySQL's collation compared without
case is unique on `upper(column)` (`uq_user_username`, `uq_user_email`, `uq_role_role_name`,
`uq_tag_group_name`, `uq_tag_name_per_group`, `uq_folder_sibling_name`,
`uq_file_info_name_per_folder`, `uq_file_details_version_format`); `ix_folder_path` is
`varchar_pattern_ops`, for prefix `LIKE`; every foreign key has its own index, named after the
constraint (`fk_...`), because PostgreSQL makes none by itself; and each searched key has a
trigram GIN index on `replace(column, ' ', '')` (`ix_*_trgm`, `V3.2`, issue 21), the expression the
searches compare - the extension `pg_trgm` is part of the schema.

Everything above the marker is written by hand and kept short: what the tables are *for* is in
[arch.md](arch.md#4-the-domain-model), and why each one is shaped the way it is lives in the
comment block at the top of `V3.0`, of the `V3.x` that changed it, and of the MySQL migration that
first created it (in git history since release C).

## Creating the database and its user

The one thing Flyway cannot do is create the database it runs in, or the account it connects as.
That is done once, by hand, as a PostgreSQL superuser, before the first start - an account that
owns its database and nothing else, the database `UTF8` with ICU's root locale. The statements,
what each clause is for, what goes into the configuration afterwards and how to check the result
are in [deployment.md](deployment.md#creating-the-database-and-its-account), the one place they
are written down.

Flyway does everything after that on the first boot, and `DataInitializer` seeds the permissions,
the two roles and the `Admin` account. Nothing else is run by hand.

### A throw-away developer database

`compose.yaml` brings up a disposable PostgreSQL with the right settings; `docker compose down -v`
throws it away, data and all, with nothing to type. For a database on a server you intend to
destroy and recreate by hand, as a superuser:

```sql
DROP DATABASE IF EXISTS file_management;
DROP ROLE IF EXISTS file_management;
```

**Never on a server with real data.** A file that begins by dropping the database, carries no
warning, and can be run against the wrong connection is a live footgun - which is why the old
`schema-db/schema.sql` that began that way was deleted in Phase 0
([issue 32](issues.md#32-schema-dbschemasql-is-a-live-footgun--s1)). The reset is documented here;
it is not shipped as a script, on purpose.

## How the tables relate

```
                       user ──< user_role >── role ──< permission_role >── permission
                        │                       │
                        │ owner / grants        │ grants
                        ▼                       ▼
                   user_folder             role_folder                api_key ──< api_key_folder
                        └──────────────┬────────┘                        │            │
                                       ▼                                 │            ▼
                                     folder  ◄───────────────────────────┴──── (folder)
                                       │        one tree, any depth up to a limit:
                                       │        Home > FOLDER > FOLDER > ... (V2.9)
                                       │        (a depth-1 row carries a tag_group_id;
                                       │         Home > Profiles > {username} is a
                                       │         user's own, owner_user_id + quota_bytes)
                              folder_id│
                                       ▼
                                   file_info ──< file_details ──< file_share_link
                                       │                          (a temporary link to
                                       │                           one revision, V2.12)
                                       │          file_storage_write names a storage_key
                                       │          while it is being written (V2.13); no
                                       │          foreign key - it outlives the transaction
                                       └──< file_tag >── tag >── tag_group
                                            (a file's tags: every folder name on its
                                             chain, in the top-level folder's group)

      action_history            every mutation, by entity and id
      flyway_schema_history     Flyway's own ledger; not described below
```

Two groups:

| Group | Tables | State |
|---|---|---|
| **Identity and permissions** | `app_user` (`user` before `V2.14`), `role`, `user_role`, `permission`, `permission_role`, `api_key`, `api_key_folder`, `upload_policy`, `upload_policy_rule`, `content_kind`, `app_setting` | stable |
| **Where a file is** | `folder`, `role_folder`, `user_folder`, `file_info.folder_id` | authoritative since `V2.8` (Phase 7 step 4); any depth since `V2.9`; `folder_id` is `NOT NULL` and names any folder but the root or `Profiles`. `folder.kind` is `ROOT`, `FOLDER`, `PROFILES` or `USER_HOME`; `owner_user_id` names a personal folder's user (unique) and `quota_bytes` caps what may be stored beneath any folder (`V2.11`) |
| **What a file is, and about** | `file_info`, `file_details`, `tag_group`, `tag`, `file_tag` | stable; a file's tags are derived from its folder chain, `tag_group` is the label group a category carries |
| **Who may have it without signing in** | `file_share_link` | `V2.12`: one row per temporary link - the token's SHA-256, the revision it names (cascade), expiry, optional password hash and download cap, the counters and the revocation |
| **Byte writes in flight** | `file_storage_write` | `V2.13`: one row per upload while its bytes are being written, committed before the write and removed when the transaction ends. Empty except during an upload; what is left in it is what a killed process abandoned, and `StorageSweeper` settles it against `file_details.storage_key` |

The taxonomy tables (`general_tag`, `file_category`, `file_sub_category`, `main_tag_file`) and the
columns that pointed at them (`file_info.file_sub_category_id` / `main_tag_file_id`,
`folder.general_tag_id` / `source_type` / `source_id`, and `file_path` / `relative_path` on
`file_info` and `file_details`) were dropped by `V2.8`.

Conventions that hold everywhere: `id INT AUTO_INCREMENT` primary keys; `created_at` / `updated_at`
written by Hibernate in the JVM's zone; `created_by` / `updated_by` are foreign keys to `app_user`
(nullable where a migration, not a person, may have written the row); `enabled` and `state` are
the magic-number columns described in [arch.md](arch.md#magic-number-columns).

<!-- generated from information_schema by SchemaDocumentationTest: do not edit below this line -->
_As of migration `V3.38`. Types and defaults are PostgreSQL's own; every table is in the `public` schema of a `UTF8` database with ICU's root collation ([deployment.md](deployment.md#creating-the-database-and-its-account))._

### `access_review`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `subject_kind` | `varchar(20)` | no |  |  |
| `subject_id` | `integer` | yes |  |  |
| `reviewed_by` | `integer` | no |  |  |
| `reviewed_at` | `timestamptz(0)` | no |  |  |
| `note` | `varchar(1000)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_access_review_reviewer` `reviewed_by` → `app_user` (`id`)
* **index** `fk_access_review_reviewer` (`reviewed_by`)
* **index** `ix_access_review_subject` (`subject_kind`, `subject_id`, `reviewed_at`)

### `action_history`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `entity_name` | `varchar(100)` | no |  |  |
| `table_name` | `varchar(100)` | no |  |  |
| `entity_id` | `integer` | no |  |  |
| `action` | `varchar(100)` | no |  |  |
| `action_description` | `varchar(1000)` | yes |  |  |
| `description` | `varchar(1000)` | yes |  |  |
| `user_id` | `integer` | no |  |  |
| `enabled` | `integer` | no |  |  |
| `state` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `api_key_id` | `integer` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_action_history_api_key` `api_key_id` → `api_key` (`id`)
* **foreign key** `fk_action_history_user_id` `user_id` → `app_user` (`id`)
* **index** `fk_action_history_api_key` (`api_key_id`)
* **index** `fk_action_history_user_id` (`user_id`)
* **index** `ix_action_history_entity` (`entity_name`, `entity_id`)

### `api_key`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `key_id` | `varchar(32)` | no |  |  |
| `secret_hash` | `varchar(64)` | no |  |  |
| `title` | `varchar(100)` | no |  |  |
| `description` | `varchar(500)` | yes |  |  |
| `enabled` | `integer` | no | `1` |  |
| `expires_at` | `timestamptz(0)` | yes |  |  |
| `revoked_at` | `timestamptz(0)` | yes |  |  |
| `last_used_at` | `timestamptz(0)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | no |  |  |
| `updated_by` | `integer` | yes |  |  |
| `kind` | `varchar(10)` | no | `V1` |  |
| `secret_encrypted` | `varchar(200)` | yes |  |  |
| `may_create_folders` | `boolean` | no | `false` |  |
| `may_delete_files` | `boolean` | no | `false` |  |
| `may_delete_folders` | `boolean` | no | `false` |  |
| `replaced_by_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_api_key_key_id` (`key_id`)
* **foreign key** `fk_api_key_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_api_key_replaced_by` `replaced_by_id` → `api_key` (`id`)
* **foreign key** `fk_api_key_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_api_key_created_by_user` (`created_by`)
* **index** `fk_api_key_replaced_by` (`replaced_by_id`)
* **index** `fk_api_key_updated_by_user` (`updated_by`)

### `api_key_folder`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `api_key_id` | `integer` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `permission` | `varchar(10)` | no | `READ` |  |

* **primary key** `api_key_id`, `folder_id`
* **foreign key** `fk_api_key_folder_folder` `folder_id` → `folder` (`id`), on delete cascade
* **foreign key** `fk_api_key_folder_key` `api_key_id` → `api_key` (`id`), on delete cascade
* **index** `fk_api_key_folder_folder` (`folder_id`)
* **index** `ix_api_key_folder_key` (`api_key_id`)

### `app_setting`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `setting_key` | `varchar(100)` | no |  |  |
| `setting_value` | `varchar(500)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_app_setting_key` (`setting_key`)
* **foreign key** `fk_app_setting_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_app_setting_updated_by_user` (`updated_by`)

### `app_user`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `username` | `varchar(150)` | no |  |  |
| `personel_code` | `integer` | no |  |  |
| `national_code` | `varchar(10)` | no |  |  |
| `email` | `varchar(150)` | yes |  |  |
| `phone_number` | `varchar(15)` | yes |  |  |
| `password` | `varchar(100)` | no |  |  |
| `first_name` | `varchar(250)` | no |  |  |
| `last_name` | `varchar(250)` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `login_type` | `integer` | no | `0` |  |
| `enabled` | `integer` | no |  |  |
| `state` | `integer` | no |  |  |
| `password_changed_at` | `timestamptz(0)` | yes |  |  |
| `must_change_password` | `boolean` | no | `false` |  |
| `org_unit_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_user_email` (`upper(email)`)
* **unique** `uq_user_national_code` (`national_code`)
* **unique** `uq_user_personel_code` (`personel_code`)
* **unique** `uq_user_phone_number` (`phone_number`)
* **unique** `uq_user_username` (`upper(username)`)
* **foreign key** `fk_app_user_org_unit` `org_unit_id` → `org_unit` (`id`), on delete set null
* **index** `ix_app_user_org_unit` (`org_unit_id`, only where `(org_unit_id IS NOT NULL)`)
* **index** `ix_user_created_at` (`created_at`)

### `content_kind`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `extension` | `varchar(16)` | no |  |  |
| `media_type` | `varchar(255)` | no |  |  |
| `signature_hex` | `varchar(64)` | yes |  |  |
| `signature_offset` | `integer` | no | `0` |  |
| `text_only` | `boolean` | no | `false` |  |
| `description` | `varchar(500)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_content_kind_extension` (`extension`)
* **foreign key** `fk_content_kind_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_content_kind_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_content_kind_created_by_user` (`created_by`)
* **index** `fk_content_kind_updated_by_user` (`updated_by`)

### `content_lexicon`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `word` | `varchar(30)` | no |  |  |
| `files` | `integer` | no |  |  |

* **primary key** `word`
* **index** `ix_content_lexicon_word_trgm` (`word`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))

### `file_content`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `file_details_id` | `integer` | no |  |  |
| `state` | `varchar(10)` | no |  |  |
| `priority` | `smallint` | no | `0` |  |
| `attempts` | `smallint` | no | `0` |  |
| `next_attempt_at` | `timestamptz(0)` | no |  |  |
| `lease_until` | `timestamptz(0)` | yes |  |  |
| `lane` | `varchar(4)` | yes |  |  |
| `detected_type` | `varchar(255)` | yes |  |  |
| `reason` | `varchar(500)` | yes |  |  |
| `partial` | `boolean` | no | `false` |  |
| `pages` | `integer` | yes |  |  |
| `ocr_pages` | `integer` | yes |  |  |
| `characters` | `integer` | yes |  |  |
| `queued_at` | `timestamptz(0)` | no |  |  |
| `read_at` | `timestamptz(0)` | yes |  |  |
| `indexed` | `smallint` | no | `0` |  |

* **primary key** `file_details_id`
* **foreign key** `fk_file_content_file_details` `file_details_id` → `file_details` (`id`), on delete cascade
* **index** `ix_file_content_queue` (`priority`, `next_attempt_at`, `file_details_id`, only where `((state)::text = 'PENDING'::text)`)
* **index** `ix_file_content_reading` (`lease_until`, only where `((state)::text = 'READING'::text)`)
* **index** `ix_file_content_state` (`state`, `file_details_id`)
* **index** `ix_file_content_to_index` (`indexed`, `file_details_id`, only where `((state)::text = 'DONE'::text)`)

### `file_content_page`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `file_details_id` | `integer` | no |  |  |
| `page_number` | `integer` | no |  |  |
| `part` | `smallint` | no | `0` |  |
| `unit` | `varchar(5)` | no |  |  |
| `label` | `varchar(255)` | yes |  |  |
| `source` | `varchar(13)` | no |  |  |
| `score` | `smallint` | yes |  |  |
| `text` | `text` | no |  |  |
| `search_text` | `text` | no |  |  |
| `search_vector` | `tsvector` | yes |  |  |

* **primary key** `file_details_id`, `page_number`, `part`
* **foreign key** `fk_file_content_page_content` `file_details_id` → `file_content` (`file_details_id`), on delete cascade
* **index** `ix_file_content_page_search` (`search_vector`)

### `file_details`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `file_info_id` | `integer` | no |  |  |
| `external_id` | `varchar(36)` | no |  |  |
| `file_name` | `varchar(100)` | no |  |  |
| `search_name` | `varchar(200)` | no |  |  |
| `file_extension` | `varchar(10)` | no |  |  |
| `content_type` | `varchar(100)` | no |  |  |
| `version` | `integer` | no |  |  |
| `version_name` | `varchar(100)` | no |  |  |
| `version_name_description` | `varchar(1000)` | yes |  |  |
| `description` | `varchar(1000)` | no |  |  |
| `search_description` | `varchar(2000)` | no |  |  |
| `storage_key` | `varchar(1000)` | no |  |  |
| `file_link` | `varchar(1000)` | yes |  |  |
| `file_size` | `bigint` | no |  |  |
| `checksum_sha256` | `varchar(64)` | yes |  |  |
| `enabled` | `integer` | no |  |  |
| `state` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | no |  |  |
| `updated_by` | `integer` | yes |  |  |
| `created_by_api_key_id` | `integer` | yes |  |  |
| `metadata` | `jsonb` | yes |  |  |

* **primary key** `id`
* **unique** `uq_file_details_external_id` (`external_id`)
* **unique** `uq_file_details_version_format` (`file_info_id`, `version`, `upper(file_extension)`)
* **foreign key** `fk_file_details_created_by_api_key` `created_by_api_key_id` → `api_key` (`id`)
* **foreign key** `fk_file_details_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_file_details_file_info_id` `file_info_id` → `file_info` (`id`)
* **foreign key** `fk_file_details_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_file_details_created_by_api_key` (`created_by_api_key_id`)
* **index** `fk_file_details_created_by_user` (`created_by`)
* **index** `fk_file_details_updated_by_user` (`updated_by`)
* **index** `ix_file_details_file_info_version` (`file_info_id`, `version`)
* **index** `ix_file_details_metadata` (`metadata`, GIN for containment `@>` (`jsonb_path_ops`))
* **index** `ix_file_details_search_description_trgm` (`replace(search_description, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_file_details_search_name_trgm` (`replace(search_name, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_file_details_state` (`state`)

### `file_download`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `bigint` | no |  | identity |
| `occurred_at` | `timestamptz(0)` | no |  |  |
| `channel` | `varchar(12)` | no |  |  |
| `file_info_id` | `integer` | no |  |  |
| `file_details_id` | `integer` | no |  |  |
| `file_name` | `varchar(255)` | no |  |  |
| `version` | `integer` | yes |  |  |
| `folder_id` | `integer` | yes |  |  |
| `user_id` | `integer` | yes |  |  |
| `username` | `varchar(150)` | yes |  |  |
| `api_key_id` | `integer` | yes |  |  |
| `share_link_id` | `integer` | yes |  |  |
| `client_ip` | `varchar(45)` | yes |  |  |

* **primary key** `id`
* **index** `ix_file_download_api_key` (`api_key_id`, `occurred_at`, `id`, only where `(api_key_id IS NOT NULL)`)
* **index** `ix_file_download_client_ip` (`client_ip`, `occurred_at`, `id`, only where `(client_ip IS NOT NULL)`)
* **index** `ix_file_download_file` (`file_info_id`, `occurred_at`, `id`)
* **index** `ix_file_download_occurred_at` (`occurred_at`, `id`)
* **index** `ix_file_download_user` (`user_id`, `occurred_at`, `id`, only where `(user_id IS NOT NULL)`)

### `file_history`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `occurred_at` | `timestamptz(0)` | no |  |  |
| `event` | `varchar(30)` | no |  |  |
| `file_info_id` | `integer` | no |  |  |
| `file_external_id` | `varchar(36)` | yes |  |  |
| `file_name` | `varchar(100)` | yes |  |  |
| `search_name` | `varchar(200)` | yes |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `file_details_external_id` | `varchar(36)` | yes |  |  |
| `version` | `integer` | yes |  |  |
| `file_extension` | `varchar(10)` | yes |  |  |
| `file_size` | `bigint` | yes |  |  |
| `folder_id` | `integer` | yes |  |  |
| `folder_title` | `varchar(1000)` | yes |  |  |
| `detail` | `varchar(1000)` | yes |  |  |
| `user_id` | `integer` | no |  |  |
| `username` | `varchar(150)` | no |  |  |
| `api_key_id` | `integer` | yes |  |  |
| `metadata_before` | `jsonb` | yes |  |  |
| `metadata_after` | `jsonb` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_file_history_api_key` `api_key_id` → `api_key` (`id`)
* **foreign key** `fk_file_history_user` `user_id` → `app_user` (`id`)
* **index** `fk_file_history_api_key` (`api_key_id`, `occurred_at`, `id`)
* **index** `fk_file_history_user` (`user_id`, `occurred_at`, `id`)
* **index** `ix_file_history_event` (`event`, `occurred_at`, `id`)
* **index** `ix_file_history_file` (`file_external_id`, `occurred_at`, `id`)
* **index** `ix_file_history_occurred_at` (`occurred_at`, `id`)
* **index** `ix_file_history_search_name_trgm` (`search_name`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))

### `file_info`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `file_name` | `varchar(100)` | no |  |  |
| `search_name` | `varchar(200)` | no |  |  |
| `code_name` | `varchar(300)` | no |  |  |
| `file_name_description` | `varchar(500)` | no |  |  |
| `description` | `varchar(1000)` | yes |  |  |
| `search_description` | `varchar(2000)` | yes |  |  |
| `file_link` | `varchar(1000)` | yes |  |  |
| `last_version` | `integer` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `enabled` | `integer` | no |  |  |
| `state` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | no |  |  |
| `updated_by` | `integer` | yes |  |  |
| `created_by_api_key_id` | `integer` | yes |  |  |
| `checked_out_by` | `integer` | yes |  |  |
| `checked_out_at` | `timestamptz(0)` | yes |  |  |
| `checked_out_expires_at` | `timestamptz(0)` | yes |  |  |
| `lock_token` | `varchar(64)` | yes |  |  |
| `lock_reason` | `varchar(250)` | yes |  |  |
| `search_hidden` | `boolean` | no | `false` |  |

* **primary key** `id`
* **unique** `uq_file_info_external_id` (`external_id`)
* **unique** `uq_file_info_name_per_folder` (`folder_id`, `upper(file_name)`)
* **foreign key** `fk_file_info_checked_out_by` `checked_out_by` → `app_user` (`id`), on delete set null
* **foreign key** `fk_file_info_created_by_api_key` `created_by_api_key_id` → `api_key` (`id`)
* **foreign key** `fk_file_info_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_file_info_folder` `folder_id` → `folder` (`id`)
* **foreign key** `fk_file_info_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_file_info_checked_out_by` (`checked_out_by`, only where `(checked_out_by IS NOT NULL)`)
* **index** `fk_file_info_created_by_api_key` (`created_by_api_key_id`)
* **index** `fk_file_info_created_by_user` (`created_by`)
* **index** `fk_file_info_updated_by_user` (`updated_by`)
* **index** `ix_file_info_checked_out_expires` (`checked_out_expires_at`, only where `(checked_out_by IS NOT NULL)`)
* **index** `ix_file_info_created_at` (`created_at`)
* **index** `ix_file_info_folder` (`folder_id`)
* **index** `ix_file_info_search_description_trgm` (`replace(search_description, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_file_info_search_name_trgm` (`replace(search_name, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_file_info_state` (`state`)

### `file_share_link`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `token_hash` | `varchar(64)` | no |  |  |
| `file_details_id` | `integer` | no |  |  |
| `expires_at` | `timestamptz(0)` | no |  |  |
| `password_hash` | `varchar(100)` | yes |  |  |
| `max_downloads` | `integer` | yes |  |  |
| `download_count` | `integer` | no | `0` |  |
| `failed_attempts` | `integer` | no | `0` |  |
| `locked_until` | `timestamptz(0)` | yes |  |  |
| `revoked_at` | `timestamptz(0)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `created_by` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_file_share_link_token` (`token_hash`)
* **foreign key** `fk_file_share_link_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_file_share_link_file_details` `file_details_id` → `file_details` (`id`), on delete cascade
* **index** `ix_file_share_link_created_by` (`created_by`)
* **index** `ix_file_share_link_file_details` (`file_details_id`)

### `file_storage_write`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `storage_key` | `varchar(1000)` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **index** `ix_file_storage_write_created_at` (`created_at`)

### `file_tag`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `file_info_id` | `integer` | no |  |  |
| `tag_id` | `integer` | no |  |  |

* **primary key** `file_info_id`, `tag_id`
* **foreign key** `fk_file_tag_file_info` `file_info_id` → `file_info` (`id`)
* **foreign key** `fk_file_tag_tag` `tag_id` → `tag` (`id`)
* **index** `ix_file_tag_tag` (`tag_id`)

### `file_webhook_response`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `rule_id` | `integer` | no |  |  |
| `file_info_id` | `integer` | no |  |  |
| `file_details_id` | `integer` | no |  |  |
| `status` | `varchar(20)` | no |  |  |
| `http_status` | `integer` | yes |  |  |
| `response_json` | `text` | yes |  |  |
| `error_message` | `varchar(1000)` | yes |  |  |
| `requested_by` | `integer` | no |  |  |
| `sent_at` | `timestamptz(0)` | yes |  |  |
| `completed_at` | `timestamptz(0)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_file_webhook_response_external_id` (`external_id`)
* **foreign key** `fk_fwhr_file_details` `file_details_id` → `file_details` (`id`), on delete cascade
* **foreign key** `fk_fwhr_file_info` `file_info_id` → `file_info` (`id`), on delete cascade
* **foreign key** `fk_fwhr_requested_by` `requested_by` → `app_user` (`id`)
* **foreign key** `fk_fwhr_rule` `rule_id` → `folder_webhook_rule` (`id`), on delete cascade
* **index** `fk_fwhr_file_details` (`file_details_id`)
* **index** `fk_fwhr_file_info` (`file_info_id`)
* **index** `fk_fwhr_requested_by` (`requested_by`)
* **index** `fk_fwhr_rule` (`rule_id`)

### `folder`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `parent_id` | `integer` | yes |  |  |
| `name` | `varchar(100)` | no |  |  |
| `search_name` | `varchar(200)` | no |  |  |
| `display_name` | `varchar(200)` | no |  |  |
| `search_display_name` | `varchar(400)` | no |  |  |
| `path` | `varchar(1000)` | no |  |  |
| `depth` | `integer` | no |  |  |
| `kind` | `varchar(30)` | no |  |  |
| `owner_user_id` | `integer` | yes |  |  |
| `tag_group_id` | `integer` | yes |  |  |
| `quota_bytes` | `bigint` | yes |  |  |
| `enabled` | `integer` | no |  |  |
| `state` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |
| `key_path` | `varchar(4000)` | no | `` |  |
| `metadata` | `jsonb` | yes |  |  |
| `content_reading` | `boolean` | yes |  |  |
| `content_reading_set_at` | `timestamptz(0)` | yes |  |  |
| `content_reading_set_by` | `integer` | yes |  |  |
| `class_id` | `integer` | yes |  |  |
| `class_path` | `varchar(1000)` | no | `/` |  |

* **primary key** `id`
* **unique** `uq_folder_owner_user` (`owner_user_id`)
* **unique** `uq_folder_sibling_name` (`parent_id`, `upper(name)`)
* **foreign key** `fk_folder_class` `class_id` → `folder_class` (`id`)
* **foreign key** `fk_folder_content_reading_set_by` `content_reading_set_by` → `app_user` (`id`), on delete set null
* **foreign key** `fk_folder_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_folder_owner_user` `owner_user_id` → `app_user` (`id`)
* **foreign key** `fk_folder_parent` `parent_id` → `folder` (`id`)
* **foreign key** `fk_folder_tag_group` `tag_group_id` → `tag_group` (`id`)
* **foreign key** `fk_folder_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_folder_created_by_user` (`created_by`)
* **index** `fk_folder_tag_group` (`tag_group_id`)
* **index** `fk_folder_updated_by_user` (`updated_by`)
* **index** `ix_folder_bucket_key_path` (`split_part(path, '/', 3)`, `key_path`, in byte order (`COLLATE "C"`))
* **index** `ix_folder_class_path` (`class_id`, `path`, for prefix `LIKE` (`varchar_pattern_ops`), only where `(class_id IS NOT NULL)`)
* **index** `ix_folder_content_reading` (`path`, only where `(content_reading IS NOT NULL)`)
* **index** `ix_folder_content_reading_set_by` (`content_reading_set_by`, only where `(content_reading_set_by IS NOT NULL)`)
* **index** `ix_folder_metadata` (`metadata`, GIN for containment `@>` (`jsonb_path_ops`))
* **index** `ix_folder_parent` (`parent_id`)
* **index** `ix_folder_parent_key_path` (`parent_id`, `key_path`, in byte order (`COLLATE "C"`))
* **index** `ix_folder_path` (`path`, for prefix `LIKE` (`varchar_pattern_ops`))
* **index** `ix_folder_search_display_name_trgm` (`replace(search_display_name, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_folder_search_name_trgm` (`replace(search_name, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_folder_undescribed` (`parent_id`, `created_at`, `id`, only where `(metadata IS NULL)`)

### `folder_class`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `name` | `varchar(100)` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `container_only` | `boolean` | no | `false` |  |
| `other_children` | `varchar(10)` | no | `NONE` |  |
| `other_children_class_id` | `integer` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_folder_class_name` (`upper(name)`)
* **foreign key** `fk_folder_class_created_by` `created_by` → `app_user` (`id`)
* **foreign key** `fk_folder_class_other_class` `other_children_class_id` → `folder_class` (`id`)
* **foreign key** `fk_folder_class_updated_by` `updated_by` → `app_user` (`id`)
* **index** `ix_folder_class_created_by` (`created_by`)
* **index** `ix_folder_class_other_class` (`other_children_class_id`, only where `(other_children_class_id IS NOT NULL)`)
* **index** `ix_folder_class_updated_by` (`updated_by`)

### `folder_class_child`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `class_id` | `integer` | no |  |  |
| `name` | `varchar(100)` | no |  |  |
| `display_name` | `varchar(200)` | no |  |  |
| `child_class_id` | `integer` | yes |  |  |
| `position` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_folder_class_child_name` (`class_id`, `upper(name)`)
* **foreign key** `fk_folder_class_child_child_class` `child_class_id` → `folder_class` (`id`)
* **foreign key** `fk_folder_class_child_class` `class_id` → `folder_class` (`id`), on delete cascade
* **index** `ix_folder_class_child_child_class` (`child_class_id`)

### `folder_metadata_change`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `occurred_at` | `timestamptz(0)` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `folder_title` | `varchar(1000)` | yes |  |  |
| `metadata_before` | `jsonb` | yes |  |  |
| `metadata_after` | `jsonb` | yes |  |  |
| `user_id` | `integer` | no |  |  |
| `username` | `varchar(150)` | no |  |  |
| `api_key_id` | `integer` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_folder_metadata_change_api_key` `api_key_id` → `api_key` (`id`)
* **foreign key** `fk_folder_metadata_change_user` `user_id` → `app_user` (`id`)
* **index** `fk_folder_metadata_change_api_key` (`api_key_id`)
* **index** `fk_folder_metadata_change_user` (`user_id`)
* **index** `ix_folder_metadata_change_folder` (`folder_id`, `occurred_at`, `id`)

### `folder_webhook_rule`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `name` | `varchar(120)` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `include_subfolders` | `boolean` | no | `false` |  |
| `url` | `varchar(2000)` | no |  |  |
| `signing_secret` | `varchar(2000)` | yes |  |  |
| `auth_header_name` | `varchar(200)` | yes |  |  |
| `auth_header_value` | `varchar(6000)` | yes |  |  |
| `timeout_seconds` | `integer` | no | `30` |  |
| `enabled` | `boolean` | no | `true` |  |
| `created_by` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | no |  |  |
| `min_bytes` | `bigint` | yes |  |  |
| `max_bytes` | `bigint` | yes |  |  |
| `actor_role_id` | `integer` | yes |  |  |
| `actor_unit_id` | `integer` | yes |  |  |
| `extensions` | `varchar(300)` | no | `` |  |
| `upload_kind` | `varchar(20)` | no | `ALL` |  |

* **primary key** `id`
* **unique** `uq_folder_webhook_rule_external_id` (`external_id`)
* **foreign key** `fk_fwr_created_by` `created_by` → `app_user` (`id`)
* **foreign key** `fk_fwr_folder` `folder_id` → `folder` (`id`), on delete cascade
* **foreign key** `folder_webhook_rule_actor_role_id_fkey` `actor_role_id` → `role` (`id`)
* **foreign key** `folder_webhook_rule_actor_unit_id_fkey` `actor_unit_id` → `org_unit` (`id`)
* **index** `fk_fwr_created_by` (`created_by`)
* **index** `fk_fwr_folder` (`folder_id`)
* **index** `ix_folder_webhook_rule_actor_role` (`actor_role_id`, only where `(actor_role_id IS NOT NULL)`)
* **index** `ix_folder_webhook_rule_actor_unit` (`actor_unit_id`, only where `(actor_unit_id IS NOT NULL)`)
* **index** `ix_fwr_enabled` (`enabled`)

### `ims_action_case`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `case_type` | `varchar(32)` | no |  |  |
| `severity` | `varchar(16)` | no | `NONE` |  |
| `priority` | `varchar(16)` | no | `MEDIUM` |  |
| `title` | `varchar(250)` | no |  |  |
| `problem_statement` | `varchar(4000)` | no |  |  |
| `immediate_correction` | `varchar(2000)` | yes |  |  |
| `owner_unit_id` | `integer` | yes |  |  |
| `owner_user_id` | `integer` | no |  |  |
| `review_decision` | `varchar(32)` | yes |  |  |
| `review_note` | `varchar(1000)` | yes |  |  |
| `moc_required` | `boolean` | no | `false` |  |
| `effectiveness_criteria` | `varchar(2000)` | yes |  |  |
| `due_date` | `date` | yes |  |  |
| `status` | `varchar(32)` | no |  |  |
| `confidentiality` | `varchar(32)` | no | `ORDINARY` |  |
| `closed_at` | `timestamptz(0)` | yes |  |  |
| `closed_by_user_id` | `integer` | yes |  |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `search_key` | `text` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_ac_code_upper` (`upper(code)`)
* **unique** `uq_ims_ac_external_id` (`external_id`)
* **foreign key** `fk_ims_ac_closed_by` `closed_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ac_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ac_owner` `owner_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ac_unit` `owner_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_ac_closed_by` (`closed_by_user_id`)
* **index** `fk_ims_ac_created_by` (`created_by_user_id`)
* **index** `ix_ims_ac_created` (`created_at`, `id`)
* **index** `ix_ims_ac_owner` (`owner_user_id`)
* **index** `ix_ims_ac_search_key_trgm` (`search_key`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_ims_ac_status_due` (`status`, `due_date`)
* **index** `ix_ims_ac_unit` (`owner_unit_id`)

### `ims_action_case_source`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `action_case_id` | `integer` | no |  |  |
| `source_type` | `varchar(32)` | no |  |  |
| `source_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_acs_source` (`source_type`, `source_id`)
* **foreign key** `fk_ims_acs_case` `action_case_id` → `ims_action_case` (`id`), on delete cascade
* **index** `ix_ims_acs_case` (`action_case_id`)

### `ims_audit_programme`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `jalali_year` | `integer` | no |  |  |
| `audit_type` | `varchar(20)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `scope` | `varchar(2000)` | yes |  |  |
| `objectives` | `varchar(2000)` | yes |  |  |
| `owner_unit_id` | `integer` | yes |  |  |
| `coordinator_user_id` | `integer` | no |  |  |
| `status` | `varchar(32)` | no |  |  |
| `confidentiality` | `varchar(32)` | no | `ORDINARY` |  |
| `planned_start_date` | `date` | yes |  |  |
| `planned_end_date` | `date` | yes |  |  |
| `approved_by_user_id` | `integer` | yes |  |  |
| `approved_at` | `timestamptz(0)` | yes |  |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `search_key` | `text` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_ap_code_upper` (`upper(code)`)
* **unique** `uq_ims_ap_external_id` (`external_id`)
* **foreign key** `fk_ims_ap_approved_by` `approved_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ap_coordinator` `coordinator_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ap_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ap_unit` `owner_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_ap_approved_by` (`approved_by_user_id`)
* **index** `fk_ims_ap_coordinator` (`coordinator_user_id`)
* **index** `fk_ims_ap_created_by` (`created_by_user_id`)
* **index** `ix_ims_ap_search_key_trgm` (`search_key`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_ims_ap_unit` (`owner_unit_id`)
* **index** `ix_ims_ap_year_status` (`jalali_year`, `status`)

### `ims_audit_report_revision`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `session_id` | `integer` | no |  |  |
| `revision_number` | `integer` | no |  |  |
| `form_code` | `varchar(64)` | no |  |  |
| `snapshot_json` | `jsonb` | no |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `reason` | `varchar(500)` | yes |  |  |
| `issued_by_user_id` | `integer` | no |  |  |
| `issued_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_arr_external_id` (`external_id`)
* **unique** `uq_ims_arr_session_rev` (`session_id`, `revision_number`)
* **foreign key** `fk_ims_arr_file_details` `file_details_id` → `file_details` (`id`)
* **foreign key** `fk_ims_arr_file_info` `file_info_id` → `file_info` (`id`)
* **foreign key** `fk_ims_arr_issued_by` `issued_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_arr_session` `session_id` → `ims_audit_session` (`id`)
* **index** `fk_ims_arr_file_details` (`file_details_id`)
* **index** `fk_ims_arr_file_info` (`file_info_id`)
* **index** `fk_ims_arr_issued_by` (`issued_by_user_id`)
* **index** `ix_ims_arr_session` (`session_id`)

### `ims_audit_session`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `programme_id` | `integer` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `audited_unit_id` | `integer` | yes |  |  |
| `lead_auditor_user_id` | `integer` | no |  |  |
| `standard_edition_id` | `integer` | yes |  |  |
| `status` | `varchar(32)` | no |  |  |
| `confidentiality` | `varchar(32)` | no | `ORDINARY` |  |
| `planned_date` | `date` | yes |  |  |
| `actual_date` | `date` | yes |  |  |
| `summary` | `varchar(2000)` | yes |  |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_ims_as_code_upper` (`upper(code)`)
* **unique** `uq_ims_as_external_id` (`external_id`)
* **foreign key** `fk_ims_as_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_as_edition` `standard_edition_id` → `ims_standard_edition` (`id`)
* **foreign key** `fk_ims_as_lead` `lead_auditor_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_as_programme` `programme_id` → `ims_audit_programme` (`id`)
* **foreign key** `fk_ims_as_unit` `audited_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_as_created_by` (`created_by_user_id`)
* **index** `fk_ims_as_edition` (`standard_edition_id`)
* **index** `fk_ims_as_lead` (`lead_auditor_user_id`)
* **index** `ix_ims_as_programme` (`programme_id`)
* **index** `ix_ims_as_unit` (`audited_unit_id`)

### `ims_auditor_assignment`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `session_id` | `integer` | no |  |  |
| `user_id` | `integer` | yes |  |  |
| `external_auditor_name` | `varchar(200)` | yes |  |  |
| `role` | `varchar(20)` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_ims_aa_session` `session_id` → `ims_audit_session` (`id`), on delete cascade
* **foreign key** `fk_ims_aa_user` `user_id` → `app_user` (`id`)
* **index** `ix_ims_aa_session` (`session_id`)
* **index** `ix_ims_aa_user` (`user_id`, only where `(user_id IS NOT NULL)`)

### `ims_clause`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `edition_id` | `integer` | no |  |  |
| `parent_id` | `integer` | yes |  |  |
| `code` | `varchar(64)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `description` | `varchar(1000)` | yes |  |  |
| `active` | `boolean` | no | `true` |  |

* **primary key** `id`
* **unique** `uq_ims_clause_edition_code_upper` (`edition_id`, `upper(code)`)
* **unique** `uq_ims_clause_edition_id` (`edition_id`, `id`)
* **foreign key** `fk_ims_clause_edition` `edition_id` → `ims_standard_edition` (`id`)
* **foreign key** `fk_ims_clause_parent` `parent_id` → `ims_clause` (`id`)
* **index** `ix_ims_clause_edition` (`edition_id`)
* **index** `ix_ims_clause_parent` (`parent_id`)

### `ims_controlled_document`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `document_type` | `varchar(24)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `owner_unit_id` | `integer` | yes |  |  |
| `folder_id` | `integer` | yes |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `review_cycle_months` | `integer` | no | `12` |  |
| `next_review_date` | `date` | yes |  |  |
| `status` | `varchar(24)` | no |  |  |
| `confidentiality` | `varchar(32)` | no | `ORDINARY` |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `search_key` | `text` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_cd_code_upper` (`upper(code)`)
* **unique** `uq_ims_cd_external_id` (`external_id`)
* **foreign key** `fk_ims_cd_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_cd_file_info` `file_info_id` → `file_info` (`id`)
* **foreign key** `fk_ims_cd_folder` `folder_id` → `folder` (`id`)
* **foreign key** `fk_ims_cd_unit` `owner_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_cd_created_by` (`created_by_user_id`)
* **index** `ix_ims_cd_created` (`created_at`, `id`)
* **index** `ix_ims_cd_file_info` (`file_info_id`)
* **index** `ix_ims_cd_folder` (`folder_id`)
* **index** `ix_ims_cd_search_key_trgm` (`search_key`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))
* **index** `ix_ims_cd_status_review` (`status`, `next_review_date`)
* **index** `ix_ims_cd_unit` (`owner_unit_id`)

### `ims_document_approval_step`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `revision_id` | `integer` | no |  |  |
| `review_cycle` | `integer` | no | `1` |  |
| `step_order` | `integer` | no | `1` |  |
| `role_label` | `varchar(120)` | no |  |  |
| `approver_user_id` | `integer` | no |  |  |
| `status` | `varchar(20)` | no |  |  |
| `decision_comment` | `varchar(2000)` | yes |  |  |
| `decided_at` | `timestamptz(0)` | yes |  |  |
| `decided_by_user_id` | `integer` | yes |  |  |
| `replaced_by_user_id` | `integer` | yes |  |  |
| `change_reason` | `varchar(1000)` | yes |  |  |
| `work_task_id` | `integer` | yes |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `stage_number` | `integer` | no | `1` |  |
| `stage_rule` | `varchar(10)` | no | `ALL` |  |

* **primary key** `id`
* **unique** `uq_ims_das_external_id` (`external_id`)
* **foreign key** `fk_ims_das_approver` `approver_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_das_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_das_decided_by` `decided_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_das_replaced_by` `replaced_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_das_revision` `revision_id` → `ims_document_revision` (`id`), on delete cascade
* **foreign key** `fk_ims_das_work_task` `work_task_id` → `work_task` (`id`), on delete set null
* **index** `fk_ims_das_created_by` (`created_by_user_id`)
* **index** `fk_ims_das_decided_by` (`decided_by_user_id`)
* **index** `fk_ims_das_replaced_by` (`replaced_by_user_id`)
* **index** `fk_ims_das_work_task` (`work_task_id`)
* **index** `ix_ims_das_approver_status` (`approver_user_id`, `status`)
* **index** `ix_ims_das_revision_cycle` (`revision_id`, `review_cycle`, `step_order`, `id`)

### `ims_document_link`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `subject_type` | `varchar(50)` | no |  |  |
| `subject_id` | `integer` | no |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `purpose` | `varchar(32)` | no |  |  |
| `raw_reference` | `varchar(300)` | yes |  |  |
| `note` | `varchar(500)` | yes |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_doc_link_external_id` (`external_id`)
* **foreign key** `fk_ims_doc_link_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_doc_link_file_details` `file_details_id` → `file_details` (`id`)
* **foreign key** `fk_ims_doc_link_file_info` `file_info_id` → `file_info` (`id`)
* **index** `fk_ims_doc_link_created_by` (`created_by_user_id`)
* **index** `ix_ims_doc_link_file_details` (`file_details_id`, only where `(file_details_id IS NOT NULL)`)
* **index** `ix_ims_doc_link_file_info` (`file_info_id`, only where `(file_info_id IS NOT NULL)`)
* **index** `ix_ims_doc_link_subject` (`subject_type`, `subject_id`)

### `ims_document_revision`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `document_id` | `integer` | no |  |  |
| `revision_number` | `integer` | no |  |  |
| `revision_label` | `varchar(32)` | no |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `change_summary` | `varchar(2000)` | yes |  |  |
| `status` | `varchar(24)` | no |  |  |
| `effective_from` | `date` | yes |  |  |
| `superseded_at` | `timestamptz(0)` | yes |  |  |
| `approved_by_user_id` | `integer` | yes |  |  |
| `approved_at` | `timestamptz(0)` | yes |  |  |
| `published_by_user_id` | `integer` | yes |  |  |
| `published_at` | `timestamptz(0)` | yes |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `review_cycle` | `integer` | no | `1` |  |
| `returned_reason` | `varchar(1000)` | yes |  |  |
| `signed_file_info_id` | `integer` | yes |  |  |
| `signed_file_details_id` | `integer` | yes |  |  |
| `approval_mode` | `varchar(16)` | no | `SEQUENTIAL` |  |

* **primary key** `id`
* **unique** `uq_ims_dr_doc_rev` (`document_id`, `revision_number`)
* **unique** `uq_ims_dr_external_id` (`external_id`)
* **unique** `uq_ims_dr_one_effective` (`document_id`, only where `((status)::text = 'EFFECTIVE'::text)`)
* **foreign key** `fk_ims_dr_approved_by` `approved_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_dr_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_dr_document` `document_id` → `ims_controlled_document` (`id`), on delete cascade
* **foreign key** `fk_ims_dr_file_details` `file_details_id` → `file_details` (`id`)
* **foreign key** `fk_ims_dr_published_by` `published_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_dr_signed_file_details` `signed_file_details_id` → `file_details` (`id`), on delete set null
* **foreign key** `fk_ims_dr_signed_file_info` `signed_file_info_id` → `file_info` (`id`), on delete set null
* **index** `fk_ims_dr_approved_by` (`approved_by_user_id`)
* **index** `fk_ims_dr_created_by` (`created_by_user_id`)
* **index** `fk_ims_dr_published_by` (`published_by_user_id`)
* **index** `ix_ims_dr_document` (`document_id`)
* **index** `ix_ims_dr_file_details` (`file_details_id`, only where `(file_details_id IS NOT NULL)`)
* **index** `ix_ims_dr_signed_file_details` (`signed_file_details_id`, only where `(signed_file_details_id IS NOT NULL)`)
* **index** `ix_ims_dr_signed_file_info` (`signed_file_info_id`, only where `(signed_file_info_id IS NOT NULL)`)

### `ims_effectiveness_assessment`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `action_case_id` | `integer` | no |  |  |
| `round_number` | `integer` | no |  |  |
| `due_date` | `date` | yes |  |  |
| `criteria` | `varchar(2000)` | yes |  |  |
| `decision` | `varchar(24)` | no |  |  |
| `score_percent` | `integer` | yes |  |  |
| `assessor_user_id` | `integer` | no |  |  |
| `notes` | `varchar(2000)` | yes |  |  |
| `assessed_at` | `timestamptz(0)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_ea_case_round` (`action_case_id`, `round_number`)
* **foreign key** `fk_ims_ea_assessor` `assessor_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ea_case` `action_case_id` → `ims_action_case` (`id`), on delete cascade
* **index** `fk_ims_ea_assessor` (`assessor_user_id`)
* **index** `ix_ims_ea_case` (`action_case_id`)

### `ims_finding`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `session_id` | `integer` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `finding_type` | `varchar(20)` | no |  |  |
| `audited_unit_id` | `integer` | yes |  |  |
| `edition_id` | `integer` | yes |  |  |
| `clause_id` | `integer` | yes |  |  |
| `title` | `varchar(250)` | no |  |  |
| `description` | `varchar(4000)` | no |  |  |
| `requirement_text` | `varchar(2000)` | yes |  |  |
| `objective_evidence` | `varchar(2000)` | yes |  |  |
| `status` | `varchar(32)` | no |  |  |
| `confidentiality` | `varchar(32)` | no | `ORDINARY` |  |
| `reviewer_user_id` | `integer` | yes |  |  |
| `review_note` | `varchar(1000)` | yes |  |  |
| `reviewed_at` | `timestamptz(0)` | yes |  |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_ims_finding_code_upper` (`upper(code)`)
* **unique** `uq_ims_finding_external_id` (`external_id`)
* **foreign key** `fk_ims_finding_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_finding_edition_clause` `edition_id`, `clause_id` → `ims_clause` (`edition_id`, `id`)
* **foreign key** `fk_ims_finding_reviewer` `reviewer_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_finding_session` `session_id` → `ims_audit_session` (`id`)
* **foreign key** `fk_ims_finding_unit` `audited_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_finding_created_by` (`created_by_user_id`)
* **index** `fk_ims_finding_reviewer` (`reviewer_user_id`)
* **index** `ix_ims_finding_clause` (`edition_id`, `clause_id`)
* **index** `ix_ims_finding_session` (`session_id`)
* **index** `ix_ims_finding_unit` (`audited_unit_id`)

### `ims_form_submission`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `submission_code` | `varchar(64)` | no |  |  |
| `template_version_id` | `integer` | no |  |  |
| `controlled_document_id` | `integer` | yes |  |  |
| `title` | `varchar(250)` | no |  |  |
| `data_json` | `jsonb` | no |  |  |
| `generated_file_info_id` | `integer` | yes |  |  |
| `generated_file_details_id` | `integer` | yes |  |  |
| `status` | `varchar(24)` | no |  |  |
| `submitted_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_ims_fs_code_upper` (`upper(submission_code)`)
* **unique** `uq_ims_fs_external_id` (`external_id`)
* **foreign key** `fk_ims_fs_cdoc` `controlled_document_id` → `ims_controlled_document` (`id`)
* **foreign key** `fk_ims_fs_gen_file` `generated_file_info_id` → `file_info` (`id`)
* **foreign key** `fk_ims_fs_gen_rev` `generated_file_details_id` → `file_details` (`id`)
* **foreign key** `fk_ims_fs_submitted_by` `submitted_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_fs_tpl_ver` `template_version_id` → `ims_form_template_version` (`id`)
* **index** `fk_ims_fs_submitted_by` (`submitted_by_user_id`)
* **index** `ix_ims_fs_cdoc` (`controlled_document_id`)
* **index** `ix_ims_fs_gen_file` (`generated_file_info_id`, only where `(generated_file_info_id IS NOT NULL)`)
* **index** `ix_ims_fs_gen_rev` (`generated_file_details_id`, only where `(generated_file_details_id IS NOT NULL)`)
* **index** `ix_ims_fs_tpl_ver` (`template_version_id`)

### `ims_form_template`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `template_key` | `varchar(64)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `description` | `varchar(1000)` | yes |  |  |
| `document_type` | `varchar(24)` | no |  |  |
| `target_folder_id` | `integer` | yes |  |  |
| `owner_unit_id` | `integer` | yes |  |  |
| `active` | `boolean` | no | `true` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_ims_ft_external_id` (`external_id`)
* **unique** `uq_ims_ft_key_upper` (`upper(template_key)`)
* **foreign key** `fk_ims_ft_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ft_folder` `target_folder_id` → `folder` (`id`)
* **foreign key** `fk_ims_ft_unit` `owner_unit_id` → `org_unit` (`id`)
* **index** `fk_ims_ft_created_by` (`created_by_user_id`)
* **index** `ix_ims_ft_folder` (`target_folder_id`)
* **index** `ix_ims_ft_unit` (`owner_unit_id`)

### `ims_form_template_version`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `template_id` | `integer` | no |  |  |
| `version_number` | `integer` | no |  |  |
| `schema_json` | `jsonb` | no |  |  |
| `docx_file_info_id` | `integer` | yes |  |  |
| `docx_file_details_id` | `integer` | yes |  |  |
| `placeholders_json` | `jsonb` | yes |  |  |
| `status` | `varchar(24)` | no |  |  |
| `published_by_user_id` | `integer` | yes |  |  |
| `published_at` | `timestamptz(0)` | yes |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_ftv_external_id` (`external_id`)
* **unique** `uq_ims_ftv_template_ver` (`template_id`, `version_number`)
* **foreign key** `fk_ims_ftv_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ftv_docx_file` `docx_file_info_id` → `file_info` (`id`)
* **foreign key** `fk_ims_ftv_docx_rev` `docx_file_details_id` → `file_details` (`id`)
* **foreign key** `fk_ims_ftv_published_by` `published_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_ftv_template` `template_id` → `ims_form_template` (`id`), on delete cascade
* **index** `fk_ims_ftv_created_by` (`created_by_user_id`)
* **index** `fk_ims_ftv_published_by` (`published_by_user_id`)
* **index** `ix_ims_ftv_docx_file` (`docx_file_info_id`, only where `(docx_file_info_id IS NOT NULL)`)
* **index** `ix_ims_ftv_docx_rev` (`docx_file_details_id`, only where `(docx_file_details_id IS NOT NULL)`)
* **index** `ix_ims_ftv_template` (`template_id`)

### `ims_holiday`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `holiday_date` | `date` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_holiday_date` (`holiday_date`)
* **foreign key** `fk_ims_holiday_created_by` `created_by_user_id` → `app_user` (`id`)
* **index** `fk_ims_holiday_created_by` (`created_by_user_id`)

### `ims_lookup`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `category` | `varchar(64)` | no |  |  |
| `stable_key` | `varchar(64)` | no |  |  |
| `label_fa` | `varchar(200)` | no |  |  |
| `label_en` | `varchar(200)` | yes |  |  |
| `sort_order` | `integer` | no | `0` |  |
| `active` | `boolean` | no | `true` |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_lookup_cat_key_upper` (`upper(category)`, `upper(stable_key)`)
* **index** `ix_ims_lookup_cat_active` (`category`, `active`, `sort_order`)

### `ims_number_sequence`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `scope_key` | `varchar(100)` | no |  |  |
| `last_value` | `bigint` | no | `0` |  |
| `updated_at` | `timestamptz(0)` | no |  |  |

* **primary key** `scope_key`

### `ims_record_event`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `subject_type` | `varchar(50)` | no |  |  |
| `subject_id` | `integer` | no |  |  |
| `command` | `varchar(64)` | no |  |  |
| `from_state` | `varchar(40)` | yes |  |  |
| `to_state` | `varchar(40)` | yes |  |  |
| `actor_user_id` | `integer` | no |  |  |
| `reason` | `varchar(1000)` | yes |  |  |
| `changes_json` | `jsonb` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_ims_event_actor` `actor_user_id` → `app_user` (`id`)
* **index** `fk_ims_event_actor` (`actor_user_id`)
* **index** `ix_ims_event_subject` (`subject_type`, `subject_id`, `created_at`)

### `ims_role_unit_grant`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `role_id` | `integer` | no |  |  |
| `org_unit_id` | `integer` | no |  |  |
| `include_below` | `boolean` | no | `true` |  |
| `verb` | `varchar(16)` | no |  |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_rug_role_unit_verb` (`role_id`, `org_unit_id`, `verb`)
* **foreign key** `fk_ims_rug_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_rug_role` `role_id` → `role` (`id`), on delete cascade
* **foreign key** `fk_ims_rug_unit` `org_unit_id` → `org_unit` (`id`), on delete cascade
* **index** `fk_ims_rug_created_by` (`created_by_user_id`)
* **index** `ix_ims_rug_role` (`role_id`)
* **index** `ix_ims_rug_unit` (`org_unit_id`)

### `ims_root_cause`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `action_case_id` | `integer` | no |  |  |
| `method` | `varchar(64)` | no |  |  |
| `analysis_text` | `varchar(4000)` | no |  |  |
| `author_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_ims_rc_author` `author_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_rc_case` `action_case_id` → `ims_action_case` (`id`), on delete cascade
* **index** `fk_ims_rc_author` (`author_user_id`)
* **index** `ix_ims_rc_case` (`action_case_id`)

### `ims_standard`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `description` | `varchar(1000)` | yes |  |  |
| `active` | `boolean` | no | `true` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_standard_code_upper` (`upper(code)`)
* **unique** `uq_ims_standard_external_id` (`external_id`)
* **foreign key** `fk_ims_standard_created_by` `created_by_user_id` → `app_user` (`id`)
* **index** `fk_ims_standard_created_by` (`created_by_user_id`)

### `ims_standard_edition`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `standard_id` | `integer` | no |  |  |
| `edition_code` | `varchar(64)` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `active` | `boolean` | no | `true` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_edition_external_id` (`external_id`)
* **unique** `uq_ims_edition_std_code_upper` (`standard_id`, `upper(edition_code)`)
* **foreign key** `fk_ims_edition_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_edition_standard` `standard_id` → `ims_standard` (`id`)
* **index** `fk_ims_edition_created_by` (`created_by_user_id`)
* **index** `ix_ims_edition_standard` (`standard_id`)

### `ims_user_signature`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `user_id` | `integer` | no |  |  |
| `display_title` | `varchar(150)` | yes |  |  |
| `content_type` | `varchar(50)` | no |  |  |
| `image_bytes` | `bytea` | no |  |  |
| `updated_by_user_id` | `integer` | no |  |  |
| `updated_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_ims_us_user` (`user_id`)
* **foreign key** `fk_ims_us_updated_by` `updated_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_ims_us_user` `user_id` → `app_user` (`id`), on delete cascade
* **index** `fk_ims_us_updated_by` (`updated_by_user_id`)

### `legal_hold`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `title` | `varchar(200)` | no |  |  |
| `reason` | `varchar(1000)` | no |  |  |
| `placed_at` | `timestamptz(0)` | no |  |  |
| `placed_by` | `integer` | no |  |  |
| `released_at` | `timestamptz(0)` | yes |  |  |
| `released_by` | `integer` | yes |  |  |
| `release_note` | `varchar(1000)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_legal_hold_placed_by` `placed_by` → `app_user` (`id`)
* **foreign key** `fk_legal_hold_released_by` `released_by` → `app_user` (`id`)
* **index** `ix_legal_hold_placed_by` (`placed_by`)
* **index** `ix_legal_hold_released_by` (`released_by`)

### `legal_hold_item`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `hold_id` | `integer` | no |  |  |
| `folder_id` | `integer` | yes |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `title` | `varchar(1200)` | no |  |  |
| `added_at` | `timestamptz(0)` | no |  |  |
| `added_by` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_legal_hold_item_file` (`hold_id`, `file_info_id`, only where `(file_info_id IS NOT NULL)`)
* **unique** `uq_legal_hold_item_folder` (`hold_id`, `folder_id`, only where `(folder_id IS NOT NULL)`)
* **foreign key** `fk_legal_hold_item_added_by` `added_by` → `app_user` (`id`)
* **foreign key** `fk_legal_hold_item_file` `file_info_id` → `file_info` (`id`), on delete set null
* **foreign key** `fk_legal_hold_item_folder` `folder_id` → `folder` (`id`), on delete set null
* **foreign key** `fk_legal_hold_item_hold` `hold_id` → `legal_hold` (`id`)
* **index** `ix_legal_hold_item_added_by` (`added_by`)
* **index** `ix_legal_hold_item_file` (`file_info_id`, only where `(file_info_id IS NOT NULL)`)
* **index** `ix_legal_hold_item_folder` (`folder_id`, only where `(folder_id IS NOT NULL)`)

### `notification`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `recipient_user_id` | `integer` | no |  |  |
| `kind` | `varchar(50)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `body` | `varchar(1000)` | yes |  |  |
| `subject_type` | `varchar(50)` | yes |  |  |
| `subject_id` | `integer` | yes |  |  |
| `link_url` | `varchar(500)` | yes |  |  |
| `dedupe_key` | `varchar(200)` | yes |  |  |
| `is_read` | `boolean` | no | `false` |  |
| `read_at` | `timestamptz(0)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_notification_dedupe_key` (`dedupe_key`, only where `(dedupe_key IS NOT NULL)`)
* **unique** `uq_notification_external_id` (`external_id`)
* **foreign key** `fk_notification_recipient` `recipient_user_id` → `app_user` (`id`), on delete cascade
* **index** `ix_notification_created_at` (`created_at`)
* **index** `ix_notification_recipient_unread` (`recipient_user_id`, `is_read`, `created_at`)

### `org_unit`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `code` | `varchar(64)` | no |  |  |
| `name` | `varchar(200)` | no |  |  |
| `parent_id` | `integer` | yes |  |  |
| `path` | `varchar(500)` | no |  |  |
| `depth` | `integer` | no | `0` |  |
| `active` | `boolean` | no | `true` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `supervisor_user_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_org_unit_code_upper` (`upper(code)`)
* **unique** `uq_org_unit_external_id` (`external_id`)
* **foreign key** `fk_org_unit_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_org_unit_parent` `parent_id` → `org_unit` (`id`)
* **foreign key** `fk_org_unit_supervisor` `supervisor_user_id` → `app_user` (`id`), on delete set null
* **index** `fk_org_unit_created_by` (`created_by_user_id`)
* **index** `fk_org_unit_supervisor` (`supervisor_user_id`)
* **index** `ix_org_unit_parent` (`parent_id`)
* **index** `ix_org_unit_path` (`path`)

### `permission`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `permission_name` | `varchar(100)` | no |  |  |
| `description` | `varchar(1500)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_permission_permission` (`permission_name`)

### `permission_role`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `role_id` | `integer` | no |  |  |
| `permission_id` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_permission_role` (`role_id`, `permission_id`)
* **foreign key** `fk_permission_role_permission_id` `permission_id` → `permission` (`id`)
* **foreign key** `fk_permission_role_role_id` `role_id` → `role` (`id`)
* **index** `fk_permission_role_permission_id` (`permission_id`)

### `retention_rule`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `title` | `varchar(200)` | no |  |  |
| `folder_id` | `integer` | yes |  |  |
| `class_id` | `integer` | yes |  |  |
| `keep_months` | `integer` | no |  |  |
| `note` | `varchar(1000)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `created_by` | `integer` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_retention_rule_class` `class_id` → `folder_class` (`id`)
* **foreign key** `fk_retention_rule_created_by` `created_by` → `app_user` (`id`)
* **foreign key** `fk_retention_rule_folder` `folder_id` → `folder` (`id`), on delete cascade
* **foreign key** `fk_retention_rule_updated_by` `updated_by` → `app_user` (`id`)
* **index** `ix_retention_rule_class` (`class_id`)
* **index** `ix_retention_rule_created_by` (`created_by`)
* **index** `ix_retention_rule_folder` (`folder_id`)
* **index** `ix_retention_rule_updated_by` (`updated_by`)

### `role`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `role_name` | `varchar(100)` | no |  |  |

* **primary key** `id`
* **unique** `uq_role_role_name` (`upper(role_name)`)

### `role_class_grant`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `role_id` | `integer` | no |  |  |
| `class_id` | `integer` | no |  |  |
| `permission` | `varchar(10)` | no |  |  |
| `scope_folder_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_role_class_grant` (`role_id`, `class_id`, `COALESCE(scope_folder_id, 0)`)
* **foreign key** `fk_role_class_grant_class` `class_id` → `folder_class` (`id`)
* **foreign key** `fk_role_class_grant_role` `role_id` → `role` (`id`), on delete cascade
* **foreign key** `fk_role_class_grant_scope` `scope_folder_id` → `folder` (`id`), on delete cascade
* **index** `ix_role_class_grant_class` (`class_id`)
* **index** `ix_role_class_grant_scope` (`scope_folder_id`, only where `(scope_folder_id IS NOT NULL)`)

### `role_folder`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `role_id` | `integer` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `permission` | `varchar(10)` | no | `READ` |  |

* **primary key** `role_id`, `folder_id`
* **foreign key** `fk_role_folder_folder` `folder_id` → `folder` (`id`), on delete cascade
* **foreign key** `fk_role_folder_role` `role_id` → `role` (`id`), on delete cascade
* **index** `fk_role_folder_folder` (`folder_id`)
* **index** `ix_role_folder_role` (`role_id`)

### `s3_multipart_part`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `upload_id` | `bigint` | no |  |  |
| `part_number` | `integer` | no |  |  |
| `file_name` | `varchar(100)` | no |  |  |
| `size` | `bigint` | no |  |  |
| `md5` | `varchar(32)` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `upload_id`, `part_number`
* **foreign key** `fk_s3_multipart_part_upload` `upload_id` → `s3_multipart_upload` (`id`), on delete cascade

### `s3_multipart_upload`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `bigint` | no |  | identity |
| `upload_id` | `varchar(64)` | no |  |  |
| `api_key_id` | `integer` | no |  |  |
| `user_id` | `integer` | no |  |  |
| `bucket` | `varchar(255)` | no |  |  |
| `object_key` | `varchar(1024)` | no |  |  |
| `content_type` | `varchar(255)` | yes |  |  |
| `metadata` | `jsonb` | yes |  |  |
| `max_bytes` | `bigint` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_s3_multipart_upload_upload_id` (`upload_id`)
* **foreign key** `fk_s3_multipart_upload_api_key` `api_key_id` → `api_key` (`id`), on delete cascade
* **foreign key** `fk_s3_multipart_upload_user` `user_id` → `app_user` (`id`), on delete cascade
* **index** `fk_s3_multipart_upload_api_key` (`api_key_id`, `bucket`, `object_key`, `id`)
* **index** `fk_s3_multipart_upload_user` (`user_id`)
* **index** `ix_s3_multipart_upload_created_at` (`created_at`)

### `sign_in_event`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `bigint` | no |  | identity |
| `occurred_at` | `timestamptz(3)` | no |  |  |
| `event` | `varchar(20)` | no |  |  |
| `channel` | `varchar(10)` | no |  |  |
| `username` | `varchar(150)` | yes |  |  |
| `user_id` | `integer` | yes |  |  |
| `address` | `varchar(45)` | yes |  |  |
| `user_agent` | `varchar(300)` | yes |  |  |
| `reason` | `varchar(20)` | yes |  |  |
| `session_handle` | `varchar(64)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_sign_in_event_user` `user_id` → `app_user` (`id`), on delete set null
* **index** `ix_sign_in_event_time` (`occurred_at`, `id`)
* **index** `ix_sign_in_event_user` (`user_id`, `occurred_at`, only where `(user_id IS NOT NULL)`)
* **index** `ix_sign_in_event_username` (`upper(username)`, `occurred_at`, for prefix `LIKE` (`varchar_pattern_ops`))

### `storage_integrity_finding`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `run_id` | `integer` | no |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `file_name` | `varchar(255)` | yes |  |  |
| `version` | `integer` | yes |  |  |
| `storage_key` | `varchar(500)` | no |  |  |
| `finding_kind` | `varchar(20)` | no |  |  |
| `expected_sha256` | `varchar(64)` | yes |  |  |
| `actual_sha256` | `varchar(64)` | yes |  |  |
| `detail` | `varchar(500)` | yes |  |  |
| `detected_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_storage_integrity_finding_fd` `file_details_id` → `file_details` (`id`), on delete set null
* **foreign key** `fk_storage_integrity_finding_run` `run_id` → `storage_integrity_run` (`id`), on delete cascade
* **index** `fk_storage_integrity_finding_fd` (`file_details_id`)
* **index** `ix_storage_integrity_finding_run` (`run_id`, `id`)

### `storage_integrity_run`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `started_at` | `timestamptz(0)` | no |  |  |
| `finished_at` | `timestamptz(0)` | yes |  |  |
| `trigger_kind` | `varchar(20)` | no |  |  |
| `triggered_by` | `integer` | yes |  |  |
| `status` | `varchar(20)` | no |  |  |
| `full_scan` | `boolean` | no | `false` |  |
| `checked_count` | `integer` | no | `0` |  |
| `ok_count` | `integer` | no | `0` |  |
| `missing_count` | `integer` | no | `0` |  |
| `mismatch_count` | `integer` | no | `0` |  |
| `skipped_count` | `integer` | no | `0` |  |
| `last_file_details_id` | `integer` | no | `0` |  |
| `note` | `varchar(500)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_storage_integrity_run_user` `triggered_by` → `app_user` (`id`), on delete set null
* **index** `fk_storage_integrity_run_user` (`triggered_by`)
* **index** `ix_storage_integrity_run_started` (`started_at`, `id`)

### `storage_snapshot`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `day` | `date` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `folder_name` | `varchar(200)` | no |  |  |
| `folder_path` | `varchar(1000)` | no |  |  |
| `files` | `bigint` | no |  |  |
| `revisions` | `bigint` | no |  |  |
| `bytes` | `bigint` | no |  |  |
| `latest_bytes` | `bigint` | no |  |  |
| `taken_at` | `timestamptz(0)` | no |  |  |

* **primary key** `day`, `folder_id`
* **index** `ix_storage_snapshot_folder` (`folder_id`, `day`)

### `system_alert`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `alert_key` | `varchar(60)` | no |  |  |
| `severity` | `varchar(10)` | no |  |  |
| `detail` | `varchar(1000)` | no |  |  |
| `raised_at` | `timestamptz(3)` | no |  |  |
| `last_seen_at` | `timestamptz(3)` | no |  |  |
| `notified_at` | `timestamptz(3)` | no |  |  |
| `closed_at` | `timestamptz(3)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_system_alert_open` (`alert_key`, only where `(closed_at IS NULL)`)
* **index** `ix_system_alert_closed` (`closed_at`, only where `(closed_at IS NOT NULL)`)

### `tag`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `group_id` | `integer` | yes |  |  |
| `name` | `varchar(100)` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `enabled` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_tag_name_per_group` (`group_id`, `upper(name)`)
* **foreign key** `fk_tag_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_tag_group` `group_id` → `tag_group` (`id`)
* **foreign key** `fk_tag_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_tag_created_by_user` (`created_by`)
* **index** `fk_tag_updated_by_user` (`updated_by`)

### `tag_group`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `name` | `varchar(100)` | no |  |  |
| `title` | `varchar(200)` | no |  |  |
| `enabled` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_tag_group_name` (`upper(name)`)
* **foreign key** `fk_tag_group_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_tag_group_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_tag_group_created_by_user` (`created_by`)
* **index** `fk_tag_group_updated_by_user` (`updated_by`)

### `trash_entry`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `kind` | `varchar(10)` | no |  |  |
| `holder_folder_id` | `integer` | no |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `file_details_id` | `integer` | yes |  |  |
| `folder_id` | `integer` | yes |  |  |
| `original_file_info_id` | `integer` | yes |  |  |
| `origin_folder_id` | `integer` | yes |  |  |
| `origin_path` | `varchar(1000)` | no |  |  |
| `origin_title` | `varchar(1000)` | yes |  |  |
| `original_name` | `varchar(100)` | no |  |  |
| `search_name` | `varchar(200)` | no |  |  |
| `deleted_at` | `timestamptz(0)` | no |  |  |
| `deleted_by` | `integer` | no |  |  |
| `deleted_by_api_key_id` | `integer` | yes |  |  |
| `bytes` | `bigint` | no |  |  |
| `files` | `integer` | no |  |  |
| `folders` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_trash_entry_holder` (`holder_folder_id`)
* **foreign key** `fk_trash_entry_api_key` `deleted_by_api_key_id` → `api_key` (`id`)
* **foreign key** `fk_trash_entry_deleted_by` `deleted_by` → `app_user` (`id`)
* **foreign key** `fk_trash_entry_file` `file_info_id` → `file_info` (`id`)
* **foreign key** `fk_trash_entry_folder` `folder_id` → `folder` (`id`)
* **foreign key** `fk_trash_entry_holder` `holder_folder_id` → `folder` (`id`)
* **foreign key** `fk_trash_entry_origin` `origin_folder_id` → `folder` (`id`), on delete set null
* **foreign key** `fk_trash_entry_original_file` `original_file_info_id` → `file_info` (`id`), on delete set null
* **foreign key** `fk_trash_entry_revision` `file_details_id` → `file_details` (`id`)
* **index** `ix_trash_entry_api_key` (`deleted_by_api_key_id`, only where `(deleted_by_api_key_id IS NOT NULL)`)
* **index** `ix_trash_entry_deleted_at` (`deleted_at`, `id`)
* **index** `ix_trash_entry_deleted_by` (`deleted_by`, `deleted_at`)
* **index** `ix_trash_entry_file` (`file_info_id`, only where `(file_info_id IS NOT NULL)`)
* **index** `ix_trash_entry_folder` (`folder_id`, only where `(folder_id IS NOT NULL)`)
* **index** `ix_trash_entry_origin` (`origin_folder_id`, only where `(origin_folder_id IS NOT NULL)`)
* **index** `ix_trash_entry_origin_path` (`origin_path`, for prefix `LIKE` (`varchar_pattern_ops`))
* **index** `ix_trash_entry_original_file` (`original_file_info_id`, only where `(original_file_info_id IS NOT NULL)`)
* **index** `ix_trash_entry_revision` (`file_details_id`, only where `(file_details_id IS NOT NULL)`)
* **index** `ix_trash_entry_search_name_trgm` (`replace(search_name, ' ', '')`, trigram GIN for `LIKE '%term%'` (`gin_trgm_ops`))

### `upload_channel_limit`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `channel` | `varchar(16)` | no |  |  |
| `max_size_bytes` | `bigint` | no |  |  |

* **primary key** `channel`

### `upload_policy`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `role_id` | `integer` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `created_by` | `integer` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |
| `api_key_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_upload_policy_api_key` (`api_key_id`)
* **unique** `uq_upload_policy_role` (`role_id`)
* **foreign key** `fk_upload_policy_api_key` `api_key_id` → `api_key` (`id`), on delete cascade
* **foreign key** `fk_upload_policy_created_by_user` `created_by` → `app_user` (`id`)
* **foreign key** `fk_upload_policy_role` `role_id` → `role` (`id`), on delete cascade
* **foreign key** `fk_upload_policy_updated_by_user` `updated_by` → `app_user` (`id`)
* **index** `fk_upload_policy_created_by_user` (`created_by`)
* **index** `fk_upload_policy_updated_by_user` (`updated_by`)

### `upload_policy_rule`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `policy_id` | `integer` | no |  |  |
| `extension` | `varchar(16)` | no |  |  |
| `max_size_bytes` | `bigint` | no |  |  |

* **primary key** `id`
* **unique** `uq_upload_policy_rule` (`policy_id`, `extension`)
* **foreign key** `fk_upload_policy_rule_policy` `policy_id` → `upload_policy` (`id`), on delete cascade

### `user_folder`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `user_id` | `integer` | no |  |  |
| `folder_id` | `integer` | no |  |  |
| `permission` | `varchar(10)` | no | `READ` |  |

* **primary key** `user_id`, `folder_id`
* **foreign key** `fk_user_folder_folder` `folder_id` → `folder` (`id`), on delete cascade
* **foreign key** `fk_user_folder_user` `user_id` → `app_user` (`id`), on delete cascade
* **index** `fk_user_folder_folder` (`folder_id`)
* **index** `ix_user_folder_user` (`user_id`)

### `user_notification_preference`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `user_id` | `integer` | no |  |  |
| `webhook_enabled` | `boolean` | no | `false` |  |
| `webhook_url` | `varchar(1000)` | yes |  |  |
| `webhook_secret` | `varchar(2000)` | yes |  |  |
| `updated_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **unique** `uq_unp_user` (`user_id`)
* **foreign key** `fk_unp_user` `user_id` → `app_user` (`id`), on delete cascade

### `user_password_history`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `user_id` | `integer` | no |  |  |
| `password_hash` | `varchar(255)` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_user_password_history_user` `user_id` → `app_user` (`id`), on delete cascade
* **index** `ix_user_password_history_user` (`user_id`, `created_at`, `id`)

### `user_role`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `user_id` | `integer` | no |  |  |
| `role_id` | `integer` | no |  |  |

* **primary key** `id`
* **unique** `uq_user_role` (`user_id`, `role_id`)
* **foreign key** `fk_user_role_role_id` `role_id` → `role` (`id`)
* **foreign key** `fk_user_role_user_id` `user_id` → `app_user` (`id`)
* **index** `fk_user_role_role_id` (`role_id`)

### `webhook`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `name` | `varchar(100)` | no |  |  |
| `url` | `varchar(2000)` | no |  |  |
| `scope` | `varchar(10)` | no |  |  |
| `folder_id` | `integer` | yes |  |  |
| `class_id` | `integer` | yes |  |  |
| `events` | `varchar(400)` | no |  |  |
| `extensions` | `varchar(300)` | no | `` |  |
| `name_pattern` | `varchar(200)` | no | `` |  |
| `actors` | `varchar(10)` | no | `ALL` |  |
| `excluded_key_ids` | `varchar(500)` | no | `` |  |
| `signing_secret` | `varchar(300)` | no |  |  |
| `previous_signing_secret` | `varchar(300)` | yes |  |  |
| `previous_secret_until` | `timestamptz(0)` | yes |  |  |
| `auth_kind` | `varchar(10)` | no | `NONE` |  |
| `auth_name` | `varchar(200)` | yes |  |  |
| `auth_secret` | `varchar(1000)` | yes |  |  |
| `rate_per_minute` | `integer` | no |  |  |
| `concurrency` | `integer` | no |  |  |
| `pause_after` | `integer` | no |  |  |
| `enabled` | `boolean` | no | `true` |  |
| `paused_reason` | `varchar(10)` | yes |  |  |
| `paused_at` | `timestamptz(0)` | yes |  |  |
| `consecutive_failures` | `integer` | no | `0` |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `created_by` | `integer` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |
| `updated_by` | `integer` | yes |  |  |
| `min_bytes` | `bigint` | yes |  |  |
| `max_bytes` | `bigint` | yes |  |  |
| `actor_role_id` | `integer` | yes |  |  |
| `actor_unit_id` | `integer` | yes |  |  |

* **primary key** `id`
* **unique** `uq_webhook_name` (`upper(name)`)
* **foreign key** `fk_webhook_class` `class_id` → `folder_class` (`id`), on delete set null
* **foreign key** `fk_webhook_created_by` `created_by` → `app_user` (`id`)
* **foreign key** `fk_webhook_folder` `folder_id` → `folder` (`id`), on delete set null
* **foreign key** `fk_webhook_updated_by` `updated_by` → `app_user` (`id`)
* **foreign key** `webhook_actor_role_id_fkey` `actor_role_id` → `role` (`id`)
* **foreign key** `webhook_actor_unit_id_fkey` `actor_unit_id` → `org_unit` (`id`)
* **index** `ix_webhook_actor_role` (`actor_role_id`, only where `(actor_role_id IS NOT NULL)`)
* **index** `ix_webhook_actor_unit` (`actor_unit_id`, only where `(actor_unit_id IS NOT NULL)`)
* **index** `ix_webhook_class` (`class_id`, only where `(class_id IS NOT NULL)`)
* **index** `ix_webhook_created_by` (`created_by`)
* **index** `ix_webhook_folder` (`folder_id`, only where `(folder_id IS NOT NULL)`)
* **index** `ix_webhook_updated_by` (`updated_by`, only where `(updated_by IS NOT NULL)`)

### `webhook_delivery`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `bigint` | no |  | identity |
| `webhook_id` | `integer` | no |  |  |
| `event_id` | `uuid` | no |  |  |
| `event` | `varchar(40)` | no |  |  |
| `file_info_id` | `integer` | yes |  |  |
| `file_name` | `varchar(250)` | yes |  |  |
| `occurred_at` | `timestamptz(3)` | no |  |  |
| `payload` | `jsonb` | no |  |  |
| `state` | `varchar(10)` | no |  |  |
| `attempts` | `integer` | no | `0` |  |
| `next_attempt_at` | `timestamptz(3)` | no |  |  |
| `lease_until` | `timestamptz(3)` | yes |  |  |
| `last_attempt_at` | `timestamptz(3)` | yes |  |  |
| `last_status` | `integer` | yes |  |  |
| `last_error` | `varchar(500)` | yes |  |  |
| `delivered_at` | `timestamptz(3)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_webhook_delivery_webhook` `webhook_id` → `webhook` (`id`), on delete cascade
* **index** `ix_webhook_delivery_due` (`webhook_id`, `next_attempt_at`, `id`, only where `((state)::text = 'PENDING'::text)`)
* **index** `ix_webhook_delivery_finished` (`occurred_at`, only where `((state)::text = ANY ((ARRAY['DELIVERED'::character varying, 'FAILED'::character varying])::text[]))`)
* **index** `ix_webhook_delivery_lease` (`lease_until`, only where `((state)::text = 'SENDING'::text)`)
* **index** `ix_webhook_delivery_page` (`webhook_id`, `occurred_at`, `id`)

### `work_task`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `external_id` | `varchar(36)` | no |  |  |
| `subject_type` | `varchar(50)` | no |  |  |
| `subject_id` | `integer` | no |  |  |
| `org_unit_id` | `integer` | yes |  |  |
| `kind` | `varchar(50)` | no |  |  |
| `title` | `varchar(250)` | no |  |  |
| `description` | `varchar(2000)` | yes |  |  |
| `assignee_user_id` | `integer` | yes |  |  |
| `assignee_role_id` | `integer` | yes |  |  |
| `verifier_user_id` | `integer` | yes |  |  |
| `status` | `varchar(32)` | no |  |  |
| `priority` | `varchar(16)` | no | `MEDIUM` |  |
| `original_due_at` | `timestamptz(0)` | yes |  |  |
| `current_due_at` | `timestamptz(0)` | yes |  |  |
| `submitted_at` | `timestamptz(0)` | yes |  |  |
| `submitted_by_user_id` | `integer` | yes |  |  |
| `submission_note` | `varchar(2000)` | yes |  |  |
| `verified_at` | `timestamptz(0)` | yes |  |  |
| `verified_by_user_id` | `integer` | yes |  |  |
| `verification_note` | `varchar(2000)` | yes |  |  |
| `version` | `integer` | no | `0` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `updated_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **unique** `uq_work_task_external_id` (`external_id`)
* **foreign key** `fk_work_task_assignee_role` `assignee_role_id` → `role` (`id`)
* **foreign key** `fk_work_task_assignee_user` `assignee_user_id` → `app_user` (`id`)
* **foreign key** `fk_work_task_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_work_task_submitted_by` `submitted_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_work_task_unit` `org_unit_id` → `org_unit` (`id`)
* **foreign key** `fk_work_task_verified_by` `verified_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_work_task_verifier` `verifier_user_id` → `app_user` (`id`)
* **index** `fk_work_task_created_by` (`created_by_user_id`)
* **index** `fk_work_task_submitted_by` (`submitted_by_user_id`)
* **index** `fk_work_task_verified_by` (`verified_by_user_id`)
* **index** `ix_work_task_assignee_role` (`assignee_role_id`)
* **index** `ix_work_task_assignee_status` (`assignee_user_id`, `status`, `current_due_at`)
* **index** `ix_work_task_subject` (`subject_type`, `subject_id`)
* **index** `ix_work_task_unit` (`org_unit_id`)
* **index** `ix_work_task_verifier` (`verifier_user_id`)

### `work_task_delegation`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `task_id` | `integer` | no |  |  |
| `from_user_id` | `integer` | no |  |  |
| `to_user_id` | `integer` | no |  |  |
| `reason` | `varchar(1000)` | yes |  |  |
| `active` | `boolean` | no | `true` |  |
| `created_by_user_id` | `integer` | no |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |

* **primary key** `id`
* **foreign key** `fk_wtd_created_by` `created_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_wtd_from` `from_user_id` → `app_user` (`id`)
* **foreign key** `fk_wtd_task` `task_id` → `work_task` (`id`), on delete cascade
* **foreign key** `fk_wtd_to` `to_user_id` → `app_user` (`id`)
* **index** `fk_wtd_created_by` (`created_by_user_id`)
* **index** `fk_wtd_from` (`from_user_id`)
* **index** `ix_wtd_task` (`task_id`)
* **index** `ix_wtd_to_active` (`to_user_id`, `active`)

### `work_task_extension`

| Column | Type | Null | Default | Notes |
|---|---|---|---|---|
| `id` | `integer` | no |  | identity |
| `task_id` | `integer` | no |  |  |
| `previous_due_at` | `timestamptz(0)` | yes |  |  |
| `requested_due_at` | `timestamptz(0)` | no |  |  |
| `reason` | `varchar(1000)` | no |  |  |
| `status` | `varchar(20)` | no |  |  |
| `requested_by_user_id` | `integer` | no |  |  |
| `decided_by_user_id` | `integer` | yes |  |  |
| `decision_note` | `varchar(1000)` | yes |  |  |
| `created_at` | `timestamptz(0)` | no |  |  |
| `decided_at` | `timestamptz(0)` | yes |  |  |

* **primary key** `id`
* **foreign key** `fk_wte_decided_by` `decided_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_wte_requested_by` `requested_by_user_id` → `app_user` (`id`)
* **foreign key** `fk_wte_task` `task_id` → `work_task` (`id`), on delete cascade
* **index** `fk_wte_decided_by` (`decided_by_user_id`)
* **index** `fk_wte_requested_by` (`requested_by_user_id`)
* **index** `ix_wte_task` (`task_id`)

<!-- end of generated section -->
