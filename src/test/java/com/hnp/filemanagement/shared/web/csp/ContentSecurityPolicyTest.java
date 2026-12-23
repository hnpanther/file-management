package com.hnp.filemanagement.shared.web.csp;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.csp.CspProperties.Mode;
import com.hnp.filemanagement.support.DatabaseSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Which scripts a page may run, as the browser is told (roadmap 13.24). */
@SpringBootTest
@AutoConfigureMockMvc
class ContentSecurityPolicyTest extends DatabaseSupport {

    private static final String HEADER = "Content-Security-Policy";
    private static final Pattern NONCE = Pattern.compile("'nonce-([A-Za-z0-9+/=]{24})'");

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("a page may run this application's scripts and nothing put into it")
    void thePolicy() throws Exception {
        String policy = mockMvc.perform(get("/login")).andExpect(status().isOk()).andReturn()
                .getResponse().getHeader(HEADER);
        assertThat(policy).contains("default-src 'self'", "object-src 'none'", "base-uri 'self'",
                "form-action 'self'", "frame-ancestors 'none'", "report-uri /csp-report");
        String scripts = policy.replaceAll(".*script-src ([^;]*);.*", "$1");
        assertThat(NONCE.matcher(scripts).replaceAll("N")).isEqualTo("'self' N");
    }

    @Test
    @DisplayName("the page's own scripts carry the nonce of its header, another in the next answer")
    void theNonce() throws Exception {
        String first = nonceOf(mockMvc.perform(get("/settings/content-kinds").with(user(admin()))).andExpect(status().isOk()).andReturn());
        String second = nonceOf(mockMvc.perform(get("/settings/content-kinds").with(user(admin()))).andExpect(status().isOk()).andReturn());
        assertThat(first).isNotEqualTo(second);
    }

    private static UserDetailsImpl admin() {
        UserDetailsImpl admin = new UserDetailsImpl();
        admin.setId(1);
        admin.setUsername("admin");
        admin.setPassword("irrelevant");
        admin.setEnabled(1);
        admin.setState(0);
        admin.setLoginType(0);
        admin.setPermissions(List.of(PermissionEnum.ADMIN));
        return admin;
    }

    private static String nonceOf(MvcResult page) throws Exception {
        Matcher nonce = NONCE.matcher(page.getResponse().getHeader(HEADER));
        assertThat(nonce.find()).isTrue();
        assertThat(page.getResponse().getContentAsString()).contains("<script nonce=\"" + nonce.group(1) + "\">");
        return nonce.group(1);
    }

    @Test
    @DisplayName("report-only watches, off says nothing, and a download keeps its own stricter policy")
    void theModes() {
        assertThat(written(Mode.REPORT_ONLY, null).getHeaderNames())
                .containsExactly("Content-Security-Policy-Report-Only");
        assertThat(written(Mode.OFF, null).getHeaderNames()).isEmpty();
        assertThat(written(Mode.ENFORCE, "default-src 'none'").getHeaders(HEADER)).containsExactly("default-src 'none'");
        assertThat(new CspProperties(null).mode()).isEqualTo(Mode.ENFORCE);
    }

    private static MockHttpServletResponse written(Mode mode, String already) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        if (already != null) {
            response.setHeader(HEADER, already);
        }
        new ContentSecurityPolicy(new CspProperties(mode)).writeHeaders(new MockHttpServletRequest(), response);
        return response;
    }

    @Test
    @DisplayName("anybody may report, with no CSRF token and no session made; a long report is answered alike")
    void theReport() throws Exception {
        for (String body : new String[]{
                "{\"csp-report\":{\"effective-directive\":\"img-src\",\"blocked-uri\":\"data\"}}", "x".repeat(20_000), ""}) {
            mockMvc.perform(post("/csp-report").contentType("application/csp-report").content(body))
                    .andExpect(status().isNoContent())
                    .andExpect(request().sessionAttributeDoesNotExist("SPRING_SECURITY_CONTEXT"))
                    .andExpect(header().doesNotExist("Set-Cookie"));
        }
        mockMvc.perform(get("/csp-report")).andExpect(status().is4xxClientError());
    }
}
