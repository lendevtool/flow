package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.mybatisflex.core.query.QueryCondition;
import com.mybatisflex.core.query.QueryWrapper;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarDimension.Option;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarRepository.Entry;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarRepository.Slice;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarRequest.Page;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarRequest.Selection;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarRequest.Window;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarScene.Context;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarScene.ContextKind;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarScene.Definition;
import me.lendev.flow.workbench.todo.BusinessTodoCalendarScene.Links;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

/**
 * 验证场景登记与查询收窄规则，缺少有效授权或筛选结果时不可放宽查询范围。
 */
class BusinessTodoCalendarServiceTest {
    private static final String CODE = "orders";
    private static final Page PAGE = new Page(1, 20);
    private static final BusinessTodoCalendarDimension KIND = BusinessTodoCalendarDimension.dictionary(
            "kind", "环节", true, false, List.of(new Option("submit", "填报", true)),
            value -> true, values -> QueryCondition.createEmpty());
    private static final Definition DEFAULT = definition(null, List.of(KIND));
    private final BusinessTodoCalendarRepository repository = mock(BusinessTodoCalendarRepository.class);
    private final TodoSchedule schedule = mock(TodoSchedule.class);

    private static Definition definition(Context context, List<BusinessTodoCalendarDimension> dimensions) {
        return new Definition(CODE, "订单", "OrderView", "order", "ORDER", context, dimensions);
    }

    private static BusinessTodoCalendarScene scene(Definition definition) {
        var adapter = mock(BusinessTodoCalendarScene.class);
        when(adapter.definition()).thenReturn(definition);
        when(adapter.defaultView()).thenReturn("month");
        return adapter;
    }

    static Stream<Definition> invalidScenes() {
        return Stream.of(
                new Definition(null, "订单", "View", "order", "ORDER", null, List.of()),
                new Definition("A", "订单", "View", "order", "ORDER", null, List.of()),
                new Definition(CODE, null, "View", "order", "ORDER", null, List.of()),
                new Definition(CODE, "订单", " ", "order", "ORDER", null, List.of()),
                new Definition(CODE, "订单", "View", "Order", "ORDER", null, List.of()),
                new Definition(CODE, "订单", "View", "order", "order", null, List.of()),
                definition(new Context(null, "order", "ORDER"), List.of()),
                definition(new Context(ContextKind.LINK, "Bad", "ORDER"), List.of()),
                definition(new Context(ContextKind.LINK, "order", "invalid"), List.of()),
                definition(new Context(ContextKind.RECORD, "other", "ORDER"), List.of()),
                definition(new Context(ContextKind.RECORD, "order", "OTHER"), List.of()),
                definition(null, List.of(KIND, KIND)));
    }

    @ParameterizedTest
    @MethodSource("invalidScenes")
    void rejectsInconsistentRegistration(Definition definition) {
        var adapters = List.of(scene(definition));
        assertThrows(IllegalArgumentException.class, () -> new BusinessTodoCalendarService(adapters, repository, schedule));
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsDuplicateCodesAndUnknownDefaultViews() {
        var adapter = scene(DEFAULT);
        var duplicate = List.of(adapter, scene(DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new BusinessTodoCalendarService(duplicate, repository, schedule));
        when(adapter.defaultView()).thenReturn("day");
        var unsupported = List.of(adapter);
        assertThrows(IllegalArgumentException.class, () -> new BusinessTodoCalendarService(unsupported, repository, schedule));
    }

    private static BusinessTodoCalendarRequest request(String key, List<String> values) {
        return new BusinessTodoCalendarRequest(null, Selection.ALL, new Window(null, null), PAGE, Map.of(key, values));
    }

    @Test
    void rejectsInvalidDimensionsBeforeReadingTheRepository() {
        var search = BusinessTodoCalendarDimension.searchable("owner", "负责人", false, true,
                value -> true, mock(BusinessTodoCalendarDimension.Search.class));
        var adapter = scene(definition(null, List.of(KIND, search)));
        var calendar = new BusinessTodoCalendarService(List.of(adapter), repository, schedule);
        var values = List.<String>of();
        var longKeyword = "字".repeat(129);
        try (var access = mockStatic(TodoAccess.class)) {
            assertNull(calendar.meta(CODE, null, 7).context());
            access.verify(() -> TodoAccess.permit("OrderView"));
            for (var key : List.of("absent", "kind")) {
                assertThrows(BadRequestException.class, () -> calendar.options(CODE, null, key, null, values, PAGE, 7));
            }
            assertThrows(BadRequestException.class, () -> calendar.options(CODE, null, "owner", longKeyword, values, PAGE, 7));
            var unknown = request("absent", List.of("submit"));
            var multiple = request("kind", List.of("submit", "review"));
            assertThrows(BadRequestException.class, () -> calendar.items(CODE, unknown, 7));
            assertThrows(BadRequestException.class, () -> calendar.items(CODE, multiple, 7));
            verifyNoInteractions(repository);
        }
    }

    @Test
    void blankKeywordPreservesSelectedValuesAndViewerScope() {
        var projection = mock(BusinessTodoCalendarDimension.Search.class);
        var search = BusinessTodoCalendarDimension.searchable("owner", "负责人", false, true, value -> true, projection);
        var adapter = scene(definition(null, List.of(search)));
        var calendar = new BusinessTodoCalendarService(List.of(adapter), repository, schedule);
        var values = List.of("7", "8");
        var page = new BusinessTodoCalendarModels.PageResult<>(List.of(new Option("7", "张三", true)), 1L);
        when(repository.options(any(), eq(projection), eq(""), eq(values), eq(PAGE))).thenReturn(page);
        try (var access = mockStatic(TodoAccess.class)) {
            assertEquals(page, calendar.options(CODE, null, "owner", "   ", values, PAGE, 7));
            access.verify(() -> TodoAccess.permit("OrderView"));
        }
        verify(repository).options(argThat(scope -> scope.viewer() == 7), eq(projection), eq(""), eq(values), eq(PAGE));
    }

    @Test
    void absentOrIneffectiveConstraintsAlwaysProduceAnExplicitDenial() {
        var adapter = scene(DEFAULT);
        when(adapter.visibleTodos(7)).thenReturn(null, QueryCondition.createEmpty());
        var calendar = new BusinessTodoCalendarService(List.of(adapter), repository, schedule);
        try (var access = mockStatic(TodoAccess.class)) {
            calendar.items(CODE, request("kind", List.of("hidden")), 7);
            calendar.items(CODE, request("kind", List.of("submit")), 7);
            access.verify(() -> TodoAccess.permit("OrderView"), times(2));
        }
        var slices = ArgumentCaptor.forClass(Slice.class);
        verify(repository, times(2)).entries(slices.capture(), eq(Selection.ALL), eq(0L), eq(20));
        for (var slice : slices.getAllValues()) {
            assertEquals(1, slice.filters().size());
            for (var condition : List.of(slice.scope().visible(), slice.filters().getFirst())) {
                var sql = QueryWrapper.create().from("wb_todo").where(condition).toSQL();
                assertTrue(sql.contains("1 = 0"), sql);
            }
        }
    }

    @Test
    void detailRetainsTheAuthorizedPathAndDropsMalformedLinks() {
        var adapter = scene(DEFAULT);
        var calendar = new BusinessTodoCalendarService(List.of(adapter), repository, schedule);
        var row = new Entry();
        row.setId(9);
        row.setRecordModule("order");
        row.setRecordType("ORDER");
        row.setRecordId("O7");
        row.setStatus(TodoModels.Status.OPEN);
        row.setDueDate(LocalDate.of(2026, 12, 1));
        when(schedule.today()).thenReturn(LocalDate.of(2026, 12, 2));
        when(repository.entry(any(), eq(9L))).thenReturn(row);
        try (var access = mockStatic(TodoAccess.class)) {
            var detail = calendar.detail(CODE, null, 9, 7);
            assertEquals("O7", detail.recordLabel());
            assertTrue(detail.overdue());
            assertNull(detail.businessUrl());
            assertNull(detail.workUrl());
            access.verify(() -> TodoAccess.permit("OrderView"));
            row.setDueDate(schedule.today());
            assertFalse(calendar.detail(CODE, null, 9, 7).overdue());
            row.setDueDate(null);
            assertFalse(calendar.detail(CODE, null, 9, 7).overdue());
            row.setDueDate(LocalDate.of(2026, 12, 1));
            row.setStatus(TodoModels.Status.DONE);
            for (var path : List.of("relative", "//example.org", "/a\\b", "/%2Fother", "/%5Cother", "/a%0Ab", "/%")) {
                when(adapter.links(row.businessRecord(), 9, 7)).thenReturn(new Links(path, "/workbench/orders/7"));
                var closed = calendar.detail(CODE, null, 9, 7);
                assertFalse(closed.overdue());
                assertNull(closed.businessUrl(), path);
                assertEquals("/workbench/orders/7", closed.workUrl());
            }
        }
    }
}
