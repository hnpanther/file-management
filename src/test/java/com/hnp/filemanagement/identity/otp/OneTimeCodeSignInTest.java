package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.signin.SignInRecorder;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.MutableClock;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Signing in with a one-time code after the password (roadmap 13.23), through the whole security chain and against a
 * sending service that really answers over HTTP.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(MutableClock.Config.class)
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {"filemanagement.auth.lockout.max-failed-attempts=4", "filemanagement.auth.lockout.lock-minutes=10"})
class OneTimeCodeSignInTest extends DatabaseSupport {

    private static final String PASSWORD = "the right password";
    private static final String SECRET = "sender-secret-value";

    @Autowired private MockMvc mockMvc;
    @Autowired private DataInitializer dataInitializer;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BCryptPasswordEncoder passwordEncoder;
    @Autowired private OtpSettingService settings;
    @Autowired private UserOtpService userOtp;
    @Autowired private OtpHealth health;
    @Autowired private SessionRegistry sessionRegistry;
    @Autowired private SignInRecorder recorder;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private MutableClock clock;

    private final FakeSender sender = new FakeSender();
    private User administrator;
    private User person;

    @BeforeEach
    void setUp() {
        dataInitializer.initialize();
        administrator = account("OtpAdmin", "ADMIN");
        person = account("OtpPerson", "USER");
        person.setPhoneNumber("09121230067");
        person.setEmail("person" + TestData.nextSequence() + "@example.test");
        userRepository.saveAndFlush(person);
        settings.save(new OtpSettingService.Form(sender.url(), "X-Api-Key", SECRET, "کاربر گرامی، کد ورود شما: {code}\nبا تشکر", null, null),
                administrator.getId());
        settings.test("09120000000", null, administrator.getId());
        settings.setEnabled(true, administrator.getId());
        userOtp.setEnabled(person.getId(), true, administrator.getId());
        userRepository.flush();
        sender.asked.clear();
    }

    @AfterEach
    void close() {
        sender.close();
    }

    @Test
    @DisplayName("the password alone signs nobody in; the code does, with a session of a new id, registered and recorded")
    void bothSteps(CapturedOutput output) throws Exception {
        MockHttpSession before = new MockHttpSession();
        String visitorsId = before.getId();
        MvcResult first = mockMvc.perform(post("/login").session(before).param("username", person.getUsername())
                        .param("password", PASSWORD).with(csrf()))
                .andExpect(redirectedUrl("/login/code")).andExpect(unauthenticated()).andReturn();
        MockHttpSession half = (MockHttpSession) first.getRequest().getSession(false);
        String halfId = half.getId();
        assertThat(halfId).isNotEqualTo(visitorsId);
        assertThat(registeredSessions()).as("nobody is signed in yet").isZero();

        FakeSender.Asked asked = sender.last();
        assertThat(sender.asked).hasSize(1);
        assertThat(asked.method()).isEqualTo("POST");
        assertThat(asked.header()).isEqualTo(SECRET);
        assertThat(asked.contentType()).startsWith("application/json");
        assertThat(asked.body().propertyNames()).containsExactly("phone", "content", "email", "personelCode", "type");
        assertThat(asked.body().get("phone").stringValue()).isEqualTo("09121230067");
        assertThat(asked.body().get("email").stringValue()).isEqualTo(person.getEmail());
        assertThat(asked.body().get("personelCode").stringValue()).isEqualTo(String.valueOf(person.getPersonelCode()));
        assertThat(asked.body().get("type").stringValue()).isEqualTo("opt");
        assertThat(asked.body().get("content").stringValue()).startsWith("کاربر گرامی").endsWith("با تشکر").contains(asked.code());

        // Between the two steps every page is a visitor's.
        mockMvc.perform(get("/files/explorer").session(half)).andExpect(redirectedUrl("/login"));
        mockMvc.perform(get("/login/code").session(half)).andExpect(status().isOk())
                .andExpect(content().string(containsString("*******0067")))
                .andExpect(content().string(not(containsString("09121230067"))))
                .andExpect(content().string(not(containsString(person.getEmail()))))
                .andExpect(content().string(not(containsString(asked.code()))));

        MvcResult second = code(half, asked.code()).andExpect(authenticated().withUsername(person.getUsername())).andReturn();
        assertThat(second.getResponse().getRedirectedUrl()).as("the page asked for in between").contains("/files/explorer");
        assertThat(half.getId()).isNotEqualTo(halfId);
        assertThat(registeredSessions()).isEqualTo(1);
        mockMvc.perform(get("/login/code").session(half)).andExpect(redirectedUrl("/"));

        assertThat(events()).containsExactly("CODE_SENT", "SIGNED_IN");
        assertThat(output.getAll()).doesNotContain(asked.code()).doesNotContain(SECRET);
    }

    @Test
    @DisplayName("a code typed in Persian digits, spaced, is the code")
    void persianDigits() throws Exception {
        MockHttpSession half = password();
        StringBuilder typed = new StringBuilder();
        for (char digit : sender.last().code().toCharArray()) {
            typed.append((char) ('\u06F0' + (digit - '0'))).append(typed.length() == 3 ? " " : "");
        }
        code(half, typed.toString()).andExpect(authenticated().withUsername(person.getUsername()));
    }

    @Test
    @DisplayName("a code is one browser's only with its password: without one there is no step to take")
    void noPassword() throws Exception {
        password();
        code(new MockHttpSession(), sender.last().code()).andExpect(redirectedUrl("/login?codeAgain")).andExpect(unauthenticated());
        mockMvc.perform(get("/login/code")).andExpect(redirectedUrl("/login"));
        mockMvc.perform(post("/login/code/resend").with(csrf())).andExpect(redirectedUrl("/login?codeAgain"));
        mockMvc.perform(post("/login/code").param("code", "000000")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("wrong codes lock the name as wrong passwords do, and the right password in between clears nothing")
    void wrongCodesLock() throws Exception {
        MockHttpSession half = password();
        String right = sender.last().code();
        code(half, wrong(right)).andExpect(redirectedUrl("/login/code?wrong")).andExpect(unauthenticated());
        code(half, wrong(right)).andExpect(redirectedUrl("/login/code?wrong"));
        mockMvc.perform(get("/login/code?wrong").session(half)).andExpect(content().string(containsString("id=\"code-wrong\"")));

        half = password("/login/code?already");
        assertThat(sender.asked).as("no second message within the minute").hasSize(1);
        code(half, wrong(right)).andExpect(redirectedUrl("/login/code?wrong"));
        code(half, wrong(right)).andExpect(redirectedUrl("/login?locked"));
        code(half, right).andExpect(redirectedUrl("/login?codeAgain"));
        mockMvc.perform(post("/login").param("username", person.getUsername()).param("password", PASSWORD).with(csrf()))
                .andExpect(redirectedUrl("/login?locked"));

        clock.advance(Duration.ofMinutes(11));
        code(password(), sender.last().code()).andExpect(authenticated().withUsername(person.getUsername()));
        recorder.flush();
        assertThat(jdbc.queryForList("SELECT reason FROM sign_in_event WHERE username = ? AND reason IS NOT NULL ORDER BY id",
                String.class, person.getUsername()))
                .containsExactly("WRONG_CODE", "WRONG_CODE", "WRONG_CODE", "LOCKED_NOW", "LOCKED");
    }

    @Test
    @DisplayName("a code whose two minutes are over asks for another; the one before it is good no more")
    void anotherCode() throws Exception {
        MockHttpSession half = password();
        String first = sender.last().code();
        mockMvc.perform(post("/login/code/resend").session(half).with(csrf())).andExpect(redirectedUrl("/login/code?already"));
        clock.advance(Duration.ofSeconds(121));
        code(half, first).andExpect(redirectedUrl("/login/code?gone"));
        mockMvc.perform(post("/login/code/resend").session(half).with(csrf())).andExpect(redirectedUrl("/login/code?resent"));
        assertThat(sender.asked).hasSize(2);
        code(half, sender.last().code()).andExpect(authenticated().withUsername(person.getUsername()));

        half = password();
        clock.advance(Duration.ofMinutes(11));
        code(half, sender.last().code()).andExpect(redirectedUrl("/login?codeAgain"));
    }

    @Test
    @DisplayName("a service that refuses, redirects or is not there lets nobody in, and is told of on the monitoring page")
    void notSent() throws Exception {
        for (int answer : new int[]{500, 401, 302}) {
            sender.answer = answer;
            password("/login?codeNotSent");
        }
        assertThat(sender.asked).as("asked once each, no redirect followed").hasSize(3);
        assertThat(health.failuresInARow()).isEqualTo(3);
        sender.close();
        password("/login?codeNotSent");
        assertThat(events()).containsOnly("SIGN_IN_FAILED");
        mockMvc.perform(get("/login?codeNotSent")).andExpect(content().string(containsString("id=\"login-code-not-sent\"")));
    }

    @Test
    @DisplayName("the administrator switches codes off: a password is enough, a sign-in half done starts again, and on again asks again")
    void switchedOff() throws Exception {
        MockHttpSession half = password();
        String sent = sender.last().code();
        settings.setEnabled(false, administrator.getId());
        userRepository.flush();

        code(half, sent).andExpect(redirectedUrl("/login?codeAgain")).andExpect(unauthenticated());
        mockMvc.perform(post("/login").param("username", person.getUsername()).param("password", PASSWORD).with(csrf()))
                .andExpect(authenticated().withUsername(person.getUsername()));
        assertThat(userRepository.findById(person.getId()).orElseThrow().isOtpEnabled()).as("their own switch stays").isTrue();

        clock.advance(Duration.ofMinutes(2));
        settings.setEnabled(true, administrator.getId());
        userRepository.flush();
        password();
    }

    @Test
    @DisplayName("an account disabled, or a password changed, between the two steps does not sign in")
    void changedMeanwhile() throws Exception {
        MockHttpSession half = password();
        person.setPassword(passwordEncoder.encode("another password"));
        userRepository.saveAndFlush(person);
        code(half, sender.last().code()).andExpect(redirectedUrl("/login?codeAgain"));

        person.setPassword(passwordEncoder.encode(PASSWORD));
        userRepository.saveAndFlush(person);
        clock.advance(Duration.ofMinutes(2));
        half = password();
        person.setEnabled(0);
        userRepository.saveAndFlush(person);
        code(half, sender.last().code()).andExpect(redirectedUrl("/login?error")).andExpect(unauthenticated());
    }

    @Test
    @DisplayName("somebody whose own switch is off signs in as ever, and a wrong password never sends a message")
    void othersAsEver() throws Exception {
        User other = account("OtpOther", "USER");
        mockMvc.perform(post("/login").param("username", other.getUsername()).param("password", PASSWORD).with(csrf()))
                .andExpect(redirectedUrl("/")).andExpect(authenticated().withUsername(other.getUsername()));
        mockMvc.perform(post("/login").param("username", person.getUsername()).param("password", "wrong").with(csrf()))
                .andExpect(redirectedUrl("/login?error"));
        assertThat(sender.asked).isEmpty();
    }

    @Test
    @DisplayName("the network drive: open until the person is asked for a code, then refused at once, the remembered password too")
    void theDrive() throws Exception {
        User driver = account("OtpDrive", "ADMIN");
        mockMvc.perform(get("/dav/").with(httpBasic(driver.getUsername(), PASSWORD))).andExpect(status().is(not(401)));
        userOtp.setEnabled(driver.getId(), true, administrator.getId());
        userRepository.flush();
        mockMvc.perform(get("/dav/").with(httpBasic(driver.getUsername(), PASSWORD))).andExpect(status().isUnauthorized());
        assertThat(sender.asked).as("a drive sends no message").isEmpty();
        recorder.flush();
        assertThat(jdbc.queryForList("SELECT channel || ':' || reason FROM sign_in_event WHERE username = ?", String.class,
                driver.getUsername())).contains("DAV:CODE_REQUIRED");

        settings.setEnabled(false, administrator.getId());
        userRepository.flush();
        mockMvc.perform(get("/dav/").with(httpBasic(driver.getUsername(), PASSWORD))).andExpect(status().is(not(401)));
    }

    // ------------------------------------------------------------------ pieces

    private MockHttpSession password() throws Exception {
        return password("/login/code");
    }

    private MockHttpSession password(String then) throws Exception {
        return (MockHttpSession) mockMvc.perform(post("/login").param("username", person.getUsername())
                        .param("password", PASSWORD).with(csrf()))
                .andExpect(redirectedUrl(then)).andExpect(unauthenticated()).andReturn().getRequest().getSession(false);
    }

    private ResultActions code(MockHttpSession session, String code) throws Exception {
        return mockMvc.perform(post("/login/code").session(session).param("code", code).with(csrf()).with(request -> {
            // As a browser's is: its cookie names the session. A mock request says it does not, and Spring then leaves the id.
            request.setRequestedSessionIdValid(true);
            return request;
        }));
    }

    private static String wrong(String right) {
        return right.equals("111111") ? "222222" : "111111";
    }

    private long registeredSessions() {
        return sessionRegistry.getAllPrincipals().stream()
                .filter(principal -> principal instanceof com.hnp.filemanagement.identity.security.UserDetailsImpl user
                        && user.getUsername().equals(person.getUsername()))
                .mapToLong(principal -> sessionRegistry.getAllSessions(principal, false).size()).sum();
    }

    private java.util.List<String> events() {
        recorder.flush();
        return jdbc.queryForList("SELECT event FROM sign_in_event WHERE username = ? ORDER BY id", String.class, person.getUsername());
    }

    private User account(String name, String roleName) {
        Role role = roleRepository.findByRoleNameIgnoreCase(roleName).orElseThrow();
        User user = TestData.user();
        user.setUsername(name + TestData.nextSequence());
        user.setPassword(passwordEncoder.encode(PASSWORD));
        user.setLoginType(1);
        user.setRoles(new java.util.LinkedHashSet<>(Set.of(role)));
        return userRepository.saveAndFlush(user);
    }
}
