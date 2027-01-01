package com.hnp.filemanagement.doccontrol.adapter;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import org.springframework.stereotype.Component;

/**
 * In-process adapter bridging IMS mutations into the host {@code action_history} audit log.
 */
@Component
public class HostAuditAdapter implements DocControlAuditPort {

    private final ActionHistoryService actionHistoryService;

    public HostAuditAdapter(ActionHistoryService actionHistoryService) {
        this.actionHistoryService = actionHistoryService;
    }

    @Override
    public void record(EntityEnum entity, int entityId, ActionEnum action, int principalId,
                       String actionDescription, String description) {
        actionHistoryService.saveActionHistory(entity, entityId, action, principalId, actionDescription, description);
    }
}
