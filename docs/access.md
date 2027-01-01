# Who may do what: access, end to end

How this application decides whether a request may do something - for the administrators who set it up and for
whoever changes the code. Everything here is true of the present code; the code it names is the authority, and a change to
how access works changes this page with it.

* [The two questions](#the-two-questions)
* [Who asks](#who-asks)
* [The first question: permissions](#the-first-question-permissions)
* [The second question: folder access](#the-second-question-folder-access)
* [Folder classes and class grants](#folder-classes-and-class-grants)
* [One file or folder given to somebody](#one-file-or-folder-given-to-somebody)
* [What each operation needs](#what-each-operation-needs)
* [API keys](#api-keys)
* [Outside folder access: public files and share links](#outside-folder-access-public-files-and-share-links)
* [Recipes](#recipes)
* [Checking what someone reaches](#checking-what-someone-reaches)
* [For developers: where it is enforced, and the rules that keep it true](#for-developers-where-it-is-enforced-and-the-rules-that-keep-it-true)

---

## The two questions

Every request that touches a file or a folder is asked two independent questions, and **both must say yes**:

1. **May this person do this kind of thing at all?** - a *permission* (`PermissionEnum`), held through a role, checked
   on the endpoint before anything runs (`@PreAuthorize`). "May upload files", "may see the reports".
2. **May they do it *here*?** - *folder access*: a grant that covers the folder the file or folder is in, with the
   verb the operation needs (`READ` or `WRITE`). Checked inside the services, and pushed into every list's SQL.

Holding `DOWNLOAD_FILE` lets a person use the download button; folder access decides which files it works on.
Neither replaces the other: a grant without the permission reaches nothing, and the permission without a grant
reaches nothing either - once folder access is enforced.

A few further gates sit beside these two and narrow, never widen:

| Gate | What it decides | Where |
|---|---|---|
| **Upload policy** | which kinds of file and what size a role, or an API key, may upload | `UploadPolicyService`, the role and key pages, `/settings/upload` |
| **Quota** | how many bytes may be stored below a folder | `FolderQuotaService`, a folder's `quota_bytes` |
| **A metadata form** | what the metadata of a class's folders, and of the files below them, must hold; it says nothing of who may read or write | `MetadataForms`, `/settings/folder-classes/{id}/forms` |
| **A one-time code** | whether the password alone signs a person in (13.23): set for each account, with the administrator's setting on | `OtpSignIn`, `/settings/otp`, the user's page |
| **A folder's class** | whether a folder takes files directly, and which subfolders may be made in it (roadmap Phase 14) | `FolderClassRules`, `FolderService.acceptsFiles` |
| **An API key's own capabilities** | an S3 key: may create folders, delete files, delete folders; a v1 key: may give people access (13.25) | the key's page |
| **File check-out lock** (roadmap 13.4) | blocks conflicting writes, moves, metadata edits, and deletes while another user holds an active check-out (409); downloads stay open; auto-expires after timeout | `FileLockService`, `file_info.checked_out_*` |
| **Administrator only** | changing an administrator's account; ending an administrator's session; unlocking an administrator's sign-in | `UserService.requireAdministratorFor` and the like |

---

## Who asks

| Who | Signs in with | Permissions from | Folder access from |
|---|---|---|---|
| **A person** | the sign-in form (local password or Active Directory) | their roles | their own grants, their roles' folder grants, their roles' class grants, and what was given to them, their roles or their unit |
| **An administrator** (holds the role `ADMIN`) | the same | `ADMIN` holds every permission, and the `ADMIN` authority passes every `@PreAuthorize` | **none needed**: unrestricted - no grant is read |
| **An API key** (`fmk_…` Bearer for v1/v2, or an S3 key) | its secret | its own (the v1 file authorities, `API_KEY`) | **the key's own folder grants only** - never its creator's, never a class grant, never what was given to a person, never the administrator bypass |
| **Nobody** (not signed in) | - | - | only the public files page (if the setting allows) and a share link's own revision |

A request made with an API key **runs as the key's creator** for the record - `action_history`, the file history,
`createdBy` - and records the key beside them (`ActingApiKey`), but **reaches what the key was granted**.

---

## The first question: permissions

* **A permission is one constant per endpoint** (`PermissionEnum`, about a hundred), each named in a comment
  above it with the handler it guards. A handler carries
  `@PreAuthorize("hasAuthority('X') || hasAuthority('ADMIN')")`; `EndpointGuardTest` fails for a handler with none.
* **A role is a set of permissions** plus folder grants, class grants and optionally its own upload policy. A person
  holds any number of roles and has the union of what they hold.
* **Three roles are fixed** (`FixedRole`), redefined on every start:
  * **ADMIN** - every permission (a new one is ADMIN's at the next start), every folder (the bypass), every content
    kind up to the server's cap. Its holders' accounts are changed by administrators only.
  * **USER** - what every account is given: reading, writing, deleting files, managing folders, share links
    (`FixedRole.USER_PERMISSIONS`) - and **no grant**. With folder access on, a person with USER alone reaches their
    own personal folder (a direct `WRITE` grant) and nothing else.
  * **DOC_CONTROL_MANAGER** (مسئول کنترل اسناد) covers Document Control & Word Templates operations across units, including confidential records and
    master data. It grants no platform settings, role administration, WebDAV or raw folder access.
    The role is assigned explicitly. A custom role already named IMS_MANAGER is preserved under an unused
    IMS_MANAGER_PREVIOUS name when the coordination permission is first seeded. Its members stay with that role.
  * Fixed roles are read-only. A different role is made by **copying** one (`RoleService.copyRole`): a copy holds the same
    permissions, folder grants, class grants and upload policy, and none of ADMIN's two privileges.
* **Only an administrator makes or changes a role** (issue 154): whoever could, could give any role any permission and any folder, their own
  included. The role pages' permissions show the pages, read-only, to anybody else.
* **A permission taken from a role ends the sessions of whoever held it through that role** (issue 155), as taking the role from a person
  does: they sign in again, without it. Adding one ends nothing; it is theirs at their next sign-in.
* **The role page groups permissions** (`PermissionGroup`) only to tick them together; nothing stores a group.

---

## The second question: folder access

### Switched on, or not

`filemanagement.folder-access.enabled` (the environment's `FILEMANAGEMENT_FOLDER_ACCESS_ENABLED`) - **on by default** (`true` in `application.properties` and production deployment templates, issue 197).

* **On** (default): closed until granted. A person reaches only what their grants cover. Create the role grants as `Admin` before inviting non-administrator users ([deployment.md](deployment.md#one-decision-to-make-deliberately-folder-access)).
* **Off** (explicit override only): every person is unrestricted; the permission is the only check (holding `DOWNLOAD_FILE` downloads every
  file). API keys are *always* restricted to their own grants, whatever this says.

### Where a grant comes from

| Source | Stored in | Set on | Covers |
|---|---|---|---|
| **A person's own grant** | `user_folder` | (the personal folder: made with it) | one folder and everything below it |
| **A role's folder grant** | `role_folder` | the role page, tab "دسترسی پوشه‌ها" | one folder and everything below it, for every holder of the role |
| **A role's class grant** (2.17.0) | `role_class_grant` | the role page → "دسترسی بر اساس طبقهٔ پوشه" | every folder of a class - and everything below each - optionally only within a scope folder |
| **A folder given to somebody** (13.25) | `access_share` | the folder's «دسترسی‌ها», or API v1 | one folder and everything below it, `READ` only, for a person, a role or a unit, until its end if it has one |
| **An API key's grant** | `api_key_folder` | the key's page | one folder and everything below it, for that key |

### The verbs

* **`READ`** - see the folder, list it, open and download its files, find them in every search and report, make a
  share link to a revision.
* **`WRITE`** - everything `READ` allows, and change what is in the folder: upload, add versions, move, rename, delete,
  describe (metadata), make folders. The granted folder's own name and place are its parent's: renaming, moving or
  deleting it takes `WRITE` there. **`WRITE` always includes `READ`**; "write but not read" cannot be expressed.

### Rules that hold for every grant

1. **A grant covers its folder and everything beneath it**, to any depth. There is no "this folder only".
2. **Grants add up; nothing takes away.** A person reaches the union of every grant from every source, each with the
   strongest verb any of them gives. There is no deny: to keep someone out of a subfolder, do not grant its parent -
   grant the parts they need, or give the subfolder a class of its own and grant that.
3. **The folders on the way down are shown, not opened.** A grant may sit deep in the tree (`ERP/PartyCompany/1234/
   Contract/98-001/Documents`). The folders above it appear in the explorer so the person can walk down - by name
   only: each shows just the children that lead to a grant, never its files or its other branches. These are
   "signposts" (`FolderAccess.isOnPathTo`, `visible`).
4. **A file is reached through the folder it is in.** Moving a file into a folder changes who reaches it. One thing
   beside that opens a single file to somebody: [giving it to them](#one-file-or-folder-given-to-somebody).
5. **Write is asked where the change lands**: on the folder a file is uploaded to, on both folders of a move.

---

## Folder classes and class grants

Roadmap Phase 14 (2.17.0). A **class** is a folder's type - *contract*, *contract documents*, *statement* - and a
**class grant** gives a role every folder of a type at once, in every company, now and later.

### A class

Defined on **Settings → طبقه‌های پوشه** (`FOLDER_CLASSES_PAGE`, `SAVE_FOLDER_CLASS`, `DELETE_FOLDER_CLASS`). Each class
has a title, a name, and three settings that belong to the class - never to a single folder:

* **Container only** - no file may be put directly in a folder of the class (on the web, v1, v2, S3, multipart or by a
  move); its subfolders hold them. Files already there stay and take new versions.
* **Its template** - subfolders made, each with its class, as soon as a folder of the class is made; theirs in turn.
* **Other subfolders** - a subfolder whose name the template does not hold is made *without a class*, made *with a
  given class*, or *refused*.

A folder has **at most one class**, and **none until someone gives it one**. A new folder takes its class **from its
parent's class** - a name in the parent class's template takes that template folder's class, any other name follows
the parent class's rule - by hand, by v1 or by S3 alike (`FolderClassRules`). A folder whose parent has no class has
none. Names are compared as folder names are, without case and folded.

A folder's class is set on its page - the explorer → details → طبقه (`SET_FOLDER_CLASS` **and** `WRITE` on the
folder). The same page applies the rules to everything already below the folder (a preview first). **Giving a folder
a class gives it to every role granted that class** - which is why it takes both the permission and write access.

### A class grant

A row on a role: **a class, `READ` or `WRITE`, and a scope** - a folder named by its path of names
(`ERP/PartyCompany/1234`), or empty for everywhere. It covers a folder when

* the folder lies **within the scope** (itself or below it; everywhere without one), **and**
* the folder **or a folder above it has the class**.

So a grant on *contract documents* covers each contract's `Documents` folder and whatever is below it - and nothing
beside it: the contract's `ContractState` is another class. Class grants **add to** folder grants under the same
rules: union, no deny, signposts on the way down (the companies and contracts appear by name, each showing only the
way to the granted folders). A key never holds a class grant. A fixed role refuses them.

### Worked example: the ERP's contracts

```
ERP/                                      no class
  PartyCompany/                           ظرف شرکت‌ها    container; other subfolders -> شرکت
    1234/                                 شرکت           container; template Contract -> ظرف قراردادها
      Contract/                           ظرف قراردادها  container; other subfolders -> قرارداد
        98-001/                           قرارداد        container; template Documents, ContractState; others refused
          Documents/                      اسناد قرارداد
            contract.pdf
          ContractState/                  ظرف صورت وضعیت‌ها   other subfolders -> صورت وضعیت
            5/                            صورت وضعیت
              statement.pdf
      Letters/                            no class (a company's other folder)
```

| Role | Grant | Reaches | Sees on the way, by name only |
|---|---|---|---|
| Contracts department | class اسناد قرارداد, `READ`, everywhere | every `Documents` and its files, in every company | `ERP`, `PartyCompany`, each company, `Contract`, each contract |
| Finance | class ظرف صورت وضعیت‌ها, `READ`, everywhere | every `ContractState`, its statements and their files | the same companies and contracts |
| Contracts, one company | class اسناد قرارداد, `READ`, scope `ERP/PartyCompany/1234` | the `Documents` of company 1234's contracts only | `ERP`, `PartyCompany`, `1234`, `Contract`, its contracts |
| Company 1234's manager | folder grant on `ERP/PartyCompany/1234`, `READ` | everything of company 1234 | `ERP`, `PartyCompany` |
| n8n's S3 key | folder grant on `ERP`, `WRITE`, may create folders | everything under `ERP`, as a key - no class grant ever | - |

A person holding both the first and the fourth reaches all of company 1234 **and** every company's `Documents` - the
union.

### When things move or change

* **A folder moved** keeps its class; what is below it now sits under its new parent's classes. A grant scoped to its
  old place no longer covers it; a grant on its class still does.
* **A class taken off a folder**, or changed, changes at once who reaches it and everything below it.
* **A class changed** (its template, its rules) acts on folders made from then on; the folders made before stay as
  they are until the rules are applied again from a folder's page.
* **A class cannot be deleted** while a folder carries it, a role is granted it, or another class names it.
* **A role deleted** takes its class grants with it; **a scope folder deleted** takes the grants scoped to it.

---

## One file or folder given to somebody

Roadmap 13.25. A letter arrives for a few people, wherever it is filed; an auditor is to read one folder until the end of the
month. **A share** (`access_share`) gives one file, or one folder with everything below it, to **a person, a role or a unit of the
organisation** - the unit's own people, or with those of the units below it - for good or until a time.

**Given and taken back** in the dialog «دسترسی‌ها» of the file's page and of the explorer (`GIVE_ACCESS`), or over
[API v1](api-v1.md#access-given-to-people) (`API_GIVE_ACCESS`), by whoever may **write** there. Not `USER`'s permission by default.

**The rules**

1. **It only adds, and only reading.** Whoever reads the folder reads the file still. The recipient opens it, sees its versions,
   previews and downloads it - no new version, no change, no check-out, no move, no delete, no giving it on.
2. **It appears where it really is**, on the web, in the tree and on the network drive: the folders above it by name only, and in a
   folder the reader does not read, the files given to them alone. The names of those folders are seen - and, as for every folder on the way, how many things each holds - which is the price of it.
   «به اشتراک گذاشته با من» (`/files/shared-with-me`) lists what was given to a person, newest first.
3. **Membership and the end are asked at every reading.** Who joins the role or the unit later is in, who leaves is out, and a share
   whose time has passed opens nothing from that moment, by the database's clock; no job closes it.
4. **It belongs to the file, not to a revision or a place**: later versions are included, a moved file keeps it, a file in the
   recycle bin is open to nobody and has it again when restored, and a purge removes it.
5. **A folder given is a `READ` grant** like a role's - everything that asks `READ` on a folder is answered by it, a share link too. A
   *file* given answers only what names it: the file's page, its versions, preview and download, its metadata in search, the
   lists, the searches and the drive's reading. Everything else that asks `READ` - a share link, the retention rules, the
   IMS, a webhook - asks the folder, and stays closed.
6. **Never an API key's.** A key runs as its creator, and what was given to its creator is not the key's.
7. **Not in the folders the IMS keeps**, which decides itself who reads a controlled document; not the root, nor `Profiles`.
8. **While folder access is not enforced it changes nothing**, and the dialog says so.

Given again to the same recipient, a share is changed, not doubled: its end, its note, the units below. Everybody a new one reaches
gets a notification. Giving and taking back are in the file's history and in the action history, with the API key when it was one.

**Who has access** is the same dialog's other half: one row for each thing that gives it - an administrator's role, a folder grant
and on which folder, a class grant, a share, a key - with how many enabled people it comes down to and the first twenty names;
and that a file is public, or has live share links. It is for whoever may write there (`WHO_HAS_ACCESS`, `USER`'s) and for a holder of
`ACCESS_REPORT_PAGE` anywhere; each look is in the action history. The [access report](#checking-what-someone-reaches--access-report-roadmap-137)
reads the same statements (`AccessGrantReader`), so the two cannot disagree.

---

## What each operation needs

"Permission" is the first question; "folder" the second. ADMIN passes both everywhere.

| Operation | Permission | Folder access |
|---|---|---|
| See the explorer, the tree, a folder's contents | `FILE_EXPLORER_PAGE` / `FILE_TREE_PAGE` / `REST_GET_FOLDER_CONTENT` | `READ` on the folder - or signposts only above a grant |
| A file's page | `FILE_INFO_PAGE` | `READ` on the file's folder, or the file given to them |
| Download a revision | `DOWNLOAD_FILE` (web), `API_DOWNLOAD_FILE` (v1) | `READ` on the file's folder, or the file given to them (never to a key) |
| Give access to a file or a folder, take it back (13.25) | `GIVE_ACCESS`, `API_GIVE_ACCESS` | `WRITE` on the file's folder, or on the folder |
| See who has access (13.25) | `WHO_HAS_ACCESS`, `API_GET_ACCESS` | `WRITE` there - or anywhere with `ACCESS_REPORT_PAGE` |
| What was shared with me (13.25) | `SHARED_WITH_ME_PAGE` | - (one's own) |
| The file list, its search | `GET_ALL_FILE_INFO_PAGE` | filtered in the query to readable folders and the files given to the reader |
| Search in contents, advanced search | `SEARCH_FILE_CONTENTS` / `API_SEARCH_FILE_CONTENTS` | readable folders and the files given to the reader, in the query |
| Reports | `REPORTS_PAGE` | counted over readable folders only |
| File history, downloads log | `FILE_HISTORY_PAGE`, `FILE_DOWNLOADS_PAGE` | rows of readable folders |
| Download a folder and everything below it as one ZIP | `DOWNLOAD_FILE` (web), `API_DOWNLOAD_FILE` (v1) | `READ`; the files in it are those the caller may read, and it says when some were left out |
| Upload a new file | `SAVE_NEW_FILE` / `API_SAVE_NEW_FILE` | `WRITE` on the folder; the folder must take files (not the root, not `Profiles`, not a container class); upload policy; quota |
| Upload a new file as **public** (issue 152) | the above and `REST_CHANGE_FILE_INFO_STATE`, which `USER` does not hold / a key switched on for it (`API_PUBLISH_FILE`) | the same |
| Add a version or format | `SAVE_NEW_FILE_DETAILS` | `WRITE` on the file's folder; upload policy; quota |
| Move a file | `REST_MOVE_FILE_INFO` | `WRITE` on both folders; the target must take files; quota |
| Delete a file or a revision | `REST_DELETE_FILE_INFO` / `REST_DELETE_FILE_DETAILS` / `API_DELETE_FILE_DETAILS` | `WRITE` on the file's folder |
| Describe a file (metadata) | `EDIT_FILE_METADATA` / `API_SET_METADATA` | `WRITE` (read it: `READ`) |
| List a class's folders or files by their metadata, with what is missing | `METADATA_RECORDS_PAGE` / `API_SEARCH_METADATA` | readable folders (and files given to the reader), in the query |
| Define a class's metadata forms | `FOLDER_CLASSES_PAGE` to see, `SAVE_FOLDER_CLASS` to change | - (administration, not files) |
| Make a folder | `REST_CREATE_FOLDER` (S3: the key may create folders) | `WRITE` on the parent; the parent's class may refuse the name |
| Rename a folder | `REST_RENAME_FOLDER` | `WRITE` on its parent, as for a move or a delete (issue 111); the parent's class may refuse the new name |
| Move a folder | `REST_MOVE_FOLDER` | `WRITE` on its old and new parent; the new parent's class may refuse it |
| Delete an empty folder / a folder with everything | `REST_DELETE_FOLDER` / `REST_DELETE_FOLDER_TREE` | `WRITE` on its parent |
| Describe a folder | `EDIT_FOLDER_METADATA` / `API_SET_METADATA` | `WRITE` on the folder |
| Switch a folder's content reading | `SET_FOLDER_CONTENT_READING` | `WRITE` on the folder |
| Set a folder's class, apply the rules below it | `SET_FOLDER_CLASS` | `WRITE` on the folder |
| See the retention rules, the holds, the files due (13.5) | `RETENTION_PAGE` | the disposal list: files of readable folders |
| Make, change, remove a retention rule | `MANAGE_RETENTION_RULES` | `READ` on the folder it names |
| Place and release a legal hold, name a folder or a file in it | `MANAGE_LEGAL_HOLDS` | `READ` on what is named |
| Send files whose time is up to the recycle bin | `DISPOSE_FILES` | `WRITE` on each file's folder, as any delete |
| See what is watched, and be told of every alert (13.8) | `MONITORING_PAGE` | - (administration, not files) |
| Make a share link | `CREATE_SHARE_LINK` | `READ` on the revision's folder |
| Define classes; users | the settings permissions | - (administration, not files) |
| The one-time code: its settings, and who is asked for one | `ADMIN` alone | - (administration, not files) |
| Make or change a role, its grants, class grants and upload policy; make or change an API key | `ADMIN` alone (issue 154); the pages' own permissions show them | - (administration, not files) |
| See, make, change, delete webhooks (2.19.0) | `WEBHOOKS_PAGE`, `SAVE_WEBHOOK`, `DELETE_WEBHOOK` | **none** - see "Webhooks" below |
| Check out, extend, or check in a file (roadmap 13.4) | `CHECK_OUT_FILE` (included in `USER` via `FILE_WRITE`) | `WRITE` on the file's folder |
| Force-unlock another user's checked-out file (roadmap 13.4) | `FORCE_UNLOCK_FILE` (`FILE_LOCK_ADMIN`, `ADMIN` by default) | `WRITE` on the file's folder |
| Run an on-demand SHA-256 storage integrity check (roadmap 13.2) | `RUN_INTEGRITY_CHECK` (`SETTINGS_ADMIN`) | - (whole storage) |
| Mount folders as a network drive over WebDAV (`/dav/**`, roadmap 13.19, [docs/webdav.md](webdav.md)) | `WEBDAV_ACCESS` (`WEBDAV`, `ADMIN` by default; NOT in `USER`) | Each operation checks the same endpoint permission (`DOWNLOAD_FILE`, `SAVE_NEW_FILE`, `SAVE_NEW_FILE_DETAILS`, `REST_CREATE_FOLDER`, `REST_DELETE_FILE_INFO`, `REST_DELETE_FOLDER`, `REST_DELETE_FOLDER_TREE`, `CHECK_OUT_FILE`, …) and the user's folder/class grants (`READ` or `WRITE`) |
| Document Control (`/document-control/**`) & Word Templates (`/word-templates/**`, [docs/document-control.md](document-control.md)) | `USER` receives `DOC_CONTROL_CORE` and `WORD_TEMPLATES_USE`. `DOC_CONTROL_MANAGER` adds `DOC_CONTROL_MANAGEMENT`, `DOC_CONTROL_COORDINATION`, and `WORD_TEMPLATES_ADMIN`. `DOC_CONTROL_ADMIN` covers sensitive org-unit grants. | Enforces endpoint permissions, `org_unit` role grants + participation + confidentiality (`DocControlScopeService`), and normal DMS folder `WRITE` grants on generated Word template outputs |
| Change one's own local password (roadmap 13.14) | any signed-in local user (`isAuthenticated()`, `/account/change-password`) | - (own account only; AD-only accounts excluded) |

---

## API keys

* A key is made on **کلیدهای API** for one integration, with **its own folder grants** - `READ` or `WRITE` per folder -
  and its own capabilities: an S3 key may create folders, delete files, delete folders; a v1 key may give people access to
  what it may write to, and may make a file public as it uploads it (`public-file`, issue 152) - each off unless it is ticked,
  though the v1 keys made before that second switch have it on. Kind `V1` (Bearer, the v1/v2
  routes) or `S3` (Signature V4, the S3 surface).
* It reaches **exactly its grants**: not its creator's roles, not ADMIN's bypass even if its creator is an
  administrator, **never a class grant**, nothing given to a person, and regardless of the folder-access switch.
* It may upload what **its own upload policy** allows, or the system-wide policy - never its creator's.
* It can be renewed, revoked, reissued; a revoked key reaches nothing.
* **Making, changing, renewing, reissuing and switching on a key is an administrator's** (issue 154): a key may be given any folder. Whoever
  holds the key pages' permissions without ADMIN sees them, and may switch a key off or revoke it (`REVOKE_API_KEY`).

---

## Outside folder access: public files and share links

Two ways out deliberately bypass folder access, each narrow:

* **Public files** (`/files/public-files`): only revisions marked public, listed to signed-in people or to everyone, as the
  setting `public-files.anonymous` says.
* **A share link**: one revision, behind its token - with its expiry, optional password and download cap - made only
  by someone who may read it. Revoking it closes it; while its file is in the recycle bin it answers nothing, and once
  the file is restored it answers again (if it has not expired); a purge removes it.

---

## The recycle bin

Since 2.18.0 every delete moves what was deleted into the bin (roadmap 13.1): **one folder outside the tree** - no
parent, id 0, path `/0/` - each deletion in a folder of its own beneath it. Nothing in it is reached by anybody:

* **No grant covers it.** Every grant names a folder under the root, so none is a prefix of `/0/` - not a grant on
  the root, not a class grant of no scope (scoped to the root's path, not `/`). A deleted folder keeps its grants (a
  restore brings them back), and `GrantedFolderPath`, the grant queries and `FolderAccess` leave out every grant whose
  folder - or class grant's scope - is in the bin. A class grant does not reach a deleted folder of its class.
* **An administrator does not reach it either.** `FolderAccess` refuses a path in the bin to every reader, unrestricted
  ones included; `ReadScopeSql.readable` and `visible` are `path NOT LIKE '/0/%'` for them, and every list written for
  them says so (`Bin`). A file or folder in the bin named by its id is a **404** (`FolderAccessService.requireOutsideBin`),
  as an id nobody has - never a refusal that would say it exists.
* **Who may restore an entry** is whoever may **write** where it was deleted from - as access stands now, folder and
  class grants alike - and an administrator; the bin page lists exactly those entries, and the entry's origin path
  follows its folder while that is in the tree (a move of it rewrites the entries). Restoring also needs write where
  it goes. **Purging** needs `PURGE_TRASH` as well.
* What is in the bin still counts against the **quotas** above where it was deleted from, until it is purged.

---

## Retention and legal hold

Folder access says who may delete. These say that **nobody** may, for now (roadmap 13.5, package `retention`) - not an
administrator, not an API key, not the nightly purge:

* **A rule** keeps the files of a folder and all beneath it, of the folders of a class wherever they are, or of a class beneath
  a folder, for so many months from the day **each revision** was stored. Of several rules over a file the longest holds. When
  the last revision's time is up nothing happens by itself: the file appears on **آمادهٔ امحا**, and somebody with
  `DISPOSE_FILES` sends it to the recycle bin.
* **A legal hold** names folders and files, and keeps them - whatever their age, whatever rule covers them - until it is
  released with a reason. A folder is held with everything beneath it, now and later; a file wherever it is moved. A hold is
  never removed from the list, only released.
* **What is refused** (409, in words; `AccessDenied` on S3): deleting the file, the revision, or a folder above them; moving a file
  or a folder out of a held folder, or out from under a rule that still keeps it to where none, or a shorter one, does;
  changing a folder's class so; restoring from the bin so. Reading, downloading, new versions and renames are as before.
* **What is in the bin already** is asked by where it was deleted from: a rule or a hold placed afterwards keeps it from
  being purged. It can be restored.
* **Concurrent holds/rules and purges** (issues 193, 204): placing a legal hold (`LegalHolds.holdFolder` / `holdFile`) or
  changing a retention rule (`RetentionRules`) holds `FolderClassLock` exclusively, while `TrashPurge`, `FileService.moveFile`,
  and file/revision restores hold it shared (folder restores hold it exclusively) **before** locking `trash_entry` or `file_info`.
  If the hold or rule commits first, the purge sees it and is refused; if the purge commits first, the hold stands on the
  folder, the entry is gone, and the audit/file history records `FILE_PURGED` before the hold.
* **With no rule and no hold nothing changes.** Every step is in the action history.

## Webhooks: names sent out, whoever may read the folder

A webhook (2.19.0, roadmap 13.18) sends what happens to the files of a folder - their names, keys, sizes, ids, the
folder's title, who did it - to an address outside the application. **Folder access does not apply to it**: a
subscription is not a reader, and it is sent every matching change beneath its folder, whatever its maker may read.
That is why its permissions (`WEBHOOKS_PAGE`, `SAVE_WEBHOOK`, `DELETE_WEBHOOK`, the group "وب‌هوک‌ها") are ADMIN's
alone at the start, kept out of USER (`PermissionGroupTest`), and given to another role only knowingly. What bounds a
subscription instead: the hosts it may call (`filemanagement.webhooks.allowed-hosts`, checked at every send), the bin
(nothing in it is sent), and what a body never carries - a file's bytes, its text, a metadata value. Every change to a
subscription is in the action history, without its secrets.

---

## Recipes

* **A department that sees one kind of folder in every company** - give the kind a class, give the folders that class
  (once, from the top folder's page: set the class on the container, apply the rules below), and give the
  department's role a class grant on it. New companies and contracts made by n8n carry the class from then on.
* **The same, for some companies only** - the same grant with a scope: the folder above those companies, or one grant
  per company.
* **Everything of one company** - a folder grant on the company's folder.
* **Read-only auditors** - `READ` folder grants (or class grants), and permissions without the write ones.
* **An integration** - an API key with folder grants on its bucket or folder, and only the capabilities it needs.
* **Everything of one company, on a stick** - the company's folder in the explorer, «دانلود پوشه (ZIP)»; or
  [API v1](api-v1.md#a-folder-as-one-zip), by its S3 path.
* **One letter for three people and a unit** - open the file, «دسترسی‌ها», and give it to each; it stays filed where it belongs.
* **A department's folder for an outside auditor, for a month** - give the folder to the auditor's account for 30 days.
* **Someone must not see a subfolder of a folder they otherwise see** - there is no deny. Restructure so the subfolder
  is beside what they see rather than inside it, or give the part they see its own class and grant only that.

---

## Checking what someone reaches — Access Report (roadmap 13.7)

The **Access Report** (`/settings/access`, permission group `ACCESS_REPORT`: `ACCESS_REPORT_PAGE` to view and export,
`ACCESS_REPORT_REVIEW` to record periodic review sign-offs; administrators' by default) answers the five audit questions
of ISO 27001 A.5.15–A.5.18 directly from the live authorization tables and gives the exact reason for every grant:

1. **Who may reach this folder?** (`tab=folder`) — every person and API key reaching the chosen folder (`ADMIN` bypass,
   direct user grant, role folder grant on the folder or an ancestor, role class grant matching `class_path` within
   scope, folders given to a person, a role or a unit, and API key folder grants), with effective verb (`READ`/`WRITE`) and exact reasons. Tested by
   `AccessReportTest` to agree with `FolderAccessService.accessFor(userId)`.
2. **What may this person reach, and do?** (`tab=user`) — roles, functional permissions with their source roles, all
   direct/role/class grants with covered folder counts, and last sign-in timestamp.
3. **What does this role give, and to whom?** (`tab=role`) — permissions, folder grants, class grants, upload policy
   summary, paged holders, and last review sign-off.
4. **What may this API key reach?** (`tab=key`) — folder grants with covered counts, key capabilities, upload policy,
   expiry/revocation, creator status, last use, and last review sign-off.
5. **What is open outside folder access?** (`tab=open`) — public files (total count, breakdown by folder, paged list)
   and live temporary share links (file, version, creator, expiry, password protection flag, download count/limit).

The default **Findings** tab (`tab=findings`) highlights privileged accounts (`ADMIN` and access-changing permissions),
disabled accounts that still hold grants, active accounts with grants that have not signed in for N days (default 90),
unused/expired/disabled-creator API keys, broad root/top-level grants, unused roles, share links without password or
download cap, and roles/keys unreviewed within the review window.

* **Periodic review sign-off (`access_review`, V3.30):** authorized reviewers record a timestamped sign-off with an
  optional note on the overall report, a role, an API key, a folder, or a user.
* **Audit & privacy:** every access report view, export, and review sign-off is written to `action_history`. Excel
  exports (`/settings/access/export.xlsx`) include only `username` and `fullName` — never national codes, phone numbers,
  or email addresses.
* When `filemanagement.folder-access.enabled=false`, the page displays a clear warning banner explaining that folder
  grants are not yet enforced.

---

## For developers: where it is enforced, and the rules that keep it true

### The pieces

* **`FolderAccessService.accessFor(principalId)`** resolves a request's access once, into a `FolderAccess`: unrestricted
  (ADMIN, or enforcement off for a person), or the reduced, sorted paths it may read and write. Two statements: the
  person's own grants, then their roles' folder grants and what their class grants cover - the folders of the class
  within the scope, and the scope itself when it lies under one and the folders given to them, with the folders of the files given to them
  (`FolderRepository.findGrantsThroughRolesAndShares`). An API
  key: `accessForApiKey`, its own grants only. Asked for one folder or file - `canRead`, `canWrite`, `visible`,
  `visibleChildIdsUnder` - each a lookup in a sorted set.
* **`GrantedFolderPath`** is the same in SQL: one row per (person or key, grant) - a folder grant's folder path, or a
  class grant's scope path (`/` for everywhere) with its `class_key` (`/9/`). Every list, search, report and listing
  asks "is this folder under one of the reader's rows?" against it - never the readable folders as a list of ids
  (issue 114).
* **`AccessShareSql.REACHING`** (13.25) is who a live share reaches - a person, the holders of a role, the people of a unit - and the
  only place that says it: `GrantedFolderPath` takes the folders from it, `OpenedFile` and `ReadScopeSql.withFiles` the files, the
  notifications and «به اشتراک گذاشته با من» the people.
* **`FolderAccess.openedIn`** - the folders of the files given to a reader. They are on the way (`visible`, `isOnPathTo`), and never
  readable (`canRead`): a folder's listing then holds the reader's own files only (`FileInfoRepository.findOpenedInFolder`).
* **`folder.class_path`** - the ids of the classes of the folder and every folder above it (`/3/9/`). A class grant
  covers a folder whose path is under the grant's and whose class path holds its key. Written when the folder is made,
  then **only by SQL** (`rewriteClassPaths`, from the database's values) on a move or a change of class; repaired at
  start (`ClassPathRepair`); asserted by `findRowsWhoseClassPathDisagrees`.
* **`ReadScopeSql`** writes the grants CTE and the conditions for native SQL - `granted`, `readable`,
  `grantedWithSignposts` / `visible`. The JPQL lists use the same predicate through `GrantedFolderPath`
  (`FileInfoRepository`, `FileShareLinkRepository`, `ReadableFolders`).
* **`FolderReadScope.classes`** - whether the reader holds a class grant. Without one, the statements are exactly what
  they were before class grants (class rows not read, no class test); with one, the class test is
  `strpos(class_path, class_key) > 0`. The difference is a planner's: a second `LIKE` made PostgreSQL misjudge a
  reader's folders and plan the content search 100× slower (issue 125).

### Rules for a change

0. **Every endpoint must declare explicit access control.** Never add an unguarded controller, AJAX
   resource, or REST API handler. Every protected handler carries `@PreAuthorize` referencing a
   `PermissionEnum` constant registered in a `PermissionGroup` (or `isAuthenticated()` strictly for
   self-service account routes like `/account/change-password`), and `EndpointGuardTest`,
   `PermissionNamesTest`, and `PermissionGroupTest` must stay green.
1. **A new operation on a file or folder asks folder access** - `requireReadAccess` / `requireWriteAccess` on the
   folder it acts in - besides its `@PreAuthorize`. Every account holds USER, so an operation that forgets it lets
   everybody do it (issue 90).
2. **A new list filters in SQL**, with `ReadScopeSql` or the `GrantedFolderPath` predicate - including the class test -
   never by reading rows and filtering in Java, never with an `IN` of folder ids.
3. **A new way to make a folder goes through `FolderService.create`** (the class, its template, the refusal); **a new
   way to move one or change a class rewrites `class_path` by SQL** under `FolderClassLock` held exclusively (making
   a folder holds it shared), and its test asserts `findRowsWhoseClassPathDisagrees` empty. A nightly check
   (`ClassPathCheck`) sets right and reports any row that disagrees.
4. **A change to how a grant covers a folder** changes `GrantedFolderPath`, `ReadScopeSql`, the JPQL predicate and
   `FolderAccess` together - and `FolderClassAccessTest`'s random trees, which compare the Java answer, the SQL answer
   and an oracle written from the definitions, must still agree. Measure it with `-Pscale`: estimates decide plans.
5. **Opening a file is not reading its folder** (13.25). `requireReadAccess` asks the folder and is **not** widened. An operation that a
   file given to somebody should answer calls `requireOpenAccess` - today the file's page, its revisions, preview and download, and the
   drive's `GET` - and a new *list or search of files* uses `ReadScopeSql.withFiles` with `readableFile`, or in JPQL the
   `...ReadableOrOpened` queries, and only when `FolderReadScope.files()`: everybody else's statement stays what it was. A new kind of
   recipient changes `AccessShareSql.REACHING` and `AccessGrantReader`. `AccessShareTest` compares, over random trees, what opens, what is
   listed, what the SQL says and what "who has access" and the access report say, with an oracle.
6. **Keys stay out of class grants**, and of shares: a key's rows in `GrantedFolderPath` are its folder grants alone
   (`FolderClassAccessTest.keysHaveNoClassGrants`).
7. **Nothing in the recycle bin** (2.18.0): a new list for an unrestricted reader leaves out `path LIKE '/0/%'` (or is
   bounded by a path in the tree); a new way to read a file or folder by id calls `requireOutsideBin` or goes through
   `requireReadAccess` / `requireWriteAccess`, which do; a new grant source leaves out folders in the bin. A new way
   to delete goes to the bin (`Trash`), never removes - only `TrashPurge` does. `TrashExclusionTest` asks it of every
   kind of grant.
8. **Retention and legal hold** (13.5): a new way to delete, move, reclass or restore a file or a folder asks
   `RetentionProtection` before it writes - `Trash`, `TrashPurge`, `TrashRestore`, `FileService.moveFile`, `FolderService.move`
   and `FolderClassAssignment` do. `RetentionTest` asks it of each way; `RetentionScaleTest` measures it.
