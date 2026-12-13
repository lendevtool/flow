package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductWorkflow.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;

import me.lendev.flow.product.ProductModels.Config;
import me.lendev.flow.product.ProductModels.Operation;
import me.lendev.flow.product.ProductModels.Step;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 商品流程在单个来源和批量读取时都要核对业务归属及权限。
 */
@ExtendWith(MockitoExtension.class)
class ProductWorkflowTest {
    private static final Source LAUNCH_SOURCE = launchSource(11L, 7);
    private static final Source PRICE_SOURCE = operationSource(21L, 7);
    private static final Source OTHER_MODULE = new Source("other", OPERATION, "21", 7);
    private static final Source OTHER_TYPE = new Source(MODULE, "OTHER", "21", 7);
    @Mock
    private ProductRepository repository;
    @Mock
    private ProductAccess access;
    @Mock
    private ObjectProvider<ProductConfigurations> configurations;
    @Mock
    private ObjectProvider<ProductService> service;

    private ProductWorkflow workflow() {
        return new ProductWorkflow(repository, access, configurations, service);
    }

    @Test
    void launchNeedsAnOwnerUnboundProductMatchingTemplateAndCreatePermission() {
        var flow = workflow();
        assertFalse(flow.mayStart(launchSource(11L, null), LAUNCH_TEMPLATE));
        verifyNoInteractions(repository);
        assertFalse(flow.mayStart(LAUNCH_SOURCE, LAUNCH_TEMPLATE));
        var product = new ProductRow();
        when(repository.product(11L, false)).thenReturn(product);
        assertFalse(flow.mayStart(LAUNCH_SOURCE, PRICE_TEMPLATE));
        assertFalse(flow.mayStart(LAUNCH_SOURCE, LAUNCH_TEMPLATE));
        when(access.has(7, ProductAccess.CREATE)).thenReturn(true);
        assertTrue(flow.mayStart(LAUNCH_SOURCE, LAUNCH_TEMPLATE));
        product.setLaunchFlowInstanceId(31L);
        assertFalse(flow.mayStart(LAUNCH_SOURCE, LAUNCH_TEMPLATE));
        verifyNoInteractions(configurations, service);
    }

    @Test
    void operationRequiresTheBoundRevisionAndFirstStepRole() {
        var flow = workflow();
        assertFalse(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        var row = new ProductOperationRow();
        row.setActionCode("price");
        row.setActionKind("REPRICE");
        row.setLifecycleDefinitionId(5L);
        row.setFlowInstanceId(31L);
        when(repository.operation(21L, false)).thenReturn(row);
        assertFalse(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        row.setFlowInstanceId(null);
        assertFalse(flow.mayStart(PRICE_SOURCE, DELIST_TEMPLATE));
        verifyNoInteractions(configurations);
        var definitions = mock(ProductConfigurations.class);
        when(configurations.getObject()).thenReturn(definitions);
        var steps = List.of(new Step("submit", "填报", "sales", List.of("price"), null, null),
                new Step("review", "审核", "finance", List.of("cost"), null, null));
        var action = new Operation("price", 1, "调价", "REPRICE", true, steps, 2L, 3);
        when(definitions.detail(5L)).thenReturn(new Config("5", "test", 2, "测试", "PUBLISHED", 1,
                List.of(), List.of(action)));
        row.setActionCode("removed");
        assertFalse(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        assertTrue(flow.inputFields(PRICE_SOURCE, PRICE_TEMPLATE).isEmpty());
        row.setActionCode("price");
        assertFalse(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        verify(access, never()).hasRole(anyInt(), anyString());
        when(access.has(7, ProductAccess.VIEW)).thenReturn(true);
        assertFalse(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        when(access.hasRole(7, "sales")).thenReturn(true);
        assertTrue(flow.mayStart(PRICE_SOURCE, PRICE_TEMPLATE));
        verify(access, never()).hasRole(7, "finance");
    }

    @Test
    void batchChecksBothSourceTypesOncePerDistinctIdAndStopsAtMissingProducts() {
        var flow = workflow();
        var sources = List.of(LAUNCH_SOURCE, PRICE_SOURCE, LAUNCH_SOURCE, PRICE_SOURCE);
        assertFalse(flow.mayReadAll(sources, 7));
        when(access.has(7, ProductAccess.VIEW)).thenReturn(true);
        assertFalse(flow.mayReadAll(List.of(LAUNCH_SOURCE, OTHER_MODULE), 7));
        assertFalse(flow.mayReadAll(List.of(OTHER_TYPE), 7));
        verifyNoInteractions(repository);
        assertFalse(flow.mayReadAll(sources, 7));
        verify(repository, never()).operationsExist(anyList());
        when(repository.productsExist(List.of(11L))).thenReturn(true);
        assertFalse(flow.mayReadAll(sources, 7));
        when(repository.operationsExist(List.of(21L))).thenReturn(true);
        assertTrue(flow.mayReadAll(sources, 7));
        verify(repository, times(3)).productsExist(List.of(11L));
        verify(repository, times(2)).operationsExist(List.of(21L));
    }

    @Test
    void missingSourcesDoNotExposeFieldsLinksOrReceiveSubmissions() {
        var flow = workflow();
        assertFalse(flow.mayRead(null, 7));
        for (var source : List.of(OTHER_MODULE, OTHER_TYPE, LAUNCH_SOURCE, PRICE_SOURCE)) {
            assertFalse(flow.mayRead(source, 7));
            assertFalse(flow.mayCreate(source, 7));
            assertNull(flow.openPath(source, 7));
            assertTrue(flow.visibleFields(source, 7, null, Set.of("price")).isEmpty());
            assertTrue(flow.inputFields(source, LAUNCH_TEMPLATE).isEmpty());
            assertTrue(flow.rejectTargets(source, "review", List.of("submit")).isEmpty());
            assertThrows(TodoNotFoundException.class, () -> flow.beforeSubmit(source, "review", 7, null, null, true));
        }
        verifyNoInteractions(access, configurations, service);
    }

    @Test
    void assigneeAndViewerNeedTheirOwnReadPermission() {
        var flow = workflow();
        var product = new ProductRow();
        product.setId(11L);
        when(repository.product(11L, false)).thenReturn(product);
        when(access.has(7, ProductAccess.VIEW)).thenReturn(true);
        assertTrue(flow.mayRead(LAUNCH_SOURCE, 7));
        assertFalse(flow.mayCreate(LAUNCH_SOURCE, 8));
        assertNull(flow.openPath(LAUNCH_SOURCE, 8));
        assertTrue(flow.mayCreate(LAUNCH_SOURCE, 7));
        assertEquals("/workbench/products/11", flow.openPath(LAUNCH_SOURCE, 7));
    }
}
