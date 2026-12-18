package com.hnp.filemanagement.ims.port;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Outbound port connecting the IMS bounded context to Identity (users, roles, authorities).
 *
 * <p>Keeps all IMS domain services decoupled from {@code identity.persistence.*} so the IMS module
 * can be extracted to a standalone service by replacing the adapter alone.
 */
public interface ImsIdentityPort {

    record UserSummary(int id, String username, String fullName, Integer orgUnitId, boolean enabled) {
        public String displayLabel() {
            if (fullName != null && !fullName.isBlank()) {
                return fullName + " (" + username + ")";
            }
            return username;
        }
    }

    record RoleSummary(int id, String roleName) {}

    Optional<UserSummary> findUser(int userId);

    UserSummary requireUser(int userId);

    Map<Integer, UserSummary> findUsersById(Collection<Integer> userIds);

    List<UserSummary> listActiveUsers();

    List<RoleSummary> listRoles();

    Set<Integer> roleIdsOf(int userId);

    boolean isAdmin(int userId);

    boolean hasAuthority(int userId, String authorityName);

    void setUserOrgUnit(int userId, Integer orgUnitId);
}
