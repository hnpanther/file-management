# UI guidelines

This document defines the visual and user-experience conventions for the application's Thymeleaf
interface. New pages must remain consistent with the current design, render Persian and mixed-direction
content correctly, and run without any production-time internet access.

## Design direction

The interface is a clear, professional administrative workspace built on an application shell: a
flat deep-green top bar for identity and the account menu, and a light sidebar holding the primary
navigation. Surfaces, borders, and the page background are **neutral grey**; green is reserved for
the top bar, primary actions, and active state. Blue or navy must not become the primary color.

Restraint is what makes the product read as enterprise software rather than a consumer app: shallow
elevation, small corner radii, no hover lift on controls, no decorative gradients or imagery.

The main task of a page should be visible in the first viewport. Avoid marketing-style hero sections,
decorative imagery, and excessive vertical spacing in working screens.

Design priorities, in order:

1. Readability and task completion speed.
2. Correct rendering of Persian text, numbers, and Latin file names.
3. Keyboard and screen-reader accessibility.
4. Mobile support and browser text zoom.
5. Visual consistency across all routes.

## Offline runtime assets

Nothing the interface needs may come from the internet, and nothing may depend on Maven resolving
an artifact at runtime. Every asset is a file in the source tree under `static/`.

| Asset | Version | Served from |
|---|---:|---|
| Tailwind CSS (compiled) | 4.3.3 | `static/css/app.css` |
| Alpine.js, its **CSP build** | 3.16.3 | `static/vendor/alpine/alpine.csp.min.js` |
| Bootstrap Icons | 1.13.1 | `static/vendor/bootstrap-icons/` |
| jQuery *(transitional)* | 4.0.0 | `static/vendor/jquery/` |
| Select2 *(transitional)* | 4.1.0 | `static/vendor/select2/` |
| Vazirmatn | 33.003 variable | `static/css/fonts/vazirmatn/` |

**Never load an asset from `/webjars/`.** WebJar URLs only resolve if Maven populated the local
repository with that exact artifact. An IDE or CI whose `~/.m2` is partly populated serves a 404
for every asset; because a 404 for a script is delivered as HTML, the browser reports
`Uncaught SyntaxError: Unexpected token '<'` on a completely unstyled page. This failure has been
hit twice. Vendored files cannot fail that way. `UiResourceTest` fails the build if a `/webjars/`
URL reappears or a vendored file goes missing.

Licences and provenance for the vendored files are recorded in `static/vendor/README.md`.
That inventory also records the date and scope of the latest upstream security review.

## Styling: Tailwind

The stylesheet is written in `src/main/frontend/app.css` and compiled with the Tailwind CLI:

```
npm run build:css     # once
npm run watch:css     # while working on the UI
```

### What Node is for, and what it is not for

`node_modules/` exists in this repository for exactly one job: running the Tailwind CLI to turn the
stylesheet source into the stylesheet the application serves.

```
src/main/frontend/app.css                 the file you edit (Tailwind directives + @layer blocks)
        |
        |  npm run build:css              the only thing Node ever does here
        v
src/main/resources/static/css/app.css     generated, minified, and COMMITTED
```

`package.json` has two dependencies and both are `devDependencies`: `tailwindcss` and
`@tailwindcss/cli`, pinned to the same version. There is no bundler, no framework, no build step for
JavaScript - the vendored scripts under `static/vendor/` are shipped as they were downloaded.
`node_modules/` is about 20 MB, is in `.gitignore`, and is restored with `npm install`.

**The application never needs Node.** The compiled `app.css` is committed, so:

* `./mvnw package` works with `node_modules` deleted - checked by deleting it and building;
* `./mvnw verify` needs a JDK and a Docker daemon, and nothing else;
* the running application has no relationship with Node at all;
* a deployment needs a JDK - see [deployment.md](deployment.md).

`UiResourceTest.nothingInTheBuildRequiresNode` keeps it that way: it fails if `frontend-maven-plugin`
or `exec-maven-plugin` ever appears in `pom.xml`, which are the two ways a Maven build starts
depending on Node.

### The rule, and what happens if you forget it

**If you edit `src/main/frontend/app.css`, run `npm run build:css` and commit both files in the same
commit.**

Forgetting is quiet. The source has your new rules, the served file does not, and the application
starts and runs with no error anywhere - the new styles simply are not there, and a class that was
never compiled renders as an unstyled element. Tailwind only emits the utilities it finds in the
sources listed in the `@source` lines at the top of `app.css`, so a utility used in a *new* template
does not exist in the compiled file until the next build either.

### Why the output is committed rather than built by Maven

Nothing the interface needs may be fetched at runtime or resolved by Maven at request time. Both
failure modes reach the browser identically: a 404 for a script is served as HTML, so the page
arrives unstyled with `Uncaught SyntaxError: Unexpected token '<'` in the console and nothing that
points at the real cause. That has happened twice here with `/webjars/` URLs on a machine whose
`~/.m2` was only partly populated.

Committing the generated file removes the whole class of failure, and keeps the build reproducible
for anyone with a JDK - including a CI runner and an air-gapped server. It is also the pattern any
future front-end work has to follow: a framework with a bundler would have to commit its output the
same way, or `nothingInTheBuildRequiresNode` and the JDK-only deployment promise both stop being
true.

Right-to-left needs no separate stylesheet: Tailwind logical utilities (`ms-*`, `me-*`, `ps-*`,
`pe-*`, `start-*`, `end-*`, `text-start`, `text-end`, `border-e`) flip automatically under
`dir="rtl"`.

### The compatibility layer

The page templates are Bootstrap 3-era markup - `glyphicon`, `fa`, `well`, `control-label`,
`form-horizontal`, `col-md-6`. Rather than rewrite every template at once, the `@layer components`
block in `app.css` re-implements those class names on Tailwind, so the whole application picked up
the new design in one step. **This layer is temporary.** Convert page bodies to plain utilities one
at a time, and delete each block here as its last consumer disappears. Legacy icon markup
(`glyphicon`, `fa`) is hidden outright, because no stylesheet ever backed it.

## Behaviour: Alpine.js

Interaction state is declared in the markup - the sidebar drawer, dropdowns, disclosure. Bootstrap's
JavaScript is gone, so `data-bs-*` attributes do nothing; use Alpine instead:

```html
<div x-data="{ open: false }" @click.outside="open = false" @keydown.escape="open = false">
  <button @click="open = !open" :aria-expanded="open">...</button>
  <div x-show="open" x-cloak x-transition.opacity.duration.120ms>...</div>
</div>
```

Always pair `x-show` with `x-cloak`, or the element flashes before Alpine initialises.

### What the content security policy asks of a page

The browser runs only scripts of this site's own files and scripts carrying the answer's nonce (`ContentSecurityPolicy`,
[arch.md](arch.md#the-content-security-policy)). Written any other way, a script does nothing and says so only in the
browser's console. So:

* **A script in a page** carries the nonce: `<script th:nonce="${cspNonce}">`. Longer than a few lines, it is better a
  file in `static/js/`.
* **No `onclick`, `onchange`, `onsubmit`** or `javascript:` address, nor one put in by a script. A button says what it is
  with a `data-` attribute and a listener acts on it. `app.js` has the common ones:

  | On the element | Does |
  |---|---|
  | `data-confirm="question"` on a button or a form | asks first; refused, nothing is sent |
  | `data-submit-on-change` on a list | sends its form when another choice is made |
  | `data-fill="id" data-fill-value="..."` on a button | writes the value into that field |

* **Alpine is the CSP build**: it reads an expression itself instead of handing it to the browser's `eval`. What it
  does not take: an arrow function, a template string, `?.`, `new`, two statements with a `;`, `+=`
  and a global name (`window`, `document`, `fetch`, `JSON`). Such logic goes into a method.
* **A component is registered**, not looked up on `window`: `document.addEventListener("alpine:init", () =>
  Alpine.data("name", factory))`, in a script that runs before Alpine starts. The simple ones stay in the markup:
  `x-data="{ open: false }"`.
* **A style attribute is allowed** (`'unsafe-inline'` for styles only): Alpine's `x-show` and `:style` write them.

`CspTemplatesTest` fails on an inline handler, a script without the nonce, or an expression with what the CSP build
refuses. `FILEMANAGEMENT_CSP_MODE=report-only` shows on a running service what would be stopped, without stopping it.

`static/js/app.js` holds only what is genuinely global: active-navigation marking, the search-box
Enter key, `window.appCsrf()` for hand-written requests, and `window.appSessionExpired()`.

### An expired session

A resource endpoint answers a script's call with `401` once the session has ended - never with a
redirect to the login page (issue 77; the security chain tells a script from a person by
`X-Requested-With: XMLHttpRequest` or an `Accept` that asks for JSON). Every jQuery page handles it
for free: `app.js` registers one `ajaxError` hook that calls `window.appSessionExpired()`, which
goes to `/login`. A page that uses `fetch` checks `response.status === 401` itself and calls the
same function - or, like the explorer, shows its own message with a way back in, because it has
state on screen worth keeping. Send both headers on every hand-written request:

```js
fetch(url, { headers: { "Accept": "application/json", "X-Requested-With": "XMLHttpRequest" } })
```

Without them the request looks like a person navigating and gets the redirect.

jQuery and Select2 are still loaded for page AJAX and dependent dropdowns that have not been
converted to `fetch` + Alpine. They are transitional; remove them with their last consumer.

### Inline JavaScript in templates

A `<script>` that needs a message or a URL from Thymeleaf must declare `th:inline="javascript"`.
Inlining then emits a **quoted, escaped** JavaScript literal, so the expression must not be wrapped
in quotes of your own:

```html
<script th:inline="javascript" th:nonce="${cspNonce}">
    let contextPath = [[@{/}]];              /* correct   -> "/"   */
    if (confirm([[#{js.confirmDelete}]])) {} /* correct           */
</script>
```

Writing `"[[@{/}]]"` yields a doubly quoted value and breaks the script; omitting `th:inline="javascript"`
produces an unquoted bare value and breaks it the other way. Both mistakes have been made here.

## Shared template assets

Shared dependencies are declared in `templates/fragments.html`:

```html
<th:block th:replace="~{fragments.html :: head-assets}"></th:block>
<th:block th:replace="~{fragments.html :: scripts}"></th:block>
```

Use `head-assets-select` and `scripts-select` only on pages that actually use Select2. Do not create a
page-specific stylesheet unless the page contains a genuinely unique component. Extend the shared
tokens and component rules in `static/css/app.css` instead. Shared behavior belongs in
`static/js/app.js`; page-specific AJAX logic may remain next to its Thymeleaf template.

Every user-facing template starts with:

```html
<html lang="fa" dir="rtl"
      xmlns:th="http://www.thymeleaf.org">
```

Templates that use authorization attributes also declare:

```html
xmlns:sec="http://www.thymeleaf.org/extras/spring-security"
```

## Language, typography, and bidirectional text

The user interface is Persian and right-to-left. Prose and form content stay at 16px; interface
chrome - data tables, navigation, buttons, form controls - drops one step to 14px, which is how
document-management products stay dense without hurting the
readability of actual content. Nothing goes below 14px except small-caps section labels and badges. Write concise Persian labels with correct spacing and half-spaces.

Vazirmatn is the base typeface and includes suitable Latin glyphs. Apply the `technical` class to file
names, usernames, identifiers, extensions, and other technical values. It uses
`unicode-bidi: plaintext` to prevent mixed Persian and Latin content from being reordered incorrectly.
Add `dir="ltr"` when a complete value has an inherently left-to-right direction, such as a hash or full
filesystem path. Never change the direction of an entire page or table to fix one Latin value.

Source-code comments and project documentation are written in English. Visible interface copy remains
Persian unless a technical term must retain its established English form.

### Dates

Dates are shown in the Jalali (Solar Hijri) calendar with Persian digits, and the time alongside
where the value has one - `1405/06/24 07:27`, rendered in Persian digits. The database and every
DTO hold instants (2.2.0); only the rendering has a calendar and a zone, at the point of use, and
the zone is the installation's (`filemanagement.time-zone`, `Asia/Tehran`), never the server's or
the browser's.

* Server-rendered pages call the `jalali` bean: `th:text="${@jalali.format(fd.getCreatedAt())}"`.
  It is `JalaliDate` in `util/`, a port of the *jalaali-js* arithmetic with no dependency, and
  returns an empty string for a missing value so a page never fails on one.
* Pages that render from JSON in the browser (the explorer) use `Intl.DateTimeFormat("fa-IR")`,
  which the browser ships with - no locale data is downloaded - with `timeZone:
  window.appTimeZone()`, read from the `<meta name="app-time-zone">` every page's head carries. A
  Gregorian date and time in a script is `window.appDateTime(iso)` (`app.js`), and a Jalali one, written as the
  server writes it, `window.appJalaliDateTime(iso)`.

Give a date cell `dir="ltr"`: the digits are Persian but the order of the parts is left-to-right.
Never print a raw `Instant` into a template, nor slice an ISO string in a script; the ISO form is
what an unformatted value looks like - in UTC, three and a half hours off what people expect - and
`FilePreviewPageTest` fails the file page if one appears.

## Interface copy

Persian copy lives in `src/main/resources/messages.properties`, beside `application.properties`.
Templates reference a key with Thymeleaf's `#{...}`; Java resolves one through `MessageSource`.

```html
<h1 th:text="#{login.title}">[prototype text, replaced at render time]</h1>
<button th:aria-label="#{nav.aria.open}">...</button>
<title th:text="#{login.pageTitle(#{app.name})}">[title, takes the app name as {0}]</title>
```

Keys are grouped by area: `app.*`, `nav.*`, `login.*`, `error.*`. Add the key to the bundle first,
then reference it.

Persian left *between tags* is Thymeleaf prototype text - it is replaced at render time and makes a
raw template readable in a browser, so keep it. Persian inside an **attribute** is a real
untranslated string, because nothing replaces it; `MessageBundleTest` fails the build on one.

`MessageBundleTest` also verifies that every `#{key}` used by a template or by Java exists in the
bundle, and that the bundle decodes as UTF-8.

All current user-facing templates are registered in `MessageBundleTest.EXTERNALISED`. Keep that list
complete when adding a template. Persian literals still inside controllers are tracked as
[issue 26](issues.md#26-persian-ui-strings-hardcoded-in-java--s3).

## Design tokens

Colors, corner radii, shadows, and shell dimensions are defined in the Tailwind `@theme` block in
`src/main/frontend/app.css`. Deep green represents primary actions, a brighter green represents
positive emphasis, and red is reserved for destructive actions. Reuse the `brand-*`, `ink-*`, and
semantic state scales instead of adding arbitrary colors to templates.

Spacing follows an approximate 4px rhythm. The default card radius is `0.5rem` (`--radius-card`),
controls use `0.375rem` (`--radius-control`), and primary controls are approximately 44px tall.
Define text sizes in `rem` so browser font scaling remains effective.

## Page patterns

### Lists

Use `container-fluid app-content`, followed by a `page-header` and a `card`. Place search controls above
the table at the same visual level. Use a side filter only when the page has more than two independent
filters. Tables belong inside `table-responsive`, column headers require `scope="col"`, and empty
results must show a concise, actionable empty state instead of an empty table. Keep row actions short
and group related actions together.

### Forms

Place the page title before the form and each label above its control. A placeholder never replaces a
label. Forms use `form-grid` for a responsive one/two-column layout and `form-actions` for a consistent
footer. Put naming rules and upload restrictions next to the relevant control with `form-text`. Use one
clear primary action such as Save or Upload and a secondary Back action. Success messages use
`role="status"`; correctable errors use `role="alert"`. Long identifier collections, such as role
permissions, use `permission-grid`; identifiers must be allowed to wrap rather than widening the page.
File uploads use the `file-picker` pattern so the action and empty state remain Persian instead of
depending on browser-native English copy.

The upload form's hint and its file picker's `accept` come from the person's own upload limits
(`uploadLimits` / `uploadAccept` in the model), not from a fixed list; a refusal by the policy is
rendered as the form's warning message with the kind or the size and the limit.

The upload policy is one table, the `upload-rules` fragment in `fragments.html`, rendered by the settings page for the
system-wide policy and by the role page for a role's own: one row per catalogued kind, a checkbox
that allows it and a number input for its limit in megabytes. On the role page the table follows a
two-way radio (system-wide / own) through an Alpine `mode` and is disabled while the role is
governed by the system-wide policy; on the settings page the form declares `mode: 'OWN'`, so the
same binding always enables it. Above it that page has the card of the ways in (`uploadChannelsForm`): a limit for each,
an empty box for the server's own, and in the last column what holds now and whose limit that is.

The size is checked in the page before anything is sent, by `window.appUploadLimit(file, UPLOAD_LIMITS)`, against the
limits the server gave the page - never against a figure written in the script.

The content-kinds page (`settings/content-kinds.html`) is three cards: a probe form (one file
input, posts multipart to `/probe`, re-renders the page with a `probe-result` definition list), the
add-kind form (prefilled from the probe when there was one; only for `SAVE_CONTENT_KIND`), and the
catalogue table with a built-in / custom badge and a delete button on custom rows. The probe's
hex and media types are `technical` and `dir="ltr"`; everything else follows the page direction.

The upload form asks for the place with the **folder chooser** (below): opened plainly it
starts at `Home` with nothing chosen; opened from the explorer's "upload here" button -
`/files/create?folderId=` - it starts on that folder with it already chosen and its path
inlined for the first render (`window.UPLOAD_TARGET_PATH`). Either way a hidden `folderId` is
what posts, and the submit handler refuses an empty one, since the browser does not validate a
hidden input. A folder that cannot be uploaded into (the root, or outside the person's write
grants) drops the form back to an unchosen target with a message rather than an error page -
the person came to upload, and the form is where they can still do that.

### The folder chooser

One component for every "which folder?" question: `fragments.html :: folder-chooser` is the
markup, `window.folderChooser(config)` in `app.js` the Alpine behaviour, and the enclosing
element declares `x-data="folderChooser({url, initialId, initialPath, rootTitle, selectRoot,
copy})"`. It drills down through `/resource/folders/children` - the same endpoint the explorer
reads, so it shows exactly the folders the person may walk into - as a crumb row (each crumb
goes back up) and a list of child folders (each goes down, with the count badge), a page at a time:
"N more folders" brings the next, and a filter box appears once a level holds more than a page
(2.11.0, roadmap 12.4). The folder on
screen **is** the choice, updated on every step: `chosen` (`{id, title, path}`, or null while the
root is on screen and the caller does not take it) and a `folder-chosen` event on the root
element, which the upload form binds to its hidden input and the explorer's move panel to its
target - no separate "choose" click. `selectRoot` says whether `Home` may be chosen (a folder
move's target may be the root; an upload's or a file move's may not). Where the choice commits to something - a retention
rule, a legal hold - it is `false` too: with it, a form sent with nothing picked would mean everything.

### Metadata: the form, the ranges

`fragments.html :: metadata-form-editor(initial, hint, field, form, formUrl)` is every place a document is typed: the fields of the folder class's form, each in its own
kind of input, and below them rows for other keys; all of it is one JSON in the hidden input `field`. `metadata-editor(initial, hint, field)` is the same with no form.
With `formUrl` (the upload page) the form follows the folder chosen, through the window event `upload-folder`. `metadata-form-table` shows a document by the form's titles, with
what does not fit; `metadata-ranges` asks for ranges; `jalali-date-field(part, label)` is the Jalali picker for one field inside an `x-for`. The components are
`metadataEditor`, `metadataRanges`, `metadataFilter` and `jalaliDateField` in `app.js`.

### Detail pages

Present immutable information as label-and-value pairs and keep related actions in the same card.
Separate destructive actions from ordinary actions and provide a clear confirmation that explains the
effect. Never rely on color alone to communicate state.

### Login

The desktop login page uses a two-panel composition: the form is the direct task surface and the green
panel establishes application identity and context. On mobile, the contextual panel collapses to a
compact brand header so the form remains immediately accessible. Do not reuse a generic centered-card
login treatment.

## Responsive behavior and accessibility

- The sidebar becomes an offcanvas drawer below Tailwind's `lg` breakpoint and remains keyboard
  accessible; the top bar stays fixed at every width.
- Tables scroll horizontally on narrow displays; meaningful column content is not hidden to force a fit. A table of three or four
  short columns adds `table-compact` (retention, legal holds, monitoring): narrower before it scrolls, its badges on one line.
- Empty results render outside the wide table so the message remains fully visible on mobile.
- Side filters move before result content on narrow displays.
- Touch targets are approximately 44px high or larger.
- Icon-only buttons require an `aria-label`; visible text is preferred where space allows.
- Never remove keyboard focus indicators.
- Motion must respect the user's `prefers-reduced-motion` setting.
- Links that open a new tab require `rel="noopener noreferrer"`; the shared script also enforces this as
  a defensive layer.
- Session-authenticated AJAX requests must read the CSRF token and header name from the `_csrf` and
  `_csrf_header` meta elements.

## Application shell

`templates/navbar.html :: navbar` emits the whole shell — the fixed top bar and the sidebar — in a
single fragment. Pages insert it and add no wrapper of their own:

```html
<div th:replace="~{navbar.html :: navbar}"></div>
```

`app.css` offsets the page with `body:has(#app-sidebar)`, so a page that does not include the
fragment (login, error) stays full-bleed automatically. Nothing in a page template needs to know the
sidebar exists.

- **Top bar** (the fixed `header` in the fragment): brand, the sidebar toggle below `lg`, and the account menu. Keep it
  thin; it is not a navigation surface.
- **Sidebar** (`#app-sidebar`): all primary navigation, grouped into semantic `section` blocks with
  an `.app-nav-heading`. Below the `lg` breakpoint Alpine toggles it as a drawer.
- Active state is applied by `static/js/app.js`, which matches the longest link path against the
  current URL and adds `.active`.

Add a new destination by adding one `.app-nav-link` inside the right section, wrapped in the
`sec:authorize` expression that matches the endpoint's `@PreAuthorize`.

### Dropdowns inside the top bar

The account menu is an Alpine disclosure positioned relative to its trigger. Keep `x-cloak`,
`@click.outside`, and the Escape handler together so it neither flashes during startup nor traps the
user. The menu is always a white surface even though its trigger sits in the dark top bar.

## Tree component

`.app-tree` styles the file tree at `/files/tree`. The view only navigates; the tree is managed
from the explorer, and the page carries no badge or note saying so - a page states what it does,
not what it will do (drag-and-drop, roadmap 5.2, would land here or in the explorer).

The tree shows folders to any depth (one `folder` table; one `FOLDER` node type since `V2.9`,
whose children are its folders and then its files). A top-level folder's note is the title of
the tag group it carries. A search hit carries `folderIds` / `folderTitles`, the chain down to
the file, which `revealHit` opens level by level.

Rows are held as a **flat list**, each carrying its `depth`, rather than as nested markup:

```
rows = [ {depth:0, type:FOLDER, open:true},
         {depth:1, type:FOLDER, open:true},
         {depth:2, type:FILE,   open:false} ]
```

Opening a folder splices its children in after it; closing removes every following row that is
deeper. That keeps the template to a single `x-for`, supports any depth without recursive
templates, and hands drag-and-drop one ordered list to work against. Indentation comes from
`padding-inline-start` computed from `depth`, so it flips correctly in RTL.

Children load on demand from `/resource/files/tree/children?type=&id=&page=`, a page of a level at a
time - folders, then files - with a "N more" row for the rest (2.11.0). The top level opens on arrival
when it holds 30 folders or fewer. **Expand all** stops at 2,000 rows and says so: a tree of a hundred
thousand folders is opened by hand or found by the search. Do not build the whole subtree in the controller:
every `@ManyToOne` in this codebase is `EAGER`, so one node drags in its whole ancestry.

### The general settings page

`settings/general.html` is one card per switch, each a form of its own posting to the same
URL. A checkbox that is not ticked is not posted, so the controller reads absence as "off"; the
box is rendered disabled for someone who may see the page but not save it, and the save button
is not rendered at all for them.

### Retention, legal holds and monitoring

`settings/retention.html`, `legal-holds.html`, `legal-hold.html`, `disposal.html` and `monitoring.html`: a list, and a form only for who may
change it. A file's own page says what keeps it (the rule and until when, or the hold's title), and the explorer offers rename, move
and delete where they would be taken (`changeable`); what cannot be known beforehand - a rule over a folder's files - is refused with a
sentence naming the rule or the hold. Nothing that can delete is a single click: the disposal list asks first.

### Managing folders from the explorer

The explorer (`file-management/files/file-explorer.html`) is where the tree is edited, since
Phase 7 step 4 removed the taxonomy pages. Four controls sit in the content pane's toolbar,
each rendered only for a permission (`sec:authorize` on `REST_CREATE_FOLDER`,
`REST_RENAME_FOLDER`, `REST_MOVE_FOLDER`, `REST_DELETE_FOLDER`) and shown only when the folder
on screen allows it: *new folder* where it is `manageable` (the caller holds `WRITE` on it) and
`canHoldFolders` (the depth limit is not reached); *rename*, *move* and - on an empty folder -
*delete* where it is `changeable` (the caller holds `WRITE` on its parent, and it is no system folder), and - for a holder of
`REST_DELETE_FOLDER_TREE` - *delete with contents* on a full one (roadmap 10.3). No disabled
buttons stand in for what a person cannot do. The tree delete first reads the folder's details
and asks with the totals in the question - "this folder with N folders and M files inside it
will be deleted for good" (`explorer.manage.confirmDeleteTree`) - then sends
`DELETE …?recursive=true` and opens the parent; a 409 from the server's cap is shown with its
own detail, which names the count. Move opens a panel with the folder chooser and one
button, active while the chooser has a target on screen; the same panel moves the file selected
in the details pane (`openMoveFile`, `REST_MOVE_FILE_INFO`, no root). After either move the
target folder is opened - where the moved thing now is - rather than the folder the person was
in, so the move is visible.

**Selecting a folder** is distinct from opening it: a row's click opens the folder, and the
`.explorer-row-action` info button at the end of the row (or the "folder details" button in
the toolbar, for the folder on screen) selects it - `showFolder(id)` reads
`/resource/folders/{id}` and the details pane shows the folder instead of a file: label, id and
name, the trail, depth, the tag group, direct contents, total files and total folders beneath,
created and last changed by whom, and an "open" button. `selectedFile` and `selectedFolder` are exclusive; Escape
and the overlay clear both.

**System folders in the explorer** (roadmap 10.4): `Profiles` (kind `PROFILES`, a people icon)
and a personal folder (`USER_HOME`, a person icon) get no rename, move or delete button
(the server's `changeable` is false for them), `Profiles` gets no "new folder" or "upload here" either, and a folder with
a quota shows `used / quota` in its details pane (`explorer.details.quota`).

**Downloading from the explorer** (roadmap 10.2) needs no visit to the file page. Every file
row, every file hit in a search, and the details pane carry a download of the file's *latest
revision*: of the latest version, the format uploaded last (`latestFileDetailsId` and
`latestFormat` on the content read, chosen by creation time and then id). The link is the same
`/files/file-info/{id}/file-details/{revision}/download` the file page offers for that
revision, so it is one endpoint and one permission (`DOWNLOAD_FILE`, `sec:authorize` on the
control); the row's link is an `.explorer-row-action` in a last, always-visible action column
that the folder rows use for their info button, with `@click.stop` so it does not select the
row. In the pane the download is the primary button, titled with the version and format
(`explorer.details.downloadLatest`), and the file page - every version, every format - the
secondary one beneath it.

**Search** finds folders as well as files, by id or by a fragment of the name or label. The
response carries `folders` (a short list, never paged) and `hits` (files, paged); the results
pane renders the folders first, each with its trail and counts and its own info button, and the
"nothing found" state only when both lists are empty.

Create and rename share one inline form (`.explorer-manage`, under the toolbar, `x-show` on
`manage.mode`): a name (`technical`, `dir="ltr"`, a `pattern` refusing only what a file system refuses), a label,
and - when creating under the root, or renaming a top-level folder - a tag-group select fed by
`/resource/folders/tag-groups`; on a create its empty option is "new group" and reveals a name
field, on a rename it is "keep". The form posts JSON with the CSRF header
through `writeJson`, and shows a problem response's `detail` beside the buttons; a `409` on a
taken name gets its own copy (`explorer.manage.nameTaken`). Delete asks with `confirm()` and
reports a non-empty folder with `explorer.manage.deleteRefused`. After any of the three the
folder is reloaded, and the tree pane refreshed, so the new state comes from the server rather
than from the form.

## Task forms and record pages

The file and user forms group related fields under compact section headings. File selection
comes first and shows the selected name and size without changing the upload request, title
autofill, accepted formats, size checks, destination chooser or public-file default. The user
form includes a keyboard-accessible password visibility toggle; it does not change the value
or the server's password rules.

The file and user detail pages use definition lists for read-only facts and place actions beside
the information they affect. File revisions are responsive cards, each retaining the existing
download, preview, share and management permissions. The personal-folder card shows a native
progress meter when a quota exists. Existing mutation handlers, confirmation prompts and form
bindings remain in place. These components use the shared compiled stylesheet and vendored
assets only; they add no runtime dependencies.

### The role pages

`role/roles.html` lists every role with the two fixed ones (`ADMIN`, `USER`) badged, and a
**copy** action per row: a small inline form asking for the new name, which posts to
`/roles/{id}/copy` and opens the copy. `role/save-role.html` only creates: it asks for a name and
answers with the new role's edit page.

`role/role-edit.html` is one card with **three tabs** - permissions, folder access, upload policy
- built from the `page-tabs` component (below). Each tab is its own `<form>` posting to its own
address (`/roles/{id}/permissions`, `/folders`, `/upload-policy`); the controller answers with a
redirect to `/roles/{id}?tab=...` and a flash message, so the page reopens on the tab that was
saved, shows the message inside that tab only, and a reload does not post again. The upload tab is
shown to `UPLOAD_POLICY_PAGE` and saved with `SAVE_UPLOAD_POLICY`, as before.

The permissions tab starts with **permission groups** (`PermissionGroup`): one checkbox per group
with its Persian title, its technical name, a description and an "n of m" count. An inline Alpine
component (`window.rolePermissions`) keeps the two levels in step: ticking a group ticks every
member below; ticking a member by hand sets its group to ticked, partly ticked (`indeterminate`) or
unticked, and updates the count. **Only the members have a `name`**, so a group never reaches the
server. Below the groups every permission is listed once, under its group's heading, each box
carrying `data-member-of="{GROUP}"`.

A fixed role renders the same page with an `alert-info` notice, every control `disabled`, and no
save buttons; the service would refuse a post anyway. ADMIN's upload tab shows every catalogued
kind ticked at the server's cap (it is above the policy); USER's shows the system-wide policy. The copy form is a popover under the
header's copy button (`role-copy-form`), closed by Escape or a click outside; it opens from the
start edge on a phone, where the header wraps, and from the end edge wider.

### Page tabs

`page-tabs` is a `role="tablist"` strip of `page-tab` buttons at the top of a card; the active one
has `is-active` and `aria-selected="true"`. The panels below are `role="tabpanel"` sections shown
with Alpine (`x-show` with `x-cloak`) from one `tab` value on the card, which the server sets from
the model so the right tab is open on the first paint. Use it where one record has independent
parts that are saved separately; do not use it to split one form, which would post only the
visible half.

## The pages of the IMS

The eight pages under `templates/ims` are made of the same parts (`ims/parts.html`, and `ims-search-bar` and
`ims-pagination` in `fragments.html`), with the `ims-*` classes of `app.css`. A new page or a change keeps to these:

* **A record's page answers one question first: what is to be done now.** Under the title stand the stages of its way
  (`progress`, from `ImsProgress`) and one box, "next step" (`ims-next`): a sentence, one filled
  button for the usual way on, and plain ones for the others. The facts, the parts and the history come after it.
* **A list is tabs, one filter bar and a table.** Each tab is a state with its count. On a phone the
  columns that can wait are left out (`hidden md:table-cell`), and nothing scrolls sideways.
* **A form is closed until it is asked for**: a new record in a panel over the list, a rare setting under "more settings"
  (`ims-more`), and a decision that needs a word - a reason, a date, a person - in a small form at its button
  (`ims-ask`): one open at a time, closed by Escape or a click elsewhere.
* **A person, a unit, a document or a file is found by typing** (`ims-select.js`): a `select` of more than eight choices
  becomes a field that searches, with the arrow keys, Enter and Escape; one with `data-source` asks the server as one
  types. No field asks for an id. Without JavaScript it is the plain `select`.
* **A state is a word a person uses**, in a badge whose colour says how it stands; never the constant.
* **What a person may not do is not offered**, by the same rule the server refuses by.
* The scripts are `ims-select.js`, `ims-forms.js` (the form designer, the rows of a group) and `ims-approval.js` (the
  stages of an approval); texts reach them in `data-` attributes, from `messages.properties` (`ims.ui.*`).

`ImsPagesTest` walks through every page as a person does.

## The access dialog

Who has access to a file or a folder, and giving it (roadmap 13.25), is **one dialog**, `fragments.html :: access-dialog` with the component
`accessPanel` of `app.js`, put once at the end of a page. Any button opens it:
`@click="$dispatch('access-open', { kind: 'files', id: ... })"` - `kind` is `files` or `folders`, as in `/resource/access/{kind}/{id}`. It is a
`<dialog>`, so the browser keeps the focus in it, closes it on Escape and puts it above everything. What it offers is what the server
answers: `mayGive` in the answer, and the permission in the fragment's own script.

A file that was given to its reader by itself (`openedOnly` in the model of the file's page) shows what there is to read and no action;
a new action on that page goes inside `th:unless="${openedOnly}"`.

## Legacy compatibility classes

Some templates still contain class names inherited from the old Bootstrap UI, including `btn-block`,
`form-row`, `sr-only`, `input-group-addon`, `col-md-*`, and `badge-secondary`. Bootstrap is not loaded;
these names work only because the Tailwind component layer implements them. Do not add more legacy
classes. Convert a page to the explicit Tailwind patterns when editing it, then remove a compatibility
rule only after its final consumer is gone. Be especially careful with names such as `w-100`: that is
a real Tailwind spacing utility (25rem), not Bootstrap's `width: 100%` helper.

## UI change checklist

- The page declares `lang="fa"` and `dir="rtl"`.
- Navigation changes were made in the sidebar, not the top bar, and carry the matching
  `sec:authorize` expression.
- Shared fragments load the compiled Tailwind stylesheet and only the vendored scripts required by
  the page; pages with Select2 use the dedicated select fragments.
- No external `src`, `href`, or `url()` runtime reference was introduced.
- The page remains usable on mobile, desktop, and at 200% browser text zoom.
- Relevant empty, error, success, loading, and disabled states were checked.
- Technical values use `technical` or an explicit `dir="ltr"` where appropriate.
- Destructive actions use destructive styling and a clear confirmation.
- Existing validation and CSRF behavior remains intact.
- Source comments and documentation are in English.
- `./mvnw verify` passes before the change is considered complete.

### The personal folder on the user pages

The new-user form (`user/save-user.html`) carries a checkbox, `createHome`, ticked by default
and bound with `th:field` so that an unticked box posts `false` through the hidden
`_createHome`; the hint under it says what a home is (roadmap 10.4). The user's page
(`user/user-profile.html`) has a "personal folder" card: with a home, the folder as a link into
the explorer (`/files/explorer?folder=`), used and quota in megabytes with a percentage, and -
for `SET_FOLDER_QUOTA` - a one-field form posting `quotaMb` (a positive integer, or blank for
none) to `/users/{id}/home/quota`; without one, a sentence and - for `CREATE_USER_HOME` - a
button posting to `/users/{id}/home`. Both posts redirect back with a flash message
(`homeMessage`, `homeValid`) the card renders as a success or warning alert. Neither is
automatic: whether a person gets a folder is decided by an administrator, on one of these two
screens. Having one changes nothing about where a person lands after signing in - it adds an
entry to the navigation, "my folder" (`nav-my-folder`), opening the explorer at that folder in a
new tab, rendered only for somebody who has one and may open the explorer
(`UserHomeNavigation.folderIdOf`, asked from the navbar fragment through a `th:with` on a block
of its own, since `th:if` is evaluated before `th:with` on one element).

### Temporary share links

Three screens (roadmap 10.5). **The panel** (`fragments.html :: share-link-panel`, an Alpine
component `shareLinkPanel(config)` in `app.js`) asks for the validity in minutes (the cap shown,
a larger number clamped by the server), a password (optional, or required when the installation
says so - the field turns `required`) and an optional number of downloads; posts once; and shows
the URL in a read-only field with a copy button - the one time the token is ever shown. The
explorer's file pane opens it for the file's latest revision (the one the download button names)
and the file page's revision rows open it for that revision (a plain `CustomEvent` on `window`,
since the rows sit outside the panel's scope); both only for `CREATE_SHARE_LINK`, and both read
the cap, the default and the password rule from `shareLinkRules`, put on the model by
`ShareLinkRulesAdvice`.

**The landing page** (`share/download.html`) is public and uses the login page's shell: the
file's name, version and size, when the link ends, downloads left when capped, a password field
when the link has one, and one button. It never downloads on the `GET`; the `POST` does, or
renders the page again with the reason - a wrong password, or a lock with the time it ends and
the form disabled. A dead link is the ordinary 404 page, the same for every reason.

**The share-links page** (`file-management/files/share-links.html`, `/files/share-links`)
lists one's own links - or every link, for `REVOKE_SHARE_LINK` - with the file, version,
maker, dates, downloads over the cap, whether there is a password, the state as a badge, and a
revoke button on active ones that DELETEs and hides the row.

### Enabling and disabling an account

The users list shows each account's state as a badge and, for a holder of
`REST_CHANGE_USER_ENABLED`, offers the switch in the row: one `PUT` to
`/resource/users/{id}/change-enabled` - the same endpoint the profile page's button uses - and
the page reloads, so the badge and the label always say what the database says. Without the
permission the state is still shown; it is a fact about the account, not an action.

**Disabling ends the sessions the account already has** (`ActiveUserSessions`): Spring asks
`isEnabled()` when it authenticates, not on every request, so without that a person already
signed in would keep working until their session expired by itself. The next request from that
browser lands on the login page.

### The upload form fills in the title

Choosing a file puts its name - without the extension - into the empty "file title" field, and
stops doing so from the first keystroke the person makes in it (`editedByHand`). It never
overwrites what somebody typed, and picking a different file afterwards does not undo their
wording.

### Show a file in the explorer

The file page has a "show in the file explorer" button (`file.showInExplorer`, shown only to someone
holding `FILE_EXPLORER_PAGE` or `ADMIN`), and a successful upload says where the file went: the
green message carries a link to the new file's page (`file.openFilePage`) and the same explorer
link. Both lead to `/files/explorer?file={id}`.

The explorer then opens **the folder the file is in, at the page that lists it**, with the file's
row selected (`is-selected`), scrolled into view, and its details pane open. The page matters: a
folder's files are paged by name, a hundred to a page, so in a large folder the file is often not
on the first. The page is not searched for in the browser. The content read takes the file
instead of the folder - `/resource/folders/children?fileId=` - and the server works the page out
from how many names in that folder sort before the file's (`FolderContentService.contentAround`),
by the same comparison the listing sorts with. A link to a file that no longer exists shows
`explorer.fileNotFound`; one to a file in a folder the person may not read shows the usual
`explorer.forbidden`. `?folder=` still opens a folder, as the folder path on the file page does.

### A new file is private unless asked

The upload form has one checkbox under the file picker, `public-file` (`file.upload.public`, with
`file.upload.publicHint` beneath it saying what public means), **unticked**: a file is private
unless the person uploading it says otherwise. Ticked, the form sends `public-file=1`, read by
`FileService.visibilityOf` exactly as the v1 API reads it. A refused upload re-renders the form
with the box as it was sent. Public can still be switched either way afterwards from the file
page, under its own permission.

### An upload that is refused says why

Both upload forms - a new file, a new version or format - show the reason a person can act on, in
the warning box above the buttons: the file's type is not allowed, with the kinds this person may
upload listed (the upload policy's own message); the bytes do not match the extension; the name
cannot be stored, with the rule; no file, or no folder, was chosen; the chosen folder only holds
folders; a new version carries another file's name, with the name it must carry; and which
fields are missing (`form.fill`). The texts are `upload.invalid.*` and `upload.refused.*` in
`messages.properties`, carried to the page by the exception's message code. The generic
`form.invalid` is left for what a person could not have caused, such as a hidden field that does
not add up.
