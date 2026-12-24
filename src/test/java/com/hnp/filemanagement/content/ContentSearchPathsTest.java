package com.hnp.filemanagement.content;

import com.hnp.filemanagement.content.ContentSearchSql.Path;
import com.hnp.filemanagement.content.ContentSearchSql.Plan;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Words asked of the whole file and its name (roadmap 11.7): what is found, in which order - and that every way
 * {@link PostgresContentSearch} may choose to answer gives the same results, whatever made it choose. The choice
 * depends on the archive's size, so here each way is taken by hand; {@code ContentSearchScaleTest} measures them.
 */
@ServiceIntegrationTest
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.content-search.enabled=true"})
class ContentSearchPathsTest extends DatabaseSupport {

    @Autowired
    private ContentSearchService search;
    @Autowired
    private PostgresContentSearch engine;
    @Autowired
    private ContentIndexer indexer;
    @Autowired
    private FileContentRepository repository;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    private int adminId;
    private Folder mine;
    private Folder other;
    /** A word no other test writes: letters alone, as a word is. */
    private String run;

    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        admin = userRepository.save(admin);
        adminId = admin.getId();
        Folder root = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        mine = FolderFixture.tag(folderRepository, root, admin, "M" + TestData.nextSequence());
        other = FolderFixture.tag(folderRepository, root, admin, "O" + TestData.nextSequence());
        run = word();
    }

    @Test
    @DisplayName("each word in the name or anywhere in the text: on two pages, or one of them in the name alone; every word still required")
    void theWholeFile() {
        int onTwoPages = file(run + "-الف", "قرارداد خرید", "عملیات حفاری");
        int oneInTheName = file(run + "-قرارداد", "عملیات حفاری");
        int inTheNameAlone = file(run + "-قرارداد-حفاری");
        int oneMissing = file(run + "-ب", "قرارداد خرید");

        assertThat(found(run + " قرارداد حفاری", "newest")).containsExactly(inTheNameAlone, oneInTheName, onTwoPages);
        assertThat(found(run + " قرارداد", "newest")).contains(oneMissing);
        assertThat(found(run + " قرارداد pdf", "newest")).as("the name with its extension").isEmpty();
        assertThat(found("\"" + run + "-قرارداد.txt\"", "newest")).as("a file's name as it is written").containsExactly(oneInTheName);
    }

    @Test
    @DisplayName("the best match: a name that holds everything, then a page that does, then words apart")
    void theOrder() {
        int apart = file("x" + run, "قرارداد خرید قرارداد", "عملیات حفاری حفاری");
        int onePage = file("y" + run, "قرارداد عملیات حفاری");
        int inTheName = file("z-قرارداد-حفاری-" + run, "متن دیگر");
        int apartAgain = file("w" + run, "قرارداد", "حفاری");

        assertThat(found(run + " قرارداد حفاری", "relevance")).startsWith(inTheName, onePage).containsExactlyInAnyOrder(
                inTheName, onePage, apart, apartAgain);
        var results = search.search(new ContentSearchService.SearchRequest(run + " قرارداد حفاری", null, null, null, null,
                List.of(), null, null, false, "relevance"), 0, 10, adminId).items();
        assertThat(results.getFirst().hit().nameMatched()).isTrue();
        assertThat(results.getFirst().pages()).as("its text holds none of them").isEmpty();
        assertThat(results.get(1).hit().nameMatched()).isFalse();
    }

    @Test
    @DisplayName("the pages shown: those that hold every word; where none does, those that hold some, the most of them first")
    void thePagesShown() {
        int file = file("p" + run, "قرارداد " + run, "حفاری " + run, "قرارداد حفاری", "قرارداد حفاری " + run, "دیگر");
        assertThat(pagesOf(run + " قرارداد حفاری", file)).containsExactly(4);
        int apart = file("q" + run, "قرارداد خرید", "حفاری", "قرارداد فروش حفاری", "نصب");
        assertThat(pagesOf(run + " قرارداد حفاری نصب", apart)).containsExactly(3, 1, 2);
    }

    @Test
    @DisplayName("one word however Persian writes it: joined, with the half-space, with a space, plural or singular, ۀ or ه")
    void theForms() {
        int joined = file("a" + run, "فهرست کتابخانه");
        int halfSpace = file("b" + run, "فهرست کتاب\u200cخانه");
        int space = file("c" + run, "فهرست کتاب خانه");
        for (String typed : List.of("کتابخانه", "کتاب\u200cخانه", "کتاب خانه")) {
            assertThat(found(run + " " + typed, "newest")).as(typed).contains(joined, halfSpace);
        }
        assertThat(found(run + " کتاب\u200cخانه", "newest")).contains(space);
        assertThat(found(run + " کتاب خانه", "newest")).contains(space);

        int plural = file("d" + run, "متن قراردادهای پیمان");
        int pluralApart = file("e" + run, "متن قرارداد ها");
        int singular = file("f" + run, "متن قرارداد");
        int another = file("g" + run, "متن قراردادی");
        for (String typed : List.of("قراردادها", "قراردادهای", "قرارداد\u200cها", "قرارداد ها")) {
            assertThat(found(run + " " + typed, "newest")).as(typed).containsExactly(singular, pluralApart, plural);
        }
        assertThat(found(run + " قرارداد", "newest")).contains(another);

        int hamza = file("h" + run, "نامۀ ادارة کل");
        assertThat(found(run + " نامه اداره", "newest")).containsExactly(hamza);
        assertThat(found(run + " نامۀ", "newest")).containsExactly(hamza);
    }

    @Test
    @DisplayName("kept to the text a file holds or to what OCR read, a search is of the pages alone: a name is neither")
    void aSourceIsOfThePages() {
        file("n-قرارداد-" + run, "متن");
        int text = file("t" + run, "قرارداد " + run);
        var request = new ContentSearchService.SearchRequest(run + " قرارداد", null, null, null, null, List.of(), null, null,
                false, "newest", null, null, null, null, null, "text");
        assertThat(search.search(request, 0, 10, adminId).items()).extracting(r -> r.hit().fileDetailsId()).containsExactly(text);
    }

    @Test
    @DisplayName("every way of answering gives the same files in the same order, to an administrator, to a reader of one folder, and with files given to them")
    void everyWayTheSame() {
        List<Integer> files = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            Folder folder = i % 3 == 0 ? other : mine;
            String name = "n" + i + "-" + run + (i % 5 == 0 ? "-قرارداد" : "") + (i % 7 == 0 ? "-حفاری" : "");
            List<String> pages = new ArrayList<>();
            for (int p = 0; p < 1 + i % 4; p++) {
                pages.add((i + p) % 2 == 0 ? "قرارداد ".repeat(1 + p) + i : (i + p) % 3 == 0 ? "حفاری چاه " + p : "متن دیگر");
            }
            files.add(file(folder, name, pages.toArray(String[]::new)));
        }
        User reader = userRepository.save(TestData.user());
        reader.replaceFolderGrants(List.of(new UserFolderGrant(reader, mine, FolderPermission.READ)));
        userRepository.save(reader);
        // Files of the other folder given one by one (13.25): to a reader of the first, and to one who reads no folder.
        User given = userRepository.save(TestData.user());
        entityManager.flush();
        List<Integer> elsewhere = IntStream.range(0, files.size()).filter(i -> i % 3 == 0 && i % 9 != 0).mapToObj(files::get).toList();
        elsewhere.forEach(file -> {
            give(file, reader.getId());
            give(file, given.getId());
        });
        FolderReadScope oneFolder = FolderReadScope.ofUser(reader.getId(), false);
        FolderReadScope andGiven = FolderReadScope.ofUser(reader.getId(), false, false, false, true);
        FolderReadScope onlyGiven = FolderReadScope.ofUser(given.getId(), false, false, false, true);

        ContentQuery words = ContentQuery.of(run + " قرارداد حفاری").orElseThrow();
        SearchCriteria all = new SearchCriteria(words, null, null, null, null, null, null, null, null, false, SearchCriteria.Sort.NEWEST);
        Plan first = new Plan(Path.WORDS_FIRST, List.of(0, 1, 2));
        List<Integer> everything = ids(all, FolderReadScope.everything(), first, 0, 50);
        List<Integer> read = ids(all, oneFolder, first, 0, 50);
        assertThat(ids(all, onlyGiven, first, 0, 50)).isNotEmpty()
                .containsExactlyElementsOf(everything.stream().filter(elsewhere::contains).toList());
        assertThat(ids(all, andGiven, first, 0, 50)).hasSizeGreaterThan(read.size())
                .containsExactlyElementsOf(everything.stream().filter(id -> read.contains(id) || elsewhere.contains(id)).toList());
        List<Plan> lookedUp = List.of(new Plan(Path.WORDS_FIRST, List.of(0, 1, 2)), new Plan(Path.WORDS_FIRST, List.of(0)),
                new Plan(Path.WORDS_FIRST, List.of(1, 2)), new Plan(Path.WORDS_FIRST, List.of(2)));
        for (FolderReadScope scope : List.of(FolderReadScope.everything(), oneFolder, andGiven, onlyGiven)) {
            for (SearchCriteria.Sort sort : SearchCriteria.Sort.values()) {
                SearchCriteria criteria = new SearchCriteria(words, null, null, null, null, null, null, null, null, false, sort);
                List<Plan> ways = new ArrayList<>(lookedUp);
                ways.addAll(sort == SearchCriteria.Sort.RELEVANCE
                        ? List.of(Plan.of(Path.FILES_FIRST), Plan.of(Path.NEWEST_PAGES)) : List.of(Plan.of(Path.IN_ORDER)));
                List<Integer> expected = ids(criteria, scope, ways.getFirst(), 0, 50);
                assertThat(expected).isNotEmpty().allMatch(files::contains);
                for (Plan way : ways) {
                    assertThat(ids(criteria, scope, way, 0, 50).stream().sorted().toList()).as(sort + " " + way)
                            .isEqualTo(expected.stream().sorted().toList());
                    if (sort != SearchCriteria.Sort.RELEVANCE) {
                        assertThat(ids(criteria, scope, way, 0, 50)).as(sort + " " + way).isEqualTo(expected);
                        assertThat(ids(criteria, scope, way, 1, 3)).as(sort + " " + way + ", a page")
                                .isEqualTo(expected.subList(Math.min(expected.size(), 3), Math.min(expected.size(), 7)));
                    } else {
                        // Ranked by the pages of the words looked up, or by all: the tiers agree, a rank within one may not.
                        assertThat(engine.search(criteria, scope, way, 0, 50)).as(sort + " " + way)
                                .isSortedAccordingTo((a, b) -> Double.compare(b.rank(), a.rank()));
                        assertThat(tiers(criteria, scope, way)).as(sort + " " + way).isEqualTo(tiers(criteria, scope, ways.getFirst()));
                    }
                }
            }
        }
    }

    // ================================================================ what a reading is worked through for

    @Test
    @DisplayName("text folded by the rules of before is folded again from the text stored, once; its words are kept")
    void workedThroughAgain() {
        int file = file("i" + run, "نامۀ " + run + " ادارة 1403");
        jdbc.update("UPDATE file_content_page SET search_text = ? WHERE file_details_id = ?", "نام\u06D5 " + run + " ادار\u0629 1403", file);
        assertThat(found(run + " نامه", "newest")).as("not yet").isEmpty();

        indexEverything();
        assertThat(found(run + " نامه اداره", "newest")).containsExactly(file);
        assertThat(jdbc.queryForObject("SELECT indexed FROM file_content WHERE file_details_id = ?", Integer.class, file))
                .isEqualTo(ContentIndexer.VERSION);
        assertThat(jdbc.queryForObject("SELECT files FROM content_lexicon WHERE word = ?", Integer.class, run)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM content_lexicon WHERE word = '1403'", Integer.class)).isZero();
        assertThat(indexer.work(Duration.ofSeconds(5))).as("nothing left").isZero();
        assertThat(jdbc.queryForObject("SELECT files FROM content_lexicon WHERE word = ?", Integer.class, run)).isEqualTo(1);
    }

    @Test
    @DisplayName("did you mean: the word of the archive a slip is nearest to, when little is found - and nothing when enough is")
    void didYouMean() {
        for (int i = 0; i < 4; i++) {
            file("s" + i + run, "متن " + run + " درباره");
        }
        indexEverything();
        String slip = run.substring(0, 3) + run.substring(4);
        var results = search.search(slip + " درباره", false, 0, 10, adminId);
        assertThat(results.items()).isEmpty();
        assertThat(results.didYouMean()).isEqualTo(run + " درباره");
        assertThat(search.search(results.didYouMean(), false, 0, 10, adminId).items()).hasSize(4);
        assertThat(search.search(run, false, 0, 10, adminId).didYouMean()).as("found enough").isNull();
        assertThat(search.search(word() + word(), false, 0, 10, adminId).didYouMean()).as("like nothing there is").isNull();
        assertThat(search.search("\"" + slip + " درباره\"", false, 0, 10, adminId).didYouMean()).isEqualTo("\"" + run + " درباره\"");
    }

    @Test
    @DisplayName("a word only files the reader may not open hold is never offered: a suggestion tells of no document they cannot see")
    void didYouMeanTellsNothing() {
        int secret = file(other, "secret", "پروژه " + run);
        file(mine, "open", "پروژه عمومی");
        indexEverything();
        User reader = userRepository.save(TestData.user());
        reader.replaceFolderGrants(List.of(new UserFolderGrant(reader, mine, FolderPermission.READ)));
        userRepository.save(reader);
        entityManager.flush();
        String slip = run.substring(0, 3) + run.substring(4);

        assertThat(search.search(slip, false, 0, 10, adminId).didYouMean()).isEqualTo(run);
        assertThat(search.search(slip, false, 0, 10, reader.getId()).didYouMean()).isNull();
        give(secret, reader.getId());
        assertThat(search.search(slip, false, 0, 10, reader.getId()).didYouMean()).as("given that one file").isEqualTo(run);
        assertThat(search.search(run, false, 0, 10, reader.getId()).items()).extracting(r -> r.hit().fileDetailsId()).containsExactly(secret);
        assertThat(search.search(new ContentSearchService.SearchRequest(slip, null, mine.getId(), null, null, List.of(), null, null,
                false, null), 0, 10, adminId).didYouMean()).as("nor one the rest of the search leaves out").isNull();
    }

    // ================================================================ helpers

    private void give(int fileDetailsId, int userId) {
        jdbc.update("""
                INSERT INTO access_share (external_id, file_info_id, user_id, created_by, created_at)
                SELECT gen_random_uuid()::text, file_info_id, ?, ?, now() FROM file_details WHERE id = ?""", userId, adminId, fileDetailsId);
    }

    private List<Integer> tiers(SearchCriteria criteria, FolderReadScope scope, Plan way) {
        return engine.search(criteria, scope, way, 0, 50).stream()
                .sorted((a, b) -> Integer.compare(a.fileDetailsId(), b.fileDetailsId()))
                .map(hit -> hit.nameMatched() ? 4 : hit.rank() >= 2 ? 2 : 0).toList();
    }

    private List<Integer> ids(SearchCriteria criteria, FolderReadScope scope, Plan way, int page, int size) {
        return engine.search(criteria, scope, way, page, size).stream().map(ContentSearch.Hit::fileDetailsId).toList();
    }

    private List<Integer> found(String typed, String sort) {
        return search.search(new ContentSearchService.SearchRequest(typed, null, null, null, null, List.of(), null, null, false, sort),
                0, 50, adminId).items().stream().map(r -> r.hit().fileDetailsId()).toList();
    }

    private List<Integer> pagesOf(String typed, int fileDetailsId) {
        return search.search(typed, false, 0, 50, adminId).items().stream().filter(r -> r.hit().fileDetailsId() == fileDetailsId)
                .findFirst().orElseThrow().pages().stream().map(ContentSearchService.PageMatch::pageNumber).toList();
    }

    /** The test's own files, whatever else the database holds. */
    private void indexEverything() {
        entityManager.flush();
        while (indexer.work(Duration.ofSeconds(5)) > 0) {
            // until nothing is left
        }
    }

    private int file(String name, String... pages) {
        return file(mine, name, pages);
    }

    private int file(Folder folder, String name, String... pages) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("d");
        request.setFileNameDescription("d");
        request.setFolderId(folder.getId());
        request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain", name.getBytes(StandardCharsets.UTF_8)));
        int id = fileService.createNewFile(request, adminId, FileService.PRIVATE).getId();
        entityManager.flush();
        jdbc.update("UPDATE file_content SET state = 'READING', lease_until = now() + interval '1 hour' WHERE file_details_id = ?", id);
        List<FileContentRepository.PageRow> rows = IntStream.range(0, pages.length).mapToObj(i -> new FileContentRepository.PageRow(
                i + 1, 0, "PAGE", null, "TEXT", null, pages[i], ContentFolding.fold(pages[i]))).toList();
        assertThat(repository.finish(id, new FileContentRepository.Outcome(rows.isEmpty() ? "EMPTY" : "DONE", "TEXT", "text/plain",
                null, false, null, null, Arrays.stream(pages).mapToInt(String::length).sum()), rows, Instant.now())).isTrue();
        return id;
    }

    /** Eight letters nobody else writes. */
    private static String word() {
        String letters = "ابپتثجچحخدذرزژسشصض";
        long n = System.nanoTime() / 100 + TestData.nextSequence() * 7919L;
        StringBuilder word = new StringBuilder("ظغ");
        for (int i = 0; i < 6; i++) {
            word.append(letters.charAt((int) (n % letters.length())));
            n /= letters.length();
        }
        return word.toString();
    }
}
