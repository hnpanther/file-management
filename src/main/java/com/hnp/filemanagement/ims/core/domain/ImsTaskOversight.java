package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import com.hnp.filemanagement.task.domain.WorkTaskService.PendingExtension;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Who moves the deadline of a task by themselves, and so who answers a request to move it. */
@Service
@Transactional(readOnly = true)
public class ImsTaskOversight {

    private static final String VERIFY = "IMS_CAPA_VERIFY";

    private final WorkTaskService workTaskService;
    private final ImsIdentityPort identityPort;
    private final ImsScopeService scopeService;

    public ImsTaskOversight(WorkTaskService workTaskService, ImsIdentityPort identityPort, ImsScopeService scopeService) {
        this.workTaskService = workTaskService;
        this.identityPort = identityPort;
        this.scopeService = scopeService;
    }

    /** Never the one the deadline binds - its assignee or a delegate - unless an administrator. */
    public boolean oversees(WorkTaskDTO task, int userId) {
        return identityPort.isAdmin(userId) || (identityPort.hasAuthority(userId, VERIFY)
                && (Objects.equals(task.verifierUserId(), userId) || writes(userId, task.orgUnitId()))
                && !workTaskService.executes(task, userId));
    }

    /** The named verifier where they may still answer, else everybody who oversees the task, else the administrators. */
    public List<Integer> decidersOf(WorkTaskDTO task) {
        List<Integer> holders = identityPort.findActiveUserIdsWithAuthority(VERIFY);
        if (task.verifierUserId() != null && holders.contains(task.verifierUserId()) && oversees(task, task.verifierUserId())) {
            return List.of(task.verifierUserId());
        }
        List<Integer> overseers = holders.stream().filter(id -> oversees(task, id)).toList();
        return overseers.isEmpty() ? identityPort.findActiveAdministratorIds() : overseers;
    }

    /** Of the requests waiting, those this person may answer. */
    public List<PendingExtension> answerableBy(int userId, List<PendingExtension> waiting) {
        if (waiting.isEmpty()) {
            return waiting;
        }
        List<PendingExtension> others = waiting.stream().filter(e -> e.requestedByUserId() != userId).toList();
        if (identityPort.isAdmin(userId)) {
            return others;
        }
        if (!identityPort.hasAuthority(userId, VERIFY)) {
            return List.of();
        }
        Map<Integer, Boolean> units = new HashMap<>();
        return others.stream()
                .filter(e -> Objects.equals(e.task().verifierUserId(), userId)
                        || units.computeIfAbsent(e.task().orgUnitId(), unit -> writes(userId, unit)))
                .filter(e -> !workTaskService.executes(e.task(), userId))
                .toList();
    }

    private boolean writes(int userId, Integer unitId) {
        return scopeService.canWrite(userId, unitId, ImsConfidentiality.ORDINARY, false);
    }
}
