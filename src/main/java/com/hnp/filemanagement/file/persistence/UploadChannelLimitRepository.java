package com.hnp.filemanagement.file.persistence;

import com.hnp.filemanagement.file.domain.UploadChannel;
import com.hnp.filemanagement.file.domain.UploadChannelLimit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UploadChannelLimitRepository extends JpaRepository<UploadChannelLimit, UploadChannel> {
}
