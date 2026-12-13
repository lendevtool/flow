package me.lendev.flow.document;

import static me.lendev.flow.document.DocumentDimensions.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.document.DocumentCenter.Metadata;
import me.lendev.flow.param.domain.ParamItem;
import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 在回滚事务中验证文档维度绑定、历史值保留和参数引用保护。
 */
class DocumentDimensionsTest extends ApiTestBase {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DocumentDimensions dimensions;
    @Autowired
    private DocumentRepository repository;
    private long slots;
    private long product;

    @BeforeEach
    void configureProductAndSlots() {
        slots = groupId(SLOT_GROUP);
        long products = groupId(PRODUCT_GROUP);
        jdbc.update("INSERT INTO sys_param_item (groupId,code,name,enable) VALUES (?,?,?,1)",
                products, "ARCHIVE", "归档产品");
        product = jdbc.queryForObject("SELECT id FROM sys_param_item WHERE groupId=? AND code=?",
                Long.class, products, "ARCHIVE");
        jdbc.update("UPDATE sys_param_item SET enable=1,value1='TEXT',value2=NULL WHERE groupId=? AND code=?",
                slots, "DIMENSION_1");
        jdbc.update("UPDATE sys_param_item SET enable=1,value1='SELECT',value2=? WHERE groupId=? AND code=?",
                PRODUCT_GROUP, slots, "DIMENSION_2");
    }

    private long groupId(String code) {
        return jdbc.queryForObject("SELECT id FROM sys_param_group WHERE code=?", Long.class, code);
    }

    private static void rejected(String key, Executable action) {
        assertEquals("error.document." + key, assertThrows(BadRequestException.class, action).getMessage());
    }

    private static ParamItem slot(String code, String type, String dictionary) {
        var item = new ParamItem();
        item.setCode(code);
        item.setValue1(type);
        item.setValue2(dictionary);
        return item;
    }

    @Test
    void slotTypeAndBindingCannotChangeWhileDocumentReferencesValue() {
        var metadata = new Metadata("档案", null, null, Map.of(2, Long.toString(product)));
        repository.create(null, metadata, 1, LocalDateTime.of(2026, 12, 13, 9, 0));
        dimensions.lockConfiguration();
        var text = slot("DIMENSION_2", "TEXT", null);
        var rebound = slot("DIMENSION_2", "SELECT", "WORKBENCH_TODO_DIMENSION");
        rejected("dimension.binding-in-use", () -> dimensions.updateSlot(text, "SELECT", PRODUCT_GROUP));
        rejected("dimension.binding-in-use", () -> dimensions.updateSlot(rebound, "SELECT", PRODUCT_GROUP));
        var same = slot("DIMENSION_2", "SELECT", " " + PRODUCT_GROUP + " ");
        dimensions.updateSlot(same, "SELECT", PRODUCT_GROUP);
        assertEquals(PRODUCT_GROUP, same.getValue2());
        rejected("dimension.dictionary-in-use", () -> dimensions.requireUnbound(PRODUCT_GROUP));
        rejected("dimension.option-in-use", () -> dimensions.requireUnreferenced(PRODUCT_GROUP, product));
        dimensions.requireUnreferenced(PRODUCT_GROUP, Long.MAX_VALUE);
    }

    @Test
    void directProductReferencePreventsDeletionIndependentlyOfSlots() {
        var metadata = new Metadata("产品资料", null, product, Map.of());
        repository.create(null, metadata, 1, LocalDateTime.of(2026, 12, 13, 9, 0));
        dimensions.lockConfiguration();
        rejected("dimension.option-in-use", () -> dimensions.requireUnreferenced(PRODUCT_GROUP, product));
        rejected("dimension.fixed", () -> DocumentDimensions.requireMutableGroup(PRODUCT_GROUP));
        rejected("dimension.fixed", () -> DocumentDimensions.requireMutableGroup(SLOT_GROUP));
        DocumentDimensions.requireMutableGroup("ORDINARY");
    }

    @Test
    void slotCodeTypeAndDictionaryMustBeRecognized() {
        var unknown = slot("DIMENSION_7", "TEXT", null);
        var type = slot("DIMENSION_1", "NUMBER", null);
        rejected("dimension.slot", () -> dimensions.updateSlot(unknown, null, null));
        rejected("dimension.type", () -> dimensions.updateSlot(type, null, null));
        var text = slot("DIMENSION_1", "TEXT", PRODUCT_GROUP);
        dimensions.updateSlot(text, "SELECT", PRODUCT_GROUP);
        assertNull(text.getValue2());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "UNKNOWN_GROUP"})
    void selectionRequiresExistingNonblankDictionary(String code) {
        var input = slot("DIMENSION_1", "SELECT", code);
        rejected("dimension.dictionary", () -> dimensions.updateSlot(input, "TEXT", null));
    }

    @Test
    void disabledDepartmentAndProductMayBeRetainedButNotNewlyAssigned() {
        jdbc.update("INSERT INTO sys_department(name,enabled) VALUES (?,FALSE)", "维度停用部门");
        long department = jdbc.queryForObject("SELECT id FROM sys_department WHERE name=?", Long.class, "维度停用部门");
        jdbc.update("UPDATE sys_param_item SET enable=0 WHERE id=?", product);
        var previous = Map.of(2, Long.toString(product));
        var selected = Map.of(2, " 00" + product + " ");
        assertEquals(previous, dimensions.validate(department, product, selected, department, product, previous));
        rejected("department", () -> dimensions.validate(department, null, null, null, null, null));
        rejected("department", () -> dimensions.validate(Long.MAX_VALUE, null, null, null, null, null));
        rejected("product", () -> dimensions.validate(null, product, null, null, null, null));
        rejected("product", () -> dimensions.validate(null, Long.MAX_VALUE, null, null, null, null));
        rejected("dimension.option", () -> dimensions.validate(null, null, selected, null, null, null));
    }

    @Test
    void disabledProductGroupShowsHistoryButForbidsNewSelections() {
        jdbc.update("UPDATE sys_param_group SET enable=0 WHERE code=?", PRODUCT_GROUP);
        var options = dimensions.options();
        var archived = new Option(product, "归档产品", false);
        assertTrue(options.products().contains(archived));
        assertTrue(options.dimensions().stream().anyMatch(slot -> slot.slot() == 2 && slot.options().contains(archived)));
        var selected = Map.of(2, Long.toString(product));
        rejected("dimension.option", () -> dimensions.validate(null, null, selected, null, null, null));
        rejected("product", () -> dimensions.validate(null, product, null, null, null, null));
    }

    @Test
    void missingConfigurationDoesNotExposeUnrelatedOptions() {
        jdbc.update("UPDATE sys_param_group SET code=? WHERE code=?", "OLD_DOC_PRODUCT", PRODUCT_GROUP);
        jdbc.update("UPDATE sys_param_group SET code=? WHERE code=?", "OLD_DOC_DIMENSION", SLOT_GROUP);
        var options = dimensions.options();
        assertEquals(List.of(), options.products());
        assertEquals(List.of(), options.dimensions());
        rejected("product", () -> dimensions.validate(null, product, null, null, null, null));
        var request = Map.of(1, "文本");
        rejected("dimension.slot", () -> dimensions.validate(null, null, request, null, null, null));
    }

    @Test
    void clearingIsAllowedButNewSelectionNeedsAPositiveIdAndBinding() {
        var empty = Map.of(1, "   ");
        Map<Integer, String> clear = Collections.singletonMap(2, null);
        assertEquals(Map.of(), dimensions.validate(null, null, empty, null, null, null));
        assertEquals(Map.of(), dimensions.validate(null, null, clear, null, null, null));
        for (String invalid : List.of("0", "-1", "text")) {
            var input = Map.of(2, invalid);
            rejected("dimension.option", () -> dimensions.validate(null, null, input, null, null, null));
        }
        jdbc.update("UPDATE sys_param_item SET value2=NULL WHERE groupId=? AND code=?", slots, "DIMENSION_2");
        var selected = Map.of(2, Long.toString(product));
        rejected("dimension.option", () -> dimensions.validate(null, null, selected, null, null, null));
    }
}
