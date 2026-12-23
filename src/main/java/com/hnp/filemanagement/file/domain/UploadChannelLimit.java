package com.hnp.filemanagement.file.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** The largest file one channel takes; a channel without a row takes what the server takes. */
@Getter
@Entity
@Table(name = "upload_channel_limit")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class UploadChannelLimit {

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "channel", length = 16)
    private UploadChannel channel;

    @Column(name = "max_size_bytes", nullable = false)
    private long maxSizeBytes;
}
