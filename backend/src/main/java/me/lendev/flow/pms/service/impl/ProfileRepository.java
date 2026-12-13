package me.lendev.flow.pms.service.impl;

import static me.lendev.flow.pms.domain.entity.table.ProfileTableDef.PROFILE;

import com.mybatisflex.core.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import me.lendev.flow.pms.domain.entity.Profile;
import me.lendev.flow.pms.mapper.ProfileMapper;
import org.springframework.stereotype.Repository;

/**
 * 用户资料的锁定、稀疏更新和外观偏好持久化。
 */
@Repository
@RequiredArgsConstructor
class ProfileRepository {
    private final ProfileMapper mapper;

    Profile findByUserId(Long userId) {
        return mapper.selectOneByCondition(PROFILE.USER_ID.eq(userId, true));
    }

    Profile lockByUserId(Long userId) {
        return mapper.selectOneByQuery(QueryWrapper.create().where(PROFILE.USER_ID.eq(userId, true)).forUpdate());
    }

    void insert(Profile profile) {
        mapper.insertSelective(profile);
    }

    void updateProvidedFields(Profile profile) {
        mapper.update(profile, true);
    }

    int updateAppearance(Long userId, Profile changes) {
        return mapper.updateByQuery(changes, true, QueryWrapper.create().where(PROFILE.USER_ID.eq(userId, true)));
    }

    void deleteByUserId(Long userId) {
        mapper.deleteByQuery(QueryWrapper.create().where(PROFILE.USER_ID.eq(userId, true)));
    }
}
