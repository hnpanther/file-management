package com.hnp.filemanagement.ims.document.web;

import com.hnp.filemanagement.shared.web.ReturnTo;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.core.web.ImsUploads;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.time.Duration;

/**
 * Self-service and IMS-admin endpoints for managing user approval signature images (PNG/JPEG).
 */
@Controller
@RequestMapping("/ims/signatures")
public class ImsSignatureController {

    private final ImsFeatureGuard featureGuard;
    private final ImsUserSignatureService signatureService;
    private final ImsIdentityPort identityPort;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;
    private final ImsUploads uploads;

    public ImsSignatureController(ImsFeatureGuard featureGuard,
                                  ImsUserSignatureService signatureService,
                                  ImsIdentityPort identityPort,
                                  GlobalGeneralLogging globalGeneralLogging,
                                  UiMessages messages,
                                  ImsUploads uploads) {
        this.featureGuard = featureGuard;
        this.signatureService = signatureService;
        this.identityPort = identityPort;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
        this.uploads = uploads;
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("/upload")
    public String uploadUserSignature(@RequestParam("userId") int targetUserId,
                                      @RequestParam("signatureFile") MultipartFile file,
                                      @RequestParam(name = "displayTitle", required = false) String displayTitle,
                                      @RequestParam(name = "returnTo", required = false) String returnTo,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("admin upload IMS signature targetUserId=" + targetUserId);
        try {
            signatureService.saveSignature(targetUserId, displayTitle,
                    uploads.smallBytesOf(file, ImsUserSignatureService.MAX_SIGNATURE_BYTES), principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.signature.saved"));
        } catch (IOException | RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:" + safeReturnTo(returnTo);
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("/{userId}/delete")
    public String deleteUserSignature(@PathVariable("userId") int targetUserId,
                                      @RequestParam(name = "returnTo", required = false) String returnTo,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("admin delete IMS signature targetUserId=" + targetUserId);
        signatureService.deleteSignature(targetUserId, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.signature.deleted"));
        return "redirect:" + safeReturnTo(returnTo);
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{userId}/image")
    public ResponseEntity<byte[]> signatureImage(@PathVariable("userId") int userId,
                                                 @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        // A signature is what an approval is stamped with: its owner sees it, and the administrator who manages it.
        if (principal.getId() != userId && !identityPort.isAdmin(principal.getId())) {
            throw new AccessDeniedException("not allowed to view signature of user id=" + userId);
        }
        return signatureService.findByUserId(userId)
                .map(sig -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(sig.contentType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
                        .header("X-Content-Type-Options", "nosniff")
                        .body(sig.imageBytes()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static String safeReturnTo(String returnTo) {
        return ReturnTo.within("/ims", returnTo, "/ims/settings/org-units");
    }
}
