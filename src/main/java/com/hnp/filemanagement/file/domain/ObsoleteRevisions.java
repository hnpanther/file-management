package com.hnp.filemanagement.file.domain;

import java.util.Collection;
import java.util.Set;

/**
 * Which stored revisions are no longer in force, so that a list or a search can say so beside the file
 * (issue 134). Whoever governs documents answers - the IMS, whose controlled document was superseded or
 * withdrawn - and this module only asks: it knows nothing of why.
 *
 * <p>Asked once for a page of rows, never per row, and only for revisions the reader is already shown.
 */
public interface ObsoleteRevisions {

    /** Of these revisions, the ids of those no longer in force. */
    Set<Integer> amongRevisions(Collection<Integer> fileDetailsIds);

    /** Of these files, the ids of those whose latest version is no longer in force. */
    Set<Integer> amongFiles(Collection<Integer> fileInfoIds);
}
