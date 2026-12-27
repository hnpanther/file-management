package com.hnp.filemanagement.identity.otp;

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
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

/** The service that sends the one-time codes ({@code V3.43}): one row, written by {@link OtpSettingService} only. */
@Entity
@Table(name = "otp_setting")
@Getter
@Setter
public class OtpSetting extends AbstractEntity {

    /** Always true, and unique: there is one row. */
    @Column(name = "singleton", nullable = false, updatable = false)
    private boolean singleton = true;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "url", length = 2000)
    private String url;

    @Column(name = "header_name", length = 100)
    private String headerName;

    /** Encrypted; null exactly when there is no header. */
    @Column(name = "header_value", length = 4000)
    private String headerValue;

    /** The text sent, {@code {code}} where the code goes. */
    @Column(name = "message", length = 1000)
    private String message;

    /** When a test was last accepted at this address with this header; null since either changed. */
    @Column(name = "tested_at")
    private Instant testedAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by")
    private User updatedBy;
}
