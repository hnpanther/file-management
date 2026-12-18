package com.hnp.filemanagement.ims.capa.persistence;

import com.hnp.filemanagement.ims.capa.domain.ImsActionCase;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsActionCaseRepository extends JpaRepository<ImsActionCase, Integer> {
    Optional<ImsActionCase> findByExternalId(String externalId);
    List<ImsActionCase> findAllByOrderByCreatedAtDescIdDesc();
    long countByStatusNot(String status);
}
