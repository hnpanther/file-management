package com.hnp.filemanagement.ims.capa.persistence;

import com.hnp.filemanagement.ims.capa.domain.ImsActionCase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface ImsActionCaseRepository extends JpaRepository<ImsActionCase, Integer> {
    Optional<ImsActionCase> findByExternalId(String externalId);

    /** Whoever answers for a case: far fewer than the cases, and what a search by a person's name looks among. */
    @Query("select distinct c.ownerUserId from ImsActionCase c")
    List<Integer> findOwnerIds();

}
