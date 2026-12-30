package com.hnp.filemanagement.retention;

/**
 * Which rules and holds cover a folder, as SQL - written once, for the delete, the move, the purge, the file's page and
 * the disposal list to agree on it.
 *
 * <p><b>By the place.</b> A folder's path names it and every folder above it, so a rule or a hold covers it when the
 * id it names is on that path; a class covers it when a folder on the path carries the class. What is in the recycle
 * bin is still covered by where it was deleted from ({@link #placeOf}): a hold placed today keeps what was deleted
 * yesterday from being purged tonight.
 */
final class RetentionSql {

    private RetentionSql() {
    }

    /**
     * The path of folder {@code d} - and in the bin, the path of the folder it was deleted from followed by its own:
     * the entry keeps the first ({@code trash_entry.origin_path}).
     */
    static String placeOf(String d) {
        return """
                (CASE WHEN %1$s.path LIKE '/0/%%' THEN coalesce((SELECT e.origin_path FROM trash_entry e
                        WHERE e.holder_folder_id = CAST(nullif(split_part(%1$s.path, '/', 3), '') AS integer)), '/')
                        || substr(%1$s.path, 2)
                      ELSE %1$s.path END)""".formatted(d);
    }

    /** Whether the folder of this id is on the path. */
    static String on(String path, String folderId) {
        return "strpos(" + path + ", '/' || " + folderId + " || '/') > 0";
    }

    /** Whether rule {@code r} covers what is at the path. */
    static String covers(String r, String path) {
        return covers(r, path, "a.class_id");
    }

    /** {@link #covers}, were the class of the folder {@code :changed} to be {@code :newClass}. */
    static String wouldCover(String r, String path) {
        return covers(r, path, "CASE WHEN a.id = :changed THEN CAST(:newClass AS integer) ELSE a.class_id END");
    }

    /**
     * {@link #covers} after permanently removing every folder returned by {@code excludedSubquery}
     * (and any folder-scoped rule whose {@code folder_id} is among them), used to verify whether
     * purging a binned folder removes the only basis of a surviving bin entry's retention (issue 187).
     */
    static String coversExcluding(String r, String path, String excludedSubquery) {
        return "(" + r + ".folder_id IS NULL OR (" + on(path, r + ".folder_id")
                + " AND " + r + ".folder_id NOT IN (" + excludedSubquery + ")))"
                + " AND (" + r + ".class_id IS NULL OR EXISTS ("
                + "SELECT 1 FROM folder a WHERE a.id = ANY(CAST(string_to_array(btrim(" + path + ", '/'), '/') AS integer[]))"
                + " AND a.id NOT IN (" + excludedSubquery + ") AND a.class_id = " + r + ".class_id))";
    }

    private static String covers(String r, String path, String classOfA) {
        return "(" + r + ".folder_id IS NULL OR " + on(path, r + ".folder_id") + ") AND (" + r + ".class_id IS NULL OR EXISTS ("
                + "SELECT 1 FROM folder a WHERE a.id = ANY(CAST(string_to_array(btrim(" + path + ", '/'), '/') AS integer[])) AND "
                + classOfA + " = " + r + ".class_id))";
    }

    /** {@link #covers} for a folder {@code d} of the tree: its class path answers for the classes on its path. */
    static String coversInTree(String r, String d) {
        return "(" + r + ".folder_id IS NULL OR " + on(d + ".path", r + ".folder_id") + ") AND (" + r + ".class_id IS NULL OR "
                + on(d + ".class_path", r + ".class_id") + ")";
    }

    /** Whether a hold that is not released names file {@code f}, or a folder on the path. */
    static String held(String f, String path) {
        return """
                EXISTS (SELECT 1 FROM legal_hold h JOIN legal_hold_item i ON i.hold_id = h.id
                        WHERE h.released_at IS NULL AND (i.file_info_id = %1$s.id OR %2$s
                              OR i.file_info_id = (SELECT e.original_file_info_id FROM trash_entry e
                                                   WHERE e.holder_folder_id = %1$s.folder_id AND e.kind = 'REVISION')))"""
                .formatted(f, on(path, "i.folder_id"));
    }

    /** The end of the time a revision {@code v} is kept, under a rule of so many months. */
    static String until(String v, String months) {
        return v + ".created_at + make_interval(months => " + months + ")";
    }
}
