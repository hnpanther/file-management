package com.hnp.filemanagement.ims.lists;

import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditProgramme;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsActionCase;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.web.ImsPagination.PageSlice;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocument;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService.ControlledDocumentDTO;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentOrder;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentRevision;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The IMS lists give in SQL exactly the records, the order and the pages their rules give in Java (roadmap 8.24):
 * every record is judged here one by one by {@link ImsScopeService#canRead} - the rule a record's own page is
 * opened by - and the lists are compared with that, for random units, grants, clearances, authors and searches.
 */
@ServiceIntegrationTest
@Import(ImsListData.class)
class ImsListEquivalenceTest extends DatabaseSupport {

    private static final List<String> SEARCHES = Arrays.asList(null, "", "  ", "کمپرسور", "كمپرسور", "کمپرسور ۱", "روش‌ اجرایی", "pr-1",
            "WI", "واحد 2", "واحد۲", "ACTIVE", "active", "100%", "a_b", "\\", "|", "پیدا نمی‌شود", "nonconf", "INTERNAL");

    @Autowired private ImsListData data;
    @Autowired private ImsDocumentListService documents;
    @Autowired private ImsCapaService capa;
    @Autowired private ImsAuditService audits;
    @Autowired private ImsScopeService scope;
    @Autowired private OrgUnitService units;
    @Autowired private ImsIdentityPort identity;
    @Autowired private RoleRepository roles;
    @Autowired private EntityManager entityManager;
    @Autowired private Clock clock;

    private final Random random = new Random(20261223);
    private final List<Integer> unitIds = new ArrayList<>();
    private final List<Integer> people = new ArrayList<>();
    private final Map<List<Object>, Boolean> answers = new HashMap<>();
    private Map<Integer, OrgUnitService.OrgUnitDTO> unitsById;

    @BeforeEach
    void setUp() {
        int seq = TestData.nextSequence();
        int admin = data.person(roles.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roles.save(TestData.role(FixedRole.ADMIN.roleName()))), null);
        for (int i = 0; i < 12; i++) {
            Integer parent = i < 3 ? null : unitIds.get(random.nextInt(unitIds.size()));
            unitIds.add(units.create("EQ" + seq + "_" + i, "واحد " + i, parent, admin).id());
        }
        unitsById = units.mapAll();
        people.add(admin);
        EnumSet<PermissionEnum> optional = EnumSet.of(PermissionEnum.IMS_COORDINATE, PermissionEnum.IMS_READ_CONFIDENTIAL,
                PermissionEnum.IMS_READ_HIGHLY_CONFIDENTIAL, PermissionEnum.IMS_DOCUMENT_MANAGE, PermissionEnum.IMS_DOCUMENT_PUBLISH);
        for (int i = 0; i < 14; i++) {
            EnumSet<PermissionEnum> held = EnumSet.of(PermissionEnum.IMS_DOCUMENT_PAGE);
            optional.stream().filter(p -> random.nextInt(4) == 0).forEach(held::add);
            var role = data.role("EQ_" + seq + "_" + i, held);
            people.add(data.person(role, random.nextInt(3) == 0 ? null : any(unitIds)));
            unitIds.stream().filter(u -> random.nextInt(6) == 0)
                    .forEach(u -> units.addGrant(role.getId(), u, random.nextBoolean(), random.nextBoolean() ? "READ" : "WRITE", admin));
        }
    }

    @Test
    @DisplayName("Documents: scope, filters, search, orders and pages are those of the rules")
    void documents() {
        List<ImsControlledDocument> all = new ArrayList<>();
        Map<Integer, LocalDate> inForce = new HashMap<>();
        for (int i = 0; i < 260; i++) {
            ImsControlledDocument d = new ImsControlledDocument();
            d.setExternalId(UUID.randomUUID().toString());
            d.setCode(any(List.of("PR-", "WI-", "a_b-")) + i + "-" + TestData.nextSequence());
            d.setTitle(any(List.of("کمپرسور ۱", "كمپرسور", "روش اجرایي", "پمپ 100%", "چک‌لیست", "گزارش", "ایمنی", "بازرسی \\")) + " " + random.nextInt(40));
            d.setDocumentType(any(List.of("PR", "WI", "FR")));
            d.setStatus(any(List.of("ACTIVE", "ACTIVE", "DRAFT", "OBSOLETE")));
            d.setOwnerUnitId(random.nextInt(10) == 0 ? null : any(unitIds));
            d.setConfidentiality(level());
            d.setCreatedByUserId(any(people));
            d.setCreatedAt(moment());
            entityManager.persist(d);
            all.add(d);
            // An active document whose first revision is still on its way is in no library.
            if (d.getStatus().equals("ACTIVE") && random.nextInt(8) != 0) {
                inForce.put(d.getId(), revision(d).getEffectiveFrom());
            }
        }
        Comparator<ImsControlledDocument> registered =
                Comparator.comparing(ImsControlledDocument::getCreatedAt).thenComparing(ImsControlledDocument::getId);
        Comparator<ImsControlledDocument> effective = Comparator.<ImsControlledDocument, LocalDate>comparing(
                d -> inForce.get(d.getId()), Comparator.nullsFirst(Comparator.naturalOrder())).thenComparing(registered);
        Comparator<ImsControlledDocument> code = Comparator.comparing(ImsControlledDocument::getCode);

        for (int reader : people) {
            boolean everyPart = identity.isAdmin(reader) || identity.hasAuthority(reader, "IMS_DOCUMENT_MANAGE")
                    || identity.hasAuthority(reader, "IMS_DOCUMENT_PUBLISH");
            for (int i = 0; i < 5; i++) {
                String q = any(SEARCHES);
                String status = any(Arrays.asList(null, "", "ACTIVE", "draft", "UNKNOWN"));
                String type = any(Arrays.asList(null, null, "PR", "wi"));
                Integer unit = random.nextInt(3) == 0 ? any(unitIds) : null;
                var filter = new ImsDocumentListService.Filter(q, status, unit, type);
                List<ImsControlledDocument> narrowed = all.stream()
                        .filter(d -> type == null || type.equalsIgnoreCase(d.getDocumentType()))
                        .filter(d -> unit == null || unit.equals(d.getOwnerUnitId()))
                        .filter(d -> found(q, d.getCode(), d.getTitle(), unitName(d.getOwnerUnitId()), d.getDocumentType(), d.getStatus()))
                        .toList();
                List<ImsControlledDocument> visible = narrowed.stream()
                        .filter(d -> canRead(reader, d.getOwnerUnitId(), d.getConfidentiality(),
                                everyPart || d.getCreatedByUserId() == reader)).toList();
                List<ImsControlledDocument> shown = visible.stream()
                        .filter(d -> status == null || status.isBlank() || status.equalsIgnoreCase(d.getStatus())).toList();

                assertPages(ids(shown, registered.reversed(), ImsControlledDocument::getId),
                        page -> documents.page(reader, filter, ImsDocumentOrder.NEWEST, page, 29).slice(), ControlledDocumentDTO::id);
                assertThat(documents.all(reader, filter, ImsDocumentOrder.OLDEST)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(shown, registered, ImsControlledDocument::getId));
                assertThat(documents.all(reader, filter, ImsDocumentOrder.CODE)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(shown, code, ImsControlledDocument::getId));
                assertThat(documents.all(reader, filter, ImsDocumentOrder.TITLE)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyInAnyOrderElementsOf(ids(shown, code, ImsControlledDocument::getId));
                assertThat(documents.counts(reader, filter)).isEqualTo(new ImsDocumentListService.Counts(visible.size(),
                        visible.stream().filter(d -> d.getStatus().equals("ACTIVE")).count(),
                        visible.stream().filter(d -> d.getStatus().equals("DRAFT")).count(),
                        visible.stream().filter(d -> d.getStatus().equals("OBSOLETE")).count()));

                List<ImsControlledDocument> library = narrowed.stream().filter(d -> inForce.containsKey(d.getId()))
                        .filter(d -> canRead(reader, d.getOwnerUnitId(), d.getConfidentiality(), false)).toList();
                assertPages(ids(library, effective.reversed(), ImsControlledDocument::getId),
                        page -> documents.approvedPage(reader, filter, ImsDocumentOrder.NEWEST, page, 29), ControlledDocumentDTO::id);
                assertThat(documents.allApproved(reader, filter, ImsDocumentOrder.OLDEST)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(library, effective, ImsControlledDocument::getId));
            }
        }
    }

    @Test
    @DisplayName("CAPA cases: scope, views, search and pages are those of the rules")
    void cases() {
        LocalDate today = LocalDate.now(clock);
        List<ImsActionCase> all = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            ImsActionCase c = new ImsActionCase();
            c.setExternalId(UUID.randomUUID().toString());
            c.setCode("CAPA-" + i + "-" + TestData.nextSequence());
            c.setTitle(any(List.of("نشتی كمپرسور", "گزارش ۱", "پمپ")) + " " + i);
            c.setCaseType(any(List.of("NONCONFORMITY", "IMPROVEMENT")));
            c.setProblemStatement("شرح");
            c.setStatus(any(List.of("DRAFT", "IN_PROGRESS", "CLOSED", "NO_ACTION_REQUIRED", "REOPENED")));
            c.setDueDate(random.nextInt(4) == 0 ? null : today.plusDays(random.nextInt(5) - 2));
            c.setOwnerUnitId(random.nextInt(10) == 0 ? null : any(unitIds));
            c.setConfidentiality(level());
            c.setOwnerUserId(any(people));
            c.setCreatedByUserId(any(people));
            c.setCreatedAt(moment());
            entityManager.persist(c);
            all.add(c);
        }
        List<String> searches = new ArrayList<>(SEARCHES);
        people.stream().limit(4).map(id -> identity.requireUser(id).username()).forEach(searches::add);
        Map<Integer, ImsIdentityPort.UserSummary> users = identity.findUsersById(people);
        Comparator<ImsActionCase> newest =
                Comparator.comparing(ImsActionCase::getCreatedAt).thenComparing(ImsActionCase::getId).reversed();
        for (int reader : people) {
            for (int i = 0; i < 5; i++) {
                String q = any(searches);
                Integer unit = random.nextInt(4) == 0 ? any(unitIds) : null;
                List<ImsActionCase> visible = all.stream()
                        .filter(c -> unit == null || unit.equals(c.getOwnerUnitId()))
                        .filter(c -> found(q, c.getCode(), c.getTitle(), unitName(c.getOwnerUnitId()), c.getCaseType(),
                                c.getStatus(), users.get(c.getOwnerUserId()).displayLabel()))
                        .filter(c -> canRead(reader, c.getOwnerUnitId(), c.getConfidentiality(),
                                c.getOwnerUserId() == reader || c.getCreatedByUserId() == reader)).toList();
                for (ImsCapaService.View view : ImsCapaService.View.values()) {
                    assertPages(ids(visible.stream().filter(c -> in(view, c, today)).toList(), newest, ImsActionCase::getId),
                            page -> capa.page(reader, new ImsCapaService.Filter(q, view, unit), page, 29).slice(),
                            ImsCapaService.ActionCaseDTO::id);
                }
                assertThat(capa.listVisible(reader, new ImsCapaService.Filter(q, ImsCapaService.View.ALL, unit)))
                        .allSatisfy(c -> assertThat(c.overdue()).isEqualTo(in(ImsCapaService.View.OVERDUE,
                                entityManager.find(ImsActionCase.class, c.id()), today))).hasSameSizeAs(visible);
            }
        }
    }

    @Test
    @DisplayName("Audit programmes: scope, search and pages are those of the rules")
    void programmes() {
        List<ImsAuditProgramme> all = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            ImsAuditProgramme p = new ImsAuditProgramme();
            p.setExternalId(UUID.randomUUID().toString());
            p.setCode("AP-" + i + "-" + TestData.nextSequence());
            p.setTitle(any(List.of("ممیزی كمپرسور", "ممیزی داخلی ۱")) + " " + i);
            p.setJalaliYear(1400 + random.nextInt(5));
            p.setAuditType(any(List.of("INTERNAL", "EXTERNAL")));
            p.setStatus(any(List.of("DRAFT", "APPROVED", "COMPLETED")));
            p.setOwnerUnitId(random.nextInt(10) == 0 ? null : any(unitIds));
            p.setConfidentiality(level());
            p.setCoordinatorUserId(any(people));
            p.setCreatedByUserId(any(people));
            p.setCreatedAt(moment());
            entityManager.persist(p);
            all.add(p);
        }
        Comparator<ImsAuditProgramme> latest =
                Comparator.comparing(ImsAuditProgramme::getJalaliYear).thenComparing(ImsAuditProgramme::getId).reversed();
        for (int reader : people) {
            for (int i = 0; i < 6; i++) {
                String q = any(SEARCHES);
                List<ImsAuditProgramme> visible = all.stream()
                        .filter(p -> found(q, p.getCode(), p.getTitle(), p.getAuditType(), p.getStatus(), unitName(p.getOwnerUnitId())))
                        .filter(p -> canRead(reader, p.getOwnerUnitId(), p.getConfidentiality(),
                                p.getCoordinatorUserId() == reader || p.getCreatedByUserId() == reader)).toList();
                assertPages(ids(visible, latest, ImsAuditProgramme::getId), page -> audits.programmes(reader, q, page, 29),
                        ImsAuditService.ProgrammeDTO::id);
            }
        }
    }

    @Test
    @DisplayName("Titles come in the order of the Persian alphabet, a page past the end is the last, and a page has a bound")
    void orderAndBounds() {
        for (String title : List.of("گیره", "کمپرسور", "پمپ", "بازرسی", "ژنراتور", "زنجیر", "چرخ", "جرثقیل", "لوله", "یاتاقان")) {
            ImsControlledDocument d = new ImsControlledDocument();
            d.setExternalId(UUID.randomUUID().toString());
            d.setCode("ORD-" + TestData.nextSequence());
            d.setTitle("ترتیبی " + title);
            d.setDocumentType("PR");
            d.setStatus("DRAFT");
            d.setCreatedByUserId(people.getFirst());
            d.setCreatedAt(moment());
            entityManager.persist(d);
        }
        var filter = new ImsDocumentListService.Filter("ترتیبی", null, null, null);
        assertThat(documents.all(people.getFirst(), filter, ImsDocumentOrder.TITLE))
                .extracting(d -> d.title().substring("ترتیبی ".length()))
                .containsExactly("بازرسی", "پمپ", "جرثقیل", "چرخ", "زنجیر", "ژنراتور", "کمپرسور", "گیره", "لوله", "یاتاقان");

        var past = documents.page(people.getFirst(), filter, ImsDocumentOrder.TITLE, 99, 4).slice();
        assertThat(past.page()).isEqualTo(3);
        assertThat(past.items()).hasSize(2);
        assertThat(documents.page(people.getFirst(), filter, ImsDocumentOrder.TITLE, -5, 1_000_000).slice().size()).isEqualTo(100);
    }

    @Test
    @DisplayName("A page of each list, and the dashboard's figures, ask as many statements for three hundred records as for two thousand")
    void statementsDoNotGrow() {
        var small = data.create(300, 300, 300);
        long before = statements(small.unitReader());
        var large = data.create(2000, 2000, 2000);
        assertThat(statements(large.unitReader())).isEqualTo(before);
        System.out.println("statements of the five lists together: " + before);
    }

    private long statements(int reader) {
        Statistics statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        entityManager.flush();
        entityManager.clear();
        statistics.clear();
        try {
            assertThat(documents.page(reader, new ImsDocumentListService.Filter("دستور", null, null, null), ImsDocumentOrder.NEWEST, 1, 5)
                    .slice().items()).hasSize(5);
            assertThat(documents.approvedPage(reader, ImsDocumentListService.Filter.NONE, ImsDocumentOrder.TITLE, 1, 5).items()).hasSize(5);
            assertThat(capa.page(reader, new ImsCapaService.Filter("CAPA", ImsCapaService.View.ALL, null), 1, 5).slice().items()).hasSize(5);
            assertThat(audits.programmes(reader, null, 1, 5).items()).hasSize(5);
            documents.counts(reader, ImsDocumentListService.Filter.NONE);
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    /** Every page in turn, and the page after the last - which is the last again. */
    private static <T> void assertPages(List<Integer> expected, IntFunction<PageSlice<T>> page, ToIntFunction<T> id) {
        List<Integer> seen = new ArrayList<>();
        PageSlice<T> slice = page.apply(1);
        assertThat(slice.totalItems()).isEqualTo(expected.size());
        for (int i = 1; i <= slice.totalPages(); i++) {
            slice = page.apply(i);
            slice.items().forEach(item -> seen.add(id.applyAsInt(item)));
        }
        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(slice.hasNext()).isFalse();
    }

    private static <T> List<Integer> ids(List<T> rows, Comparator<T> order, java.util.function.Function<T, Integer> id) {
        return rows.stream().sorted(order).map(id).toList();
    }

    private static boolean found(String q, String... fields) {
        String term = SearchKey.forSearch(q);
        return term.isEmpty() || Stream.of(fields).anyMatch(field -> SearchKey.forSearch(field).contains(term));
    }

    private static boolean in(ImsCapaService.View view, ImsActionCase c, LocalDate today) {
        boolean closed = List.of("CLOSED", "NO_ACTION_REQUIRED").contains(c.getStatus());
        return switch (view) {
            case ALL -> true;
            case OPEN -> !closed;
            case OVERDUE -> !closed && c.getDueDate() != null && today.isAfter(c.getDueDate());
            case CLOSED -> closed;
        };
    }

    private ImsDocumentRevision revision(ImsControlledDocument d) {
        ImsDocumentRevision r = new ImsDocumentRevision();
        r.setExternalId(UUID.randomUUID().toString());
        r.setDocumentId(d.getId());
        r.setRevisionNumber(1);
        r.setRevisionLabel("Rev-01");
        r.setStatus("EFFECTIVE");
        r.setEffectiveFrom(random.nextInt(6) == 0 ? null : LocalDate.of(2026, 1, 1).plusDays(random.nextInt(20)));
        r.setCreatedByUserId(d.getCreatedByUserId());
        r.setCreatedAt(d.getCreatedAt());
        entityManager.persist(r);
        return r;
    }

    /** The rule's own answer, asked once for each reader, unit, level and part: it is the slow one of the two. */
    private boolean canRead(int reader, Integer unit, ImsConfidentiality level, boolean participant) {
        return answers.computeIfAbsent(Arrays.asList(reader, unit, level, participant),
                key -> scope.canRead(reader, unit, level, participant));
    }

    private String unitName(Integer id) {
        return id == null ? null : unitsById.get(id).name();
    }

    private ImsConfidentiality level() {
        return any(List.of(ImsConfidentiality.ORDINARY, ImsConfidentiality.ORDINARY, ImsConfidentiality.CONFIDENTIAL,
                ImsConfidentiality.HIGHLY_CONFIDENTIAL));
    }

    /** Few distinct moments, so that the id decides between equals. */
    private Instant moment() {
        return Instant.now(clock).truncatedTo(ChronoUnit.DAYS).minus(random.nextInt(60), ChronoUnit.DAYS);
    }

    private <T> T any(List<T> values) {
        return values.get(random.nextInt(values.size()));
    }
}
