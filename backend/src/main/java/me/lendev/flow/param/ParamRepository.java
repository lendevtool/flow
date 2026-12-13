package me.lendev.flow.param;

import static me.lendev.flow.param.domain.table.ParamGroupTableDef.PARAM_GROUP;
import static me.lendev.flow.param.domain.table.ParamItemTableDef.PARAM_ITEM;

import java.util.*;

import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamItem;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamPageRequest;

/**
 * 封装参数查询条件、所属分类检查及当前读锁。
 */
@RequiredArgsConstructor
class ParamRepository {
    private final ParamGroupMapper groups;
    private final ParamItemMapper items;

    ParamGroup requireGroup(Long id, boolean lock) {
        if (id == null || id <= 0) {
            throw BadRequestException.localized("error.param.group.id.invalid");
        }
        ParamGroup group = findGroup(id, lock);
        if (group == null) {
            throw BadRequestException.localized("error.param.group.missing");
        }
        return group;
    }

    ParamGroup findGroup(Long id, boolean lock) {
        QueryWrapper query = QueryWrapper.create().where(PARAM_GROUP.ID.eq(id));
        return groups.selectOneByQuery(lock ? query.forUpdate() : query);
    }

    ParamItem requireItem(Long groupId, Long id) {
        return requireItem(groupId, id, false);
    }

    ParamItem requireItem(Long groupId, Long id, boolean lock) {
        ParamItem item = findItem(groupId, id, lock);
        if (item == null) {
            throw BadRequestException.localized("error.param.item.missing");
        }
        return item;
    }

    ParamItem findItem(Long groupId, Long id, boolean lock) {
        ParamItem item = lock ? items.selectOneByQuery(QueryWrapper.create().where(PARAM_ITEM.ID.eq(id)).forUpdate())
                : items.selectOneById(id);
        return item != null && item.getGroupId().equals(groupId) ? item : null;
    }

    QueryWrapper groupPageQuery(ParamPageRequest request) {
        String keyword = keyword(request);
        return QueryWrapper.create()
                .where(PARAM_GROUP.CODE.like(keyword, !keyword.isEmpty()).or(PARAM_GROUP.NAME.like(keyword, !keyword.isEmpty()))
                        .or(PARAM_GROUP.NAME_EN.like(keyword, !keyword.isEmpty())))
                .orderBy(PARAM_GROUP.SORT.asc(), PARAM_GROUP.ID.asc());
    }

    QueryWrapper itemPageQuery(Long groupId, ParamPageRequest request) {
        String keyword = keyword(request);
        return itemQuery(groupId).and(PARAM_ITEM.CODE.like(keyword, !keyword.isEmpty())
                .or(PARAM_ITEM.NAME.like(keyword, !keyword.isEmpty()))
                .or(PARAM_ITEM.NAME_EN.like(keyword, !keyword.isEmpty())));
    }

    QueryWrapper itemQuery(Long groupId) {
        return QueryWrapper.create().where(PARAM_ITEM.GROUP_ID.eq(groupId))
                .orderBy(PARAM_ITEM.SORT.asc(), PARAM_ITEM.ID.asc());
    }

    List<ParamItem> allItems(Long groupId) {
        return items.selectListByQuery(itemQuery(groupId));
    }

    List<ParamItem> currentItems(Long groupId) {
        return items.selectListByQuery(QueryWrapper.create().where(PARAM_ITEM.GROUP_ID.eq(groupId))
                .orderBy(PARAM_ITEM.ID.asc()).forUpdate());
    }

    String keyword(ParamPageRequest request) {
        return request.getKeyword() == null ? "" : request.getKeyword().trim();
    }
}
