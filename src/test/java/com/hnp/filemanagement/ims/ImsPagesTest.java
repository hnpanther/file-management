package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.security.UserDetailsServiceImpl;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.web.ImsProgress;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Every page of the IMS module, opened at every stage of its record as the person at the desk goes through it: only
 * by the forms the pages hold, the next step always the one the page offers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ImsPagesTest extends DatabaseSupport {

    /** A key with no text, a state shown as its code, and an expression left unread. */
    private static final Pattern UNWRITTEN = Pattern.compile(
            "\\?\\?[a-zA-Z_.]+|\\[\\[[#$]|>\\s*(ims\\.[a-z.]+|[A-Z]{3,}(_[A-Z]+)+|DRAFT|OPEN|PLANNED|ACTIVE)\\s*<");

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private UserDetailsServiceImpl userDetails;
    @Autowired private AppSettingService settings;
    @Autowired private OrgUnitService units;
    @Autowired private ImsControlledDocumentService documents;
    @Autowired private DocxTemplateEngine docx;
    @Autowired private com.hnp.filemanagement.ims.port.ImsDocumentPort port;
    @Autowired private ImsProgress progress;
    @Autowired private EntityManager entityManager;
    @Autowired private JdbcTemplate jdbc;

    private UserDetailsImpl admin;
    private int unit;

    @BeforeEach
    void setUp() {
        Role role = roles.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roles.save(TestData.role(FixedRole.ADMIN.roleName())));
        admin = person(role, null);
        int seq = TestData.nextSequence();
        settings.createAndSelectImsRootFolder("IMS_PAGES_" + seq, admin.getId());
        unit = units.create("PGS" + seq, "واحد صفحه " + seq, null, admin.getId()).id();
        entityManager.flush();
    }

    @Test
    @DisplayName("The lists, the inbox and the settings open with nothing in them and for a reader who may only read")
    void emptyPages() throws Exception {
        Role role = new Role();
        role.setRoleName("IMS_PAGES_READER_" + TestData.nextSequence());
        Set<Permission> held = new HashSet<>();
        for (PermissionEnum permission : List.of(PermissionEnum.IMS_DASHBOARD_PAGE, PermissionEnum.IMS_INBOX_PAGE,
                PermissionEnum.IMS_APPROVED_DOCS_PAGE, PermissionEnum.IMS_DOCUMENT_PAGE, PermissionEnum.IMS_AUDIT_PAGE,
                PermissionEnum.IMS_CAPA_PAGE)) {
            held.add(permissions.findByPermissionName(permission).orElseGet(() -> {
                Permission created = new Permission();
                created.setPermissionName(permission);
                return permissions.save(created);
            }));
        }
        role.setPermissions(held);
        UserDetailsImpl reader = person(roles.save(role), unit);
        for (String page : List.of("/ims", "/ims/inbox", "/ims/documents", "/ims/approved-documents", "/ims/templates",
                "/ims/audits", "/ims/capa")) {
            assertThat(open(page, reader)).as(page).doesNotContain("name=\"title\"");
            open(page + "?q=zzzz-nothing", admin);
        }
        for (String page : List.of("/ims/settings/org-units", "/ims/settings/standards", "/ims/settings/lookups")) {
            open(page, admin);
        }
        assertThat(open("/ims/documents?status=DRAFT&documentType=WI&sort=title&unitId=" + unit, admin))
                .contains("aria-current=\"page\"").contains("value=\"" + unit + "\" selected");
    }

    @Test
    @DisplayName("A CAPA case goes from its form to closed by the steps its own page offers")
    void capaCase() throws Exception {
        String page = send(post("/ims/capa").param("caseType", "NONCONFORMITY").param("severity", "MAJ").param("priority", "HIGH")
                .param("title", "نشت روغن").param("problemStatement", "نشت در پمپ").param("ownerUnitId", "" + unit)
                .param("ownerUserId", "").param("dueDate", ""));
        page = step(page, "SUBMITTED", null);
        page = step(page, "UNDER_REVIEW", null);
        page = step(page, "ACTION_REQUIRED", null);
        send(post(page + "/root-causes").param("method", "5-WHY").param("analysisText", "فرسودگی"));
        send(post(page + "/tasks").param("title", "تعویض واشر").param("assigneeUserId", "").param("verifierUserId", "")
                .param("dueDate", "").param("priority", "MEDIUM").param("description", ""));
        String task = jdbc.queryForObject("SELECT external_id FROM work_task WHERE title = 'تعویض واشر'", String.class);
        assertThat(open("/ims/inbox", admin)).contains("/ims/tasks/" + task + "/submit");
        send(post("/ims/tasks/{id}/submit", task).param("note", "انجام شد").param("returnTo", page));
        // Nobody verifies their own work, so the page does not offer it to them.
        assertThat(open(page, admin)).doesNotContain("/ims/tasks/" + task + "/verify");
        UserDetailsImpl executor = admin;
        admin = person(roles.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseThrow(), null);
        assertThat(open(page, admin)).contains("/ims/tasks/" + task + "/verify");
        send(post("/ims/tasks/{id}/verify", task).param("approved", "true").param("note", "").param("returnTo", page));
        admin = executor;
        page = step(page, "PENDING_VERIFICATION", null);
        page = step(page, "PENDING_EFFECTIVENESS", null);
        assertThat(open(page, admin)).contains(page + "/effectiveness\"");
        send(post(page + "/effectiveness").param("decision", "EFFECTIVE").param("scorePercent", "90").param("criteria", "").param("notes", "خوب"));
        String closed = open(page, admin);
        assertThat(closed).contains("ims-step is-done").doesNotContain("is-current").doesNotContain(page + "/tasks\"")
                .contains("value=\"REOPENED\"");
        open("/ims/capa?view=closed", admin);
        open("/ims", admin);
    }

    @Test
    @DisplayName("A file is attached to a CAPA case by the picker's own answer, and one that is no such answer is refused")
    void capaEvidence() throws Exception {
        String page = send(post("/ims/capa").param("caseType", "IMPROVEMENT").param("title", "بهبود").param("problemStatement", "شرح"));
        document("شاهد پرونده");
        entityManager.flush();
        entityManager.clear();
        String found = mvc.perform(get("/ims/capa/files").param("q", "").with(user(admin))).andReturn().getResponse().getContentAsString();
        var id = Pattern.compile("\"(\\d+:\\d+)\"").matcher(found);
        assertThat(id.find()).as(found).isTrue();
        send(post(page + "/links").param("file", id.group(1)).param("purpose", "EVIDENCE").param("note", "عکس"));
        assertThat(open(page, admin)).contains("/files/file-info/" + id.group(1).split(":")[0]).contains("عکس");
        send(post(page + "/links").param("file", "x:1").param("purpose", "EVIDENCE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ims_document_link WHERE subject_type = 'CAPA_CASE'", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("A programme, its session, findings and report open at every stage, and cancelling asks for a reason")
    void auditProgramme() throws Exception {
        String programme = send(post("/ims/audits").param("title", "ممیزی سالانه").param("auditType", "INTERNAL").param("jalaliYear", "")
                .param("ownerUnitId", "" + unit).param("coordinatorUserId", "").param("plannedStartDate", "").param("plannedEndDate", ""));
        assertThat(open(programme, admin)).contains("value=\"CANCELLED\"").contains("name=\"reason\"");
        String session = send(post(programme + "/sessions").param("title", "ممیزی تولید").param("auditedUnitId", "" + unit)
                .param("leadAuditorUserId", "").param("standardEditionId", "").param("plannedDate", ""));
        programme = step(programme, "SUBMITTED", "programme");
        programme = step(programme, "APPROVED", "programme");
        programme = step(programme, "IN_PROGRESS", "programme");
        session = step(session, "IN_PROGRESS", "session");
        send(post(session + "/findings").param("findingType", "MAJ").param("title", "نبود سابقه").param("description", "سابقه دیده نشد").param("clauseId", ""));
        String finding = jdbc.queryForObject("SELECT external_id FROM ims_finding WHERE title = 'نبود سابقه'", String.class);
        String name = session.substring(session.lastIndexOf('/') + 1);
        assertThat(open(session, admin)).contains("/ims/audits/findings/" + finding + "/submit");
        send(post("/ims/audits/findings/{id}/submit", finding).param("sessionExternalId", name));
        send(post("/ims/audits/findings/{id}/review", finding).param("sessionExternalId", name).param("approve", "false").param("note", "کامل نیست"));
        assertThat(open(session, admin)).contains("کامل نیست");
        send(post("/ims/audits/findings/{id}/submit", finding).param("sessionExternalId", name));
        send(post("/ims/audits/findings/{id}/review", finding).param("sessionExternalId", name).param("approve", "true").param("note", ""));
        assertThat(open(session, admin)).contains("/ims/audits/findings/" + finding + "/open-capa");
        open(send(post("/ims/audits/findings/{id}/open-capa", finding).param("sessionExternalId", name)), admin);
        session = step(session, "REVIEW_PENDING", "session");
        session = step(session, "REPORT_APPROVED", "session");
        session = step(session, "COMPLETED", "session");
        assertThat(open(session, admin)).doesNotContain(session + "/findings\"");
        step(programme, "COMPLETED", "programme");
        open("/ims/audits", admin);
    }

    @Test
    @DisplayName("A document's page shows the one action of its stage, from the draft to the next revision")
    void documentStages() throws Exception {
        String page = "/ims/documents/" + document("دستورالعمل صفحه");
        assertThat(open(page, admin)).contains("/send-to-ims\"").doesNotContain("/publish\"").doesNotContain(page + "/revisions\"");
        String revision = jdbc.queryForObject("SELECT external_id FROM ims_document_revision ORDER BY id DESC LIMIT 1", String.class);
        String at = page + "/revisions/" + revision;
        send(post(at + "/send-to-ims").param("note", ""));
        assertThat(open(page, admin)).contains("imsStageApproverBuilder()").contains("/return-draft\"").doesNotContain("/send-to-ims\"");
        send(post(at + "/submit").param("approverStages", "1").param("approverStageRules", "ALL")
                .param("approverUserIds", "" + admin.getId()).param("approverRoles", "تأییدکننده").param("approvalMode", "SEQUENTIAL"));
        assertThat(open("/ims/inbox", admin)).contains("/decide\"");
        String waiting = open(page, admin);
        assertThat(waiting).contains("/decide\"").contains("/approvers/add\"").contains("/replace\"").contains("/remove\"");
        String decide = Pattern.compile("action=\"([^\"]+/decide)\"").matcher(waiting).results().findFirst().orElseThrow().group(1);
        send(post(decide).param("approved", "true").param("comment", ""));
        String after = open(page, admin);
        if (after.contains(at + "/approve\"")) {
            send(post(at + "/approve"));
            after = open(page, admin);
        }
        assertThat(after).contains(at + "/publish\"");
        send(post(at + "/publish").param("stampSignatures", "true"));
        assertThat(open(page, admin)).contains(page + "/revisions\"").contains("/obsolete\"").doesNotContain("/publish\"");
        open("/ims/approved-documents?allUnits=true", admin);
        send(post(page + "/revisions").param("changeSummary", "اصلاح بند ۲"));
        assertThat(open(page, admin)).contains("اصلاح بند ۲").contains("/update-draft\"").contains("/hand-over\"");
    }

    @Test
    @DisplayName("A form is designed, published and filled in without anybody writing JSON")
    void formTemplate() throws Exception {
        String page = send(post("/ims/templates").param("templateKey", "FR_PAGES_" + TestData.nextSequence()).param("title", "صورتجلسه")
                .param("documentType", "FR").param("ownerUnitId", "").param("description", ""));
        String schema = """
                {"fields":[{"key":"place","label":"محل","type":"text","required":true},
                {"key":"day","label":"روز","type":"jalali_date","required":false},
                {"key":"kind","label":"گونه","type":"select","required":false,"options":["عادی","فوری"]},
                {"key":"done","label":"پایان","type":"checkbox","required":false},
                {"key":"people","label":"حاضران","type":"repeating_group","required":false,"columns":[
                {"key":"name","label":"نام","type":"text","required":false},{"key":"post","label":"سمت","type":"text","required":false}]}]}""";
        send(post(page + "/schema").param("schemaJson", schema));
        String version = Pattern.compile("versions/([^/\"]+)/starter").matcher(open(page, admin)).results().findFirst().orElseThrow().group(1);
        byte[] word = mvc.perform(get("/ims/templates/versions/{v}/starter.docx", version).with(user(admin))).andReturn().getResponse().getContentAsByteArray();
        var upload = multipart(page + "/versions/" + version + "/docx").file(new MockMultipartFile("docxFile", "f.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, word));
        send(upload);
        open(page, admin);
        send(post(page + "/versions/" + version + "/publish"));
        String ready = open(page, admin);
        assertThat(ready).contains("data-keys=\"name,post\"").contains("name=\"group_people\"").contains("name=\"field_place\"")
                .contains("data-key=\"v_name\"");
        send(post(page + "/submit").param("title", "صورتجلسهٔ یک").param("field_place", "دفتر").param("field_day", "").param("field_kind", "فوری")
                .param("controlledDocumentId", "").param("group_people", "[{\"name\":\"نمونه\",\"post\":\"مدیر\"}]"));
        assertThat(open("/ims/templates", admin)).contains("صورتجلسهٔ یک");
    }

    @Test
    @DisplayName("A role's access may be given to one unit without the units below it")
    void grantOfOneUnitOnly() throws Exception {
        Role role = roles.save(TestData.role("IMS_PAGES_GRANT_" + TestData.nextSequence()));
        entityManager.flush();
        assertThat(open("/ims/settings/org-units", admin)).contains("<option value=\"false\"");
        send(post("/ims/settings/org-units/grants").param("roleId", "" + role.getId()).param("orgUnitId", "" + unit)
                .param("verb", "READ").param("includeBelow", "false"));
        assertThat(units.listGrants()).anyMatch(g -> g.roleId() == role.getId() && !g.includeBelow());
        open("/ims/settings/org-units", admin);
        send(post("/ims/settings/standards").param("code", "ISO P").param("title", "کیفیت"));
        int standard = jdbc.queryForObject("SELECT id FROM ims_standard WHERE code = 'ISO P'", Integer.class);
        send(post("/ims/settings/standards/editions").param("standardId", "" + standard).param("editionCode", "2015").param("title", "ویرایش"));
        send(post("/ims/settings/holidays").param("holidayDate", "2027-03-21").param("title", "نوروز"));
        assertThat(open("/ims/settings/standards", admin)).contains("ISO P");
        assertThat(open("/ims/settings/lookups", admin)).contains("نوروز");
    }

    @Test
    @DisplayName("A document's page asks as many statements for ten revisions as for two")
    void revisionsAreReadTogether() throws Exception {
        String two = document("دو نسخه");
        String ten = document("ده نسخه");
        copyRevisions(two, 2);
        copyRevisions(ten, 10);
        assertThat(documents.listRevisions(ten, admin.getId())).hasSize(10).allMatch(r -> r.fileRef() != null && r.fileRef().accessible());
        assertThat(statements(ten)).isEqualTo(statements(two));
    }

    @Test
    @DisplayName("The search of a list is answered by its trigram index")
    void searchUsesItsIndex() {
        jdbc.execute("SET LOCAL enable_seqscan = off");
        jdbc.execute("SET LOCAL enable_indexscan = off");
        for (String table : List.of("ims_controlled_document", "ims_action_case", "ims_audit_programme")) {
            assertThat(String.join("\n", jdbc.queryForList("EXPLAIN SELECT r.* FROM " + table
                    + " r WHERE r.search_key LIKE '%کمپرسور%' ESCAPE '\\'", String.class))).contains("search_key_trgm");
        }
    }

    @Test
    @DisplayName("The row of steps marks what is behind, what is now and what is ahead")
    void steps() {
        assertThat(progress.of("REVISION", "IN_REVIEW")).extracting(ImsProgress.Step::mark)
                .containsExactly("done", "done", "current", "next", "next");
        assertThat(progress.of("CAPA", "CLOSED")).extracting(ImsProgress.Step::mark).containsOnly("done");
        assertThat(progress.of("SESSION", "CANCELLED")).isEmpty();
    }

    /** Takes the step the record's page offers, and gives the page back. */
    private String step(String page, String to, String kind) throws Exception {
        assertThat(open(page, admin)).as("the step to " + to).contains("name=\"targetStatus\" value=\"" + to + "\"");
        send(post(page + "/transition").param("targetStatus", to));
        return page;
    }

    private String open(String page, UserDetailsImpl who) throws Exception {
        entityManager.flush();
        entityManager.clear();
        var response = mvc.perform(get(page).with(user(who))).andReturn().getResponse();
        assertThat(response.getStatus()).as(page).isEqualTo(200);
        String html = response.getContentAsString();
        assertThat(html).as(page + " ends").endsWith("</html>\n");
        var unwritten = UNWRITTEN.matcher(html.substring(html.indexOf("<main"), html.indexOf("</main>")));
        assertThat(unwritten.results().map(java.util.regex.MatchResult::group).toList()).as("codes shown on " + page).isEmpty();
        return html;
    }

    /** Sends one of the page's forms; what it was redirected to. A refusal is a failure here. */
    private String send(MockHttpServletRequestBuilder form) throws Exception {
        return sent(form.with(csrf()).with(user(admin)));
    }

    @Test
    @DisplayName("A Word file that unpacks to more than is worked on in memory is kept and handed out, whole or in part, and not stamped")
    void largeWordFile() throws Exception {
        byte[] large = unpackingTo(DocxTemplateEngine.MAX_BYTES + 1);
        String code = "WI-LARGE-" + TestData.nextSequence();
        var document = documents.registerLegacyEffectiveDocument("WI", code, "بزرگ", unit, "Rev-01", java.time.LocalDate.now(), 12,
                com.hnp.filemanagement.ims.core.domain.ImsConfidentiality.ORDINARY, "large.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(large), admin.getId());
        entityManager.flush();
        entityManager.clear();
        String revision = "/ims/documents/" + document.externalId() + "/revisions/" + document.effectiveRevisionExternalId();
        assertThat(mvc.perform(get(revision + "/download").with(user(admin))).andReturn().getResponse().getContentAsByteArray())
                .isEqualTo(large);
        var part = mvc.perform(get(revision + "/download").header("Range", "bytes=10-19").with(user(admin))).andReturn().getResponse();
        assertThat(part.getStatus()).isEqualTo(206);
        assertThat(part.getContentAsByteArray()).isEqualTo(java.util.Arrays.copyOfRange(large, 10, 20));

        assertThatThrownBy(() -> documents.generateSignedDocx(document.externalId(), document.effectiveRevisionExternalId(), admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("ims.document.error.wordTooLarge"));
        int file = jdbc.queryForObject("SELECT file_details_id FROM ims_document_revision WHERE external_id = ?", Integer.class,
                document.effectiveRevisionExternalId());
        assertThatThrownBy(() -> port.readControlledRevision(file, admin.getId(), large.length - 1)).isInstanceOf(InvalidDataException.class);
        assertThat(port.readControlledRevision(file, admin.getId(), large.length)).isEqualTo(large);
    }

    /** A Word file of a few kilobytes that is far larger once it is unpacked. */
    private byte[] unpackingTo(int bytes) throws java.io.IOException {
        var out = new java.io.ByteArrayOutputStream();
        try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(
                docx.createSimpleRtlDocx("large", "v1", Map.of("a", "b"), null, null)));
             var zip = new java.util.zip.ZipOutputStream(out)) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                in.transferTo(zip);
            }
            zip.putNextEntry(new java.util.zip.ZipEntry("word/media/image1.bmp"));
            zip.write(new byte[bytes]);
        }
        return out.toByteArray();
    }

    private String send(org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder form) throws Exception {
        return sent(form.with(csrf()).with(user(admin)));
    }

    private String sent(org.springframework.test.web.servlet.RequestBuilder form) throws Exception {
        var result = mvc.perform(form).andReturn();
        if (!"x:1".equals(result.getRequest().getParameter("file"))) {
            assertThat(result.getFlashMap().get("imsError")).as(result.getRequest().getRequestURI()).isNull();
        }
        assertThat(result.getResponse().getStatus()).as(result.getRequest().getRequestURI()).isEqualTo(302);
        return result.getResponse().getRedirectedUrl();
    }

    private String document(String title) throws Exception {
        byte[] bytes = docx.createSimpleRtlDocx(title, "v1", Map.of("a", "b"), null, null);
        return documents.createWithUpload("WI", null, title, unit, "f" + TestData.nextSequence() + ".docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(bytes), 12,
                com.hnp.filemanagement.ims.core.domain.ImsConfidentiality.ORDINARY, admin.getId()).externalId();
    }

    private void copyRevisions(String document, int upTo) {
        entityManager.flush();
        jdbc.update("""
                INSERT INTO ims_document_revision (external_id, document_id, revision_number, revision_label, status,
                                                   file_details_id, created_by_user_id, created_at)
                SELECT gen_random_uuid()::text, r.document_id, v, 'Rev-' || v, 'SUPERSEDED', r.file_details_id,
                       r.created_by_user_id, r.created_at
                FROM ims_document_revision r JOIN ims_controlled_document d ON d.id = r.document_id
                     CROSS JOIN generate_series(2, ?) v WHERE d.external_id = ?""", upTo, document);
        entityManager.clear();
    }

    private long statements(String document) {
        Statistics statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        boolean on = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        entityManager.clear();
        statistics.clear();
        try {
            documents.listRevisions(document, admin.getId());
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(on);
        }
    }

    private UserDetailsImpl person(Role role, Integer orgUnit) {
        User user = TestData.user();
        user.setEnabled(1);
        user.setOrgUnitId(orgUnit);
        user.setRoles(new HashSet<>(Set.of(role)));
        users.saveAndFlush(user);
        return (UserDetailsImpl) userDetails.loadUserByUsername(user.getUsername());
    }
}
