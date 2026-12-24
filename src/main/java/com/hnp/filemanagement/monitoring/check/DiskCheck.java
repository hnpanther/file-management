package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.file.web.UploadTempDirectory;
import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.MonitoringProperties;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.monitoring.SystemCheck;
import com.hnp.filemanagement.report.ReportFormat;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.FileStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The room left on the disks this application writes to: where the files are, on the filesystem backend; where uploads are
 * received; and the log. Two of them on one disk are one disk, named by the first. Neither an object store's disks nor the
 * database's are seen from here, unless they are the same: those are watched where they are.
 */
@Component
public class DiskCheck implements SystemCheck {

    /** What a disk has. */
    record Space(Object disk, long total, long usable) {
    }

    /** Asks a disk; a test asks one of its own. */
    interface Disks {
        Space of(Path directory) throws IOException;
    }

    private final Map<String, Path> directories;
    private final Disks disks;
    private final MonitoringProperties properties;
    private final ReportFormat format;
    private final UiMessages messages;

    @Autowired
    public DiskCheck(FileManagementProperties application, UploadTempDirectory uploads,
                     @Value("${filemanagement.log.path:./logs}") String logPath,
                     @Value("${filemanagement.storage.backend:filesystem}") String backend,
                     MonitoringProperties properties, ReportFormat format, UiMessages messages) {
        this(directories("filesystem".equals(backend) ? Path.of(application.baseDir()) : null, uploads.path(), Path.of(logPath)),
                DiskCheck::spaceOf, properties, format, messages);
    }

    DiskCheck(Map<String, Path> directories, Disks disks, MonitoringProperties properties, ReportFormat format, UiMessages messages) {
        this.directories = directories;
        this.disks = disks;
        this.properties = properties;
        this.format = format;
        this.messages = messages;
    }

    private static Map<String, Path> directories(Path storage, Path temp, Path log) {
        Map<String, Path> directories = new LinkedHashMap<>();
        if (storage != null) {
            directories.put("storage", storage);
        }
        directories.put("temp", temp);
        directories.put("log", log);
        return directories;
    }

    @Override
    public String key() {
        return "disk";
    }

    @Override
    public CheckResult look(Instant now) {
        List<Reading> readings = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        List<Measure> measures = new ArrayList<>();
        List<Object> seen = new ArrayList<>();
        directories.forEach((part, directory) -> {
            String nameKey = "monitoring.disk." + part;
            String name = messages.get(nameKey);
            Space space;
            try {
                space = disks.of(directory);
            } catch (IOException | SecurityException e) {
                Problem unknown = new Problem(part, Severity.WARNING, messages.get("monitoring.disk.unknown", name));
                problems.add(unknown);
                readings.add(CheckResult.readingOf(unknown));
                return;
            }
            if (space.total() <= 0 || seen.contains(space.disk())) {
                return;
            }
            seen.add(space.disk());
            measures.add(new Measure("disk.free.bytes", part, space.usable()));
            measures.add(new Measure("disk.total.bytes", part, space.total()));
            double percent = 100.0 * space.usable() / space.total();
            Object[] said = {name, format.bytes(space.usable()), format.bytes(space.total()), format.count(Math.round(percent))};
            if (percent < properties.diskWarnPercent()) {
                Problem low = new Problem(part, percent < properties.diskCriticalPercent() ? Severity.CRITICAL : Severity.WARNING,
                        messages.get("monitoring.disk.low", said));
                problems.add(low);
                readings.add(CheckResult.readingOf(low));
            } else {
                readings.add(new Reading(State.OK, messages.get("monitoring.disk.free", said)));
            }
        });
        return new CheckResult(readings, problems, measures);
    }

    private static Space spaceOf(Path directory) throws IOException {
        FileStore store = Files.getFileStore(directory);
        return new Space(store, store.getTotalSpace(), store.getUsableSpace());
    }
}
