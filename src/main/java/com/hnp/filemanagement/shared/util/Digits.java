package com.hnp.filemanagement.shared.util;

/** Numbers as a Persian or an Arabic keyboard types them, read as the ASCII digits they mean. */
public final class Digits {

    private Digits() {
    }

    /** The text with every Persian and Arabic digit in ASCII, the space around it gone; empty for null. */
    public static String toAscii(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder ascii = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch >= '\u06F0' && ch <= '\u06F9') {
                ascii.append((char) ('0' + (ch - '\u06F0')));
            } else if (ch >= '\u0660' && ch <= '\u0669') {
                ascii.append((char) ('0' + (ch - '\u0660')));
            } else {
                ascii.append(ch);
            }
        }
        return ascii.toString().trim();
    }
}
