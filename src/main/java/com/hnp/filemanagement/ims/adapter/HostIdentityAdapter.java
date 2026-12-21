package com.hnp.filemanagement.ims.adapter;

import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * In-process adapter implementing {@link ImsIdentityPort} against the host identity module.
 */
@Component
@Transactional(readOnly = true)
public class HostIdentityAdapter implements ImsIdentityPort {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;

    public HostIdentityAdapter(UserRepository userRepository, RoleRepository roleRepository) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
    }

    @Override
    public Optional<UserSummary> findUser(int userId) {
        return userRepository.findById(userId).map(HostIdentityAdapter::toSummary);
    }

    @Override
    public UserSummary requireUser(int userId) {
        return findUser(userId).orElseThrow(() -> new ResourceNotFoundException("user not found, id=" + userId));
    }

    @Override
    public Map<Integer, UserSummary> findUsersById(Collection<Integer> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<Integer, UserSummary> map = new HashMap<>();
        for (User u : userRepository.findAllById(userIds)) {
            map.put(u.getId(), toSummary(u));
        }
        return map;
    }

    @Override
    public List<UserSummary> listActiveUsers() {
        return userRepository.findAll(Sort.by("username")).stream()
                .filter(u -> u.getEnabled() == 1)
                .map(HostIdentityAdapter::toSummary)
                .toList();
    }

    @Override
    public List<UserSummary> searchActiveUsers(String query, int limit) {
        String q = SearchKey.forSearch(query);
        int bounded = Math.max(1, Math.min(limit, 100));
        return userRepository.findAll(Sort.by("username")).stream()
                .filter(u -> u.getEnabled() == 1)
                .filter(u -> q.isEmpty()
                        || containsFolded(u.getUsername(), q)
                        || containsFolded(u.getFirstName(), q)
                        || containsFolded(u.getLastName(), q)
                        || containsFolded((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                                + (u.getLastName() == null ? "" : u.getLastName()), q)
                        || containsFolded(u.getPersonelCode() == null ? null : String.valueOf(u.getPersonelCode()), q))
                .limit(bounded)
                .map(HostIdentityAdapter::toSummary)
                .toList();
    }

    @Override
    public List<UserSummary> listUsersByOrgUnit(int orgUnitId) {
        return userRepository.findAll(Sort.by("username")).stream()
                .filter(u -> u.getEnabled() == 1 && Integer.valueOf(orgUnitId).equals(u.getOrgUnitId()))
                .map(HostIdentityAdapter::toSummary)
                .toList();
    }

    @Override
    public boolean isFixedRole(int roleId) {
        return roleRepository.findById(roleId).map(role -> FixedRole.isFixed(role.getRoleName())).orElse(false);
    }

    @Override
    public List<RoleSummary> listRoles() {
        return roleRepository.findAll(Sort.by("roleName")).stream()
                .filter(role -> !FixedRole.isFixed(role.getRoleName()))
                .map(r -> new RoleSummary(r.getId(), r.getRoleName()))
                .toList();
    }

    @Override
    public Set<Integer> roleIdsOf(int userId) {
        return userRepository.findByIdWithRoles(userId)
                .map(u -> u.getRoles().stream().map(Role::getId).collect(Collectors.toSet()))
                .orElse(Set.of());
    }

    @Override
    public boolean isAdmin(int userId) {
        return userRepository.findByIdWithRoles(userId)
                .map(u -> u.getRoles().stream().anyMatch(r -> FixedRole.ADMIN.name().equalsIgnoreCase(r.getRoleName())))
                .orElse(false);
    }

    @Override
    public boolean hasAuthority(int userId, String authorityName) {
        // The permission query already includes the ADMIN wildcard.
        try {
            com.hnp.filemanagement.identity.domain.PermissionEnum perm =
                    com.hnp.filemanagement.identity.domain.PermissionEnum.valueOf(authorityName);
            return userRepository.userHasPermission(userId, perm, FixedRole.ADMIN.roleName());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Override
    public List<Integer> findActiveUserIdsWithAuthority(String authorityName) {
        try {
            com.hnp.filemanagement.identity.domain.PermissionEnum perm =
                    com.hnp.filemanagement.identity.domain.PermissionEnum.valueOf(authorityName);
            return userRepository.findActiveUserIdsWithPermission(perm, FixedRole.ADMIN.roleName());
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    @Override
    @Transactional
    public void setUserOrgUnit(int userId, Integer orgUnitId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user not found, id=" + userId));
        user.setOrgUnitId(orgUnitId);
    }

    private static boolean containsFolded(String value, String needle) {
        return value != null && SearchKey.forSearch(value).contains(needle);
    }

    private static UserSummary toSummary(User u) {
        String first = u.getFirstName() == null ? "" : u.getFirstName().trim();
        String last = u.getLastName() == null ? "" : u.getLastName().trim();
        String full = (first + " " + last).trim();
        String pcode = u.getPersonelCode() == null ? null : String.valueOf(u.getPersonelCode());
        return new UserSummary(u.getId(), u.getUsername(), full.isEmpty() ? u.getUsername() : full,
                pcode, u.getOrgUnitId(), u.getEnabled() == 1);
    }
}
