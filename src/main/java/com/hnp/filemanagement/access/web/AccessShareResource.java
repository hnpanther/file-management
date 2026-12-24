package com.hnp.filemanagement.access.web;

import com.hnp.filemanagement.access.domain.AccessShareDTO;
import com.hnp.filemanagement.access.domain.AccessShareService;
import com.hnp.filemanagement.access.domain.AccessTarget;
import com.hnp.filemanagement.access.domain.RecipientKind;
import com.hnp.filemanagement.access.domain.WhoHasAccessService;
import com.hnp.filemanagement.access.persistence.AccessGrantReader;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The access panel of the file page and the explorer, as JSON (roadmap 13.25): who has access to one file or folder,
 * giving it to somebody, and taking it back. The same over API v1 is {@code AccessShareApi}.
 */
@RestController
@RequestMapping("/resource/access")
public class AccessShareResource {

    /** The longest a panel gives access for by days; no end is given by sending none. */
    static final int MAX_DAYS = 3650;

    private final GlobalGeneralLogging globalGeneralLogging;
    private final AccessShareService accessShareService;
    private final WhoHasAccessService whoHasAccessService;
    private final Clock clock;

    public AccessShareResource(GlobalGeneralLogging globalGeneralLogging, AccessShareService accessShareService,
                               WhoHasAccessService whoHasAccessService, Clock clock) {
        this.globalGeneralLogging = globalGeneralLogging;
        this.accessShareService = accessShareService;
        this.whoHasAccessService = whoHasAccessService;
        this.clock = clock;
    }

    /**
     * @param recipient the username, the role's name or the unit's code
     * @param days      how many days from now it lasts; null for no end
     */
    public record GiveAccessRequest(RecipientKind recipientType, String recipient, Boolean includeSubUnits, Integer days, String note) {
    }

    // ------------------------------------------------------------------ who has access

    // WHO_HAS_ACCESS
    @PreAuthorize("hasAuthority('WHO_HAS_ACCESS') || hasAuthority('ACCESS_REPORT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("files/{id}")
    public WhoHasAccessService.Answer ofFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int fileId) {
        globalGeneralLogging.detail("who has access to file id=" + fileId);
        return whoHasAccessService.of(AccessTarget.file(fileId), readsTheReport(user), user.getId());
    }

    // WHO_HAS_ACCESS
    @PreAuthorize("hasAuthority('WHO_HAS_ACCESS') || hasAuthority('ACCESS_REPORT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("folders/{id}")
    public WhoHasAccessService.Answer ofFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int folderId) {
        globalGeneralLogging.detail("who has access to folder id=" + folderId);
        return whoHasAccessService.of(AccessTarget.folder(folderId), readsTheReport(user), user.getId());
    }

    // ------------------------------------------------------------------ giving and taking back

    // GIVE_ACCESS
    @PreAuthorize("hasAuthority('GIVE_ACCESS') || hasAuthority('ADMIN')")
    @PostMapping("files/{id}")
    public ResponseEntity<AccessShareDTO> giveFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int fileId,
                                                   @RequestBody GiveAccessRequest request) {
        globalGeneralLogging.detail("give access to file id=" + fileId + " to " + request.recipientType() + " " + request.recipient());
        return answered(accessShareService.give(AccessTarget.file(fileId), giftOf(request), user.getId()));
    }

    // GIVE_ACCESS
    @PreAuthorize("hasAuthority('GIVE_ACCESS') || hasAuthority('ADMIN')")
    @PostMapping("folders/{id}")
    public ResponseEntity<AccessShareDTO> giveFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int folderId,
                                                     @RequestBody GiveAccessRequest request) {
        globalGeneralLogging.detail("give access to folder id=" + folderId + " to " + request.recipientType() + " " + request.recipient());
        return answered(accessShareService.give(AccessTarget.folder(folderId), giftOf(request), user.getId()));
    }

    // GIVE_ACCESS
    @PreAuthorize("hasAuthority('GIVE_ACCESS') || hasAuthority('ADMIN')")
    @DeleteMapping("files/{id}/{shareId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void takeBackFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int fileId,
                             @PathVariable("shareId") String shareId) {
        globalGeneralLogging.detail("take back access to file id=" + fileId + " share=" + shareId);
        accessShareService.takeBack(AccessTarget.file(fileId), shareId, user.getId());
    }

    // GIVE_ACCESS
    @PreAuthorize("hasAuthority('GIVE_ACCESS') || hasAuthority('ADMIN')")
    @DeleteMapping("folders/{id}/{shareId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void takeBackFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("id") int folderId,
                               @PathVariable("shareId") String shareId) {
        globalGeneralLogging.detail("take back access to folder id=" + folderId + " share=" + shareId);
        accessShareService.takeBack(AccessTarget.folder(folderId), shareId, user.getId());
    }

    // GIVE_ACCESS
    @PreAuthorize("hasAuthority('GIVE_ACCESS') || hasAuthority('ADMIN')")
    @GetMapping("recipients")
    public List<AccessGrantReader.Recipient> recipients(@RequestParam(value = "q", required = false) String typed) {
        globalGeneralLogging.detail("recipients of access");
        return accessShareService.recipientsNamed(typed);
    }

    private AccessShareService.Gift giftOf(GiveAccessRequest request) {
        if (request.days() != null && (request.days() < 1 || request.days() > MAX_DAYS)) {
            throw new InvalidDataException("access is given for 1 to " + MAX_DAYS + " days", "access.invalid.days", MAX_DAYS);
        }
        Instant until = request.days() == null ? null : Instant.now(clock).plus(Duration.ofDays(request.days()));
        return new AccessShareService.Gift(request.recipientType(), request.recipient(),
                Boolean.TRUE.equals(request.includeSubUnits()), until, request.note());
    }

    static ResponseEntity<AccessShareDTO> answered(AccessShareService.Given given) {
        return ResponseEntity.status(given.created() ? HttpStatus.CREATED : HttpStatus.OK).body(given.share());
    }

    private static boolean readsTheReport(UserDetailsImpl user) {
        return user.getPermissions() != null && user.getPermissions().stream()
                .anyMatch(held -> held == PermissionEnum.ADMIN || held == PermissionEnum.ACCESS_REPORT_PAGE);
    }
}
