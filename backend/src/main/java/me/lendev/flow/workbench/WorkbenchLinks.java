package me.lendev.flow.workbench;

/**
 * 待办和站内消息共用的工作台页面路径，调用方负责校验目标可见性。
 */
public final class WorkbenchLinks {
    private WorkbenchLinks() {
    }

    /** 打开流程实例的历史与当前进度。 */
    public static String instance(String instanceId) {
        return "/workbench/workflow-task/" + instanceId;
    }

    /** 在流程实例中定位指定待办。 */
    public static String task(String instanceId, long todoId) {
        return instance(instanceId) + "?mode=task&todo=" + todoId;
    }
}
