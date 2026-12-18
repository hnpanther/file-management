package com.hnp.filemanagement.task.persistence;

import com.hnp.filemanagement.task.domain.WorkTaskExtension;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WorkTaskExtensionRepository extends JpaRepository<WorkTaskExtension, Integer> {
    List<WorkTaskExtension> findByTaskIdOrderByCreatedAtDesc(int taskId);
}
