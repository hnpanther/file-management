package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * One execution of the SHA-256 storage integrity scrubber (roadmap 13.2).
 */
@Entity
@Table(name = "storage_integrity_run")
@Getter
@Setter
public class StorageIntegrityRun extends AbstractEntity {

    public enum TriggerKind { SCHEDULED, MANUAL }

    public enum Status { RUNNING, COMPLETED, FAILED }

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_kind", nullable = false, length = 20)
    private TriggerKind triggerKind;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "triggered_by")
    private User triggeredBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "full_scan", nullable = false)
    private boolean fullScan;

    @Column(name = "checked_count", nullable = false)
    private int checkedCount;

    @Column(name = "ok_count", nullable = false)
    private int okCount;

    @Column(name = "missing_count", nullable = false)
    private int missingCount;

    @Column(name = "mismatch_count", nullable = false)
    private int mismatchCount;

    @Column(name = "skipped_count", nullable = false)
    private int skippedCount;

    @Column(name = "last_file_details_id", nullable = false)
    private int lastFileDetailsId;

    @Column(name = "note", length = 500)
    private String note;

    public int totalIssues() {
        return missingCount + mismatchCount;
    }
}
