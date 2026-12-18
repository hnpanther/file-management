package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.ims.core.persistence.ImsRecordEventRepository;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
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
public class ImsRecordEventService {

    public record EventDTO(int id, String command, String fromState, String toState,
                           int actorUserId, String actorName, String reason,
                           String changesJson, Instant createdAt) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ImsRecordEventRepository repository;
    private final ImsIdentityPort identityPort;
    private final Clock clock;

    public ImsRecordEventService(ImsRecordEventRepository repository,
                                 ImsIdentityPort identityPort,
                                 Clock clock) {
        this.repository = repository;
        this.identityPort = identityPort;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String subjectType, int subjectId, String command,
                       String fromState, String toState, int actorUserId,
                       String reason, Map<String, Object> changes) {
        ImsRecordEvent e = new ImsRecordEvent();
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

    public List<EventDTO> historyOf(String subjectType, int subjectId) {
        List<ImsRecordEvent> events = repository.findBySubjectTypeAndSubjectIdOrderByCreatedAtDescIdDesc(subjectType, subjectId);
        Set<Integer> actorIds = events.stream().map(ImsRecordEvent::getActorUserId).collect(Collectors.toSet());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(actorIds);
        return events.stream().map(e -> {
            ImsIdentityPort.UserSummary u = users.get(e.getActorUserId());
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
