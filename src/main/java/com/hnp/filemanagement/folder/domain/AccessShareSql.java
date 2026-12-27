package com.hnp.filemanagement.folder.domain;

/**
 * Whom the access given to one file or one folder reaches (roadmap 13.25), as SQL - written once, for the folders
 * ({@link GrantedFolderPath}), the files ({@link OpenedFile}) and what one request asks of them
 * ({@code FolderRepository.findGrantsThroughRolesAndShares}), so that no two of them can disagree.
 *
 * <p>Who is in a role or a unit is asked here, at each reading: somebody who joins the unit tomorrow reads what it was
 * given, and somebody who leaves it does not. What has ended is left out by the database's own clock, so nothing has to
 * run for an end to take effect.
 *
 * <p>Whoever joins these rows to a folder, or to a file, says {@code IS NOT NULL} of that column as well. The join means it
 * already, but the planner does not: it took a person's 20,000 files for as many folders, expected millions of rows, and
 * spent two seconds compiling a statement of a tenth of one ({@code AccessShareScaleTest}).
 */
public final class AccessShareSql {

    /** What of {@code access_share s} still answers. */
    private static final String LIVE = "(s.expires_at IS NULL OR s.expires_at > now())";

    /** {@code id, user_id, file_info_id, folder_id}: a row for each person each share reaches. */
    public static final String REACHING = """
        SELECT s.id, s.user_id, s.file_info_id, s.folder_id
        FROM access_share s
        WHERE s.user_id IS NOT NULL AND """ + " " + LIVE + """

        UNION ALL
        SELECT s.id, ur.user_id, s.file_info_id, s.folder_id
        FROM access_share s JOIN user_role ur ON ur.role_id = s.role_id
        WHERE """ + " " + LIVE + """

        UNION ALL
        SELECT s.id, u.id, s.file_info_id, s.folder_id
        FROM app_user u
        JOIN org_unit own ON own.id = u.org_unit_id
        JOIN org_unit given ON own.path LIKE given.path || '%' AND given.active
        JOIN access_share s ON s.org_unit_id = given.id AND (s.include_sub_units OR given.id = own.id)
        WHERE """ + " " + LIVE;

    private AccessShareSql() {
    }
}
