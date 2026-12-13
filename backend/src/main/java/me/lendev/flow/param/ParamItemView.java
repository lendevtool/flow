package me.lendev.flow.param;

import java.time.LocalDateTime;

import me.lendev.flow.param.domain.ParamItem;
import tools.jackson.databind.JsonNode;

/**
 * 员工管理端的参数明细视图，独立于持久化映射与开放目录。
 *
 * @param id            主键
 * @param editRevision  编辑版本，用于提交更新时的冲突检查
 * @param code          业务编码
 * @param name          中文名称
 * @param nameEn        英文名称，可为空
 * @param enable        是否启用
 * @param sort          排序值
 * @param remark        备注
 * @param createdBy     创建人 ID
 * @param createdAt     创建时间
 * @param updatedBy     最后更新人 ID
 * @param updatedAt     最后更新时间
 * @param createdByName 创建人显示名
 * @param updatedByName 最后更新人显示名
 * @param groupId       所属分类 ID
 * @param value1        分类配置的第 1 个明细字段值，可为空
 * @param value2        分类配置的第 2 个明细字段值，可为空
 * @param value3        分类配置的第 3 个明细字段值，可为空
 * @param value4        分类配置的第 4 个明细字段值，可为空
 * @param value5        分类配置的第 5 个明细字段值，可为空
 * @param value6        分类配置的第 6 个明细字段值，可为空
 * @param value7        分类配置的第 7 个明细字段值，可为空
 * @param value8        分类配置的第 8 个明细字段值，可为空
 * @param value9        分类配置的第 9 个明细字段值，可为空
 * @param extra         扩展字段，可为空
 */
public record ParamItemView(
        Long id, Long editRevision, String code, String name, String nameEn, Boolean enable, Integer sort,
        String remark, Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt,
        String createdByName, String updatedByName, Long groupId, String value1, String value2,
        String value3, String value4, String value5, String value6, String value7, String value8,
        String value9, JsonNode extra) {
    static ParamItemView from(ParamItem row) {
        return new ParamItemView(
                row.getId(), row.getEditRevision(), row.getCode(), row.getName(), row.getNameEn(),
                row.getEnable(), row.getSort(), row.getRemark(), row.getCreatedBy(), row.getCreatedAt(),
                row.getUpdatedBy(), row.getUpdatedAt(), row.getCreatedByName(), row.getUpdatedByName(),
                row.getGroupId(), row.getValue1(), row.getValue2(), row.getValue3(), row.getValue4(),
                row.getValue5(), row.getValue6(), row.getValue7(), row.getValue8(), row.getValue9(),
                row.getExtra());
    }
}
