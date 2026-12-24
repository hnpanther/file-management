package com.hnp.filemanagement.access.domain;

import com.hnp.filemanagement.access.persistence.AccessGrantReader;
import com.hnp.filemanagement.access.persistence.AccessGrantReader.Grant;
import com.hnp.filemanagement.access.persistence.AccessGrantReader.Holder;
import com.hnp.filemanagement.access.persistence.AccessGrantReader.Members;
import com.hnp.filemanagement.access.persistence.AccessGrantReader.Source;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Who has access to one file or one folder, and why (roadmap 13.25): one row for each thing that gives it - a role, a
 * unit, a person, an API key - with how many people it comes down to and the first names of them. The access report
 * answers the same person by person, for an audit ({@code AccessReportService}); both read {@link AccessGrantReader}.
 *
 * <p>For whoever may write there, and for whoever holds the access report's page. It names people to each other, so each
 * look is recorded, and it says a name and a username and nothing else of an account.
 */
@Service
public class WhoHasAccessService {

    private final AccessGrantReader grants;
    private final AccessShareService shares;
    private final FolderAccessService folderAccess;
    private final ActionHistoryService actionHistory;

    public WhoHasAccessService(AccessGrantReader grants, AccessShareService shares, FolderAccessService folderAccess,
                               ActionHistoryService actionHistory) {
        this.grants = grants;
        this.shares = shares;
        this.folderAccess = folderAccess;
        this.actionHistory = actionHistory;
    }

    /**
     * @param enforced   whether folder access is enforced at all; when it is not, everybody signed in reads everything
     *                   and the rows say what will hold once it is
     * @param mayGive    the reader may give access here, the permission to give it at all aside
     * @param publicFile anybody reads the file without signing in
     * @param shareLinks how many temporary links to it are live
     * @param shares     what was given to this very file or folder, ended ones included - what may be taken back here
     * @param grants     everything else that gives access: the folders' grants, and what was given to a folder above
     */
    public record Answer(String title, boolean file, boolean enforced, boolean mayGive, boolean publicFile, int shareLinks,
                         List<GivenHere> shares, List<Row> grants) {
    }

    /** A share of this very target, with whom it comes down to. */
    public record GivenHere(AccessShareDTO share, long people, List<String> names) {
    }

    /**
     * @param permission {@code READ} or {@code WRITE}
     * @param here       the grant is on this folder, or the file's; otherwise on {@code folderTitle}, above it - or, without
     *                   one, everywhere
     * @param people     the enabled accounts it comes down to; none for a key
     * @param names      the first of them
     */
    public record Row(Source source, Holder holderType, String holder, String holderTitle, boolean usable, String permission,
                      boolean here, String folderTitle, String classTitle, boolean includeSubUnits, Instant expiresAt,
                      long people, List<String> names) {
    }

    /**
     * @param reporter whether the reader holds the access report's page, and so may ask about any file and folder
     * @throws AccessDeniedException neither that nor {@code WRITE} there
     */
    @Transactional
    public Answer of(AccessTarget target, boolean reporter, int principalId) {
        AccessShareService.Place place = shares.placeOf(target);
        Folder folder = place.folder();
        FolderAccess access = folderAccess.accessFor(principalId);
        if (!reporter && !access.canWrite(folder.getPath())) {
            throw new AccessDeniedException("who has access to " + target + " is for whoever may write there");
        }

        List<Grant> all = grants.grantsOn(folder.getPath(), folder.getClassPath(), target.fileId());
        List<AccessShareDTO> given = shares.sharesAt(place.fileId(), place.folderId());
        Map<Integer, Members> roles = grants.membersOfRoles(idsOf(all, grant -> grant.holderKind() == Holder.ROLE));
        Map<Integer, Members> units = grants.membersOfUnits(idsOf(all, grant -> grant.holderKind() == Holder.UNIT && !grant.includeSubUnits()), false);
        Map<Integer, Members> branches = grants.membersOfUnits(idsOf(all, grant -> grant.holderKind() == Holder.UNIT && grant.includeSubUnits()), true);

        List<GivenHere> here = given.stream().map(share -> {
            Members members = all.stream().filter(grant -> share.id().equals(grant.shareId())).findFirst()
                    .map(grant -> membersOf(grant, roles, units, branches)).orElse(Members.NONE);
            return new GivenHere(share, members.count(), members.names());
        }).toList();
        List<Row> rows = all.stream()
                .filter(grant -> given.stream().noneMatch(share -> share.id().equals(grant.shareId())))
                .map(grant -> {
                    Members members = membersOf(grant, roles, units, branches);
                    return new Row(grant.source(), grant.holderKind(), grant.holder(), grant.holderTitle(), grant.usable(),
                            grant.permission().name(), folder.getId().equals(grant.folderId()), grant.folderTitle(),
                            grant.classTitle(), grant.includeSubUnits(), grant.expiresAt(), members.count(), members.names());
                }).toList();

        actionHistory.saveActionHistory(target.fileId() != null ? EntityEnum.FileInfo : EntityEnum.Folder,
                target.fileId() != null ? target.fileId() : folder.getId(), ActionEnum.READ, principalId,
                "WHO HAS ACCESS", "who has access to " + target);
        return new Answer(place.title(), target.fileId() != null, folderAccess.isEnforced(),
                folderAccess.allowsWrite(access, folder) && (place.file() != null || AccessShareService.canBeGiven(folder)),
                place.file() != null && grants.isPublic(place.fileId()),
                place.file() == null ? 0 : grants.liveLinksTo(place.fileId()), here, rows);
    }

    private static Members membersOf(Grant grant, Map<Integer, Members> roles, Map<Integer, Members> units, Map<Integer, Members> branches) {
        return switch (grant.holderKind()) {
            case ROLE -> roles.getOrDefault(grant.holderId(), Members.NONE);
            case UNIT -> (grant.includeSubUnits() ? branches : units).getOrDefault(grant.holderId(), Members.NONE);
            case PERSON -> new Members(grant.usable() ? 1 : 0, List.of());
            case API_KEY -> Members.NONE;
        };
    }

    private static Collection<Integer> idsOf(List<Grant> grants, Predicate<Grant> of) {
        return grants.stream().filter(of).map(Grant::holderId).distinct().toList();
    }
}
