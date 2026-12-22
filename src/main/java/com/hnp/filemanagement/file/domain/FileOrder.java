package com.hnp.filemanagement.file.domain;

import org.springframework.data.domain.Sort;

/**
 * The order a search or a list of files comes in: the newest first unless the reader chooses otherwise.
 * Each ends with the id, so that two files of one moment or one name never change places between pages.
 */
public enum FileOrder {

    NEWEST(FileService.NEWEST_FIRST),
    OLDEST(Sort.by("createdAt").ascending().and(Sort.by("id").ascending())),
    NAME(Sort.by("fileName").ascending().and(Sort.by("id").ascending()));

    private final Sort sort;

    FileOrder(Sort sort) {
        this.sort = sort;
    }

    public Sort sort() {
        return sort;
    }

    /** What a form or a link names it by - {@code newest}, {@code oldest}, {@code name}. */
    public String key() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** The order named; the newest first for none, or for one nobody knows - a link is not worth an error. */
    public static FileOrder of(String key) {
        for (FileOrder order : values()) {
            if (order.name().equalsIgnoreCase(key == null ? "" : key.trim())) {
                return order;
            }
        }
        return NEWEST;
    }
}
