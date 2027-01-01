package com.hnp.filemanagement.doccontrol.adapter;

import com.hnp.filemanagement.file.domain.ObsoleteRevisions;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRevisionRepository;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;

/**
 * The files of controlled documents that were superseded or withdrawn (issue 134): the working copy and the
 * signed one alike. A file another revision still uses - in force, or on its way - is not among them.
 *
 * <p>Answers whether the IMS is switched on or not: an old procedure is no more in force with its module off.
 */
@Component
public class DocControlObsoleteRevisions implements ObsoleteRevisions {

    private final ControlledDocumentRevisionRepository revisions;

    public DocControlObsoleteRevisions(ControlledDocumentRevisionRepository revisions) {
        this.revisions = revisions;
    }

    @Override
    public Set<Integer> amongRevisions(Collection<Integer> fileDetailsIds) {
        return fileDetailsIds.isEmpty() ? Set.of() : revisions.findObsoleteFileDetailsIds(fileDetailsIds);
    }

    @Override
    public Set<Integer> amongFiles(Collection<Integer> fileInfoIds) {
        return fileInfoIds.isEmpty() ? Set.of() : revisions.findFileIdsWhoseLatestVersionIsObsolete(fileInfoIds);
    }
}
