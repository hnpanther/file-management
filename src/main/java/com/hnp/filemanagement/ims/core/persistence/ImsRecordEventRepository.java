package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsRecordEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImsRecordEventRepository extends JpaRepository<ImsRecordEvent, Integer> {
    List<ImsRecordEvent> findTop100BySubjectTypeAndActorUserIdAndCommandInOrderByCreatedAtDescIdDesc(
            String subjectType, int actorUserId, List<String> commands);

    List<ImsRecordEvent> findBySubjectTypeAndSubjectIdOrderByCreatedAtDescIdDesc(String subjectType, int subjectId);
}
