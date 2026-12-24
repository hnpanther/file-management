package com.hnp.filemanagement.access.domain;

/** How this package writes a person: the name they are known by, or the username of an account without one. */
public final class People {

    private People() {
    }

    public static String nameOf(String firstName, String lastName, String username) {
        String name = ((firstName == null ? "" : firstName.strip()) + " " + (lastName == null ? "" : lastName.strip())).strip();
        return name.isEmpty() ? username : name;
    }
}
