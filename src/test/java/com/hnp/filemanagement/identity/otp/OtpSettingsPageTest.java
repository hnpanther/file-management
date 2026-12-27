package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.monitoring.check.OtpCheck;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Setting the one-time code up (roadmap 13.23): the page and its order - saved, tested, on - a person's own switch and
 * what it asks for, and the number and the address on the user's form.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OtpSettingsPageTest extends DatabaseSupport {

    private static final String PAGE = "/settings/otp";

    @Autowired private MockMvc mockMvc;
    @Autowired private DataInitializer dataInitializer;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private OtpSettingService settings;
    @Autowired private OtpCheck check;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;

    private final FakeSender sender = new FakeSender();
    private User administrator;
    private User person;

    @BeforeEach
    void setUp() {
        dataInitializer.initialize();
        administrator = account("OtpAdmin", "ADMIN");
        person = account("OtpPerson", "USER");
    }

    @AfterEach
    void close() {
        sender.close();
    }

    @Test
    @DisplayName("every way to it asks ADMIN itself: every other permission there is does not open one of them")
    void administratorsOnly() throws Exception {
        UserDetailsImpl everythingElse = principal(person, Arrays.stream(PermissionEnum.values())
                .filter(permission -> permission != PermissionEnum.ADMIN).toList());
        for (MockHttpServletRequestBuilder request : List.of(get(PAGE), post(PAGE), post(PAGE + "/test"),
                post(PAGE + "/enabled").param("enabled", "true"), post("/users/" + person.getId() + "/otp").param("enabled", "true"))) {
            mockMvc.perform(request.with(user(everythingElse)).with(csrf())).andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("saved, tested, on - in that order; the header's value is encrypted and shown to nobody")
    void theOrder() throws Exception {
        asAdmin(get(PAGE)).andExpect(status().isOk()).andExpect(content().string(containsString("کد ورود شما: {code}")));
        asAdmin(post(PAGE + "/enabled").param("enabled", "true")).andExpect(flash().attributeExists("refused"));
        asAdmin(post(PAGE + "/test").param("testPhone", "09120000000")).andExpect(flash().attributeExists("refused"));

        save(sender.url(), "X-Api-Key", "very secret", "کد: {code}").andExpect(redirectedUrl(PAGE)).andExpect(flash().attributeExists("saved"));
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT header_value FROM otp_setting", String.class)).startsWith("v1:").doesNotContain("secret");
        asAdmin(get(PAGE)).andExpect(content().string(containsString("X-Api-Key")))
                .andExpect(content().string(not(containsString("very secret"))));
        asAdmin(post(PAGE + "/enabled").param("enabled", "true")).andExpect(flash().attributeExists("refused"));
        assertThat(settings.active()).isFalse();

        asAdmin(post(PAGE + "/test")).andExpect(flash().attributeExists("refused"));
        assertThat(sender.asked).as("nobody to send it to").isEmpty();
        sender.answer = 403;
        asAdmin(post(PAGE + "/test").param("testPhone", "09120000000")).andExpect(flash().attribute("refused", containsString("HTTP 403")));
        assertThat(settings.view().ready()).isFalse();
        sender.answer = 202;
        asAdmin(post(PAGE + "/test").param("testPhone", "۰۹۱۲۰۰۰۰۰۰۰")).andExpect(flash().attributeExists("saved"));
        assertThat(sender.last().header()).isEqualTo("very secret");
        assertThat(sender.last().body().get("phone").stringValue()).isEqualTo("09120000000");
        assertThat(sender.last().body().get("email").isNull()).isTrue();

        asAdmin(post(PAGE + "/enabled").param("enabled", "true")).andExpect(flash().attributeExists("saved"));
        assertThat(settings.active()).isTrue();
        entityManager.flush();
        assertThat(jdbc.queryForList("SELECT description FROM action_history WHERE entity_name = 'OtpSetting' ORDER BY id", String.class))
                .hasSize(3).allSatisfy(line -> assertThat(line).doesNotContain("secret").doesNotContain("127.0.0.1"));
    }

    @Test
    @DisplayName("while it is on, a new address is saved only once the service takes a test there; the text needs none")
    void changedWhileOn() throws Exception {
        on();
        sender.asked.clear();
        try (FakeSender another = new FakeSender()) {
            save(another.url(), "X-Api-Key", "", "کد: {code}").andExpect(status().isOk()).andExpect(content().string(containsString("id=\"warning_message\"")));
            assertThat(settings.view().url()).isEqualTo(sender.url());
            another.answer = 500;
            save(another.url(), "X-Api-Key", "", "کد: {code}", "09120000000").andExpect(content().string(containsString("HTTP 500")));
            assertThat(settings.view().url()).isEqualTo(sender.url());
            another.answer = 200;
            save(another.url(), "X-Api-Key", "", "کد: {code}", "09120000000").andExpect(redirectedUrl(PAGE));
            assertThat(another.last().header()).as("the value there was is kept").isEqualTo("very secret");
            assertThat(settings.view()).satisfies(view -> {
                assertThat(view.url()).isEqualTo(another.url());
                assertThat(view.enabled()).isTrue();
                assertThat(view.testedAt()).isNotNull();
            });
            int before = another.asked.size();
            save(another.url(), "X-Api-Key", "", "متن تازه {code}").andExpect(redirectedUrl(PAGE));
            assertThat(another.asked).hasSize(before);
        }
    }

    @Test
    @DisplayName("a changed address while it is off has to be tested again; what cannot be sent is refused")
    void refusedForms() throws Exception {
        on();
        asAdmin(post(PAGE + "/enabled").param("enabled", "false"));
        save(sender.url() + "?a=1", "X-Api-Key", "", "کد: {code}").andExpect(redirectedUrl(PAGE));
        assertThat(settings.view().ready()).isFalse();

        for (String url : List.of("", "sms.example.test", "ftp://sms.example.test/", "file:///etc/passwd", "http://user:pw@sms.example.test/")) {
            save(url, null, null, "کد: {code}").andExpect(content().string(containsString("id=\"warning_message\"")));
        }
        save(sender.url(), null, null, "بدون کد").andExpect(content().string(containsString("id=\"warning_message\"")));
        save(sender.url(), null, null, "{code}" + "x".repeat(1000)).andExpect(content().string(containsString("id=\"warning_message\"")));
        save(sender.url(), "Bad Name", "x", "{code}").andExpect(content().string(containsString("id=\"warning_message\"")));
        save(sender.url(), "Host", "x", "{code}").andExpect(content().string(containsString("id=\"warning_message\"")));
        save(sender.url(), "X-Other", "", "{code}").andExpect(content().string(containsString("id=\"warning_message\"")));
        save(sender.url(), "", "value of none", "{code}").andExpect(content().string(containsString("id=\"warning_message\"")))
                .andExpect(content().string(not(containsString("value of none"))));
        save(sender.url(), "", "", "{code}").andExpect(redirectedUrl(PAGE));
        assertThat(settings.view().headerValueSet()).isFalse();
    }

    @Test
    @DisplayName("a person's own: the installation's on first, then a number or an address; off at any time")
    void aPersons() throws Exception {
        forPerson(true).andExpect(flash().attribute("otpValid", false)).andExpect(flash().attribute("otpMessage", containsString("تنظیمات")));
        on();
        person.setPhoneNumber(null);
        person.setEmail(null);
        userRepository.saveAndFlush(person);
        forPerson(true).andExpect(flash().attribute("otpMessage", containsString("نه شماره تلفن دارد و نه ایمیل")));
        person.setEmail("only" + TestData.nextSequence() + "@example.test");
        userRepository.saveAndFlush(person);
        forPerson(true).andExpect(flash().attribute("otpValid", true));
        assertThat(person.isOtpEnabled()).isTrue();
        assertThat(settings.view().people()).isEqualTo(1);
        asAdmin(get("/users/" + person.getId())).andExpect(content().string(containsString("کد هم خواسته می‌شود")));

        asAdmin(post(PAGE + "/enabled").param("enabled", "false"));
        asAdmin(get("/users/" + person.getId())).andExpect(content().string(containsString("OTP سامانه خاموش است")));
        forPerson(false).andExpect(flash().attribute("otpValid", true));
        assertThat(person.isOtpEnabled()).isFalse();
    }

    @Test
    @DisplayName("the form: a number and an address are optional, unique without case, and an edit keeps the address")
    void theUserForm() throws Exception {
        String email = "Mail" + TestData.nextSequence() + "@Example.test";
        edit("", email, administrator, List.of(PermissionEnum.ADMIN)).andExpect(content().string(containsString("id=\"success_message\"")));
        assertThat(person.getPhoneNumber()).isNull();
        assertThat(person.getEmail()).isEqualTo(email);
        asAdmin(get("/users/" + person.getId() + "/edit")).andExpect(content().string(containsString(email)));

        edit("۰۹۱۲۳۴۵۶۷۸۹", "", administrator, List.of(PermissionEnum.ADMIN)).andExpect(content().string(containsString("id=\"success_message\"")));
        assertThat(person.getPhoneNumber()).isEqualTo("09123456789");
        assertThat(person.getEmail()).isNull();

        User other = account("OtpOther", "USER");
        other.setEmail("taken" + TestData.nextSequence() + "@example.test");
        userRepository.saveAndFlush(other);
        for (String[] refused : new String[][]{{"", other.getEmail().toUpperCase()}, {other.getPhoneNumber(), ""}, {"123", ""}, {"", "no address"}}) {
            edit(refused[0], refused[1], administrator, List.of(PermissionEnum.ADMIN)).andExpect(content().string(containsString("id=\"warning_message\"")));
        }
        assertThat(person.getPhoneNumber()).isEqualTo("09123456789");
        // Two people without either: an empty field is no value to be unique.
        other.setEmail(null);
        other.setPhoneNumber(null);
        userRepository.saveAndFlush(other);
        edit("", "", administrator, List.of(PermissionEnum.ADMIN)).andExpect(content().string(containsString("id=\"success_message\"")));
        entityManager.flush();
    }

    @Test
    @DisplayName("where a person's codes go: changed by an administrator only, and never both taken away")
    void whereTheCodesGo() throws Exception {
        on();
        edit("09123456789", "", administrator, List.of(PermissionEnum.ADMIN));
        forPerson(true).andExpect(flash().attribute("otpValid", true));
        User clerk = account("OtpClerk", "USER");

        edit("09999999990", "", clerk, List.of(PermissionEnum.SAVE_UPDATED_USER)).andExpect(content().string(containsString("فقط مدیر سامانه")));
        assertThat(person.getPhoneNumber()).isEqualTo("09123456789");
        edit("09123456789", "", clerk, List.of(PermissionEnum.SAVE_UPDATED_USER)).andExpect(content().string(containsString("id=\"success_message\"")));
        edit("", "", administrator, List.of(PermissionEnum.ADMIN)).andExpect(content().string(containsString("دست‌کم شماره تلفن یا ایمیل")));
        entityManager.flush();
        assertThatThrownBy(() -> jdbc.update("UPDATE app_user SET phone_number = NULL, email = NULL WHERE id = ?", person.getId()))
                .as("nor by any other way").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("the monitoring page: not in use, then on")
    void watched() throws Exception {
        assertThat(check.look(Instant.now()).readings()).singleElement().satisfies(reading -> assertThat(reading.text()).contains("خاموش"));
        on();
        assertThat(check.look(Instant.now()).problems()).isEmpty();
    }

    // ------------------------------------------------------------------ pieces

    private void on() throws Exception {
        sender.answer = 200;
        save(sender.url(), "X-Api-Key", "very secret", "کد: {code}").andExpect(redirectedUrl(PAGE));
        asAdmin(post(PAGE + "/test").param("testPhone", "09120000000")).andExpect(flash().attributeExists("saved"));
        asAdmin(post(PAGE + "/enabled").param("enabled", "true")).andExpect(flash().attributeExists("saved"));
        assertThat(settings.active()).isTrue();
    }

    private ResultActions save(String url, String headerName, String headerValue, String message) throws Exception {
        return save(url, headerName, headerValue, message, "");
    }

    private ResultActions save(String url, String headerName, String headerValue, String message, String testPhone) throws Exception {
        MockHttpServletRequestBuilder request = post(PAGE).param("url", url).param("message", message).param("testPhone", testPhone);
        if (headerName != null) {
            request.param("headerName", headerName).param("headerValue", headerValue);
        }
        return asAdmin(request);
    }

    private ResultActions forPerson(boolean enabled) throws Exception {
        return asAdmin(post("/users/" + person.getId() + "/otp").param("enabled", String.valueOf(enabled)))
                .andExpect(redirectedUrl("/users/" + person.getId()));
    }

    private ResultActions edit(String phone, String email, User by, List<PermissionEnum> permissions) throws Exception {
        return mockMvc.perform(post("/users/" + person.getId()).with(user(principal(by, permissions))).with(csrf())
                .param("id", String.valueOf(person.getId())).param("username", person.getUsername())
                .param("personelCode", "4321").param("nationalCode", person.getNationalCode())
                .param("firstName", "نام").param("lastName", "نام خانوادگی").param("phoneNumber", phone).param("email", email));
    }

    private ResultActions asAdmin(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(user(principal(administrator, List.of(PermissionEnum.ADMIN)))).with(csrf()));
    }

    private static UserDetailsImpl principal(User of, List<PermissionEnum> permissions) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(of.getId());
        principal.setUsername(of.getUsername());
        principal.setPassword("");
        principal.setEnabled(1);
        principal.setPermissions(permissions);
        return principal;
    }

    private User account(String name, String roleName) {
        Role role = roleRepository.findByRoleNameIgnoreCase(roleName).orElseThrow();
        User user = TestData.user();
        user.setUsername(name + TestData.nextSequence());
        user.setRoles(new LinkedHashSet<>(Set.of(role)));
        return userRepository.saveAndFlush(user);
    }
}
