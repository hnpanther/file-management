package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.support.DatabaseSupport;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Where the application sends people: before signing in, straight after signing in, when they lack
 * a permission, and on the way out.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AuthenticationRedirectTest extends DatabaseSupport {

    private static final String SAVED_REQUEST = "SPRING_SECURITY_SAVED_REQUEST";

    @Autowired
    private MockMvc mockMvc;

    private static UserDetailsImpl principal(PermissionEnum... permissions) {
        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(1);
        userDetails.setUsername("tester");
        userDetails.setPassword("irrelevant");
        userDetails.setEnabled(1);
        userDetails.setState(0);
        userDetails.setLoginType(0);
        userDetails.setPermissions(List.of(permissions));
        return userDetails;
    }

    // ---------------------------------------------------------------- not signed in

    @Test
    void anonymousLandingGoesToThePublicLibrary() throws Exception {
        mockMvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/files/public-files"));
    }

    @Test
    void anonymousCanReachThePublicLibrary() throws Exception {
        mockMvc.perform(get("/files/public-files").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());
    }

    /**
     * Spring Security 7 sends a context-relative redirect here; Spring Security 6 sent the absolute
     * "http://localhost/login". Relative is the better behaviour behind a reverse proxy, so the
     * expectation moved rather than the configuration.
     */
    @Test
    void anonymousRequestForAProtectedPageIsSentToLogin() throws Exception {
        mockMvc.perform(get("/users").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    // ---------------------------------------------------------------- scripts get a status, people get the page

    /**
     * The same endpoint, two callers (issue 77). A person navigating is sent to the login page; a
     * page's script - jQuery's header, or a plain {@code fetch} that asks for JSON - gets a 401 it
     * can act on. Both in one test so the distinction, not just one side of it, is what is pinned.
     */
    @Test
    void anExpiredSessionIs401ForAScriptAndTheLoginPageForAPerson() throws Exception {
        mockMvc.perform(get("/resource/general-tags")
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Location"));

        mockMvc.perform(get("/resource/general-tags").accept(MediaType.APPLICATION_JSON))
                // a fetch that asks only for JSON is a script even without jQuery's header
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/users").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));

        mockMvc.perform(get("/users"))
                // no Accept header at all is a person, or a tool acting as one
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    // ---------------------------------------------------------------- what gets replayed after login

    @Test
    void aPageNavigationIsRememberedForAfterLogin() throws Exception {
        HttpSession session = mockMvc.perform(get("/users").accept(MediaType.TEXT_HTML))
                .andReturn().getRequest().getSession(false);

        assertThat(session).isNotNull();
        assertThat(session.getAttribute(SAVED_REQUEST))
                .as("a real page navigation should be replayed after signing in")
                .isNotNull();
    }

    @Test
    void anAjaxCallIsNotRememberedForAfterLogin() throws Exception {
        HttpSession session = mockMvc.perform(get("/resource/general-tags")
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andReturn().getRequest().getSession(false);

        Object saved = session == null ? null : session.getAttribute(SAVED_REQUEST);
        assertThat(saved)
                .as("signing in must not dump the user on a JSON endpoint")
                .isNull();
    }

    @Test
    void aStaticAssetIsNotRememberedForAfterLogin() throws Exception {
        HttpSession session = mockMvc.perform(get("/css/app.css"))
                .andReturn().getRequest().getSession(false);

        Object saved = session == null ? null : session.getAttribute(SAVED_REQUEST);
        assertThat(saved).isNull();
    }

    // ---------------------------------------------------------------- signed in

    @Test
    void staffLandOnTheFileList() throws Exception {
        mockMvc.perform(get("/").with(user(principal(PermissionEnum.GET_ALL_FILE_INFO_PAGE))).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/files/file-info"));
    }

    @Test
    void adminsLandOnTheFileList() throws Exception {
        mockMvc.perform(get("/").with(user(principal(PermissionEnum.ADMIN))).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/files/file-info"));
    }

    @Test
    void aUserWithoutFileListAccessLandsOnThePublicLibraryInsteadOfA403() throws Exception {
        mockMvc.perform(get("/").with(user(principal())).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/files/public-files"));
    }

    @Test
    void theLoginPageRedirectsSomeoneWhoIsAlreadySignedIn() throws Exception {
        mockMvc.perform(get("/login").with(user(principal(PermissionEnum.ADMIN))).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void theLoginPageRendersForAnonymousVisitors() throws Exception {
        mockMvc.perform(get("/login").accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- denied and signed out

    @Test
    void missingPermissionGivesA403RatherThanA200ErrorPage() throws Exception {
        mockMvc.perform(get("/users").with(user(principal())).accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutReturnsToTheLoginPageWithItsConfirmation() throws Exception {
        mockMvc.perform(post("/logout").with(csrf()).with(user(principal(PermissionEnum.ADMIN))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?logout"));
    }

    @Test
    void aLinkSignsNobodyOutAndAnEndedSessionIsNoError() throws Exception {
        // From another site, say (issue 161): the way out is a form's.
        mockMvc.perform(get("/logout").with(user(principal(PermissionEnum.ADMIN)))).andExpect(redirectedUrl("/"));
        var session = new org.springframework.mock.web.MockHttpSession();
        mockMvc.perform(post("/logout").session(session).with(user(principal(PermissionEnum.ADMIN)))).andExpect(status().isForbidden());
        // Nothing left to sign out of, and no token to send with it.
        mockMvc.perform(post("/logout")).andExpect(redirectedUrl("/login?logout"));
        assertThat(mockMvc.perform(get("/files/public-files").with(user(principal(PermissionEnum.ADMIN)))).andReturn()
                .getResponse().getContentAsString()).contains("action=\"/logout\" method=\"post\"").doesNotContain("href=\"/logout\"");
    }
}
