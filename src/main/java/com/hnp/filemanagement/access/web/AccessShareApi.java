package com.hnp.filemanagement.access.web;

import com.hnp.filemanagement.access.domain.AccessShareDTO;
import com.hnp.filemanagement.access.domain.AccessShareService;
import com.hnp.filemanagement.access.domain.AccessTarget;
import com.hnp.filemanagement.access.domain.RecipientKind;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.ExternalId;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Access to one file or one folder on API v1 (roadmap 13.25): who was given it, giving it to a person, a role or a unit
 * of the organisation, and taking it back - for the integration that files a letter and knows whom it was addressed to.
 *
 * <p>The key needs {@code WRITE} on the file's folder, or on the folder, as it does to file something there. What it gives
 * is given to people: the key itself, and every other key, reaches what it was granted and nothing more. The guide is
 * {@code docs/api-v1.md}.
 */
@RestController
@RequestMapping("/api/v1")
public class AccessShareApi {

    private final GlobalGeneralLogging globalGeneralLogging;
    private final AccessShareService accessShareService;
    private final FileService fileService;

    public AccessShareApi(GlobalGeneralLogging globalGeneralLogging, AccessShareService accessShareService, FileService fileService) {
        this.globalGeneralLogging = globalGeneralLogging;
        this.accessShareService = accessShareService;
        this.fileService = fileService;
    }

    /**
     * @param recipientType   {@code PERSON}, {@code ROLE} or {@code UNIT}
     * @param recipient       the username, the role's name or the unit's code
     * @param includeSubUnits for a unit: the units below it too; false when not sent
     * @param expiresAt       when it ends, an ISO-8601 instant ({@code 2027-03-20T20:30:00Z}); not sent, or null, for no end
     * @param note            why, at most 500 characters; optional
     */
    public record AccessRequest(RecipientKind recipientType, String recipient, Boolean includeSubUnits, Instant expiresAt, String note) {

        AccessShareService.Gift gift() {
            return new AccessShareService.Gift(recipientType, recipient, Boolean.TRUE.equals(includeSubUnits), expiresAt, note);
        }
    }

    // ------------------------------------------------------------------ a file

    /** Who was given this file, newest first; what the folders' own grants let read it is not here. */
    // API_GET_ACCESS
    @PreAuthorize("hasAuthority('API_GET_ACCESS') || hasAuthority('ADMIN')")
    @GetMapping("files/file-info/{fileInfoId}/access")
    public List<AccessShareDTO> ofFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("fileInfoId") ExternalId file) {
        AccessTarget target = AccessTarget.file(fileService.fileInfoIdOf(file));
        globalGeneralLogging.detail("who was given " + target);
        return accessShareService.sharesOf(target, user.getId());
    }

    /**
     * Gives access to a file: {@code 201} with the share, or {@code 200} when this recipient had been given it already -
     * then the end and the note are the ones just sent.
     */
    // API_GIVE_ACCESS
    @PreAuthorize("hasAuthority('API_GIVE_ACCESS') || hasAuthority('ADMIN')")
    @PostMapping("files/file-info/{fileInfoId}/access")
    public ResponseEntity<AccessShareDTO> giveFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("fileInfoId") ExternalId file,
                                                   @RequestBody AccessRequest request) {
        return give(AccessTarget.file(fileService.fileInfoIdOf(file)), request, user);
    }

    /** Takes one share of a file back, by its {@code id}. */
    // API_GIVE_ACCESS
    @PreAuthorize("hasAuthority('API_GIVE_ACCESS') || hasAuthority('ADMIN')")
    @DeleteMapping("files/file-info/{fileInfoId}/access/{shareId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void takeBackFile(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("fileInfoId") ExternalId file,
                             @PathVariable("shareId") ExternalId shareId) {
        takeBack(AccessTarget.file(fileService.fileInfoIdOf(file)), shareId, user);
    }

    // ------------------------------------------------------------------ a folder

    /** Who was given this folder with everything below it, newest first. */
    // API_GET_ACCESS
    @PreAuthorize("hasAuthority('API_GET_ACCESS') || hasAuthority('ADMIN')")
    @GetMapping("folders/{folderId}/access")
    public List<AccessShareDTO> ofFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("folderId") int folderId) {
        globalGeneralLogging.detail("who was given folder id=" + folderId);
        return accessShareService.sharesOf(AccessTarget.folder(folderId), user.getId());
    }

    /** Gives access to a folder and everything below it, now and later; answered as for a file. */
    // API_GIVE_ACCESS
    @PreAuthorize("hasAuthority('API_GIVE_ACCESS') || hasAuthority('ADMIN')")
    @PostMapping("folders/{folderId}/access")
    public ResponseEntity<AccessShareDTO> giveFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("folderId") int folderId,
                                                     @RequestBody AccessRequest request) {
        return give(AccessTarget.folder(folderId), request, user);
    }

    /** Takes one share of a folder back, by its {@code id}. */
    // API_GIVE_ACCESS
    @PreAuthorize("hasAuthority('API_GIVE_ACCESS') || hasAuthority('ADMIN')")
    @DeleteMapping("folders/{folderId}/access/{shareId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void takeBackFolder(@AuthenticationPrincipal UserDetailsImpl user, @PathVariable("folderId") int folderId,
                               @PathVariable("shareId") ExternalId shareId) {
        takeBack(AccessTarget.folder(folderId), shareId, user);
    }

    private ResponseEntity<AccessShareDTO> give(AccessTarget target, AccessRequest request, UserDetailsImpl user) {
        globalGeneralLogging.detail("give access to " + target + " to " + request.recipientType() + " " + request.recipient());
        return AccessShareResource.answered(accessShareService.give(target, request.gift(), user.getId()));
    }

    private void takeBack(AccessTarget target, ExternalId shareId, UserDetailsImpl user) {
        globalGeneralLogging.detail("take back access to " + target + " share=" + shareId.value());
        accessShareService.takeBack(target, shareId.value(), user.getId());
    }
}
