package me.lendev.flow.pms.service.impl;

import com.mybatisflex.spring.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.pms.domain.dto.LoginTokenDto;
import me.lendev.flow.pms.domain.dto.PersonDetailsDto;
import me.lendev.flow.pms.domain.dto.TemporaryPasswordDto;
import me.lendev.flow.pms.domain.dto.UserDetailDto;
import me.lendev.flow.pms.domain.dto.UserPageDto;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.request.AddUserRolesRequest;
import me.lendev.flow.pms.domain.request.ChangePasswordRequest;
import me.lendev.flow.pms.domain.request.LoginRequest;
import me.lendev.flow.pms.domain.request.RegisterUserRequest;
import me.lendev.flow.pms.domain.request.UpdateProfileRequest;
import me.lendev.flow.pms.domain.request.UpdateUserRequest;
import me.lendev.flow.pms.domain.request.UserPageRequest;
import me.lendev.flow.pms.mapper.UserMapper;
import me.lendev.flow.pms.service.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理账号凭据、会话、资料与角色关联，并协调用户的部门归属。
 *
 * @author lendev
 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements UserService {

    private final UserAuthentication userAuthentication;
    private final UserQueries userQueries;
    private final UserCredentials userCredentials;
    private final UserProfileCommands userProfileCommands;

    /**
     * 校验登录凭据，按照认证策略签发会话或进入二次验证。
     */
    @Override
    @Audited(AuditOperation.LOGIN)
    public LoginTokenDto login(LoginRequest request) {
        return userAuthentication.login(request);
    }

    /**
     * 验证二次认证凭据并完成登录。
     */
    @Override
    @Audited(AuditOperation.MFA_LOGIN)
    public LoginTokenDto completeMfaLogin(String ticket, String code) {
        return userAuthentication.completeMfaLogin(ticket, code);
    }

    /**
     * 按用户和当前角色查询账号详情。
     */
    @Override
    public UserDetailDto detail(Long userId, String roleCode) {
        return userQueries.detail(userId, roleCode);
    }

    /**
     * 读取人员名片所需的信息，调用方先完成查看授权。
     */
    @Override
    @Transactional(readOnly = true)
    public PersonDetailsDto personDetails(Long userId) {
        return userQueries.personDetails(userId);
    }

    /**
     * 复核账号与角色的启用状态后切换当前会话的角色。
     */
    @Override
    public LoginTokenDto switchRole(Long userId, String roleCode) {
        return userAuthentication.switchRole(userId, roleCode);
    }

    /**
     * 在同一事务内创建账号、资料及角色关联，返回初始凭据。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_CREATE)
    public TemporaryPasswordDto register(RegisterUserRequest request) {
        return userCredentials.register(request);
    }

    /**
     * 复核账号及当前角色后返回会话信息。
     */
    @Override
    public LoginTokenDto refreshToken() {
        return userAuthentication.refreshToken();
    }

    /**
     * 更新本地凭据，提交后注销已有会话。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_PASSWORD_CHANGE)
    public void changePassword(ChangePasswordRequest request) {
        userCredentials.changePassword(request);
    }

    /**
     * 分页查询账号并批量补齐角色信息。
     */
    @Override
    @Transactional(readOnly = true)
    public Page<UserPageDto> queryPage(UserPageRequest request) {
        return userQueries.queryPage(request);
    }

    /**
     * 删除账号并在事务提交后注销会话。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_DELETE)
    public void removeUser(Long id) {
        userCredentials.removeUser(id);
    }

    /**
     * 重置本地凭据并在提交后注销旧会话。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_PASSWORD_RESET)
    public TemporaryPasswordDto resetPassword(Long userId) {
        return userCredentials.resetPassword(userId);
    }

    /**
     * 校验角色后替换用户的角色关联。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_ROLE_REPLACE)
    public void addRoles(Long userId, AddUserRolesRequest request) {
        userProfileCommands.addRoles(userId, request);
    }

    /**
     * 更新当前用户的个人资料。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_PROFILE_UPDATE)
    public void updateProfile(Long id, UpdateProfileRequest request) {
        userProfileCommands.updateProfile(id, request);
    }

    /**
     * 更新账号，未提供角色集合或传入 null 时保留关联，空集合清空关联。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @Audited(AuditOperation.USER_UPDATE)
    public void updateById(Long id, UpdateUserRequest request) {
        userProfileCommands.updateById(id, request);
    }
}
