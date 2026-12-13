package me.lendev.flow.pms.service.impl;

import static me.lendev.flow.common.validation.EnglishName.normalizeEnglishName;
import static me.lendev.flow.pms.service.impl.UserAccountChanges.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.text.CharSequenceUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.auth.AccountSession;
import me.lendev.flow.common.auth.LoginMethod;
import me.lendev.flow.common.auth.PasswordHashes;
import me.lendev.flow.common.auth.SessionRules;
import me.lendev.flow.common.auth.domain.DomainAccount;
import me.lendev.flow.common.auth.domain.DomainAuthenticator;
import me.lendev.flow.common.auth.rate.AuthRateLimiter;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.BizException;
import me.lendev.flow.common.response.BizResponseCode;
import me.lendev.flow.common.validation.PasswordPolicy;
import me.lendev.flow.pms.convert.ProfileConverter;
import me.lendev.flow.pms.convert.UserConverter;
import me.lendev.flow.pms.department.DepartmentRepository;
import me.lendev.flow.pms.department.DepartmentService;
import me.lendev.flow.pms.domain.dto.TemporaryPasswordDto;
import me.lendev.flow.pms.domain.entity.Profile;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.request.ChangePasswordRequest;
import me.lendev.flow.pms.domain.request.RegisterUserProfileRequest;
import me.lendev.flow.pms.domain.request.RegisterUserRequest;
import me.lendev.flow.pms.service.support.AssignmentValidator;
import me.lendev.flow.policy.AuthPolicyAccess;
import org.springframework.stereotype.Component;

/**
 * 注册、凭据变更和删除，关联写入及会话失效登记共享调用者事务。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class UserCredentials {
    private final AuthPolicyAccess policies;
    private final DomainAuthenticator domain;
    private final AuthRateLimiter rateLimiter;
    private final Clock clock;
    private final AssignmentValidator assignmentValidator;
    private final ProfileRepository profiles;
    private final DepartmentRepository departments;
    private final DepartmentService departmentService;
    private final UserConverter userConverter;
    private final ProfileConverter profileConverter;
    private final UserRepository users;
    private final UserRoleRepository assignments;
    private final UserAccountChanges changes;

    TemporaryPasswordDto register(RegisterUserRequest request) {
        var policy = policies.current();
        String password = request.getPassword();
        boolean temporary = password == null && !request.isBootstrap();
        if (temporary) {
            password = PasswordPolicy.generate(request.getUsername(), policy.password());
        }
        PasswordPolicy.validate(password, request.getUsername(), policy.password());
        Instant now = clock.instant();
        Instant expiresAt = temporary ? now.plusSeconds(policy.password().temporaryTtlSeconds()) : null;
        assignmentValidator.requireRoles(request.getRoleIds());
        // 对同名账号行加锁查询，防止并发注册产生重复用户名
        boolean exists = users.usernameExistsForUpdate(request.getUsername());
        if (exists) {
            throw new BizException(BizResponseCode.ERR_10001);
        }
        User user = userConverter.toUser(request);
        user.setNameCn(CharSequenceUtil.trimToNull(request.getNameCn()));
        user.setNameEn(normalizeEnglishName(request.getNameEn()));
        user.setDomainAccount(DomainAccount.validateOptional(request.getDomainAccount()));
        user.setMobile(normalizeMobile(request.getMobile()));
        user.setIdentityKey(UUID.randomUUID().toString());
        user.setPassword(PasswordHashes.encode(password));
        user.setPasswordChangedAt(temporary ? null : utc(now));
        user.setTemporaryPasswordExpiresAt(temporary ? utc(expiresAt) : null);
        user.setPasswordChangeRequired(temporary || request.isBootstrap() && policy.bootstrap().requirePasswordChange());
        users.insert(user);
        var memberships = request.getMemberships();
        if (memberships != null) {
            departmentService.applyMemberships(user.getId(), memberships.departmentIds(), memberships.primaryDepartmentId(), null);
        }

        Profile profile = profileConverter.toProfile(
                Optional.ofNullable(request.getProfile()).orElse(new RegisterUserProfileRequest()));
        profile.setUserId(user.getId());
        assignments.insert(user.getId(), request.getRoleIds());
        profiles.insert(profile);
        log.info("用户账号已写入，requestId={} userId={} temporaryPasswordIssued={} bootstrap={}",
                AuditParticipants.currentRequestId(), user.getId(), temporary, request.isBootstrap());
        return temporary ? new TemporaryPasswordDto(password, expiresAt) : null;
    }

    void changePassword(ChangePasswordRequest request) {
        long userId = StpUtil.getLoginIdAsLong();
        User user = users.findById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnable())) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        AccountSession.check(user);
        if (SessionRules.currentLoginMethod() == LoginMethod.DOMAIN) {
            throw BizException.localized(BizResponseCode.ERR_11006, "error.password.domain-managed");
        }
        var policy = policies.current().password();
        rateLimiter.checkPasswordChange(userId);
        var now = clock.instant();
        if (user.getTemporaryPasswordExpiresAt() != null
                && !now.isBefore(user.getTemporaryPasswordExpiresAt().toInstant(ZoneOffset.UTC))) {
            throw NotLoginException.newInstance(StpUtil.getLoginType(), NotLoginException.INVALID_TOKEN,
                    "临时密码已过期", StpUtil.getTokenValue());
        }
        if (!PasswordHashes.matches(request.getOldPassword(), user.getPassword())) {
            throw new BizException(BizResponseCode.ERR_10004);
        }
        PasswordPolicy.validate(request.getNewPassword(), user.getUsername(), policy);
        if (policy.rejectCurrent() && PasswordHashes.matches(request.getNewPassword(), user.getPassword())) {
            throw BadRequestException.localized("validation.password.same");
        }
        // 以 identityKey 作为乐观锁条件更新：若校验旧密码后凭据已被其他请求轮换，
        // 此更新影响 0 行，说明当前登录态已失效，强制重新登录而不是覆盖他人修改。
        boolean changed = users.changePasswordIfCurrent(userId, user.getIdentityKey(), UUID.randomUUID().toString(),
                PasswordHashes.encode(request.getNewPassword()), utc(now));
        if (!changed) {
            throw NotLoginException.newInstance(StpUtil.getLoginType(), NotLoginException.INVALID_TOKEN,
                    "登录凭证已失效，请重新登录", StpUtil.getTokenValue());
        }
        changes.revokeSessions(userId);
        log.info("用户密码已更新并安排注销现有会话，requestId={} userId={}",
                AuditParticipants.currentRequestId(), userId);
    }

    void removeUser(Long id) {
        if (id == 1) {
            throw BizException.localized(BizResponseCode.ERR_11006, "error.user.delete.root");
        }
        profiles.deleteByUserId(id);
        assignments.clear(id);
        departments.clearMemberships(id);
        departments.clearLeadership(id);
        users.deleteById(id);
        changes.revokeSessions(id);
        log.info("用户及其角色和部门关联已删除，requestId={} userId={}",
                AuditParticipants.currentRequestId(), id);
    }

    TemporaryPasswordDto resetPassword(Long userId) {
        User user = users.lockById(userId);
        if (user == null) {
            throw BadRequestException.localized("error.assignment.user.missing");
        }
        var policy = policies.current().password();
        String password = PasswordPolicy.generate(user.getUsername(), policy);
        Instant expiresAt = clock.instant().plusSeconds(policy.temporaryTtlSeconds());
        users.resetPassword(userId, UUID.randomUUID().toString(), PasswordHashes.encode(password), utc(expiresAt));
        changes.revokeSessions(userId);
        log.info("用户临时密码已重置并安排注销现有会话，requestId={} userId={} expiresAt={}",
                AuditParticipants.currentRequestId(), userId, expiresAt);
        return new TemporaryPasswordDto(password, expiresAt);
    }
}
