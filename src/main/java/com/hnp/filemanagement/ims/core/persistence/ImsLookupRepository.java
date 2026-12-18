package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsLookup;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsLookupRepository extends JpaRepository<ImsLookup, Integer> {
    Optional<ImsLookup> findByCategoryIgnoreCaseAndStableKeyIgnoreCase(String category, String stableKey);
    List<ImsLookup> findByCategoryIgnoreCaseAndActiveTrueOrderBySortOrderAscIdAsc(String category);
    List<ImsLookup> findAllByOrderByCategoryAscSortOrderAscIdAsc();
}
