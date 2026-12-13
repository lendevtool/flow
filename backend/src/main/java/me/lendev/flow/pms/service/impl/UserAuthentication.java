package me.lendev.flow.pms.service.impl;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.text.CharSequenceUtil;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.auth.LoginMethod;
import me.lendev.flow.common.auth.PasswordHashes;
import me.lendev.flow.common.auth.SaTokenConfigure;
import me.lendev.flow.common.auth.SessionRules;
import me.lendev.flow.common.auth.domain.DomainAccount;
import me.lendev.flow.common.auth.domain.DomainAuthenticator;
import me.lendev.flow.common.auth.mfa.MfaService;
import me.lendev.flow.common.auth.rate.AuthRateLimiter;
import me.lendev.flow.common.exception.BizException;
import me.lendev.flow.common.response.BizResponseCode;
import me.lendev.flow.pms.domain.dto.LoginTokenDto;
import me.lendev.flow.pms.domain.entity.Role;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.request.LoginRequest;
import me.lendev.flow.pms.service.CaptchaService;
import me.lendev.flow.pms.service.RoleService;
import me.lendev.flow.policy.AuthPolicy;
import me.lendev.flow.policy.AuthPolicyAccess;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 登录、多因素认证及会话签发。沿用原有短事务和角色校验。
 */
@Component
@RequiredArgsConstructor
class UserAuthentication {
    private final AuthPolicyAccess policies;
    private final MfaService mfa;
    private final DomainAuthenticator domain;
    private final AuthRateLimiter rateLimiter;
    private final SessionRules sessions;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final RoleService roleService;
    private final CaptchaService captchaService;
    private final UserRepository users;

    LoginTokenDto login(LoginRequest request) {
        var policy = policies.current();
        LoginMethod method = request.getLoginMethod();
        boolean domainLogin = method == LoginMethod.DOMAIN;
        String account = domainLogin ? DomainAccount.normalize(request.getUsername()) : request.getUsername();
        rateLimiter.checkLogin(request.getRemoteAddress(), account == null ? request.getUsername() : account);
        // 先消费验证码，再查询账号和校验密码。
        if (policy.captcha().required() && (CharSequenceUtil.isBlank(request.getCaptchaKey())
                || !captchaService.verify(request.getCaptchaKey(), request.getCaptcha()))) {
            throw new BizException(BizResponseCode.ERR_10003);
        }
        if (domainLogin ? !policy.login().domainEnabled() : !policy.login().localEnabled()) {
            throw BizException.localized(BizResponseCode.ERR_10002, "error.login.method-disabled");
        }
        if (account == null) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        User user = authenticate(request, domainLogin, account);
        if (!domainLogin && user.getTemporaryPasswordExpiresAt() != null
                && !clock.instant().isBefore(user.getTemporaryPasswordExpiresAt().toInstant(ZoneOffset.UTC))) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        var challenge = mfa.beginLogin(user, method, policy);
        if (challenge != null) {
            var result = new LoginTokenDto();
            result.setMfaChallenge(challenge);
            return result;
        }
        return issueLogin(user, policy, method, null);
    }

    LoginTokenDto completeMfaLogin(String ticket, String code) {
        var verified = mfa.verifyLogin(ticket, code);
        var result = issueLogin(verified.user(), policies.current(), verified.method(), verified.proof());
        result.setRecoveryCodes(verified.recoveryCodes());
        return result;
    }

    LoginTokenDto switchRole(Long userId, String roleCode) {
        User user = users.findById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnable())) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        List<Role> roles = roleService.findRolesByUserId(userId).stream()
                .filter(role -> Boolean.TRUE.equals(role.getEnable())).toList();
        Role currentRole = null;
        for (Role role : roles) {
            if (roleCode.equals(role.getCode())) {
                currentRole = role;
            }
        }
        if (currentRole == null) {
            throw new BizException(BizResponseCode.ERR_11005);
        }
        StpUtil.getTokenSession().set(SaTokenConfigure.CURRENT_ROLE_KEY, currentRole.getCode());
        return currentToken();
    }

    LoginTokenDto refreshToken() {
        long userId = StpUtil.getLoginIdAsLong();
        String currentRole = SaTokenConfigure.currentRole();
        User user = users.findById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnable())) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        List<Role> roles = roleService.findRolesByUserId(userId).stream()
                .filter(role -> Boolean.TRUE.equals(role.getEnable())).toList();
        if (CharSequenceUtil.isNotBlank(currentRole)
                && roles.stream().noneMatch(role -> currentRole.equals(role.getCode()))) {
            throw new BizException(BizResponseCode.ERR_11005);
        }
        return currentToken();
    }

    private User authenticate(LoginRequest request, boolean domainLogin, String account) {
        User user = users.findByAccount(account, domainLogin);
        boolean enabled = user != null && Boolean.TRUE.equals(user.getEnable());
        boolean passwordMatches;
        if (domainLogin) {
            passwordMatches = enabled && domain.authenticate(account, request.getPassword());
        } else {
            passwordMatches = PasswordHashes.matches(request.getPassword(), user == null ? null : user.getPassword());
        }
        if (!enabled || !passwordMatches) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        return user;
    }

    private LoginTokenDto issueLogin(User user, AuthPolicy policy, LoginMethod method, MfaService.Proof mfaProof) {
        List<Role> roles = roleService.findRolesByUserId(user.getId()).stream()
                .filter(role -> Boolean.TRUE.equals(role.getEnable())).toList();
        String role = roles.isEmpty() ? "" : roles.getFirst().getCode();
        if (policy.session().allowConcurrent()) {
            return generateToken(user, role, policy, method, mfaProof);
        }
        // 单会话策略下，串行化同一账号的签发和顶替。
        return transaction.execute(status -> {
            var current = users.lockById(user.getId());
            if (current == null || !Boolean.TRUE.equals(current.getEnable())
                    || !user.getIdentityKey().equals(current.getIdentityKey())) {
                throw new BizException(BizResponseCode.ERR_10002);
            }
            return generateToken(current, role, policy, method, mfaProof);
        });
    }

    private LoginTokenDto generateToken(User user, String currentRoleCode, AuthPolicy policy, LoginMethod method, MfaService.Proof mfaProof) {
        boolean restricted = sessions.start(user, currentRoleCode, policy, method, mfaProof);
        var token = currentToken();
        token.setPasswordChangeRequired(restricted);
        return token;
    }

    private LoginTokenDto currentToken() {
        LoginTokenDto dto = new LoginTokenDto();
        dto.setAccessToken(StpUtil.getTokenValue());
        return dto;
    }
}
