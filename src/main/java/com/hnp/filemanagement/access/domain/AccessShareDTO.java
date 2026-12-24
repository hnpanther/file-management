package com.hnp.filemanagement.access.domain;

import java.time.Instant;

/**
 * One share as a page and the API show it. {@code recipient} is the name it is given by - a username, a role's name, a
 * unit's code - and {@code recipientTitle} what a person reads; no other detail of an account is in it.
 *
 * @param ended      it stopped answering at {@code expiresAt}, and is kept to be seen, renewed or removed
 * @param givenByKey the title of the API key it was given with, or null when it was given by hand
 */
public record AccessShareDTO(String id, RecipientKind recipientType, String recipient, String recipientTitle,
                             boolean includeSubUnits, Instant expiresAt, boolean ended, String note,
                             String givenBy, String givenByKey, Instant givenAt) {

    static AccessShareDTO of(AccessShare share, Instant now) {
        RecipientKind kind = share.recipientKind();
        String recipient = switch (kind) {
            case PERSON -> share.getUser().getUsername();
            case ROLE -> share.getRole().getRoleName();
            case UNIT -> share.getUnit().getCode();
        };
        String title = switch (kind) {
            case PERSON -> People.nameOf(share.getUser().getFirstName(), share.getUser().getLastName(), recipient);
            case ROLE -> recipient;
            case UNIT -> share.getUnit().getName();
        };
        return new AccessShareDTO(share.getExternalId(), kind, recipient, title, share.isIncludeSubUnits(),
                share.getExpiresAt(), share.hasEndedAt(now), share.getNote(), share.getCreatedBy().getUsername(),
                share.getCreatedByApiKey() == null ? null : share.getCreatedByApiKey().getTitle(), share.getCreatedAt());
    }
}
