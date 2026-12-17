package me.lendev.flow.workbench.flow;

import java.util.Map;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.AuditSystemContext;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Cancel;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Start;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Summary;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Component;

/**
 * 对已校验的业务来源解析模块，按当前审计上下文选择流程发起和取消的事务入口。
 */
@Component
@RequiredArgsConstructor
class WorkflowBusinessLifecycle {
    private final WorkflowLifecycleService lifecycle;
    private final WorkflowBusinessRegistry modules;

    /** 规范化标题和字段顺序，保证重放使用相同的请求摘要。 */
    Summary start(Source reference, Start input) {
        var module = modules.require(reference.module());
        var request = new Start(input.requestKey(), input.templateCode(), input.revision(), input.title().strip(),
                sorted(input.fields()), sorted(input.dimensions()));
        try (var ignored = AuditSystemContext.open("业务模块 " + reference.module())) {
            return AuditParticipants.active() ? lifecycle.startInAggregate(module, reference, request)
                    : lifecycle.startFromBusiness(module, reference, request);
        }
    }

    /** 在进入写事务前校验模块的取消权限，拒绝时隐藏实例是否存在。 */
    Summary cancel(Source reference, long flowInstanceId, int actor, Cancel input) {
        if (actor < 1 || flowInstanceId < 1 || !modules.require(reference.module()).mayCancel(reference, actor)) {
            throw new TodoNotFoundException();
        }
        try (var ignored = AuditSystemContext.open("业务模块 " + reference.module())) {
            var request = new Cancel(input.requestKey(), input.version(), input.reason().strip());
            return AuditParticipants.active() ? lifecycle.cancelInAggregate(reference, flowInstanceId, actor, request)
                    : lifecycle.cancelFromBusiness(reference, flowInstanceId, actor, request);
        }
    }

    private static <K extends Comparable<K>, V> Map<K, V> sorted(Map<K, V> entries) {
        return entries == null ? Map.of() : new TreeMap<>(entries);
    }
}
