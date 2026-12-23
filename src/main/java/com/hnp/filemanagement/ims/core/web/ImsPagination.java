package com.hnp.filemanagement.ims.core.web;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * A page of an IMS list, the same for every controller and template. The records - documents, CAPA cases, audit
 * programmes - are paged by the database ({@code ImsListQuery}); {@link #slice} is for short lists read whole.
 */
public final class ImsPagination {

    public static final int DEFAULT_SIZE = 15;
    public static final int MAX_SIZE = 100;

    private ImsPagination() {}

    public record PageSlice<T>(
            List<T> items,
            int page,
            int size,
            int totalItems,
            int totalPages,
            boolean hasPrev,
            boolean hasNext
    ) {
        /** Which page of {@code total} rows this is - the last, when fewer were found - with no rows in it yet. */
        public static <T> PageSlice<T> of(int requestedPage, int requestedSize, long total) {
            int size = Math.max(1, Math.min(requestedSize <= 0 ? DEFAULT_SIZE : requestedSize, MAX_SIZE));
            int totalItems = Math.toIntExact(total);
            int totalPages = Math.max(1, (int) Math.ceil((double) totalItems / size));
            int page = Math.max(1, Math.min(requestedPage, totalPages));
            return new PageSlice<>(List.of(), page, size, totalItems, totalPages, page > 1, page < totalPages);
        }

        /** The same page with these rows - as the database gave them, or as the page shows them. */
        public <R> PageSlice<R> with(List<R> rows) {
            return new PageSlice<>(rows, page, size, totalItems, totalPages, hasPrev, hasNext);
        }
    }

    /** A page cut from a list that is in memory anyway: a person's tasks, the units, the clauses. */
    public static <T> PageSlice<T> slice(List<T> all, int requestedPage, int requestedSize) {
        PageSlice<T> slice = PageSlice.of(requestedPage, requestedSize, all.size());
        int from = (slice.page() - 1) * slice.size();
        return slice.with(all.subList(from, Math.min(from + slice.size(), all.size())));
    }

    /**
     * The filters a list was asked with, for the links of its pager ({@code &name=value...}, encoded): without
     * them the next page was the next page of everything. A part that is empty is left out.
     */
    public static String query(Object... namesAndValues) {
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            String value = namesAndValues[i + 1] == null ? "" : namesAndValues[i + 1].toString();
            if (!value.isBlank()) {
                query.append('&').append(namesAndValues[i]).append('=').append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        }
        return query.toString();
    }

    public static boolean matches(String query, String... fields) {
        if (query == null || query.isBlank()) {
            return true;
        }
        String q = query.trim().toLowerCase();
        for (String f : fields) {
            if (f != null && f.toLowerCase().contains(q)) {
                return true;
            }
        }
        return false;
    }
}
