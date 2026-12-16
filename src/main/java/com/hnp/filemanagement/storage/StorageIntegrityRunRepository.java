package com.hnp.filemanagement.storage;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StorageIntegrityRunRepository extends JpaRepository<StorageIntegrityRun, Integer> {

    Optional<StorageIntegrityRun> findTopByOrderByStartedAtDescIdDesc();

    Optional<StorageIntegrityRun> findTopByStatusOrderByStartedAtDescIdDesc(StorageIntegrityRun.Status status);
}
