package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.doccontrol.core.persistence.DocControlRecordEventRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Append-only record event history for IMS entities (roadmap 8.15 WF-06, NFR-08).
 * Runs inside the mutating command's transaction ({@link Propagation#MANDATORY}).
 */
@Service
@Transactional(readOnly = true)
public class DocControlRecordEventService {

    public record EventDTO(int id, String command, String fromState, String toState,
                           int actorUserId, String actorName, String reason,
                           String changesJson, Instant createdAt) {
        public String revisionLabel() {
            return changesJson == null ? "" : JSON.readTree(changesJson).path("revision").asString("");
        }

        public String persianStatus() {
            if ("APPROVER_RETURNED".equals(command)) return "برگشت برای بررسی مسئول کنترل اسناد";
            if ("APPROVER_APPROVED".equals(command)) return "تأیید توسط بررسی‌کننده";
            return switch (toState) {
                case "DRAFT" -> "پیش‌نویس";
                case "PENDING_CONTROL_CHECK" -> "در انتظار بررسی مسئول کنترل اسناد";
                case "IN_REVIEW" -> "در گردش تأیید";
                case "APPROVED" -> "تأیید نهایی";
                case "EFFECTIVE", "ACTIVE" -> "منتشر شده";
                case "OBSOLETE" -> "منسوخ";
                case null, default -> "ثبت تغییرات";
            };
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DocControlRecordEventRepository repository;
    private final DocControlIdentityPort identityPort;
    private final Clock clock;

    public DocControlRecordEventService(DocControlRecordEventRepository repository,
                                 DocControlIdentityPort identityPort,
                                 Clock clock) {
        this.repository = repository;
        this.identityPort = identityPort;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String subjectType, int subjectId, String command,
                       String fromState, String toState, int actorUserId,
                       String reason, Map<String, Object> changes) {
        DocControlRecordEvent e = new DocControlRecordEvent();
        e.setSubjectType(subjectType);
        e.setSubjectId(subjectId);
        e.setCommand(command);
        e.setFromState(fromState);
        e.setToState(toState);
        e.setActorUserId(actorUserId);
        e.setReason(reason != null && !reason.isBlank() ? reason.trim() : null);
        e.setChangesJson(changes == null || changes.isEmpty() ? null : serialize(changes));
        e.setCreatedAt(Instant.now(clock));
        repository.save(e);
    }

    public record ReviewDecision(int subjectId, String revision, String status, String comment, Instant decidedAt) {}

    public List<ReviewDecision> recentDecisions(String subjectType, int userId) {
        return repository.findTop100BySubjectTypeAndActorUserIdAndCommandInOrderByCreatedAtDescIdDesc(
                        subjectType, userId, List.of("APPROVER_APPROVED", "APPROVER_RETURNED",
                                "RETURN_TO_DRAFT", "SUBMIT_REVISION", "SEND_TO_CONTROL_CHECK", "PUBLISH_REVISION")).stream()
                .map(event -> new ReviewDecision(event.getSubjectId(),
                        event.getChangesJson() == null ? "" : JSON.readTree(event.getChangesJson()).path("revision").asString(""),
                        switch (event.getCommand()) {
                            case "APPROVER_APPROVED" -> "APPROVED";
                            case "APPROVER_RETURNED" -> "RETURNED";
                            default -> event.getCommand();
                        },
                        event.getReason(), event.getCreatedAt()))
                .toList();
    }

    public List<EventDTO> historyOf(String subjectType, int subjectId) {
        List<DocControlRecordEvent> events = repository.findBySubjectTypeAndSubjectIdOrderByCreatedAtDescIdDesc(subjectType, subjectId);
        Set<Integer> actorIds = events.stream().map(DocControlRecordEvent::getActorUserId).collect(Collectors.toSet());
        Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(actorIds);
        return events.stream().map(e -> {
            DocControlIdentityPort.UserSummary u = users.get(e.getActorUserId());
            return new EventDTO(e.getId(), e.getCommand(), e.getFromState(), e.getToState(),
                    e.getActorUserId(), u != null ? u.displayLabel() : "#" + e.getActorUserId(),
                    e.getReason(), e.getChangesJson(), e.getCreatedAt());
        }).toList();
    }

    private static String serialize(Map<String, Object> changes) {
        try {
            return JSON.writeValueAsString(changes);
        } catch (Exception e) {
            return null;
        }
    }
}
