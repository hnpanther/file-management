package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.otp.UserContacts;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.folder.domain.UserHomeService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.security.ActiveUserSessions;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.util.SearchTerms;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Users, their roles, and the authorities the login builds from both.
 *
 * <p>{@code loginType} restricts which mechanism may sign a user in: {@code 0} either, {@code 1}
 * local password only, {@code 2} Active Directory only. Enforcing it is each authentication
 * provider's job, not this class's — see {@code UserDetailsServiceImpl} and
 * {@code ActiveDirectoryCustomAuthenticationProvider} — because the rule differs between them.
 *
 * <p>{@link #createUserDetailsFromUser} is the single place that turns a row into a Spring Security
 * principal. It used to have a twin inside {@code UserDetailsServiceImpl} that built the same
 * object from the same two calls, and the two had already drifted — only one of them granted the
 * synthetic {@code ADMIN} authority, so what a user could do depended on which authentication
 * provider had handled them.
 *
 * <p>The class is read-only transactional by default and each mutating method opts in. Two things
 * follow from that, and both used to be wrong here:
 *
 * <ul>
 *   <li>a state change and the audit row that records it commit together, so a failure can no
 *       longer leave a changed user with no history of the change;</li>
 *   <li>the lazy {@code roles} graph is resolved while its transaction is still open, so no entity
 *       escapes to a controller half-loaded.</li>
 * </ul>
 *
 * <p>Passwords are hashed with BCrypt on the way in and never read back; {@code UserDTO} carries a
 * mask, not the hash.
 *
 * <p><b>An administrator's account is an administrator's business</b> (issue 91). Holding ADMIN
 * reaches every permission and every folder, so whoever may reset its password, disable it, change
 * its details or its login type, or hand the role out, holds it in effect. Every such change - to
 * an account that holds ADMIN, or one that would give or take ADMIN - is refused unless the person
 * making it holds ADMIN too ({@link #requireAdministratorFor}); and the last enabled administrator
 * can be neither disabled nor demoted ({@link #requireAnotherAdministrator}), so the installation
 * cannot lock itself out.
 */
@Service
@Transactional(readOnly = true)
public class UserService {

    /** Given to every newly created user, so a new account can do something before an admin acts. */
    private static final String DEFAULT_ROLE = FixedRole.USER.roleName();

    private static final String ADMIN_ROLE = FixedRole.ADMIN.roleName();

    private final UserRepository userRepository;
    private final PermissionRepository permissionRepository;
    private final RoleRepository roleRepository;
    private final RoleService roleService;
    private final BCryptPasswordEncoder bCryptPasswordEncoder;
    private final ActionHistoryService actionHistoryService;
    private final UserHomeService userHomeService;
    public record RolesChanged(int userId, int actorId) {}

    /** An account that could act was disabled: whoever waits for this person has to know. */
    public record AccountDisabled(int userId, int actorId) {}

    private final ApplicationEventPublisher events;
    private final ActiveUserSessions activeUserSessions;
    private final PasswordPolicyService passwordPolicyService;

    public UserService(UserRepository userRepository,
                       PermissionRepository permissionRepository,
                       RoleRepository roleRepository,
                       RoleService roleService,
                       BCryptPasswordEncoder bCryptPasswordEncoder,
                       ActionHistoryService actionHistoryService,
                       UserHomeService userHomeService,
                       ActiveUserSessions activeUserSessions,
                       ApplicationEventPublisher events,
                       PasswordPolicyService passwordPolicyService) {
        this.userRepository = userRepository;
        this.permissionRepository = permissionRepository;
        this.roleRepository = roleRepository;
        this.roleService = roleService;
        this.bCryptPasswordEncoder = bCryptPasswordEncoder;
        this.actionHistoryService = actionHistoryService;
        this.userHomeService = userHomeService;
        this.activeUserSessions = activeUserSessions;
        this.events = events;
        this.passwordPolicyService = passwordPolicyService;
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    public void createUser(UserDTO userDTO, int principalId) {

        Role defaultRole = roleService.getRoleEntityByName(DEFAULT_ROLE);

        String phoneNumber = UserContacts.phone(userDTO.getPhoneNumber());
        String email = UserContacts.email(userDTO.getEmail());
        requireNoDuplicate(userDTO.getUsername(), userDTO.getPersonelCode(),
                userDTO.getNationalCode(), phoneNumber, email, userDTO);

        int loginType = userDTO.getLoginType() != null ? userDTO.getLoginType() : 0;
        passwordPolicyService.validateForCreate(userDTO.getUsername(), userDTO.getPassword(), loginType);

        String encodedPassword = bCryptPasswordEncoder.encode(userDTO.getPassword());

        User user = new User();
        user.setUsername(userDTO.getUsername());
        user.setPersonelCode(userDTO.getPersonelCode());
        user.setNationalCode(userDTO.getNationalCode());
        user.setPhoneNumber(phoneNumber);
        user.setPassword(encodedPassword);
        user.setFirstName(userDTO.getFirstName());
        user.setLastName(userDTO.getLastName());
        user.setEmail(email);
        user.setEnabled(userDTO.getEnabled() != null && userDTO.getEnabled() == 0 ? 0 : 1);
        user.setState(1);
        user.setLoginType(loginType);
        user.setMustChangePassword(loginType != PasswordPolicyService.LOGIN_TYPE_AD_ONLY
                && Boolean.TRUE.equals(userDTO.getMustChangePassword()));
        user.getRoles().add(defaultRole);

        userRepository.save(user);
        if (loginType != PasswordPolicyService.LOGIN_TYPE_AD_ONLY) {
            passwordPolicyService.recordPassword(user, encodedPassword);
        }

        actionHistoryService.saveActionHistory(EntityEnum.User, user.getId(), ActionEnum.CREATE, principalId,
                "CREATE NEW USER", "CREATE NEW USER");

        // The personal folder, when asked for, in the same transaction as the user: a user with
        // half a home cannot exist (roadmap 10.4). The form ticks the box by default; whether it
        // stays ticked is the administrator's decision.
        if (Boolean.TRUE.equals(userDTO.getCreateHome())) {
            userHomeService.ensureHome(user.getId(), principalId);
        }
    }

    /**
     * Updates the mutable identity fields of a user.
     *
     * <p><b>Only an administrator changes a username</b> - somebody holding the ADMIN role. The
     * username is how a person signs in, what the audit history and the API clients know them by,
     * and the name of their personal folder; holding {@code SAVE_UPDATED_USER} is enough to edit
     * the rest of a person's details, not that. The form shows the field read-only to anyone else,
     * and a post that changes it anyway is refused here, before anything is written.
     *
     * <p>Each unique field is checked only when it actually changed, and only against its own
     * column. The previous version compared the four fields, packed the changed ones into
     * {@code ""} / {@code 0} sentinels, and passed all four to one
     * {@code existsByUsernameOrPersonelCodeOrNationalCodeOrPhoneNumber} — which asked the database
     * "is there a user whose username is the empty string, or whose personnel code is zero, …". It
     * happened to work because no such row exists, and it dereferenced {@code getPhoneNumber()}
     * without a null check on a nullable column.
     *
     * <p><b>Where a one-time code goes is an administrator's</b> (roadmap 13.23): the number and the
     * address of a person who is asked for one are changed by an administrator only, and not both
     * taken away - whoever could send the codes to a phone of their own would not need the code.
     */
    @Transactional
    public void updateUser(UserDTO userDTO, int principalId) {

        User user = getUser(userDTO.getId());

        String newUsername = changedOrNull(user.getUsername(), userDTO.getUsername());
        String newNationalCode = changedOrNull(user.getNationalCode(), userDTO.getNationalCode());
        String phoneNumber = UserContacts.phone(userDTO.getPhoneNumber());
        String email = UserContacts.email(userDTO.getEmail());
        String newPhoneNumber = changedOrNull(user.getPhoneNumber(), phoneNumber);
        String newEmail = changedOrNull(user.getEmail(), email);
        Integer newPersonelCode = Objects.equals(user.getPersonelCode(), userDTO.getPersonelCode())
                ? null : userDTO.getPersonelCode();

        if (newUsername != null && !roleService.isAdministrator(principalId)) {
            throw new InvalidDataException("only an administrator may change a username: user id=" + user.getId(),
                    "user.usernameAdminOnly");
        }
        requireAdministratorFor(user.getId(), principalId);
        if (user.isOtpEnabled()) {
            boolean moved = !Objects.equals(user.getPhoneNumber(), phoneNumber) || !Objects.equals(user.getEmail(), email);
            if (moved && !roleService.isAdministrator(principalId)) {
                throw new InvalidDataException("only an administrator may change where the one-time codes of user id="
                        + user.getId() + " go", "user.otp.contactAdminOnly");
            }
            if (phoneNumber == null && email == null) {
                throw new InvalidDataException("user id=" + user.getId() + " is asked for a one-time code and needs a number"
                        + " or an address", "user.otp.contactRequired");
            }
        }

        requireNoDuplicateOfAnother(user.getId(), newUsername, newPersonelCode, newNationalCode, newPhoneNumber,
                newEmail, userDTO);

        if (newUsername != null) {
            user.setUsername(newUsername);
            // The home is named after the user and follows the name; nothing on disk changes.
            userHomeService.renameHomeOf(user.getId(), newUsername, principalId);
        }
        if (newNationalCode != null) {
            user.setNationalCode(newNationalCode);
        }
        if (newPersonelCode != null) {
            user.setPersonelCode(newPersonelCode);
        }
        // Both may be taken away, so what is asked for is set, changed or not.
        user.setPhoneNumber(phoneNumber);
        user.setEmail(email);
        user.setFirstName(userDTO.getFirstName());
        user.setLastName(userDTO.getLastName());

        actionHistoryService.saveActionHistory(EntityEnum.User, user.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE USER", "UPDATE USER");
    }

    /** Replaces the user's roles with exactly the ones named; an unknown id rejects the whole call. */
    @Transactional
    public void updateUserRoles(int userId, List<Integer> roleIds, int principalId) {

        if (roleIds == null) {
            throw new InvalidDataException("role list can not be null");
        }

        // Serialise concurrent admin role changes and disables before reading the user or counting
        // remaining administrators (issue 192).
        roleRepository.lockAdminRole();

        User user = getUserWithRoles(userId);

        List<Role> roles = roleService.getRoleByIds(roleIds);
        if (roles.size() != new LinkedHashSet<>(roleIds).size()) {
            throw new InvalidDataException("invalid role for add to user, roleList=" + roleIds);
        }

        boolean heldAdmin = includesAdmin(user.getRoles());
        boolean keepsAdmin = includesAdmin(roles);
        if ((heldAdmin || keepsAdmin) && !roleService.isAdministrator(principalId)) {
            throw adminOnly(userId);
        }
        if (heldAdmin && !keepsAdmin) {
            requireAnotherAdministrator(user);
        }

        if (!new LinkedHashSet<>(roles).equals(user.getRoles())) {
            user.setRoles(new LinkedHashSet<>(roles));
            events.publishEvent(new RolesChanged(userId, principalId));
        }

        actionHistoryService.saveActionHistory(EntityEnum.UserRole, user.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE USER_ROLE", "UPDATE USER_ROLE");
    }

    @Transactional
    public void changePassword(UserDTO userDTO, int principalId) {

        User user = getUser(userDTO.getId());
        requireAdministratorFor(user.getId(), principalId);
        passwordPolicyService.validateForChange(user, userDTO.getPassword());

        String encoded = bCryptPasswordEncoder.encode(userDTO.getPassword());
        user.setPassword(encoded);
        boolean forceNext = principalId != user.getId()
                && user.getLoginType() != PasswordPolicyService.LOGIN_TYPE_AD_ONLY
                && Boolean.TRUE.equals(userDTO.getMustChangePassword());
        user.setMustChangePassword(forceNext);
        if (user.getLoginType() != PasswordPolicyService.LOGIN_TYPE_AD_ONLY) {
            passwordPolicyService.recordPassword(user, encoded);
        }

        // Ending active browser sessions when an administrator resets another user's password
        // guarantees a compromised session is terminated immediately and forces re-authentication
        // (and ForcePasswordChangeFilter if mustChangePassword was set).
        int endedSessions = principalId != user.getId()
                ? activeUserSessions.endSessionsOf(user.getId(), user.getUsername()) : 0;

        // The new password is never logged, here or in the history row.
        String detail = (forceNext ? "CHANGE PASSWORD (must change on next sign-in)" : "CHANGE PASSWORD")
                + (endedSessions > 0 ? "; " + endedSessions + " session(s) ended" : "");
        actionHistoryService.saveActionHistory(EntityEnum.User, user.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "CHANGE PASSWORD", detail);
    }

    /**
     * Self-service password change by the account owner (roadmap 13.14): verifies the current password,
     * enforces the local password policy and reuse history, updates the hash, and clears {@code mustChangePassword}.
     */
    @Transactional
    public void changeOwnPassword(int principalId, String currentPassword, String newPassword) {
        User user = getUser(principalId);
        if (user.getLoginType() == PasswordPolicyService.LOGIN_TYPE_AD_ONLY) {
            throw new InvalidDataException("Active Directory-only account cannot change a local password: user id="
                    + principalId, "user.password.adOnly");
        }
        if (currentPassword == null || !bCryptPasswordEncoder.matches(currentPassword, user.getPassword())) {
            throw new InvalidDataException("current password does not match: user id=" + principalId,
                    "user.password.currentWrong");
        }
        passwordPolicyService.validateForChange(user, newPassword);

        String encoded = bCryptPasswordEncoder.encode(newPassword);
        user.setPassword(encoded);
        user.setMustChangePassword(false);
        passwordPolicyService.recordPassword(user, encoded);

        actionHistoryService.saveActionHistory(EntityEnum.User, user.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "CHANGE OWN PASSWORD", "CHANGE OWN PASSWORD");
    }

    /**
     * Enables or disables an account.
     *
     * <p>Disabling ends the sessions it already has as well as refusing the next sign-in: Spring
     * asks {@code isEnabled()} when it authenticates and not on every request, so without this a
     * person already signed in would keep working until their session expired on its own - which
     * is not what "disable this account" is asked for.
     */
    @Transactional
    public void changeEnabled(int userId, int enabled, int principalId) {

        if (enabled != 0 && enabled != 1) {
            throw new InvalidDataException("enabled is invalid, enabled=" + enabled);
        }

        // Serialise concurrent admin role changes and disables before reading the user or counting
        // remaining administrators (issue 192).
        roleRepository.lockAdminRole();

        User user = getUser(userId);
        requireAdministratorFor(userId, principalId);
        if (enabled == 0 && roleService.isAdministrator(userId)) {
            requireAnotherAdministrator(user);
        }
        boolean disabledNow = enabled == 0 && Integer.valueOf(1).equals(user.getEnabled());
        user.setEnabled(enabled);
        if (disabledNow) {
            events.publishEvent(new AccountDisabled(userId, principalId));
        }

        int endedSessions = enabled == 0 ? activeUserSessions.endSessionsOf(userId, user.getUsername()) : 0;

        actionHistoryService.saveActionHistory(EntityEnum.User, user.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "CHANGE ENABLED", "Change enabled to " + enabled
                        + (endedSessions > 0 ? "; " + endedSessions + " session(s) ended" : ""));
    }

    @Transactional
    public void changeLoginType(int userId, int type, int principalId) {

        if (type != 0 && type != 1 && type != 2) {
            throw new InvalidDataException("login type is invalid, type=" + type);
        }

        User user = getUser(userId);
        requireAdministratorFor(userId, principalId);
        int oldLoginType = user.getLoginType();
        user.setLoginType(type);

        actionHistoryService.saveActionHistory(EntityEnum.User, userId, ActionEnum.UPDATE_VALUES, principalId,
                "CHANGE LOGIN TYPE", "Change Login Type from " + oldLoginType + " to " + type);
    }

    // ------------------------------------------------------------------ queries

    /**
     * Builds the Spring Security principal for a username, in one query.
     *
     * <p>A user with no roles gets an empty authority list and can still sign in — they simply
     * reach nothing but the permit-all pages. The previous version raised
     * {@code ResourceNotFoundException("user don't have any role!")} from inside the permission
     * lookup, which this method then translated into {@code UsernameNotFoundException}: a roleless
     * account was refused with "username not found", and no log line said otherwise.
     *
     * @throws ResourceNotFoundException if no user has that username
     */
    public UserDetailsImpl createUserDetailsFromUser(String username) {

        User user = userRepository.findByUsernameWithRolesAndPermissions(username).orElseThrow(
                () -> new ResourceNotFoundException("user not found. username=" + username)
        );

        List<PermissionEnum> authorities = new ArrayList<>(
                user.getRoles().stream()
                        .flatMap(role -> role.getPermissions().stream())
                        .map(Permission::getPermissionName)
                        .distinct()
                        .toList());

        // ADMIN is not a row in the permission table - it is the wildcard every @PreAuthorize
        // accepts as an alternative, granted by holding the role of that name.
        boolean isAdmin = user.getRoles().stream()
                .anyMatch(role -> role.getRoleName().equalsIgnoreCase(ADMIN_ROLE));
        if (isAdmin) {
            authorities.add(PermissionEnum.ADMIN);
        }

        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(user.getId());
        userDetails.setUsername(user.getUsername());
        userDetails.setPassword(user.getPassword());
        userDetails.setEnabled(user.getEnabled());
        userDetails.setState(user.getState());
        userDetails.setLoginType(user.getLoginType());
        userDetails.setMustChangePassword(user.isMustChangePassword());
        userDetails.setOtpEnabled(user.isOtpEnabled());
        userDetails.setPermissions(authorities);

        return userDetails;
    }

    /**
     * The distinct permissions a user holds through their roles, or an empty list if they hold no
     * roles at all.
     *
     * <p>The JPQL for this used to sit in this class as an {@code EntityManager.createQuery} call.
     * It is now {@code PermissionRepository.findDistinctByRoleIds}, which keeps queries in the
     * repository layer and lets this method skip the round trip entirely when there is nothing to
     * ask about.
     */
    public List<Permission> getAllPermissionsOfUser(int userId) {

        Set<Integer> roleIds = getUserWithRoles(userId).getRoles().stream()
                .map(Role::getId)
                .collect(Collectors.toSet());

        if (roleIds.isEmpty()) {
            return List.of();
        }
        return permissionRepository.findDistinctByRoleIds(roleIds);
    }

    public UserDTO getUserDtoById(int id) {
        return UserMapper.toDto(getUser(id));
    }

    /** Every role in the system, with {@code selected} set on the ones this user holds. */
    public List<RoleDTO> getAllRoleDtoOfUserWithSelected(int userId) {

        Set<Integer> held = getUserWithRoles(userId).getRoles().stream()
                .map(Role::getId)
                .collect(Collectors.toSet());

        List<RoleDTO> roles = roleService.getAllRoles();
        roles.forEach(role -> role.setSelected(held.contains(role.getId())));

        return roles;
    }

    /**
     * One page of users for the list screen.
     *
     * <p>A single {@link Page} replaces the old pair of methods — one for the rows, one for the
     * count — which parsed the search term with two slightly different rules: the row query blanked
     * an all-whitespace term, the count query did not. Two queries deriving their filter
     * independently is a pager that can disagree with its own list.
     *
     * <p>A term that parses as a number searches the id and the personnel code; anything else
     * searches the username and the full name.
     */
    public Page<UserDTO> getUserPage(String search, int pageSize, int pageNumber) {

        String term = SearchTerms.blankToEmpty(search);
        Integer searchNumber = parseIntOrNull(term);
        if (searchNumber != null) {
            // A number searches the id and the personnel code only; the empty text matches all.
            term = "";
        }

        Pageable pageable = PageRequest.of(pageNumber, pageSize,
                // The id breaks ties between accounts created in the same second (issue 95).
                Sort.by("createdAt").descending().and(Sort.by("id").descending()));
        return userRepository.search(searchNumber, SearchTerms.escapeLike(term), pageable)
                .map(UserMapper::toDto);
    }

    // ------------------------------------------------------------------ internals

    /**
     * Refuses a change to an administrator's account unless an administrator makes it (issue 91).
     * Package-private for {@link SignInLockService}: unlocking an administrator's sign-in asks the same.
     */
    void requireAdministratorFor(int userId, int principalId) {
        if (roleService.isAdministrator(userId) && !roleService.isAdministrator(principalId)) {
            throw adminOnly(userId);
        }
    }

    /**
     * Refuses to take the last enabled administrator away: disabling or demoting this account is
     * allowed only while another enabled account holds ADMIN. A disabled administrator is not one
     * the installation relies on, so demoting it is always allowed.
     */
    private void requireAnotherAdministrator(User user) {
        if (Integer.valueOf(1).equals(user.getEnabled())
                && userRepository.countEnabledHoldersOfRoleOtherThan(ADMIN_ROLE, user.getId()) == 0) {
            throw new InvalidDataException("the last enabled administrator cannot be disabled or demoted: user id="
                    + user.getId(), "user.lastAdministrator");
        }
    }

    private static InvalidDataException adminOnly(int userId) {
        return new InvalidDataException("only an administrator may change an administrator's account or "
                + "who holds ADMIN: user id=" + userId, "user.adminOnly");
    }

    private static boolean includesAdmin(Collection<Role> roles) {
        return roles.stream().anyMatch(role -> ADMIN_ROLE.equalsIgnoreCase(role.getRoleName()));
    }

    private User getUser(int id) {
        return userRepository.findById(id).orElseThrow(
                () -> new ResourceNotFoundException("user not found. id=" + id)
        );
    }

    private User getUserWithRoles(int id) {
        return userRepository.findByIdWithRoles(id).orElseThrow(
                () -> new ResourceNotFoundException("user not found. id=" + id)
        );
    }

    /**
     * Rejects the change if any of the supplied values already belongs to another user. A null
     * argument means "this field did not change", and is not checked.
     */
    private void requireNoDuplicate(String username, Integer personelCode, String nationalCode,
                                    String phoneNumber, String email, UserDTO context) {

        boolean duplicate =
                (username != null && userRepository.existsByUsernameIgnoreCase(username))
                        || (personelCode != null && userRepository.existsByPersonelCode(personelCode))
                        || (nationalCode != null && userRepository.existsByNationalCode(nationalCode))
                        || (phoneNumber != null && userRepository.existsByPhoneNumber(phoneNumber))
                        || (email != null && userRepository.existsByEmailIgnoreCase(email));

        if (duplicate) {
            throw new DuplicateResourceException("duplicate user info=" + context);
        }
    }

    /**
     * The same checks for an edit, with the edited account left out (issue 88). A value counts as
     * changed when it differs exactly - so {@code ali} to {@code Ali} is a change - while the
     * username is taken when another account holds it without regard to case. Without leaving the
     * account out, the only account holding {@code ali} was the one being renamed, and the rename
     * was refused as a duplicate of itself.
     */
    private void requireNoDuplicateOfAnother(int userId, String username, Integer personelCode,
                                             String nationalCode, String phoneNumber, String email, UserDTO context) {

        boolean duplicate =
                (username != null && userRepository.existsByUsernameIgnoreCaseAndIdNot(username, userId))
                        || (personelCode != null && userRepository.existsByPersonelCodeAndIdNot(personelCode, userId))
                        || (nationalCode != null && userRepository.existsByNationalCodeAndIdNot(nationalCode, userId))
                        || (phoneNumber != null && userRepository.existsByPhoneNumberAndIdNot(phoneNumber, userId))
                        || (email != null && userRepository.existsByEmailIgnoreCaseAndIdNot(email, userId));

        if (duplicate) {
            throw new DuplicateResourceException("duplicate user info=" + context);
        }
    }

    /** The new value when it differs from the current one, else null. Null-safe on both sides. */
    private static String changedOrNull(String current, String candidate) {
        return Objects.equals(current, candidate) ? null : candidate;
    }

    private static Integer parseIntOrNull(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
