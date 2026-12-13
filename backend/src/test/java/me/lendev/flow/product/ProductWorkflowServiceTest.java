package me.lendev.flow.product;

import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductWorkflow.launchSource;
import static me.lendev.flow.product.ProductWorkflow.operationSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.field.FieldService;
import me.lendev.flow.product.ProductModels.Config;
import me.lendev.flow.product.ProductModels.Operation;
import me.lendev.flow.product.ProductModels.Step;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductPriceRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.workbench.flow.FlowModels.RunStatus;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 核对商品回执的实例、配置和事件水位，防止重复结案或重叠价格区间。
 */
class ProductWorkflowServiceTest {
    private static final Source LAUNCH = launchSource(11, 7);
    private static final Source OPERATION = operationSource(21, 7);
    private static final ProductTime TIME = new ProductTime(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    private final ProductRepository repository = mock(ProductRepository.class);
    private final ProductConfigurations configs = mock(ProductConfigurations.class);
    private final ProductData data = new ProductData(new JsonMapper(), mock(FieldService.class));
    private final ProductWorkflowService service = new ProductWorkflowService(repository, data,
            new ProductRecords(repository, configs), TIME);

    private static Event event(Source source, EventType type) {
        return new Event("100", 1, type, source, "31", "41",
                source.equals(LAUNCH) ? ProductConfigurations.LAUNCH_TEMPLATE : ProductConfigurations.PRICE_TEMPLATE,
                1, 3, type == EventType.COMPLETED ? RunStatus.DONE : RunStatus.CANCELLED,
                TIME.current(), 7, "review", null, null);
    }

    private ProductRow product(String status) {
        var product = new ProductRow();
        product.setId(11L);
        product.setVersion(1L);
        product.setStatus(status);
        product.setLifecycleDefinitionId(5L);
        product.setLaunchFlowInstanceId(31L);
        when(repository.product(11, true)).thenReturn(product);
        return product;
    }

    private ProductOperationRow operation() {
        var row = new ProductOperationRow();
        row.setId(21L);
        row.setProductId(11L);
        row.setFlowInstanceId(31L);
        row.setLifecycleDefinitionId(5L);
        row.setActionCode("price");
        row.setActionKind(REPRICE);
        row.setStatus(WAITING);
        row.setSkuId(12L);
        row.setReason("年度调价");
        row.setVersion(2L);
        row.setInputJson("""
                {"pcl_price_type":"RETAIL","pcl_currency":"CNY","pcl_next_price":"12.50"}
                """);
        when(repository.operation(21L, false)).thenReturn(row);
        when(repository.operation(21L, true)).thenReturn(row);
        return row;
    }

    private void revision(long templateId) {
        var submit = new Step("submit", "申请", "sales", null, null, null);
        var review = new Step("review", "审批", "finance", null, null, null);
        var operation = new Operation("price", 1, "调价", REPRICE, true, List.of(submit, review), templateId, 1);
        when(configs.detail(5L)).thenReturn(new Config("5", "base", 1, "配置", "PUBLISHED", 1,
                List.of(), List.of(operation)));
    }

    @Test
    void launchChecksInstanceStateWatermarkAndDefinitionBeforeUpdating() {
        var row = product(LISTED);
        var cancelled = event(LAUNCH, EventType.CANCELLED);
        service.apply(cancelled);
        row.setStatus(PENDING_LIST);
        row.setLaunchFlowInstanceId(null);
        service.apply(cancelled);
        row.setLaunchFlowInstanceId(32L);
        service.apply(cancelled);
        row.setLaunchFlowInstanceId(31L);
        row.setLastLaunchEventId(101L);
        service.apply(cancelled);
        verify(repository, never()).definition(anyLong(), anyBoolean());
        row.setLastLaunchEventId(99L);
        service.apply(cancelled);
        var revision = new ProductDefinitionRow();
        revision.setLaunchDefinitionId(42L);
        when(repository.definition(5L, false)).thenReturn(revision);
        service.apply(cancelled);
        verify(repository, never()).update(any(ProductRow.class));
        assertEquals(99L, row.getLastLaunchEventId());
        revision.setLaunchDefinitionId(41L);
        service.apply(cancelled);
        service.apply(cancelled);
        assertEquals(100L, row.getLastLaunchEventId());
        assertEquals(2L, row.getVersion());
        verify(repository).update(row);
    }

    @Test
    void launchWithoutScalarFieldsUsesBoundDraftAndInsertsDetailsOnlyOnce() {
        var row = product(PENDING_LIST);
        row.setName("样品");
        row.setLaunchDraftJson("""
                {"skus":[{"key":"small","code":"S","specification":"小"}],
                 "prices":[{"skuKey":"small","priceType":"RETAIL","currency":"CNY","amount":"26.00"}]}
                """);
        var revision = new ProductDefinitionRow();
        revision.setLaunchDefinitionId(41L);
        when(repository.definition(5L, false)).thenReturn(revision);
        doAnswer(call -> {
            ProductSkuRow sku = call.getArgument(0);
            sku.setId(12L);
            return null;
        }).when(repository).insert(any(ProductSkuRow.class));
        var completed = event(LAUNCH, EventType.COMPLETED);
        service.apply(completed);
        service.apply(completed);
        assertEquals(LISTED, row.getStatus());
        assertEquals("样品", row.getName());
        verify(repository).insert(any(ProductSkuRow.class));
        var price = ArgumentCaptor.forClass(ProductPriceRow.class);
        verify(repository).insert(price.capture());
        assertEquals(12L, price.getValue().getSkuId());
        assertEquals(new BigDecimal("26.00"), price.getValue().getAmount());
        verify(repository).update(row);
    }

    @Test
    void unrelatedSourceDoesNotQueryProductRecords() {
        var source = new Source(ProductWorkflow.MODULE, "OTHER", "11", 7);
        service.apply(event(source, EventType.COMPLETED));
        verifyNoInteractions(repository, configs);
    }

    @Test
    void staleOrMismatchedOperationCannotCloseAnApplication() {
        var cancelled = event(OPERATION, EventType.CANCELLED);
        service.apply(cancelled);
        verify(repository, never()).product(anyLong(), anyBoolean());
        product(LISTED);
        var row = operation();
        row.setFlowInstanceId(32L);
        service.apply(cancelled);
        row.setFlowInstanceId(31L);
        row.setStatus(APPLIED);
        service.apply(cancelled);
        row.setStatus(WAITING);
        row.setLastWorkflowEventId(100L);
        service.apply(cancelled);
        verifyNoInteractions(configs);
        row.setLastWorkflowEventId(99L);
        assertThrows(TodoNotFoundException.class, () -> service.apply(cancelled));
        revision(42L);
        service.apply(cancelled);
        assertEquals(99L, row.getLastWorkflowEventId());
        assertNull(row.getClosedAt());
        verify(repository, never()).update(any(ProductOperationRow.class));
        verify(repository, never()).update(any(ProductRow.class));
    }

    @Test
    void cancellationLocksProductBeforeApplicationAndDoesNotChangePrice() {
        product(LISTED);
        var row = operation();
        revision(41L);
        var cancelled = event(OPERATION, EventType.CANCELLED);
        service.apply(cancelled);
        var order = inOrder(repository);
        order.verify(repository).operation(21, false);
        order.verify(repository).product(11, true);
        order.verify(repository).operation(21, true);
        order.verify(repository).update(row);
        assertEquals(CANCELLED, row.getStatus());
        assertEquals(TIME.current(), row.getClosedAt());
        assertNull(row.getAppliedAt());
        assertEquals(3L, row.getVersion());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void completedRepricingUsesOneBoundaryAndReplaysWithoutInsertingTwice() {
        var product = product(LISTED);
        var row = operation();
        revision(41L);
        var old = new ProductPriceRow();
        old.setValidFrom(TIME.current());
        when(repository.currentPrice(12L, "RETAIL", "CNY")).thenReturn(old);
        var completed = event(OPERATION, EventType.COMPLETED);
        service.apply(completed);
        service.apply(completed);
        var price = ArgumentCaptor.forClass(ProductPriceRow.class);
        verify(repository).update(old);
        verify(repository).insert(price.capture());
        var boundary = TIME.current().plus(1, ChronoUnit.MILLIS);
        assertEquals(boundary, old.getValidTo());
        assertEquals(boundary, price.getValue().getValidFrom());
        assertEquals(21L, price.getValue().getSourceOperationId());
        assertEquals(new BigDecimal("12.50"), price.getValue().getAmount());
        assertEquals(boundary, row.getAppliedAt());
        assertEquals(boundary, row.getClosedAt());
        assertEquals(APPLIED, row.getStatus());
        assertEquals(100L, row.getLastWorkflowEventId());
        verify(repository).update(product);
        verify(repository).update(row);
    }

    @Test
    void firstPriceStartsAtApprovalWithoutClosingAnyPreviousInterval() {
        product(LISTED);
        var row = operation();
        revision(41L);
        service.apply(event(OPERATION, EventType.COMPLETED));
        var price = ArgumentCaptor.forClass(ProductPriceRow.class);
        verify(repository).insert(price.capture());
        assertEquals(TIME.current(), price.getValue().getValidFrom());
        assertEquals(TIME.current(), row.getAppliedAt());
        verify(repository, never()).update(any(ProductPriceRow.class));
    }

    @Test
    void delistedProductCannotApplyAnEarlierApproval() {
        product(DELISTED);
        operation();
        revision(41L);
        var completed = event(OPERATION, EventType.COMPLETED);
        var conflict = assertThrows(TodoConflictException.class, () -> service.apply(completed));
        assertEquals("error.product.operation.state-changed", conflict.getMessage());
        verify(repository, never()).insert(any(ProductPriceRow.class));
        verify(repository, never()).update(any(ProductOperationRow.class));
        verify(repository, never()).update(any(ProductRow.class));
    }

    @Test
    void rejectsClosedRequestsAndOperationDraftsWithLaunchRecords() {
        var fields = Map.<String, JsonNode>of();
        var changes = new JsonMapper().createObjectNode();
        product(LISTED);
        assertThrows(TodoConflictException.class, () -> service.prepare(LAUNCH, null, fields, null, false));
        assertThrows(BadRequestException.class, () -> service.prepare(OPERATION, null, fields, changes, false));
        assertThrows(TodoConflictException.class, () -> service.prepare(OPERATION, null, fields, null, true));
        operation().setStatus(CANCELLED);
        var empty = new JsonMapper().nullNode();
        assertThrows(TodoConflictException.class, () -> service.prepare(OPERATION, null, fields, empty, true));
        verify(repository, never()).update(any(ProductRow.class));
    }
}
