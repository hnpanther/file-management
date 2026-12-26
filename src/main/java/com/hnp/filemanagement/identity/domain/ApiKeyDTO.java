package com.hnp.filemanagement.identity.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * An API key as the screen shows it and as the create form posts it (roadmap 9.2).
 *
 * <p><b>The secret is not here.</b> It exists exactly once, in
 * {@link com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO}, on the way back from creating a key. Putting
 * it on the type the list page uses would be one refactor away from rendering it in a table.
 */
@Data
public class ApiKeyDTO {

    private Integer id;

    /** The public half, shown so a key in a log can be matched to a row here. */
    private String keyId;

    @NotBlank
    @Size(max = 100)
    private String title;

    @Size(max = 500)
    private String description;

    /**
     * Optional, and a {@code LocalDate} rather than a {@code LocalDateTime} because the form is a
     * date picker. An absent value means the key does not expire.
     */
    private LocalDate expiresAt;

    private Integer enabled;
    private Instant revokedAt;
    private Instant lastUsedAt;
    private Instant createdAt;
    private String createdBy;

    /** Whether it would be accepted right now — enabled, not revoked, not past its date. */
    private boolean usable;

    /** Past its date, and not revoked - what renewing it brings back (roadmap 9.11). */
    private boolean expired;

    /** The key issued in place of this revoked one, if any (roadmap 9.11). */
    private Integer replacedById;

    /** The revoked key this one was issued in place of, if any. */
    private Integer replacesId;

    /** {@code "{folderId}:{READ|WRITE}"}, the same encoding the role page posts. */
    private List<String> folderGrants = new ArrayList<>();

    /** V1 or S3 - chosen when the key is made, not changed afterwards (roadmap 9.11). */
    private ApiKeyKind kind = ApiKeyKind.V1;

    /** An S3 key's capabilities (roadmap 9.10.8); meaningless for, and never set on, a V1 key. */
    private boolean mayCreateFolders;
    private boolean mayDeleteFiles;
    private boolean mayDeleteFolders;

    /** A V1 key's: giving people access where it may write (roadmap 13.25); never set on an S3 key. */
    private boolean mayGiveAccess;

    /** A V1 key's: making a file public as it uploads it (issue 152); never set on an S3 key. */
    private boolean mayPublish;

    /**
     * What the key may upload (roadmap 12.7): {@code GLOBAL} to follow the system-wide policy, {@code OWN}
     * for one of its own made of {@code uploadAllowed} and {@code uploadMax} - as a role's. Null when the
     * form did not carry the section (the editor may not change upload policies): the key's policy is then
     * left as it is - a new key's, the system-wide one.
     */
    private String uploadPolicyMode;
    private List<String> uploadAllowed;
    private java.util.Map<String, Long> uploadMax;

    /** Whether the key has a policy of its own - for the list and the form. */
    private boolean uploadPolicyOwn;
}
