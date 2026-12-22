package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService.ControlledDocumentDTO;

import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;

/** The order the lists of controlled documents come in: the newest first unless the reader chooses otherwise. */
public enum ImsDocumentOrder {

    NEWEST, OLDEST, CODE, TITLE;

    /** What a form or a link names it by - {@code newest}, {@code oldest}, {@code code}, {@code title}. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The order named; the newest first for none, or for one nobody knows. */
    public static ImsDocumentOrder of(String key) {
        for (ImsDocumentOrder order : values()) {
            if (order.name().equalsIgnoreCase(key == null ? "" : key.trim())) {
                return order;
            }
        }
        return NEWEST;
    }

    /** By when a document was registered - the list of every document, whatever its state. */
    public Comparator<ControlledDocumentDTO> byRegistration() {
        return order(Comparator.comparing(ControlledDocumentDTO::createdAt).thenComparingInt(ControlledDocumentDTO::id));
    }

    /** By when the revision in force took effect - the library of approved documents. */
    public Comparator<ControlledDocumentDTO> byEffect() {
        return order(Comparator.comparing(ControlledDocumentDTO::effectiveFrom, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(ControlledDocumentDTO::createdAt).thenComparingInt(ControlledDocumentDTO::id));
    }

    private Comparator<ControlledDocumentDTO> order(Comparator<ControlledDocumentDTO> oldestFirst) {
        Comparator<ControlledDocumentDTO> byCode = Comparator.comparing(ControlledDocumentDTO::code);
        return switch (this) {
            case NEWEST -> oldestFirst.reversed();
            case OLDEST -> oldestFirst;
            case CODE -> byCode;
            // The Persian alphabet's order, which the code points of پ, چ, ژ and گ are not in.
            case TITLE -> Comparator.comparing(ControlledDocumentDTO::title, Collator.getInstance(Locale.of("fa"))::compare)
                    .thenComparing(byCode);
        };
    }
}
