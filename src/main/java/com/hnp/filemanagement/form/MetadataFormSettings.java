package com.hnp.filemanagement.form;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.folder.persistence.FolderClassRepository;
import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.Digits;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The forms, defined (with {@code SAVE_FOLDER_CLASS}, as the class is). What is checked: a key of letters, digits,
 * {@code _} and {@code -}, once a form without case; a title; bounds the type reads, the lower not above the upper; a
 * choice's options; a pattern both Java and PostgreSQL read. A change is of what is written from then on: nothing stored
 * is touched, and a key given another name leaves the documents with the old one.
 */
@Service
public class MetadataFormSettings {

    public static final int MAX_FIELDS = 40;
    public static final int MAX_OPTIONS = 200;
    /** Longest option; what a person reads in a list. */
    static final int MAX_OPTION_LENGTH = 200;
    private static final Pattern KEY = Pattern.compile("[\\p{L}\\p{N}_-]{1,100}");

    /** A field as the page posts it; a row with neither key nor title is no field. */
    public record Row(String key, String title, String type, boolean required, String pattern, String min, String max,
                      String options) {
    }

    private final MetadataFormRepository repository;
    private final FolderClassRepository folderClassRepository;
    private final ActionHistoryService actionHistoryService;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public MetadataFormSettings(MetadataFormRepository repository, FolderClassRepository folderClassRepository,
                                ActionHistoryService actionHistoryService, TransactionTemplate transaction, Clock clock) {
        this.repository = repository;
        this.folderClassRepository = folderClassRepository;
        this.actionHistoryService = actionHistoryService;
        this.transaction = transaction;
        this.clock = clock;
    }

    public Optional<MetadataForm> one(int classId, FormTarget target) {
        return repository.one(classId, target);
    }

    public List<MetadataForm> all() {
        return repository.all();
    }

    /** Defines a class's form, or changes it. */
    public void save(int classId, FormTarget target, FormMode mode, List<Row> rows, int principalId) {
        var folderClass = folderClassRepository.findById(classId).orElseThrow(
                () -> new ResourceNotFoundException("folder class with id=" + classId + " doesn't exists"));
        if (mode == null || mode == FormMode.NONE && target == FormTarget.FOLDER) {
            throw refused("mode");
        }
        List<Field> fields = fieldsOf(rows);
        if (fields.isEmpty() && (mode == FormMode.WARN || mode == FormMode.REQUIRE)) {
            throw refused("noFields");
        }
        MetadataForm form = new MetadataForm(classId, folderClass.getName(), folderClass.getTitle(), target, mode, fields);
        transaction.executeWithoutResult(status -> {
            repository.save(form, principalId, Instant.now(clock));
            actionHistoryService.saveActionHistory(EntityEnum.FolderClass, classId, ActionEnum.UPDATE_VALUES, principalId,
                    "SAVE METADATA FORM", "metadata form of folder class id=" + classId + " for " + target + ": " + mode + ", "
                            + fields.size() + " fields, " + fields.stream().filter(Field::required).count() + " required");
        });
    }

    /** Takes a class's form away: its files follow the next form above. */
    public void delete(int classId, FormTarget target, int principalId) {
        transaction.executeWithoutResult(status -> {
            if (repository.delete(classId, target)) {
                actionHistoryService.saveActionHistory(EntityEnum.FolderClass, classId, ActionEnum.UPDATE_VALUES, principalId,
                        "DELETE METADATA FORM", "metadata form of folder class id=" + classId + " for " + target + " deleted");
            }
        });
    }

    private List<Field> fieldsOf(List<Row> rows) {
        List<Field> fields = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Row row : rows) {
            String key = strip(row.key());
            String title = strip(row.title());
            if (key.isEmpty() && title.isEmpty()) {
                continue;
            }
            if (!KEY.matcher(key).matches()) {
                throw refused("key", key.isEmpty() ? title : key);
            }
            if (!keys.add(key.toLowerCase(Locale.ROOT))) {
                throw refused("duplicateKey", key);
            }
            if (title.isEmpty() || title.length() > 200) {
                throw refused("title", key);
            }
            fields.add(field(row, key, title));
        }
        if (fields.size() > MAX_FIELDS) {
            throw refused("tooMany", MAX_FIELDS);
        }
        return fields;
    }

    private Field field(Row row, String key, String title) {
        FieldType type;
        try {
            type = FieldType.valueOf(strip(row.type()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw refused("type", title);
        }
        String min = null;
        String max = null;
        if (type == FieldType.TEXT || type == FieldType.NUMBER || type == FieldType.DATE) {
            min = bound(type, row.min(), title);
            max = bound(type, row.max(), title);
            // A date's text is in the order of its days.
            if (min != null && max != null && (type == FieldType.DATE ? min.compareTo(max) > 0
                    : new BigDecimal(min).compareTo(new BigDecimal(max)) > 0)) {
                throw refused("bounds", title);
            }
        }
        List<String> options = type == FieldType.CHOICE ? optionsOf(row.options(), title) : List.of();
        String pattern = type == FieldType.TEXT && !strip(row.pattern()).isEmpty() ? patternOf(strip(row.pattern()), title) : null;
        return new Field(key, title, type, row.required(), pattern, min, max, options);
    }

    private static String bound(FieldType type, String typed, String title) {
        if (strip(typed).isEmpty()) {
            return null;
        }
        return switch (type) {
            case DATE -> FieldValues.date(typed).map(Object::toString).orElseThrow(() -> refused("bound", title));
            case TEXT -> FieldValues.number(typed).filter(length -> length.scale() == 0 && length.signum() >= 0
                    && length.compareTo(BigDecimal.valueOf(100_000)) <= 0).map(BigDecimal::toPlainString)
                    .orElseThrow(() -> refused("bound", title));
            // Thirty digits and fifteen after the point, more than the column's room only with a sign and a point.
            default -> FieldValues.number(typed).map(BigDecimal::toPlainString).filter(text -> text.length() <= 40)
                    .orElseThrow(() -> refused("bound", title));
        };
    }

    private static List<String> optionsOf(String typed, String title) {
        Set<String> options = new LinkedHashSet<>();
        for (String line : strip(typed).split("\\R")) {
            if (!line.isBlank()) {
                options.add(line.strip());
            }
        }
        if (options.isEmpty() || options.size() > MAX_OPTIONS || options.stream().anyMatch(each -> each.length() > MAX_OPTION_LENGTH)) {
            throw refused("options", title, MAX_OPTIONS);
        }
        return List.copyOf(options);
    }

    private String patternOf(String typed, String title) {
        try {
            if (typed.length() <= 200 && repository.understands(FieldPattern.of(typed).postgres())) {
                return typed;
            }
        } catch (PatternSyntaxException e) {
            // said below
        }
        throw refused("pattern", title);
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    private static InvalidDataException refused(String reason, Object... arguments) {
        return new InvalidDataException("the metadata form is refused: " + reason, "metadataForm.invalid." + reason, arguments);
    }
}
