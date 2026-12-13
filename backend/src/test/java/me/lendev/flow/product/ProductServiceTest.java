package me.lendev.flow.product;

import static me.lendev.flow.product.ProductWorkflow.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Optional;

import me.lendev.flow.product.ProductModels.Submit;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Submission;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TodoSource;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过提交入口校验商品、运维申请及流程的绑定，拒绝旧任务误投。
 */
class ProductServiceTest {
    private static final Submit REQUEST = new Submit("submit-1", 4L, "42", "同意", Map.of(), null);
    private final WorkflowBusinessService workflows = mock(WorkflowBusinessService.class);
    private final ProductRepository repository = mock(ProductRepository.class);
    private final ProductRecords records = new ProductRecords(repository, mock(ProductConfigurations.class));
    private final ProductService service = new ProductService(workflows, records, mock(ProductCommandService.class),
            mock(ProductOperationService.class), mock(ProductWorkflowService.class));

    private void product() {
        var product = new ProductRow();
        product.setId(11L);
        product.setLaunchFlowInstanceId(31L);
        when(repository.product(11L, false)).thenReturn(product);
    }

    private ProductOperationRow operation(long productId, Long instanceId) {
        var row = new ProductOperationRow();
        row.setId(21L);
        row.setProductId(productId);
        row.setFlowInstanceId(instanceId);
        when(repository.operation(21L, false)).thenReturn(row);
        return row;
    }

    @Test
    void missingProductOrMismatchedExplicitOperationNeverReachesWorkflow() {
        assertThrows(TodoNotFoundException.class, () -> service.submit(11, 21L, REQUEST, 7));
        product();
        assertThrows(TodoNotFoundException.class, () -> service.submit(11, 21L, REQUEST, 7));
        operation(12, 32L);
        assertThrows(TodoNotFoundException.class, () -> service.submit(11, 21L, REQUEST, 7));
        operation(11, null);
        assertThrows(TodoNotFoundException.class, () -> service.submit(11, 21L, REQUEST, 7));
        verifyNoInteractions(workflows);
    }

    @Test
    void inferredSourceMustBelongToTheProductAndItsCurrentInstance() {
        product();
        operation(11, 32L);
        assertThrows(TodoNotFoundException.class, () -> service.submit(11, null, REQUEST, 7));
        for (var binding : new TodoSource[]{
                new TodoSource(null, 31), new TodoSource(new Source("other", LAUNCH, "11", 7), 31),
                new TodoSource(new Source(MODULE, "OTHER", "11", 7), 31),
                new TodoSource(launchSource(12, 7), 31), new TodoSource(launchSource(11, 7), 99),
                new TodoSource(operationSource(21, 7), 99)}) {
            when(workflows.findOwnedTodo(42L, 7)).thenReturn(Optional.of(binding));
            assertThrows(TodoNotFoundException.class, () -> service.submit(11, null, REQUEST, 7));
        }
        verify(workflows, never()).submitForBusiness(any(), anyLong(), anyInt(), any());
    }

    @Test
    void explicitAndInferredOperationForwardTheSameIdempotencyKeyAndVersion() {
        product();
        operation(11, 32L);
        when(workflows.findOwnedTodo(42L, 7)).thenReturn(Optional.of(new TodoSource(operationSource(21, 7), 32)));
        var expected = new Submission("submit-1", 4L, 42L, "同意", Map.of(), null);
        service.submit(11, 21L, REQUEST, 7);
        service.submit(11, null, REQUEST, 7);
        verify(workflows, times(2)).submitForBusiness(operationSource(21, null), 32L, 7, expected);
        verify(workflows).findOwnedTodo(42L, 7);
    }

    @Test
    void propagatesLaunchConflictWithoutRetryingOrDroppingStructuredChanges() {
        product();
        var source = launchSource(11, 7);
        var patch = new JsonMapper().createObjectNode().put("unit", "件");
        var request = new Submit("launch-1", 5L, "42", null, Map.of(), patch);
        var expected = new Submission("launch-1", 5L, 42L, null, Map.of(), patch);
        var conflict = new TodoConflictException("error.todo.version");
        when(workflows.findOwnedTodo(42L, 7)).thenReturn(Optional.of(new TodoSource(source, 31)));
        when(workflows.submitForBusiness(source, 31L, 7, expected)).thenThrow(conflict);
        assertSame(conflict, assertThrows(TodoConflictException.class, () -> service.submit(11, null, request, 7)));
        verify(workflows).submitForBusiness(source, 31L, 7, expected);
    }
}
