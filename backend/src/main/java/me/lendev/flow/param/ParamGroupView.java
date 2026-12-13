package me.lendev.flow.param;

import java.time.LocalDateTime;

import me.lendev.flow.param.domain.ParamGroup;
import tools.jackson.databind.JsonNode;

/**
 * 员工管理端的参数分类视图，独立于持久化映射与开放目录。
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
 * @param version       选项缓存版本，与编辑版本独立
 * @param fieldConfig   明细字段配置
 */
public record ParamGroupView(
        Long id, Long editRevision, String code, String name, String nameEn, Boolean enable, Integer sort,
        String remark, Long createdBy, LocalDateTime createdAt, Long updatedBy, LocalDateTime updatedAt,
        String createdByName, String updatedByName, Long version, JsonNode fieldConfig) {
    static ParamGroupView from(ParamGroup row) {
        return new ParamGroupView(
                row.getId(), row.getEditRevision(), row.getCode(), row.getName(), row.getNameEn(),
                row.getEnable(), row.getSort(), row.getRemark(), row.getCreatedBy(), row.getCreatedAt(),
                row.getUpdatedBy(), row.getUpdatedAt(), row.getCreatedByName(), row.getUpdatedByName(),
                row.getVersion(), row.getFieldConfig());
    }
}
