package me.lendev.flow.workbench.todo;

import static me.lendev.flow.workbench.todo.TodoModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.entity.TodoPersonalDimension;
import me.lendev.flow.workbench.todo.entity.TodoPersonalValue;
import me.lendev.flow.workbench.todo.mapper.TodoPersonalDimensionMapper;
import me.lendev.flow.workbench.todo.mapper.TodoPersonalValueMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import tools.jackson.databind.json.JsonMapper;

/**
 * 固定当前用户、配置版本和已有标记，验证个人维度的引用保护及幂等写入。
 */
class TodoPersonalDimensionsTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String KEY = "19c3ac4d-be9c-4d02-a7ea-2e90ab028fc3";
    private static final PersonalOption OPTION = new PersonalOption(KEY, "紧急", true);
    private final TodoPersonalDimensionMapper dimensions = mock(TodoPersonalDimensionMapper.class);
    private final TodoPersonalValueMapper tags = mock(TodoPersonalValueMapper.class);
    private final TodoRepository repository = mock(TodoRepository.class);
    private final TodoSchedule clock = mock(TodoSchedule.class);
    private final TodoPersonalDimensions service = new TodoPersonalDimensions(dimensions, tags, repository, clock, JSON);
    private MockedStatic<TodoAccess> access;

    @BeforeEach
    void viewer() {
        access = mockStatic(TodoAccess.class);
        access.when(TodoAccess::viewer).thenReturn(7);
        when(clock.now()).thenReturn(LocalDateTime.of(2026, 12, 13, 9, 0));
    }

    @AfterEach
    void restoreViewer() {
        access.close();
    }

    private static void invalid(Executable action) {
        assertEquals("error.todo.personal-dimension", assertThrows(BadRequestException.class, action).getMessage());
    }

    private void existing(boolean enabled, PersonalOption... options) {
        var row = new TodoPersonalDimension();
        row.setUserId(7);
        row.setSlotNo(1);
        row.setName("等级");
        row.setEnable(enabled);
        row.setVersion(3L);
        row.setOptionsJson(JSON.writeValueAsString(options));
        when(dimensions.lockDimension(7, 1)).thenReturn(row);
    }

    private void visibleTodo() {
        var todo = mock(Todo.class);
        when(todo.assigneeUserId()).thenReturn(7);
        when(repository.lock(11)).thenReturn(Optional.of(todo));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void blankKeysAreGeneratedAndVersionZeroCreatesDimension(String key) {
        var option = new PersonalOption(key, " 紧急 ", true);
        var result = service.configure(1, new PersonalWrite(" 等级 ", true, 0L, List.of(option)));
        assertTrue(result.changed());
        assertEquals(0L, result.saved().version());
        assertEquals("等级", result.saved().name());
        var created = result.saved().options().getFirst();
        assertEquals("紧急", created.name());
        assertEquals(created.key(), UUID.fromString(created.key()).toString());
        var order = inOrder(dimensions);
        order.verify(dimensions).lockUser(7);
        order.verify(dimensions).lockDimension(7, 1);
        order.verify(dimensions).insert(any(TodoPersonalDimension.class));
    }

    @Test
    void versionConflictsAndNormalizedNoOpNeverWriteConfiguration() {
        var stale = new PersonalWrite("等级", true, 2L, List.of(OPTION));
        assertThrows(TodoConflictException.class, () -> service.configure(1, stale));
        existing(true, OPTION);
        assertThrows(TodoConflictException.class, () -> service.configure(1, stale));
        var unchanged = service.configure(1, new PersonalWrite(" 等级 ", true, 3L, List.of(OPTION)));
        assertFalse(unchanged.changed());
        assertEquals(3L, unchanged.saved().version());
        verify(dimensions, never()).insert(any(TodoPersonalDimension.class));
        verify(dimensions, never()).updateDimension(any());
        verifyNoInteractions(tags);
    }

    @Test
    void renameOrDisableKeepsExistingOptionsAndIncrementsVersion() {
        existing(true, OPTION);
        var renamed = service.configure(1, new PersonalWrite("优先级", true, 3L, List.of(OPTION)));
        assertEquals("优先级", renamed.saved().name());
        assertEquals(4L, renamed.saved().version());
        var disabled = service.configure(1, new PersonalWrite("等级", false, 3L, List.of(OPTION)));
        assertFalse(disabled.saved().enabled());
        assertEquals(List.of(OPTION), disabled.saved().options());
        verify(dimensions, times(2)).updateDimension(any());
        verifyNoInteractions(tags);
    }

    @Test
    void referencedTextCannotBecomeAnOptionAndReferencedKeyMayOnlyBeRetained() {
        existing(true);
        when(tags.referencedValues(7, 1)).thenReturn(List.of("历史值"));
        var add = new PersonalWrite("等级", true, 3L, List.of(OPTION));
        assertEquals("error.todo.personal-text-in-use", assertThrows(BadRequestException.class,
                () -> service.configure(1, add)).getMessage());
        existing(true, OPTION);
        when(tags.referencedValues(7, 1)).thenReturn(List.of(KEY));
        var remove = new PersonalWrite("等级", true, 3L, List.of());
        assertEquals("error.todo.personal-option-in-use", assertThrows(BadRequestException.class,
                () -> service.configure(1, remove)).getMessage());
        verify(dimensions, never()).updateDimension(any());
        var retained = new PersonalOption(KEY, "旧等级", false);
        var updated = service.configure(1, new PersonalWrite("等级", true, 3L, List.of(retained)));
        assertEquals(List.of(retained), updated.saved().options());
        verify(dimensions).updateDimension(any());
    }

    @Test
    void invalidSlotNameAndOptionCountFailBeforeLocking() {
        var request = new PersonalWrite("等级", true, null, List.of());
        invalid(() -> service.configure(0, request));
        invalid(() -> service.configure(6, request));
        for (var write : List.of(new PersonalWrite(null, true, null, List.of()),
                new PersonalWrite(" ", true, null, List.of()),
                new PersonalWrite("名".repeat(101), true, null, List.of()),
                new PersonalWrite("等级", true, null, null),
                new PersonalWrite("等级", true, null, Collections.nCopies(101, OPTION)))) {
            invalid(() -> service.configure(1, write));
        }
        verifyNoInteractions(dimensions);
    }

    @Test
    void duplicateNamesKeysAndNonCanonicalKeysDoNotCreateDimension() {
        for (var options : List.of(Collections.<PersonalOption>singletonList(null),
                List.of(OPTION, new PersonalOption(KEY, "其他", true)),
                List.of(OPTION, new PersonalOption(null, " 紧急 ", false)),
                List.of(new PersonalOption("1-2-3-4-5", "其他", true)),
                List.of(new PersonalOption("invalid", "其他", true)))) {
            var write = new PersonalWrite("等级", true, null, options);
            invalid(() -> service.configure(1, write));
        }
        verify(dimensions, never()).insert(any(TodoPersonalDimension.class));
    }

    @Test
    void tagValidationRejectsMissingMapUnknownSlotAndOversizedValues() {
        visibleTodo();
        invalid(() -> service.tag(11, null));
        var tooMany = Map.of(1, "a", 2, "b", 3, "c", 4, "d", 5, "e", 6, "f");
        Map<Integer, String> missingSlot = Collections.singletonMap(null, "text");
        var tooLong = Map.of(1, "a".repeat(101));
        invalid(() -> service.tag(11, tooMany));
        invalid(() -> service.tag(11, missingSlot));
        invalid(() -> service.tag(11, tooLong));
        verifyNoInteractions(tags);
    }

    @Test
    void unchangedTagsSkipWritesAndBlankClearsOnlyCurrentViewersValue() {
        visibleTodo();
        var old = new TodoPersonalValue();
        old.setTodoId(11L);
        old.setUserId(7);
        old.setSlotNo(1);
        old.setOptionKey("历史值");
        when(tags.values(7, List.of(11L))).thenReturn(List.of(old));
        assertEquals(List.of(), service.tag(11, Map.of(1, " 历史值 ")).changedSlots());
        assertEquals(List.of(), service.tag(11, Collections.singletonMap(2, null)).changedSlots());
        verify(tags, never()).deleteTag(anyInt(), anyLong(), anyInt());
        assertEquals(List.of(1), service.tag(11, Map.of(1, " ")).changedSlots());
        verify(tags).deleteTag(7, 11L, 1);
        verify(tags, never()).updateTag(any());
        verify(tags, never()).insert(any(TodoPersonalValue.class));
        verifyNoInteractions(dimensions);
    }

    @Test
    void newTagRequiresActiveDimensionAndEnabledOption() {
        visibleTodo();
        var selection = Map.of(1, KEY);
        existing(false, OPTION);
        invalid(() -> service.tag(11, selection));
        existing(true, new PersonalOption(KEY, "紧急", false));
        invalid(() -> service.tag(11, selection));
        existing(true, OPTION);
        var unknown = Map.of(1, "unknown");
        invalid(() -> service.tag(11, unknown));
        verify(tags, never()).insert(any(TodoPersonalValue.class));
        assertEquals(List.of(1), service.tag(11, selection).changedSlots());
        var inserted = ArgumentCaptor.forClass(TodoPersonalValue.class);
        verify(tags).insert(inserted.capture());
        assertEquals(KEY, inserted.getValue().getOptionKey());
        assertEquals(7, inserted.getValue().getUserId());
        assertEquals(11L, inserted.getValue().getTodoId());
    }
}
