package com.hnp.filemanagement.identity.web;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end browser enforcement of {@code must_change_password} and self-service password change
 * (roadmap 13.14).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ForcePasswordChangeTest extends DatabaseSupport {

    private static final String INITIAL_PASSWORD = "Initial-Strong-Password-01";
    private static final String NEW_PASSWORD = "Rotated-Strong-Password-02";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    private User forcedUser;

    @BeforeEach
    void setUp() {
        if (roleRepository.findByRoleNameIgnoreCase("USER").isEmpty()) {
            roleRepository.save(TestData.role("USER"));
        }
        User u = TestData.user();
        u.setUsername("forced" + TestData.nextSequence());
        u.setPassword(passwordEncoder.encode(INITIAL_PASSWORD));
        u.setLoginType(1);
        u.setEnabled(1);
        u.setMustChangePassword(true);
        forcedUser = userRepository.save(u);
    }

    @Test
    @DisplayName("a local user with mustChangePassword=true is redirected until they change their password")
    void forcedUserMustChangePasswordBeforeContinuing() throws Exception {
        // Sign in via real form login to get an authenticated session with mustChangePassword=true
        MockHttpSession session = (MockHttpSession) mockMvc.perform(
                        formLogin("/login").user(forcedUser.getUsername()).password(INITIAL_PASSWORD))
                .andExpect(redirectedUrl("/"))
                .andReturn().getRequest().getSession(false);
        assertThat(session).isNotNull();

        // Any application page redirects to /account/change-password?forced
        mockMvc.perform(get("/files/public-files").session(session).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/account/change-password?forced"));

        // AJAX / JSON call receives 403
        mockMvc.perform(get("/resource/folders/children").session(session)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // The change-password page itself renders with the forced banner
        mockMvc.perform(get("/account/change-password?forced").session(session).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("forced-password-change-banner")));

        // Weak password is refused inline on the form
        mockMvc.perform(post("/account/change-password").session(session).with(csrf())
                        .param("currentPassword", INITIAL_PASSWORD)
                        .param("newPassword", "short")
                        .param("passwordConfirmation", "short"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("warning_message")));

        // Compliant password succeeds, clears mustChangePassword, and redirects to /
        mockMvc.perform(post("/account/change-password").session(session).with(csrf())
                        .param("currentPassword", INITIAL_PASSWORD)
                        .param("newPassword", NEW_PASSWORD)
                        .param("passwordConfirmation", NEW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));

        assertThat(userRepository.findById(forcedUser.getId()).orElseThrow().isMustChangePassword()).isFalse();

        // Now normal pages are reachable in the same session without re-logging in
        mockMvc.perform(get("/files/public-files").session(session).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("an AD-only account is never intercepted by ForcePasswordChangeFilter")
    void adOnlyPrincipalIsNeverIntercepted() throws Exception {
        UserDetailsImpl adPrincipal = new UserDetailsImpl();
        adPrincipal.setId(forcedUser.getId());
        adPrincipal.setUsername(forcedUser.getUsername());
        adPrincipal.setPassword("irrelevant");
        adPrincipal.setEnabled(1);
        adPrincipal.setLoginType(2);
        adPrincipal.setMustChangePassword(true);
        adPrincipal.setPermissions(List.of(PermissionEnum.GET_ALL_FILE_INFO_PAGE));

        mockMvc.perform(get("/files/public-files").with(user(adPrincipal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("changing one's own password ends the account's other sessions, and not the one it is changed in (issue 161)")
    void otherSessionsEnd() throws Exception {
        MockHttpSession here = signIn();
        MockHttpSession elsewhere = signIn();
        mockMvc.perform(post("/account/change-password").session(here).with(csrf()).param("currentPassword", INITIAL_PASSWORD)
                .param("newPassword", NEW_PASSWORD).param("passwordConfirmation", NEW_PASSWORD)).andExpect(redirectedUrl("/"));
        mockMvc.perform(get("/account/change-password").session(elsewhere).accept(MediaType.TEXT_HTML)).andExpect(redirectedUrl("/login?expired"));
        mockMvc.perform(get("/account/change-password").session(here).accept(MediaType.TEXT_HTML)).andExpect(status().isOk());
    }

    private MockHttpSession signIn() throws Exception {
        return (MockHttpSession) mockMvc.perform(formLogin("/login").user(forcedUser.getUsername()).password(INITIAL_PASSWORD))
                .andReturn().getRequest().getSession(false);
    }
}
