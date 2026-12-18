package com.hnp.filemanagement.ims.core.web;

import java.util.List;

/**
 * Lightweight in-memory pagination slice for IMS list screens, keeping search filtering and page
 * navigation uniform across all IMS controllers and Thymeleaf templates.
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
    ) {}

    public static <T> PageSlice<T> slice(List<T> all, int requestedPage, int requestedSize) {
        int size = Math.max(1, Math.min(requestedSize <= 0 ? DEFAULT_SIZE : requestedSize, MAX_SIZE));
        int totalItems = all == null ? 0 : all.size();
        int totalPages = Math.max(1, (int) Math.ceil((double) totalItems / size));
        int page = Math.max(1, Math.min(requestedPage <= 0 ? 1 : requestedPage, totalPages));
        int from = (page - 1) * size;
        int to = Math.min(from + size, totalItems);
        List<T> items = (all == null || from >= totalItems) ? List.of() : all.subList(from, to);
        return new PageSlice<>(items, page, size, totalItems, totalPages, page > 1, page < totalPages);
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
