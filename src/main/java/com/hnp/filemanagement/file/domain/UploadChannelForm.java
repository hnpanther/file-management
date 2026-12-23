package com.hnp.filemanagement.file.domain;

import lombok.Data;

import java.util.EnumMap;
import java.util.Map;

/** What the channels' table posts: channel → megabytes, as {@code limit[S3]=500}; an empty field is no limit of its own. */
@Data
public class UploadChannelForm {

    private Map<UploadChannel, Long> limit = new EnumMap<>(UploadChannel.class);
}
