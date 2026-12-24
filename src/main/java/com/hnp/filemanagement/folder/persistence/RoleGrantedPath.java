package com.hnp.filemanagement.folder.persistence;

/**
 * One row of a person's roles' grants, as the native query reads it ({@code FolderRepository.findGrantsThroughRolesAndShares}):
 * a folder grant's folder ({@code FOLDER}), a folder a class grant covers ({@code CLASS}), or a class grant held,
 * with no path ({@code CLASS_GRANT}); a folder given to them beside their grants ({@code SHARED_FOLDER}), or the folder of a
 * single file given to them ({@code OPENED_FILE}, roadmap 13.25); the permission as its column holds it, {@code READ} or {@code WRITE}.
 */
public interface RoleGrantedPath {

    String getPath();

    String getPermission();

    String getKind();
}
