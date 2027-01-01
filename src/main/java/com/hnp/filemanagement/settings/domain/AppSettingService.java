package com.hnp.filemanagement.settings.domain;

import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.settings.persistence.AppSettingRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * The settings an administrator changes at run time, each a typed accessor over one row of
 * {@code app_setting}. Read on every use - one lookup by unique key - rather than cached: the
 * one reader that matters is the security chain deciding whether an anonymous visitor may see
 * the public files, and a stale answer there is worse than a cheap query.
 *
 * <p>A setting's default is what the migration seeded and, should the row be missing, what the
 * accessor falls back to - the two are kept the same on purpose.
 */
@Service
@Transactional(readOnly = true)
public class AppSettingService {

    /** Whether {@code /files/public-files} and {@code /files/public-download} answer without a sign-in. */
    public static final String PUBLIC_FILES_ANONYMOUS = "public-files.anonymous";

    /** Optional top-level folder under {@code Home} dedicated to Document Control (controlled docs & revisions). */
    public static final String DOC_CONTROL_ROOT_FOLDER_ID = "document-control.root-folder-id";

    /** Optional top-level folder under {@code Home} dedicated to raw Word ({@code .docx}) template files (roadmap 8.27). */
    public static final String WORD_TEMPLATE_ROOT_FOLDER_ID = "word-template.root-folder-id";

    public record RootFolderOption(int id, String name, String displayName) {}

    private final AppSettingRepository appSettingRepository;
    private final UserRepository userRepository;
    private final ActionHistoryService actionHistoryService;
    private final FolderRepository folderRepository;
    private final FolderService folderService;

    public AppSettingService(AppSettingRepository appSettingRepository, UserRepository userRepository,
                             ActionHistoryService actionHistoryService, FolderRepository folderRepository,
                             FolderService folderService) {
        this.appSettingRepository = appSettingRepository;
        this.userRepository = userRepository;
        this.actionHistoryService = actionHistoryService;
        this.folderRepository = folderRepository;
        this.folderService = folderService;
    }

    /** Whether the public files may be browsed and downloaded by someone who is not signed in. Open unless turned off. */
    public boolean isPublicFilesAnonymous() {
        return appSettingRepository.findByKey(PUBLIC_FILES_ANONYMOUS)
                .map(setting -> Boolean.parseBoolean(setting.getValue()))
                .orElse(true);
    }

    @Transactional
    public void setPublicFilesAnonymous(boolean anonymous, int principalId) {
        saveSetting(PUBLIC_FILES_ANONYMOUS, Boolean.toString(anonymous), principalId);
    }

    /** Returns the configured top-level Document Control folder id if set and still active outside the recycle bin. */
    public Optional<Integer> getDocControlRootFolderId() {
        return getDedicatedRootFolderId(DOC_CONTROL_ROOT_FOLDER_ID);
    }

    /** Returns the configured top-level Word Templates folder id if set and still active outside the recycle bin. */
    public Optional<Integer> getWordTemplateRootFolderId() {
        return getDedicatedRootFolderId(WORD_TEMPLATE_ROOT_FOLDER_ID);
    }

    private Optional<Integer> getDedicatedRootFolderId(String settingKey) {
        return appSettingRepository.findByKey(settingKey)
                .map(AppSetting::getValue)
                .filter(v -> v != null && !v.isBlank())
                .flatMap(v -> {
                    try {
                        int id = Integer.parseInt(v.trim());
                        return folderRepository.findById(id)
                                .filter(f -> f.getKind() == FolderKind.FOLDER
                                        && f.getPath() != null && !f.getPath().startsWith("/0/"))
                                .map(Folder::getId);
                    } catch (NumberFormatException e) {
                        return Optional.empty();
                    }
                });
    }

    /** Lists all top-level (depth 1) regular folders directly under Home eligible as a dedicated module root folder. */
    public List<RootFolderOption> listRootCandidateFolders() {
        Folder root = folderService.root();
        return folderRepository.findByParentIdOrderByNameAsc(root.getId()).stream()
                .filter(f -> f.getKind() == FolderKind.FOLDER)
                .filter(f -> f.getPath() != null && !f.getPath().startsWith("/0/"))
                .map(f -> new RootFolderOption(f.getId(), f.getName(),
                        f.getDisplayName() != null && !f.getDisplayName().isBlank() ? f.getDisplayName() : f.getName()))
                .toList();
    }

    /** Assigns (or clears when {@code folderId == null}) the dedicated top-level Document Control folder under Home. */
    @Transactional
    public void setDocControlRootFolderId(Integer folderId, int principalId) {
        if (folderId != null) {
            requireTopLevelRegularFolder(folderId, "Document Control");
            if (getWordTemplateRootFolderId().filter(folderId::equals).isPresent()) {
                throw new InvalidDataException(
                        "Document Control and Word Templates root folders must be different",
                        "generalSettings.rootFolder.conflict");
            }
        }
        saveSetting(DOC_CONTROL_ROOT_FOLDER_ID, folderId == null ? "" : String.valueOf(folderId), principalId);
    }

    /** Assigns (or clears when {@code folderId == null}) the dedicated top-level Word Templates folder under Home. */
    @Transactional
    public void setWordTemplateRootFolderId(Integer folderId, int principalId) {
        if (folderId != null) {
            requireTopLevelRegularFolder(folderId, "Word Templates");
            if (getDocControlRootFolderId().filter(folderId::equals).isPresent()) {
                throw new InvalidDataException(
                        "Word Templates and Document Control root folders must be different",
                        "generalSettings.rootFolder.conflict");
            }
        }
        saveSetting(WORD_TEMPLATE_ROOT_FOLDER_ID, folderId == null ? "" : String.valueOf(folderId), principalId);
    }

    /** Creates a new top-level folder under Home and sets it as the dedicated Document Control root folder. */
    @Transactional
    public int createAndSelectDocControlRootFolder(String folderName, int principalId) {
        String name = (folderName == null || folderName.isBlank()) ? "DocumentControl" : folderName.trim();
        int folderId = ensureTopLevelRegularFolder(name, principalId);
        setDocControlRootFolderId(folderId, principalId);
        return folderId;
    }

    /** Creates a new top-level folder under Home and sets it as the dedicated Word Templates root folder. */
    @Transactional
    public int createAndSelectWordTemplateRootFolder(String folderName, int principalId) {
        String name = (folderName == null || folderName.isBlank()) ? "WordTemplates" : folderName.trim();
        int folderId = ensureTopLevelRegularFolder(name, principalId);
        setWordTemplateRootFolderId(folderId, principalId);
        return folderId;
    }

    private void requireTopLevelRegularFolder(int folderId, String label) {
        Folder folder = folderRepository.findById(folderId)
                .orElseThrow(() -> new InvalidDataException("folder not found: id=" + folderId));
        Folder root = folderService.root();
        boolean isTopLevelRegular = folder.getKind() == FolderKind.FOLDER
                && folder.getParent() != null && folder.getParent().getId().equals(root.getId())
                && folder.getPath() != null && !folder.getPath().startsWith("/0/");
        if (!isTopLevelRegular) {
            throw new InvalidDataException(label + " root folder must be a regular top-level folder directly under Home");
        }
    }

    private int ensureTopLevelRegularFolder(String name, int principalId) {
        Folder root = folderService.root();
        return folderRepository.findByParentIdAndNameIgnoreCase(root.getId(), name)
                .filter(f -> f.getKind() == FolderKind.FOLDER)
                .map(Folder::getId)
                .orElseGet(() -> folderService.create(root.getId(), name, name, null, name, principalId).id());
    }

    private void saveSetting(String key, String value, int principalId) {
        AppSetting setting = appSettingRepository.findByKey(key).orElseGet(() -> {
            AppSetting created = new AppSetting();
            created.setKey(key);
            return created;
        });
        String before = setting.getValue();
        setting.setValue(value);
        setting.setUpdatedBy(userRepository.getReferenceById(principalId));
        AppSetting saved = appSettingRepository.save(setting);

        actionHistoryService.saveActionHistory(EntityEnum.AppSetting, saved.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE APP_SETTING", "UPDATE " + key + " from " + before + " to " + value);
    }
}
