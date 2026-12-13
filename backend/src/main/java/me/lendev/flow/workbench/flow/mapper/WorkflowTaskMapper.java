package me.lendev.flow.workbench.flow.mapper;

import java.util.List;

import com.mybatisflex.core.BaseMapper;
import me.lendev.flow.workbench.flow.entity.WorkflowTask;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 节点任务表 wf_node_task 的数据访问接口，通过 MyBatis-Flex BaseMapper 提供通用增删改查。
 */
public interface WorkflowTaskMapper extends BaseMapper<WorkflowTask> {

    record NoticeTarget(long taskId, long todoId, long flowInstanceId) {
    }

    /**
     * 按消息目标批量定位流程和待办，保留已处理的历史任务。
     */
    @Select("""
        <script>
            SELECT t.id AS taskId,
                t.todoId,
                n.flowInstanceId
            FROM wf_node_task t
            JOIN wf_node_instance n ON n.id = t.nodeInstanceId
            WHERE t.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
        </script>
        """)
    List<NoticeTarget> noticeTargets(@Param("ids") List<Long> ids);

    record ForwardCandidate(long todoId, long taskId, long nodeInstanceId, long flowInstanceId) {
    }

    /**
     * 对非空待办集合一次查询主办任务及其所属实例，调用方在加锁后复核。
     */
    @Select("""
        <script>
            SELECT t.todoId,
                t.id AS taskId,
                t.nodeInstanceId,
                n.flowInstanceId
            FROM wf_node_task t
            JOIN wf_node_instance n ON n.id = t.nodeInstanceId
            WHERE t.assigneeUserId = #{actor}
                AND t.` identity ` = 'PRIMARY'
                AND t.todoId IN
            <foreach collection="todoIds" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
        </script>
        """)
    List<ForwardCandidate> forwardCandidates(@Param("todoIds") List<Long> todoIds, @Param("actor") int actor);
}
