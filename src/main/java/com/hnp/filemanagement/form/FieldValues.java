package com.hnp.filemanagement.form;

import com.hnp.filemanagement.shared.util.Digits;
import com.hnp.filemanagement.shared.util.JalaliDate;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A number and a date as people and programs write them, read into the one form they are stored and searched in. */
public final class FieldValues {

    /** What {@code metadata_values} in V3.44 reads as a number. */
    private static final Pattern NUMBER = Pattern.compile("-?[0-9]{1,30}(\\.[0-9]{1,15})?");
    private static final Pattern GROUPED = Pattern.compile("-?[0-9]{1,3}(,[0-9]{3})+(\\.[0-9]{1,15})?");
    private static final Pattern ISO = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern JALALI = Pattern.compile("(1[2-5][0-9]{2})/([0-9]{1,2})/([0-9]{1,2})");

    private FieldValues() {
    }

    /** {@code 1500}, {@code -2.50}; also {@code 1,500,000} and any of them in Persian digits. */
    public static Optional<BigDecimal> number(String typed) {
        String text = Digits.toAscii(typed).replace('٬', ',').replace('٫', '.');
        if (GROUPED.matcher(text).matches()) {
            text = text.replace(",", "");
        }
        return numberAsStored(text);
    }

    /** {@code 2026-12-26}; also a Jalali day with slashes, {@code 1405/10/05}, in any digits. */
    public static Optional<LocalDate> date(String typed) {
        String text = Digits.toAscii(typed);
        Matcher jalali = JALALI.matcher(text);
        if (jalali.matches()) {
            return JalaliDate.gregorianOf(Integer.parseInt(jalali.group(1)), Integer.parseInt(jalali.group(2)),
                    Integer.parseInt(jalali.group(3)));
        }
        return dateAsStored(text);
    }

    /** Only what the range columns read as a number. */
    static Optional<BigDecimal> numberAsStored(String text) {
        return NUMBER.matcher(text).matches() ? Optional.of(new BigDecimal(text)) : Optional.empty();
    }

    /** Only what the range columns read as a date. */
    static Optional<LocalDate> dateAsStored(String text) {
        if (!ISO.matcher(text).matches() || text.startsWith("0000")) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(text));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
