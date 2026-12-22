package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.identity.domain.User;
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
 * Folder-to-Webhook file push rule (roadmap 13.20).
 *
 * <p>Whenever any file (Excel, PDF, Word, image, etc.) is uploaded — or receives a new version or
 * format — inside {@link #folder} (and optionally its descendants when {@link #includeSubfolders}
 * is {@code true}), the file bytes are asynchronously posted as {@code multipart/form-data} to
 * {@link #url} and the receiver's JSON response is saved in {@link FileWebhookResponse}.
 */
@Entity
@Table(name = "folder_webhook_rule")
@Getter
@Setter
public class FolderWebhookRule extends AbstractEntity {

    @jakarta.persistence.Embedded
    private WebhookConditions conditions;

    boolean covers(Folder current) {
        if (!enabled || current == null || current.getPath() == null || current.getPath().startsWith("/0/")) {
            return false;
        }
        return folder.getId().equals(current.getId()) || (includeSubfolders && folder.getPath() != null
                && current.getPath().startsWith(folder.getPath()));
    }

    public enum UploadKind { ALL, NEW_FILE, NEW_REVISION }

    @Column(name = "extensions", nullable = false, length = 300)
    private String extensions = "";

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "upload_kind", nullable = false, length = 20)
    private UploadKind uploadKind = UploadKind.ALL;


    @Column(name = "external_id", nullable = false, unique = true, length = 36)
    private String externalId;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "folder_id", nullable = false)
    private Folder folder;

    @Column(name = "include_subfolders", nullable = false)
    private boolean includeSubfolders;

    @Column(name = "url", nullable = false, length = 2000)
    private String url;

    @Column(name = "signing_secret", length = 2000)
    private String signingSecret;

    @Column(name = "auth_header_name", length = 200)
    private String authHeaderName;

    @Column(name = "auth_header_value", length = 6000)
    private String authHeaderValue;

    @Column(name = "timeout_seconds", nullable = false)
    private int timeoutSeconds = 30;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
