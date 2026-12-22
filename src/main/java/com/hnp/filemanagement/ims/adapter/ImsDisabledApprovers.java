package com.hnp.filemanagement.ims.adapter;

import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.ims.ImsProperties;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Tells the document managers, in the transaction that disables an account, of the decisions and the drafts it leaves. */
@Component
public class ImsDisabledApprovers {

    private final ImsControlledDocumentService documentService;
    private final ImsProperties properties;

    public ImsDisabledApprovers(ImsControlledDocumentService documentService, ImsProperties properties) {
        this.documentService = documentService;
        this.properties = properties;
    }

    @EventListener
    public void onDisabled(UserService.AccountDisabled event) {
        if (properties.enabled()) {
            documentService.approverDisabled(event.userId(), event.actorId());
            documentService.authorDisabled(event.userId());
        }
    }
}
