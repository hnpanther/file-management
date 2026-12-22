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
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.task.persistence.WorkTaskDelegationRepository;
import com.hnp.filemanagement.task.persistence.WorkTaskExtensionRepository;
import com.hnp.filemanagement.task.persistence.WorkTaskRepository;
import org.springframework.security.access.AccessDeniedException;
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
 * Unified work task service (roadmap 8.15 WF-03..11).
 *
 * <p>Independent of IMS internals so both IMS modules (CAPA, audits, controlled document reviews)
 * and general DMS workflows can share one task inbox, deadline extension audit trail, delegation
 * model, and verifier-independence enforcement (ISO SEC-06).
 */
@Service
@Transactional(readOnly = true)
public class WorkTaskService {

    private final WorkTaskRepository taskRepository;
    private final WorkTaskExtensionRepository extensionRepository;
    private final WorkTaskDelegationRepository delegationRepository;
    private final NotificationService notificationService;
    private final ActionHistoryService actionHistoryService;
    private final UserRepository userRepository;
    private final Clock clock;

    public WorkTaskService(WorkTaskRepository taskRepository,
                           WorkTaskExtensionRepository extensionRepository,
                           WorkTaskDelegationRepository delegationRepository,
                           NotificationService notificationService,
                           ActionHistoryService actionHistoryService,
                           UserRepository userRepository,
                           Clock clock) {
        this.taskRepository = taskRepository;
        this.extensionRepository = extensionRepository;
        this.delegationRepository = delegationRepository;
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
            throw new InvalidDataException("task title is required", "ims.error.requiredField");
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
                    "CAPA_ACTION".equals(kind) ? taskLink(task) : linkUrl != null ? linkUrl : "/ims/inbox",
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
                && ("DOCUMENT_FINALIZE".equals(t.getKind()) || "DOCUMENT_IMS_CHECK".equals(t.getKind())))) {
            return tasks;
        }
        var publishers = new HashSet<>(userRepository.findActiveUserIdsWithPermission(
                PermissionEnum.IMS_DOCUMENT_PUBLISH, FixedRole.ADMIN.roleName()));
        var managers = new HashSet<>(publishers);
        managers.addAll(userRepository.findActiveUserIdsWithPermission(
                PermissionEnum.IMS_DOCUMENT_MANAGE, FixedRole.ADMIN.roleName()));
        return tasks.stream().filter(t -> t.getStatus().isTerminal() || switch (t.getKind()) {
            case "DOCUMENT_FINALIZE" -> publishers.contains(t.getAssigneeUserId());
            case "DOCUMENT_IMS_CHECK" -> managers.contains(t.getAssigneeUserId());
            default -> true;
        }).toList();
    }

    @org.springframework.context.event.EventListener
    @Transactional
    public void retireLostAssignments(com.hnp.filemanagement.identity.domain.UserService.RolesChanged event) {
        var assigned = taskRepository.openDocumentPools(event.userId());
        var retained = eligibleTasks(assigned);
        for (var task : assigned) {
            if (retained.contains(task)) continue;
            cancelExternally(task.getId(), "تغییر دسترسی مسئول سند", event.actorId());
            if ("DOCUMENT_IMS_CHECK".equals(task.getKind())) {
                notificationService.retirePooledRequests(task.getSubjectType(), task.getSubjectId(),
                        NotificationKind.DOCUMENT_RETURNED, Set.of(event.userId()));
            }
            notificationService.retirePooledRequests(task.getSubjectType(), task.getSubjectId(),
                    "DOCUMENT_FINALIZE".equals(task.getKind()) ? NotificationKind.DOCUMENT_APPROVED
                            : NotificationKind.DOCUMENT_REVIEW_REQUESTED, Set.of(event.userId()));
        }
    }

    public List<WorkTaskDTO> listInbox(int userId) {
        return toDtos(eligibleTasks(taskRepository.findInboxForUser(userId)));
    }

    public long countOpenInbox(int userId) {
        long open = 0;
        for (WorkTaskRepository.KindCount count : taskRepository.countInboxByKind(userId)) {
            boolean counts = switch (count.getKind()) {
                case "DOCUMENT_FINALIZE" -> isPooledFor(userId, PermissionEnum.IMS_DOCUMENT_PUBLISH);
                case "DOCUMENT_IMS_CHECK" -> isPooledFor(userId, PermissionEnum.IMS_DOCUMENT_PUBLISH)
                        || isPooledFor(userId, PermissionEnum.IMS_DOCUMENT_MANAGE);
                case null, default -> true;
            };
            if (counts) open += count.getTotal();
        }
        return open;
    }

    private boolean isPooledFor(int userId, PermissionEnum permission) {
        return userRepository.findActiveUserIdsWithPermission(permission, FixedRole.ADMIN.roleName()).contains(userId);
    }

    private static String taskLink(WorkTask task) {
        return "/ims/inbox?task=" + task.getExternalId();
    }

    @Transactional
    public List<WorkTaskDTO> openInboxTask(int userId, String externalId) {
        var assigned = listInbox(userId).stream()
                .filter(t -> !"CONTROLLED_DOCUMENT".equals(t.subjectType()) && t.externalId().equals(externalId))
                .toList();
        if (!assigned.isEmpty()) {
            notificationService.markTaskRead(userId, assigned.getFirst().id());
            notificationService.markLinkRead(userId, "/ims/inbox?task=" + externalId);
        }
        return assigned;
    }

    public List<WorkTaskDTO> recentActions(int userId) {
        return toDtos(taskRepository.recentActions(userId, org.springframework.data.domain.PageRequest.of(0, 100)));
    }

    public WorkTaskDTO getByExternalId(String externalId) {
        WorkTask task = requireByExternalId(externalId);
        return toDto(task, loadUserNames(List.of(task)), Instant.now(clock));
    }

    public List<WorkTaskExtension> extensionsOf(int taskId) {
        return extensionRepository.findByTaskIdOrderByCreatedAtDesc(taskId);
    }

    public List<WorkTaskDelegation> delegationsOf(int taskId) {
        return delegationRepository.findByTaskIdOrderByCreatedAtDesc(taskId);
    }

    public boolean hasOpenTasks(String subjectType, int subjectId) {
        return taskRepository.countBySubjectTypeAndSubjectIdAndStatusNotIn(
                subjectType, subjectId, List.of(WorkTaskStatus.VERIFIED, WorkTaskStatus.CANCELLED)) > 0;
    }

    public long countTasks(String subjectType, int subjectId) {
        return taskRepository.countBySubjectTypeAndSubjectId(subjectType, subjectId);
    }

    @Transactional
    public WorkTaskDTO startTask(String externalId, int principalId, boolean isAdmin) {
        WorkTask task = requireStandaloneTask(externalId);
        requireMayExecute(task, principalId, isAdmin);
        notificationService.markTaskRead(principalId, task.getId());
        if (task.getStatus() != WorkTaskStatus.OPEN && task.getStatus() != WorkTaskStatus.RETURNED) {
            throw new BusinessException("task cannot be started from status " + task.getStatus());
        }
        Instant now = Instant.now(clock);
        task.setStatus(WorkTaskStatus.IN_PROGRESS);
        task.setUpdatedAt(now);
        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "START WORK TASK", "Start task id=" + task.getId());
        return toDto(task, loadUserNames(List.of(task)), now);
    }

    @Transactional
    public WorkTaskDTO submitTask(String externalId, String note, String linkUrl, int principalId, boolean isAdmin) {
        WorkTask task = requireStandaloneTask(externalId);
        requireMayExecute(task, principalId, isAdmin);
        notificationService.markTaskRead(principalId, task.getId());
        if (task.getStatus() != WorkTaskStatus.OPEN
                && task.getStatus() != WorkTaskStatus.IN_PROGRESS
                && task.getStatus() != WorkTaskStatus.RETURNED) {
            throw new BusinessException("task cannot be submitted from status " + task.getStatus());
        }
        Instant now = Instant.now(clock);
        task.setStatus(WorkTaskStatus.SUBMITTED);
        task.setSubmittedAt(now);
        task.setSubmittedByUserId(principalId);
        task.setSubmissionNote(note != null ? note.trim() : null);
        task.setUpdatedAt(now);

        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SUBMIT WORK TASK", "Submit task id=" + task.getId());

        if (task.getVerifierUserId() != null) {
            notificationService.notifyUser(task.getVerifierUserId(), NotificationKind.TASK_SUBMITTED,
                    "در انتظار صحه‌سنجی: " + task.getTitle(),
                    task.getSubmissionNote(), task.getSubjectType(), task.getSubjectId(),
                    taskLink(task), null);
        } else if (task.getCreatedByUserId() != null && !task.getCreatedByUserId().equals(principalId)) {
            // Nobody was named to verify it, so it is in nobody's inbox: whoever gave the work is told it is done.
            notificationService.notifyUser(task.getCreatedByUserId(), NotificationKind.TASK_SUBMITTED,
                    "در انتظار صحه‌سنجی: " + task.getTitle(),
                    task.getSubmissionNote(), task.getSubjectType(), task.getSubjectId(),
                    "CAPA_ACTION".equals(task.getKind()) ? "/ims/capa" : null, null);
        }
        return toDto(task, loadUserNames(List.of(task)), now);
    }

    /**
     * Verifies or returns a submitted task. Enforces ISO verifier independence (SEC-06): when
     * {@code enforceIndependence} is true, the person who submitted/executed the task cannot verify it.
     */
    @Transactional
    public WorkTaskDTO verifyTask(String externalId, boolean approved, String note,
                                  boolean enforceIndependence, String linkUrl, int principalId, boolean isAdmin) {
        WorkTask task = requireStandaloneTask(externalId);
        if (task.getStatus() != WorkTaskStatus.SUBMITTED) {
            throw new BusinessException("only SUBMITTED tasks can be verified; current=" + task.getStatus());
        }
        if (!isAdmin && task.getVerifierUserId() != null && !task.getVerifierUserId().equals(principalId)) {
            throw new AccessDeniedException("user id=" + principalId + " is not the designated verifier for task id=" + task.getId());
        }
        if (approved && enforceIndependence && task.getSubmittedByUserId() != null
                && task.getSubmittedByUserId().equals(principalId)) {
            throw new InvalidDataException(
                    "verifier independence violation: executor cannot verify their own task",
                    "ims.task.error.selfVerifyForbidden");
        }
        if (!approved && (note == null || note.isBlank())) {
            throw new InvalidDataException("a reason is required when returning a task", "ims.error.reasonRequired");
        }

        Instant now = Instant.now(clock);
        task.setStatus(approved ? WorkTaskStatus.VERIFIED : WorkTaskStatus.RETURNED);
        task.setVerifiedAt(now);
        task.setVerifiedByUserId(principalId);
        task.setVerificationNote(note != null ? note.trim() : null);
        task.setUpdatedAt(now);

        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                approved ? "VERIFY WORK TASK" : "RETURN WORK TASK",
                (approved ? "Verify" : "Return") + " task id=" + task.getId());

        if (task.getAssigneeUserId() != null && !task.getAssigneeUserId().equals(principalId)) {
            notificationService.notifyUser(task.getAssigneeUserId(),
                    approved ? NotificationKind.TASK_VERIFIED : NotificationKind.TASK_RETURNED,
                    (approved ? "تأیید و صحه‌سنجی شد: " : "برگشت داده شد: ") + task.getTitle(),
                    task.getVerificationNote(), task.getSubjectType(), task.getSubjectId(),
                    linkUrl != null ? linkUrl : "/ims/inbox", null);
        }
        return toDto(task, loadUserNames(List.of(task)), now);
    }

    /**
     * Records a deadline extension request. When {@code autoApprove} is true (manager/admin), updates
     * {@code currentDueAt} immediately while leaving {@code originalDueAt} untouched - the caller has then checked
     * that this person oversees the task. A request is made by who does the task: its assignee or a delegate.
     */
    @Transactional
    public WorkTaskDTO requestExtension(String externalId, Instant newDueAt, String reason,
                                        boolean autoApprove, int principalId) {
        if (newDueAt == null || reason == null || reason.isBlank()) {
            throw new InvalidDataException("new due date and reason are required", "ims.error.requiredField");
        }
        WorkTask task = requireStandaloneTask(externalId);
        if (task.getStatus().isTerminal()) {
            throw new BusinessException("cannot extend a completed or cancelled task");
        }
        if (!autoApprove) {
            requireMayExecute(task, principalId, false);
        }
        Instant now = Instant.now(clock);
        WorkTaskExtension ext = new WorkTaskExtension();
        ext.setTaskId(task.getId());
        ext.setPreviousDueAt(task.getCurrentDueAt());
        ext.setRequestedDueAt(newDueAt);
        ext.setReason(reason.trim());
        ext.setRequestedByUserId(principalId);
        ext.setCreatedAt(now);
        if (autoApprove) {
            ext.setStatus("APPROVED");
            ext.setDecidedByUserId(principalId);
            ext.setDecidedAt(now);
            task.setCurrentDueAt(newDueAt);
            task.setUpdatedAt(now);
        } else {
            ext.setStatus("PENDING");
        }
        extensionRepository.save(ext);

        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "EXTEND WORK TASK", "Extend task id=" + task.getId() + " to " + newDueAt);

        if (!autoApprove && task.getVerifierUserId() != null) {
            notificationService.notifyUser(task.getVerifierUserId(), NotificationKind.TASK_EXTENSION_REQUESTED,
                    "درخواست تمدید مهلت: " + task.getTitle(), reason.trim(),
                    task.getSubjectType(), task.getSubjectId(), "/ims/inbox", null);
        }
        return toDto(task, loadUserNames(List.of(task)), now);
    }

    @Transactional
    public WorkTaskDTO delegateTask(String externalId, int toUserId, String reason, int principalId, boolean isAdmin) {
        WorkTask task = requireStandaloneTask(externalId);
        requireMayExecute(task, principalId, isAdmin);
        if (task.getStatus().isTerminal()) {
            throw new BusinessException("cannot delegate a terminal task");
        }
        int fromUserId = task.getAssigneeUserId() != null ? task.getAssigneeUserId() : principalId;
        if (fromUserId == toUserId) {
            throw new InvalidDataException("cannot delegate task to the same user", "ims.task.error.delegateSameUser");
        }
        if (userRepository.findById(toUserId).filter(u -> Integer.valueOf(1).equals(u.getEnabled())).isEmpty()) {
            throw new InvalidDataException("cannot delegate to an inactive account", "ims.task.error.delegateInactive");
        }
        Instant now = Instant.now(clock);
        WorkTaskDelegation del = new WorkTaskDelegation();
        del.setTaskId(task.getId());
        del.setFromUserId(fromUserId);
        del.setToUserId(toUserId);
        del.setReason(reason != null ? reason.trim() : null);
        del.setActive(true);
        del.setCreatedByUserId(principalId);
        del.setCreatedAt(now);
        delegationRepository.save(del);

        actionHistoryService.saveActionHistory(EntityEnum.WorkTask, task.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "DELEGATE WORK TASK", "Delegate task id=" + task.getId() + " from user=" + fromUserId + " to user=" + toUserId);

        notificationService.notifyUser(toUserId, NotificationKind.TASK_DELEGATED,
                "تفویض وظیفه: " + task.getTitle(),
                reason, task.getSubjectType(), task.getSubjectId(), taskLink(task), null);
        return toDto(task, loadUserNames(List.of(task)), now);
    }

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
        if ("DOCUMENT_IMS_CHECK".equals(kind)) {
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

    private WorkTask requireStandaloneTask(String externalId) {
        WorkTask task = requireByExternalId(externalId);
        if ("CONTROLLED_DOCUMENT".equals(task.getSubjectType())) {
            throw new AccessDeniedException("Use the document approval workflow");
        }
        return task;
    }

    private WorkTask requireByExternalId(String externalId) {
        return taskRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("work task not found, externalId=" + externalId));
    }

    private void requireMayExecute(WorkTask task, int principalId, boolean isAdmin) {
        if (isAdmin) {
            return;
        }
        if (task.getAssigneeUserId() != null && task.getAssigneeUserId().equals(principalId)) {
            return;
        }
        if (delegationRepository.existsByTaskIdAndToUserIdAndActiveTrue(task.getId(), principalId)) {
            return;
        }
        throw new AccessDeniedException("user id=" + principalId + " is not assigned or delegated to task id=" + task.getId());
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
