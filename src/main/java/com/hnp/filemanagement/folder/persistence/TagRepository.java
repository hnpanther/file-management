package com.hnp.filemanagement.folder.persistence;

import com.hnp.filemanagement.folder.domain.Tag;
import com.hnp.filemanagement.folder.domain.TagGroup;
import com.hnp.filemanagement.identity.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface TagRepository extends JpaRepository<Tag, Integer> {

    /**
     * The tag a folder's name stands for, compared without case: a tag is one per distinct name in
     * its group, and V2.4 decided "distinct" the way the collation did (issue 86).
     */
    Optional<Tag> findByGroupIdAndNameIgnoreCase(int groupId, String name);

    /**
     * A tag that somebody else may be making at this moment: then theirs is waited for, and nothing is inserted. An
     * insert that failed instead would take the whole upload with it (issue 146).
     */
    @Modifying
    @Query("""
            INSERT INTO Tag (group, name, title, enabled, createdAt, updatedAt, createdBy)
            VALUES (:group, :name, :title, 1, :now, :now, :creator)
            ON CONFLICT DO NOTHING
            """)
    void insertUnlessThere(@Param("group") TagGroup group, @Param("name") String name, @Param("title") String title,
                           @Param("now") Instant now, @Param("creator") User creator);

    /** Every tag of a group - what re-tagging a subtree reads once, rather than one tag a folder. */
    List<Tag> findAllByGroupId(Integer groupId);

    /** How many tags a group holds - what stands in the way of deleting it. */
    long countByGroupId(int groupId);

    /** How many tags each group holds, in one query; a group with none has no row. */
    @Query("""
            SELECT new com.hnp.filemanagement.folder.persistence.ChildCount(t.group.id, COUNT(t.id))
            FROM Tag t
            GROUP BY t.group.id
            """)
    List<ChildCount> countTagsPerGroup();
}
