package com.hnp.filemanagement.notification.domain;

import java.time.Instant;

public record NotificationDTO(
        int id,
        String externalId,
        NotificationKind kind,
        String title,
        String body,
        String subjectType,
        Integer subjectId,
        String linkUrl,
        boolean read,
        Instant readAt,
        Instant createdAt
) {
    public static NotificationDTO from(Notification n) {
        return new NotificationDTO(
                n.getId(),
                n.getExternalId(),
                n.getKind(),
                n.getTitle(),
                n.getBody(),
                n.getSubjectType(),
                n.getSubjectId(),
                n.getLinkUrl(),
                n.isRead(),
                n.getReadAt(),
                n.getCreatedAt()
        );
    }
}
