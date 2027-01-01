package com.hnp.filemanagement.doccontrol.port;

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
public interface DocControlIdentityPort {

    record UserSummary(int id, String username, String fullName, String personelCode, Integer orgUnitId, boolean enabled) {
        public String displayLabel() {
            String base = (fullName != null && !fullName.isBlank()) ? fullName + " (" + username + ")" : username;
            if (personelCode != null && !personelCode.isBlank()) {
                return base + " [" + personelCode + "]";
            }
            return base;
        }
    }

    record RoleSummary(int id, String roleName) {}

    Optional<UserSummary> findUser(int userId);

    UserSummary requireUser(int userId);

    Map<Integer, UserSummary> findUsersById(Collection<Integer> userIds);

    List<UserSummary> listActiveUsers();

    /** Searches active users by personnel code, full name, or username (case-insensitive). */
    default List<UserSummary> searchActiveUsers(String query, int limit) {
        return searchActiveUsers(query, limit, userId -> true);
    }

    /** The same, among those {@code among} accepts. */
    List<UserSummary> searchActiveUsers(String query, int limit, java.util.function.IntPredicate among);

    /** Lists active users assigned to the given organizational unit. */
    List<UserSummary> listUsersByOrgUnit(int orgUnitId);

    List<RoleSummary> listRoles();

    boolean isFixedRole(int roleId);

    Set<Integer> roleIdsOf(int userId);

    boolean isAdmin(int userId);

    boolean hasAuthority(int userId, String authorityName);

    /** Returns enabled non-admin recipients for pooled IMS work. */
    List<Integer> findActiveUserIdsWithAuthority(String authorityName);

    /** The enabled administrators - told of pooled IMS work nobody else may do. */
    List<Integer> findActiveAdministratorIds();

    void setUserOrgUnit(int userId, Integer orgUnitId);
}
