package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.support.JdbcFixtureConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(JdbcFixtureConfiguration.class)
@ActiveProfiles({"h2", "test"})
@Transactional
class TodoPublicDimensionsTest {

    @Autowired
    private TodoPublicDimensions dimensions;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void firstReferenceRollsBackWithTheBusinessTransaction() {
        long slotId = slotId();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            long itemId = bindDictionary(slotId);
            dimensions.validate(Map.of(1, itemId), Map.of(), false);
            assertEquals("{\"bindingLocked\":true}", slotExtra(slotId));
            dimensions.validate(Map.of(1, itemId), Map.of(), false);
            assertEquals(1L, slotRevision(slotId));
            status.setRollbackOnly();
        });
        assertNull(slotExtra(slotId));
        assertEquals(0L, slotRevision(slotId));
    }

    private long slotRevision(long id) {
        return jdbc.queryForObject("SELECT editRevision FROM sys_param_item WHERE id = ?", Long.class, id);
    }

    @Test
    void existingAndInheritedValuesRemainAvailableAfterDisable() {
        long slotId = slotId();
        long itemId = bindDictionary(slotId);
        Map<Integer, Long> selected = Map.of(1, itemId);

        dimensions.validate(selected, Map.of(), false);
        jdbc.update("UPDATE sys_param_item SET enable = 0 WHERE id = ?", itemId);
        var first = dimensions.list().getFirst();
        assertEquals(itemId, first.options().getFirst().id());
        assertFalse(first.options().getFirst().enabled());
        dimensions.validate(selected, selected, false);
        dimensions.validate(selected, Map.of(), true);
        Map<Integer, Long> noExisting = Map.of();
        assertThrows(BadRequestException.class, () -> dimensions.validate(selected, noExisting, false));
    }

    @Test
    void absentConfigurationStillAllowsClearingButBlocksNewSelections() {
        jdbc.update("UPDATE sys_param_group SET code=? WHERE code=?", "UNCONFIGURED", "WORKBENCH_TODO_DIMENSION");
        assertEquals(List.of(), dimensions.list());
        dimensions.validate(null, null, false);
        dimensions.validate(Map.of(), null, false);
        dimensions.validate(Collections.singletonMap(1, null), null, false);
        Map<Integer, Long> selected = Map.of(1, 10L);
        var error = assertThrows(BadRequestException.class, () -> dimensions.validate(selected, null, false));
        assertEquals("error.todo.dimension.dictionary", error.getMessage());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, 6})
    void clearingStillRequiresAValidSlot(Integer slot) {
        Map<Integer, Long> values = Collections.singletonMap(slot, null);
        var error = assertThrows(BadRequestException.class, () -> dimensions.validate(values, null, false));
        assertEquals("error.todo.dimension.slot", error.getMessage());
    }

    @Test
    void englishNamesFallBackIndividuallyAndDisabledDictionaryRemainsVisible() {
        long slot = slotId();
        long item = bindDictionary(slot);
        jdbc.update("UPDATE sys_param_item SET name=?, nameEn=? WHERE id=?", "类别", "Category", slot);
        jdbc.update("UPDATE sys_param_item SET name=?, nameEn=? WHERE id=?", "内部", " ", item);
        var previous = LocaleContextHolder.getLocaleContext();
        try {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            var active = dimensions.list().getFirst();
            assertEquals("Category", active.name());
            assertTrue(active.enabled());
            assertEquals(new TodoPublicDimensions.Option(item, "内部", true), active.options().getFirst());
            jdbc.update("UPDATE sys_param_item SET nameEn=NULL WHERE id=?", item);
            jdbc.update("UPDATE sys_param_group SET enable=0 WHERE code=?", "WORKBENCH_TODO_DICT_CASES");
            var disabled = dimensions.list().getFirst();
            assertFalse(disabled.enabled());
            assertEquals(new TodoPublicDimensions.Option(item, "内部", false), disabled.options().getFirst());
            var selected = Map.of(1, item);
            dimensions.validate(selected, selected, false);
            rejectOption(selected, false);
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    @Test
    void disabledSlotRetainsOptionsButRejectsFreshSelection() {
        long slot = slotId();
        long item = bindDictionary(slot);
        jdbc.update("UPDATE sys_param_item SET enable=0 WHERE id=?", slot);
        var disabled = dimensions.list().getFirst();
        assertFalse(disabled.enabled());
        assertFalse(disabled.options().getFirst().enabled());
        var selected = Map.of(1, item);
        dimensions.validate(selected, null, true);
        rejectOption(selected, false);
    }

    @Test
    void missingSlotOrUnboundDictionaryCannotBeInherited() {
        long slot = slotId();
        var selected = Map.of(1, 11L);
        jdbc.update("UPDATE sys_param_item SET value1=NULL WHERE id=?", slot);
        rejectOption(selected, true);
        jdbc.update("UPDATE sys_param_item SET code=? WHERE id=?", "UNBOUND", slot);
        assertTrue(dimensions.list().stream().noneMatch(dimension -> dimension.slot() == 1));
        rejectOption(selected, true);
        assertNull(slotExtra(slot));
    }

    @Test
    void inheritedSelectionStillRequiresMatchingDictionaryAndItem() {
        long slot = slotId();
        long item = bindDictionary(slot);
        rejectOption(Map.of(1, slot), true);
        jdbc.update("UPDATE sys_param_group SET code=? WHERE code=?", "OTHER_DICTIONARY", "WORKBENCH_TODO_DICT_CASES");
        rejectOption(Map.of(1, item), true);
        jdbc.update("UPDATE sys_param_item SET value1=? WHERE id=?", Long.toString(Long.MAX_VALUE), slot);
        assertFalse(dimensions.list().getFirst().enabled());
        rejectOption(Map.of(1, item), true);
        assertNull(slotExtra(slot));
    }

    private void rejectOption(Map<Integer, Long> selected, boolean inherited) {
        var error = assertThrows(BadRequestException.class, () -> dimensions.validate(selected, null, inherited));
        assertEquals("error.todo.dimension.option", error.getMessage());
    }

    private long bindDictionary(long slotId) {
        jdbc.update("INSERT INTO sys_param_group (code, name) VALUES ('WORKBENCH_TODO_DICT_CASES', 'Cases')");
        long dictionaryId = jdbc.queryForObject(
                "SELECT id FROM sys_param_group WHERE code = 'WORKBENCH_TODO_DICT_CASES'", Long.class);
        jdbc.update("INSERT INTO sys_param_item (groupId, code, name) VALUES (?, 'INTERNAL', 'Internal')", dictionaryId);
        long itemId = jdbc.queryForObject(
                "SELECT id FROM sys_param_item WHERE groupId = ? AND code = 'INTERNAL'", Long.class, dictionaryId);
        jdbc.update("UPDATE sys_param_item SET value1 = ?, enable = 1 WHERE id = ?", Long.toString(dictionaryId), slotId);
        return itemId;
    }

    private long slotId() {
        return jdbc.queryForObject("""
                SELECT i.id FROM sys_param_item i JOIN sys_param_group g ON i.groupId = g.id
                WHERE g.code = 'WORKBENCH_TODO_DIMENSION' AND i.code = 'DIMENSION_1'
                """, Long.class);
    }

    private String slotExtra(long slotId) {
        return jdbc.queryForObject("SELECT extra FROM sys_param_item WHERE id = ?", String.class, slotId);
    }
}
