package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.persistence.UserPasswordHistoryRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Local password policy (roadmap 13.14): minimum length, username containment, common/trivial
 * passwords, reuse history with pruning, {@code password_changed_at}, {@code must_change_password},
 * and Active Directory-only account exemption.
 */
@ServiceIntegrationTest
class PasswordPolicyTest extends DatabaseSupport {

    @Autowired
    private UserService userService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserPasswordHistoryRepository historyRepository;
    @Autowired
    private DataInitializer dataInitializer;
    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    private int adminId;

    @BeforeEach
    void setUp() {
        dataInitializer.initialize();
        adminId = userRepository.save(TestData.user()).getId();
    }

    @Test
    @DisplayName("rejects passwords shorter than the configured minimum length (12)")
    void rejectsShortPassword() {
        UserDTO request = newUserRequest("shortpass" + TestData.nextSequence(), "Abcdef12345"); // 11 chars

        assertThatThrownBy(() -> userService.createUser(request, adminId))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("passwordPolicy.tooShort"));
    }

    @Test
    @DisplayName("rejects passwords containing the account username regardless of case")
    void rejectsPasswordContainingUsername() {
        String username = "MahdiKarimi" + TestData.nextSequence();
        UserDTO request = newUserRequest(username, "my-" + username.toLowerCase() + "-secret");

        assertThatThrownBy(() -> userService.createUser(request, adminId))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("passwordPolicy.containsUsername"));
    }

    @Test
    @DisplayName("rejects common dictionary passwords, repeated characters, and straight keyboard/digit runs")
    void rejectsCommonPasswords() {
        for (String weak : List.of("password1234", "123456789012", "aaaaaaaaaaaa", "qwertyuiop[]", "abcdefghijkl")) {
            UserDTO request = newUserRequest("common" + TestData.nextSequence(), weak);
            assertThatThrownBy(() -> userService.createUser(request, adminId))
                    .as("weak password %s", weak)
                    .isInstanceOf(InvalidDataException.class)
                    .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("passwordPolicy.tooCommon"));
        }
    }

    @Test
    @DisplayName("remembers the last 5 passwords, blocks reuse, prunes older entries, and updates passwordChangedAt")
    void blocksPasswordReuseAndPrunesHistory() {
        String username = "history" + TestData.nextSequence();
        String p1 = "Cedar-River-Alpha-01";
        UserDTO create = newUserRequest(username, p1);
        create.setMustChangePassword(true);
        userService.createUser(create, adminId);

        User created = userRepository.findByUsernameIgnoreCase(username).orElseThrow();
        assertThat(created.getPasswordChangedAt()).isNotNull();
        assertThat(created.isMustChangePassword()).isTrue();
        assertThat(historyRepository.findByUserIdOrderByCreatedAtDescIdDesc(created.getId())).hasSize(1);

        // Cannot reuse the current password
        assertThatThrownBy(() -> userService.changeOwnPassword(created.getId(), p1, p1))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("passwordPolicy.reused"));

        // Rotate through 5 more distinct passwords: p2..p6 (history size is 5, so p1 falls off after p6!)
        String prev = p1;
        for (int i = 2; i <= 6; i++) {
            String next = "Cedar-River-Alpha-0" + i;
            userService.changeOwnPassword(created.getId(), prev, next);
            prev = next;
        }

        User reloaded = userRepository.findById(created.getId()).orElseThrow();
        assertThat(reloaded.isMustChangePassword()).as("self-change clears mustChangePassword").isFalse();
        assertThat(historyRepository.findByUserIdOrderByCreatedAtDescIdDesc(created.getId())).hasSize(5);

        // p2 is still inside the last 5 -> refused
        String finalPrev = prev;
        assertThatThrownBy(() -> userService.changeOwnPassword(created.getId(), finalPrev, "Cedar-River-Alpha-02"))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("passwordPolicy.reused"));

        // p1 has aged out of the last 5 -> allowed again
        userService.changeOwnPassword(created.getId(), prev, p1);
        assertThat(passwordEncoder.matches(p1, userRepository.findById(created.getId()).orElseThrow().getPassword())).isTrue();
    }

    @Test
    @DisplayName("self-service change refuses wrong current password and AD-only accounts")
    void selfServiceValidation() {
        String username = "selfsvc" + TestData.nextSequence();
        userService.createUser(newUserRequest(username, "Maple-Forest-Bridge-99"), adminId);
        User user = userRepository.findByUsernameIgnoreCase(username).orElseThrow();

        assertThatThrownBy(() -> userService.changeOwnPassword(user.getId(), "wrong-current-pass", "Oak-Valley-Stream-77"))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("user.password.currentWrong"));

        userService.changeLoginType(user.getId(), PasswordPolicyService.LOGIN_TYPE_AD_ONLY, adminId);
        assertThatThrownBy(() -> userService.changeOwnPassword(user.getId(), "Maple-Forest-Bridge-99", "Oak-Valley-Stream-77"))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(e -> assertThat(((InvalidDataException) e).getMessageCode()).contains("user.password.adOnly"));
    }

    @Test
    @DisplayName("Active Directory-only accounts are exempt from local password policy checks")
    void adOnlyAccountsBypassLocalPolicy() {
        String username = "aduser" + TestData.nextSequence();
        UserDTO create = newUserRequest(username, "short");
        create.setLoginType(PasswordPolicyService.LOGIN_TYPE_AD_ONLY);
        create.setMustChangePassword(true);

        userService.createUser(create, adminId);

        User created = userRepository.findByUsernameIgnoreCase(username).orElseThrow();
        assertThat(created.getLoginType()).isEqualTo(PasswordPolicyService.LOGIN_TYPE_AD_ONLY);
        assertThat(created.isMustChangePassword()).as("AD-only accounts are never forced to change local password").isFalse();
        assertThat(historyRepository.findByUserIdOrderByCreatedAtDescIdDesc(created.getId())).isEmpty();
    }

    private static UserDTO newUserRequest(String username, String password) {
        int n = TestData.nextSequence();
        UserDTO dto = new UserDTO();
        dto.setUsername(username);
        dto.setPassword(password);
        dto.setPasswordConfirmation(password);
        dto.setPersonelCode(1111 + (n % 8000));
        dto.setNationalCode(String.format("5%09d", n));
        dto.setPhoneNumber("0916" + String.format("%07d", n));
        dto.setEmail(username + "@example.test");
        dto.setFirstName("Policy");
        dto.setLastName("User");
        return dto;
    }
}
