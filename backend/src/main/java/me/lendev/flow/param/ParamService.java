package me.lendev.flow.param;

import java.time.Clock;
import java.util.List;

import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.common.validation.EditRevisions;
import me.lendev.flow.document.DocumentDimensions;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamItem;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamGroupRequest;
import me.lendev.flow.param.request.ParamItemRequest;
import me.lendev.flow.param.request.ParamPageRequest;
import me.lendev.flow.param.request.ParamSortRequest;
import me.lendev.flow.param.support.ParamFieldValidator;
import me.lendev.flow.param.support.ParamLookupCache;
import me.lendev.flow.param.support.TodoDimensionParameters;
import me.lendev.flow.pms.mapper.UserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 管理参数分类、明细、排序和启用选项。影响选项缓存的更新在同一事务内递增参数组版本。
 */
@Service
public class ParamService {

    private final ParamQueries paramQueries;
    private final ParamGroupCommands paramGroupCommands;
    private final ParamItemCommands paramItemCommands;
    private final ParamOrdering paramOrdering;

    /**
     * 装配参数读写组件，沿用已有数据的系统本地时间。
     */
    public ParamService(ParamGroupMapper groups, ParamItemMapper items, UserMapper users,
                        ParamFieldValidator validator, ParamLookupCache cache, TodoDimensionParameters todoDimensions,
                        DocumentDimensions documentDimensions, ObjectMapper json, EditRevisions revisions) {
        var clock = Clock.systemDefaultZone();
        var repository = new ParamRepository(groups, items);
        var writes = new ParamWriteSupport(groups, clock);
        paramQueries = new ParamQueries(groups, items, users, cache, json, repository);
        paramGroupCommands = new ParamGroupCommands(groups, items, validator, todoDimensions, documentDimensions,
                revisions, repository, writes, paramQueries);
        paramItemCommands = new ParamItemCommands(items, validator, todoDimensions, documentDimensions,
                json, revisions, repository, writes, paramQueries);
        paramOrdering = new ParamOrdering(groups, items, todoDimensions, repository, writes, clock);
    }

    /**
     * 分页查询员工管理端分类，补齐创建人与更新人名称。
     */
    public Page<ParamGroup> groups(ParamPageRequest request) {
        return paramQueries.groups(request);
    }

    Page<ParamCatalogModels.Group> catalogGroups(ParamPageRequest request) {
        return paramQueries.catalogGroups(request);
    }

    /**
     * 读取员工管理端分类详情。
     */
    public ParamGroup group(Long id) {
        return paramQueries.group(id);
    }

    ParamCatalogModels.Group catalogGroup(long id) {
        return paramQueries.catalogGroup(id);
    }

    /**
     * 按当前排序返回全部分类，供排序界面使用。
     */
    public List<ParamGroup> groupOrder() {
        return paramQueries.groupOrder();
    }

    /**
     * 按完整分类列表更新排序。先锁定待办维度槽位分类，再按主键顺序锁定其他分类。
     *
     * @param request 按目标顺序排列的全部分类 ID
     * @throws BadRequestException 请求含重复 ID 或与当前分类集合不一致
     */
    @Audited(AuditOperation.PARAM_GROUP_SORT)
    @Transactional(rollbackFor = Exception.class)
    public void sortGroups(ParamSortRequest request) {
        paramOrdering.sortGroups(request);
    }

    /**
     * 校验分类结构并创建分类，初始版本用于区分该组的缓存结果。
     *
     * @param request 分类属性和字段结构
     * @return 带持久化标识的分类
     * @throws BadRequestException 分类编码重复或结构无效
     */
    @Audited(AuditOperation.PARAM_GROUP_CREATE)
    @Transactional(rollbackFor = Exception.class)
    public ParamGroup createGroup(ParamGroupRequest request) {
        return paramGroupCommands.createGroup(request);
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
    @Audited(AuditOperation.PARAM_GROUP_UPDATE)
    @Transactional(rollbackFor = Exception.class)
    public ParamGroup updateGroup(Long id, ParamGroupRequest request, Long expectedRevision) {
        return paramGroupCommands.updateGroup(id, request, expectedRevision);
    }

    /**
     * 删除没有明细、没有维度绑定且允许修改结构的分类。
     *
     * @param id 参数分类 ID
     * @throws BadRequestException 分类不存在、仍被使用或受固定结构保护
     */
    @Audited(AuditOperation.PARAM_GROUP_DELETE)
    @Transactional(rollbackFor = Exception.class)
    public void deleteGroup(Long id) {
        paramGroupCommands.deleteGroup(id);
    }

    /**
     * 分页查询指定分类的明细并补齐人员名称。
     */
    public Page<ParamItem> items(Long groupId, ParamPageRequest request) {
        return paramQueries.items(groupId, request);
    }

    Page<ParamCatalogModels.Item> catalogItems(long groupId, ParamPageRequest request) {
        return paramQueries.catalogItems(groupId, request);
    }

    /**
     * 校验分类归属并读取明细。
     */
    public ParamItem item(Long groupId, Long id) {
        return paramQueries.item(groupId, id);
    }

    ParamCatalogModels.Item catalogItem(long groupId, long id) {
        return paramQueries.catalogItem(groupId, id);
    }

    /**
     * 按分类约束补齐默认值并新增明细，同时递增分类版本。
     *
     * @param groupId 所属分类 ID
     * @param request 明细属性和字段值
     * @return 新写入的参数明细
     */
    @Audited(AuditOperation.PARAM_ITEM_CREATE)
    @Transactional(rollbackFor = Exception.class)
    public ParamItem createItem(Long groupId, ParamItemRequest request) {
        return paramItemCommands.createItem(groupId, request);
    }

    /**
     * 更新同一分类下的明细，校验维度槽位绑定和交易市场等系统规则，并递增分类版本。
     *
     * @param groupId          所属分类 ID
     * @param id               明细 ID
     * @param request          更新后的明细配置
     * @param expectedRevision 打开表单时的行版本，兼容期允许省略
     * @return 写入后的参数明细
     */
    @Audited(AuditOperation.PARAM_ITEM_UPDATE)
    @Transactional(rollbackFor = Exception.class)
    public ParamItem updateItem(Long groupId, Long id, ParamItemRequest request, Long expectedRevision) {
        return paramItemCommands.updateItem(groupId, id, request, expectedRevision);
    }

    /**
     * 校验明细及当前引用关系，删除后同步递增所属分类版本。
     *
     * @param groupId 所属分类 ID
     * @param id      明细 ID
     * @throws BadRequestException 明细不存在、仍被使用或受固定结构保护
     */
    @Audited(AuditOperation.PARAM_ITEM_DELETE)
    @Transactional(rollbackFor = Exception.class)
    public void deleteItem(Long groupId, Long id) {
        paramItemCommands.deleteItem(groupId, id);
    }

    /**
     * 按当前排序返回指定分类下的全部明细。
     */
    public List<ParamItem> order(Long groupId) {
        return paramQueries.order(groupId);
    }

    /**
     * 按完整明细列表更新分类内的顺序，序号发生变化时同步递增分类版本。
     *
     * @param groupId 所属分类 ID
     * @param request 按目标顺序排列的全部明细 ID
     * @throws BadRequestException 分类不存在、列表含重复 ID 或与当前明细集合不一致
     */
    @Audited(AuditOperation.PARAM_ITEM_SORT)
    @Transactional(rollbackFor = Exception.class)
    public void sort(Long groupId, ParamSortRequest request) {
        paramOrdering.sort(groupId, request);
    }

    /**
     * 查询界面可用的启用明细，按显示顺序返回并使用带版本的选项缓存。
     *
     * @param code 参数分类编码
     * @return 选项 JSON 数组，分类缺失或已停用时返回空数组
     */
    public JsonNode options(String code) {
        return paramQueries.options(code);
    }
}
