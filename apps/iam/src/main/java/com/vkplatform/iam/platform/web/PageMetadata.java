package com.vkplatform.iam.platform.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vkplatform.iam.platform.pagination.PageResult;

/** The {@code page} block every offset-paginated list response carries next to its items. */
public record PageMetadata(
        int number,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages
) {
    public static PageMetadata of(PageResult<?> page) {
        return new PageMetadata(page.page(), page.size(), page.totalElements(), page.totalPages());
    }
}
