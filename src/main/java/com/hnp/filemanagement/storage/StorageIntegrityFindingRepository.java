package com.hnp.filemanagement.storage;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StorageIntegrityFindingRepository extends JpaRepository<StorageIntegrityFinding, Integer> {

    List<StorageIntegrityFinding> findByRunIdOrderByIdDesc(int runId, Pageable pageable);
}
