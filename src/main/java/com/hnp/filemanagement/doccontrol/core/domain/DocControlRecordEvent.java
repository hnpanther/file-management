package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Append-only audit event trail for IMS records (roadmap 8.15 WF-06, NFR-08).
 * No code path ever updates or deletes rows from this table.
 */
@Entity
@Table(name = "doc_control_record_event")
@Getter
@Setter
public class DocControlRecordEvent extends AbstractEntity {

    @Column(name = "subject_type", nullable = false, length = 50)
    private String subjectType;

    @Column(name = "subject_id", nullable = false)
    private Integer subjectId;

    @Column(name = "command", nullable = false, length = 64)
    private String command;

    @Column(name = "from_state", length = 40)
    private String fromState;

    @Column(name = "to_state", length = 40)
    private String toState;

    @Column(name = "actor_user_id", nullable = false)
    private Integer actorUserId;

    @Column(name = "reason", length = 1000)
    private String reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "changes_json")
    private String changesJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
