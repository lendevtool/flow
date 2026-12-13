package me.lendev.flow.pms.service.impl;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.pms.convert.ProfileConverter;
import me.lendev.flow.pms.domain.entity.Profile;
import me.lendev.flow.pms.domain.request.UpdateAppearanceRequest;
import me.lendev.flow.pms.mapper.ProfileMapper;
import me.lendev.flow.pms.service.ProfileService;
import com.mybatisflex.spring.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 用户资料服务实现类
 *
 * @author lendev
 */
@Service
@RequiredArgsConstructor
public class ProfileServiceImpl extends ServiceImpl<ProfileMapper, Profile>
        implements ProfileService {

    private final ProfileConverter profileConverter;
    private final ProfileRepository profiles;

    @Override
    public Profile findByUserId(Long userId) {
        return profiles.findByUserId(userId);
    }

    @Override
    public void updateAppearance(Long userId, UpdateAppearanceRequest request) {
        if (!request.hasChanges()) {
            return;
        }
        int updated = profiles.updateAppearance(userId, profileConverter.toProfile(request));
        if (updated == 0 && findByUserId(userId) == null) {
            throw BadRequestException.localized("error.profile.missing");
        }
    }

}
