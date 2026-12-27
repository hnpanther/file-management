package com.hnp.filemanagement.access;

import com.hnp.filemanagement.access.domain.AccessShareDTO;
import com.hnp.filemanagement.access.domain.AccessShareService;
import com.hnp.filemanagement.access.domain.AccessShareService.Gift;
import com.hnp.filemanagement.access.domain.AccessTarget;
import com.hnp.filemanagement.access.domain.RecipientKind;
import com.hnp.filemanagement.access.domain.WhoHasAccessService;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.ShareLinkService;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.FileTreeService;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderContentDTO;
import com.hnp.filemanagement.folder.domain.FolderContentService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.report.access.domain.AccessReportDTOs.PersonFolderAccessRow;
import com.hnp.filemanagement.report.access.domain.AccessReportService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.TrashPurge;
import com.hnp.filemanagement.trash.TrashRestore;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Access to one file or folder given to a person, a role or a unit (roadmap 13.25), with folder access enforced: what it
 * opens, what it does not, who may give it, and when it stops. And the property all of it rests on, asked of random
 * trees, units, roles and shares: what the application lets each person open, what its lists show them, and what "who has
 * access" and the access report say of them are the same - and are what an oracle written from the definitions says.
 */
@ServiceIntegrationTest
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.folders.max-depth=8"})
class AccessShareTest extends DatabaseSupport {

    @Autowired private AccessShareService accessShares;
    @Autowired private WhoHasAccessService whoHasAccess;
    @Autowired private AccessReportService accessReport;
    @Autowired private FolderAccessService folderAccess;
    @Autowired private FolderService folderService;
    @Autowired private FolderContentService folderContent;
    @Autowired private FileTreeService fileTree;
    @Autowired private FileService fileService;
    @Autowired private FileLockService fileLocks;
    @Autowired private ShareLinkService shareLinks;
    @Autowired private TrashRestore trashRestore;
    @Autowired private TrashPurge trashPurge;
    @Autowired private FileInfoRepository files;
    @Autowired private FolderRepository folders;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private NamedParameterJdbcTemplate namedJdbc;
    @Autowired private EntityManager entityManager;

    private int adminId;
    private int bucket;
    private int companies;
    private int letters;
    private int secret;
    private int letter;
    private int other;
    private User writer;
    private User person;

    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roles.save(TestData.role("ADMIN")));
        adminId = users.save(admin).getId();
        int n = TestData.nextSequence();
        bucket = folder(folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId(), "Bucket" + n, "g" + n);
        companies = folder(bucket, "Companies", null);
        letters = folder(companies, "Letters", null);
        secret = folder(companies, "Secret", null);
        letter = file(letters, "letter.pdf");
        other = file(letters, "other.pdf");
        writer = users.save(TestData.user());
        person = users.save(TestData.user());
        flush();
        grant(writer, letters, "WRITE");
    }

    // ------------------------------------------------------------------ what a share opens, and what it does not

    @Test
    @DisplayName("one file given to a person: its page, its bytes and its own place in every list - and nothing beside it")
    void oneFileToAPerson() {
        assertThat(opens(person, letter)).isFalse();
        accessShares.give(AccessTarget.file(letter), to(person), writer.getId());
        flush();

        assertThat(opens(person, letter)).isTrue();
        assertThat(opens(person, other)).isFalse();
        FileService.FileRevisionsPage page = fileService.getFileInfoPage(letter, 0, person.getId());
        assertThat(page.openedOnly()).isTrue();
        assertThat(page.writable()).isFalse();
        assertThat(fileService.downloadFile(page.currentRevision().getId(), person.getId()).getResource().exists()).isTrue();
        assertThatThrownBy(() -> fileService.getFileInfoPage(other, 0, person.getId())).isInstanceOf(AccessDeniedException.class);

        assertThat(listed(person)).containsExactly("letter");
        assertThat(fileService.getPageFileInfo(50, 0, "letter", person.getId()).content()).hasSize(1);
        assertThat(fileService.getPageFileInfo(50, 0, "other", person.getId()).content()).isEmpty();

        // the way there, folder by folder, and only this file at the end of it
        assertThat(folderContent.contentOf(bucket, 0, 50, person.getId()).folders()).extracting(FolderContentDTO.FolderEntry::id)
                .containsExactly(companies);
        assertThat(folderContent.contentOf(companies, 0, 50, person.getId()).folders()).extracting(FolderContentDTO.FolderEntry::id)
                .containsExactly(letters);
        FolderContentDTO there = folderContent.contentOf(letters, 0, 50, person.getId());
        assertThat(there.readable()).isFalse();
        assertThat(there.writable()).isFalse();
        assertThat(there.files()).extracting(FolderContentDTO.FileEntry::id).containsExactly(letter);
        assertThat(folderContent.contentAround(letter, 50, person.getId()).files()).extracting(FolderContentDTO.FileEntry::id)
                .containsExactly(letter);
        assertThatThrownBy(() -> folderContent.contentOf(secret, 0, 50, person.getId())).isInstanceOf(AccessDeniedException.class);
        assertThat(folderContent.search("letter", bucket, 0, 50, person.getId()).hits()).hasSize(1);
        assertThat(folderContent.search("other", bucket, 0, 50, person.getId()).hits()).isEmpty();
        assertThat(fileTree.search("letter", person.getId())).hasSize(1);
        assertThat(fileTree.search("other", person.getId())).isEmpty();
    }

    @Test
    @DisplayName("whoever was given a file reads it and nothing more: no change, no lock, no link, no giving it on")
    void aShareIsForReading() {
        accessShares.give(AccessTarget.file(letter), to(person), writer.getId());
        accessShares.give(AccessTarget.folder(secret), to(person), adminId);
        int inSecret = file(secret, "secret.pdf");
        flush();
        int me = person.getId();
        int revision = revisionOf(letter);
        for (int given : List.of(letter, inSecret)) {
            assertThat(opens(person, given)).isTrue();
            assertThatThrownBy(() -> fileService.updateFileInfoDescription(given, "mine", me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> fileLocks.checkOut(given, 4, null, me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> fileService.moveFile(given, bucket, me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> fileService.deleteCompleteFileById(given, me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> accessShares.give(AccessTarget.file(given), to(writer), me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> accessShares.sharesOf(AccessTarget.file(given), me)).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> whoHasAccess.of(AccessTarget.file(given), false, me)).isInstanceOf(AccessDeniedException.class);
        }
        assertThatThrownBy(() -> shareLinks.create(revision, 60, null, null, me)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> folderService.create(secret, "mine", "mine", null, null, me)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("a folder given to a role: it and everything below it, now and later, for whoever holds the role and as long")
    void aFolderToARole() {
        Role role = roles.save(TestData.role("Auditors" + TestData.nextSequence()));
        accessShares.give(AccessTarget.folder(companies), new Gift(RecipientKind.ROLE, role.getRoleName(), false, null, null), adminId);
        flush();
        assertThat(opens(person, letter)).isFalse();

        jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", person.getId(), role.getId());
        int later = folder(secret, "Later", null);
        int newFile = file(later, "new.pdf");
        flush();
        assertThat(opens(person, letter)).isTrue();
        assertThat(opens(person, newFile)).isTrue();
        assertThat(folderContent.contentOf(later, 0, 50, person.getId()).readable()).isTrue();
        assertThat(listed(person)).containsExactlyInAnyOrder("letter", "other", "new");

        jdbc.update("DELETE FROM user_role WHERE user_id = ? AND role_id = ?", person.getId(), role.getId());
        flush();
        assertThat(opens(person, letter)).isFalse();
        assertThat(listed(person)).isEmpty();
    }

    @Test
    @DisplayName("a unit: its own people; with the units below, theirs too - and a unit elsewhere, never")
    void aUnitAndTheUnitsBelowIt() {
        int finance = unit("FIN", null);
        int treasury = unit("TRE", finance);
        int sales = unit("SAL", null);
        User inFinance = memberOf(finance);
        User inTreasury = memberOf(treasury);
        User inSales = memberOf(sales);
        accessShares.give(AccessTarget.file(letter), new Gift(RecipientKind.UNIT, codeOf(finance).toLowerCase(), false, null, null), writer.getId());
        flush();
        assertThat(opens(inFinance, letter)).isTrue();
        assertThat(opens(inTreasury, letter)).isFalse();

        // given again with the units below: the same share, changed
        AccessShareService.Given again = accessShares.give(AccessTarget.file(letter),
                new Gift(RecipientKind.UNIT, codeOf(finance), true, null, "for both"), writer.getId());
        flush();
        assertThat(again.created()).isFalse();
        assertThat(accessShares.sharesOf(AccessTarget.file(letter), writer.getId())).hasSize(1);
        assertThat(opens(inFinance, letter)).isTrue();
        assertThat(opens(inTreasury, letter)).isTrue();
        assertThat(opens(inSales, letter)).isFalse();
    }

    @Test
    @DisplayName("an end that has passed closes it at once; giving it again opens it; taking it back closes it for good")
    void endsAndTakingBack() {
        AccessShareDTO share = accessShares.give(AccessTarget.file(letter),
                new Gift(RecipientKind.PERSON, person.getUsername(), false, Instant.now().plus(Duration.ofDays(1)), null), writer.getId()).share();
        flush();
        assertThat(opens(person, letter)).isTrue();

        jdbc.update("UPDATE access_share SET expires_at = now() - interval '1 second' WHERE external_id = ?", share.id());
        flush();
        assertThat(opens(person, letter)).isFalse();
        assertThat(listed(person)).isEmpty();
        assertThat(accessShares.receivedBy(person.getId(), 0, 10).items()).isEmpty();
        assertThat(accessShares.sharesOf(AccessTarget.file(letter), writer.getId())).singleElement()
                .satisfies(ended -> assertThat(ended.ended()).isTrue());

        AccessShareService.Given renewed = accessShares.give(AccessTarget.file(letter), to(person), writer.getId());
        flush();
        assertThat(renewed.created()).isFalse();
        assertThat(renewed.share().id()).isEqualTo(share.id());
        assertThat(opens(person, letter)).isTrue();

        accessShares.takeBack(AccessTarget.file(letter), share.id(), writer.getId());
        flush();
        assertThat(opens(person, letter)).isFalse();
        assertThatThrownBy(() -> accessShares.takeBack(AccessTarget.file(letter), share.id(), writer.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(jdbc.queryForList("SELECT event FROM file_history WHERE file_info_id = ? ORDER BY id", String.class, letter))
                .endsWith("ACCESS_GIVEN", "ACCESS_GIVEN", "ACCESS_TAKEN_BACK");
    }

    // ------------------------------------------------------------------ who may give, and to whom

    @Test
    @DisplayName("given by whoever may write there, to somebody there is, until a time to come - and not the root nor the homes")
    void whatIsRefused() {
        assertThatThrownBy(() -> accessShares.give(AccessTarget.folder(secret), to(person), writer.getId())).isInstanceOf(AccessDeniedException.class);
        User reader = users.save(TestData.user());
        grant(reader, letters, "READ");
        assertThatThrownBy(() -> accessShares.give(AccessTarget.file(letter), to(person), reader.getId())).isInstanceOf(AccessDeniedException.class);

        refused("access.invalid.person", new Gift(RecipientKind.PERSON, "nobody-" + TestData.nextSequence(), false, null, null));
        jdbc.update("UPDATE app_user SET enabled = 0 WHERE id = ?", reader.getId());
        flush();
        refused("access.invalid.person", to(reader));
        refused("access.invalid.role", new Gift(RecipientKind.ROLE, "NoSuchRole", false, null, null));
        int closed = unit("CLO", null);
        jdbc.update("UPDATE org_unit SET active = FALSE WHERE id = ?", closed);
        refused("access.invalid.unit", new Gift(RecipientKind.UNIT, codeOf(closed), false, null, null));
        refused("access.invalid.noRecipient", new Gift(null, "x", false, null, null));
        refused("access.invalid.noRecipient", new Gift(RecipientKind.ROLE, " ", false, null, null));
        refused("access.invalid.expiry", new Gift(RecipientKind.PERSON, person.getUsername(), false, Instant.now().minusSeconds(5), null));
        refused("access.invalid.note", new Gift(RecipientKind.PERSON, person.getUsername(), false, null, "x".repeat(501)));

        int root = folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId();
        assertThatThrownBy(() -> accessShares.give(AccessTarget.folder(root), to(person), adminId)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> accessShares.give(AccessTarget.folder(0), to(person), adminId)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM access_share", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------ a file that moves, goes to the bin and comes back

    @Test
    @DisplayName("a share follows its file: moved, still open; in the recycle bin, not; restored, again; purged, gone")
    void movedBinnedRestoredPurged() {
        accessShares.give(AccessTarget.file(letter), to(person), writer.getId());
        flush();
        fileService.moveFile(letter, secret, adminId);
        flush();
        assertThat(opens(person, letter)).isTrue();
        assertThat(folderContent.contentOf(secret, 0, 50, person.getId()).files()).extracting(FolderContentDTO.FileEntry::id).containsExactly(letter);
        assertThatThrownBy(() -> folderContent.contentOf(letters, 0, 50, person.getId())).isInstanceOf(AccessDeniedException.class);

        fileService.deleteCompleteFileById(letter, adminId);
        flush();
        assertThatThrownBy(() -> fileService.getFileInfoPage(letter, 0, person.getId())).isInstanceOf(ResourceNotFoundException.class);
        assertThat(listed(person)).isEmpty();
        assertThat(accessShares.receivedBy(person.getId(), 0, 10).items()).isEmpty();
        assertThat(folderContent.contentOf(null, 0, 50, person.getId()).folders()).isEmpty();
        assertThatThrownBy(() -> accessShares.give(AccessTarget.file(letter), to(writer), adminId)).isInstanceOf(ResourceNotFoundException.class);

        String entry = jdbc.queryForObject("SELECT max(id)::text FROM trash_entry", String.class);
        restore(Integer.parseInt(entry));
        flush();
        assertThat(opens(person, letter)).isTrue();

        fileService.deleteCompleteFileById(letter, adminId);
        flush();
        purge(jdbc.queryForObject("SELECT max(id) FROM trash_entry", Integer.class));
        flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM access_share", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------ what the recipient is told, and finds

    @Test
    @DisplayName("everybody it reaches is told once - not the giver - and finds it under what was shared with them")
    void toldAndFound() {
        int unit = unit("LEG", null);
        User one = memberOf(unit);
        User two = memberOf(unit);
        jdbc.update("UPDATE app_user SET org_unit_id = ? WHERE id = ?", unit, writer.getId());
        flush();
        Gift gift = new Gift(RecipientKind.UNIT, codeOf(unit), false, null, "please read");
        accessShares.give(AccessTarget.file(letter), gift, writer.getId());
        accessShares.give(AccessTarget.file(letter), gift, writer.getId());
        flush();
        assertThat(jdbc.queryForList("SELECT recipient_user_id FROM notification WHERE kind = 'ACCESS_GIVEN'", Integer.class))
                .containsExactlyInAnyOrder(one.getId(), two.getId());
        assertThat(jdbc.queryForList("SELECT DISTINCT title || '|' || body || '|' || link_url FROM notification WHERE kind = 'ACCESS_GIVEN'", String.class))
                .containsExactly("فایل «letter» به شما داده شد|please read|/files/file-info/" + letter);

        accessShares.give(AccessTarget.folder(secret), to(one), adminId);
        flush();
        AccessShareService.ReceivedPage received = accessShares.receivedBy(one.getId(), 0, 1);
        assertThat(received.hasNext()).isTrue();
        List<AccessShareService.ReceivedItem> items = accessShares.receivedBy(one.getId(), 0, 10).items();
        assertThat(items).extracting(item -> item.share().title()).containsExactlyInAnyOrder("letter", "Secret");
        assertThat(items).filteredOn(item -> item.share().fileId() != null).singleElement()
                .satisfies(item -> assertThat(item.trail()).endsWith("Companies", "Letters"));
        assertThat(accessShares.receivedBy(person.getId(), 0, 10).items()).isEmpty();
    }

    // ------------------------------------------------------------------ the property

    @Test
    @DisplayName("on random trees, roles, units and shares: what opens, what is listed and what is reported are one answer")
    void everyAnswerIsTheSame() {
        for (long seed = 1; seed <= 3; seed++) {
            randomCase(new Random(seed));
        }
    }

    private void randomCase(Random random) {
        int n = TestData.nextSequence();
        int top = folder(folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId(), "R" + n, "r" + n);
        List<Integer> tree = new ArrayList<>(List.of(top));
        for (int i = 0; i < 25; i++) {
            int parent = tree.get(random.nextInt(tree.size()));
            if (jdbc.queryForObject("SELECT depth FROM folder WHERE id = ?", Integer.class, parent) < 7) {
                tree.add(folder(parent, "f" + i, null));
            }
        }
        User admin = users.findById(adminId).orElseThrow();
        List<Integer> documents = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            FileInfo file = files.save(TestData.fileInfo(admin, folders.findById(tree.get(random.nextInt(tree.size()))).orElseThrow(), "d" + n + "x" + i + ".pdf"));
            documents.add(file.getId());
        }
        List<Integer> units = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            units.add(unit("U", units.isEmpty() || random.nextInt(4) == 0 ? null : units.get(random.nextInt(units.size()))));
        }
        List<Role> someRoles = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            someRoles.add(roles.save(TestData.role("Rnd" + TestData.nextSequence())));
        }
        List<User> people = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            User one = users.save(TestData.user());
            people.add(one);
        }
        flush();
        for (User one : people) {
            if (random.nextBoolean()) {
                jdbc.update("UPDATE app_user SET org_unit_id = ? WHERE id = ?", units.get(random.nextInt(units.size())), one.getId());
            }
            if (random.nextBoolean()) {
                jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", one.getId(), someRoles.get(random.nextInt(3)).getId());
            }
            if (random.nextInt(4) == 0) {
                grant(one, tree.get(1 + random.nextInt(tree.size() - 1)), random.nextBoolean() ? "READ" : "WRITE");
            }
        }
        jdbc.update("INSERT INTO role_folder (role_id, folder_id, permission) VALUES (?, ?, 'READ')", someRoles.getFirst().getId(),
                tree.get(1 + random.nextInt(tree.size() - 1)));
        for (int i = 0; i < 22; i++) {
            AccessTarget target = random.nextInt(3) == 0 ? AccessTarget.folder(tree.get(1 + random.nextInt(tree.size() - 1)))
                    : AccessTarget.file(documents.get(random.nextInt(documents.size())));
            Gift gift = switch (random.nextInt(3)) {
                case 0 -> to(people.get(random.nextInt(people.size())));
                case 1 -> new Gift(RecipientKind.ROLE, someRoles.get(random.nextInt(3)).getRoleName(), false, null, null);
                default -> new Gift(RecipientKind.UNIT, codeOf(units.get(random.nextInt(units.size()))), random.nextBoolean(), null, null);
            };
            AccessShareDTO share = accessShares.give(target, gift, adminId).share();
            if (random.nextInt(4) == 0) {
                jdbc.update("UPDATE access_share SET expires_at = now() - interval '1 minute' WHERE external_id = ?", share.id());
            }
        }
        flush();

        // "who has access", as the people it names
        Map<Integer, Set<String>> reported = new LinkedHashMap<>();
        for (int document : documents) {
            WhoHasAccessService.Answer answer = whoHasAccess.of(AccessTarget.file(document), true, adminId);
            Set<String> names = new TreeSet<>();
            answer.shares().forEach(given -> names.addAll(namesOf(given.share().recipientType().name(), given.share().recipientTitle(), given.people(), given.names())));
            answer.grants().stream().filter(row -> row.source() != com.hnp.filemanagement.access.persistence.AccessGrantReader.Source.ADMINISTRATOR)
                    .forEach(row -> names.addAll(namesOf(row.holderType().name(), row.holderTitle(), row.people(), row.names())));
            reported.put(document, names);
        }
        for (User one : people) {
            Set<Integer> may = oracle(one.getId());
            FolderAccess access = folderAccess.accessFor(one.getId());
            Set<Integer> listed = new HashSet<>(ids(fileService.getPageFileInfo(200, 0, null, one.getId()).content()));
            FolderReadScope scope = folderAccess.readScope(access, one.getId());
            Set<Integer> bySql = scope.nothing() ? Set.of() : new HashSet<>(namedJdbc.queryForList(
                    ReadScopeSql.withFiles(scope, "") + "\nSELECT fi.id FROM file_info fi JOIN folder f ON f.id = fi.folder_id WHERE "
                            + ReadScopeSql.readableFile(scope, "f", "fi"), ReadScopeSql.parameters(scope), Integer.class));
            for (int document : documents) {
                boolean expected = may.contains(document);
                String about = "file " + document + " for user " + one.getId();
                assertThat(folderAccess.allowsOpening(access, files.findByIdWithFolderAndCreator(document).orElseThrow(), one.getId())).as("opens " + about).isEqualTo(expected);
                assertThat(listed.contains(document)).as("lists " + about).isEqualTo(expected);
                assertThat(bySql.contains(document)).as("sql " + about).isEqualTo(expected);
                assertThat(reported.get(document).contains(one.getFirstName() + " " + one.getLastName())).as("reports " + about).isEqualTo(expected);
            }
        }
        for (int folder : tree.subList(1, tree.size())) {
            Set<Integer> byReport = accessReport.whoReachesFolder(folder, 1, 200).people().stream().filter(PersonFolderAccessRow::enabled)
                    .map(PersonFolderAccessRow::userId).collect(Collectors.toSet());
            String path = jdbc.queryForObject("SELECT path FROM folder WHERE id = ?", String.class, folder);
            for (User one : people) {
                assertThat(byReport.contains(one.getId())).as("report of folder " + folder + " for user " + one.getId())
                        .isEqualTo(folderAccess.accessFor(one.getId()).canRead(path));
            }
        }
    }

    private static List<String> namesOf(String kind, String title, long people, List<String> names) {
        if (kind.equals("PERSON")) {
            return people > 0 ? List.of(title) : List.of();
        }
        assertThat(names).hasSize((int) people);
        return names;
    }

    /** From the definitions: a grant or a live share on the file's folder or above it, or a live share of the file. */
    private Set<Integer> oracle(int userId) {
        Map<String, Object> me = jdbc.queryForMap("SELECT u.id, o.path FROM app_user u LEFT JOIN org_unit o ON o.id = u.org_unit_id WHERE u.id = ?", userId);
        List<Integer> myRoles = jdbc.queryForList("SELECT role_id FROM user_role WHERE user_id = ?", Integer.class, userId);
        Set<String> readable = new HashSet<>(jdbc.queryForList("SELECT f.path FROM user_folder g JOIN folder f ON f.id = g.folder_id WHERE g.user_id = ?", String.class, userId));
        for (int role : myRoles) {
            readable.addAll(jdbc.queryForList("SELECT f.path FROM role_folder g JOIN folder f ON f.id = g.folder_id WHERE g.role_id = ?", String.class, role));
        }
        Set<Integer> opened = new HashSet<>();
        for (Map<String, Object> share : jdbc.queryForList("""
                SELECT s.*, o.path AS unit_path, f.path AS shared_path FROM access_share s LEFT JOIN org_unit o ON o.id = s.org_unit_id
                LEFT JOIN folder f ON f.id = s.folder_id WHERE s.expires_at IS NULL OR s.expires_at > now()""")) {
            String mine = (String) me.get("path");
            String theirs = (String) share.get("unit_path");
            boolean reaches = Integer.valueOf(userId).equals(share.get("user_id")) || myRoles.contains(share.get("role_id"))
                    || mine != null && theirs != null && ((Boolean) share.get("include_sub_units") ? mine.startsWith(theirs) : mine.equals(theirs));
            if (reaches && share.get("shared_path") != null) {
                readable.add((String) share.get("shared_path"));
            } else if (reaches) {
                opened.add((Integer) share.get("file_info_id"));
            }
        }
        jdbc.query("SELECT fi.id, f.path FROM file_info fi JOIN folder f ON f.id = fi.folder_id", rs -> {
            String path = rs.getString("path");
            if (readable.stream().anyMatch(path::startsWith)) {
                opened.add(rs.getInt("id"));
            }
        });
        return opened;
    }

    // ------------------------------------------------------------------ fixtures

    private static Gift to(User user) {
        return new Gift(RecipientKind.PERSON, user.getUsername(), false, null, null);
    }

    private void refused(String code, Gift gift) {
        assertThatThrownBy(() -> accessShares.give(AccessTarget.file(letter), gift, writer.getId())).isInstanceOfSatisfying(
                InvalidDataException.class, refusal -> assertThat(refusal.getMessageCode()).contains(code));
    }

    private boolean opens(User user, int file) {
        return folderAccess.allowsOpening(folderAccess.accessFor(user.getId()), files.findByIdWithFolderAndCreator(file).orElseThrow(), user.getId());
    }

    private List<String> listed(User user) {
        return fileService.getPageFileInfo(100, 0, null, user.getId()).content().stream().map(FileInfoDTO::getFileName).toList();
    }

    private static List<Integer> ids(List<FileInfoDTO> rows) {
        return rows.stream().map(FileInfoDTO::getId).toList();
    }

    private int folder(int parent, String name, String tagGroup) {
        return folderService.create(parent, name, name, null, tagGroup, adminId).id();
    }

    private int file(int folder, String name) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription(name);
        request.setFileNameDescription(name);
        request.setFolderId(folder);
        request.setMultipartFile(new MockMultipartFile("file", name, "application/octet-stream", TestData.bytesFor(name)));
        return fileService.createNewFile(request, adminId, FileService.PRIVATE).getFileInfoId();
    }

    private int revisionOf(int file) {
        return jdbc.queryForObject("SELECT max(id) FROM file_details WHERE file_info_id = ?", Integer.class, file);
    }

    private void grant(User user, int folder, String permission) {
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, ?)", user.getId(), folder, permission);
    }

    private int unit(String code, Integer parent) {
        int n = TestData.nextSequence();
        int id = jdbc.queryForObject("""
                INSERT INTO org_unit (external_id, code, name, parent_id, path, depth, active, created_by_user_id, created_at)
                VALUES (gen_random_uuid()::text, ?, ?, ?, '/', ?, TRUE, ?, now()) RETURNING id""", Integer.class,
                code + n, "Unit " + code + n, parent, parent == null ? 0 : 1, adminId);
        String above = parent == null ? "/" : jdbc.queryForObject("SELECT path FROM org_unit WHERE id = ?", String.class, parent);
        jdbc.update("UPDATE org_unit SET path = ? WHERE id = ?", above + id + "/", id);
        return id;
    }

    private String codeOf(int unit) {
        return jdbc.queryForObject("SELECT code FROM org_unit WHERE id = ?", String.class, unit);
    }

    private User memberOf(int unit) {
        User user = users.saveAndFlush(TestData.user());
        jdbc.update("UPDATE app_user SET org_unit_id = ? WHERE id = ?", unit, user.getId());
        return user;
    }

    private void restore(int entry) {
        trashRestore.restore(entry, null, null, adminId);
    }

    private void purge(int entry) {
        trashPurge.purge(entry, adminId);
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("a unit that is closed gives nobody anything: what was given to it is given no more, and again once it is opened (issue 162)")
    void aUnitThatIsClosed() {
        int finance = unit("FIN", null);
        User inFinance = memberOf(finance);
        accessShares.give(AccessTarget.file(letter), new Gift(RecipientKind.UNIT, codeOf(finance), true, null, null), writer.getId());
        flush();
        assertThat(opens(inFinance, letter)).isTrue();
        jdbc.update("UPDATE org_unit SET active = FALSE WHERE id = ?", finance);
        assertThat(opens(inFinance, letter)).isFalse();
        jdbc.update("UPDATE org_unit SET active = TRUE WHERE id = ?", finance);
        assertThat(opens(inFinance, letter)).isTrue();
    }
}
