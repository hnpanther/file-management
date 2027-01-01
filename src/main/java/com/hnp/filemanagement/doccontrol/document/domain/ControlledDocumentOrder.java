package com.hnp.filemanagement.doccontrol.document.domain;

import java.util.Locale;

/**
 * The orders a list of controlled documents is read in, each as the {@code ORDER BY} of its query: {@code r} is
 * the document, {@code e} its revision in force. Every order ends in the id, so that no row is on two pages.
 */
public enum ControlledDocumentOrder {

    NEWEST("r.created_at DESC, r.id DESC",
            "e.effective_from DESC NULLS LAST, r.created_at DESC, r.id DESC"),
    OLDEST("r.created_at, r.id",
            "e.effective_from NULLS FIRST, r.created_at, r.id"),
    CODE("r.code COLLATE \"C\", r.id"),
    /** The Persian alphabet's order, which the code points of پ, چ, ژ and گ are not in. */
    TITLE("r.title COLLATE \"fa-x-icu\", r.code COLLATE \"C\", r.id");

    private final String byRegistration;
    private final String byEffect;

    ControlledDocumentOrder(String either) {
        this(either, either);
    }

    ControlledDocumentOrder(String byRegistration, String byEffect) {
        this.byRegistration = byRegistration;
        this.byEffect = byEffect;
    }

    /** By when a document was registered - the list of every document, whatever its state. */
    public String byRegistration() {
        return byRegistration;
    }

    /** By when the revision in force took effect - the library of approved documents. */
    public String byEffect() {
        return byEffect;
    }

    /** The key in a link and in a message. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The order named; the newest first for none, or for one nobody knows. */
    public static ControlledDocumentOrder of(String key) {
        for (ControlledDocumentOrder order : values()) {
            if (order.name().equalsIgnoreCase(key == null ? "" : key.trim())) {
                return order;
            }
        }
        return NEWEST;
    }
}
