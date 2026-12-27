package com.hnp.filemanagement.form;

/** Whose documents a form is of. */
public enum FormTarget {
    /** The files below a folder of the class, up to a nearer folder whose class has a form for files too. */
    FILE,
    /** The folders of the class themselves; never those below them. */
    FOLDER
}
