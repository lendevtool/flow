package me.lendev.flow.param.mapper;

import com.mybatisflex.core.BaseMapper;

import java.time.LocalDateTime;
import java.util.Map;

import me.lendev.flow.param.domain.ParamGroup;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 参数分类 Mapper，继承 MyBatis-Flex 通用 CRUD 能力。
 */
public interface ParamGroupMapper extends BaseMapper<ParamGroup> {

    /**
     * 同一次写入推进本行编辑版本和选项缓存版本，允许清除备注和字段配置。
     */
    @Update("""
        UPDATE sys_param_group
        SET name = #{name},
            nameEn = #{nameEn},
            enable = #{enable},
            sort = #{sort},
            remark = #{remark},
            fieldConfig = #{fieldConfig,typeHandler=me.lendev.flow.param.support.ParamJsonTypeHandler},
            updatedBy = #{updatedBy},
            updatedAt = #{updatedAt},
            version = version + 1,
            editRevision = editRevision + 1
        WHERE id = #{id}
            AND editRevision = #{editRevision}
        """)
    int edit(ParamGroup row);

    /**
     * 明细变化仅使缓存失效，不能推进或覆盖分类自身的编辑版本。
     */
    @Update("""
        UPDATE sys_param_group
        SET version = version + 1,
            updatedBy = #{updatedBy},
            updatedAt = #{updatedAt}
        WHERE id = #{id}
        """)
    int touch(ParamGroup group);

    /**
     * 批量更新已锁定分类的序号和更新人信息。
     */
    @Update("<script>UPDATE sys_param_group " + ParamSortSql.SET_ORDER)
    void updateSort(@Param("positions") Map<Long, Integer> positions, @Param("actor") long actor,
                    @Param("now") LocalDateTime now);
}

