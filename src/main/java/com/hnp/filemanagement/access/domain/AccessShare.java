package com.hnp.filemanagement.access.domain;

import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnit;
import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Access to one file or one folder, given to one person, role or unit ({@code V3.40}, roadmap 13.25).
 *
 * <p>Reading, and only ever more of it: a row takes nothing away and lets nobody write. What it lets a reader do is
 * asked in SQL ({@code AccessShareSql}), which looks at who is in the role or the unit at that moment and leaves out a
 * share that has ended; this entity is for giving, taking back and showing them. A folder's grants on the role page
 * ({@code role_folder}, {@code user_folder}) are something else and are never touched from here.
 */
@Getter
@Setter
@Entity
@Table(name = "access_share")
public class AccessShare extends AbstractEntity {

    /** What a page and the API name it by. */
    @Column(name = "external_id", nullable = false, updatable = false, length = 36)
    private String externalId;

    /** The file, every version of it, now and later; or null for a folder. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "file_info_id", updatable = false)
    private FileInfo file;

    /** The folder, with everything below it; or null for a file. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "folder_id", updatable = false)
    private Folder folder;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", updatable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "role_id", updatable = false)
    private Role role;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "org_unit_id", updatable = false)
    private OrgUnit unit;

    /** For a unit: the people of the units below it too. */
    @Column(name = "include_sub_units", nullable = false)
    private boolean includeSubUnits;

    /** When it stops answering, or null for no end. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    /** Why, in the words of whoever gave it. */
    @Column(name = "note", length = 500)
    private String note;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false, updatable = false)
    private User createdBy;

    /** The API key it was given with, if it was not given by hand. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by_api_key_id", updatable = false)
    private ApiKey createdByApiKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    public RecipientKind recipientKind() {
        return user != null ? RecipientKind.PERSON : role != null ? RecipientKind.ROLE : RecipientKind.UNIT;
    }

    public boolean hasEndedAt(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }
}
