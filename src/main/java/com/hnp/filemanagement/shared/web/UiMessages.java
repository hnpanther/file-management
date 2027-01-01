package com.hnp.filemanagement.shared.web;

import com.hnp.filemanagement.shared.exception.LocalizedRefusal;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/**
 * The Persian a page shows, read from {@code messages.properties} ({@code docs/issues.md}
 * issue 26, roadmap 2.1).
 *
 * <p>The controllers used to hold the sentences themselves - "اطلاعات با موفقیت ذخیره شد" written
 * out twelve times, "لطفا اطلاعات را بطور صحیح وارد نمایید" eleven - so a wording change meant
 * finding every copy, and a Java file was a place where translators had to look. The templates
 * have read their text from the bundle for a while; this is the same bundle for the text a
 * handler puts on the model.
 *
 * <p>A missing key throws rather than rendering the key: a sentence that never reached the bundle
 * should fail the test that renders the page, not appear in front of a person.
 */
@Component
public class UiMessages {

    private final MessageSource messageSource;

    public UiMessages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /** What a refusal says to a person: its own sentence when it carries one, {@code otherwise} when it does not. */
    public String refusal(Exception refusal, String otherwise) {
        return refusal instanceof LocalizedRefusal said && said.getMessageCode().isPresent()
                ? get(said.getMessageCode().get(), said.getMessageArguments()) : get(otherwise);
    }

    /** Resolve IMS form errors without exposing exception text or submitted values. */
    public String error(Exception error) {
        if (error instanceof com.hnp.filemanagement.shared.exception.InvalidDataException invalid
                && invalid.getMessageCode().isPresent()) {
            return messageSource.getMessage(invalid.getMessageCode().get(), invalid.getMessageArguments(),
                    get("docControl.error.invalidInput"), LocaleContextHolder.getLocale());
        }
        if (error instanceof org.springframework.security.access.AccessDeniedException) {
            return get("docControl.error.denied");
        }
        if (error instanceof com.hnp.filemanagement.shared.exception.DuplicateResourceException) {
            return get("docControl.error.duplicateRecord");
        }
        if (error instanceof com.hnp.filemanagement.shared.exception.ResourceNotFoundException) {
            return get("docControl.error.missingRecord");
        }
        return get("docControl.error.invalidInput");
    }

    /** The message for this key, with {@code {0}}-style arguments filled in. */
    public String get(String code, Object... arguments) {
        return messageSource.getMessage(code, arguments, LocaleContextHolder.getLocale());
    }
}
