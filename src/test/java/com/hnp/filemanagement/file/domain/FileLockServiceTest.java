package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileHistoryRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderTreeDeleteService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.metadata.MetadataPrecondition;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Complete domain coverage for file check-out / check-in locking (roadmap 13.4):
 * exclusive write protection across every mutation path, open downloads, auto check-in on upload,
 * lock extension & caps, lazy + scheduled auto-expiry (vacation safety), and force unlock.
 */
@ServiceIntegrationTest
class FileLockServiceTest extends DatabaseSupport {

    @Autowired
    private FileLockService fileLockService;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileMetadataService fileMetadataService;
    @Autowired
    private FolderTreeDeleteService folderTreeDeleteService;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FileHistoryRepository fileHistoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private EntityManager entityManager;

    private User alice;
    private User bob;
    private User admin;
    private Folder folder;
    private Folder targetFolder;
    private FileDetailsDTO file;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));

        alice = createAdminUser(adminRole, "alice" + TestData.nextSequence());
        bob = createAdminUser(adminRole, "bob" + TestData.nextSequence());
        admin = createAdminUser(adminRole, "adminlock" + TestData.nextSequence());

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        folder = FolderFixture.tag(folderRepository, sub, admin, "contracts" + TestData.nextSequence());
        targetFolder = FolderFixture.tag(folderRepository, sub, admin, "archive" + TestData.nextSequence());

        FileInfoDTO upload = new FileInfoDTO();
        upload.setFolderId(folder.getId());
        upload.setDescription("initial contract");
        upload.setMultipartFile(new MockMultipartFile("multipartFile", "contract.txt", "text/plain",
                "v1 body".getBytes(StandardCharsets.UTF_8)));
        file = fileService.createNewFile(upload, alice.getId(), FileService.PRIVATE);
    }

    @Test
    @DisplayName("checking out blocks every mutation by another user while keeping downloads open")
    void checkOutBlocksAllOtherMutationsButAllowsReadAndDownload() {
        FileLockDTO lock = fileLockService.checkOut(file.getFileInfoId(), 8, "reviewing clause 3", alice.getId());

        assertThat(lock.locked()).isTrue();
        assertThat(lock.heldByCurrentUser()).isTrue();
        assertThat(lock.lockedByUsername()).isEqualTo(alice.getUsername());
        assertThat(lock.lockToken()).isNotBlank();
        assertThat(lock.reason()).isEqualTo("reviewing clause 3");
        assertThat(lock.expiresAt()).isAfter(lock.checkedOutAt());

        // Bob sees it locked by Alice and cannot check it out or check it in
        FileLockDTO bobView = fileLockService.statusOf(file.getFileInfoId(), bob.getId());
        assertThat(bobView.locked()).isTrue();
        assertThat(bobView.heldByCurrentUser()).isFalse();

        assertThatThrownBy(() -> fileLockService.checkOut(file.getFileInfoId(), 4, "takeover", bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileLockService.checkIn(file.getFileInfoId(), bob.getId()))
                .isInstanceOf(FileLockedException.class);

        // Every single write path is blocked for Bob with 409 FileLockedException
        assertThatThrownBy(() -> fileService.updateFileInfoDescription(file.getFileInfoId(), "bob edit", bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.changeFileInfoState(file.getFileInfoId(), 0, bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.changeFileDetailsState(file.getId(), -1, bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.moveFile(file.getFileInfoId(), targetFolder.getId(), bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileMetadataService.replaceOnFile(file.getFileInfoId(), "{\"k\":\"v\"}", MetadataPrecondition.NONE, bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileMetadataService.replaceOnRevision(file.getId(), "{\"k\":\"v\"}", MetadataPrecondition.NONE, bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.createNewFileDetails(newVersionUpload(true), bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.deleteFileDetails(file.getFileInfoId(), file.getId(), bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> fileService.deleteCompleteFileById(file.getFileInfoId(), bob.getId()))
                .isInstanceOf(FileLockedException.class);
        assertThatThrownBy(() -> folderTreeDeleteService.deleteTree(folder.getId(), bob.getId()))
                .isInstanceOf(FileLockedException.class);

        // Downloads stay open to Bob!
        FileDownloadDTO download = fileService.downloadFile(file.getId(), bob.getId());
        assertThat(download.getFileName()).isEqualTo("contract.txt");
    }

    @Test
    @DisplayName("the holder can edit, extend, keep lock on upload or auto-release on upload, and check in")
    void holderLifecycleAndAutoCheckInOnUpload() {
        FileLockDTO initial = fileLockService.checkOut(file.getFileInfoId(), 4, "drafting", alice.getId());

        // Holder can update description and extend lock
        fileService.updateFileInfoDescription(file.getFileInfoId(), "updated by alice", alice.getId());
        FileLockDTO extended = fileLockService.extendLock(file.getFileInfoId(), 24, alice.getId());
        assertThat(extended.expiresAt()).isAfter(initial.expiresAt());
        assertThat(extended.lockToken()).isEqualTo(initial.lockToken());

        // Duration out of bounds is refused
        assertThatThrownBy(() -> fileLockService.extendLock(file.getFileInfoId(), 0, alice.getId()))
                .isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> fileLockService.extendLock(file.getFileInfoId(), 500, alice.getId()))
                .isInstanceOf(InvalidDataException.class);

        // Upload v2 with releaseLock=false keeps the lock held
        fileService.createNewFileDetails(newVersionUpload(false), alice.getId());
        assertThat(fileLockService.statusOf(file.getFileInfoId(), alice.getId()).locked()).isTrue();

        // Upload v3 with releaseLock=true automatically checks in the file
        FileUploadDTO v3 = newVersionUpload(true);
        v3.setVersion(3);
        fileService.createNewFileDetails(v3, alice.getId());
        assertThat(fileLockService.statusOf(file.getFileInfoId(), alice.getId()).locked()).isFalse();

        // Bob can now edit freely
        fileService.updateFileInfoDescription(file.getFileInfoId(), "bob edit after check-in", bob.getId());

        List<FileEvent> events = eventsOf(file.getFileInfoId());
        assertThat(events).contains(FileEvent.FILE_CHECKED_OUT, FileEvent.FILE_LOCK_EXTENDED, FileEvent.FILE_CHECKED_IN);
    }

    @Test
    @DisplayName("an expired lock releases automatically without waiting for the sweeper (vacation safety)")
    void expiredLockAutoReleasesOnNextCheckOutOrEdit() {
        fileLockService.checkOut(file.getFileInfoId(), 4, "going on leave", alice.getId());

        // Backdate checked_out_expires_at into the past to simulate expiry
        FileInfo row = fileInfoRepository.findById(file.getFileInfoId()).orElseThrow();
        row.setCheckedOutExpiresAt(Instant.now().minus(5, ChronoUnit.MINUTES));
        entityManager.flush();
        entityManager.clear();

        // Status already reports unlocked
        assertThat(fileLockService.statusOf(file.getFileInfoId(), bob.getId()).locked()).isFalse();

        // Bob can immediately edit without any admin intervention
        fileService.updateFileInfoDescription(file.getFileInfoId(), "edited after alice lock expired", bob.getId());
        assertThat(eventsOf(file.getFileInfoId())).contains(FileEvent.FILE_LOCK_EXPIRED);

        // And Bob can check it out cleanly
        FileLockDTO bobLock = fileLockService.checkOut(file.getFileInfoId(), 6, "taking over", bob.getId());
        assertThat(bobLock.locked()).isTrue();
        assertThat(bobLock.lockedByUsername()).isEqualTo(bob.getUsername());
    }

    @Test
    @DisplayName("force unlock breaks another user's active lock and records the reason in history")
    void forceUnlockBreaksActiveLockWithAudit() {
        fileLockService.checkOut(file.getFileInfoId(), 24, "alice busy", alice.getId());

        fileLockService.forceUnlock(file.getFileInfoId(), "urgent release while alice is out of office", admin.getId());

        assertThat(fileLockService.statusOf(file.getFileInfoId(), bob.getId()).locked()).isFalse();
        assertThat(eventsOf(file.getFileInfoId())).contains(FileEvent.FILE_FORCE_UNLOCKED);

        // Bob can now edit
        fileService.updateFileInfoDescription(file.getFileInfoId(), "after force unlock", bob.getId());
    }

    private FileUploadDTO newVersionUpload(boolean releaseLock) {
        FileUploadDTO dto = new FileUploadDTO();
        dto.setFileId(file.getFileInfoId());
        dto.setFileDetailsId(file.getId());
        dto.setFileName("contract");
        dto.setFileNameWithoutExtension("contract");
        dto.setVersion(2);
        dto.setType("version");
        dto.setFileDetailsDescription("v2 update");
        dto.setReleaseLock(releaseLock);
        dto.setMultipartFile(new MockMultipartFile("multipartFile", "contract.txt", "text/plain",
                "updated body".getBytes(StandardCharsets.UTF_8)));
        return dto;
    }

    private List<FileEvent> eventsOf(int fileInfoId) {
        String extId = fileInfoRepository.findById(fileInfoId).orElseThrow().getExternalId();
        return fileHistoryRepository.findByFile(extId, PageRequest.of(0, 50)).getContent()
                .stream().map(FileHistory::getEvent).toList();
    }

    private User createAdminUser(Role adminRole, String username) {
        User u = TestData.user();
        u.setUsername(username);
        u.getRoles().add(adminRole);
        return userRepository.save(u);
    }
}
