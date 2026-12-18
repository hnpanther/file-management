package com.hnp.filemanagement.task.persistence;

import com.hnp.filemanagement.task.domain.WorkTaskDelegation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorkTaskDelegationRepository extends JpaRepository<WorkTaskDelegation, Integer> {
    List<WorkTaskDelegation> findByTaskIdOrderByCreatedAtDesc(int taskId);
    boolean existsByTaskIdAndToUserIdAndActiveTrue(int taskId, int toUserId);
}
