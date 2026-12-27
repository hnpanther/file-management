package com.hnp.filemanagement.shared.web;

import java.util.regex.Pattern;

/** Where a form asks to go back to: a page of this application, or the fallback - never another site (issue 162). */
public final class ReturnTo {

    private ReturnTo() {
    }

    /** {@code asked} when it is {@code area} (such as {@code /ims}) or a page below it, else {@code fallback}. */
    public static String within(String area, String asked, String fallback) {
        return asked != null && !asked.contains("..") && !asked.contains("//") && !asked.contains("%2e") && !asked.contains("%2E")
                && Pattern.matches(Pattern.quote(area) + "([/?#][^\\\\\\p{Cntrl}]*)?", asked) ? asked : fallback;
    }
}
