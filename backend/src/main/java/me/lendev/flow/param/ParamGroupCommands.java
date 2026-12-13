package me.lendev.flow.param;

import static me.lendev.flow.param.domain.table.ParamGroupTableDef.PARAM_GROUP;
import static me.lendev.flow.param.domain.table.ParamItemTableDef.PARAM_ITEM;

import java.util.*;

import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.validation.EditRevisions;
import me.lendev.flow.document.DocumentDimensions;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamGroupRequest;
import me.lendev.flow.param.support.ParamFieldValidator;
import me.lendev.flow.param.support.TodoDimensionParameters;

/**
 * 分类增删改。锁定分类并校验存量明细及依赖约束。
 */
@RequiredArgsConstructor
@Slf4j
class ParamGroupCommands {
    private final ParamGroupMapper groups;
    private final ParamItemMapper items;
    private final ParamFieldValidator validator;
    private final TodoDimensionParameters todoDimensions;
    private final DocumentDimensions documentDimensions;
    private final EditRevisions revisions;
    private final ParamRepository repository;
    private final ParamWriteSupport writes;
    private final ParamQueries queries;

    /**
     * 校验分类结构并创建分类，初始版本用于区分该组的缓存结果。
     *
     * @param request 分类属性和字段结构
     * @return 带持久化标识的分类
     * @throws BadRequestException 分类编码重复或结构无效
     */
    ParamGroup createGroup(ParamGroupRequest request) {
        TodoDimensionParameters.requireWritePermission(request.getCode());
        TodoDimensionParameters.requireMutableStructure(request.getCode());
        DocumentDimensions.requireMutableGroup(request.getCode());
        validator.schema(request.getFieldConfig());
        if (groups.selectOneByQuery(QueryWrapper.create().where(PARAM_GROUP.CODE.eq(request.getCode())).forUpdate()) != null) {
            throw BadRequestException.localized("error.param.group.code.exists");
        }
        ParamGroup group = new ParamGroup();
        writes.copyWriteRequest(request, group);
        group.setVersion(0L);
        writes.created(group);
        groups.insert(group);
        log.info("参数分类已创建，requestId={} groupId={}", AuditParticipants.currentRequestId(), group.getId());
        return queries.group(group.getId());
    }

    /**
     * 更新分类属性及字段结构。结构变更须兼容存量明细，并遵守系统固定分类约束。
     *
     * @param id               参数分类 ID
     * @param request          更新后的分类配置
     * @param expectedRevision 打开表单时的行版本，兼容期允许省略
     * @return 新版本的分类
     * @throws BadRequestException 分类不存在或新配置违反结构约束
     */
    ParamGroup updateGroup(Long id, ParamGroupRequest request, Long expectedRevision) {
        ParamGroup group = repository.requireGroup(id, true);
        TodoDimensionParameters.requireWritePermission(group.getCode());
        revisions.check("param.group.update", expectedRevision, group.getEditRevision());
        writes.immutable(group, request);
        var config = request.getFieldConfig();
        if (TodoDimensionParameters.SLOT_GROUP.equals(group.getCode())) {
            if (!Boolean.TRUE.equals(request.getEnable())) {
                throw BadRequestException.localized("error.todo.dimension.fixed");
            }
            config = group.getFieldConfig();
        }
        if (DocumentDimensions.SLOT_GROUP.equals(group.getCode())) {
            if (!Boolean.TRUE.equals(request.getEnable())) {
                throw BadRequestException.localized("error.document.dimension.fixed");
            }
            config = group.getFieldConfig();
        }
        validator.schema(config);
        if (!Objects.equals(group.getFieldConfig(), config)) {
            validator.change(group.getFieldConfig(), config, repository.currentItems(id));
        }
        writes.copyWriteRequest(request, group);
        group.setFieldConfig(config);
        writes.updated(group);
        EditRevisions.requireUpdated(groups.edit(group));
        group.setVersion(group.getVersion() + 1);
        log.info("参数分类已更新，requestId={} groupId={} version={}",
                AuditParticipants.currentRequestId(), id, group.getVersion());
        return queries.group(id);
    }

    /**
     * 删除没有明细、没有维度绑定且允许修改结构的分类。
     *
     * @param id 参数分类 ID
     * @throws BadRequestException 分类不存在、仍被使用或受固定结构保护
     */
    void deleteGroup(Long id) {
        ParamGroup current = repository.requireGroup(id, false);
        TodoDimensionParameters.requireWritePermission(current.getCode());
        TodoDimensionParameters.requireMutableStructure(current.getCode());
        DocumentDimensions.requireMutableGroup(current.getCode());
        ParamGroup slotGroup = TodoDimensionParameters.isDictionary(current.getCode())
                ? todoDimensions.slotGroup(true) : null;
        repository.requireGroup(id, true);
        todoDimensions.requireUnbound(slotGroup, id);
        documentDimensions.requireUnbound(current.getCode());
        if (!items.selectListByQuery(QueryWrapper.create().where(PARAM_ITEM.GROUP_ID.eq(id))
                .orderBy(PARAM_ITEM.ID.asc()).limit(1).forUpdate()).isEmpty()) {
            throw BadRequestException.localized("error.param.group.has-items");
        }
        groups.deleteById(id);
        log.info("参数分类已删除，requestId={} groupId={}", AuditParticipants.currentRequestId(), id);
    }
}
