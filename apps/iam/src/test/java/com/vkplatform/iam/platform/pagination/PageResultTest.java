package com.vkplatform.iam.platform.pagination;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PageResultTest {
    @Test
    void mapConvertsItemsAndKeepsPageBounds() {
        PageResult<Integer> numbers = new PageResult<>(List.of(1, 2), 1, 2, 5, 3);

        PageResult<String> labels = numbers.map(number -> "#" + number);

        assertThat(labels).isEqualTo(new PageResult<>(List.of("#1", "#2"), 1, 2, 5, 3));
    }

    @Test
    void copiesItemsSoLaterChangesDoNotLeakIn() {
        List<String> source = new ArrayList<>(List.of("a"));
        PageResult<String> page = new PageResult<>(source, 0, 1, 1, 1);

        source.add("b");

        assertThat(page.items()).containsExactly("a");
        assertThatThrownBy(() -> page.items().add("c")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void acceptsAnEmptyLastPageAndRejectsInvalidBounds() {
        assertThat(new PageResult<>(List.of(), 0, 20, 0, 0).items()).isEmpty();

        assertThatThrownBy(() -> new PageResult<>(List.of(), -1, 20, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageResult<>(List.of(), 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageResult<>(List.of(), 0, 20, -1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
