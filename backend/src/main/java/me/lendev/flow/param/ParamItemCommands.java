package me.lendev.flow.param;

import static me.lendev.flow.param.domain.table.ParamItemTableDef.PARAM_ITEM;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;

import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.validation.EditRevisions;
import me.lendev.flow.document.DocumentDimensions;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamItem;
import me.lendev.flow.param.mapper.ParamItemMapper;
import me.lendev.flow.param.request.ParamItemRequest;
import me.lendev.flow.param.support.ParamFieldValidator;
import me.lendev.flow.param.support.TodoDimensionParameters;
import org.springframework.beans.BeanWrapperImpl;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 维护分类内的明细、默认值和维度绑定。
 */
@RequiredArgsConstructor
@Slf4j
class ParamItemCommands {
    private final ParamItemMapper items;
    private final ParamFieldValidator validator;
    private final TodoDimensionParameters todoDimensions;
    private final DocumentDimensions documentDimensions;
    private final ObjectMapper json;
    private final EditRevisions revisions;
    private final ParamRepository repository;
    private final ParamWriteSupport writes;
    private final ParamQueries queries;

    private static final String DEFAULT_VALUE = "defaultValue";
    private static final String TRADING_MARKET = "TRADING_MARKET";
    private static final Pattern TRADING_MARKET_CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern TRADING_MARKET_ICON = Pattern.compile("[a-z]{2}");

    /**
     * 按分类约束补齐默认值并新增明细，同时递增分类版本。
     *
     * @param groupId 所属分类 ID
     * @param request 明细属性和字段值
     * @return 新写入的参数明细
     */
    ParamItem createItem(Long groupId, ParamItemRequest request) {
        ParamGroup group = repository.requireGroup(groupId, true);
        TodoDimensionParameters.requireWritePermission(group.getCode());
        TodoDimensionParameters.requireMutableStructure(group.getCode());
        DocumentDimensions.requireMutableItems(group.getCode());
        if (items.selectOneByQuery(QueryWrapper.create().where(PARAM_ITEM.GROUP_ID.eq(groupId)
                .and(PARAM_ITEM.CODE.eq(request.getCode()))).forUpdate()) != null) {
            throw BadRequestException.localized("error.param.item.code.exists");
        }
        ParamItem item = new ParamItem();
        writes.copyWriteRequest(request, item);
        item.setGroupId(groupId);
        defaults(group.getFieldConfig(), item);
        validator.values(group.getFieldConfig(), item);
        validateTradingMarket(group, item);
        writes.created(item);
        items.insert(item);
        writes.touchGroup(group);
        log.info("参数明细已创建，requestId={} groupId={} itemId={} groupVersion={}",
                AuditParticipants.currentRequestId(), groupId, item.getId(), group.getVersion());
        return queries.item(groupId, item.getId());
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
    ParamItem updateItem(Long groupId, Long id, ParamItemRequest request, Long expectedRevision) {
        ParamGroup group = repository.requireGroup(groupId, true);
        TodoDimensionParameters.requireWritePermission(group.getCode());
        ParamItem item = repository.requireItem(groupId, id, true);
        revisions.check("param.item.update", expectedRevision, item.getEditRevision());
        writes.immutable(item, request);
        boolean slot = TodoDimensionParameters.SLOT_GROUP.equals(group.getCode());
        Long previousDictionary = slot ? TodoDimensionParameters.dictionaryId(item) : null;
        boolean bindingLocked = slot && TodoDimensionParameters.isBindingLocked(item);
        String previousType = item.getValue1();
        String previousBinding = item.getValue2();
        writes.copyWriteRequest(request, item);
        validator.values(group.getFieldConfig(), item);
        if (slot) {
            todoDimensions.updateSlot(item, previousDictionary, bindingLocked);
        }
        if (DocumentDimensions.SLOT_GROUP.equals(group.getCode())) {
            documentDimensions.updateSlot(item, previousType, previousBinding);
        }
        validateTradingMarket(group, item);
        writes.updated(item);
        EditRevisions.requireUpdated(items.edit(item));
        writes.touchGroup(group);
        log.info("参数明细已更新，requestId={} groupId={} itemId={} groupVersion={}",
                AuditParticipants.currentRequestId(), groupId, id, group.getVersion());
        return queries.item(groupId, id);
    }

    /**
     * 校验明细及当前引用关系，删除后同步递增所属分类版本。
     *
     * @param groupId 所属分类 ID
     * @param id      明细 ID
     * @throws BadRequestException 明细不存在、仍被使用或受固定结构保护
     */
    void deleteItem(Long groupId, Long id) {
        ParamGroup group = repository.requireGroup(groupId, true);
        TodoDimensionParameters.requireWritePermission(group.getCode());
        TodoDimensionParameters.requireMutableStructure(group.getCode());
        DocumentDimensions.requireMutableItems(group.getCode());
        repository.requireItem(groupId, id, true);
        documentDimensions.requireUnreferenced(group.getCode(), id);
        if (TRADING_MARKET.equals(group.getCode()) && items.hasCalendarDays(id)) {
            throw BadRequestException.localized("error.param.item.trading-calendar.in-use");
        }
        if ((TodoDimensionParameters.isDictionary(group.getCode()) || TRADING_MARKET.equals(group.getCode()))
                && items.hasTodoReferences(id)) {
            throw BadRequestException.localized("error.todo.dimension.option-in-use");
        }
        items.deleteById(id);
        writes.touchGroup(group);
        log.info("参数明细已删除，requestId={} groupId={} itemId={} groupVersion={}",
                AuditParticipants.currentRequestId(), groupId, id, group.getVersion());
    }

    private static void validateTradingMarket(ParamGroup group, ParamItem item) {
        if (!TRADING_MARKET.equals(group.getCode())) {
            return;
        }
        if (!TRADING_MARKET_CODE.matcher(item.getCode()).matches()) {
            throw BadRequestException.localized("error.param.item.trading-calendar.code");
        }
        String timeZone = item.getValue1();
        if (timeZone == null) {
            throw BadRequestException.localized("error.param.item.trading-calendar.time-zone");
        }
        try {
            ZoneId.of(timeZone);
        } catch (DateTimeException exception) {
            throw BadRequestException.localized("error.param.item.trading-calendar.time-zone");
        }
        if (item.getValue2() == null || !TRADING_MARKET_ICON.matcher(item.getValue2()).matches()) {
            throw BadRequestException.localized("error.param.item.trading-calendar.icon");
        }
    }

    private void defaults(JsonNode config, ParamItem item) {
        if (config == null || config.isNull()) {
            return;
        }
        fixedDefaults(config.path("fixedFields"), item);
        if (item.getExtra() == null || item.getExtra().isNull()) {
            item.setExtra(json.createObjectNode());
        }
        if (item.getExtra() instanceof ObjectNode extra) {
            for (JsonNode field : config.path("extraFields")) {
                String key = field.path("key").asString();
                if (!extra.has(key) && field.has(DEFAULT_VALUE)) {
                    extra.set(key, field.get(DEFAULT_VALUE));
                }
            }
        }
    }

    private void fixedDefaults(JsonNode fixed, ParamItem item) {
        BeanWrapperImpl bean = new BeanWrapperImpl(item);
        for (var field : fixed.properties()) {
            if (bean.getPropertyValue(field.getKey()) == null && field.getValue().has(DEFAULT_VALUE)) {
                JsonNode value = field.getValue().get(DEFAULT_VALUE);
                if (!value.isNull()) {
                    bean.setPropertyValue(field.getKey(), value.isString() ? value.asString() : value.toString());
                }
            }
        }
    }
}
