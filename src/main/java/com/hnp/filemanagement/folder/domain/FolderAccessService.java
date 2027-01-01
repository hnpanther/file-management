package com.hnp.filemanagement.folder.domain;

import com.hnp.filemanagement.identity.security.ActingApiKey;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.settings.persistence.AppSettingRepository;
import com.hnp.filemanagement.folder.persistence.GrantedPath;
import com.hnp.filemanagement.folder.persistence.RoleGrantedPath;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * The second of the two authorization questions: <em>may this user touch this folder?</em>
 * (roadmap 6.6).
 *
 * <p>The first question — may they perform this operation at all — is the {@code PermissionEnum} on
 * the endpoint and is unchanged. Both must pass, and they are separate because "may upload a file"
 * and "may upload <em>here</em>" are different facts. Until this existed only the first was asked,
 * which is why anyone holding {@code DOWNLOAD_FILE} could download every file in the system
 * ({@code docs/issues.md}, issue 14).
 *
 * <p><b>Enforcement is on by default in the shipped configuration</b> ({@code application.properties}
 * sets {@code filemanagement.folder-access.enabled=true}, issue 197): access is closed until
 * granted, so a fresh production deployment never opens every folder to non-administrators by
 * accident. Grant the folders on the role edit page ({@code RoleService.updateFoldersOfRole}) and
 * check what each role reaches; setting the flag to {@code false} is an explicit, time-limited
 * override where {@link #accessFor(int)} answers "unrestricted" for every <em>person</em>.
 * Administrators are unaffected either way. An API key is outside the flag: it reaches its own
 * grants and nothing else, on every route, whatever the flag says.
 */
@Service
@Transactional(readOnly = true)
public class FolderAccessService {

    public static final String BROWSE = "hasAuthority('REST_GET_FOLDER_CONTENT') || hasAuthority('FILE_EXPLORER_PAGE') || hasAuthority('ADMIN')";

    private static final String ADMIN_ROLE = com.hnp.filemanagement.identity.domain.FixedRole.ADMIN.roleName();

    private final AppSettingRepository settings;
    private final FolderRepository folderRepository;
    private final RoleRepository roleRepository;
    private final boolean enforced;

    public FolderAccessService(FolderRepository folderRepository,
                               AppSettingRepository settings,
                               RoleRepository roleRepository,
                               FileManagementProperties properties) {
        boolean enforced = properties.folderAccess().enabled();
        this.settings = settings;
        this.folderRepository = folderRepository;
        this.roleRepository = roleRepository;
        this.enforced = enforced;
    }

    /** Whether folder-level access is being enforced at all. */
    public boolean isEnforced() {
        return enforced;
    }

    /**
     * Everything this person may reach, resolved in at most two queries.
     *
     * <p>Resolve it once per request and pass it down. Re-resolving per row would put two queries on
     * every item of every list, and — worse — could answer differently halfway through one page.
     */
    public FolderAccess accessFor(int principalId) {
        // Before the flag, and before the administrator shortcut. A request made with an API key
        // reaches what the key was granted and nothing else, however powerful the person who
        // created it - and that person is who `principalId` names, because the audit trail has to
        // land on them. The flag below exists so that switching enforcement on cannot lock people
        // out before their roles have grants; a key is created with its grants, on a page that
        // offers nothing else, so there is no such moment for it and its scope always applies.
        Integer apiKeyId = currentApiKeyId();
        if (apiKeyId != null) {
            return accessForApiKey(apiKeyId);
        }

        if (!enforced) {
            return FolderAccess.everything();
        }

        if (roleRepository.userHasRole(principalId, ADMIN_ROLE)) {
            // No grant rows are needed for the administrator role, and none are read.
            return FolderAccess.everything();
        }

        List<GrantedPath> granted = new ArrayList<>(folderRepository.findGrantsDirectly(principalId));
        // The roles' folder grants, and their class grants (roadmap Phase 14) as the paths they cover: the same
        // folders the SQL reaches through class_path (GrantedFolderPath), and the ones the explorer shows the way to.
        // With them, what was given folder by folder, and the folders of what was given file by file (roadmap 13.25).
        boolean classGrants = false;
        boolean folderShares = false;
        List<String> openedIn = new ArrayList<>();
        for (RoleGrantedPath grant : folderRepository.findGrantsThroughRolesAndShares(principalId)) {
            switch (grant.getKind()) {
                case "CLASS_GRANT" -> classGrants = true;
                case "OPENED_FILE" -> openedIn.add(grant.getPath());
                default -> {
                    folderShares |= "SHARED_FOLDER".equals(grant.getKind());
                    granted.add(new GrantedPath(grant.getPath(), FolderPermission.valueOf(grant.getPermission())));
                }
            }
        }
        return FolderAccess.of(granted, classGrants, folderShares, openedIn);
    }

    /**
     * The API key this request was made with, or null when a person made it.
     *
     * <p><b>Read from the security context rather than passed in, and that is a deliberate trade.</b>
     * Threading it through would mean an extra parameter on every service method that takes a
     * {@code principalId} and on every one of their callers — and every one of those is a place to
     * forget it, on a security check, silently. Whether a request is a key's is a property of the
     * request, which is what the security context is; resolving it in the one method that answers
     * "what may this request reach" keeps it impossible to miss.
     */
    private static Integer currentApiKeyId() {
        return ActingApiKey.currentId();
    }

    /**
     * The access for one request, whoever made it.
     *
     * <p>A request authenticated with an API key reaches the folders granted to <em>the key</em>,
     * not the folders granted to the person who created it. The two are separate on purpose: a key
     * is issued for one integration and scoped to what that integration needs, and it must not
     * silently widen when its creator is given a new role.
     *
     * @param apiKeyId null for a person, the key's id when a key is acting
     */
    public FolderAccess accessFor(int principalId, Integer apiKeyId) {
        return apiKeyId == null ? accessFor(principalId) : accessForApiKey(apiKeyId);
    }

    /**
     * Everything one API key may reach, resolved the same way and reduced the same way - and
     * whatever the enforcement flag says: a key is created with its grants, so there is no
     * "before the grants exist" moment the flag protects people from.
     */
    public FolderAccess accessForApiKey(int apiKeyId) {
        // No administrator shortcut here, deliberately. A key is scoped to what it was granted and
        // to nothing else, however powerful the person who created it happens to be.
        return FolderAccess.of(folderRepository.findGrantsOfApiKey(apiKeyId));
    }

    /**
     * One folder by its own id, which is how the tree addresses a node.
     *
     * <p>A missing id is a bad request rather than a refusal: the caller named something that does
     * not exist, which is a different answer from "you may not see it" and deserves a different
     * status.
     */
    public Folder requireFolder(int folderId) {
        return folderRepository.findById(folderId).orElseThrow(
                () -> new InvalidDataException("folder not found, id=" + folderId));
    }

    /**
     * How a list query applies this person's - or this request's key's - folder access: the filter
     * the file list, the explorer's search, the history, the download log and the share links push
     * into their queries ({@link GrantedFolderPath}).
     *
     * <p>Not the readable folders as a set of ids, which is what it was until 2.11.0: a grant over
     * a hundred thousand folders made that a statement with a hundred thousand parameters, which
     * PostgreSQL refuses past 65,535 - and loaded every one of those folders to build it.
     */
    public FolderReadScope readScope(int principalId) {
        return readScope(accessFor(principalId), principalId);
    }

    /** {@link #readScope(int)} from an access already resolved for this request. */
    public FolderReadScope readScope(FolderAccess access, int principalId) {
        if (access.unrestricted()) {
            return FolderReadScope.everything();
        }
        Integer apiKeyId = currentApiKeyId();
        return apiKeyId != null
                ? FolderReadScope.ofApiKey(apiKeyId, access.isEmpty())
                : FolderReadScope.ofUser(principalId, access.isEmpty(), access.hasClassGrants(), access.hasFolderShares(),
                        access.hasOpenedFiles());
    }

    // ------------------------------------------------------------------ by the file's own folder (roadmap 7.2 step 3)

    /**
     * Refuses unless this file's own folder is readable - the check for a download and a file
     * page, answered from {@code file_info.folder_id}, which every file has (Phase 7 step 4).
     */
    public void requireReadAccess(FolderAccess access, FileInfo file) {
        requireOutsideBin(file);
        if (!holdsOn(access, file, FolderPermission.READ)) {
            throw new AccessDeniedException("no folder access to file id=" + file.getId());
        }
    }

    /**
     * Refuses unless this file may be <em>opened</em>: its folder may be read, or the file itself was given to this person
     * (roadmap 13.25). For the page of a file, its versions, its preview and its bytes - and for nothing else: whoever was
     * given one file does not lock it, hold it, make a public link to it or give it on, all of which ask
     * {@link #requireReadAccess(FolderAccess, FileInfo)} or more.
     */
    public void requireOpenAccess(FolderAccess access, FileInfo file, int principalId) {
        requireOutsideBin(file);
        if (!allowsOpening(access, file, principalId)) {
            throw new AccessDeniedException("no access to file id=" + file.getId());
        }
    }

    /**
     * {@link #requireOpenAccess} as an answer. The database is asked only for a file in a folder that holds one given to
     * this person, so nobody else's listing costs a statement more - and never for a request made with an API key, whose
     * access has no such folders ({@link #accessForApiKey}).
     */
    public boolean allowsOpening(FolderAccess access, FileInfo file, int principalId) {
        return allowsRead(access, file)
                || access.holdsOpenedFiles(file.getFolder().getPath()) && folderRepository.isOpenedTo(file.getId(), principalId);
    }

    /** Includes transit ancestors needed to reach a grant, without granting their files. */
    public boolean visibleInExplorer(FolderAccess access, Folder folder) {
        return !Bin.holds(folder) && (folder.getKind() == FolderKind.ROOT || access.visible(folder.getPath()));
    }

    public boolean allowsRead(FolderAccess access, FileInfo file) {
        return holdsOn(access, file, FolderPermission.READ);
    }

    /** Refuses unless documents may be filed into this folder - the check for a new file (roadmap 7.2 step 3, reader 5). */
    public void requireWriteAccess(FolderAccess access, Folder folder) {
        requireOutsideManagedRoots(folder);
        requireOutsideBin(folder);
        if (!access.canWrite(folder.getPath())) {
            throw new AccessDeniedException("no write access to folder id=" + folder.getId());
        }
    }

    /**
     * Refuses unless the folder <em>itself</em> may be changed - its name, its place, whether it is there - which is
     * a change to what its parent holds, and so takes {@code WRITE} on the parent (issue 111). {@code WRITE} on the
     * folder is for what is in it: whoever files into a bucket must not rename what every integration addresses.
     */
    public void requireChangeAccess(FolderAccess access, Folder folder) {
        requireOutsideManagedRoots(folder);
        requireOutsideBin(folder);
        requireWriteAccess(access, folder.getParent());
    }

    /**
     * {@link #requireChangeAccess} as an answer, for a page that offers the change or leaves it out. Asks the database
     * nothing: the parent's path is the folder's without its own id, and what is outside the IMS has a parent outside it.
     *
     * @param imsManaged whether the folder is the IMS's, which the page has found out already
     */
    static boolean allowsChange(FolderAccess access, Folder folder, boolean imsManaged) {
        String path = folder.getPath();
        String parentPath = path.substring(0, path.lastIndexOf('/', path.length() - 2) + 1);
        return folder.getParent() != null && !imsManaged && !Bin.holds(folder) && access.canWrite(parentPath);
    }

    public boolean allowsWrite(FolderAccess access, Folder folder) {
        return !Bin.holds(folder) && access.canWrite(folder.getPath()) && !isModuleManaged(folder);
    }

    private static final List<String> MANAGED_ROOT_SETTING_KEYS = List.of(
            "document-control.root-folder-id",
            "word-template.root-folder-id");

    boolean isModuleManaged(Folder folder) {
        for (String key : MANAGED_ROOT_SETTING_KEYS) {
            if (insideManagedRoot(folder, settings.findByKey(key).map(setting -> setting.getValue()).orElse(null))) {
                return true;
            }
        }
        return false;
    }

    static boolean insideManagedRoot(Folder folder, String rootId) {
        return rootId != null && !rootId.isBlank() && folder.getPath().contains("/" + rootId.trim() + "/");
    }

    private void requireOutsideManagedRoots(Folder folder) {
        if (isModuleManaged(folder)) {
            throw new AccessDeniedException("تغییر فایل‌های این پوشه فقط از طریق بخش اختصاصی آن مجاز است.");
        }
    }

    /** Moving or deleting an ancestor would also relocate a module-managed tree. */
    public void requireMovableTree(Folder folder) {
        requireOutsideManagedRoots(folder);
        for (String key : MANAGED_ROOT_SETTING_KEYS) {
            settings.findByKey(key).map(setting -> setting.getValue())
                    .filter(id -> id.matches("[0-9]+"))
                    .flatMap(id -> folderRepository.findById(Integer.valueOf(id)))
                    .filter(root -> root.getPath().startsWith(folder.getPath()))
                    .ifPresent(root -> {
                        throw new AccessDeniedException("این پوشه شامل مسیر اختصاصی سامانه است.");
                    });
        }
    }

    /** A new version or format is a write to the file's current folder. */
    public void requireWriteAccess(FolderAccess access, FileInfo file) {
        requireOutsideManagedRoots(file.getFolder());
        requireOutsideBin(file);
        if (!holdsOn(access, file, FolderPermission.WRITE)) {
            throw new AccessDeniedException("no write access to the folder of file id=" + file.getId());
        }
    }

    /**
     * A file in the recycle bin (roadmap 13.1) is not there for anybody, an administrator included, and an integration
     * that names it by its id is answered as for an id nobody has: a 404, not a refusal that would say it exists.
     * Only the bin's own services reach it.
     */
    public static void requireOutsideBin(FileInfo file) {
        if (Bin.holds(file.getFolder())) {
            throw new ResourceNotFoundException("file not found, id=" + file.getId() + " (in the recycle bin)");
        }
    }

    /** {@link #requireOutsideBin(FileInfo)} for a folder: the bin itself, and every folder in it. */
    public static void requireOutsideBin(Folder folder) {
        if (Bin.holds(folder)) {
            throw new ResourceNotFoundException("folder not found, id=" + folder.getId() + " (in the recycle bin)");
        }
    }

    private boolean holdsOn(FolderAccess access, FileInfo file, FolderPermission required) {
        Folder folder = file.getFolder();
        return required == FolderPermission.WRITE
                ? access.canWrite(folder.getPath())
                : access.canRead(folder.getPath());
    }
}
