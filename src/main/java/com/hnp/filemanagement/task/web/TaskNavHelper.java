package com.hnp.filemanagement.task.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Navigation helper exposing the signed-in user's actionable open task count to {@code navbar.html}.
 */
@Component("taskNav")
public class TaskNavHelper {

    private final WorkTaskService workTaskService;

    public TaskNavHelper(WorkTaskService workTaskService) {
        this.workTaskService = workTaskService;
    }

    public long openCount(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserDetailsImpl principal)) {
            return 0;
        }
        return workTaskService.countOpenInbox(principal.getId());
    }
}
