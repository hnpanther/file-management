package com.hnp.filemanagement.ims.document.persistence;

import org.springframework.data.jpa.repository.Query;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignature;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ImsUserSignatureRepository extends JpaRepository<ImsUserSignature, Integer> {
    Optional<ImsUserSignature> findByUserId(int userId);
    List<ImsUserSignature> findByUserIdIn(Collection<Integer> userIds);

    @Query("""
            SELECT new com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService$SignatureDTO(
                s.userId, s.displayTitle, s.contentType, null, s.updatedAt)
            FROM ImsUserSignature s ORDER BY s.userId""")
    List<ImsUserSignatureService.SignatureDTO> findAllWithoutImage();

    void deleteByUserId(int userId);
}
