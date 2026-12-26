package com.hnp.filemanagement.identity.web;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import org.springframework.security.access.AccessDeniedException;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.file.persistence.FileHistoryQuery;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.RoleService;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The API key screens (roadmap 9.2): list, create, edit, revoke.
 *
 * <p><b>A section of its own, with no link to the user pages.</b> A key is not a person: it is
 * issued to an integration, scoped to part of the tree, and turned off when that integration stops.
 * Managing it beside the people who log in would make both screens about something they are not.
 *
 * <p><b>Creating a key does not redirect.</b> The credential exists exactly once, in the response to
 * the POST that made it, so the list is rendered directly with it rather than after a redirect that
 * would have to carry the secret in a URL or a flash attribute to survive. The secret is never
 * stored, so if the page is lost the only remedy is a new key — which the screen says.
 */
@Controller
@RequestMapping("/api-keys")
public class ApiKeyController {

    private final GlobalGeneralLogging globalGeneralLogging;
    private final ApiKeyService apiKeyService;
    private final RoleService roleService;
    private final FileHistoryService fileHistoryService;
    private final UploadPolicyService uploadPolicyService;
    private final UiMessages messages;

    public ApiKeyController(GlobalGeneralLogging globalGeneralLogging,
                            ApiKeyService apiKeyService,
                            RoleService roleService,
                            FileHistoryService fileHistoryService,
                            UploadPolicyService uploadPolicyService,
                            UiMessages messages) {
        this.globalGeneralLogging = globalGeneralLogging;
        this.apiKeyService = apiKeyService;
        this.roleService = roleService;
        this.fileHistoryService = fileHistoryService;
        this.uploadPolicyService = uploadPolicyService;
        this.messages = messages;
    }

    /** Rows per page of a key's activity, as on the file history page. */
    private static final int ACTIVITY_PAGE_SIZE = 50;
    private static final int MAX_ACTIVITY_PAGE = 2_000;

    /**
     * What one key has done to files, newest first (2.5.0): the file history filtered by the key,
     * read through the same folder access as the history page - a key's activity is no way round
     * the folders the reader may not read.
     */
    //API_KEY_ACTIVITY_PAGE
    @PreAuthorize("hasAuthority('API_KEY_ACTIVITY_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("{id}/activity")
    public String apiKeyActivityPage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                     @PathVariable("id") int id,
                                     @RequestParam(value = "page", required = false) Integer page,
                                     Model model) {

        int pageNumber = Math.min(PageRequests.number(page), MAX_ACTIVITY_PAGE);
        globalGeneralLogging.detail("api key activity page id=" + id + " page=" + pageNumber);

        model.addAttribute("apiKey", apiKeyService.getById(id));
        model.addAttribute("history", fileHistoryService.search(
                FileHistoryQuery.everything().byApiKey(id), pageNumber, ACTIVITY_PAGE_SIZE, userDetails.getId()));
        return "api-key/api-key-activity.html";
    }

    //GET_ALL_API_KEY_PAGE
    @PreAuthorize("hasAuthority('GET_ALL_API_KEY_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String getAllApiKeysPage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                    Model model) {

        globalGeneralLogging.detail("api key list page");

        model.addAttribute("apiKeys", apiKeyService.getAll());
        model.addAttribute("created", null);
        return "api-key/api-keys.html";
    }

    //CREATE_API_KEY_PAGE - an administrator only (issue 154)
    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping("create")
    public String createApiKeyPage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                   Model model) {

        globalGeneralLogging.detail("create api key page");

        prepareForm(model, new ApiKeyDTO(), "create", false, false, "");
        return "api-key/save-api-key.html";
    }

    //SAVE_NEW_API_KEY - an administrator only (issue 154)
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping
    public String saveNewApiKey(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                @ModelAttribute("apiKey") @Validated ApiKeyDTO apiKeyDTO,
                                BindingResult bindingResult, Model model) {

        globalGeneralLogging.detail("save new api key title=" + apiKeyDTO.getTitle()
                + ", upload policy=" + uploadPolicyOf(userDetails, apiKeyDTO));

        if (bindingResult.hasErrors()) {
            prepareForm(model, apiKeyDTO, "create", true, false, "");
            return "api-key/save-api-key.html";
        }

        ApiKeyCreatedDTO created;
        try {
            created = apiKeyService.create(apiKeyDTO, userDetails.getId());
        } catch (InvalidDataException e) {
            prepareForm(model, apiKeyDTO, "create", true, false,
                    e.getMessageCode().map(code -> messages.get(code, e.getMessageArguments())).orElse(e.getMessage()));
            return "api-key/save-api-key.html";
        }

        // The one and only render that carries the secret.
        model.addAttribute("apiKeys", apiKeyService.getAll());
        model.addAttribute("created", created);
        model.addAttribute("createdS3", apiKeyDTO.getKind() == ApiKeyKind.S3);
        return "api-key/api-keys.html";
    }

    //UPDATE_API_KEY_PAGE
    @PreAuthorize("hasAuthority('UPDATE_API_KEY_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("{id}")
    public String updateApiKeyPage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                   @PathVariable("id") int id, Model model) {

        globalGeneralLogging.detail("edit api key page id=" + id);

        prepareForm(model, apiKeyService.getByIdWithGrants(id), "update", false, false, "");
        return "api-key/save-api-key.html";
    }

    //SAVE_UPDATED_API_KEY - an administrator only (issue 154)
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("{id}")
    public String saveUpdatedApiKey(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                    @PathVariable("id") int id,
                                    @ModelAttribute("apiKey") @Validated ApiKeyDTO apiKeyDTO,
                                    BindingResult bindingResult, Model model) {

        globalGeneralLogging.detail("save updated api key id=" + id + ", upload policy=" + uploadPolicyOf(userDetails, apiKeyDTO));

        if (bindingResult.hasErrors()) {
            prepareForm(model, apiKeyDTO, "update", true, false, "");
            return "api-key/save-api-key.html";
        }

        try {
            apiKeyService.update(id, apiKeyDTO, userDetails.getId());
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            apiKeyDTO.setId(id);
            prepareForm(model, apiKeyDTO, "update", true, false, messageOf(e));
            return "api-key/save-api-key.html";
        }

        prepareForm(model, apiKeyService.getByIdWithGrants(id), "update", true, true, "");
        return "api-key/save-api-key.html";
    }

    //REVOKE_API_KEY
    @PreAuthorize("hasAuthority('REVOKE_API_KEY') || hasAuthority('ADMIN')")
    @PostMapping("{id}/revoke")
    public String revokeApiKey(@AuthenticationPrincipal UserDetailsImpl userDetails,
                               @PathVariable("id") int id,
                               @RequestParam(value = "enabled", required = false) String enabled,
                               Model model) {

        globalGeneralLogging.detail("revoke or switch api key id=" + id + ", enabled=" + enabled);

        // One endpoint, because both answers are "stop accepting this key" and only one of them can
        // be undone. Which it is comes from the button, not from a second permission.
        if (enabled == null) {
            apiKeyService.revoke(id, userDetails.getId());
        } else {
            // Stopping a key is anybody's who looks after them; what opens one again is an administrator's (issue 154).
            if ("1".equals(enabled) && !userDetails.holds(PermissionEnum.ADMIN)) {
                throw new AccessDeniedException("only an administrator switches a key on, id=" + id);
            }
            apiKeyService.changeEnabled(id, "1".equals(enabled), userDetails.getId());
        }

        model.addAttribute("apiKeys", apiKeyService.getAll());
        model.addAttribute("created", null);
        return "api-key/api-keys.html";
    }

    /**
     * A new date for a key that is not revoked - the same secret, so its client works again unchanged
     * (roadmap 9.11). Answers with the list, which says what happened.
     *
     * @param expiresAt the new last day; empty for no expiry
     */
    //RENEW_API_KEY - an administrator only (issue 154)
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("{id}/renew")
    public String renewApiKey(@AuthenticationPrincipal UserDetailsImpl userDetails,
                              @PathVariable("id") int id,
                              @RequestParam(value = "expiresAt", required = false)
                              @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
                              java.time.LocalDate expiresAt,
                              Model model) {

        globalGeneralLogging.detail("renew api key id=" + id + ", expiresAt=" + expiresAt);

        try {
            apiKeyService.renew(id, expiresAt, userDetails.getId());
            model.addAttribute("listMessage", messages.get("apiKey.renew.done"));
            model.addAttribute("listValid", true);
        } catch (InvalidDataException e) {
            model.addAttribute("listMessage", messageOf(e));
            model.addAttribute("listValid", false);
        }
        model.addAttribute("apiKeys", apiKeyService.getAll());
        model.addAttribute("created", null);
        return "api-key/api-keys.html";
    }

    /**
     * A new key, with a new secret, in place of a revoked one (roadmap 9.11): rendered as a key just
     * created is - the one render that carries its secret.
     */
    //REISSUE_API_KEY - an administrator only (issue 154)
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("{id}/reissue")
    public String reissueApiKey(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                @PathVariable("id") int id,
                                Model model) {

        globalGeneralLogging.detail("reissue api key id=" + id);

        ApiKeyCreatedDTO created = null;
        try {
            created = apiKeyService.reissue(id, userDetails.getId());
        } catch (InvalidDataException e) {
            model.addAttribute("listMessage", messageOf(e));
            model.addAttribute("listValid", false);
        }
        model.addAttribute("apiKeys", apiKeyService.getAll());
        model.addAttribute("created", created);
        model.addAttribute("createdS3", created != null && apiKeyService.getById(created.id()).getKind() == ApiKeyKind.S3);
        return "api-key/api-keys.html";
    }

    /** What a refusal says to a person: its message code's text when it has one. */
    private String messageOf(InvalidDataException e) {
        return e.getMessageCode().map(code -> messages.get(code, e.getMessageArguments())).orElse(e.getMessage());
    }

    /**
     * The form's model. The folder tree comes from {@link RoleService} — the same tree the role page
     * renders, with the same three-state control — because "which folders may this reach" is one
     * question whether the answer belongs to a role or to a key.
     */
    private void prepareForm(Model model, ApiKeyDTO apiKey, String pageType,
                             boolean showMessage, boolean valid, String message) {
        model.addAttribute("apiKey", apiKey);
        model.addAttribute("folders", roleService.getFolderTree(apiKey.getFolderGrants()));
        model.addAttribute("pageType", pageType);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);

        // The upload section (roadmap 12.7): what was posted, when the form is shown again after a
        // refusal; else the key's own policy, or the system-wide one it follows.
        boolean own;
        Map<String, Long> limits;
        if (apiKey.getUploadPolicyMode() != null) {
            own = "OWN".equals(apiKey.getUploadPolicyMode());
            limits = own ? bytesOf(UploadPolicyService.limitsFrom(apiKey.getUploadAllowed(), apiKey.getUploadMax()))
                    : uploadPolicyService.globalLimits();
        } else {
            Optional<Map<String, Long>> ownLimits = apiKey.getId() == null ? Optional.empty()
                    : uploadPolicyService.apiKeyLimits(apiKey.getId());
            own = ownLimits.isPresent();
            limits = ownLimits.orElseGet(uploadPolicyService::globalLimits);
        }
        model.addAttribute("uploadOwn", own);
        model.addAttribute("uploadRows", uploadPolicyService.rowsFor(limits));
        model.addAttribute("serverCapMb", uploadPolicyService.serverCapMb());
    }

    /**
     * The posted upload section, or none: an editor who may not change upload policies has it dropped
     * here - the page does not show it to them, and a field posted all the same changes nothing. Said in
     * the log as the mode alone.
     */
    private static String uploadPolicyOf(UserDetailsImpl editor, ApiKeyDTO form) {
        boolean may = editor.getAuthorities().stream().anyMatch(authority ->
                "SAVE_UPLOAD_POLICY".equals(authority.getAuthority()) || "ADMIN".equals(authority.getAuthority()));
        if (!may) {
            form.setUploadPolicyMode(null);
            form.setUploadAllowed(null);
            form.setUploadMax(null);
        }
        return form.getUploadPolicyMode() == null ? "unchanged" : form.getUploadPolicyMode();
    }

    /** Megabytes to bytes, for showing posted limits again. */
    private static Map<String, Long> bytesOf(Map<String, Long> megabytes) {
        Map<String, Long> bytes = new LinkedHashMap<>();
        megabytes.forEach((extension, mb) -> bytes.put(extension, mb * 1024L * 1024L));
        return bytes;
    }
}
