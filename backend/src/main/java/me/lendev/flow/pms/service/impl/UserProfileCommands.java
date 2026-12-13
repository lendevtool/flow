package me.lendev.flow.pms.service.impl;

import static me.lendev.flow.common.validation.EnglishName.normalizeEnglishName;
import static me.lendev.flow.pms.service.impl.UserAccountChanges.*;

import java.util.Objects;
import java.util.UUID;

import cn.hutool.core.text.CharSequenceUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.auth.domain.DomainAccount;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.pms.convert.ProfileConverter;
import me.lendev.flow.pms.department.DepartmentRepository;
import me.lendev.flow.pms.department.DepartmentService;
import me.lendev.flow.pms.domain.entity.Profile;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.request.AddUserRolesRequest;
import me.lendev.flow.pms.domain.request.UpdateProfileRequest;
import me.lendev.flow.pms.domain.request.UpdateUserRequest;
import me.lendev.flow.pms.service.impl.UserRepository.AccountPatch;
import me.lendev.flow.pms.service.impl.UserRepository.TextChange;
import org.springframework.stereotype.Component;

/**
 * 按提交字段更新个人资料、角色和部门，保留未提交的关联。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class UserProfileCommands {
    private final ProfileRepository profiles;
    private final DepartmentRepository departments;
    private final DepartmentService departmentService;
    private final ProfileConverter profileConverter;
    private final UserRepository users;
    private final UserRoleRepository assignments;
    private final UserAccountChanges changes;

    void addRoles(Long userId, AddUserRolesRequest request) {
        assignments.replaceRoles(userId, request.getRoleIds());
    }

    void updateProfile(Long id, UpdateProfileRequest request) {
        Profile profile = profileConverter.toProfile(request);
        Profile existing = profiles.lockByUserId(id);
        if (existing == null) {
            throw BadRequestException.localized("error.profile.missing");
        }
        profile.setId(existing.getId());
        profiles.updateProvidedFields(profile);
    }

    void updateById(Long id, UpdateUserRequest request) {
        User user = users.lockById(id);
        if (user == null) {
            throw BadRequestException.localized("error.user.missing");
        }
        var memberships = request.getMemberships();
        if (memberships != null) {
            departmentService.applyMemberships(id, memberships.departmentIds(), memberships.primaryDepartmentId(),
                    memberships.expectedVersion());
        }
        String domainAccount = request.getDomainAccount() == null ? user.getDomainAccount()
                : DomainAccount.validateOptional(request.getDomainAccount());
        boolean domainChanged = !Objects.equals(domainAccount, user.getDomainAccount());
        if (request.getRoleIds() != null) {
            assignments.replaceRoles(id, request.getRoleIds());
        }
        Boolean enable = request.getEnable();
        if (Boolean.FALSE.equals(enable)) {
            departments.clearLeadership(id);
        }
        boolean revoke = domainChanged || Boolean.FALSE.equals(enable);
        users.updateAccount(id, new AccountPatch(
                request.getNameCn() == null ? null : new TextChange(CharSequenceUtil.trimToNull(request.getNameCn())),
                request.getNameEn() == null ? null : new TextChange(normalizeEnglishName(request.getNameEn())),
                domainChanged ? new TextChange(domainAccount) : null,
                request.getMobile() == null ? null : new TextChange(normalizeMobile(request.getMobile())),
                enable, revoke ? UUID.randomUUID().toString() : null));
        if (revoke) {
            changes.revokeSessions(id);
        }
        log.info("用户更新处理结束，requestId={} userId={} enableRequested={} domainChanged={} membershipsProvided={} rolesProvided={} sessionRevocationScheduled={}",
                AuditParticipants.currentRequestId(), id, enable, domainChanged, memberships != null,
                request.getRoleIds() != null, revoke);
    }
}
