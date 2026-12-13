package me.lendev.flow.param;

import static me.lendev.flow.param.domain.table.ParamGroupTableDef.PARAM_GROUP;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import cn.dev33.satoken.stp.StpUtil;
import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamRecord;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamSortRequest;
import me.lendev.flow.param.support.TodoDimensionParameters;

/**
 * 按原锁序重排完整列表，分块提交实际变化的行。
 */
@RequiredArgsConstructor
@Slf4j
class ParamOrdering {
    private final ParamGroupMapper groups;
    private final ParamItemMapper items;
    private final TodoDimensionParameters todoDimensions;
    private final ParamRepository repository;
    private final ParamWriteSupport writes;
    private final Clock clock;

    private static final int SORT_BATCH_SIZE = 250;

    @FunctionalInterface
    private interface SortWriter {

        void update(Map<Long, Integer> positions, long actor, LocalDateTime now);
    }

    /**
     * 按完整分类列表更新排序。先锁定待办维度槽位分类，再按主键顺序锁定其他分类。
     *
     * @param request 按目标顺序排列的全部分类 ID
     * @throws BadRequestException 请求含重复 ID 或与当前分类集合不一致
     */
    void sortGroups(ParamSortRequest request) {
        todoDimensions.slotGroup(true);
        List<ParamGroup> records = groups.selectListByQuery(QueryWrapper.create()
                .orderBy(PARAM_GROUP.ID.asc()).forUpdate());
        if (writeSortChanges(records, request, groups::updateSort)) {
            log.info("参数分类顺序已写入，requestId={} groupCount={}",
                    AuditParticipants.currentRequestId(), records.size());
        }
    }

    /**
     * 按完整明细列表更新分类内的顺序，序号发生变化时同步递增分类版本。
     *
     * @param groupId 所属分类 ID
     * @param request 按目标顺序排列的全部明细 ID
     * @throws BadRequestException 分类不存在、列表含重复 ID 或与当前明细集合不一致
     */
    void sort(Long groupId, ParamSortRequest request) {
        ParamGroup group = repository.requireGroup(groupId, true);
        TodoDimensionParameters.requireWritePermission(group.getCode());
        if (writeSortChanges(repository.currentItems(groupId), request, items::updateSort)) {
            writes.touchGroup(group);
            log.info("参数明细顺序已写入，requestId={} groupId={} groupVersion={}",
                    AuditParticipants.currentRequestId(), groupId, group.getVersion());
        }
    }

    private boolean writeSortChanges(List<? extends ParamRecord> records, ParamSortRequest request, SortWriter writer) {
        Set<Long> ids = new HashSet<>(request.getIds());
        Set<Long> existing = records.stream().map(ParamRecord::getId).collect(Collectors.toSet());
        if (ids.size() != request.getIds().size() || !ids.equals(existing)) {
            throw BadRequestException.localized("error.param.sort.invalid");
        }
        Map<Long, Integer> order = new HashMap<>();
        for (int i = 0; i < request.getIds().size(); i++) {
            order.put(request.getIds().get(i), i + 1);
        }
        // 继续按锁定记录的主键顺序访问，只写实际发生变化的序号。
        Map<Long, Integer> changed = new LinkedHashMap<>();
        for (ParamRecord item : records) {
            Integer position = order.get(item.getId());
            if (!position.equals(item.getSort())) {
                changed.put(item.getId(), position);
            }
        }
        if (changed.isEmpty()) {
            return false;
        }
        long actor = StpUtil.getLoginIdAsLong();
        LocalDateTime now = LocalDateTime.now(clock);
        writeSortBatches(changed, batch -> writer.update(batch, actor, now));
        return true;
    }

    private static void writeSortBatches(Map<Long, Integer> changed, Consumer<Map<Long, Integer>> writer) {
        Map<Long, Integer> batch = new LinkedHashMap<>();
        for (var entry : changed.entrySet()) {
            batch.put(entry.getKey(), entry.getValue());
            if (batch.size() == SORT_BATCH_SIZE) {
                writer.accept(batch);
                batch = new LinkedHashMap<>();
            }
        }
        if (!batch.isEmpty()) {
            writer.accept(batch);
        }
    }
}
