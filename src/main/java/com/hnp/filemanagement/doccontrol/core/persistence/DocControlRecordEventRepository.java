package com.hnp.filemanagement.doccontrol.core.persistence;

import com.hnp.filemanagement.doccontrol.core.domain.DocControlRecordEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DocControlRecordEventRepository extends JpaRepository<DocControlRecordEvent, Integer> {
    List<DocControlRecordEvent> findTop100BySubjectTypeAndActorUserIdAndCommandInOrderByCreatedAtDescIdDesc(
            String subjectType, int actorUserId, List<String> commands);

    List<DocControlRecordEvent> findBySubjectTypeAndSubjectIdOrderByCreatedAtDescIdDesc(String subjectType, int subjectId);
}
