package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.ImsProperties;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.ImsTaskOversight;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * Task execution, verification (with ISO verifier independence), deadline extensions, and
 * delegation commands (roadmap 8.15 WF-03..11).
 */
@Controller
@RequestMapping("/ims/tasks")
public class ImsTaskController {

    private final ImsFeatureGuard featureGuard;
    private final WorkTaskService workTaskService;
    private final ImsIdentityPort identityPort;
    private final ImsScopeService scopeService;
    private final ImsTaskOversight oversight;
    private final ImsProperties properties;
    private final Clock clock;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsTaskController(ImsFeatureGuard featureGuard,
                             WorkTaskService workTaskService,
                             ImsIdentityPort identityPort,
                             ImsScopeService scopeService,
                             ImsTaskOversight oversight,
                             ImsProperties properties,
                             Clock clock,
                             GlobalGeneralLogging globalGeneralLogging,
                             UiMessages messages) {
        this.featureGuard = featureGuard;
        this.workTaskService = workTaskService;
        this.identityPort = identityPort;
        this.scopeService = scopeService;
        this.oversight = oversight;
        this.properties = properties;
        this.clock = clock;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('IMS_TASK_ACTION') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/start")
    public String start(@PathVariable("externalId") String externalId,
                        @RequestParam(name = "returnTo", required = false) String returnTo,
                        @AuthenticationPrincipal UserDetailsImpl principal,
                        RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("start work task externalId=" + externalId);
        try {
            workTaskService.startTask(externalId, principal.getId(), identityPort.isAdmin(principal.getId()));
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.task.started"));
        } catch (InvalidDataException | BusinessException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    @PreAuthorize("hasAuthority('IMS_TASK_ACTION') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/submit")
    public String submit(@PathVariable("externalId") String externalId,
                         @RequestParam(name = "note", required = false) String note,
                         @RequestParam(name = "returnTo", required = false) String returnTo,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit work task externalId=" + externalId);
        try {
            workTaskService.submitTask(externalId, note, safeReturnUrl(returnTo),
                    principal.getId(), identityPort.isAdmin(principal.getId()));
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.task.submitted"));
        } catch (InvalidDataException | BusinessException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_VERIFY') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/verify")
    public String verify(@PathVariable("externalId") String externalId,
                         @RequestParam(name = "approved") boolean approved,
                         @RequestParam(name = "note", required = false) String note,
                         @RequestParam(name = "returnTo", required = false) String returnTo,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("verify work task externalId=" + externalId + " approved=" + approved);
        try {
            WorkTaskDTO task = workTaskService.getByExternalId(externalId);
            if (task.verifierUserId() == null) {
                // Nobody was named: whoever verifies oversees the task's unit, not merely some unit.
                scopeService.requireWrite(principal.getId(), task.orgUnitId(), ImsConfidentiality.ORDINARY, false, "work task");
            }
            workTaskService.verifyTask(externalId, approved, note, properties.enforceVerifierIndependence(),
                    safeReturnUrl(returnTo), principal.getId(), identityPort.isAdmin(principal.getId()));
            flash.addFlashAttribute("imsSuccess", approved
                    ? messages.get("ims.flash.task.verified")
                    : messages.get("ims.flash.task.returned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    @PreAuthorize("hasAuthority('IMS_TASK_ACTION') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/extend")
    public String extend(@PathVariable("externalId") String externalId,
                         @RequestParam(name = "newDueDate") String newDueDate,
                         @RequestParam(name = "reason") String reason,
                         @RequestParam(name = "returnTo", required = false) String returnTo,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("extend work task externalId=" + externalId);
        try {
            Instant due = LocalDate.parse(newDueDate).atTime(23, 59).atZone(clock.getZone()).toInstant();
            WorkTaskDTO task = workTaskService.getByExternalId(externalId);
            boolean autoApprove = oversight.oversees(task, principal.getId());
            workTaskService.requestExtension(externalId, due, reason, autoApprove,
                    autoApprove ? List.of() : oversight.decidersOf(task), principal.getId());
            flash.addFlashAttribute("imsSuccess", autoApprove
                    ? messages.get("ims.flash.task.extended")
                    : messages.get("ims.flash.task.extensionRequested"));
        } catch (InvalidDataException | BusinessException | DateTimeParseException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_VERIFY') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/extensions/{extensionId}/decide")
    public String decideExtension(@PathVariable("externalId") String externalId,
                                  @PathVariable("extensionId") int extensionId,
                                  @RequestParam(name = "approved") boolean approved,
                                  @RequestParam(name = "note", required = false) String note,
                                  @RequestParam(name = "returnTo", required = false) String returnTo,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("decide extension id=" + extensionId + " of work task externalId=" + externalId
                + " approved=" + approved);
        if (!oversight.oversees(workTaskService.getByExternalId(externalId), principal.getId())) {
            throw new AccessDeniedException("user id=" + principal.getId() + " does not oversee this task");
        }
        try {
            workTaskService.decideExtension(externalId, extensionId, approved, note, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get(approved
                    ? "ims.flash.task.extensionApproved" : "ims.flash.task.extensionRejected"));
        } catch (InvalidDataException | BusinessException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    @PreAuthorize("hasAuthority('IMS_TASK_ACTION') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/delegate")
    public String delegate(@PathVariable("externalId") String externalId,
                           @RequestParam(name = "toUserId") int toUserId,
                           @RequestParam(name = "reason", required = false) String reason,
                           @RequestParam(name = "returnTo", required = false) String returnTo,
                           @AuthenticationPrincipal UserDetailsImpl principal,
                           RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("delegate work task externalId=" + externalId + " toUserId=" + toUserId);
        try {
            workTaskService.delegateTask(externalId, toUserId, reason,
                    principal.getId(), identityPort.isAdmin(principal.getId()));
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.task.delegated"));
        } catch (InvalidDataException | BusinessException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return safeRedirect(returnTo);
    }

    private static String safeReturnUrl(String returnTo) {
        if (returnTo != null && returnTo.startsWith("/ims") && !returnTo.startsWith("//")) {
            return returnTo;
        }
        return "/ims/inbox";
    }

    private static String safeRedirect(String returnTo) {
        return "redirect:" + safeReturnUrl(returnTo);
    }
}
