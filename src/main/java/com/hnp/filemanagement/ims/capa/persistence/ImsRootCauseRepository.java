package com.hnp.filemanagement.ims.capa.persistence;

import com.hnp.filemanagement.ims.capa.domain.ImsRootCause;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImsRootCauseRepository extends JpaRepository<ImsRootCause, Integer> {
    List<ImsRootCause> findByActionCaseIdOrderByCreatedAtAsc(int actionCaseId);
}
