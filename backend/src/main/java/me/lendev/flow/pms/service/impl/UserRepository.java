package me.lendev.flow.pms.service.impl;

import static me.lendev.flow.pms.domain.entity.table.UserTableDef.USER;

import java.time.LocalDateTime;

import com.mybatisflex.core.query.QueryWrapper;
import com.mybatisflex.core.update.UpdateChain;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.pms.domain.dto.UserPageDto;
import me.lendev.flow.pms.domain.entity.User;
import me.lendev.flow.pms.domain.request.UserPageRequest;
import me.lendev.flow.pms.mapper.UserMapper;
import org.springframework.stereotype.Repository;

/**
 * 账号查询和条件写入。锁由调用方事务持有，凭据及可清空字段均由应用层准备。
 */
@Repository
@RequiredArgsConstructor
class UserRepository {
    private static final AccountPatch EMPTY = new AccountPatch(null, null, null, null, null, null);
    private final UserMapper mapper;

    User findById(Long id) {
        return mapper.selectOneById(id);
    }

    User findByAccount(String account, boolean domainLogin) {
        return mapper.selectOneByCondition((domainLogin ? USER.DOMAIN_ACCOUNT : USER.USERNAME).eq(account, true));
    }

    User lockById(Long id) {
        return mapper.selectOneByQuery(QueryWrapper.create().where(USER.ID.eq(id, true)).forUpdate());
    }

    boolean usernameExistsForUpdate(String username) {
        return mapper.selectOneByQuery(QueryWrapper.create().where(USER.USERNAME.eq(username, true)).forUpdate()) != null;
    }

    Page<UserPageDto> pageDetail(UserPageRequest request) {
        return Page.convert(mapper.pageDetail(request.toPage(), request));
    }

    void insert(User user) {
        mapper.insertSelective(user);
    }

    void deleteById(Long id) {
        mapper.deleteById(id);
    }

    /**
     * 仅在账号仍启用且身份标识未轮换时写入，返回 false 表示登录凭据已失效。
     */
    boolean changePasswordIfCurrent(long userId, String previousKey, String newKey, String hash, LocalDateTime changedAt) {
        return UpdateChain.of(mapper).set(USER.IDENTITY_KEY, newKey)
                .set(USER.PASSWORD, hash)
                .set(USER.PASSWORD_CHANGED_AT, changedAt)
                .set(USER.TEMPORARY_PASSWORD_EXPIRES_AT, (Object) null)
                .set(USER.PASSWORD_CHANGE_REQUIRED, false)
                .and(USER.ID.eq(userId, true))
                .and(USER.IDENTITY_KEY.eq(previousKey, true))
                .and(USER.ENABLE.eq(true, true)).update();
    }

    /**
     * 调用方已锁定账号，设置临时密码并清除正式改密时间。
     */
    void resetPassword(Long userId, String newKey, String hash, LocalDateTime expiresAt) {
        UpdateChain.of(mapper).and(USER.ID.eq(userId, true))
                .set(USER.IDENTITY_KEY, newKey)
                .set(USER.PASSWORD, hash)
                .set(USER.PASSWORD_CHANGED_AT, (Object) null)
                .set(USER.TEMPORARY_PASSWORD_EXPIRES_AT, expiresAt)
                .set(USER.PASSWORD_CHANGE_REQUIRED, true)
                .update();
    }

    /**
     * 补丁中未提供的字段用 null 表示，提供了字段但 value 为 null 时显式清空。
     */
    record TextChange(String value) {
    }

    record AccountPatch(TextChange nameCn, TextChange nameEn, TextChange domainAccount, TextChange mobile,
                        Boolean enable, String identityKey) {
    }

    /**
     * 仅更新本次编辑涉及的列，纯角色或部门调整不重写账号。
     */
    void updateAccount(Long id, AccountPatch patch) {
        if (EMPTY.equals(patch)) return;
        var update = UpdateChain.of(mapper).where(USER.ID.eq(id, true));
        if (patch.nameCn() != null) update.set(USER.NAME_CN, patch.nameCn().value(), true);
        if (patch.nameEn() != null) update.set(USER.NAME_EN, patch.nameEn().value(), true);
        if (patch.domainAccount() != null) update.set(USER.DOMAIN_ACCOUNT, patch.domainAccount().value(), true);
        if (patch.mobile() != null) update.set(USER.MOBILE, patch.mobile().value(), true);
        if (patch.enable() != null) update.set(USER.ENABLE, patch.enable());
        if (patch.identityKey() != null) update.set(USER.IDENTITY_KEY, patch.identityKey());
        update.update();
    }
}
