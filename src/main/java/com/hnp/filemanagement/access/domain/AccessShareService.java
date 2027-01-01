package com.hnp.filemanagement.access.domain;

import com.hnp.filemanagement.access.persistence.AccessGrantReader;
import com.hnp.filemanagement.access.persistence.AccessShareRepository;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileEvent;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderTrails;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.ActingApiKey;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnit;
import com.hnp.filemanagement.doccontrol.core.persistence.OrgUnitRepository;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Giving a person, a role or a unit access to one file or one folder, and taking it back (roadmap 13.25) - for the web,
 * and for API v1, by the same rules.
 *
 * <p><b>Who may.</b> Whoever may write there: {@code WRITE} on the file's folder, or on the folder itself. Reading is not
 * enough, so nobody who was given a file gives it on. The right to do it at all is a permission of its own
 * ({@code GIVE_ACCESS}, {@code API_GIVE_ACCESS}). An API key gives within the folders granted to the key.
 *
 * <p><b>What it does.</b> It opens the file or the folder for reading - the page, the versions, the preview, the bytes -
 * to somebody the folders keep it from, and changes nothing for anybody else. What the reading asks is in
 * {@code AccessShareSql}; nothing is copied out here, so whoever joins a role or a unit later is in, and whoever leaves
 * it is out.
 *
 * <p>Not in the folders the IMS keeps ({@code requireWriteAccess} refuses): who reads a controlled document is the IMS's
 * to decide. Not the root or the folder of personal folders: everything, or everybody's, is given on the role page.
 */
@Service
@Transactional(readOnly = true)
public class AccessShareService {

    static final int MAX_NOTE_LENGTH = 500;
    /** How many of each kind a search for a recipient answers. */
    static final int RECIPIENTS_FOUND = 10;

    private static final Logger logger = LoggerFactory.getLogger(AccessShareService.class);

    private final AccessShareRepository shares;
    private final AccessGrantReader grants;
    private final FileInfoRepository files;
    private final FolderAccessService folderAccess;
    private final UserRepository users;
    private final RoleRepository roles;
    private final OrgUnitRepository units;
    private final ApiKeyRepository apiKeys;
    private final FileHistoryService fileHistory;
    private final ActionHistoryService actionHistory;
    private final NotificationService notifications;
    private final FolderTrails folderTrails;
    private final UiMessages messages;
    private final Clock clock;

    public AccessShareService(AccessShareRepository shares, AccessGrantReader grants, FileInfoRepository files,
                              FolderAccessService folderAccess, UserRepository users, RoleRepository roles,
                              OrgUnitRepository units, ApiKeyRepository apiKeys, FileHistoryService fileHistory,
                              ActionHistoryService actionHistory, NotificationService notifications,
                              FolderTrails folderTrails, UiMessages messages, Clock clock) {
        this.shares = shares;
        this.grants = grants;
        this.files = files;
        this.folderAccess = folderAccess;
        this.users = users;
        this.roles = roles;
        this.units = units;
        this.apiKeys = apiKeys;
        this.fileHistory = fileHistory;
        this.actionHistory = actionHistory;
        this.notifications = notifications;
        this.folderTrails = folderTrails;
        this.messages = messages;
        this.clock = clock;
    }

    /**
     * Whom, and until when.
     *
     * @param recipient       the username, the role's name or the unit's code, compared without case
     * @param includeSubUnits for a unit only: the units below it too
     * @param expiresAt       when it ends, or null for no end
     * @param note            why, or null
     */
    public record Gift(RecipientKind recipientType, String recipient, boolean includeSubUnits, Instant expiresAt, String note) {
    }

    /** The share, and whether it was made now - rather than one given before and changed. */
    public record Given(AccessShareDTO share, boolean created) {
    }

    // ------------------------------------------------------------------ giving

    /**
     * Gives access. Giving the same target to the same recipient again changes the share there is - its end, its note and
     * the units below - and starts one that had ended anew; so a client may repeat itself.
     *
     * @throws org.springframework.security.access.AccessDeniedException no {@code WRITE} there, or the IMS's folder
     * @throws ResourceNotFoundException                                 no such file, or it is in the recycle bin
     * @throws InvalidDataException                                      no such folder or recipient, an end already past
     */
    @Transactional
    public Given give(AccessTarget target, Gift gift, int principalId) {
        Place place = requireMayGive(target, principalId);
        // Whole seconds, as the row keeps them: the answer says what a later reading of it will.
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
        Instant until = gift.expiresAt() == null ? null : gift.expiresAt().truncatedTo(ChronoUnit.SECONDS);
        if (until != null && !until.isAfter(now)) {
            throw new InvalidDataException("access ends in the past: " + until, "access.invalid.expiry");
        }
        String note = gift.note() == null || gift.note().isBlank() ? null : gift.note().strip();
        if (note != null && note.length() > MAX_NOTE_LENGTH) {
            throw new InvalidDataException("a note is at most " + MAX_NOTE_LENGTH + " characters", "access.invalid.note", MAX_NOTE_LENGTH);
        }
        Recipient recipient = recipientOf(gift);

        AccessShare share = shares.findGiven(place.fileId(), place.folderId(), recipient.userId(), recipient.roleId(),
                recipient.unitId()).orElse(null);
        boolean created = share == null;
        // One that had ended is given anew: whoever gets it back is told, as for a first time.
        boolean opens = created || share.hasEndedAt(now);
        if (created) {
            share = new AccessShare();
            share.setExternalId(UUID.randomUUID().toString());
            share.setFile(place.file());
            share.setFolder(target.folderId() == null ? null : place.folder());
            share.setUser(recipient.user());
            share.setRole(recipient.role());
            share.setUnit(recipient.unit());
            share.setCreatedBy(users.getReferenceById(principalId));
            Integer keyId = ActingApiKey.currentId();
            share.setCreatedByApiKey(keyId == null ? null : apiKeys.getReferenceById(keyId));
            share.setCreatedAt(now);
        } else {
            share.setUpdatedAt(now);
        }
        share.setIncludeSubUnits(recipient.unit() != null && gift.includeSubUnits());
        share.setExpiresAt(until);
        share.setNote(note);
        try {
            share = shares.saveAndFlush(share);
        } catch (DataIntegrityViolationException givenMeanwhile) {
            throw new DuplicateResourceException("access to " + target + " was given to the same recipient at the same moment");
        }

        AccessShareDTO dto = AccessShareDTO.of(share, now);
        record(place, share, dto, created ? ActionEnum.CREATE : ActionEnum.UPDATE_VALUES, FileEvent.ACCESS_GIVEN, principalId);
        if (opens) {
            tell(place, share, principalId);
        }
        logger.info("access to {} given to {} id={} by user id={}, share id={}, until {}", target, dto.recipientType(),
                recipient.id(), principalId, share.getId(), until);
        return new Given(dto, created);
    }

    /**
     * Takes one share back: whoever it was given to stops reading at once, unless a folder or another share still lets
     * them.
     *
     * @throws ResourceNotFoundException the target has no such share
     */
    @Transactional
    public void takeBack(AccessTarget target, String shareId, int principalId) {
        Place place = requireMayGive(target, principalId);
        AccessShare share = shares.findOne(shareId == null ? "" : shareId, place.fileId(), place.folderId())
                .orElseThrow(() -> new ResourceNotFoundException(target + " has no share " + shareId));
        AccessShareDTO dto = AccessShareDTO.of(share, Instant.now(clock));
        shares.delete(share);
        record(place, share, dto, ActionEnum.DELETE, FileEvent.ACCESS_TAKEN_BACK, principalId);
        logger.info("access to {} taken back from {} by user id={}, share id={}", target, dto.recipientType(), principalId, share.getId());
    }

    /** The shares of one file or folder, ended ones included, newest first - for whoever may give them. */
    public List<AccessShareDTO> sharesOf(AccessTarget target, int principalId) {
        Place place = requireMayGive(target, principalId);
        return sharesAt(place.fileId(), place.folderId());
    }

    /** {@link #sharesOf} for a caller that has checked who is asking. */
    List<AccessShareDTO> sharesAt(int fileId, int folderId) {
        Instant now = Instant.now(clock);
        return shares.findOfTarget(fileId, folderId).stream().map(share -> AccessShareDTO.of(share, now)).toList();
    }

    /** The accounts, roles and units whose name or code holds what was typed; nothing for nothing typed. */
    public List<AccessGrantReader.Recipient> recipientsNamed(String typed) {
        return typed == null || typed.isBlank() ? List.of() : grants.recipientsNamed(typed, RECIPIENTS_FOUND);
    }

    // ------------------------------------------------------------------ what was given to me

    /** One page of what was given to a person, and whether there is more. */
    public record ReceivedPage(List<ReceivedItem> items, int page, boolean hasNext) {

        public boolean hasPrevious() {
            return page > 0;
        }
    }

    /** A file or a folder given to the reader, with the folders it is in by name. */
    public record ReceivedItem(AccessGrantReader.Received share, List<String> trail) {
    }

    /** What was given to this person and still answers, newest first. */
    public ReceivedPage receivedBy(int principalId, int page, int size) {
        List<AccessGrantReader.Received> rows = grants.receivedBy(principalId, (long) page * size, size + 1);
        boolean hasNext = rows.size() > size;
        List<AccessGrantReader.Received> shown = hasNext ? rows.subList(0, size) : rows;
        FolderTrails.Names names = folderTrails.of(shown.stream().map(AccessGrantReader.Received::folderPath).toList());
        return new ReceivedPage(shown.stream().map(row -> new ReceivedItem(row, names.trail(row.folderPath()))).toList(), page, hasNext);
    }

    // ------------------------------------------------------------------ internals

    /** The target, loaded. {@code file} is null for a folder; an id not asked about is 0 in the queries. */
    record Place(FileInfo file, Folder folder) {

        int fileId() {
            return file == null ? 0 : file.getId();
        }

        int folderId() {
            return file == null ? folder.getId() : 0;
        }

        String title() {
            return file == null ? folder.getDisplayName() : file.getFileName();
        }
    }

    Place placeOf(AccessTarget target) {
        if (target.fileId() != null) {
            FileInfo file = files.findByIdWithFolderAndCreator(target.fileId())
                    .orElseThrow(() -> new ResourceNotFoundException("file info not exists, id=" + target.fileId()));
            FolderAccessService.requireOutsideBin(file);
            return new Place(file, file.getFolder());
        }
        Folder folder = folderAccess.requireFolder(target.folderId());
        FolderAccessService.requireOutsideBin(folder);
        return new Place(null, folder);
    }

    private Place requireMayGive(AccessTarget target, int principalId) {
        Place place = placeOf(target);
        FolderAccess access = folderAccess.accessFor(principalId);
        folderAccess.requireWriteAccess(access, place.folder());
        if (place.file() == null && !canBeGiven(place.folder())) {
            throw new InvalidDataException("a " + place.folder().getKind() + " folder is not given one by one: id="
                    + place.folder().getId(), "access.invalid.folder");
        }
        return place;
    }

    /** A folder of documents, and a person's own folder; not the root, nor the folder all personal folders are in. */
    static boolean canBeGiven(Folder folder) {
        return folder.getKind() == FolderKind.FOLDER || folder.getKind() == FolderKind.USER_HOME;
    }

    private record Recipient(User user, Role role, OrgUnit unit) {

        int userId() {
            return user == null ? 0 : user.getId();
        }

        int roleId() {
            return role == null ? 0 : role.getId();
        }

        int unitId() {
            return unit == null ? 0 : unit.getId();
        }

        int id() {
            return userId() + roleId() + unitId();
        }
    }

    private Recipient recipientOf(Gift gift) {
        if (gift.recipientType() == null || gift.recipient() == null || gift.recipient().isBlank()) {
            throw new InvalidDataException("access is given to a person, a role or a unit", "access.invalid.noRecipient");
        }
        String name = gift.recipient().strip();
        return switch (gift.recipientType()) {
            case PERSON -> users.findByUsernameIgnoreCase(name).filter(user -> user.getEnabled() == 1)
                    .map(user -> new Recipient(user, null, null))
                    .orElseThrow(() -> new InvalidDataException("no enabled account has this username", "access.invalid.person", name));
            case ROLE -> roles.findByRoleNameIgnoreCase(name).map(role -> new Recipient(null, role, null))
                    .orElseThrow(() -> new InvalidDataException("no role has this name", "access.invalid.role", name));
            case UNIT -> units.findByCodeIgnoreCase(name).filter(OrgUnit::isActive).map(unit -> new Recipient(null, null, unit))
                    .orElseThrow(() -> new InvalidDataException("no active unit has this code", "access.invalid.unit", name));
        };
    }

    /** In the file's own history, and for a folder and a file in what people did here. The note is not repeated: it is whoever gave it's. */
    private void record(Place place, AccessShare share, AccessShareDTO dto, ActionEnum action, FileEvent event, int principalId) {
        String whom = dto.recipientTitle().equals(dto.recipient()) ? dto.recipient() : dto.recipientTitle() + " (" + dto.recipient() + ")";
        if (place.file() != null) {
            fileHistory.record(event, place.file(), whom, principalId);
        }
        actionHistory.saveActionHistory(EntityEnum.AccessShare, share.getId(), action, principalId,
                action == ActionEnum.DELETE ? "TAKE BACK ACCESS" : "GIVE ACCESS",
                (place.file() != null ? "file id=" + place.fileId() : "folder id=" + place.folderId()) + " " + dto.recipientType() + " "
                        + dto.recipient() + (dto.includeSubUnits() ? " with sub-units" : "")
                        + ", until " + (dto.expiresAt() == null ? "no end" : dto.expiresAt()));
    }

    private void tell(Place place, AccessShare share, int principalId) {
        boolean file = place.file() != null;
        String title = messages.get(file ? "access.notify.file" : "access.notify.folder", place.title());
        String body = share.getNote() != null ? share.getNote() : messages.get("access.notify.body");
        String link = file ? "/files/file-info/" + place.fileId() : "/files/explorer?folder=" + place.folderId();
        notifications.notifyEach(grants.reachedBy(share.getId(), principalId), NotificationKind.ACCESS_GIVEN, title, body,
                EntityEnum.AccessShare.name(), share.getId(), link);
    }
}
