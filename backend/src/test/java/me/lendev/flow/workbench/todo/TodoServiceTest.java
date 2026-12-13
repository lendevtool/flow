package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.TodoModels.Write;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class TodoServiceTest {
    private static Write write(String title, String description, Integer assignee, String market, Map<Integer, Long> slots) {
        return new Write("key", title, description, assignee, null, null, null, null, null, market, null,
                null, null, null, slots, null, null);
    }

    @Test
    void preservesContentAndNormalizesOnlyTheFieldsInTheContract() {
        var title = "订".repeat(200);
        var description = " ".repeat(9999) + "字";
        var input = write(" " + title + " ", description, null, " sh ", Map.of(1, 4L, 5, 8L));
        var result = TodoService.normalize(input, 7);
        assertEquals(title, result.title());
        assertEquals(description, result.description());
        assertEquals("SH", result.marketCode());
        assertEquals(7, result.assigneeUserId());
        assertEquals(input.dimensions(), result.dimensions());
        var empty = TodoService.normalize(write("任务", " ", 8, " ", Collections.singletonMap(2, null)), 7);
        assertNull(empty.description());
        assertNull(empty.marketCode());
        assertEquals(8, empty.assigneeUserId());
        assertTrue(empty.dimensions().isEmpty());
    }

    @Test
    void rejectsMissingTitleOversizedContentAndInvalidDimensionIds() {
        for (var input : new Write[]{
                write(null, null, 7, null, null), write(" ", null, 7, null, null),
                write("x".repeat(201), null, 7, null, null), write("任务", "x".repeat(10001), 7, null, null),
                write("任务", null, 7, null, Collections.singletonMap(null, 1L)),
                write("任务", null, 7, null, Map.of(0, 1L)), write("任务", null, 7, null, Map.of(6, 1L)),
                write("任务", null, 7, null, Map.of(1, 0L))}) {
            var error = assertThrows(BadRequestException.class, () -> TodoService.normalize(input, null));
            assertEquals("error.todo.request", error.getMessage());
        }
        var missing = write("任务", null, null, null, null);
        var invalid = write("任务", null, 0, null, null);
        assertThrows(TodoAssigneeException.class, () -> TodoService.normalize(missing, null));
        assertThrows(TodoAssigneeException.class, () -> TodoService.normalize(invalid, 7));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void requiresPrintableRequestKeyAndNonblankCancellationReason(String value) {
        var keyError = assertThrows(BadRequestException.class, () -> TodoService.requireKey(value));
        assertEquals("error.todo.request-key-required", keyError.getMessage());
        var error = assertThrows(BadRequestException.class, () -> TodoMutations.reason(value));
        assertEquals("error.todo.cancel-reason", error.getMessage());
    }

    @Test
    void cancellationLimitAppliesToTrimmedText() {
        var limit = "字".repeat(500);
        assertEquals(limit, TodoMutations.reason(" " + limit + " "));
        var tooLong = limit + "字";
        assertThrows(BadRequestException.class, () -> TodoMutations.reason(tooLong));
    }
}
