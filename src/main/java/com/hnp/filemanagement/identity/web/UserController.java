package com.hnp.filemanagement.identity.web;

import com.hnp.filemanagement.identity.otp.OtpSettingService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.folder.domain.UserHomeDTO;
import com.hnp.filemanagement.identity.domain.RoleDTO;
import com.hnp.filemanagement.identity.domain.UserDTO;
import com.hnp.filemanagement.identity.domain.UserRoleDTO;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.folder.domain.FolderQuotaService;
import com.hnp.filemanagement.identity.domain.PasswordPolicyService;
import com.hnp.filemanagement.identity.domain.RoleService;
import com.hnp.filemanagement.folder.domain.UserHomeService;
import com.hnp.filemanagement.identity.domain.UserExcelService;
import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.shared.validation.InsertValidation;
import com.hnp.filemanagement.identity.domain.UpdatePasswordValidation;
import com.hnp.filemanagement.shared.validation.UpdateValidation;
import jakarta.validation.Valid;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.util.List;

/**
 * The user pages: create, edit, profile, password change, role assignment and the paged list.
 *
 * <p>Password changes are a separate form and a separate service call, so an ordinary edit can
 * never blank a password by omitting the field.
 *
 * <p>The profile page hosts the two state toggles - enabled and login type - which it drives over
 * AJAX against {@code UserResource} rather than posting the whole form back.
 */
@Controller
@RequestMapping("/users")
public class UserController {

    private final GlobalGeneralLogging globalGeneralLogging;
    private final UserService userService;
    private final UserHomeService userHomeService;
    private final FolderQuotaService folderQuotaService;
    private final RoleService roleService;
    private final PasswordPolicyService passwordPolicyService;
    private final UserExcelService userExcelService;
    private final OtpSettingService otpSettingService;

    private final int defaultPageSize;

    private final UiMessages messages;

    public UserController(GlobalGeneralLogging globalGeneralLogging, UserService userService,
                          UserHomeService userHomeService, FolderQuotaService folderQuotaService,
                          RoleService roleService,
                          PasswordPolicyService passwordPolicyService,
                          UserExcelService userExcelService,
                          OtpSettingService otpSettingService,
                          FileManagementProperties properties,
                          UiMessages messages) {
        this.globalGeneralLogging = globalGeneralLogging;
        this.userService = userService;
        this.userHomeService = userHomeService;
        this.folderQuotaService = folderQuotaService;
        this.roleService = roleService;
        this.passwordPolicyService = passwordPolicyService;
        this.userExcelService = userExcelService;
        this.otpSettingService = otpSettingService;
        this.defaultPageSize = properties.defaults().pageSize();
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('GET_ALL_USER_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportUsersExcel(@RequestParam(name = "search", required = false) String search) {
        globalGeneralLogging.detail("export users excel" + (search == null || search.isBlank() ? "" : " (filtered)"));
        return ExcelWorkbookBuilder.toResponse(userExcelService.exportUsers(search), "users.xlsx");
    }

    @PreAuthorize("hasAuthority('SAVE_NEW_USER') || hasAuthority('ADMIN')")
    @GetMapping("/import/template.xlsx")
    public ResponseEntity<byte[]> downloadImportTemplate() {
        return ExcelWorkbookBuilder.toResponse(userExcelService.buildImportTemplate(), "users-import-template.xlsx");
    }

    @PreAuthorize("hasAuthority('SAVE_NEW_USER') || hasAuthority('ADMIN')")
    @PostMapping("/import")
    public String importUsersExcel(@RequestParam("excelFile") MultipartFile excelFile,
                                   @AuthenticationPrincipal UserDetailsImpl userDetails,
                                   RedirectAttributes flash) {
        globalGeneralLogging.detail("import users from Excel by principalId=" + userDetails.getId());
        if (excelFile == null || excelFile.isEmpty()) {
            flash.addFlashAttribute("importError", messages.get("user.import.error.empty"));
            return "redirect:/users";
        }
        try {
            UserExcelService.ImportResult result = userExcelService.importUsers(excelFile.getInputStream(), userDetails.getId());
            flash.addFlashAttribute("importSummary",
                    messages.get("user.import.summary", result.createdCount(), result.failedCount()));
            if (!result.errors().isEmpty()) {
                flash.addFlashAttribute("importErrors", result.errors());
            }
        } catch (InvalidDataException e) {
            flash.addFlashAttribute("importError", reasonOf(e));
        } catch (IOException e) {
            flash.addFlashAttribute("importError", messages.get("user.import.error.invalidFormat"));
        }
        return "redirect:/users";
    }


    //CREATE_NEW_USER_PAGE
    @PreAuthorize("hasAuthority('CREATE_NEW_USER_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/create")
    public String createUser(@AuthenticationPrincipal UserDetailsImpl userDetails, Model model) {
        globalGeneralLogging.detail("create user page");


        UserDTO userDTO = new UserDTO();
        // The personal folder: ticked by default, the administrator's to untick (roadmap 10.4).
        userDTO.setCreateHome(true);
        model.addAttribute("user", userDTO);
        model.addAttribute("showMessage", false);
        model.addAttribute("valid", false);
        model.addAttribute("message", "");
        model.addAttribute("pageType", "create");
        model.addAttribute("policy", passwordPolicyService.policy());


        return "user/save-user.html";
    }

    //SAVE_NEW_USER
    @PreAuthorize("hasAuthority('SAVE_NEW_USER') || hasAuthority('ADMIN')")
    @PostMapping
    public String saveUser(@AuthenticationPrincipal UserDetailsImpl userDetails, @ModelAttribute @Validated(InsertValidation.class) UserDTO userDTO, BindingResult bindingResult,
                           Model model) {
        int principalId = userDetails.getId();
        globalGeneralLogging.detail("save new user username=" + userDTO.getUsername());

        boolean showMessage = true;
        boolean valid = false;
        String message = "";

        if(bindingResult.hasErrors()) {
            message = messages.get("form.invalid");
            globalGeneralLogging.invalid(bindingResult);
        } else if (!passwordConfirmed(userDTO)) {
            message = messages.get("user.password.mismatch");
            globalGeneralLogging.detail("new user refused: the password and its confirmation differ");
        } else {
            try {
                userService.createUser(userDTO, principalId);
                valid = true;
                message = messages.get("form.saved");
            } catch (ResourceNotFoundException e) {
                globalGeneralLogging.detail("ResourceNotFoundException(probably user role can not found):" + e.getMessage());
                message = messages.get("form.unexpected");

            } catch (DuplicateResourceException e) {
                globalGeneralLogging.detail("DuplicateResourceException:" + e.getMessage());
                message = messages.get("user.duplicate");
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = reasonOf(e);
            }
        }


        userDTO.setPassword("**********");
        userDTO.setPasswordConfirmation("");
        model.addAttribute("user", userDTO);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        model.addAttribute("pageType", "create");
        model.addAttribute("policy", passwordPolicyService.policy());

        return "user/save-user.html";

    }

    //UPDATE_USER_PAGE
    @PreAuthorize("hasAuthority('UPDATE_USER_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("{userId}/edit")
    public String viewEditUserPage(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId, Model model) {
        globalGeneralLogging.detail("edit user page with id=" + userId);


        UserDTO userDTO = userService.getUserDtoById(userId);
        model.addAttribute("user", userDTO);
        model.addAttribute("showMessage", false);
        model.addAttribute("valid", false);
        model.addAttribute("message", "");
        model.addAttribute("pageType", "update");
        model.addAttribute("mayChangeUsername", roleService.isAdministrator(userDetails.getId()));


        return "user/save-user.html";
    }

    //VIEW_USER_PROFILE
    @PreAuthorize("hasAuthority('VIEW_USER_PROFILE') || hasAuthority('ADMIN') || #userId == authentication.principal.id")
    @GetMapping("{userId}")
    public String viewUserProfile(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId, Model model) {
        globalGeneralLogging.detail("user profile page with id=" + userId);


        UserDTO userDTO = userService.getUserDtoById(userId);
        model.addAttribute("user", userDTO);
        model.addAttribute("home", homeOf(userId));
        model.addAttribute("otpActive", otpSettingService.active());
        return "user/user-profile.html";
    }

    /** The user's personal folder as the profile shows it, or null (roadmap 10.4). */
    private UserHomeDTO homeOf(int userId) {
        return userHomeService.homeOf(userId)
                .map(home -> new UserHomeDTO(home.getId(), home.getName(), home.getDisplayName(),
                        folderQuotaService.usageOf(home), home.getQuotaBytes()))
                .orElse(null);
    }

    /**
     * Creates the user's personal folder from their page, for a user made without one - by an
     * administrator's decision, never automatically.
     */
    //CREATE_USER_HOME
    @PreAuthorize("hasAuthority('CREATE_USER_HOME') || hasAuthority('ADMIN')")
    @PostMapping("{userId}/home")
    public String createUserHome(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId,
                                 RedirectAttributes redirectAttributes) {
        int principalId = userDetails.getId();
        globalGeneralLogging.detail("create home folder for user id=" + userId);

        try {
            userHomeService.ensureHome(userId, principalId);
            redirectAttributes.addFlashAttribute("homeMessage", messages.get("user.home.created"));
            redirectAttributes.addFlashAttribute("homeValid", true);
        } catch (InvalidDataException | DuplicateResourceException e) {
            globalGeneralLogging.detail(e.getClass().getSimpleName() + ":" + e.getMessage());
            redirectAttributes.addFlashAttribute("homeMessage", e instanceof DuplicateResourceException
                    ? messages.get("user.home.nameTaken")
                    : messages.get("user.home.badUsername"));
            redirectAttributes.addFlashAttribute("homeValid", false);
        }
        return "redirect:/users/" + userId;
    }

    /**
     * Sets or clears the quota of the user's personal folder: a number of megabytes, or blank
     * for none. Lowering it below what is stored is allowed - it stops further uploads.
     */
    //SET_FOLDER_QUOTA
    @PreAuthorize("hasAuthority('SET_FOLDER_QUOTA') || hasAuthority('ADMIN')")
    @PostMapping("{userId}/home/quota")
    public String setUserHomeQuota(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId,
                                   @RequestParam(value = "quotaMb", required = false) String quotaMb,
                                   RedirectAttributes redirectAttributes) {
        int principalId = userDetails.getId();
        globalGeneralLogging.detail("set home quota for user id=" + userId + " to " + quotaMb + " MB");

        Folder home = userHomeService.homeOf(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user id=" + userId + " has no home folder"));
        try {
            Long bytes = parseMegabytes(quotaMb);
            userHomeService.setQuota(home.getId(), bytes, principalId);
            redirectAttributes.addFlashAttribute("homeMessage", messages.get("user.home.quotaSaved"));
            redirectAttributes.addFlashAttribute("homeValid", true);
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            redirectAttributes.addFlashAttribute("homeMessage", messages.get("user.home.quotaInvalid"));
            redirectAttributes.addFlashAttribute("homeValid", false);
        }
        return "redirect:/users/" + userId;
    }

    /** Megabytes from the form to bytes, or null for blank; anything else is refused. */
    private static Long parseMegabytes(String quotaMb) {
        if (quotaMb == null || quotaMb.isBlank()) {
            return null;
        }
        try {
            long megabytes = Long.parseLong(quotaMb.trim());
            if (megabytes <= 0) {
                throw new InvalidDataException("quota must be positive: " + quotaMb);
            }
            return Math.multiplyExact(megabytes, 1024L * 1024L);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new InvalidDataException("quota is not a number of megabytes: " + quotaMb);
        }
    }

    /**
     * Whether the password was typed the same way twice (2.7.2). Checked here, on the two forms
     * that set one, so a typo is a message on the form rather than an account nobody can sign in
     * to; the page checks it as it is typed too, but only this check counts.
     */
    private static boolean passwordConfirmed(UserDTO userDTO) {
        return userDTO.getPassword() != null && userDTO.getPassword().equals(userDTO.getPasswordConfirmation());
    }

    //CHANGE_USER_PASSWORD_PAGE
    @PreAuthorize("hasAuthority('CHANGE_USER_PASSWORD_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("{userId}/change-password")
    public String changePasswordPage(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId, Model model) {
        globalGeneralLogging.detail("user change password page with id=" + userId);


        UserDTO userDTO = userService.getUserDtoById(userId);
        model.addAttribute("user", userDTO);
        model.addAttribute("policy", passwordPolicyService.policy());
        model.addAttribute("isOwnAccount", userDetails.getId() == userId);
        model.addAttribute("showMessage", false);
        model.addAttribute("valid", false);
        model.addAttribute("message", "");
        return "user/user-change-password.html";
    }

    //CHANGE_USER_PASSWORD
    @PreAuthorize("hasAuthority('CHANGE_USER_PASSWORD') || hasAuthority('ADMIN')")
    @PostMapping("{userId}/change-password")
    public String changeUserPassword(@AuthenticationPrincipal UserDetailsImpl userDetails, @ModelAttribute @Validated(UpdatePasswordValidation.class) UserDTO userDTO, BindingResult bindingResult,
                                     @PathVariable("userId") int userId, Model model) {
        int principalId = userDetails.getId();
        globalGeneralLogging.detail("change password of user id=" + userId);

        boolean showMessage = true;
        boolean valid = false;
        String message = "";

        if(bindingResult.hasErrors() || !userDTO.getId().equals(userId)) {
            message = messages.get("form.invalid");
            globalGeneralLogging.invalid(bindingResult);
        } else if (!passwordConfirmed(userDTO)) {
            message = messages.get("user.password.mismatch");
            globalGeneralLogging.detail("password change refused: the password and its confirmation differ");
        } else {
            try {
                userService.changePassword(userDTO, principalId);
                valid = true;
                message = messages.get("form.saved");
            } catch (ResourceNotFoundException e) {
                globalGeneralLogging.detail("ResourceNotFoundException(probably user id not correct):" + e.getMessage());
                message = messages.get("form.unexpected");
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = reasonOf(e);
            }
        }


        userDTO.setPassword("");
        userDTO.setPasswordConfirmation("");
        model.addAttribute("user", userDTO);
        model.addAttribute("policy", passwordPolicyService.policy());
        model.addAttribute("isOwnAccount", principalId == userId);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        return "user/user-change-password.html";
    }


    //SAVE_UPDATED_USER
    @PreAuthorize("hasAuthority('SAVE_UPDATED_USER') || hasAuthority('ADMIN')")
    @PostMapping("{userId}")
    public String saveupdatedUser(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId,
                                  @ModelAttribute @Validated(UpdateValidation.class) UserDTO userDTO, BindingResult bindingResult,
                                  Model model) {
        int principalId = userDetails.getId();
        globalGeneralLogging.detail("save updated user id=" + userDTO.getId());

        boolean showMessage = true;
        boolean valid = false;
        String message = "";

        if (!Integer.valueOf(userId).equals(userDTO.getId())) {
            // The address names whom the log and a proxy's rules say was changed: the form may not name another (issue 162).
            globalGeneralLogging.detail("the form is of another user than the address, id=" + userId);
            message = messages.get("form.unexpected");
        } else if(bindingResult.hasErrors()) {
            message = messages.get("form.invalid");
            globalGeneralLogging.invalid(bindingResult);
        } else {
            try {
                userService.updateUser(userDTO, principalId);
                valid = true;
                message = messages.get("form.saved");
            } catch (ResourceNotFoundException e) {
                globalGeneralLogging.detail("ResourceNotFoundException(probably user id not correct):" + e.getMessage());
                message = messages.get("form.unexpected");

            } catch (DuplicateResourceException e) {
                globalGeneralLogging.detail("DuplicateResourceException:" + e.getMessage());
                message = e.getMessage().contains("under Profiles")
                        ? messages.get("user.home.renameTaken")
                        : messages.get("user.duplicate");
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = reasonOf(e);
            }
        }


        userDTO.setPassword("**********");
        model.addAttribute("user", userDTO);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        model.addAttribute("pageType", "update");
        model.addAttribute("mayChangeUsername", roleService.isAdministrator(principalId));
        return "user/save-user.html";
    }


    //USER_ROLE_PAGE
    @PreAuthorize("hasAuthority('USER_ROLE_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("{userId}/roles")
    public String viewRoleOfUsers(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId, Model model) {

        globalGeneralLogging.detail("user role page with userId=" + userId);


        UserDTO userDTO = userService.getUserDtoById(userId);

        List<RoleDTO> roleDTOList = userService.getAllRoleDtoOfUserWithSelected(userId);
        model.addAttribute("user", userDTO);
        model.addAttribute("roles", roleDTOList);
        model.addAttribute("showMessage", false);
        model.addAttribute("valid", false);
        model.addAttribute("message", "");

        return "user/user-role.html";
    }

    //SAVE_UPDATED_USER_ROLE
    @PreAuthorize("hasAuthority('SAVE_UPDATED_USER_ROLE') || hasAuthority('ADMIN')")
    @PostMapping("{userId}/roles")
    public String saveUpdatedUserRoles(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId, @ModelAttribute @Valid UserRoleDTO userRoleDTO, BindingResult bindingResult,
                                       Model model) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("save roles of user id=" + userId + ", roleIds=" + userRoleDTO.getRolesIds());

        boolean showMessage = true;
        boolean valid = false;
        String message = "";

        if(bindingResult.hasErrors()) {
            message = messages.get("form.invalid");
            globalGeneralLogging.invalid(bindingResult);
        } else {
            try {
                userService.updateUserRoles(userId, userRoleDTO.getRolesIds(), principalId);
                valid = true;
                message = messages.get("form.saved");
            } catch (ResourceNotFoundException e) {
                globalGeneralLogging.detail("ResourceNotFoundException:" + e.getMessage());
                message = messages.get("form.invalidShort");
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = e.getMessageCode().isPresent() ? reasonOf(e) : messages.get("form.invalidShort");
            }
        }

        List<RoleDTO> roleDTOList = userService.getAllRoleDtoOfUserWithSelected(userId);
        model.addAttribute("user", userRoleDTO);
        model.addAttribute("roles", roleDTOList);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);

        return "user/user-role.html";

    }


    //GET_ALL_USER_PAGE
    @PreAuthorize("hasAuthority('GET_ALL_USER_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String viewAllUserPage(@AuthenticationPrincipal UserDetailsImpl userDetails, Model model,
                                  @RequestParam(name = "search", required = false) String search,
                                  @RequestParam(name = "page-size", required = false) Integer pageSize,
                                  @RequestParam(name = "page-number", required = false) Integer pageNumber) {
        globalGeneralLogging.detail("page of all user, pageSize=" + pageSize + ",pageNumber=" + pageNumber
                + (search == null || search.isBlank() ? "" : ", filtered=true"));


        pageSize = PageRequests.size(pageSize, defaultPageSize);
        pageNumber = PageRequests.number(pageNumber);

        // One query answers both the rows and the total, so the pager can never disagree with the
        // list it pages - the two used to be separate calls that parsed the search term differently.
        Page<UserDTO> page = userService.getUserPage(search, pageSize, pageNumber);
        List<UserDTO> userDTOS = page.getContent();
        long count = page.getTotalElements();

        model.addAttribute("users", userDTOS);
        model.addAttribute("pageSize", pageSize);
        model.addAttribute("currentPageSize", userDTOS.size());
        model.addAttribute("pageNumber", pageNumber + 1);
        model.addAttribute("search", search);
        model.addAttribute("totalNumber", count);

        return "user/users.html";
    }

    /** A refusal in the page's language when it carries a message code, the generic sentence otherwise. */
    private String reasonOf(InvalidDataException e) {
        return e.getMessageCode().map(code -> messages.get(code, e.getMessageArguments()))
                .orElseGet(() -> messages.get("form.invalid"));
    }
}
