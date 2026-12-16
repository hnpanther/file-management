package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileLockDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.ApiResult;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Check-out / check-in lock endpoints for the file page (roadmap 13.4).
 *
 * <p>Errors are never caught here: {@code GlobalExceptionHandler} turns {@code FileLockedException}
 * into {@code 409 Conflict} with localized detail, {@code ResourceNotFoundException} into {@code 404},
 * and {@code InvalidDataException} into {@code 400}.
 */
@RestController
@RequestMapping("/resource/files/file-info/{fileInfoId}/lock")
public class FileLockResource {

    public record CheckOutRequest(Integer durationHours, String reason) {
    }

    public record ExtendLockRequest(Integer durationHours) {
    }

    public record ForceUnlockRequest(String reason) {
    }

    private final FileLockService fileLockService;
    private final GlobalGeneralLogging globalGeneralLogging;

    public FileLockResource(FileLockService fileLockService, GlobalGeneralLogging globalGeneralLogging) {
        this.fileLockService = fileLockService;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    // FILE_INFO_PAGE
    @PreAuthorize("hasAuthority('FILE_INFO_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public FileLockDTO status(@AuthenticationPrincipal UserDetailsImpl userDetails,
                              @PathVariable("fileInfoId") int fileInfoId) {
        globalGeneralLogging.detail("lock status of file id=" + fileInfoId);
        return fileLockService.statusOf(fileInfoId, userDetails.getId());
    }

    // CHECK_OUT_FILE
    @PreAuthorize("hasAuthority('CHECK_OUT_FILE') || hasAuthority('ADMIN')")
    @PostMapping
    public FileLockDTO checkOut(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                @PathVariable("fileInfoId") int fileInfoId,
                                @RequestBody(required = false) CheckOutRequest body) {
        Integer hours = body == null ? null : body.durationHours();
        String reason = body == null ? null : body.reason();
        globalGeneralLogging.detail("check out file id=" + fileInfoId + " hours=" + hours);
        return fileLockService.checkOut(fileInfoId, hours, reason, userDetails.getId());
    }

    // CHECK_OUT_FILE
    @PreAuthorize("hasAuthority('CHECK_OUT_FILE') || hasAuthority('ADMIN')")
    @PutMapping
    public FileLockDTO extend(@AuthenticationPrincipal UserDetailsImpl userDetails,
                              @PathVariable("fileInfoId") int fileInfoId,
                              @RequestBody(required = false) ExtendLockRequest body) {
        Integer hours = body == null ? null : body.durationHours();
        globalGeneralLogging.detail("extend lock on file id=" + fileInfoId + " hours=" + hours);
        return fileLockService.extendLock(fileInfoId, hours, userDetails.getId());
    }

    // CHECK_OUT_FILE
    @PreAuthorize("hasAuthority('CHECK_OUT_FILE') || hasAuthority('ADMIN')")
    @DeleteMapping
    public ApiResult checkIn(@AuthenticationPrincipal UserDetailsImpl userDetails,
                             @PathVariable("fileInfoId") int fileInfoId) {
        globalGeneralLogging.detail("check in file id=" + fileInfoId);
        fileLockService.checkIn(fileInfoId, userDetails.getId());
        return ApiResult.stateChanged("fileLock", fileInfoId);
    }

    // FORCE_UNLOCK_FILE
    @PreAuthorize("hasAuthority('FORCE_UNLOCK_FILE') || hasAuthority('ADMIN')")
    @PostMapping("force-unlock")
    public ApiResult forceUnlock(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                 @PathVariable("fileInfoId") int fileInfoId,
                                 @RequestBody(required = false) ForceUnlockRequest body) {
        String reason = body == null ? null : body.reason();
        globalGeneralLogging.detail("force unlock file id=" + fileInfoId);
        fileLockService.forceUnlock(fileInfoId, reason, userDetails.getId());
        return ApiResult.stateChanged("fileLock", fileInfoId);
    }
}
