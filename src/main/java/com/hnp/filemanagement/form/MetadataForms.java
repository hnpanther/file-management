package com.hnp.filemanagement.form;

import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import com.hnp.filemanagement.shared.metadata.MetadataFormException;
import com.hnp.filemanagement.shared.metadata.MetadataRules;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The form a document follows, asked wherever one is written: an upload's and a file's ({@link #ofFilesIn}), a folder's
 * ({@link #ofFolder}). A file follows the nearest folder above it whose class has a form for files; that form replaces
 * one further up, it is never added to it. Read off {@code folder.class_path}, by one statement.
 */
@Service
public class MetadataForms {

    private final MetadataFormRepository repository;
    private final MetadataRules metadataRules;

    public MetadataForms(MetadataFormRepository repository, MetadataRules metadataRules) {
        this.repository = repository;
        this.metadataRules = metadataRules;
    }

    /** The form of the files directly in a folder, or empty - for "no form" too. */
    public Optional<MetadataForm> ofFilesIn(int folderId) {
        return repository.ofFilesIn(folderId).filter(MetadataForm::asks);
    }

    /** The form of a folder's own document, or empty. */
    public Optional<MetadataForm> ofFolder(int folderId) {
        return repository.ofFolder(folderId).filter(MetadataForm::asks);
    }

    /**
     * A document about to be stored, its values in the form's own shape ({@link FormCheck#fit}).
     *
     * @param mayAsk whether whoever sends it can be told what is wrong and send it again: false for S3, the network drive
     *               and v2, whose documents are taken as they are and listed
     * @throws MetadataFormException when it does not fit a form that is compulsory
     */
    public Optional<MetadataDocument> accept(Optional<MetadataForm> form, Optional<MetadataDocument> document, boolean mayAsk) {
        return accept(form, document, mayAsk, null);
    }

    /**
     * A document that was changed in part: refused for a defect in {@code changed} only - what was wrong with it before is
     * put right one key at a time, not all at once or never.
     */
    public Optional<MetadataDocument> acceptChange(Optional<MetadataForm> form, Optional<MetadataDocument> document,
                                                   MetadataDocument patch) {
        return accept(form, document, true, FormCheck.keysOf(patch));
    }

    private Optional<MetadataDocument> accept(Optional<MetadataForm> form, Optional<MetadataDocument> document, boolean mayAsk,
                                              Set<String> changed) {
        if (form.isEmpty()) {
            return document;
        }
        FormCheck.Fitted fitted = FormCheck.fit(form.get(), document);
        if (mayAsk && form.get().mode() == FormMode.REQUIRE) {
            List<FormDefect> defects = fitted.defects().stream()
                    .filter(defect -> changed == null || changed.contains(defect.key())).toList();
            if (!defects.isEmpty()) {
                throw new MetadataFormException(form.get().className(), defects);
            }
        }
        // Through the rules again: a value in another shape is a document of another size.
        return metadataRules.parse(fitted.json());
    }
}
