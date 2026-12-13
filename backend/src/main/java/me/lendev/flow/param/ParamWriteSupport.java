package me.lendev.flow.param;

import static me.lendev.flow.common.validation.EnglishName.normalizeEnglishName;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.validation.EditRevisions;
import me.lendev.flow.param.domain.ParamGroup;
import me.lendev.flow.param.domain.ParamRecord;
import me.lendev.flow.param.mapper.ParamGroupMapper;
import me.lendev.flow.param.request.ParamWriteRequest;
import me.lendev.flow.param.support.ParamLookupCache;
import org.springframework.beans.BeanUtils;

/**
 * 维护写入身份、字段复制和缓存版本。参数时间保留系统本地时区。
 */
@RequiredArgsConstructor
class ParamWriteSupport {
    private final ParamGroupMapper groups;
    private final Clock clock;

    void copyWriteRequest(ParamWriteRequest request, ParamRecord row) {
        BeanUtils.copyProperties(request, row, "nameEn", "editRevision");
        if (request.getNameEn() != null) {
            row.setNameEn(normalizeEnglishName(request.getNameEn()));
        }
    }

    void immutable(ParamRecord row, ParamWriteRequest request) {
        if (!row.getCode().equals(request.getCode())) {
            throw BadRequestException.localized("error.param.code.immutable");
        }
    }

    void created(ParamRecord row) {
        row.setEditRevision(0L);
        updated(row);
        row.setCreatedBy(row.getUpdatedBy());
        row.setCreatedAt(row.getUpdatedAt());
    }

    void updated(ParamRecord row) {
        row.setUpdatedBy(StpUtil.getLoginIdAsLong());
        row.setUpdatedAt(LocalDateTime.now(clock));
    }

    /**
     * 在写入事务内递增分类版本，使 {@link ParamLookupCache} 的后续查询切换到新键。
     */
    void touchGroup(ParamGroup group) {
        group.setVersion(group.getVersion() + 1);
        updated(group);
        EditRevisions.requireUpdated(groups.touch(group));
    }
}
