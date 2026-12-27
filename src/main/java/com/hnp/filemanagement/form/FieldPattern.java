package com.hnp.filemanagement.form;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The pattern of a text field: a small part of the regular expressions, the part Java and PostgreSQL read alike -
 * {@link FormCheck} asks it of a document as it is written, {@link FormDefectSql} of those there are. Letters, classes
 * {@code [...]}, {@code \d \w \s}, groups, {@code |} and the quantifiers; no look-around, no reference back. It
 * matches the whole text, so a {@code ^} before it and a {@code $} after it say nothing more and are left out.
 */
public final class FieldPattern {

    /** How many characters one match may read: a pattern written badly is a defect, never a thread that does not return. */
    private static final int PATIENCE = 2_000_000;

    private final Pattern java;
    private final String postgres;

    private FieldPattern(Pattern java, String postgres) {
        this.java = java;
        this.postgres = postgres;
    }

    /** @throws PatternSyntaxException for what is not such a pattern */
    public static FieldPattern of(String written) {
        String text = written.strip();
        if (text.startsWith("^")) {
            text = text.substring(1);
        }
        if (text.endsWith("$") && !text.endsWith("\\$")) {
            text = text.substring(0, text.length() - 1);
        }
        StringBuilder sql = new StringBuilder();
        boolean inClass = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                if (++i == text.length()) {
                    throw new PatternSyntaxException("ends in a backslash", text, i);
                }
                sql.append(escaped(text, i, inClass));
            } else if (inClass) {
                if (c == '[' || c == '&' && i + 1 < text.length() && text.charAt(i + 1) == '&') {
                    throw new PatternSyntaxException("a class within a class", text, i);
                }
                if (c == ']') {
                    if (text.charAt(i - 1) == '[' || text.charAt(i - 1) == '^' && text.charAt(i - 2) == '[') {
                        throw new PatternSyntaxException("an empty class", text, i);
                    }
                    inClass = false;
                }
                sql.append(c);
            } else {
                boolean special = c == '(' && i + 1 < text.length() && text.charAt(i + 1) == '?';
                boolean possessive = c == '+' && i > 0 && "*+?}".indexOf(text.charAt(i - 1)) >= 0
                        && (i < 2 || text.charAt(i - 2) != '\\');
                if (c == '^' || c == '$' || special || possessive) {
                    throw new PatternSyntaxException("not understood here", text, i);
                }
                inClass = c == '[';
                sql.append(c);
            }
        }
        // DOTALL: a dot is any character, a line's end too, as PostgreSQL reads it.
        return new FieldPattern(Pattern.compile(text, Pattern.DOTALL), "^(?:" + sql + ")$");
    }

    private static String escaped(String text, int at, boolean inClass) {
        char c = text.charAt(at);
        String set = switch (c) {
            case 'd' -> "0-9";
            case 'w' -> "a-zA-Z0-9_";
            case 's' -> " \\t\\n\\v\\f\\r";
            default -> null;
        };
        if (set != null) {
            return inClass ? set : "[" + set + "]";
        }
        if (c < ' ' || c > '~' || Character.isLetterOrDigit(c)) {
            throw new PatternSyntaxException("not an escape known here", text, at);
        }
        return "\\" + c;
    }

    /** Whether the whole text matches; false too for one it cannot decide within its patience. */
    public boolean matches(String text) {
        try {
            return java.matcher(new Counted(text, new int[]{PATIENCE})).matches();
        } catch (OutOfPatience | StackOverflowError undecided) {
            return false;
        }
    }

    /** The same pattern as PostgreSQL's {@code ~} takes it. */
    public String postgres() {
        return postgres;
    }

    private static final class OutOfPatience extends RuntimeException {
        OutOfPatience() {
            super(null, null, false, false);
        }
    }

    private record Counted(String text, int[] left) implements CharSequence {

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public char charAt(int index) {
            if (--left[0] < 0) {
                throw new OutOfPatience();
            }
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new Counted(text.substring(start, end), left);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
