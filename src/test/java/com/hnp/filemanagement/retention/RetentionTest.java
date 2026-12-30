package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.FolderTreeDeleteService;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.retention.RetentionRules.Draft;
import com.hnp.filemanagement.retention.RetentionRules.Unit;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.BinAssert;
import com.hnp.filemanagement.support.ClassFixture;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.TrashEntryRepository;
import com.hnp.filemanagement.trash.TrashPurge;
import com.hnp.filemanagement.trash.TrashRestore;
import jakarta.persistence.EntityManager;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Retention and legal hold (roadmap 13.5): what a rule or a hold keeps is not deleted by any way there is, does not get
 * away by being moved, and is not purged from the bin when it was deleted before; what neither keeps is as it was. And
 * the disposal list: what is due, by the longest rule, in the reader's folders - deleted only by choice.
 */
@ServiceIntegrationTest
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class RetentionTest extends DatabaseSupport {

    @Autowired
    private RetentionRules rules;
    @Autowired
    private LegalHolds holds;
    @Autowired
    private RetentionProtection protection;
    @Autowired
    private DisposalList disposal;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private FolderTreeDeleteService folderDeleteService;
    @Autowired
    private FolderClassService classService;
    @Autowired
    private FolderClassAssignment classAssignment;
    @Autowired
    private TrashEntryRepository entries;
    @Autowired
    private TrashPurge trashPurge;
    @Autowired
    private TrashRestore trashRestore;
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
    private User admin;
    private Folder category;
    private int records;
    private int elsewhere;

    @BeforeEach
    void setUp() {
        admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        admin = userRepository.save(admin);
        adminId = admin.getId();
        FolderFixture.Chain chain = FolderFixture.chain(folderRepository, tagGroupRepository, admin);
        category = chain.category();
        records = chain.tagId();
        elsewhere = FolderFixture.tag(folderRepository, chain.subCategory(), admin, "E" + TestData.nextSequence()).getId();
        flushAndClear();
    }

    // ------------------------------------------------------------------ rules

    @Test
    @DisplayName("a rule keeps a file from every delete until its time is up; a file it does not cover is deleted as before")
    void aRuleKeeps() {
        int kept = file(records, "kept");
        int free = file(elsewhere, "free");
        rule(records, null, 12);

        refused("retention.refused.kept", () -> fileService.deleteCompleteFileById(kept, adminId));
        refused("retention.refused.treeKept", () -> folderDeleteService.deleteTree(records, adminId));
        refused("retention.refused.treeKept", () -> folderDeleteService.deleteTree(category.getId(), adminId));
        assertThat(protection.ofFile(kept).kept()).isEqualTo(1);
        assertThat(protection.ofFile(kept).keptUntil()).isAfter(Instant.now().plusSeconds(360L * 86400));

        fileService.deleteCompleteFileById(free, adminId);
        flushAndClear();
        BinAssert.fileInBin(jdbc, free);
        assertThat(protection.ofFile(free).refusesDelete()).isFalse();

        stored(kept, 13);
        fileService.deleteCompleteFileById(kept, adminId);
        flushAndClear();
        BinAssert.fileInBin(jdbc, kept);
    }

    @Test
    @DisplayName("each revision is kept from its own day: an old one may go while the newest, and so the file, stays")
    void byTheRevision() {
        int file = file(records, "versions");
        stored(file, 30);
        int second = version(file, "versions", 2);
        rule(records, null, 24);
        int first = revision(file, 1);

        refused("retention.refused.kept", () -> fileService.deleteFileDetails(second, adminId));
        refused("retention.refused.kept", () -> fileService.deleteCompleteFileById(file, adminId));
        fileService.deleteFileDetails(first, adminId);
        flushAndClear();
        BinAssert.revisionInBin(jdbc, first);
    }

    @Test
    @DisplayName("of several rules over a file the longest holds; changed or removed, a rule holds no longer than it says")
    void theLongest() {
        int file = file(records, "both");
        stored(file, 20);
        rule(category.getId(), null, 12);
        assertThat(protection.ofFile(file).refusesDelete()).isFalse();
        int longer = rule(records, null, 60);
        refused("retention.refused.kept", () -> fileService.deleteCompleteFileById(file, adminId));
        assertThat(protection.ofFile(file).ruleTitle()).isEqualTo("rule 60");

        rules.update(longer, new Draft("rule 60", records, null, 18, Unit.MONTHS, null), adminId);
        assertThat(protection.ofFile(file).refusesDelete()).isFalse();
        rules.update(longer, new Draft("rule 60", records, null, 2, Unit.YEARS, null), adminId);
        assertThat(protection.ofFile(file).refusesDelete()).isTrue();
        rules.delete(longer, adminId);
        fileService.deleteCompleteFileById(file, adminId);
        assertThat(jdbc.queryForList("SELECT description FROM action_history WHERE entity_name = 'RetentionRule' AND entity_id = ? ORDER BY id",
                String.class, longer)).hasSize(4).last().asString().contains("rule 60", "24 month(s)");
    }

    @Test
    @DisplayName("a class rule covers the folders of the class wherever they are, or beneath the folder it names; a class in use is not deleted")
    void ofAClass() {
        ClassFixture.Classes classes = ClassFixture.classes(classService, adminId);
        int classId = classes.statement();
        int before = file(records, "classed");
        classAssignment.set(records, classId, adminId);
        flushAndClear();
        int rule = rule(null, classId, 12);
        refused("retention.refused.kept", () -> fileService.deleteCompleteFileById(before, adminId));

        rules.update(rule, new Draft("r", elsewhere, classId, 12, Unit.MONTHS, null), adminId);
        assertThat(protection.ofFile(before).refusesDelete()).as("the class, but not beneath that folder").isFalse();
        rules.update(rule, new Draft("r", category.getId(), classId, 12, Unit.MONTHS, null), adminId);
        assertThat(protection.ofFile(before).refusesDelete()).isTrue();

        refused("retention.refused.leavesRule", () -> classAssignment.set(records, null, adminId));
        stored(before, 13);
        classAssignment.set(records, null, adminId);
        assertThatThrownBy(() -> classService.delete(classId, adminId)).isInstanceOf(InvalidDataException.class);
    }

    @Test
    @DisplayName("what a rule still keeps is not moved out from under it, file or folder; within it, or to a longer one, it is")
    void notMovedAway() {
        Folder inner = FolderFixture.tag(folderRepository, folderRepository.findById(records).orElseThrow(), admin, "I" + TestData.nextSequence());
        int file = file(records, "moving");
        int below = file(inner.getId(), "below");
        rule(records, null, 12);

        refused("retention.refused.leavesRule", () -> fileService.moveFile(file, elsewhere, adminId));
        refused("retention.refused.leavesRule", () -> folderService.move(inner.getId(), elsewhere, adminId));
        fileService.moveFile(file, inner.getId(), adminId);
        flushAndClear();

        int longer = rule(elsewhere, null, 24);
        folderService.move(inner.getId(), elsewhere, adminId);
        flushAndClear();
        assertThat(protection.ofFile(below).ruleTitle()).isEqualTo("rule 24");
        folderService.move(records, elsewhere, adminId);
        flushAndClear();
        rules.delete(longer, adminId);
        assertThat(protection.ofFile(below).refusesDelete()).isFalse();
    }

    @Test
    @DisplayName("a rule needs a title, a folder or a class that is there, and one month to a century")
    void whatARuleNeeds() {
        invalid("retention.invalid.title", new Draft(" ", records, null, 1, Unit.YEARS, null));
        invalid("retention.invalid.title", new Draft("t".repeat(201), records, null, 1, Unit.YEARS, null));
        invalid("retention.invalid.covers", new Draft("t", null, null, 1, Unit.YEARS, null));
        invalid("retention.invalid.months", new Draft("t", records, null, 0, Unit.YEARS, null));
        invalid("retention.invalid.months", new Draft("t", records, null, 101, Unit.YEARS, null));
        invalid("retention.invalid.months", new Draft("t", records, null, Integer.MAX_VALUE, Unit.YEARS, null));
        invalid("retention.invalid.months", new Draft("t", records, null, null, Unit.YEARS, null));
        invalid("folderClass.notFound", new Draft("t", null, 987654, 1, Unit.YEARS, null));
        invalid("retention.invalid.note", new Draft("t", records, null, 1, Unit.YEARS, "n".repeat(1001)));
        int reader = reader(elsewhere, FolderPermission.READ);
        assertThatThrownBy(() -> rules.create(new Draft("t", records, null, 1, Unit.YEARS, null), reader))
                .as("a folder they may not read").isInstanceOf(AccessDeniedException.class);
    }

    // ------------------------------------------------------------------ holds

    @Test
    @DisplayName("a hold on a file stops every delete of it, wherever it is moved, whatever its age - until it is released")
    void aHoldOnAFile() {
        int file = file(records, "evidence");
        stored(file, 300);
        int hold = holds.place("case 12", "court order", adminId);
        holds.holdFile(hold, file, adminId);
        holds.holdFile(hold, file, adminId);
        assertThat(holds.items(hold)).as("once").hasSize(1);

        refused("retention.refused.held", () -> fileService.deleteCompleteFileById(file, adminId));
        refused("retention.refused.held", () -> fileService.deleteFileDetails(revision(file, 1), adminId));
        refused("retention.refused.treeHeld", () -> folderDeleteService.deleteTree(records, adminId));
        fileService.moveFile(file, elsewhere, adminId);
        flushAndClear();
        refused("retention.refused.held", () -> fileService.deleteCompleteFileById(file, adminId));

        assertThatThrownBy(() -> holds.release(hold, " ", adminId)).isInstanceOf(InvalidDataException.class);
        holds.release(hold, "closed", adminId);
        fileService.deleteCompleteFileById(file, adminId);
        flushAndClear();
        BinAssert.fileInBin(jdbc, file);
        assertThat(holds.one(hold).active()).isFalse();
        assertThatThrownBy(() -> holds.holdFolder(hold, records, adminId)).isInstanceOf(InvalidDataException.class);
        trashPurge.purge(entries.findByFileInfoId(file).orElseThrow().getId(), adminId);
        flushAndClear();
        assertThat(holds.items(hold)).singleElement().satisfies(item -> {
            assertThat(item.fileInfoId()).as("purged").isNull();
            assertThat(item.title()).endsWith("evidence");
        });
    }

    @Test
    @DisplayName("a hold on a folder covers what is beneath it, now and later, empty or not; nothing is moved out of it")
    void aHoldOnAFolder() {
        int hold = holds.place("audit", "2027 audit", adminId);
        holds.holdFolder(hold, records, adminId);
        refused("retention.refused.treeHeld", () -> folderDeleteService.deleteEmpty(records, adminId));
        int later = file(records, "later");
        refused("retention.refused.held", () -> fileService.deleteCompleteFileById(later, adminId));
        refused("retention.refused.leavesHold", () -> fileService.moveFile(later, elsewhere, adminId));

        folderService.move(records, elsewhere, adminId);
        flushAndClear();
        refused("retention.refused.held", () -> fileService.deleteCompleteFileById(later, adminId));

        holds.removeItem(hold, holds.items(hold).getFirst().id(), adminId);
        fileService.deleteCompleteFileById(later, adminId);
    }

    // ------------------------------------------------------------------ the bin

    @Test
    @DisplayName("deleted before the hold: it stays in the bin, by where it was - purged by nobody, restored to its place, not elsewhere")
    void inTheBinAlready() {
        int file = file(records, "early");
        fileService.deleteCompleteFileById(file, adminId);
        int withFolder = file(elsewhere, "with its folder");
        folderDeleteService.deleteTree(elsewhere, adminId);
        flushAndClear();
        int entry = entries.findByFileInfoId(file).orElseThrow().getId();
        int folderEntry = entries.findByFolderId(elsewhere).orElseThrow().getId();
        int hold = holds.place("late", "found late", adminId);
        holds.holdFolder(hold, category.getId(), adminId);

        assertThat(protection.ofFile(file).onHold()).isTrue();
        assertThat(protection.ofFile(withFolder).onHold()).isTrue();
        assertThatThrownBy(() -> trashPurge.purge(entry, adminId)).isInstanceOf(DependencyResourceException.class).hasMessageContaining("legal hold");
        assertThatThrownBy(() -> trashPurge.purge(folderEntry, adminId)).isInstanceOf(DependencyResourceException.class);
        int outside = FolderFixture.chain(folderRepository, tagGroupRepository, userRepository.findById(adminId).orElseThrow()).tagId();
        flushAndClear();
        refused("retention.refused.leavesHold", () -> trashRestore.restore(entry, outside, null, adminId));
        trashRestore.restore(entry, null, null, adminId);
        trashRestore.restore(folderEntry, null, null, adminId);
        flushAndClear();
        refused("retention.refused.held", () -> fileService.deleteCompleteFileById(file, adminId));
    }

    @Test
    @DisplayName("a revision deleted before a hold on its file, or a rule, is not purged either")
    void aRevisionInTheBin() {
        int file = file(records, "rev");
        int second = version(file, "rev", 2);
        fileService.deleteFileDetails(second, adminId);
        flushAndClear();
        int hold = holds.place("h", "r", adminId);
        holds.holdFile(hold, file, adminId);
        assertThat(protection.ofRevision(second).onHold()).isTrue();
        holds.release(hold, "over", adminId);
        assertThat(protection.ofRevision(second).refusesDelete()).isFalse();
        rule(records, null, 6);
        assertThat(protection.ofRevision(second).kept()).isEqualTo(1);
    }

    @Test
    @DisplayName("the night's purge leaves what is kept and does the rest, however many are kept")
    void theNightlyPurge() {
        int kept = file(records, "kept");
        int free = file(elsewhere, "free");
        fileService.deleteCompleteFileById(kept, adminId);
        fileService.deleteCompleteFileById(free, adminId);
        flushAndClear();
        rule(records, null, 12);
        jdbc.update("UPDATE trash_entry SET deleted_at = now() - interval '4000 days' WHERE file_info_id = ?", kept);
        jdbc.update("UPDATE trash_entry SET deleted_at = now() - interval '3999 days' WHERE file_info_id = ?", free);
        entityManager.clear();

        trashPurge.purgeExpired();
        flushAndClear();
        assertThat(entries.findByFileInfoId(kept)).isPresent();
        assertThat(entries.findByFileInfoId(free)).isEmpty();
    }

    @Test
    @DisplayName("a folder a rule names is not purged while files deleted from it earlier are in the bin: the rule still keeps them (issue 168)")
    void aRuleOutlivesItsFolder() {
        int file = file(records, "before the rule");
        fileService.deleteCompleteFileById(file, adminId);
        flushAndClear();
        rule(records, null, 12);
        folderDeleteService.deleteEmpty(records, adminId);
        flushAndClear();
        int fileEntry = entries.findByFileInfoId(file).orElseThrow().getId();
        int folderEntry = entries.findByFolderId(records).orElseThrow().getId();

        assertThatThrownBy(() -> trashPurge.purge(fileEntry, adminId)).isInstanceOf(DependencyResourceException.class);
        assertThatThrownBy(() -> trashPurge.purge(folderEntry, adminId)).isInstanceOf(DependencyResourceException.class)
                .hasMessageContaining("retention rule");
        entityManager.clear();

        stored(file, 13);
        trashPurge.purge(fileEntry, adminId);
        flushAndClear();
        trashPurge.purge(folderEntry, adminId);
        flushAndClear();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM retention_rule WHERE folder_id = ?", Integer.class, records)).isZero();
    }

    @Test
    @DisplayName("restoring a single binned revision refuses to leave a late folder hold or unexpired rule, and succeeds under adequate protection or expiry (issue 185)")
    void restoringABinnedRevisionPreservesOriginProtection() {
        int file = file(records, "rev185");
        int v2 = version(file, "rev185", 2);
        fileService.deleteFileDetails(v2, adminId);
        flushAndClear();
        int revEntry = entries.findRevisionEntriesOf(List.of(file)).getFirst();

        // Move the live file away from records to elsewhere.
        fileService.moveFile(file, elsewhere, adminId);
        flushAndClear();

        // Late folder hold on records: restoring v2 onto the moved file in elsewhere must fail cleanly.
        int hold = holds.place("late-folder-hold", "audit", adminId);
        holds.holdFolder(hold, records, adminId);
        flushAndClear();

        refused("retention.refused.leavesHold", () -> trashRestore.restore(revEntry, null, null, adminId));
        assertThat(entries.findById(revEntry)).as("bin entry left intact on refusal").isPresent();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_history WHERE event = 'REVISION_RESTORED' AND file_details_id = ?",
                Integer.class, v2)).isZero();

        holds.release(hold, "done", adminId);
        flushAndClear();

        // Late retention rule (12 months) on records: refused when destination has no rule or a shorter 6-month rule.
        rule(records, null, 12);
        refused("retention.refused.leavesRule", () -> trashRestore.restore(revEntry, null, null, adminId));

        rule(elsewhere, null, 6);
        refused("retention.refused.leavesRule", () -> trashRestore.restore(revEntry, null, null, adminId));
        assertThat(entries.findById(revEntry)).as("bin entry still intact under shorter destination rule").isPresent();

        // Adequate destination rule (12 months): restore succeeds and reattaches the revision.
        rule(elsewhere, null, 12);
        trashRestore.restore(revEntry, null, null, adminId);
        flushAndClear();
        assertThat(entries.findById(revEntry)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT file_info_id FROM file_details WHERE id = ?", Integer.class, v2))
                .isEqualTo(file);

        // An expired binned revision can restore even to a folder with no rule.
        int unprotected = FolderFixture.tag(folderRepository, category, admin, "Unprot" + TestData.nextSequence()).getId();
        int file2 = file(records, "rev185exp");
        int v2Exp = version(file2, "rev185exp", 2);
        jdbc.update("UPDATE file_details SET created_at = now() - interval '13 months' WHERE id = ?", v2Exp);
        fileService.deleteFileDetails(v2Exp, adminId);
        flushAndClear();
        int expEntry = entries.findRevisionEntriesOf(List.of(file2)).getFirst();
        stored(file2, 13);
        fileService.moveFile(file2, unprotected, adminId);
        flushAndClear();

        trashRestore.restore(expEntry, null, null, adminId);
        flushAndClear();
        assertThat(entries.findById(expEntry)).isEmpty();
    }

    @Test
    @DisplayName("moving, restoring, or reclassifying an empty subtree still protects separately binned origins (issue 186)")
    void movingRestoringOrReclassifyingEmptySubtreeProtectsBinnedOrigins() {
        int plainTarget = FolderFixture.tag(folderRepository, category, admin, "Plain" + TestData.nextSequence()).getId();

        // 1) Moving an otherwise empty folder whose separately binned file is covered by an ancestor rule.
        int sub = childFolder(records, "SubMove");
        int binned = file(sub, "binned-move");
        fileService.deleteCompleteFileById(binned, adminId);
        flushAndClear();
        rule(records, null, 12);
        String originBefore = entries.findByFileInfoId(binned).orElseThrow().getOriginPath();

        refused("retention.refused.leavesRule", () -> folderService.move(sub, plainTarget, adminId));
        assertThat(entries.findByFileInfoId(binned).orElseThrow().getOriginPath()).isEqualTo(originBefore);

        // Equivalent protection at destination allows the move.
        rule(elsewhere, null, 12);
        folderService.move(sub, elsewhere, adminId);
        flushAndClear();
        assertThat(entries.findByFileInfoId(binned).orElseThrow().getOriginPath()).contains("/" + elsewhere + "/");

        // 2) Restoring an otherwise empty binned folder elsewhere when a file deleted from it earlier is still kept.
        int records2 = FolderFixture.tag(folderRepository, category, admin, "Rec2_" + TestData.nextSequence()).getId();
        int sub2 = childFolder(records2, "SubRestore");
        int binned2 = file(sub2, "binned-restore");
        fileService.deleteCompleteFileById(binned2, adminId);
        flushAndClear();
        folderDeleteService.deleteEmpty(sub2, adminId);
        flushAndClear();
        rule(records2, null, 12);
        int sub2Entry = entries.findByFolderId(sub2).orElseThrow().getId();

        refused("retention.refused.leavesRule", () -> trashRestore.restore(sub2Entry, plainTarget, null, adminId));
        assertThat(entries.findById(sub2Entry)).isPresent();

        // After the binned file expires, restoring the folder to an unprotected parent succeeds.
        stored(binned2, 13);
        trashRestore.restore(sub2Entry, plainTarget, null, adminId);
        flushAndClear();
        assertThat(entries.findById(sub2Entry)).isEmpty();

        // 3) Reclassifying an otherwise empty folder while a separately binned file under it is still kept by its class rule.
        ClassFixture.Classes classes = ClassFixture.classes(classService, adminId);
        int cls = classes.statement();
        int sub3 = childFolder(plainTarget, "SubClass");
        classAssignment.set(sub3, cls, adminId);
        int binned3 = file(sub3, "binned-class");
        fileService.deleteCompleteFileById(binned3, adminId);
        flushAndClear();
        rule(null, cls, 12);

        refused("retention.refused.leavesRule", () -> classAssignment.set(sub3, null, adminId));

        // Once expired, clearing the class succeeds.
        stored(binned3, 13);
        classAssignment.set(sub3, null, adminId);
        flushAndClear();
        assertThat(folderRepository.findById(sub3).orElseThrow().getFolderClass()).isNull();
    }

    @Test
    @DisplayName("purging a class-bearing folder is refused while surviving bin entries rely on its class, released after expiry or when another ancestor preserves it (issue 187)")
    void classBearingFolderCannotBePurgedWhileSurvivingBinEntriesDependOnIt() {
        ClassFixture.Classes classes = ClassFixture.classes(classService, adminId);
        int cls = classes.statement();

        // 1) Class-only rule (folder_id IS NULL): manual and scheduled purge both keep the binned folder until expiry.
        int holder1 = childFolder(elsewhere, "ClassOnly");
        classAssignment.set(holder1, cls, adminId);
        int file1 = file(holder1, "class-only-file");
        fileService.deleteCompleteFileById(file1, adminId);
        flushAndClear();
        rule(null, cls, 12);
        folderDeleteService.deleteEmpty(holder1, adminId);
        flushAndClear();

        int folderEntry1 = entries.findByFolderId(holder1).orElseThrow().getId();
        int fileEntry1 = entries.findByFileInfoId(file1).orElseThrow().getId();

        assertThatThrownBy(() -> trashPurge.purge(folderEntry1, adminId))
                .isInstanceOf(DependencyResourceException.class)
                .hasMessageContaining("retention rule");
        entityManager.clear();

        // Scheduled nightly purge also keeps the folder while file1 is unexpired.
        jdbc.update("UPDATE trash_entry SET deleted_at = now() - interval '4000 days' WHERE id = ?", folderEntry1);
        entityManager.clear();
        trashPurge.purgeExpired();
        flushAndClear();
        assertThat(entries.findById(folderEntry1)).isPresent();
        assertThat(entries.findById(fileEntry1)).isPresent();

        // Once file1's retention term expires, scheduled purge releases the folder cleanly.
        stored(file1, 13);
        trashPurge.purgeExpired();
        flushAndClear();
        assertThat(entries.findById(folderEntry1)).isEmpty();
        trashPurge.purge(fileEntry1, adminId);
        flushAndClear();

        // 2) Class rule scoped to a surviving ancestor (records + cls2), and a second matching ancestor preserving the term.
        int cls2 = classes.documents();
        int child = childFolder(records, "ScopedClass");
        classAssignment.set(child, cls2, adminId);
        int file2 = file(child, "scoped-class-file");
        fileService.deleteCompleteFileById(file2, adminId);
        flushAndClear();
        rule(records, cls2, 12);
        folderDeleteService.deleteEmpty(child, adminId);
        flushAndClear();

        int childFolderEntry = entries.findByFolderId(child).orElseThrow().getId();
        int file2Entry = entries.findByFileInfoId(file2).orElseThrow().getId();

        assertThatThrownBy(() -> trashPurge.purge(childFolderEntry, adminId))
                .isInstanceOf(DependencyResourceException.class)
                .hasMessageContaining("retention rule");
        entityManager.clear();

        // Giving the surviving ancestor (records) the same class preserves the 12-month term on file2,
        // so purging the empty child folder is now allowed while file2 remains protected.
        classAssignment.set(records, cls2, adminId);
        flushAndClear();
        trashPurge.purge(childFolderEntry, adminId);
        flushAndClear();
        assertThat(entries.findById(childFolderEntry)).isEmpty();
        assertThat(protection.ofFile(file2).kept()).isEqualTo(1);
        assertThatThrownBy(() -> trashPurge.purge(file2Entry, adminId))
                .isInstanceOf(DependencyResourceException.class);
    }

    private int childFolder(int parentId, String prefix) {
        Folder created = FolderFixture.tag(folderRepository, folderRepository.findById(parentId).orElseThrow(),
                admin, prefix + TestData.nextSequence());
        flushAndClear();
        return created.getId();
    }

    @Test
    @DisplayName("an item of a hold is taken out by its number, past what the page shows of it (issue 169)")
    void anItemPastThePage() {
        int file = file(records, "first of many");
        int hold = holds.place("many", "r", adminId);
        holds.holdFile(hold, file, adminId);
        int item = holds.items(hold).getFirst().id();
        jdbc.update("""
                INSERT INTO legal_hold_item (hold_id, title, added_at, added_by)
                SELECT ?, 'filler ' || n, now(), ? FROM generate_series(1, 500) n""", hold, adminId);
        assertThat(holds.items(hold)).extracting(LegalHolds.Item::id).doesNotContain(item);
        holds.removeItem(hold, item, adminId);
        assertThat(protection.ofFile(file).onHold()).isFalse();
    }

    // ------------------------------------------------------------------ the disposal list

    @Test
    @DisplayName("due: every revision's time up by the longest rule, on no hold, in the reader's folders - deleted by choice, a refusal said")
    void theDisposalList() {
        int due = file(records, "due");
        int longer = file(records, "due longest");
        int young = file(records, "young");
        int held = file(records, "held");
        int noRule = file(elsewhere, "no rule");
        int newVersion = file(records, "new version");
        for (int file : List.of(due, held, noRule, newVersion)) {
            stored(file, 14);
        }
        stored(longer, 40);
        version(newVersion, "new version", 2);
        rule(records, null, 12);
        rule(records, null, 6);
        holds.holdFile(holds.place("h", "r", adminId), held, adminId);

        assertThat(listed(adminId)).containsSubsequence(longer, due).doesNotContain(young, held, noRule, newVersion);
        assertThat(disposal.page(adminId, 0, 1).more()).isTrue();
        assertThat(disposal.page(adminId, 0, 1).items()).singleElement().satisfies(first -> {
            assertThat(first.fileInfoId()).isEqualTo(longer);
            assertThat(first.rule()).isEqualTo("rule 12");
            assertThat(first.revisions()).isEqualTo(1);
        });
        assertThat(listed(reader(elsewhere, FolderPermission.WRITE))).isEmpty();
        assertThat(listed(reader(records, FolderPermission.READ))).containsExactly(longer, due);

        assertThat(disposal.dispose(List.of(due, held, young, due), adminId)).isEqualTo(new DisposalList.Disposed(1, 2));
        flushAndClear();
        BinAssert.fileInBin(jdbc, due);
        assertThat(listed(adminId)).contains(longer).doesNotContain(due);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM action_history WHERE action_description = 'DISPOSE FILE_INFO' AND entity_id = ?", Integer.class, due))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private List<Integer> listed(int principalId) {
        return disposal.page(principalId, 0, 200).items().stream().map(DisposalList.Due::fileInfoId).toList();
    }

    private int rule(Integer folderId, Integer classId, int months) {
        return rules.create(new Draft("rule " + months, folderId, classId, months, Unit.MONTHS, null), adminId);
    }

    private void invalid(String messageCode, Draft draft) {
        assertThatThrownBy(() -> rules.create(draft, adminId)).isInstanceOfSatisfying(InvalidDataException.class,
                e -> assertThat(e.getMessageCode()).contains(messageCode));
    }

    private void refused(String messageCode, ThrowingCallable what) {
        assertThatThrownBy(what).isInstanceOfSatisfying(RetainedException.class, e -> assertThat(e.getMessageCode()).contains(messageCode));
        entityManager.clear();
    }

    private int reader(int folderId, FolderPermission permission) {
        User user = userRepository.save(TestData.user());
        user.replaceFolderGrants(List.of(new UserFolderGrant(user, folderRepository.findById(folderId).orElseThrow(), permission)));
        int id = userRepository.save(user).getId();
        flushAndClear();
        return id;
    }

    private int revision(int fileId, int version) {
        return jdbc.queryForObject("SELECT id FROM file_details WHERE file_info_id = ? AND version = ?", Integer.class, fileId, version);
    }

    private int version(int fileId, String name, int version) {
        FileUploadDTO request = new FileUploadDTO();
        request.setFileId(fileId);
        request.setFileName(name);
        request.setFileNameWithoutExtension(name);
        request.setVersion(version);
        request.setType("version");
        request.setFileDetailsDescription("v");
        request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain", ("v" + version).getBytes(StandardCharsets.UTF_8)));
        fileService.createNewFileDetails(request, adminId);
        flushAndClear();
        return revision(fileId, version);
    }

    private int file(int folderId, String name) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("d");
        request.setFileNameDescription(name);
        request.setFolderId(folderId);
        request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain", name.getBytes(StandardCharsets.UTF_8)));
        int id = fileService.createNewFile(request, adminId, FileService.PRIVATE).getFileInfoId();
        flushAndClear();
        return id;
    }

    /** The file, and every revision of it, stored so many months ago. */
    private void stored(int fileId, int monthsAgo) {
        jdbc.update("UPDATE file_details SET created_at = now() - make_interval(months => ?) WHERE file_info_id = ?", monthsAgo, fileId);
        jdbc.update("UPDATE file_info SET created_at = now() - make_interval(months => ?) WHERE id = ?", monthsAgo, fileId);
        entityManager.clear();
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }
}
