package com.hnp.filemanagement.task.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.task.persistence.WorkTaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What waits for whom in a workflow: the steps of the controlled documents' cycle. A task is opened, completed and
 * cancelled by the workflow it belongs to, never by itself.
 */
@Service
@Transactional(readOnly = true)
public class WorkTaskService {

    private final WorkTaskRepository taskRepository;
    private final NotificationService notificationService;
    private final ActionHistoryService actionHistoryService;
    private final UserRepository userRepository;
    private final Clock clock;

    public WorkTaskService(WorkTaskRepository taskRepository,
                           NotificationService notificationService,
                           ActionHistoryService actionHistoryService,
                           UserRepository userRepository,
                           Clock clock) {
        this.taskRepository = taskRepository;
        this.notificationService = notificationService;
        this.actionHistoryService = actionHistoryService;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    @Transactional
    public WorkTaskDTO createTask(String subjectType, int subjectId, Integer orgUnitId, String kind,
                                  String title, String description, Integer assigneeUserId,
                                  Integer verifierUserId, WorkTaskPriority priority, Instant dueAt,
                                  String linkUrl, int principalId) {
        return createTask(subjectType, subjectId, orgUnitId, kind, title, description,
                assigneeUserId, verifierUserId, priority, dueAt, linkUrl, true, principalId);
    }

    @Transactional
    public WorkTaskDTO createTask(String subjectType, int subjectId, Integer orgUnitId, String kind,
                                  String title, String description, Integer assigneeUserId,
                                  Integer verifierUserId, WorkTaskPriority priority, Instant dueAt,
                                  String linkUrl, boolean notifyAssignee, int principalId) {
        if (title == null || title.isBlank()) {
            throw new InvalidDataException("task title is required", "docControl.error.requiredField");
        }
        Instant now = Instant.now(clock);
        WorkTask task = new WorkTask();
        task.setExternalId(UUID.randomUUID().toString());
        task.setSubjectType(subjectType);
        task.setSubjectId(subjectId);
        task.setOrgUnitId(orgUnitId);
        task.setKind(kind);
        task.setTitle(title.trim());
        task.setDescription(description != null ? description.trim() : null);
        task.setAssigneeUserId(assigneeUserId);
        task.setVerifierUserId(verifierUserId);
        task.setStatus(WorkTaskStatus.OPEN);
        task.setPriority(priority != null ? priority : WorkTaskPriority.MEDIUM);
        task.setOriginalDueAt(dueAt);
        task.setCurrentDueAt(dueAt);
        task.setCreatedByUserId(principalId);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        taskRepository.save(task);

        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.CREATE, principalId,
                "CREATE WORK TASK", "Create task " + task.getExternalId() + " for " + subjectType + "#" + subjectId);

        if (notifyAssignee && assigneeUserId != null) {
            notificationService.notifyUser(assigneeUserId, NotificationKind.TASK_ASSIGNED,
                    "وظیفه جدید: " + task.getTitle(),
                    description, subjectType, subjectId,
                    linkUrl != null ? linkUrl : "/document-control/inbox",
                    "task-assigned:" + task.getId() + ":" + assigneeUserId);
        }
        return toDto(task, loadUserNames(List.of(task)), now);
    }

    public List<WorkTaskDTO> listForSubject(String subjectType, int subjectId) {
        List<WorkTask> tasks = taskRepository.findBySubjectTypeAndSubjectIdOrderByIdAsc(subjectType, subjectId);
        return toDtos(eligibleTasks(tasks));
    }

    // A grant can be revoked while a pooled document task is waiting. Explicit reviews
    // and author assignments remain valid independently of coordinator privileges.
    private List<WorkTask> eligibleTasks(List<WorkTask> tasks) {
        if (tasks.stream().noneMatch(t -> !t.getStatus().isTerminal()
                && ("DOCUMENT_FINALIZE".equals(t.getKind()) || "DOCUMENT_CONTROL_CHECK".equals(t.getKind())))) {
            return tasks;
        }
        var publishers = new HashSet<>(userRepository.findActiveUserIdsWithPermission(
                PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH, FixedRole.ADMIN.roleName()));
        var managers = new HashSet<>(publishers);
        managers.addAll(userRepository.findActiveUserIdsWithPermission(
                PermissionEnum.DOC_CONTROL_DOCUMENT_MANAGE, FixedRole.ADMIN.roleName()));
        return tasks.stream().filter(t -> t.getStatus().isTerminal() || switch (t.getKind()) {
            case "DOCUMENT_FINALIZE" -> publishers.contains(t.getAssigneeUserId());
            case "DOCUMENT_CONTROL_CHECK" -> managers.contains(t.getAssigneeUserId());
            default -> true;
        }).toList();
    }

    @org.springframework.context.event.EventListener
    @Transactional
    public void retireLostAssignments(com.hnp.filemanagement.identity.domain.UserService.RolesChanged event) {
        retireLostAssignmentsOf(event.userId(), event.actorId());
    }

    /** The same when a role lost the permission itself: each holder's pooled document tasks (issue 155). */
    @org.springframework.context.event.EventListener
    @Transactional
    public void retireLostAssignments(com.hnp.filemanagement.identity.domain.RoleService.RolePermissionsRemoved event) {
        if (event.removed().contains(PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH)
                || event.removed().contains(PermissionEnum.DOC_CONTROL_DOCUMENT_MANAGE)) {
            event.userIds().forEach(userId -> retireLostAssignmentsOf(userId, event.actorId()));
        }
    }

    private void retireLostAssignmentsOf(int userId, int actorId) {
        var assigned = taskRepository.openDocumentPools(userId);
        var retained = eligibleTasks(assigned);
        assigned.stream().filter(task -> !retained.contains(task)).forEach(task -> retirePooled(task, userId, actorId));
    }

    /** The controlled documents a person has pooled work open on - for the module that knows who may read them. */
    public Set<Integer> subjectsOfOpenDocumentPools(int userId) {
        return taskRepository.openDocumentPools(userId).stream().map(WorkTask::getSubjectId)
                .collect(java.util.stream.Collectors.toSet());
    }

    /** Takes a person's pooled work on these documents away, with what told them of it. */
    @Transactional
    public void retireDocumentPools(int userId, Set<Integer> documentIds, int actorId) {
        taskRepository.openDocumentPools(userId).stream().filter(task -> documentIds.contains(task.getSubjectId()))
                .forEach(task -> retirePooled(task, userId, actorId));
    }

    private void retirePooled(WorkTask task, int userId, int actorId) {
        cancelExternally(task.getId(), "تغییر دسترسی مسئول سند", actorId);
        if ("DOCUMENT_CONTROL_CHECK".equals(task.getKind())) {
            notificationService.retirePooledRequests(task.getSubjectType(), task.getSubjectId(),
                    NotificationKind.DOCUMENT_RETURNED, Set.of(userId));
        }
        notificationService.retirePooledRequests(task.getSubjectType(), task.getSubjectId(),
                "DOCUMENT_FINALIZE".equals(task.getKind()) ? NotificationKind.DOCUMENT_APPROVED
                        : NotificationKind.DOCUMENT_REVIEW_REQUESTED, Set.of(userId));
    }

    public List<WorkTaskDTO> listInbox(int userId) {
        return toDtos(eligibleTasks(taskRepository.findInboxForUser(userId)));
    }

    public long countOpenInbox(int userId) {
        long open = 0;
        for (WorkTaskRepository.KindCount count : taskRepository.countInboxByKind(userId)) {
            boolean counts = switch (count.getKind()) {
                case "DOCUMENT_FINALIZE" -> isPooledFor(userId, PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH);
                case "DOCUMENT_CONTROL_CHECK" -> isPooledFor(userId, PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH)
                        || isPooledFor(userId, PermissionEnum.DOC_CONTROL_DOCUMENT_MANAGE);
                case null, default -> true;
            };
            if (counts) open += count.getTotal();
        }
        return open;
    }

    private boolean isPooledFor(int userId, PermissionEnum permission) {
        return userRepository.findActiveUserIdsWithPermission(permission, FixedRole.ADMIN.roleName()).contains(userId);
    }

    /** A deadline extension waiting for whoever oversees the task. */

    /** Whether the task is this person's to do: assigned to them, or delegated. */

    /** What still waits is answered by what happened instead; {@code moved} is the overseer setting the deadline themself. */

    /** Marks a workflow-linked task verified when completed through its owning domain workflow (e.g., document approval). */
    @Transactional
    public void completeExternally(int taskId, String note, int principalId) {
        taskRepository.findById(taskId).ifPresent(task -> {
            if (task.getStatus().isTerminal()) {
                return;
            }
            Instant now = Instant.now(clock);
            task.setStatus(WorkTaskStatus.VERIFIED);
            task.setVerifiedAt(now);
            task.setVerifiedByUserId(principalId);
            task.setVerificationNote(note != null ? note.trim() : null);
            task.setUpdatedAt(now);
            actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "COMPLETE WORK TASK", "Complete workflow task id=" + task.getId());
        });
    }

    /** Cancels a workflow-linked task when its approval step is replaced, removed, or returned to draft. */
    @Transactional
    public void cancelExternally(int taskId, String reason, int principalId) {
        taskRepository.findById(taskId).ifPresent(task -> {
            if (task.getStatus().isTerminal()) {
                return;
            }
            Instant now = Instant.now(clock);
            task.setStatus(WorkTaskStatus.CANCELLED);
            task.setVerificationNote(reason != null ? reason.trim() : null);
            task.setUpdatedAt(now);
            actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "CANCEL WORK TASK", "Cancel workflow task id=" + task.getId() + (reason != null ? ": " + reason : ""));
        });
    }

    /**
     * Closes all non-terminal tasks of a given {@code kind} linked to {@code (subjectType, subjectId)}.
     * Used for pooled coordinator queues (e.g., IMS check or document finalization) so once one
     * authorized manager acts, the item disappears from every other manager's inbox.
     */
    @Transactional
    public void closeOpenTasksBySubjectAndKind(String subjectType, int subjectId, String kind,
                                               boolean complete, String note, int principalId) {
        List<WorkTask> tasks = taskRepository.findBySubjectTypeAndSubjectIdOrderByIdAsc(subjectType, subjectId);
        Instant now = Instant.now(clock);
        String cleanNote = note != null ? note.trim() : null;
        Set<Integer> recipients = new HashSet<>();
        for (WorkTask task : tasks) {
            if (task.getStatus().isTerminal() || !kind.equals(task.getKind())) {
                continue;
            }
            if (task.getAssigneeUserId() != null) recipients.add(task.getAssigneeUserId());
            task.setStatus(complete ? WorkTaskStatus.VERIFIED : WorkTaskStatus.CANCELLED);
            if (complete) {
                task.setVerifiedAt(now);
                task.setVerifiedByUserId(principalId);
            }
            task.setVerificationNote(cleanNote);
            task.setUpdatedAt(now);
            actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    complete ? "COMPLETE WORK TASK" : "CANCEL WORK TASK",
                    (complete ? "Complete" : "Cancel") + " pooled workflow task id=" + task.getId() + " (" + kind + ")");
        }
        if ("DOCUMENT_CONTROL_CHECK".equals(kind)) {
            notificationService.retirePooledRequests(subjectType, subjectId,
                    NotificationKind.DOCUMENT_REVIEW_REQUESTED, recipients);
            notificationService.retirePooledRequests(subjectType, subjectId,
                    NotificationKind.DOCUMENT_RETURNED, recipients);
        } else if ("DOCUMENT_FINALIZE".equals(kind)) {
            notificationService.retirePooledRequests(subjectType, subjectId, NotificationKind.DOCUMENT_APPROVED, recipients);
        } else if ("DOCUMENT_DRAFT_REVISION".equals(kind)) {
            notificationService.retirePooledRequests(subjectType, subjectId, NotificationKind.DOCUMENT_RETURNED, recipients);
        }
    }

    private List<WorkTaskDTO> toDtos(List<WorkTask> tasks) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        Map<Integer, String> names = loadUserNames(tasks);
        Instant now = Instant.now(clock);
        return tasks.stream().map(t -> toDto(t, names, now)).toList();
    }

    private Map<Integer, String> loadUserNames(List<WorkTask> tasks) {
        Set<Integer> ids = new HashSet<>();
        for (WorkTask t : tasks) {
            if (t.getAssigneeUserId() != null) ids.add(t.getAssigneeUserId());
            if (t.getVerifierUserId() != null) ids.add(t.getVerifierUserId());
            if (t.getSubmittedByUserId() != null) ids.add(t.getSubmittedByUserId());
            if (t.getVerifiedByUserId() != null) ids.add(t.getVerifiedByUserId());
        }
        return namesOf(ids);
    }

    private Map<Integer, String> namesOf(Set<Integer> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(ids).stream().collect(Collectors.toMap(
                User::getId,
                u -> {
                    String full = ((u.getFirstName() == null ? "" : u.getFirstName()) + " "
                            + (u.getLastName() == null ? "" : u.getLastName())).trim();
                    return full.isEmpty() ? u.getUsername() : full + " (" + u.getUsername() + ")";
                }));
    }

    private static WorkTaskDTO toDto(WorkTask t, Map<Integer, String> names, Instant now) {
        boolean overdue = !t.getStatus().isTerminal() && t.getCurrentDueAt() != null && now.isAfter(t.getCurrentDueAt());
        return new WorkTaskDTO(
                t.getId(),
                t.getExternalId(),
                t.getSubjectType(),
                t.getSubjectId(),
                t.getOrgUnitId(),
                t.getKind(),
                t.getTitle(),
                t.getDescription(),
                t.getAssigneeUserId(),
                t.getAssigneeUserId() == null ? null : names.get(t.getAssigneeUserId()),
                t.getVerifierUserId(),
                t.getVerifierUserId() == null ? null : names.get(t.getVerifierUserId()),
                t.getStatus(),
                t.getPriority(),
                t.getOriginalDueAt(),
                t.getCurrentDueAt(),
                overdue,
                t.getSubmittedAt(),
                t.getSubmittedByUserId(),
                t.getSubmittedByUserId() == null ? null : names.get(t.getSubmittedByUserId()),
                t.getSubmissionNote(),
                t.getVerifiedAt(),
                t.getVerifiedByUserId(),
                t.getVerifiedByUserId() == null ? null : names.get(t.getVerifiedByUserId()),
                t.getVerificationNote(),
                t.getVersion(),
                t.getCreatedAt()
        );
    }
}
