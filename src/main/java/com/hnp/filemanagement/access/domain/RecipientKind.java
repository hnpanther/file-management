package com.hnp.filemanagement.access.domain;

/** Whom access to one file or one folder is given to (roadmap 13.25). */
public enum RecipientKind {

    /** One account, named by its username. */
    PERSON,
    /** Whoever holds a role at the moment of reading, named by the role's name. */
    ROLE,
    /** Whoever is in a unit of the organisation at the moment of reading, named by the unit's code. */
    UNIT
}
