package com.hnp.filemanagement.ims.capa.persistence;

import com.hnp.filemanagement.ims.capa.domain.ImsEffectivenessAssessment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImsEffectivenessAssessmentRepository extends JpaRepository<ImsEffectivenessAssessment, Integer> {
    List<ImsEffectivenessAssessment> findByActionCaseIdOrderByRoundNumberDesc(int actionCaseId);
}
