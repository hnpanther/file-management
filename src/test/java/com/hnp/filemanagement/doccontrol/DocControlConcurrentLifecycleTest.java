package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsServiceImpl;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentOrder;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService.RevisionDTO;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.support.StorageRootSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.support.TestDatabases;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Each HTTP request and competing decision commits independently, so use a private database. */
@SpringBootTest(properties = "filemanagement.folder-access.enabled=true")
@AutoConfigureMockMvc
@DirtiesContext
class DocControlConcurrentLifecycleTest extends StorageRootSupport {
    private static final PostgreSQLContainer<?> DATABASE = TestDatabases.startPrivatePostgres();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @AfterAll
    static void stopDatabase() {
        DATABASE.stop();
    }

    @Autowired private DataInitializer initializer;
    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private UserDetailsServiceImpl login;
    @Autowired private AppSettingService settings;
    @Autowired private OrgUnitService units;
    @Autowired private ControlledDocumentService documents;
    @Autowired private ControlledDocumentListService lists;
    @Autowired private WorkTaskService tasks;
    @Autowired private NotificationService alerts;
    @Autowired private DocxTemplateEngine word;

    private record Person(int id, UserDetails principal) {}
    private String doc;
    private String path;
    private Person author;

    private Person account(Integer unitId, String... names) {
        User account = TestData.user();
        var assigned = new HashSet<Role>();
        for (String name : names) assigned.add(roles.findByRoleNameIgnoreCase(name).orElseThrow());
        account.setRoles(assigned);
        account.setOrgUnitId(unitId);
        users.saveAndFlush(account);
        return new Person(account.getId(), login.loadUserByUsername(account.getUsername()));
    }

    private MockMultipartFile file(String text) throws Exception {
        return new MockMultipartFile("documentFile", "policy.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                word.createSimpleRtlDocx(text, "Policy", Map.of(), null, null));
    }

    private String submit(Person actor, AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
        return mvc.perform(request.with(user(actor.principal())).with(csrf()))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeCount(1))
                .andExpect(flash().attributeExists("dcSuccess")).andReturn().getResponse().getRedirectedUrl();
    }

    private RevisionDTO revision() {
        return documents.listRevisions(doc, author.id()).getFirst();
    }

    private void inbox(Person actor, int size) {
        assertThat(tasks.countOpenInbox(actor.id())).as("counter for user %s", actor.id()).isEqualTo(size);
        assertThat(tasks.listInbox(actor.id())).as("tasks for user %s", actor.id()).hasSize(size);
    }

    private void unread(Person actor, long count) {
        assertThat(alerts.unreadCount(actor.id())).as("alerts for user %s", actor.id()).isEqualTo(count);
    }

    private void open(Person actor) throws Exception {
        mvc.perform(get(path).with(user(actor.principal()))).andExpect(status().isOk());
        unread(actor, 0);
    }

    private boolean vote(CyclicBarrier ready, Person person, String rev, boolean approve) throws Exception {
        String step = documents.listPendingApprovalsForUser(person.id()).getFirst().stepExternalId();
        ready.await(15, TimeUnit.SECONDS);
        try {
            documents.decideApprovalStep(doc, rev, step, approve, "decision", person.id());
            return true;
        } catch (BusinessException alreadyDecided) {
            return false;
        }
    }

    private void race(Person first, Person second, boolean approve, int expected) throws Exception {
        var ready = new CyclicBarrier(2);
        String rev = revision().externalId();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> vote(ready, first, rev, approve));
            var b = pool.submit(() -> vote(ready, second, rev, approve));
            assertThat(List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)))
                    .filteredOn(Boolean::booleanValue).hasSize(expected);
        }
        for (var person : List.of(first, second)) {
            inbox(person, 0);
            unread(person, 0);
            assertThat(documents.listPendingApprovalsForUser(person.id())).isEmpty();
        }
    }

    @Test
    @DisplayName("Nine accounts return, correct, review concurrently and publish two independent revisions")
    void committedWorkflow() throws Exception {
        initializer.initialize();
        Person admin = account(null, "ADMIN");
        settings.createAndSelectDocControlRootFolder("Quality", admin.id());
        int unit = units.create("OPS", "Operations", null, admin.id()).id();
        author = account(unit, "USER");
        Person lead = account(null, "USER", "DOC_CONTROL_MANAGER");
        Person backup = account(null, "USER", "DOC_CONTROL_MANAGER");
        Person a = account(null, "USER");
        Person b = account(null, "USER");
        Person c = account(null, "USER");
        Person d = account(null, "USER");
        Person outsider = account(null, "USER");
        path = submit(author, multipart("/document-control/documents").file(file("Initial")).param("documentType", "WI")
                .param("ownerUnitId", Integer.toString(unit)).param("title", "Inspection"));
        doc = path.substring(path.lastIndexOf('/') + 1);
        RevisionDTO original = revision();
        assertThat(original.status()).isEqualTo("DRAFT");
        String root = path + "/revisions/" + original.externalId();
        mvc.perform(get(path).with(user(outsider.principal()))).andExpect(status().isForbidden());
        mvc.perform(post(root + "/publish").with(user(author.principal())).with(csrf())).andExpect(status().isForbidden());
        submit(author, post(root + "/send-to-control"));
        mvc.perform(post(root + "/submit").with(user(author.principal())).with(csrf()))
                .andExpect(status().isForbidden());
        for (Person manager : List.of(lead, backup)) {
            inbox(manager, 1);
            unread(manager, 1);
        }
        inbox(admin, 0);
        unread(admin, 0);
        open(lead);
        String[] people = {"" + a.id(), "" + b.id(), "" + c.id(), "" + d.id()};
        for (int cycle = 1; cycle <= 2; cycle++) {
            submit(lead, post(root + "/submit").param("approverUserIds", people)
                    .param("approverRoles", "A", "B", "C", "D").param("approverStages", "1", "1", "2", "2")
                    .param("approverStageRules", "ANY", "ANY", "ALL", "ALL"));
            assertThat(revision().reviewCycle()).isEqualTo(cycle);
            inbox(backup, 0);
            unread(backup, 0);
            for (Person reviewer : List.of(a, b)) {
                inbox(reviewer, 1);
                unread(reviewer, 1);
            }
            inbox(c, 0);
            unread(c, 0);
            if (cycle == 1) {
                race(a, b, false, 1);
                inbox(lead, 1);
                inbox(backup, 1);
                unread(backup, 1);
                open(lead);
                submit(lead, post(root + "/return-draft").param("reason", "Correct policy"));
                inbox(backup, 0);
                unread(backup, 0);
                inbox(author, 1);
                open(author);
                submit(author, multipart(root + "/update-draft").file(file("Fixed")));
                assertThat(revision().fileRef().fileInfoId()).isNotEqualTo(original.fileRef().fileInfoId());
                assertThat(revision().fileRef().version()).isOne();
                assertThat(revision().externalId()).isEqualTo(original.externalId());
                submit(author, post(root + "/send-to-control"));
                inbox(author, 0);
                open(lead);
                assertThat(revision().previousRoute()).hasSize(4);
            }
        }
        race(a, b, true, 1);
        inbox(c, 1);
        inbox(d, 1);
        open(c);
        race(c, d, true, 2);
        assertThat(revision().status()).isEqualTo("APPROVED");
        for (var manager : List.of(lead, backup)) {
            inbox(manager, 1);
            unread(manager, 1);
        }
        mvc.perform(get("/document-control/inbox").with(user(c.principal()))).andExpect(status().isOk())
                .andExpect(content().string(containsString(doc)));
        open(backup);
        mvc.perform(post(root + "/publish").with(user(c.principal())).with(csrf())).andExpect(status().isForbidden());
        submit(backup, post(root + "/publish"));
        inbox(lead, 0);
        unread(lead, 0);
        assertThat(revision().status()).isEqualTo("EFFECTIVE");
        open(author);
        submit(author, multipart(path + "/revisions").file(file("Successor")).param("changeSummary", "New draft"));
        RevisionDTO successor = revision();
        assertThat(successor.revisionNumber()).isEqualTo(2);
        assertThat(successor.status()).isEqualTo("DRAFT");
        assertThat(lists.allApproved(author.id(), new ControlledDocumentListService.Filter(null, null, unit, null), ControlledDocumentOrder.CODE))
                .extracting(ControlledDocumentService.ControlledDocumentDTO::effectiveRevisionExternalId)
                .containsExactly(original.externalId());
        assertThat(lists.allApproved(outsider.id(), new ControlledDocumentListService.Filter(null, null, null, null), ControlledDocumentOrder.CODE)).isEmpty();
        assertThat(documents.listRevisions(doc, c.id())).extracting(RevisionDTO::externalId)
                .containsExactly(original.externalId());
        String next = path + "/revisions/" + successor.externalId();
        mvc.perform(get(next + "/download").with(user(c.principal()))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(user(c.principal()))).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("New draft"))));
        submit(author, post(next + "/send-to-control"));
        open(backup);
        submit(backup, post(next + "/submit").param("approvalMode", "PARALLEL")
                .param("approverUserIds", people).param("approverStages", "1", "1", "2", "2")
                .param("approverStageRules", "ALL", "ALL", "ANY", "ANY"));
        for (Person reviewer : List.of(a, b, c, d)) inbox(reviewer, 1);
        race(c, d, true, 1);
        assertThat(revision().status()).isEqualTo("IN_REVIEW");
        race(a, b, true, 2);
        assertThat(revision().status()).isEqualTo("APPROVED");
        submit(lead, post(next + "/publish"));
        assertThat(documents.listRevisions(doc, author.id())).extracting(RevisionDTO::status)
                .containsExactly("EFFECTIVE", "SUPERSEDED");
        assertThat(lists.allApproved(author.id(), new ControlledDocumentListService.Filter(null, null, unit, null), ControlledDocumentOrder.CODE))
                .extracting(ControlledDocumentService.ControlledDocumentDTO::effectiveRevisionExternalId)
                .containsExactly(successor.externalId());
        for (Person person : List.of(admin, author, lead, backup, a, b, c, d, outsider)) inbox(person, 0);
        unread(admin, 0);
        unread(outsider, 0);
        unread(backup, 0);
    }
}
