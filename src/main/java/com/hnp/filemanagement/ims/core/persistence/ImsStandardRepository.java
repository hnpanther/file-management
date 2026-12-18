package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsStandard;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsStandardRepository extends JpaRepository<ImsStandard, Integer> {
    Optional<ImsStandard> findByCodeIgnoreCase(String code);
    List<ImsStandard> findAllByOrderByCodeAsc();
}
