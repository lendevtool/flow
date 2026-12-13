package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.LinkedMultiValueMap;

class BusinessTodoCalendarRequestTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "mode=other", "mode=day", "mode=day&date=2026-1-01", "mode=day&date=0999-12-31",
            "mode=day&date=2026-02-29", "mode=day&date=2026-01-01&toDate=2026-01-02",
            "mode=unscheduled&fromDate=2026-01-01", "mode=unscheduled&date=2026-01-01",
            "mode=range&fromDate=2026-01-01&toDate=2026-01-02&date=2026-01-01",
            "mode=unscheduled&page=1&page=2", "mode=unscheduled&filter.Bad=1",
            "mode=unscheduled&page=0", "mode=unscheduled&size=0", "mode=unscheduled&size=101"
    })
    void rejectsConflictingWindowsAndInvalidPaging(String query) {
        var parameters = new LinkedMultiValueMap<String, String>();
        for (var parameter : query.split("&")) {
            var pair = parameter.split("=", 2);
            parameters.add(pair[0], pair[1]);
        }
        var failure = assertThrows(BadRequestException.class, () -> BusinessTodoCalendarRequest.items(parameters));
        assertEquals("error.todo.query", failure.getMessage());
    }

    @Test
    void largePageUsesLongOffsetAndEmptyFiltersAreIgnored() {
        var parameters = new LinkedMultiValueMap<String, String>();
        parameters.add("mode", "day");
        parameters.add("date", "1000-01-01");
        parameters.add("page", "2147483647");
        parameters.add("size", "100");
        parameters.put("filter.empty", List.of());
        parameters.put("filter.owner", Collections.nCopies(50, "M"));
        var request = BusinessTodoCalendarRequest.items(parameters);
        assertEquals(214748364600L, request.page().offset());
        assertEquals(request.window().from(), request.window().to());
        assertEquals(Map.of("owner", List.of("M")), request.filters());
        parameters.put("filter.owner", Collections.nCopies(51, "M"));
        assertThrows(BadRequestException.class, () -> BusinessTodoCalendarRequest.items(parameters));
    }

    @Test
    void selectionLengthCountsCodePointsAndPreservesOriginalValue() {
        var label = "𠀀".repeat(128);
        assertTrue(BusinessTodoCalendarRequest.validValue(label));
        assertFalse(BusinessTodoCalendarRequest.validKey(null));
        assertFalse(BusinessTodoCalendarRequest.validValue(null));
        for (var value : List.of(label + "x", " ", " x", "x ", "x\ny")) {
            var selection = List.of(value);
            assertThrows(BadRequestException.class, () -> BusinessTodoCalendarRequest.selections(selection));
        }
    }

    @Test
    void visibleGridHasInclusiveDatesAndBoundedFilters() {
        var parameters = new LinkedMultiValueMap<String, String>();
        parameters.add("fromDate", "2026-10-26");
        parameters.add("toDate", "2026-12-06");
        parameters.addAll("filter.taskKind", List.of("REVIEW", "CHECK", "REVIEW"));
        var calendar = BusinessTodoCalendarRequest.calendar(parameters);
        assertEquals(LocalDate.of(2026, 12, 6), calendar.window().to());
        assertEquals(List.of("REVIEW", "CHECK"), calendar.filters().get("taskKind"));
        parameters.set("toDate", "2026-12-07");
        assertThrows(BadRequestException.class, () -> BusinessTodoCalendarRequest.calendar(parameters));
    }
}
