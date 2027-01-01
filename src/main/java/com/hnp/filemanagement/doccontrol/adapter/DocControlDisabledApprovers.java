package com.hnp.filemanagement.doccontrol.adapter;

import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.doccontrol.DocControlProperties;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Tells the document managers, in the transaction that disables an account, of the decisions and the drafts it leaves. */
@Component
public class DocControlDisabledApprovers {

    private final ControlledDocumentService documentService;
    private final DocControlProperties properties;

    public DocControlDisabledApprovers(ControlledDocumentService documentService, DocControlProperties properties) {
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
