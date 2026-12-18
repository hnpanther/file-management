package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsUserSignature;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ImsUserSignatureRepository extends JpaRepository<ImsUserSignature, Integer> {
    Optional<ImsUserSignature> findByUserId(int userId);
    List<ImsUserSignature> findByUserIdIn(Collection<Integer> userIds);
    void deleteByUserId(int userId);
}
