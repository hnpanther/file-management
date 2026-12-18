package com.hnp.filemanagement.task.domain;

import java.time.Instant;

public record WorkTaskDTO(
        int id,
        String externalId,
        String subjectType,
        int subjectId,
        Integer orgUnitId,
        String kind,
        String title,
        String description,
        Integer assigneeUserId,
        String assigneeName,
        Integer verifierUserId,
        String verifierName,
        WorkTaskStatus status,
        WorkTaskPriority priority,
        Instant originalDueAt,
        Instant currentDueAt,
        boolean overdue,
        Instant submittedAt,
        Integer submittedByUserId,
        String submittedByName,
        String submissionNote,
        Instant verifiedAt,
        Integer verifiedByUserId,
        String verifiedByName,
        String verificationNote,
        int version,
        Instant createdAt
) {}
