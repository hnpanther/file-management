package com.hnp.filemanagement.identity.persistence;

import com.hnp.filemanagement.identity.domain.UserPasswordHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface UserPasswordHistoryRepository extends JpaRepository<UserPasswordHistory, Integer> {

    List<UserPasswordHistory> findByUserIdOrderByCreatedAtDescIdDesc(int userId);
}
