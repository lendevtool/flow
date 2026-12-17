package me.lendev.flow.workbench.flow;

import static me.lendev.flow.workbench.flow.WorkflowBusinessService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import me.lendev.flow.workbench.todo.TodoSchedule;
import me.lendev.flow.workbench.todo.TodoService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 验证业务来源、模块权限与审计事务入口，非法请求不进入生命周期写入。
 */
class WorkflowBusinessServiceTest {
    private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    private static final Source SOURCE = new Source("orders", "order", "17", 7);
    private static final Start START = new Start("start", "review", null, "审核", null, null);
    private static final Cancel CANCEL = new Cancel("cancel", 3L, "撤单");
    private final WorkflowLifecycleService lifecycle = mock(WorkflowLifecycleService.class);
    private final WorkflowBusinessInstances instances = mock(WorkflowBusinessInstances.class);
    private final WorkflowBusinessRegistry modules = mock(WorkflowBusinessRegistry.class);
    private final WorkflowBusinessSource module = mock(WorkflowBusinessSource.class);
    private final WorkflowBusinessService service = new WorkflowBusinessService(
            new WorkflowBusinessLifecycle(lifecycle, modules), mock(WorkflowBusinessTemplates.class), instances,
            mock(WorkflowRuntimeService.class), VALIDATION.getValidator());
    private final FlowRepository repository = mock(FlowRepository.class);
    private final FlowService fixed = new FlowService(repository, mock(FlowStarter.class), mock(TodoService.class),
            mock(TodoSchedule.class), new JsonMapper(), VALIDATION.getValidator(), List.of(module));

    @AfterAll
    static void closeValidator() {
        VALIDATION.close();
    }

    static Stream<Source> invalidReferences() {
        return Stream.of(null, new Source(null, "order", "17", 7), new Source("Bad", "order", "17", 7),
                new Source("workflow", "order", "17", 7), new Source("orders", null, "17", 7),
                new Source("orders", "  ", "17", 7), new Source("orders", "a".repeat(65), "17", 7),
                new Source("orders", "order", null, 7), new Source("orders", "order", " ", 7),
                new Source("orders", "order", "1".repeat(129), 7), new Source("orders", "order", "17", 0));
    }

    @ParameterizedTest
    @MethodSource("invalidReferences")
    void invalidReferenceIsRejectedByBothWorkflowTypes(Source source) {
        var input = new FlowModels.Start("start", 11, "审核", null, null);
        var roleFailure = assertThrows(BadRequestException.class, () -> service.startFromBusiness(source, START));
        var fixedFailure = assertThrows(BadRequestException.class, () -> fixed.startFromBusiness(source, input));
        assertEquals("error.todo.source", roleFailure.getMessage());
        assertEquals("error.todo.source", fixedFailure.getMessage());
        verifyNoInteractions(module, modules, lifecycle, repository);
    }

    @Test
    void invalidRequestsFailBeforeModuleResolution() {
        var invalid = new Start("bad key", "review", null, "审核", null, null);
        var legacy = new FlowModels.Start("start", 0, "审核", null, null);
        var badKey = new FlowModels.Start("bad key", 11, "审核", null, null);
        when(module.module()).thenReturn("orders");
        assertEquals(INVALID_REQUEST, assertThrows(BadRequestException.class,
                () -> service.startFromBusiness(SOURCE, null)).getMessage());
        assertEquals(INVALID_REQUEST, assertThrows(BadRequestException.class,
                () -> service.startFromBusiness(SOURCE, invalid)).getMessage());
        assertEquals(INVALID_REQUEST, assertThrows(BadRequestException.class,
                () -> fixed.startFromBusiness(SOURCE, null)).getMessage());
        assertEquals(INVALID_REQUEST, assertThrows(BadRequestException.class,
                () -> fixed.startFromBusiness(SOURCE, legacy)).getMessage());
        verifyNoInteractions(modules, module, lifecycle, repository);
        assertEquals("error.todo.request-key-required", assertThrows(BadRequestException.class,
                () -> fixed.startFromBusiness(SOURCE, badKey)).getMessage());
        verifyNoInteractions(repository);
    }

    @Test
    void roleWorkflowRejectsControlCharactersAndTrimsAtLengthBoundaries() {
        var invalid = new Source("orders", "order", "1\n7", null);
        var failure = assertThrows(BadRequestException.class, () -> service.readForBusiness(invalid, 1, 7));
        assertEquals("error.todo.source", failure.getMessage());
        String type = "a".repeat(64);
        String id = "1".repeat(128);
        service.findBySource(new Source("orders", " " + type, id + " ", null), 7, 1, 100);
        verify(instances).findBySource(new Source("orders", type, id, null), 7, 1, 100);
        verifyNoMoreInteractions(instances);
    }

    @ParameterizedTest
    @CsvSource({"0,1,20", "7,0,20", "7,1,0", "7,1,101"})
    void invalidViewerOrPageDoesNotReadInstances(int viewer, int page, int size) {
        var failure = assertThrows(BadRequestException.class, () -> service.findBySource(SOURCE, viewer, page, size));
        assertEquals(INVALID_REQUEST, failure.getMessage());
        verifyNoInteractions(instances);
    }

    @ParameterizedTest
    @CsvSource({"0,12", "7,0", "7,12"})
    void invalidOrUnauthorizedCancellationHidesInstance(int actor, long id) {
        when(modules.require("orders")).thenReturn(module);
        assertThrows(TodoNotFoundException.class, () -> service.cancelFromBusiness(SOURCE, id, actor, CANCEL));
        verifyNoInteractions(lifecycle);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void normalizedStartAndCancellationUseExactlyOneAuditPath(boolean aggregate) {
        var source = new Source("orders", " order ", " 17 ", 7);
        var start = new Start("start", "review", 2, " 审核 ", null, Map.of(3, 22L, 1, 11L));
        var cancel = new Cancel("cancel", 3L, " 撤单 ");
        var normalized = new Start("start", "review", 2, "审核", Map.of(), Map.of(1, 11L, 3, 22L));
        when(modules.require("orders")).thenReturn(module);
        when(module.mayCancel(SOURCE, 7)).thenReturn(true);
        try (var audit = mockStatic(AuditParticipants.class)) {
            audit.when(AuditParticipants::active).thenReturn(aggregate);
            service.startFromBusiness(source, start);
            service.cancelFromBusiness(source, 12, 7, cancel);
        }
        if (aggregate) {
            verify(lifecycle).startInAggregate(module, SOURCE, normalized);
            verify(lifecycle).cancelInAggregate(SOURCE, 12, 7, CANCEL);
        } else {
            verify(lifecycle).startFromBusiness(module, SOURCE, normalized);
            verify(lifecycle).cancelFromBusiness(SOURCE, 12, 7, CANCEL);
        }
        verifyNoMoreInteractions(lifecycle);
    }

    @Test
    void sourceIdentityRequiresAllThreeKeysButNotTheCurrentOwner() {
        assertTrue(sameSource(SOURCE, new Source("orders", "order", "17", 8)));
        assertFalse(sameSource(SOURCE, null));
        assertFalse(sameSource(SOURCE, new Source("sales", "order", "17", 7)));
        assertFalse(sameSource(SOURCE, new Source("orders", "invoice", "17", 7)));
        assertFalse(sameSource(SOURCE, new Source("orders", "order", "18", 7)));
    }
}
