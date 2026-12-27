package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.identity.domain.RoleService;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether one person is asked for a one-time code (roadmap 13.23): an administrator's to say, in this order - the
 * installation's setting is complete and on, and the person has a number or an address to send one to. Off, any time.
 */
@Service
public class UserOtpService {

    private final UserRepository userRepository;
    private final RoleService roleService;
    private final OtpSettingService settings;
    private final ActionHistoryService actionHistoryService;

    public UserOtpService(UserRepository userRepository, RoleService roleService, OtpSettingService settings,
                          ActionHistoryService actionHistoryService) {
        this.userRepository = userRepository;
        this.roleService = roleService;
        this.settings = settings;
        this.actionHistoryService = actionHistoryService;
    }

    @Transactional
    public void setEnabled(int userId, boolean enabled, int principalId) {
        if (!roleService.isAdministrator(principalId)) {
            throw new InvalidDataException("only an administrator may change who is asked for a one-time code: user id=" + userId,
                    "user.otp.adminOnly");
        }
        User user = userRepository.findById(userId).orElseThrow(() -> new ResourceNotFoundException("user not found. id=" + userId));
        if (user.isOtpEnabled() == enabled) {
            return;
        }
        if (enabled) {
            if (!settings.view().enabled()) {
                throw new InvalidDataException("one-time codes are off", "user.otp.settingOff");
            }
            if (user.getEmail() == null && user.getPhoneNumber() == null) {
                throw new InvalidDataException("user id=" + userId + " has neither a number nor an address", "user.otp.noContact");
            }
        }
        user.setOtpEnabled(enabled);
        actionHistoryService.saveActionHistory(EntityEnum.User, userId, ActionEnum.UPDATE_VALUES, principalId,
                "CHANGE ONE-TIME CODE", "one-time code at sign-in: " + (enabled ? "on" : "off"));
    }
}
