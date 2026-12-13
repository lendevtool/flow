package me.lendev.flow.workbench.todo;

import static me.lendev.flow.common.auth.PermissionCode.WORKBENCH_TODO_ASSIGN;
import static me.lendev.flow.workbench.todo.TodoModels.*;
import static me.lendev.flow.workbench.todo.TodoService.*;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.AuditSystemContext;
import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 处理手动和业务待办创建，校验登记来源、用户及幂等重放。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class BusinessTodoCommands {
    private final TodoRepository repository;
    private final TodoMutations mutations;
    private final List<TodoBusinessSource> businessSources;
    private final TodoQueries queries;
    private final TodoRequestIdentity identity;

    /**
     * 手动创建待办，以请求键幂等；改派他人需待办改派权限。
     */
    Todo create(Write input, int viewer) {
        Write request = normalize(input, viewer);
        requireKey(request.requestKey());
        if (request.assigneeUserId() != viewer) {
            TodoAccess.permit(WORKBENCH_TODO_ASSIGN);
        }
        var tags = TodoPersonalDimensions.normalizeCreateTags(input.personalDimensions());
        String hash = identity.hash(request, null, tags);
        String scope = "USER:" + viewer;
        var owner = queries.requireUser(viewer);
        Todo todo = createOnce(request, new TodoRepository.Creation(Origin.MANUAL, viewer, owner.name(),
                null, scope, hash, null, tags));
        log.info("手动待办创建成功，待办 ID={}，负责人 ID={}，创建人 ID={}", todo.id(), todo.assigneeUserId(), viewer);
        return queries.withCurrentViewer(todo, viewer);
    }

    /**
     * 由登记的同应用业务模块创建待办，重试须沿用原请求键。
     * 请求键已存在且内容摘要一致时幂等返回原待办。
     *
     * @param source 业务来源标识，module 必须已登记且不能为 workflow
     * @param input  待办内容，必须携带请求键
     * @return 新建或幂等命中的待办
     * @throws BadRequestException   来源未登记、无权创建或参数不合法
     * @throws TodoConflictException 请求键重复但内容不一致
     */
    Todo createFromBusiness(Source source, Write input) {
        if (source == null || !validModule(source.module()) || WORKFLOW.equals(source.module())
                || invalidText(source.type(), 64) || invalidText(source.id(), 128)) {
            throw BadRequestException.localized(INVALID_SOURCE);
        }
        Write request = normalize(input, null);
        requireKey(request.requestKey());
        var registration = businessSources.stream().filter(item -> item.module().equals(source.module()))
                .findFirst().orElseThrow(() -> BadRequestException.localized(INVALID_SOURCE));
        if (!registration.mayCreate(source, request.assigneeUserId())) {
            throw BadRequestException.localized(INVALID_SOURCE);
        }
        String scope = "MODULE:" + source.module();
        String hash = identity.hash(request, source);
        var prior = repository.byRequest(scope, request.requestKey());
        if (prior.isPresent()) {
            return replay(prior.get(), hash);
        }
        String ownerName = source.ownerId() == null ? null : queries.requireUser(source.ownerId()).name();
        try (var actor = AuditSystemContext.open("业务模块 " + source.module())) {
            Todo todo = createOnce(request, new TodoRepository.Creation(Origin.BUSINESS, source.ownerId(), ownerName,
                    source, scope, hash, null, Map.of()));
            log.info("业务模块待办创建成功，模块={}，业务类型={}，业务 ID={}，待办 ID={}", source.module(), source.type(),
                    source.id(), todo.id());
            return todo;
        }
    }

    private Todo createOnce(Write request, TodoRepository.Creation creation) {
        var prior = repository.byRequest(creation.scope(), request.requestKey());
        if (prior.isPresent()) {
            return replay(prior.get(), creation.hash());
        }
        boolean joining = TransactionSynchronizationManager.isActualTransactionActive();
        try {
            return (AuditParticipants.active() ? mutations.createInAggregate(request, creation)
                    : mutations.create(request, creation)).after();
        } catch (DuplicateKeyException duplicate) {
            if (joining) {
                throw new TodoConflictException("error.todo.request-key");
            }
            return repository.byRequest(creation.scope(), request.requestKey())
                    .map(row -> replay(row, creation.hash())).orElseThrow(() -> duplicate);
        }
    }

    private static boolean validModule(String module) {
        return module != null && module.matches("[a-z][a-z0-9._-]{0,63}");
    }
}
