package com.hnp.filemanagement.doccontrol.port;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;

/**
 * Outbound port bridging IMS mutations into the host audit log ({@code action_history}).
 */
public interface DocControlAuditPort {

    void record(EntityEnum entity, int entityId, ActionEnum action, int principalId,
                String actionDescription, String description);
}
