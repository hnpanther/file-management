package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.shared.validation.InsertValidation;
import com.hnp.filemanagement.shared.validation.UpdateValidation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.ToString;
import java.time.Instant;
import org.hibernate.validator.constraints.Length;

@Data
public class UserDTO {

    @NotNull(groups = {UpdateValidation.class, UpdatePasswordValidation.class})
    private Integer id;

    @NotNull(groups = {InsertValidation.class, UpdateValidation.class})
    @NotEmpty(groups = {InsertValidation.class, UpdateValidation.class})
    private String username;

    @NotNull(groups = {InsertValidation.class, UpdatePasswordValidation.class})
    @NotEmpty(groups = {InsertValidation.class, UpdatePasswordValidation.class})
    @ToString.Exclude
    private String password;

    /**
     * The password typed a second time, on the two forms that set one - a new user, a new password
     * (2.7.2). Compared with {@link #password} by the controller, which names the mismatch; never
     * stored, never printed.
     */
    @ToString.Exclude
    private String passwordConfirmation;

    @NotNull(groups = {InsertValidation.class, UpdateValidation.class})
    @Min(value = 1111, groups = {InsertValidation.class, UpdateValidation.class})
    @Max(value = 9999, groups = {InsertValidation.class, UpdateValidation.class})
    private Integer personelCode;

    @NotNull(groups = {InsertValidation.class, UpdateValidation.class})
    @NotEmpty(groups = {InsertValidation.class, UpdateValidation.class})
    @Length(min = 10, max = 10, groups = {InsertValidation.class, UpdateValidation.class})
    private String nationalCode;

    /** Optional, unique when given; what it must be is {@code UserContacts}', which also reads a blank as none. */
    private String email;

    /** Optional, unique when given, as {@link #email}. */
    private String phoneNumber;

    @NotNull(groups = {InsertValidation.class, UpdateValidation.class})
    @NotEmpty(groups = {InsertValidation.class, UpdateValidation.class})
    private String firstName;

    @NotNull(groups = {InsertValidation.class, UpdateValidation.class})
    @NotEmpty(groups = {InsertValidation.class, UpdateValidation.class})
    private String lastName;

    private Integer enabled;

    private Integer state;

    private Integer loginType;

    /**
     * On the new-user form: whether to create the user's personal folder with the user
     * (roadmap 10.4). Ticked by default; an unticked checkbox is not posted, so the controller
     * reads its absence as false.
     */
    private Boolean createHome;

    /** When the local password was last changed (read-only display on profile, roadmap 13.14). */
    private Instant passwordChangedAt;

    /** Whether the user must change their local password on next sign-in (roadmap 13.14). */
    private Boolean mustChangePassword;

    /** Whether the user is asked for a one-time code at sign-in (read-only here, roadmap 13.23). */
    private Boolean otpEnabled;
}
