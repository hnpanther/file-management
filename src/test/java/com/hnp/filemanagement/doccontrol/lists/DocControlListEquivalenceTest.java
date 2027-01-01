package com.hnp.filemanagement.doccontrol.lists;

import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlScopeService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination.PageSlice;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocument;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService.ControlledDocumentDTO;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentOrder;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentRevision;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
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
 * every record is judged here one by one by {@link DocControlScopeService#canRead} - the rule a record's own page is
 * opened by - and the lists are compared with that, for random units, grants, clearances, authors and searches.
 */
@ServiceIntegrationTest
@Import(DocControlListData.class)
class DocControlListEquivalenceTest extends DatabaseSupport {

    private static final List<String> SEARCHES = Arrays.asList(null, "", "  ", "کمپرسور", "كمپرسور", "کمپرسور ۱", "روش‌ اجرایی", "pr-1",
            "WI", "واحد 2", "واحد۲", "ACTIVE", "active", "100%", "a_b", "\\", "|", "پیدا نمی‌شود", "nonconf", "INTERNAL");

    @Autowired private DocControlListData data;
    @Autowired private ControlledDocumentListService documents;
    @Autowired private DocControlScopeService scope;
    @Autowired private OrgUnitService units;
    @Autowired private DocControlIdentityPort identity;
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
        EnumSet<PermissionEnum> optional = EnumSet.of(PermissionEnum.DOC_CONTROL_COORDINATE, PermissionEnum.DOC_CONTROL_READ_CONFIDENTIAL,
                PermissionEnum.DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL, PermissionEnum.DOC_CONTROL_DOCUMENT_MANAGE, PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH);
        for (int i = 0; i < 14; i++) {
            EnumSet<PermissionEnum> held = EnumSet.of(PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE);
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
        List<ControlledDocument> all = new ArrayList<>();
        Map<Integer, LocalDate> inForce = new HashMap<>();
        for (int i = 0; i < 260; i++) {
            ControlledDocument d = new ControlledDocument();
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
        Comparator<ControlledDocument> registered =
                Comparator.comparing(ControlledDocument::getCreatedAt).thenComparing(ControlledDocument::getId);
        Comparator<ControlledDocument> effective = Comparator.<ControlledDocument, LocalDate>comparing(
                d -> inForce.get(d.getId()), Comparator.nullsFirst(Comparator.naturalOrder())).thenComparing(registered);
        Comparator<ControlledDocument> code = Comparator.comparing(ControlledDocument::getCode);

        for (int reader : people) {
            boolean everyPart = identity.isAdmin(reader) || identity.hasAuthority(reader, "DOC_CONTROL_DOCUMENT_MANAGE")
                    || identity.hasAuthority(reader, "DOC_CONTROL_DOCUMENT_PUBLISH");
            for (int i = 0; i < 5; i++) {
                String q = any(SEARCHES);
                String status = any(Arrays.asList(null, "", "ACTIVE", "draft", "UNKNOWN"));
                String type = any(Arrays.asList(null, null, "PR", "wi"));
                Integer unit = random.nextInt(3) == 0 ? any(unitIds) : null;
                var filter = new ControlledDocumentListService.Filter(q, status, unit, type);
                List<ControlledDocument> narrowed = all.stream()
                        .filter(d -> type == null || type.equalsIgnoreCase(d.getDocumentType()))
                        .filter(d -> unit == null || unit.equals(d.getOwnerUnitId()))
                        .filter(d -> found(q, d.getCode(), d.getTitle(), unitName(d.getOwnerUnitId()), d.getDocumentType(), d.getStatus()))
                        .toList();
                List<ControlledDocument> visible = narrowed.stream()
                        .filter(d -> canRead(reader, d.getOwnerUnitId(), d.getConfidentiality(),
                                everyPart || d.getCreatedByUserId() == reader)).toList();
                List<ControlledDocument> shown = visible.stream()
                        .filter(d -> status == null || status.isBlank() || status.equalsIgnoreCase(d.getStatus())).toList();

                assertPages(ids(shown, registered.reversed(), ControlledDocument::getId),
                        page -> documents.page(reader, filter, ControlledDocumentOrder.NEWEST, page, 29).slice(), ControlledDocumentDTO::id);
                assertThat(documents.all(reader, filter, ControlledDocumentOrder.OLDEST)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(shown, registered, ControlledDocument::getId));
                assertThat(documents.all(reader, filter, ControlledDocumentOrder.CODE)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(shown, code, ControlledDocument::getId));
                assertThat(documents.all(reader, filter, ControlledDocumentOrder.TITLE)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyInAnyOrderElementsOf(ids(shown, code, ControlledDocument::getId));
                assertThat(documents.counts(reader, filter)).isEqualTo(new ControlledDocumentListService.Counts(visible.size(),
                        visible.stream().filter(d -> d.getStatus().equals("ACTIVE")).count(),
                        visible.stream().filter(d -> d.getStatus().equals("DRAFT")).count(),
                        visible.stream().filter(d -> d.getStatus().equals("OBSOLETE")).count()));

                List<ControlledDocument> library = narrowed.stream().filter(d -> inForce.containsKey(d.getId()))
                        .filter(d -> canRead(reader, d.getOwnerUnitId(), d.getConfidentiality(), false)).toList();
                assertPages(ids(library, effective.reversed(), ControlledDocument::getId),
                        page -> documents.approvedPage(reader, filter, ControlledDocumentOrder.NEWEST, page, 29), ControlledDocumentDTO::id);
                assertThat(documents.allApproved(reader, filter, ControlledDocumentOrder.OLDEST)).extracting(ControlledDocumentDTO::id)
                        .containsExactlyElementsOf(ids(library, effective, ControlledDocument::getId));
            }
        }
    }

    @Test
    @DisplayName("Titles come in the order of the Persian alphabet, a page past the end is the last, and a page has a bound")
    void orderAndBounds() {
        for (String title : List.of("گیره", "کمپرسور", "پمپ", "بازرسی", "ژنراتور", "زنجیر", "چرخ", "جرثقیل", "لوله", "یاتاقان")) {
            ControlledDocument d = new ControlledDocument();
            d.setExternalId(UUID.randomUUID().toString());
            d.setCode("ORD-" + TestData.nextSequence());
            d.setTitle("ترتیبی " + title);
            d.setDocumentType("PR");
            d.setStatus("DRAFT");
            d.setCreatedByUserId(people.getFirst());
            d.setCreatedAt(moment());
            entityManager.persist(d);
        }
        var filter = new ControlledDocumentListService.Filter("ترتیبی", null, null, null);
        assertThat(documents.all(people.getFirst(), filter, ControlledDocumentOrder.TITLE))
                .extracting(d -> d.title().substring("ترتیبی ".length()))
                .containsExactly("بازرسی", "پمپ", "جرثقیل", "چرخ", "زنجیر", "ژنراتور", "کمپرسور", "گیره", "لوله", "یاتاقان");

        var past = documents.page(people.getFirst(), filter, ControlledDocumentOrder.TITLE, 99, 4).slice();
        assertThat(past.page()).isEqualTo(3);
        assertThat(past.items()).hasSize(2);
        assertThat(documents.page(people.getFirst(), filter, ControlledDocumentOrder.TITLE, -5, 1_000_000).slice().size()).isEqualTo(100);
    }

    @Test
    @DisplayName("A page of each list, and the dashboard's figures, ask as many statements for three hundred records as for two thousand")
    void statementsDoNotGrow() {
        var small = data.create(300);
        long before = statements(small.unitReader());
        var large = data.create(2000);
        assertThat(statements(large.unitReader())).isEqualTo(before);
        System.out.println("statements of the lists together: " + before);
    }

    private long statements(int reader) {
        Statistics statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        entityManager.flush();
        entityManager.clear();
        statistics.clear();
        try {
            assertThat(documents.page(reader, new ControlledDocumentListService.Filter("دستور", null, null, null), ControlledDocumentOrder.NEWEST, 1, 5)
                    .slice().items()).hasSize(5);
            assertThat(documents.approvedPage(reader, ControlledDocumentListService.Filter.NONE, ControlledDocumentOrder.TITLE, 1, 5).items()).hasSize(5);
            documents.counts(reader, ControlledDocumentListService.Filter.NONE);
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

    private ControlledDocumentRevision revision(ControlledDocument d) {
        ControlledDocumentRevision r = new ControlledDocumentRevision();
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
    private boolean canRead(int reader, Integer unit, Confidentiality level, boolean participant) {
        return answers.computeIfAbsent(Arrays.asList(reader, unit, level, participant),
                key -> scope.canRead(reader, unit, level, participant));
    }

    private String unitName(Integer id) {
        return id == null ? null : unitsById.get(id).name();
    }

    private Confidentiality level() {
        return any(List.of(Confidentiality.ORDINARY, Confidentiality.ORDINARY, Confidentiality.CONFIDENTIAL,
                Confidentiality.HIGHLY_CONFIDENTIAL));
    }

    /** Few distinct moments, so that the id decides between equals. */
    private Instant moment() {
        return Instant.now(clock).truncatedTo(ChronoUnit.DAYS).minus(random.nextInt(60), ChronoUnit.DAYS);
    }

    private <T> T any(List<T> values) {
        return values.get(random.nextInt(values.size()));
    }
}
