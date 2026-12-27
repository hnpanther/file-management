/*
 * Shared behaviour for every page.
 *
 * Interaction state (drawer, dropdowns, dialogs) is declared in the markup with Alpine. This file
 * is only for things that are genuinely global and not tied to one element.
 */
(function () {
    "use strict";

    function normalizePath(path) {
        if (!path || path === "/") {
            return "/";
        }
        return path.replace(/\/+$/, "");
    }

    /** Marks the sidebar link that best matches the current URL. */
    function markActiveNavigation() {
        var current = normalizePath(window.location.pathname);
        var links = document.querySelectorAll("#app-sidebar a[href]");
        var best = null;

        links.forEach(function (link) {
            var path;
            try {
                path = normalizePath(new URL(link.href, window.location.origin).pathname);
            } catch (ignored) {
                return;
            }
            if (path === "/" || !(current === path || current.indexOf(path + "/") === 0)) {
                return;
            }
            if (!best || path.length > best.path.length) {
                best = { link: link, path: path };
            }
        });

        if (best) {
            best.link.classList.add("active");
            best.link.setAttribute("aria-current", "page");
        }
    }

    /** Enter in a search box runs the page's own search() rather than submitting nothing. */
    function enableKeyboardSearch() {
        document.querySelectorAll("#search").forEach(function (input) {
            input.setAttribute("autocomplete", "off");
            input.addEventListener("keydown", function (event) {
                if (event.key === "Enter" && typeof window.search === "function") {
                    event.preventDefault();
                    window.search();
                }
            });
        });
    }

    function secureNewTabs() {
        document.querySelectorAll("a[target='_blank']").forEach(function (link) {
            link.setAttribute("rel", "noopener noreferrer");
        });
    }

    /**
     * CSRF token for hand-written fetch/AJAX calls, read from the meta tags the shared head
     * fragment renders. Exposed so page scripts do not each re-implement the lookup.
     */
    /**
     * The installation's time zone (filemanagement.time-zone), from the page's head. Every time
     * the server sends is an instant; it is shown on this wall clock, never the browser's or the
     * server's (issue 24). Undefined - the browser's own zone - only on a page without the head.
     */
    window.appTimeZone = function () {
        var meta = document.querySelector("meta[name='app-time-zone']");
        return (meta && meta.getAttribute("content")) || undefined;
    };

    /** "2026-09-22 11:30" for an ISO instant, on the installation's clock; the value as it came if it cannot be read. */
    window.appDateTime = function (value) {
        if (!value) {
            return "";
        }
        try {
            var parts = {};
            new Intl.DateTimeFormat("en-CA", {
                timeZone: window.appTimeZone(), calendar: "gregory", numberingSystem: "latn",
                year: "numeric", month: "2-digit", day: "2-digit",
                hour: "2-digit", minute: "2-digit", hourCycle: "h23"
            }).formatToParts(new Date(value)).forEach(function (part) {
                parts[part.type] = part.value;
            });
            return parts.year + "-" + parts.month + "-" + parts.day + " " + parts.hour + ":" + parts.minute;
        } catch (e) {
            return String(value);
        }
    };

    /** "۱۴۰۵/۰۶/۳۱ ۱۱:۳۰" for an ISO instant: the same moment as a page of the server's shows it. */
    window.appJalaliDateTime = function (value) {
        var read = /^(\d{4})-(\d{2})-(\d{2}) (\d{2}:\d{2})$/.exec(window.appDateTime(value));
        if (!read) {
            return value ? String(value) : "";
        }
        var day = toJalaliDate(Number(read[1]), Number(read[2]), Number(read[3]));
        return formatJalaliDisplay(day.jy, day.jm, day.jd) + " " + toPersianDigits(read[4]);
    };

    /**
     * Copies text to the clipboard; resolves true when it did. The Clipboard API where the page may
     * use it (https, localhost), and the older selection copy otherwise: the application is often
     * served over plain http on the office network, where navigator.clipboard does not exist - which
     * is why the share dialog's copy button did nothing there (2.5.0).
     *
     * The selection copy has to run in the click itself, so it runs first on a page that has no
     * Clipboard API rather than after a failed await; and its hidden field goes next to `near` -
     * the button - so that inside a dialog it is in the part of the page that holds the focus.
     */
    window.appCopy = async function (text, near) {
        if (navigator.clipboard && window.isSecureContext) {
            try {
                await navigator.clipboard.writeText(text);
                return true;
            } catch (e) {
                // Refused (no permission, no focus): fall through to the selection copy.
            }
        }
        var host = (near && near.parentNode) || document.body;
        var area = document.createElement("textarea");
        area.value = text;
        area.setAttribute("readonly", "");
        area.setAttribute("aria-hidden", "true");
        area.style.position = "fixed";
        area.style.top = "0";
        area.style.left = "0";
        area.style.width = "1px";
        area.style.height = "1px";
        area.style.opacity = "0";
        host.appendChild(area);
        area.focus();
        area.select();
        area.setSelectionRange(0, text.length);
        var copied = false;
        try {
            copied = document.execCommand("copy");
        } catch (e) {
            copied = false;
        }
        host.removeChild(area);
        if (near && typeof near.focus === "function") {
            near.focus();
        }
        return copied;
    };

    window.appCsrf = function () {
        var token = document.querySelector("meta[name='_csrf']");
        var header = document.querySelector("meta[name='_csrf_header']");
        return {
            token: token ? token.getAttribute("content") : "",
            header: header ? header.getAttribute("content") : ""
        };
    };

    /**
     * The session has ended (docs/issues.md, issue 77). A resource endpoint answers a script's
     * call with 401 in that case, never with a redirect to the login page, so this is the one
     * place that decides what a page does about it: go and sign in again. The explorer overrides
     * this with an in-page message, because it has state worth keeping on screen.
     */
    window.appSessionExpired = function () {
        window.location.assign("/login");
    };

    /** Every jQuery page gets the handling for free; fetch callers call appSessionExpired themselves. */
    if (window.jQuery) {
        window.jQuery(document).ajaxError(function (event, xhr) {
            if (xhr && xhr.status === 401) {
                window.appSessionExpired();
            }
        });
    }

    /**
     * A folder chooser: one Alpine component, used wherever a page asks "which folder?" - the
     * upload form's target and the explorer's move dialog. It drills down through
     * /resource/folders/children, the same endpoint the explorer reads, so it shows exactly the
     * folders the person may walk into, and answers with the folder they pick.
     *
     * config: { url, initialId, initialPath: [{id,title}], rootTitle, selectRoot, copy: {loadFailed, more} }
     * The folder on screen is the choice, updated on every step of the drill-down: it is exposed
     * as `chosen` ({id, title, path}, or null while the root is on screen and the caller does not
     * take it) and dispatched as a `folder-chosen` event on the component's root element, for a
     * parent scope to react to.
     */
    window.folderChooser = function (config) {
        var initialId = Number(config.initialId) || null;    // a data- attribute gives it as text
        return {
            crumbs: [],        // the way down to `current`, root first
            current: null,     // the folder on screen: {id, title, kind}
            children: [],
            childPage: null,   // which page of the folder's child folders (roadmap 12.4)
            filter: "",        // narrows them by name: a level may hold thousands
            loading: false,
            error: "",
            chosen: null,

            init: function () {
                var initialPath = config.initialPath || [];
                if (initialId) {
                    this.chosen = {
                        id: initialId,
                        title: initialPath.length ? initialPath[initialPath.length - 1].title : "",
                        path: initialPath.map(function (c) { return c.title; }).join(" / ")
                    };
                }
                this.open(initialId);
            },

            open: async function (folderId) {
                if (!this.current || folderId !== this.current.id) {
                    this.filter = "";
                }
                return this.load(folderId, 0, false);
            },

            /** The next page of the folder's children, after the ones on screen. */
            more: function () {
                if (!this.current || !this.childPage || this.loading) {
                    return;
                }
                return this.load(this.current.id, this.childPage.number + 1, true);
            },

            hasMore: function () {
                return this.childPage !== null && this.childPage.number < this.childPage.totalPages - 1;
            },

            moreLabel: function () {
                var left = this.childPage ? this.childPage.totalElements - this.children.length : 0;
                return (config.copy.more || "{0}").replace("{0}", left.toLocaleString("fa-IR"));
            },

            applyFilter: function () {
                if (this.current) {
                    return this.load(this.current.id, 0, false);
                }
            },

            load: async function (folderId, folderPage, append) {
                this.loading = true;
                this.error = "";
                try {
                    var url = config.url + "?size=1&folderPage=" + folderPage
                        + (folderId ? "&folderId=" + encodeURIComponent(folderId) : "")
                        + (this.filter.trim() ? "&filter=" + encodeURIComponent(this.filter.trim()) : "");
                    var response = await fetch(url, {
                        headers: { "Accept": "application/json", "X-Requested-With": "XMLHttpRequest" },
                        credentials: "same-origin"
                    });
                    if (response.status === 401) {
                        window.appSessionExpired();
                        return;
                    }
                    if (!response.ok) {
                        throw new Error("HTTP " + response.status);
                    }
                    var data = await response.json();
                    this.childPage = data.folderPage || null;
                    if (append) {
                        // Another page of the same folder: the choice does not change.
                        this.children = this.children.concat(data.folders);
                        return;
                    }
                    this.current = data.folder;
                    this.crumbs = data.breadcrumb.concat([data.folder]);
                    this.children = data.folders;
                    // The folder on screen is the choice: drilling down is choosing, and the
                    // button below only says so out loud. Nothing is chosen while the root is
                    // on screen and the caller does not take it.
                    if (this.selectable()) {
                        this.choose();
                    } else {
                        this.chosen = null;
                        this.$dispatch("folder-chosen", null);
                    }
                } catch (e) {
                    this.error = config.copy.loadFailed;
                } finally {
                    this.loading = false;
                }
            },

            crumbTitle: function (crumb) {
                return crumb.kind === "ROOT" ? config.rootTitle : crumb.title;
            },

            /** Whether the folder on screen may be picked: any folder, or the root too when the caller allows it. */
            selectable: function () {
                return this.current !== null && (config.selectRoot || this.current.kind !== "ROOT");
            },

            choose: function () {
                if (!this.selectable()) {
                    return;
                }
                var titles = this.crumbs.filter(function (c) { return c.kind !== "ROOT"; })
                    .map(function (c) { return c.title; });
                this.chosen = {
                    id: this.current.id,
                    title: this.crumbTitle(this.current),
                    path: titles.length ? titles.join(" / ") : config.rootTitle
                };
                this.$dispatch("folder-chosen", this.chosen);
            }
        };
    };

    /**
     * A share-link panel (roadmap 10.5): one Alpine component, opened from the explorer's file
     * pane and from the file page's revision rows. It asks for the validity in minutes (the cap
     * shown, a larger number clamped by the server), an optional or required password, and an
     * optional number of downloads; posts once; and shows the URL - the one time the token is
     * ever shown - with a copy button.
     *
     * config: { createUrl: "/resource/files/file-details/{id}/share-links", maxMinutes,
     *           defaultMinutes, passwordRequired, copy: {failed, copied} }
     */
    window.shareLinkPanel = function () {
        var config = SHARE_LINK;    // the page's own script says it
        return {
            open: false,
            subject: null,      // {fileDetailsId, label}
            minutes: config.defaultMinutes,
            password: "",
            maxDownloads: "",
            busy: false,
            error: "",
            result: null,       // {url, expiresAt, maxDownloads, passwordProtected}
            copied: false,

            maxMinutes: config.maxMinutes,
            passwordRequired: !!config.passwordRequired,

            start: function (fileDetailsId, label) {
                this.subject = { fileDetailsId: fileDetailsId, label: label };
                this.minutes = config.defaultMinutes;
                this.password = "";
                this.maxDownloads = "";
                this.error = "";
                this.result = null;
                this.copied = false;
                this.open = true;
            },

            close: function () {
                this.open = false;
                this.result = null;
            },

            expiry: function () {
                return this.result ? window.appDateTime(this.result.expiresAt) : "";
            },

            submit: async function () {
                if (!this.subject || this.busy) {
                    return;
                }
                this.busy = true;
                this.error = "";
                var csrf = window.appCsrf();
                var headers = { "Accept": "application/json", "Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest" };
                if (csrf.header) {
                    headers[csrf.header] = csrf.token;
                }
                var body = {
                    minutes: this.minutes === "" ? null : Number(this.minutes),
                    password: this.password === "" ? null : this.password,
                    maxDownloads: this.maxDownloads === "" ? null : Number(this.maxDownloads)
                };
                try {
                    var response = await fetch(config.createUrl.replace("{id}", encodeURIComponent(this.subject.fileDetailsId)),
                        { method: "POST", headers: headers, body: JSON.stringify(body) });
                    if (response.status === 401) {
                        window.appSessionExpired();
                        return;
                    }
                    if (!response.ok) {
                        var problem = null;
                        try { problem = await response.json(); } catch (ignored) { }
                        this.error = (problem && problem.detail) || config.copy.failed;
                        return;
                    }
                    var created = await response.json();
                    this.result = {
                        url: created.url,
                        expiresAt: created.link.expiresAt,
                        maxDownloads: created.link.maxDownloads,
                        passwordProtected: created.link.passwordProtected
                    };
                    this.password = "";
                } catch (e) {
                    this.error = config.copy.failed;
                } finally {
                    this.busy = false;
                }
            },

            copy: async function (button) {
                if (!this.result) {
                    return;
                }
                // appCopy, not navigator.clipboard alone: over plain http - how the office network
                // reaches the server - there is no Clipboard API, and the button did nothing.
                this.copied = await window.appCopy(this.result.url, button);
                if (this.copied) {
                    var panel = this;
                    setTimeout(function () { panel.copied = false; }, 2000);
                }
            }
        };
    };

    /**
     * Who has access to one file or folder, giving it to somebody and taking it back (roadmap 13.25): the dialog of
     * fragments.html :: access-dialog, once on a page. A button anywhere opens it with the "access-open" event and
     * {kind: "files" | "folders", id}. What the dialog may do is the server's answer: `mayGive` says the person may
     * write there, the page's script whether they hold the permission.
     */
    window.accessPanel = function () {
        var config = ACCESS;    // the fragment's own script says it
        function headers() {
            var csrf = window.appCsrf();
            var sent = { "Accept": "application/json", "Content-Type": "application/json", "X-Requested-With": "XMLHttpRequest" };
            if (csrf.header) {
                sent[csrf.header] = csrf.token;
            }
            return sent;
        }
        function fill(text, values) {
            return values.reduce(function (filled, value, i) { return filled.replace("{" + i + "}", value); }, text);
        }
        return {
            target: null,       // {kind, id}
            answer: null,       // WhoHasAccessService.Answer
            loading: false,
            busy: false,
            error: "",
            done: "",
            typed: "",
            found: [],
            searched: false,
            chosen: null,       // {kind, key, title}
            subUnits: false,
            days: "",
            note: "",

            start: function (target) {
                this.target = target;
                this.answer = null;
                this.done = "";
                this.reset();
                this.$refs.dialog.showModal();
                this.load();
            },
            close: function () {
                this.$refs.dialog.close();
            },
            reset: function () {
                this.typed = "";
                this.found = [];
                this.searched = false;
                this.chosen = null;
                this.subUnits = false;
                this.days = "";
                this.note = "";
                this.error = "";
            },
            url: function (share) {
                return config.url + this.target.kind + "/" + encodeURIComponent(this.target.id) + (share ? "/" + encodeURIComponent(share) : "");
            },
            /** Fetches, and answers the response - or null once the person has been told why not. */
            ask: async function (url, options) {
                try {
                    var response = await fetch(url, Object.assign({ headers: headers() }, options || {}));
                    if (response.status === 401) {
                        window.appSessionExpired();
                        return null;
                    }
                    if (response.ok) {
                        return response;
                    }
                    var problem = null;
                    try { problem = await response.json(); } catch (ignored) { }
                    this.error = response.status === 403 ? config.copy.refused : (problem && problem.detail) || config.copy.failed;
                } catch (e) {
                    this.error = config.copy.failed;
                }
                return null;
            },
            load: async function () {
                this.loading = true;
                var response = await this.ask(this.url());
                if (response) {
                    this.answer = await response.json();
                }
                this.loading = false;
            },

            gives: function () {
                return !!(config.mayGive && this.answer && this.answer.mayGive);
            },
            search: async function () {
                var typed = this.typed.trim();
                if (!typed) {
                    this.found = [];
                    this.searched = false;
                    return;
                }
                var response = await this.ask(config.url + "recipients?q=" + encodeURIComponent(typed));
                // A slower answer to what was typed before must not replace the newer one.
                if (response && this.typed.trim() === typed) {
                    this.found = await response.json();
                    this.searched = true;
                }
            },
            choose: function (recipient) {
                this.chosen = recipient;
                this.typed = "";
                this.found = [];
                this.searched = false;
                this.error = "";
            },
            give: async function () {
                if (!this.chosen || this.busy) {
                    this.error = this.chosen ? "" : config.copy.choose;
                    return;
                }
                this.busy = true;
                this.error = "";
                this.done = "";
                var title = this.chosen.title;
                var response = await this.ask(this.url(), { method: "POST", body: JSON.stringify({
                    recipientType: this.chosen.kind, recipient: this.chosen.key, includeSubUnits: this.subUnits,
                    days: this.days === "" ? null : Number(this.days), note: this.note.trim() || null }) });
                if (response) {
                    this.reset();
                    this.done = fill(config.copy.given, [title]);
                    await this.load();
                }
                this.busy = false;
            },
            takeBack: async function (share) {
                if (this.busy || !window.confirm(fill(config.copy.confirm, [share.recipientTitle]))) {
                    return;
                }
                this.busy = true;
                this.error = "";
                this.done = "";
                if (await this.ask(this.url(share.id), { method: "DELETE" })) {
                    this.done = fill(config.copy.takenBack, [share.recipientTitle]);
                    await this.load();
                }
                this.busy = false;
            },

            heading: function () {
                return this.answer ? fill(this.answer.file ? config.copy.ofFile : config.copy.ofFolder, [this.answer.title]) : config.copy.loading;
            },
            links: function () {
                return this.answer ? fill(config.copy.links, [this.answer.shareLinks.toLocaleString("fa-IR")]) : "";
            },
            kind: function (kind) {
                return config.copy.kinds[kind] || kind;
            },
            icon: function (kind) {
                return { PERSON: "bi-person", ROLE: "bi-people", UNIT: "bi-diagram-3", API_KEY: "bi-key" }[kind] || "bi-person";
            },
            people: function (row) {
                if (row.kind === "PERSON" || row.kind === "API_KEY") {
                    return "";
                }
                var names = (row.names || []).join("، ");
                var count = fill(config.copy.people, [Number(row.people).toLocaleString("fa-IR")]);
                return names ? count + ": " + names + (row.people > row.names.length ? " …" : "") : count;
            },
            until: function (expiresAt, ended) {
                return !expiresAt ? config.copy.noEnd : fill(ended ? config.copy.ended : config.copy.until, [window.appJalaliDateTime(expiresAt)]);
            },
            by: function (share) {
                return fill(config.copy.by, [share.givenByKey ? share.givenBy + " (" + share.givenByKey + ")" : share.givenBy,
                    window.appJalaliDateTime(share.givenAt)]);
            },
            /** What gives it: the source, the class, and on which folder. */
            why: function (row) {
                var parts = [config.copy.sources[row.source] || row.source];
                if (row.classTitle) {
                    parts.push(fill(config.copy.ofClass, [row.classTitle]));
                }
                if (row.source !== "ADMINISTRATOR") {
                    parts.push(row.here ? (this.answer.file ? config.copy.fileFolder : config.copy.here)
                        : row.folderTitle ? fill(config.copy.above, [row.folderTitle]) : config.copy.everywhere);
                }
                if (row.expiresAt) {
                    parts.push(this.until(row.expiresAt, false));
                }
                if (!row.usable) {
                    parts.push(config.copy.unusable);
                }
                return parts.join(" · ");
            },
            verb: function (row) {
                return row.permission === "WRITE" ? config.copy.write : config.copy.read;
            }
        };
    };

    /**
     * The folder-access tree of the role page and the API key page (roadmap 12.4): the rows the
     * server rendered - the top, every granted folder and the way to it - and the rest added on
     * demand, a level at a time ("more" for the next page of a wide level) or by name.
     *
     * Two rules hold everything else up. A row is never removed: closing a folder hides the rows
     * beneath it, and a hidden <select> is still posted - the form posts the complete selection, so
     * a removed row would read as a grant taken away. And what a row inherits is worked out here,
     * from the selects on screen, whenever one changes - so "reached through the folder above" is
     * true of what is about to be saved, not of what was saved before.
     */
    function initFolderGrantTree(tree) {
        var rows = tree.querySelector("[data-grant-rows]");
        var template = tree.querySelector("[data-grant-row-template]");
        var search = tree.querySelector("[data-grant-search]");
        var hits = tree.querySelector("[data-grant-hits]");
        var disabled = tree.dataset.disabled === "true";
        var copy = {
            more: tree.dataset.copyMore,
            inherited: tree.dataset.copyInherited,
            inheritedWrite: tree.dataset.copyInheritedWrite,
            loadFailed: tree.dataset.copyLoadFailed,
            searchEmpty: tree.dataset.copySearchEmpty,
            expand: tree.dataset.copyExpand,
            collapse: tree.dataset.copyCollapse
        };

        function rowOf(id) {
            return rows.querySelector('.folder-grant-option[data-id="' + id + '"]');
        }

        function idsIn(path) {
            return path.split("/").filter(function (segment) { return segment !== ""; });
        }

        /** The rows directly and indirectly under this one: everything after it that is deeper. */
        function subtreeOf(row) {
            var depth = Number(row.dataset.depth);
            var found = [];
            var next = row.nextElementSibling;
            // A "more" row carries the depth of the children it stands for, so it belongs here too.
            while (next && Number(next.dataset.depth) > depth) {
                found.push(next);
                next = next.nextElementSibling;
            }
            return found;
        }

        function childrenShown(row) {
            var depth = Number(row.dataset.depth);
            return subtreeOf(row).filter(function (r) {
                return r.dataset.more === undefined && Number(r.dataset.depth) === depth + 1;
            }).length;
        }

        function setOpen(row, open) {
            row.dataset.open = open ? "true" : "false";
            var toggle = row.querySelector("[data-grant-toggle]");
            if (toggle) {
                toggle.setAttribute("aria-label", open ? copy.collapse : copy.expand);
                toggle.setAttribute("aria-expanded", open ? "true" : "false");
                toggle.querySelector("i").className = "bi text-[0.65rem] " + (open ? "bi-chevron-down" : "bi-chevron-left");
            }
        }

        /** Hidden while any folder above it is closed. */
        function refreshVisibility() {
            var closedPaths = [];
            Array.prototype.forEach.call(rows.children, function (row) {
                var path = row.dataset.path || row.dataset.parentPath + "~";
                closedPaths = closedPaths.filter(function (closed) { return path.indexOf(closed) === 0; });
                var hidden = closedPaths.length > 0;
                row.hidden = hidden;
                if (row.dataset.more === undefined && row.dataset.open === "false") {
                    closedPaths.push(row.dataset.path);
                }
            });
        }

        /** What each row is reached through, from the selects on screen: the strongest above it. */
        function refreshInherited() {
            var chosen = {};
            Array.prototype.forEach.call(rows.querySelectorAll(".folder-grant-option[data-id]"), function (row) {
                var value = row.querySelector("select").value;
                chosen[row.dataset.id] = value ? value.split(":")[1] : "";
            });
            Array.prototype.forEach.call(rows.querySelectorAll(".folder-grant-option[data-id]"), function (row) {
                var above = idsIn(row.dataset.path).slice(0, -1);
                var strongest = "";
                above.forEach(function (id) {
                    if (chosen[id] === "WRITE" || (chosen[id] === "READ" && strongest === "")) {
                        strongest = chosen[id];
                    }
                });
                var badge = row.querySelector("[data-grant-badge]");
                badge.hidden = strongest === "";
                badge.textContent = strongest === "WRITE" ? copy.inheritedWrite : copy.inherited;
                row.classList.toggle("is-covered", strongest !== "");
            });
        }

        function iconFor(depth) {
            return depth === 0 ? "bi-house-door" : depth === 1 ? "bi-folder-fill" : depth === 2 ? "bi-folder" : "bi-folder2";
        }

        /** A row for a folder the server sent (FolderGrantDTO), not yet granted anything. */
        function newRow(folder) {
            var row = template.content.firstElementChild.cloneNode(true);
            row.dataset.id = folder.id;
            row.dataset.path = folder.path;
            row.dataset.depth = folder.depth;
            row.dataset.children = folder.childCount;
            row.dataset.name = folder.name;
            row.dataset.open = "false";
            row.style.setProperty("--folder-depth", folder.depth);
            row.querySelector("[data-grant-icon]").classList.add(iconFor(folder.depth));
            row.querySelector("[data-grant-name]").textContent = folder.displayName || folder.name;
            row.querySelector("[data-grant-technical]").textContent = folder.name;
            var select = row.querySelector("select");
            select.id = "folder-grant-" + folder.id;
            select.disabled = disabled;
            row.querySelector("label").htmlFor = select.id;
            row.querySelector("[data-grant-read]").value = folder.id + ":READ";
            row.querySelector("[data-grant-write]").value = folder.id + ":WRITE";
            var toggle = row.querySelector("[data-grant-toggle]");
            if (Number(folder.childCount) === 0) {
                toggle.disabled = true;
                toggle.classList.add("is-leaf");
            }
            setOpen(row, false);
            return row;
        }

        /** "N more folders": the rest of a level, from page {@code nextPage}, in place of itself. */
        function moreRow(parent, nextPage, left) {
            var row = document.createElement("button");
            row.type = "button";
            row.className = "folder-grant-more";
            row.dataset.more = "";
            row.dataset.parentId = parent.dataset.id;
            row.dataset.parentPath = parent.dataset.path;
            row.dataset.depth = Number(parent.dataset.depth) + 1;
            row.dataset.nextPage = nextPage;
            row.style.setProperty("--folder-depth", Number(parent.dataset.depth) + 1);
            row.textContent = copy.more.replace("{0}", Math.max(0, left).toLocaleString("fa-IR"));
            row.addEventListener("click", function () { loadLevel(parent, Number(row.dataset.nextPage), row); });
            return row;
        }

        /** The end of a row's subtree, where its next children go. */
        function insertionPointUnder(parent) {
            var subtree = subtreeOf(parent);
            var last = subtree.length ? subtree[subtree.length - 1] : parent;
            return last.nextElementSibling;
        }

        async function loadLevel(parent, page, replacing) {
            parent.dataset.loading = "true";
            try {
                var response = await fetch(tree.dataset.childrenUrl + "?parentId=" + encodeURIComponent(parent.dataset.id)
                    + "&page=" + page, {
                    headers: { "Accept": "application/json", "X-Requested-With": "XMLHttpRequest" },
                    credentials: "same-origin"
                });
                if (response.status === 401) {
                    window.appSessionExpired();
                    return;
                }
                if (!response.ok) {
                    throw new Error("HTTP " + response.status);
                }
                var level = await response.json();
                var before = replacing ? replacing : insertionPointUnder(parent);
                level.rows.forEach(function (folder) {
                    if (!rowOf(folder.id)) {
                        rows.insertBefore(newRow(folder), before);
                    }
                });
                if (level.page.number < level.page.totalPages - 1) {
                    var page = level.page;
                    rows.insertBefore(moreRow(parent, page.number + 1,
                        page.totalElements - (page.number + 1) * page.size), before);
                }
                if (replacing) {
                    replacing.remove();
                }
                parent.dataset.loaded = "true";
                refreshInherited();
                refreshVisibility();
            } catch (e) {
                window.alert(copy.loadFailed);
            } finally {
                delete parent.dataset.loading;
            }
        }

        async function toggle(row) {
            if (row.dataset.loading) {
                return;
            }
            if (row.dataset.open === "true") {
                setOpen(row, false);
                refreshVisibility();
                return;
            }
            setOpen(row, true);
            refreshVisibility();
            if (!row.dataset.loaded && childrenShown(row) < Number(row.dataset.children)) {
                await loadLevel(row, 0, null);
            }
        }

        /** Makes sure a folder found by name has a row, with the rows above it, and shows it. */
        function reveal(hit) {
            var parent = null;
            hit.chain.concat([hit.folder]).forEach(function (folder) {
                var row = rowOf(folder.id);
                if (!row) {
                    row = newRow(folder);
                    var anchor = parent ? parent : rows.querySelector('.folder-grant-option[data-depth="0"]');
                    rows.insertBefore(row, anchor ? insertionPointUnder(anchor) : null);
                }
                if (parent) {
                    setOpen(parent, true);
                }
                parent = row;
            });
            refreshInherited();
            refreshVisibility();
            if (parent) {
                parent.scrollIntoView({ block: "center" });
                parent.classList.add("is-found");
                setTimeout(function () { parent.classList.remove("is-found"); }, 2500);
                parent.querySelector("select").focus();
            }
        }

        var searching = null;
        async function runSearch() {
            var term = search.value.trim();
            hits.innerHTML = "";
            hits.hidden = term === "";
            if (term === "") {
                return;
            }
            var asked = term;
            searching = asked;
            try {
                var response = await fetch(tree.dataset.searchUrl + "?query=" + encodeURIComponent(term), {
                    headers: { "Accept": "application/json", "X-Requested-With": "XMLHttpRequest" },
                    credentials: "same-origin"
                });
                if (response.status === 401) {
                    window.appSessionExpired();
                    return;
                }
                if (!response.ok) {
                    throw new Error("HTTP " + response.status);
                }
                var found = await response.json();
                if (searching !== asked) {
                    return;
                }
                hits.innerHTML = "";
                if (found.length === 0) {
                    var none = document.createElement("li");
                    none.className = "folder-grant-hit is-empty";
                    none.textContent = copy.searchEmpty;
                    hits.appendChild(none);
                }
                found.forEach(function (hit) {
                    var item = document.createElement("li");
                    var button = document.createElement("button");
                    button.type = "button";
                    button.className = "folder-grant-hit";
                    var name = document.createElement("span");
                    name.className = "block truncate";
                    name.textContent = hit.folder.displayName || hit.folder.name;
                    var where = document.createElement("span");
                    where.className = "block truncate text-xs text-ink-400";
                    where.textContent = hit.chain.map(function (c) { return c.displayName || c.name; }).join(" ◂ ");
                    button.appendChild(name);
                    button.appendChild(where);
                    button.addEventListener("click", function () {
                        hits.hidden = true;
                        reveal(hit);
                    });
                    item.appendChild(button);
                    hits.appendChild(item);
                });
            } catch (e) {
                hits.innerHTML = "";
                var failed = document.createElement("li");
                failed.className = "folder-grant-hit is-empty";
                failed.textContent = copy.loadFailed;
                hits.appendChild(failed);
            }
        }

        // Rows the server rendered: open where their children are on screen, closed where not - and
        // where only some are (the way to a grant), "N more folders" for the rest, from the start.
        Array.prototype.forEach.call(rows.querySelectorAll(".folder-grant-option[data-id]"), function (row) {
            var shown = childrenShown(row);
            setOpen(row, shown > 0);
            if (shown > 0 && shown < Number(row.dataset.children)) {
                rows.insertBefore(moreRow(row, 0, Number(row.dataset.children) - shown), insertionPointUnder(row));
            }
        });
        rows.addEventListener("click", function (event) {
            var button = event.target.closest("[data-grant-toggle]");
            if (button && !button.disabled) {
                event.preventDefault();
                toggle(button.closest(".folder-grant-option"));
            }
        });
        rows.addEventListener("change", refreshInherited);
        var debounce = null;
        search.addEventListener("input", function () {
            clearTimeout(debounce);
            debounce = setTimeout(runSearch, 350);
        });
        search.addEventListener("keydown", function (event) {
            if (event.key === "Enter") {
                event.preventDefault();
                clearTimeout(debounce);
                runSearch();
            }
        });
        refreshInherited();
        refreshVisibility();
    }

    /**
     * The folder chooser of the search page (roadmap 12.8): a name typed, the folders the person may
     * walk into offered with their trails (the server decides which), one picked into the hidden
     * `folder` field. The trail is set as text, never as markup.
     *
     * data: { id: "<the chosen folder's id, or empty>", trail: "<its trail>", url: "<the choices' URL>" }
     */
    window.searchFolderChooser = function (data) {
        return {
            chosenId: data.id || "",
            chosenTrail: data.trail || "",
            term: "",
            choices: [],
            searched: false,
            lookup: function () {
                var self = this;
                var term = (this.term || "").trim();
                if (!term) {
                    this.choices = [];
                    this.searched = false;
                    return;
                }
                fetch(data.url + "?q=" + encodeURIComponent(term), { credentials: "same-origin", headers: { "Accept": "application/json" } })
                    .then(function (response) { return response.ok ? response.json() : []; })
                    .then(function (choices) {
                        if ((self.term || "").trim() === term) {
                            self.choices = Array.isArray(choices) ? choices : [];
                            self.searched = true;
                        }
                    })
                    .catch(function () {
                        self.choices = [];
                    });
            },
            pick: function (choice) {
                this.chosenId = String(choice.id);
                this.chosenTrail = choice.trail;
                this.choices = [];
                this.term = "";
                this.searched = false;
            },
            clear: function () {
                this.chosenId = "";
                this.chosenTrail = "";
            }
        };
    };

    /* A number a double cannot hold keeps its digits, where the browser can (JSON.rawJSON). */
    function parseDocument(text) {
        return JSON.parse(text, typeof JSON.rawJSON !== "function" ? undefined : function (key, value, context) {
            return typeof value === "number" && context && context.source && String(value) !== context.source
                ? JSON.rawJSON(context.source) : value;
        });
    }

    var metadataFieldNumber = 0;

    /**
     * The metadata editor (roadmap 12.2, 12.3): a document as rows of a key and a text value, or as
     * JSON for what rows cannot say - a nested value, a number, a list. Whichever is on screen is
     * what the hidden `metadata` field posts: rows as a JSON object, nothing for no row. The server
     * checks it (MetadataRules) and says which rule it breaks; what is checked here only saves a
     * round trip.
     *
     * With a form - of the folder's class - its fields come first, each by its title and in its own kind of input, and
     * the rows below are the document's other keys; what they post the server puts into the fields' own types. On the
     * upload page the form is the chosen folder's, asked as it is chosen (followFolder).
     *
     * config: { initial: "<the document as JSON, or empty>", form: "<the form as JSON, or empty>",
     *           formUrl: "<where a folder's form is asked, its id written 0>", copy: { invalid, notFlat, duplicate, loadFailed } }
     */
    window.metadataEditor = function (config) {
        function isFlat(doc) {
            return doc !== null && typeof doc === "object" && !Array.isArray(doc)
                && Object.keys(doc).every(function (key) { return typeof doc[key] === "string"; });
        }
        return {
            mode: "rows",
            rows: [],
            text: "",
            error: "",
            form: null,
            fields: [],
            asked: 0,

            /** Shows a document by the form: each field with its value, and the other keys as rows - or, without a form, as JSON. */
            show: function (doc) {
                var self = this;
                var ofForm = {};
                this.fields = (this.form ? this.form.fields : []).map(function (field) {
                    ofForm[field.key] = true;
                    var held = Object.prototype.hasOwnProperty.call(doc, field.key) && doc[field.key] !== null;
                    var value = held ? self.written(doc[field.key]) : "";
                    metadataFieldNumber += 1;
                    return {
                        id: "metadata-field-" + metadataFieldNumber, key: field.key, title: field.title, type: field.type,
                        required: field.required, options: field.options,
                        text: field.type === "TEXT", number: field.type === "NUMBER", date: field.type === "DATE",
                        choice: field.type === "CHOICE", yesNo: field.type === "BOOLEAN", value: value,
                        // A choice that is none of the form's: shown as it is, for the person to put right.
                        foreign: value !== "" && (field.type === "CHOICE" ? field.options.indexOf(value) < 0
                            : field.type === "BOOLEAN" && value !== "true" && value !== "false")
                    };
                });
                // A row of a value that is no text keeps it as it was, unless the person writes over it.
                this.rows = Object.keys(doc).filter(function (key) { return !ofForm[key]; }).map(function (key) {
                    var text = self.written(doc[key]);
                    return typeof doc[key] === "string" ? { key: key, value: text }
                        : { key: key, value: text, was: text, raw: doc[key] };
                });
                if (!this.rows.length && !this.form) {
                    this.rows = [{ key: "", value: "" }];
                }
            },
            written: function (value) {
                return typeof value === "string" ? value : JSON.stringify(value);
            },
            /** Rows can say it: any object where there is a form, one of texts alone where there is none. */
            fits: function (doc) {
                return this.form ? doc !== null && typeof doc === "object" && !Array.isArray(doc) : isFlat(doc);
            },
            get warnsOnly() {
                return this.form !== null && this.form.mode === "WARN";
            },
            /** The form of the folder an upload is to go to; what was typed so far stays, by its key. */
            followFolder: async function (folderId) {
                if (!config.formUrl) {
                    return;
                }
                this.asked += 1;
                var mine = this.asked;
                var form = null;
                var failed = false;
                if (folderId) {
                    try {
                        var answer = await fetch(config.formUrl.replace("/0/", "/" + folderId + "/"),
                            { headers: { Accept: "application/json", "X-Requested-With": "XMLHttpRequest" } });
                        if (answer.status === 401) {
                            window.appSessionExpired();
                            return;
                        }
                        failed = !answer.ok;
                        form = answer.ok ? (await answer.json()).files : null;
                    } catch (e) {
                        failed = true;
                    }
                }
                if (mine !== this.asked) {
                    return;
                }
                this.error = failed ? config.copy.loadFailed : "";
                if (this.mode === "json") {
                    this.form = form;
                    return;
                }
                var typed = this.rowsDocument().doc;
                this.form = form;
                if (this.fits(typed)) {
                    this.show(typed);
                } else {
                    this.text = JSON.stringify(typed, null, 2);
                    this.mode = "json";
                }
            },

            init: function () {
                var form = this.$el.closest("form");
                if (form) {
                    form.addEventListener("submit", this.check.bind(this));
                }
                this.form = config.form ? JSON.parse(config.form) : null;
                if (config.formUrl) {
                    // The folder the page opened on may have been told before this began to listen.
                    this.$nextTick(function () {
                        var chosen = document.getElementById("folderId");
                        if (chosen && chosen.value) {
                            this.followFolder(Number(chosen.value));
                        }
                    }.bind(this));
                }
                var initial = (config.initial || "").trim();
                this.text = initial;
                try {
                    var doc = initial ? parseDocument(initial) : {};
                    if (this.fits(doc)) {
                        this.show(doc);
                        return;
                    }
                } catch (e) {
                    // not JSON: shown as it was typed
                }
                this.show({});
                this.mode = "json";
            },
            addRow: function () {
                this.rows.push({ key: "", value: "" });
            },
            removeRow: function (index) {
                this.rows.splice(index, 1);
                if (!this.rows.length && !this.form) {
                    this.addRow();
                }
            },
            rowsDocument: function () {
                var doc = {};
                var duplicate = false;
                this.fields.forEach(function (field) {
                    if (field.value.trim()) {
                        doc[field.key] = field.value;
                    }
                });
                this.rows.forEach(function (row) {
                    var key = (row.key || "").trim();
                    if (!key) {
                        return;
                    }
                    if (Object.prototype.hasOwnProperty.call(doc, key)) {
                        duplicate = true;
                    }
                    doc[key] = row.raw !== undefined && row.value === row.was ? row.raw : row.value || "";
                });
                return { doc: doc, duplicate: duplicate };
            },
            toJson: function () {
                var built = this.rowsDocument();
                this.text = Object.keys(built.doc).length ? JSON.stringify(built.doc, null, 2) : "";
                this.error = "";
                this.mode = "json";
            },
            toRows: function () {
                var doc;
                try {
                    doc = this.text.trim() ? parseDocument(this.text) : {};
                } catch (e) {
                    this.error = config.copy.invalid;
                    return;
                }
                if (!this.fits(doc)) {
                    this.error = config.copy.notFlat;
                    return;
                }
                this.show(doc);
                this.error = "";
                this.mode = "rows";
            },
            /** What the hidden field posts. */
            get value() {
                if (this.mode === "json") {
                    return this.text.trim();
                }
                var built = this.rowsDocument();
                return Object.keys(built.doc).length ? JSON.stringify(built.doc) : "";
            },
            /** Checked as the form is sent: a refusal here keeps what was typed on screen. */
            check: function (event) {
                this.error = "";
                if (this.mode === "rows" && this.rowsDocument().duplicate) {
                    this.error = config.copy.duplicate;
                } else if (this.mode === "json" && this.text.trim()) {
                    try {
                        var doc = JSON.parse(this.text);
                        if (doc === null || typeof doc !== "object" || Array.isArray(doc)) {
                            this.error = config.copy.invalid;
                        }
                    } catch (e) {
                        this.error = config.copy.invalid;
                    }
                }
                if (this.error) {
                    event.preventDefault();
                }
            }
        };
    };

    /**
     * Self-hosted Gregorian <-> Jalali (Solar Hijri) converter and Alpine date picker.
     * Uses the exact same Borkowski 33-year-cycle arithmetic as JalaliDate.java (exact for 1178-3177 AP).
     */
    var JALALI_BREAKS = [-61, 9, 38, 199, 426, 686, 756, 818, 1111, 1181, 1210,
        1635, 2060, 2097, 2192, 2262, 2324, 2394, 2456, 3178];
    var JALALI_MONTHS = ["فروردین", "اردیبهشت", "خرداد", "تیر", "مرداد", "شهریور",
        "مهر", "آبان", "آذر", "دی", "بهمن", "اسفند"];
    var JALALI_WEEKDAYS = ["ش", "ی", "د", "س", "چ", "پ", "ج"];
    var PERSIAN_DIGITS = "۰۱۲۳۴۵۶۷۸۹";

    function idiv(a, b) { return Math.trunc(a / b); }
    function imod(a, b) { return a - idiv(a, b) * b; }

    function toPersianDigits(str) {
        return String(str).replace(/[0-9]/g, function (d) { return PERSIAN_DIGITS[d.charCodeAt(0) - 48]; });
    }

    function toAsciiDigits(str) {
        return String(str || "")
            .replace(/[۰-۹]/g, function (d) { return String(d.charCodeAt(0) - 1776); })
            .replace(/[٠-٩]/g, function (d) { return String(d.charCodeAt(0) - 1632); });
    }

    function jalaliCal(jy) {
        var gy = jy + 621;
        var leapJ = -14;
        var jp = JALALI_BREAKS[0];
        var jump = 0;
        for (var i = 1; i < JALALI_BREAKS.length; i++) {
            var jm = JALALI_BREAKS[i];
            jump = jm - jp;
            if (jy < jm) {
                break;
            }
            leapJ += idiv(jump, 33) * 8 + idiv(imod(jump, 33), 4);
            jp = jm;
        }
        var n = jy - jp;
        leapJ += idiv(n, 33) * 8 + idiv(imod(n, 33) + 3, 4);
        if (imod(jump, 33) === 4 && jump - n === 4) {
            leapJ += 1;
        }
        var leapG = idiv(gy, 4) - idiv((idiv(gy, 100) + 1) * 3, 4) - 150;
        var march = 20 + leapJ - leapG;
        if (jump - n < 6) {
            n = n - jump + idiv(jump + 4, 33) * 33;
        }
        var leap = imod(imod(n + 1, 33) - 1, 4);
        if (leap === -1) {
            leap = 4;
        }
        return { leap: leap, gy: gy, march: march };
    }

    function g2d(gy, gm, gd) {
        var d = idiv((gy + idiv(gm - 8, 6) + 100100) * 1461, 4)
            + idiv(153 * imod(gm + 9, 12) + 2, 5) + gd - 34840408;
        return d - idiv(idiv(gy + 100100 + idiv(gm - 8, 6), 100) * 3, 4) + 752;
    }

    function d2g(jdn) {
        var j = 4 * jdn + 139361631;
        j = j + idiv(idiv(4 * jdn + 183187720, 146097) * 3, 4) * 4 - 3908;
        var i = idiv(imod(j, 1461), 4) * 5 + 308;
        var gd = idiv(imod(i, 153), 5) + 1;
        var gm = imod(idiv(i, 153), 12) + 1;
        var gy = idiv(j, 1461) - 100100 + idiv(8 - gm, 6);
        return { gy: gy, gm: gm, gd: gd };
    }

    function toJalaliDate(gy, gm, gd) {
        var jdn = g2d(gy, gm, gd);
        var gYear = d2g(jdn).gy;
        var jy = gYear - 621;
        var cal = jalaliCal(jy);
        var k = jdn - g2d(gYear, 3, cal.march);
        var jm, jd;
        if (k >= 0) {
            if (k <= 185) {
                jm = 1 + idiv(k, 31);
                jd = imod(k, 31) + 1;
                return { jy: jy, jm: jm, jd: jd };
            }
            k -= 186;
        } else {
            jy -= 1;
            k += 179;
            if (cal.leap === 1) {
                k += 1;
            }
        }
        jm = 7 + idiv(k, 30);
        jd = imod(k, 30) + 1;
        return { jy: jy, jm: jm, jd: jd };
    }

    function toGregorianDate(jy, jm, jd) {
        var cal = jalaliCal(jy);
        var jdn = g2d(cal.gy, 3, cal.march) + (jm - 1) * 31 - idiv(jm, 7) * (jm - 7) + jd - 1;
        return d2g(jdn);
    }

    function jalaliMonthLength(jy, jm) {
        if (jm <= 6) {
            return 31;
        }
        if (jm <= 11) {
            return 30;
        }
        return jalaliCal(jy).leap === 0 ? 30 : 29;
    }

    function pad2(n) { return n < 10 ? "0" + n : String(n); }

    function parseIsoDate(iso) {
        var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(iso || "").trim());
        if (!m) {
            return null;
        }
        return { gy: Number(m[1]), gm: Number(m[2]), gd: Number(m[3]) };
    }

    function formatIsoDate(g) {
        return String(g.gy).padStart(4, "0") + "-" + pad2(g.gm) + "-" + pad2(g.gd);
    }

    function formatJalaliDisplay(jy, jm, jd) {
        return toPersianDigits(String(jy).padStart(4, "0") + "/" + pad2(jm) + "/" + pad2(jd));
    }

    function todayInAppZone() {
        try {
            var parts = {};
            new Intl.DateTimeFormat("en-CA", {
                timeZone: window.appTimeZone(), calendar: "gregory", numberingSystem: "latn",
                year: "numeric", month: "2-digit", day: "2-digit"
            }).formatToParts(new Date()).forEach(function (part) { parts[part.type] = part.value; });
            return { gy: Number(parts.year), gm: Number(parts.month), gd: Number(parts.day) };
        } catch (e) {
            var now = new Date();
            return { gy: now.getFullYear(), gm: now.getMonth() + 1, gd: now.getDate() };
        }
    }

    window.jalaliDate = {
        toJalali: toJalaliDate,
        toGregorian: toGregorianDate,
        monthLength: jalaliMonthLength,
        formatPersian: formatJalaliDisplay,
        toPersianDigits: toPersianDigits
    };

    /**
     * Self-hosted Jalali calendar date picker Alpine component.
     * Displays and accepts Persian Jalali dates (e.g. ۱۴۰۵/۰۹/۲۵) while binding ISO Gregorian
     * yyyy-MM-dd to the hidden form input so server & API contracts stay strictly ISO.
     */
    window.jalaliDatePicker = function (initialIso) {
        var todayG = todayInAppZone();
        var todayJ = toJalaliDate(todayG.gy, todayG.gm, todayG.gd);
        var initG = parseIsoDate(initialIso);
        var initJ = initG ? toJalaliDate(initG.gy, initG.gm, initG.gd) : null;
        return {
            open: false,
            iso: initG ? formatIsoDate(initG) : "",
            display: initJ ? formatJalaliDisplay(initJ.jy, initJ.jm, initJ.jd) : "",
            viewYear: initJ ? initJ.jy : todayJ.jy,
            viewMonth: initJ ? initJ.jm : todayJ.jm,
            selected: initJ,
            today: todayJ,
            months: JALALI_MONTHS,
            weekdays: JALALI_WEEKDAYS,

            toggle: function () {
                this.open = !this.open;
                if (this.open && this.selected) {
                    this.viewYear = this.selected.jy;
                    this.viewMonth = this.selected.jm;
                }
            },
            close: function () {
                this.open = false;
            },
            monthLabel: function () {
                return this.months[this.viewMonth - 1] + " " + toPersianDigits(this.viewYear);
            },
            prevMonth: function () {
                if (this.viewMonth === 1) {
                    this.viewMonth = 12;
                    this.viewYear -= 1;
                } else {
                    this.viewMonth -= 1;
                }
            },
            nextMonth: function () {
                if (this.viewMonth === 12) {
                    this.viewMonth = 1;
                    this.viewYear += 1;
                } else {
                    this.viewMonth += 1;
                }
            },
            prevYear: function () { this.viewYear -= 1; },
            nextYear: function () { this.viewYear += 1; },
            days: function () {
                var firstG = toGregorianDate(this.viewYear, this.viewMonth, 1);
                var dow = new Date(Date.UTC(firstG.gy, firstG.gm - 1, firstG.gd)).getUTCDay();
                // Persian week starts on Saturday (JS getUTCDay() === 6 -> offset 0).
                var leading = (dow + 1) % 7;
                var total = jalaliMonthLength(this.viewYear, this.viewMonth);
                var cells = [];
                for (var i = 0; i < leading; i++) {
                    cells.push({ empty: true, key: "e" + i });
                }
                for (var d = 1; d <= total; d++) {
                    cells.push({
                        empty: false,
                        day: d,
                        label: toPersianDigits(d),
                        key: this.viewYear + "-" + this.viewMonth + "-" + d,
                        isToday: this.today.jy === this.viewYear && this.today.jm === this.viewMonth && this.today.jd === d,
                        isSelected: this.selected !== null && this.selected.jy === this.viewYear
                            && this.selected.jm === this.viewMonth && this.selected.jd === d
                    });
                }
                return cells;
            },
            pick: function (day) {
                this.selected = { jy: this.viewYear, jm: this.viewMonth, jd: day };
                this.iso = formatIsoDate(toGregorianDate(this.viewYear, this.viewMonth, day));
                this.display = formatJalaliDisplay(this.viewYear, this.viewMonth, day);
                this.open = false;
            },
            pickToday: function () {
                this.viewYear = this.today.jy;
                this.viewMonth = this.today.jm;
                this.pick(this.today.jd);
            },
            clear: function () {
                this.selected = null;
                this.iso = "";
                this.display = "";
                this.open = false;
            },
            onManualInput: function () {
                var raw = toAsciiDigits(this.display).trim();
                if (!raw) {
                    this.selected = null;
                    this.iso = "";
                    return;
                }
                var m = /^(\d{4})[\/\-](\d{1,2})[\/\-](\d{1,2})$/.exec(raw);
                if (!m) {
                    return;
                }
                var y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
                if (y >= 1200 && y <= 1600 && mo >= 1 && mo <= 12 && d >= 1 && d <= jalaliMonthLength(y, mo)) {
                    this.selected = { jy: y, jm: mo, jd: d };
                    this.viewYear = y;
                    this.viewMonth = mo;
                    this.iso = formatIsoDate(toGregorianDate(y, mo, d));
                }
            }
        };
    };

    /** The picker for one field of a form or a filter: the field's {@code value} is the day - or what was typed, when it is none. */
    window.jalaliDateField = function (field, part) {
        part = part || "value";
        var picker = window.jalaliDatePicker(field[part]);
        var manual = picker.onManualInput;
        if (!picker.iso) {
            picker.display = field[part];
        }
        function follow(changed) {
            return function () {
                changed.apply(this, arguments);
                field[part] = this.iso;
            };
        }
        picker.pick = follow(picker.pick);
        picker.clear = follow(picker.clear);
        picker.onManualInput = function () {
            this.iso = "";
            manual.call(this);
            field[part] = this.iso || this.display;
        };
        return picker;
    };

    /**
     * Keys within ranges, for a search: rows of a key, from and to, posted as metadataRange's JSON.
     * config: { initial: "<that JSON, or empty>" }
     */
    window.metadataRanges = function (config) {
        return {
            rows: [],
            init: function () {
                try {
                    var asked = config.initial ? JSON.parse(config.initial) : {};
                    this.rows = Object.keys(asked).map(function (key) {
                        return { key: key, from: String(asked[key].from || ""), to: String(asked[key].to || "") };
                    });
                } catch (e) {
                    this.rows = [];
                }
                if (!this.rows.length) {
                    this.add();
                }
            },
            add: function () { this.rows.push({ key: "", from: "", to: "" }); },
            remove: function (index) { this.rows.splice(index, 1); },
            get value() {
                var asked = {};
                this.rows.forEach(function (row) {
                    if (row.key.trim() && (row.from.trim() || row.to.trim())) {
                        asked[row.key.trim()] = rangeOf(row);
                    }
                });
                return Object.keys(asked).length ? JSON.stringify(asked) : "";
            }
        };
    };

    function rangeOf(row) {
        var range = {};
        if (row.from.trim()) {
            range.from = row.from.trim();
        }
        if (row.to.trim()) {
            range.to = row.to.trim();
        }
        return range;
    }

    /**
     * The filter of a class's records by the fields of its form: a part of a text, a choice, yes or no, a range of
     * numbers or days - posted as the three JSON objects the server asks.
     * config: { form, holds, texts, ranges }, each JSON or empty
     */
    window.metadataFilter = function (config) {
        function read(text) {
            try {
                return text ? JSON.parse(text) : {};
            } catch (e) {
                return {};
            }
        }
        return {
            fields: [],
            init: function () {
                var holds = read(config.holds);
                var texts = read(config.texts);
                var ranges = read(config.ranges);
                this.fields = JSON.parse(config.form).fields.map(function (field) {
                    var range = ranges[field.key] || {};
                    var held = holds[field.key];
                    return {
                        id: "metadata-filter-" + field.key, key: field.key, title: field.title, options: field.options,
                        text: field.type === "TEXT", choice: field.type === "CHOICE", yesNo: field.type === "BOOLEAN",
                        number: field.type === "NUMBER", date: field.type === "DATE",
                        value: field.type === "TEXT" ? String(texts[field.key] || "") : held === undefined ? "" : String(held),
                        from: String(range.from === undefined ? "" : range.from), to: String(range.to === undefined ? "" : range.to)
                    };
                });
            },
            json: function (pick) {
                var asked = {};
                this.fields.forEach(function (field) {
                    var value = pick(field);
                    if (value !== undefined) {
                        asked[field.key] = value;
                    }
                });
                return Object.keys(asked).length ? JSON.stringify(asked) : "";
            },
            get holds() {
                return this.json(function (field) {
                    return !field.value ? undefined : field.choice ? field.value : field.yesNo ? field.value === "true" : undefined;
                });
            },
            get texts() {
                return this.json(function (field) { return field.text && field.value.trim() ? field.value.trim() : undefined; });
            },
            get ranges() {
                return this.json(function (field) {
                    return (field.number || field.date) && (field.from.trim() || field.to.trim()) ? rangeOf(field) : undefined;
                });
            }
        };
    };

    /**
     * The limit a chosen file is above, in megabytes, or null: {@code limits} is extension → megabytes. A kind
     * that is not in it is left to the server, which says which kinds are.
     */
    window.appUploadLimit = function (file, limits) {
        var megabytes = limits[file.name.split(".").pop().toLowerCase()];
        return megabytes && file.size > megabytes * 1024 * 1024 ? megabytes : null;
    };

    /** A button that copies a text and says so for a moment: {@code copy($el.dataset.text, $el)}. */
    window.copyButton = function () {
        return {
            copied: false,
            copy: async function (text, button) {
                this.copied = await window.appCopy(text, button);
                if (this.copied) {
                    var self = this;
                    setTimeout(function () { self.copied = false; }, 1600);
                }
            }
        };
    };

    /** The address of the network drive on this server, with its copy button. */
    window.driveAddress = function () {
        return Object.assign(window.copyButton(), { davUrl: window.location.origin + "/dav/" });
    };

    /*
     * What a page asks for in an attribute rather than in an onclick, which the content security policy
     * stops (docs/ui.md): data-confirm on a button or a form asks first, data-submit-on-change sends a
     * list's form as it is chosen from, and data-fill with data-fill-value writes into the field it names.
     */
    document.addEventListener("click", function (event) {
        var asked = event.target.closest("[data-confirm]:not(form)");
        if (asked && !window.confirm(asked.dataset.confirm)) {
            event.preventDefault();
            event.stopImmediatePropagation();
            return;
        }
        var filler = event.target.closest("[data-fill]");
        if (filler) {
            document.getElementById(filler.dataset.fill).value = filler.dataset.fillValue;
        }
    }, true);
    document.addEventListener("submit", function (event) {
        if (event.target.matches("form[data-confirm]") && !window.confirm(event.target.dataset.confirm)) {
            event.preventDefault();
            event.stopImmediatePropagation();
        }
    }, true);
    document.addEventListener("change", function (event) {
        if (event.target.matches("[data-submit-on-change]")) {
            event.target.form.submit();
        }
    });

    /* Alpine's CSP build knows no global names: a component is one it was told of. */
    document.addEventListener("alpine:init", function () {
        ["folderChooser", "shareLinkPanel", "searchFolderChooser", "metadataEditor", "jalaliDatePicker", "jalaliDateField",
            "metadataRanges", "metadataFilter",
            "copyButton", "driveAddress", "accessPanel"].forEach(function (name) {
            window.Alpine.data(name, window[name]);
        });
    });

    window.initFolderGrantTrees = function () {
        document.querySelectorAll("[data-folder-grant-tree]").forEach(initFolderGrantTree);
    };

    document.addEventListener("DOMContentLoaded", function () {
        markActiveNavigation();
        enableKeyboardSearch();
        secureNewTabs();
        window.initFolderGrantTrees();
    });
}());
