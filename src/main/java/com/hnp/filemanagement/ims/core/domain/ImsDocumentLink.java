package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Link between an IMS record (finding, audit session, CAPA case, controlled document) and a DMS
 * document/revision (roadmap 8.15 DOC-LINK, DMS-INT-02).
 *
 * <p>Evidence links pin an exact {@code fileDetailsId} revision so later revisions never alter audit evidence.
 */
@Entity
@Table(name = "ims_document_link")
@Getter
@Setter
public class ImsDocumentLink extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "subject_type", nullable = false, length = 50)
    private String subjectType;

    @Column(name = "subject_id", nullable = false)
    private Integer subjectId;

    @Column(name = "file_info_id")
    private Integer fileInfoId;

    @Column(name = "file_details_id")
    private Integer fileDetailsId;

    /** EVIDENCE, REQUIREMENT, RELATED, REMEDIATION_OUTPUT */
    @Column(name = "purpose", nullable = false, length = 32)
    private String purpose;

    @Column(name = "raw_reference", length = 300)
    private String rawReference;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
