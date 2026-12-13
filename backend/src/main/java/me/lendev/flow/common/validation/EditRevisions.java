package me.lendev.flow.common.validation;

import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.EditRevisionConflictException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 参数及字段的行编辑版本校验。兼容期只允许旧客户端省略版本，已传版本始终校验。
 */
@Component
@Slf4j
public class EditRevisions {
    private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,19}");
    private final boolean required;

    public EditRevisions(@Value("${flow.edit-revision.required:false}") boolean required) {
        this.required = required;
    }

    /**
     * 从原始查询参数读取，避免类型转换将空值和缺省合并，或只取重复值中的第一项。
     */
    public static Long parse(String[] values) {
        if (values == null) return null;
        if (values.length != 1 || values[0] == null || !DECIMAL.matcher(values[0]).matches()) {
            throw BadRequestException.localized("error.edit-revision.invalid");
        }
        try {
            return Long.valueOf(values[0]);
        } catch (NumberFormatException overflow) {
            throw BadRequestException.localized("error.edit-revision.invalid");
        }
    }

    /**
     * 在资源权限校验及加锁读取后调用，禁止自动升级旧表单的版本。
     */
    public void check(String operation, Long expected, long current) {
        if (expected == null) {
            log.info("编辑请求未传版本，operation={} required={}", operation, required);
            if (required) throw BadRequestException.localized("error.edit-revision.required");
        } else if (expected != current) {
            log.info("编辑版本冲突，operation={}", operation);
            throw new EditRevisionConflictException();
        }
    }

    /**
     * 条件写入必须恰好命中已锁定的行。
     */
    public static void requireUpdated(int count) {
        if (count == 0) throw new EditRevisionConflictException();
        if (count != 1) throw new IllegalStateException("编辑版本更新命中多行");
    }
}
