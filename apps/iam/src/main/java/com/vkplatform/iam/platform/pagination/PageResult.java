package com.vkplatform.iam.platform.pagination;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * One zero-based page of an offset-paginated list. Use it for small, bounded lists; unbounded or
 * append-only lists use keyset pagination instead (see DESIGN.md).
 */
public record PageResult<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
    public PageResult {
        items = List.copyOf(items);
        if (page < 0 || size < 1 || totalElements < 0 || totalPages < 0) {
            throw new IllegalArgumentException("invalid page bounds");
        }
    }

    /** Converts every item and keeps the page bounds. */
    public <R> PageResult<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper);
        return new PageResult<>(
                items.stream().<R>map(mapper).toList(),
                page,
                size,
                totalElements,
                totalPages
        );
    }
}
