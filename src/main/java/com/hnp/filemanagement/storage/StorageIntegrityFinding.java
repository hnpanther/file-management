package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.file.domain.FileDetails;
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
 * One integrity defect detected by {@link StorageIntegrityService} during a scrubbing run
 * (roadmap 13.2): missing blob, SHA-256 mismatch (corruption), or storage read error.
 */
@Entity
@Table(name = "storage_integrity_finding")
@Getter
@Setter
public class StorageIntegrityFinding extends AbstractEntity {

    public enum FindingKind { MISSING, MISMATCH, READ_ERROR }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private StorageIntegrityRun run;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "file_details_id")
    private FileDetails fileDetails;

    @Column(name = "file_info_id")
    private Integer fileInfoId;

    @Column(name = "file_name", length = 255)
    private String fileName;

    @Column(name = "version")
    private Integer version;

    @Column(name = "storage_key", nullable = false, length = 500)
    private String storageKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "finding_kind", nullable = false, length = 20)
    private FindingKind findingKind;

    @Column(name = "expected_sha256", length = 64)
    private String expectedSha256;

    @Column(name = "actual_sha256", length = 64)
    private String actualSha256;

    @Column(name = "detail", length = 500)
    private String detail;

    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;
}
