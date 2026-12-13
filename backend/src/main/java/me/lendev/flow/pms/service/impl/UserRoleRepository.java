package me.lendev.flow.pms.service.impl;

import static me.lendev.flow.pms.domain.entity.table.UserRoleTableDef.USER_ROLE;

import java.util.List;

import cn.hutool.core.collection.CollUtil;
import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.pms.domain.entity.Role;
import me.lendev.flow.pms.domain.entity.UserRole;
import me.lendev.flow.pms.mapper.RoleMapper;
import me.lendev.flow.pms.service.UserRoleService;
import me.lendev.flow.pms.service.support.AssignmentValidator;
import org.springframework.stereotype.Component;

/**
 * 用户角色关联批量读取和替换。写操作加入账号入口事务。
 */
@Component
@RequiredArgsConstructor
class UserRoleRepository {
    private final AssignmentValidator assignmentValidator;
    private final UserRoleService userRoleService;
    private final RoleMapper roles;

    List<Role> rolesByIds(List<Long> ids) {
        return roles.selectListByIds(ids);
    }

    List<UserRole> relations(List<Long> userIds) {
        return userRoleService.queryChain().and(USER_ROLE.USER_ID.in(userIds)).list();
    }

    void clear(Long userId) {
        userRoleService.remove(QueryWrapper.create().and(USER_ROLE.USER_ID.eq(userId, true)));
    }

    void insert(Long userId, List<Long> roleIds) {
        if (CollUtil.isEmpty(roleIds)) return;
        var rows = roleIds.stream().distinct().map(roleId -> {
            var link = new UserRole();
            link.setUserId(userId);
            link.setRoleId(roleId);
            return link;
        }).toList();
        userRoleService.saveBatch(rows);
    }

    /**
     * 整体替换用户的角色分配；须运行在两个公开入口（addRoles/updateById）已开启的事务内。
     */
    void replaceRoles(Long userId, List<Long> roleIds) {
        assignmentValidator.requireUsers(List.of(userId));
        assignmentValidator.requireRoles(roleIds);
        if (roleIds == null) {
            throw BadRequestException.localized("error.assignment.roles.empty");
        }
        clear(userId);
        insert(userId, roleIds);
    }
}
