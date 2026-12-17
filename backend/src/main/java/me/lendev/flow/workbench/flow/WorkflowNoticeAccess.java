package me.lendev.flow.workbench.flow;

import static me.lendev.flow.common.auth.PermissionCode.WORKBENCH_TODO;

import cn.dev33.satoken.exception.SaTokenContextException;
import cn.dev33.satoken.stp.StpUtil;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.workbench.WorkbenchLinks;
import me.lendev.flow.workbench.todo.TodoAccess;
import me.lendev.flow.workbench.todo.TodoService;
import org.springframework.stereotype.Service;

/**
 * 为站内消息计算当前登录用户可用的流程或待办跳转。
 */
@Service
@RequiredArgsConstructor
public class WorkflowNoticeAccess {

    private static final String INSTANCE = "WORKFLOW_INSTANCE";
    private static final String TASK = "WORKFLOW_TASK";
    private static final String TODO = "WORKBENCH_TODO";

    private final WorkflowRuntimeRepository workflows;
    private final TodoService todos;

    /**
     * 按当前登录人和目标的原有权限规则生成跳转。节点已关闭时仍可查看历史。
     *
     * @param userId     当前收件人的登录用户 ID
     * @param targetType 业务保存的跳转目标类型
     * @param targetId   对应类型的业务主键
     * @return 可访问的工作台相对路径，不可访问或不存在时返回空
     */
    public String targetUrl(int userId, String targetType, long targetId) {
        var target = new Target(targetType, targetId);
        return targetUrls(userId, List.of(target)).get(target);
    }

    /**
     * 不同目标类型可能使用同一主键值。
     */
    public record Target(String type, Long id) {
    }

    /**
     * 在当前请求内合并重复目标，未授权、未指定或缺失的目标均不返回路径。
     */
    public Map<Target, String> targetUrls(int userId, List<Target> targets) {
        if (targets.isEmpty() || !currentViewer(userId)) return Map.of();
        var urls = new HashMap<Target, String>();
        addWorkflowUrls(userId, targets, urls);
        var todoIds = ids(targets, TODO);
        if (!todoIds.isEmpty() && TodoAccess.can(WORKBENCH_TODO)) {
            for (long id : todos.visibleIds(todoIds, userId)) {
                urls.put(new Target(TODO, id), "/workbench/todos?todo=" + id);
            }
        }
        return urls;
    }

    private void addWorkflowUrls(int userId, List<Target> targets, Map<Target, String> urls) {
        var tasks = workflows.noticeTargets(ids(targets, TASK));
        var direct = ids(targets, INSTANCE);
        var instances = new HashSet<>(direct);
        tasks.forEach(task -> instances.add(task.flowInstanceId()));
        if (instances.isEmpty()) return;
        var visible = workflows.visibleIds(instances, userId, WorkflowRuns.manager());
        for (long id : direct) {
            if (visible.contains(id)) urls.put(new Target(INSTANCE, id), WorkbenchLinks.instance(Long.toString(id)));
        }
        for (var task : tasks) {
            if (visible.contains(task.flowInstanceId())) {
                urls.put(new Target(TASK, task.taskId()),
                        WorkbenchLinks.task(Long.toString(task.flowInstanceId()), task.todoId()));
            }
        }
    }

    private static List<Long> ids(List<Target> targets, String type) {
        return targets.stream().filter(target -> type.equals(target.type()) && target.id() != null && target.id() > 0)
                .map(Target::id).distinct().toList();
    }

    private static boolean currentViewer(int userId) {
        try {
            return Integer.toString(userId).equals(String.valueOf(StpUtil.getLoginIdDefaultNull()));
        } catch (SaTokenContextException noRequest) {
            return false;
        }
    }
}
