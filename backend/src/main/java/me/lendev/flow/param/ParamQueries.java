package me.lendev.flow.param;

import static me.lendev.flow.param.domain.table.ParamGroupTableDef.PARAM_GROUP;
import static me.lendev.flow.param.domain.table.ParamItemTableDef.PARAM_ITEM;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.ResourceNotFoundException;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamItem;
import me.lendev.flow.param.domain.ParamRecord;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamPageRequest;
import me.lendev.flow.param.support.ParamLookupCache;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.mapper.UserMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 员工查询批量补齐人员名称，开放目录使用独立的字段投影。
 */
@RequiredArgsConstructor
class ParamQueries {
    private final ParamGroupMapper groups;
    private final ParamItemMapper items;
    private final UserMapper users;
    private final ParamLookupCache cache;
    private final ObjectMapper json;
    private final ParamRepository repository;

    Page<ParamGroup> groups(ParamPageRequest request) {
        var page = groups.paginate(request.toPage(), repository.groupPageQuery(request));
        names(page.getRecords());
        return Page.convert(page);
    }

    Page<ParamCatalogModels.Group> catalogGroups(ParamPageRequest request) {
        var page = groups.paginate(request.toPage(), repository.groupPageQuery(request));
        return catalogPage(page, ParamCatalogModels.Group::from);
    }

    ParamGroup group(Long id) {
        return names(List.of(repository.requireGroup(id, false))).getFirst();
    }

    ParamCatalogModels.Group catalogGroup(long id) {
        return ParamCatalogModels.Group.from(requireCatalogRecord(repository.findGroup(id, false)));
    }

    List<ParamGroup> groupOrder() {
        if (groups.selectCountByQuery(QueryWrapper.create()) > 5000) {
            throw BadRequestException.localized("error.param.group.sort.limit");
        }
        return names(groups.selectListByQuery(QueryWrapper.create()
                .orderBy(PARAM_GROUP.SORT.asc(), PARAM_GROUP.ID.asc())));
    }

    Page<ParamItem> items(Long groupId, ParamPageRequest request) {
        repository.requireGroup(groupId, false);
        var page = items.paginate(request.toPage(), repository.itemPageQuery(groupId, request));
        names(page.getRecords());
        return Page.convert(page);
    }

    Page<ParamCatalogModels.Item> catalogItems(long groupId, ParamPageRequest request) {
        requireCatalogRecord(repository.findGroup(groupId, false));
        var page = items.paginate(request.toPage(), repository.itemPageQuery(groupId, request));
        return catalogPage(page, ParamCatalogModels.Item::from);
    }

    ParamItem item(Long groupId, Long id) {
        repository.requireGroup(groupId, false);
        return names(List.of(repository.requireItem(groupId, id))).getFirst();
    }

    ParamCatalogModels.Item catalogItem(long groupId, long id) {
        requireCatalogRecord(repository.findGroup(groupId, false));
        return ParamCatalogModels.Item.from(requireCatalogRecord(repository.findItem(groupId, id, false)));
    }

    List<ParamItem> order(Long groupId) {
        repository.requireGroup(groupId, false);
        if (items.selectCountByCondition(PARAM_ITEM.GROUP_ID.eq(groupId)) > 5000) {
            throw BadRequestException.localized("error.param.item.sort.limit");
        }
        return names(repository.allItems(groupId));
    }

    /**
     * 查询界面可用的启用明细，按显示顺序返回并使用带版本的选项缓存。
     *
     * @param code 参数分类编码
     * @return 选项 JSON 数组，分类缺失或已停用时返回空数组
     */
    JsonNode options(String code) {
        ParamGroup group = groups.selectOneByCondition(PARAM_GROUP.CODE.eq(code));
        if (group == null || !Boolean.TRUE.equals(group.getEnable())) {
            return json.createArrayNode();
        }
        return cache.get(group, () -> {
            var result = json.createArrayNode();
            for (ParamItem item : items.selectListByQuery(repository.itemQuery(group.getId()).and(PARAM_ITEM.ENABLE.eq(true)))) {
                ObjectNode row = json.createObjectNode();
                row.put("code", item.getCode());
                row.put("name", item.getName());
                row.put("nameEn", item.getNameEn());
                for (int i = 1; i <= 9; i++) {
                    row.put("value" + i, item.value(i));
                }
                row.set("extra", item.getExtra());
                result.add(row);
            }
            return result;
        });
    }

    private static <T extends ParamRecord> T requireCatalogRecord(T row) {
        if (row == null) {
            throw new ResourceNotFoundException();
        }
        return row;
    }

    private static <T, R> Page<R> catalogPage(com.mybatisflex.core.paginate.Page<T> source, Function<T, R> mapper) {
        var page = new Page<R>();
        page.setTotal(source.getTotalRow());
        page.setPageData(source.getRecords().stream().map(mapper).toList());
        return page;
    }

    private <T extends ParamRecord> List<T> names(List<T> records) {
        Set<Long> ids = new HashSet<>();
        records.forEach(row -> {
            if (row.getCreatedBy() != null) {
                ids.add(row.getCreatedBy());
            }
            if (row.getUpdatedBy() != null) {
                ids.add(row.getUpdatedBy());
            }
        });
        Map<Long, String> names = ids.isEmpty() ? Map.of() : users.selectListByIds(ids).stream()
                .collect(Collectors.toMap(User::getId, User::getUsername));
        records.forEach(row -> {
            row.setCreatedByName(actor(row.getCreatedBy(), names));
            row.setUpdatedByName(actor(row.getUpdatedBy(), names));
        });
        return records;
    }

    private String actor(Long id, Map<Long, String> names) {
        return id == null ? "系统初始化" : names.getOrDefault(id, "已删除用户（" + id + "）");
    }
}
