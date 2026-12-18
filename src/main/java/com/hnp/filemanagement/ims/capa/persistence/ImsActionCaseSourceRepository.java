package com.hnp.filemanagement.ims.capa.persistence;

import com.hnp.filemanagement.ims.capa.domain.ImsActionCaseSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ImsActionCaseSourceRepository extends JpaRepository<ImsActionCaseSource, Integer> {
    Optional<ImsActionCaseSource> findBySourceTypeAndSourceId(String sourceType, int sourceId);
}
