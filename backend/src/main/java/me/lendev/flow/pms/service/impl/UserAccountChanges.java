package me.lendev.flow.pms.service.impl;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.regex.Pattern;

import cn.dev33.satoken.stp.StpUtil;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.AuditPostCommit;
import me.lendev.flow.audit.model.AuditObject;
import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.stereotype.Component;

/**
 * 账号字段规范化与提交后注销，正常回滚不影响已有会话。
 */
@Component
@RequiredArgsConstructor
class UserAccountChanges {
    private final AuditPostCommit postCommit;

    private static final Pattern MOBILE = Pattern.compile("\\+?\\d{7,15}");

    static String normalizeMobile(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String number = value.strip();
        if (!MOBILE.matcher(number).matches()) {
            throw BadRequestException.localized("error.user.mobile.invalid");
        }
        return number;
    }

    /**
     * 强制注销用户的全部会话。 通过 {@code postCommit} 延迟到事务提交后执行：若事务回滚，用户会话不应被误清除。
     */
    void revokeSessions(Long userId) {
        postCommit.run(AuditOperation.USER_SESSION_REVOKE,
                List.of(new AuditObject("USER", userId.toString(), null, userId.toString(), null, null)),
                () -> {
                    StpUtil.logout(userId);
                    return null;
                });
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
