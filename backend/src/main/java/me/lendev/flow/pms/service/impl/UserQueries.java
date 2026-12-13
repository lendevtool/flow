package me.lendev.flow.pms.service.impl;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.auth.SessionRules;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.exception.BizException;
import me.lendev.flow.common.response.BizResponseCode;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.pms.convert.ProfileConverter;
import me.lendev.flow.pms.convert.RoleConverter;
import me.lendev.flow.pms.convert.UserConverter;
import me.lendev.flow.pms.department.DepartmentRepository;
import me.lendev.flow.pms.domain.dto.PersonDetailsDto;
import me.lendev.flow.pms.domain.dto.ProfileDto;
import me.lendev.flow.pms.domain.dto.RoleDto;
import me.lendev.flow.pms.domain.dto.UserDetailDto;
import me.lendev.flow.pms.domain.dto.UserPageDto;
import me.lendev.flow.pms.domain.entity.Profile;
import me.lendev.flow.pms.domain.entity.Role;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.entity.UserRole;
import me.lendev.flow.pms.domain.request.UserPageRequest;
import me.lendev.flow.pms.service.RoleService;
import org.springframework.stereotype.Component;

/**
 * 读取个人资料和管理端用户列表，按页批量加载角色与部门。
 */
@Component
@RequiredArgsConstructor
class UserQueries {
    private final RoleService roleService;
    private final ProfileRepository profiles;
    private final DepartmentRepository departments;
    private final UserConverter userConverter;
    private final ProfileConverter profileConverter;
    private final RoleConverter roleConverter;
    private final UserRepository users;
    private final UserRoleRepository assignments;

    UserDetailDto detail(Long userId, String roleCode) {
        User user = users.findById(userId);
        if (user == null) {
            throw new BizException(BizResponseCode.ERR_10002);
        }
        UserDetailDto userDetailDto = userConverter.toUserDetailDto(user);
        userDetailDto.setLoginMethod(SessionRules.currentLoginMethod());
        Profile profile = profiles.findByUserId(userId);
        ProfileDto profileDto = profileConverter.toProfileDto(profile);
        List<RoleDto> roleDtoList = roleService.findRolesByUserId(userId)
                .stream()
                .filter(role -> Boolean.TRUE.equals(role.getEnable()))
                .map(roleConverter::toRoleDto)
                .toList();
        if (roleDtoList.isEmpty()) {
            throw new BizException(BizResponseCode.ERR_11005);
        }
        userDetailDto.setProfile(profileDto);
        userDetailDto.setAppearance(profileConverter.toAppearance(profile));
        userDetailDto.setRoles(roleDtoList);
        for (RoleDto roleDto : roleDtoList) {
            if (roleDto.getCode().equals(roleCode)) {
                userDetailDto.setCurrentRole(roleDto);
                break;
            }
        }
        return userDetailDto;
    }

    /**
     * 读取人员名片所需的信息，调用方先完成查看授权。
     */
    PersonDetailsDto personDetails(Long userId) {
        User user = users.findById(userId);
        if (user == null) {
            throw BadRequestException.localized("error.user.missing");
        }
        Profile profile = profiles.findByUserId(userId);
        var roles = roleService.findRolesByUserId(userId).stream().map(roleConverter::toRoleDto).toList();
        var memberships = departments.memberships(List.of(userId)).getOrDefault(userId, List.of());
        return new PersonDetailsDto(user.getId(), user.getUsername(), user.getNameCn(), user.getNameEn(),
                profile == null ? null : profile.getEmail(), user.getDepartmentId(), memberships, roles);
    }

    Page<UserPageDto> queryPage(UserPageRequest request) {
        var page = users.pageDetail(request);
        List<Long> userIds = page.getPageData().stream().map(UserPageDto::getId).toList();
        if (!userIds.isEmpty()) {
            List<UserRole> relations = assignments.relations(userIds);
            List<Long> roleIds = relations.stream().map(UserRole::getRoleId).distinct().toList();
            Map<Long, Role> rolesById = roleIds.isEmpty() ? Map.of()
                    : assignments.rolesByIds(roleIds).stream()
                    .collect(Collectors.toMap(Role::getId, Function.identity()));
            Map<Long, List<RoleDto>> rolesByUser = relations.stream()
                    .filter(relation -> rolesById.containsKey(relation.getRoleId()))
                    .collect(Collectors.groupingBy(UserRole::getUserId,
                            Collectors.mapping(relation -> roleConverter.toRoleDto(rolesById.get(relation.getRoleId())),
                                    Collectors.toList())));
            var memberships = departments.memberships(userIds);
            page.getPageData().forEach(dto -> {
                dto.setRoles(rolesByUser.getOrDefault(dto.getId(), List.of()));
                dto.setDepartments(memberships.getOrDefault(dto.getId(), List.of()));
            });
        }
        return page;
    }
}
