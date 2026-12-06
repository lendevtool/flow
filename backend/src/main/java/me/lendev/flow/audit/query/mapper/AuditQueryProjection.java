package me.lendev.flow.audit.query.mapper;

import static me.lendev.flow.audit.persistence.table.AuditOutboxTableDef.AUDIT_OUTBOX;
import static me.lendev.flow.audit.persistence.table.OperationChangeTableDef.OPERATION_CHANGE;
import static me.lendev.flow.audit.persistence.table.OperationLogTableDef.OPERATION_LOG;

import com.mybatisflex.core.query.QueryColumn;
import com.mybatisflex.core.query.QueryTable;

import java.util.Arrays;
import java.util.List;

/**
 * 将审计列白名单转换为查询投影，限定响应字段范围。
 */
final class AuditQueryProjection {

    static final List<QueryColumn> LOG_COLUMNS = columns(OPERATION_LOG, AuditQueryMapper.LOG);
    static final List<QueryColumn> CHANGE_COLUMNS = columns(OPERATION_CHANGE, AuditQueryMapper.CHANGE);
    static final List<QueryColumn> QUEUE_COLUMNS = columns(AUDIT_OUTBOX, AuditQueryMapper.QUEUE);

    private AuditQueryProjection() {
    }

    private static List<QueryColumn> columns(QueryTable table, String whitelist) {
        return Arrays.stream(whitelist.split(",")).map(name -> new QueryColumn(table, name)).toList();
    }
}
