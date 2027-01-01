package com.hnp.filemanagement.doccontrol.document.persistence;

import org.springframework.data.jpa.repository.Query;
import com.hnp.filemanagement.doccontrol.document.domain.UserSignatureService;
import com.hnp.filemanagement.doccontrol.document.domain.UserSignature;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserSignatureRepository extends JpaRepository<UserSignature, Integer> {
    Optional<UserSignature> findByUserId(int userId);
    List<UserSignature> findByUserIdIn(Collection<Integer> userIds);

    @Query("""
            SELECT new com.hnp.filemanagement.doccontrol.document.domain.UserSignatureService$SignatureDTO(
                s.userId, s.displayTitle, s.contentType, null, s.updatedAt)
            FROM UserSignature s ORDER BY s.userId""")
    List<UserSignatureService.SignatureDTO> findAllWithoutImage();

    void deleteByUserId(int userId);
}
