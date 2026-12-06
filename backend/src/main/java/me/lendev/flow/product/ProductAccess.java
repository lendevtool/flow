package me.lendev.flow.product;

import cn.dev33.satoken.stp.StpUtil;

import java.util.List;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.auth.RoleType;
import me.lendev.flow.pms.domain.entity.Role;
import me.lendev.flow.pms.service.PermissionService;
import me.lendev.flow.pms.service.RoleService;
import org.springframework.stereotype.Component;

/**
 * 商品中心的功能权限与流程办理角色校验。
 *
 * <p>功能权限通过权限码判定，创建商品额外要求查看权限；超级管理员跳过权限码校验。
 * 流程办理角色用于判断用户能否发起或办理某个运维节点。
 */
@Component
@RequiredArgsConstructor
class ProductAccess {

    /**
     * 查看商品中心及商品详情的权限码。
     */
    static final String VIEW = "ProductCenter";
    /**
     * 创建商品的权限码，持有者同时须具备 {@link #VIEW}。
     */
    static final String CREATE = "ProductCenterCreate";
    /**
     * 管理商品业务节点配置的权限码。
     */
    static final String MANAGE = "ProductCenterManage";

    private final RoleService roles;
    private final PermissionService permissions;

    /**
     * 校验当前登录用户是否具备指定功能权限。
     *
     * @param action 功能权限码，取值见 {@link #VIEW}、{@link #CREATE}、{@link #MANAGE}
     * @return 当前登录用户 ID
     * @throws cn.dev33.satoken.exception.NotLoginException      未登录
     * @throws cn.dev33.satoken.exception.NotPermissionException 权限不足
     */
    static int permit(String action) {
        StpUtil.checkLogin();
        if (!StpUtil.hasRole(RoleType.SUPER_ADMIN)) {
            StpUtil.checkPermission(action);
            if (CREATE.equals(action)) StpUtil.checkPermission(VIEW);
        }
        return StpUtil.getLoginIdAsInt();
    }

    /**
     * 判断用户是否具备指定功能权限，供非 HTTP 入口（如流程引擎回调）使用。
     *
     * @param user       用户 ID
     * @param permission 功能权限码
     * @return 用户为超级管理员或任一启用角色持有该权限时返回 {@code true}
     */
    boolean has(int user, String permission) {
        return enabledRoles(user).stream().anyMatch(role -> RoleType.SUPER_ADMIN.equals(role.getCode())
                || permissions.findByRoleId(role.getId()).stream().anyMatch(item ->
                Boolean.TRUE.equals(item.getEnable()) && permission.equals(item.getCode())));
    }

    /**
     * 判断用户是否持有指定角色，用于流程步骤的办理资格判定。
     *
     * @param user     用户 ID
     * @param roleCode 角色编码
     * @return 用户任一启用角色的编码与 {@code roleCode} 相同时返回 {@code true}
     */
    boolean hasRole(int user, String roleCode) {
        return enabledRoles(user).stream().anyMatch(role -> roleCode.equals(role.getCode()));
    }

    private List<Role> enabledRoles(int user) {
        return roles.findRolesByUserId((long) user).stream().filter(role -> Boolean.TRUE.equals(role.getEnable())).toList();
    }
}
