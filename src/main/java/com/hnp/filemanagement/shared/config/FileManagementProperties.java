package com.hnp.filemanagement.shared.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Name;
import org.springframework.validation.annotation.Validated;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Every setting this application owns, in one tree ({@code docs/issues.md} issue 27, roadmap 2.1).
 *
 * <p>Before this, each setting was an {@code @Value} string repeated wherever it was read - with
 * its default written again at every site, so two sites could disagree about what "unset" means,
 * and nothing listed what the application could be configured with. Here the names are declared
 * once, the defaults are Java values, the types are types (a {@code Duration} is a duration, a
 * size is a {@code DataSize}), and a value out of range fails the start rather than the hundredth
 * request: {@code @Validated} with the constraints below.
 *
 * <p>Spring's own settings ({@code server.port}, {@code spring.datasource.*},
 * {@code spring.servlet.multipart.*}) stay where they are - they are not ours to rename. The one
 * that is read here, {@code spring.servlet.multipart.max-file-size}, is a ceiling the upload
 * policy must not exceed, so it is read as what it is: Spring's.
 *
 * @param baseDir      the storage root when {@code storage.backend} is {@code filesystem}: every
 *                     stored byte is under it. Must exist and be writable
 * @param timeZone     the zone people read and type times in - the pages, the Jalali dates, the
 *                     day an API key expires on. Stored times are instants and need none; this
 *                     is only where they become a wall clock. {@code Asia/Tehran} unless set, and
 *                     never taken from the server, whose zone is whatever its host or container
 *                     was given (issue 24). An unknown zone fails the start
 * @param defaults     page sizes for the list views. Bound from {@code filemanagement.default.*},
 *                     the name it has always had - renaming a published setting silently changes
 *                     behaviour on every installation that sets it
 * @param folderAccess whether a person's folder grants are enforced as well as their permissions
 * @param folders      the shape of the folder tree
 * @param profiles     personal folders
 * @param storage      where the bytes are stored, and how unfinished writes are cleaned up
 * @param shareLinks   temporary share links
 * @param bootstrap    what the first start creates
 * @param auth         Active Directory, off by default
 * @param downloads    the record of who downloaded which file (2.7.0)
 * @param signIns      the history of signing in and out (2.17.1)
 */
@Validated
@ConfigurationProperties(prefix = "filemanagement")
public record FileManagementProperties(
        @NotNull String baseDir,
        ZoneId timeZone,
        @Name("default") @Valid Defaults defaults,
        @Valid FolderAccess folderAccess,
        @Valid Folders folders,
        @Valid Profiles profiles,
        @Valid Storage storage,
        @Valid ShareLinks shareLinks,
        @Valid Bootstrap bootstrap,
        @Valid Auth auth,
        @Valid Downloads downloads,
        @Valid SignIns signIns) {

    /** The zone of every installation so far, whose times before 2.2.0 were written in it. */
    public static final ZoneId DEFAULT_TIME_ZONE = ZoneId.of("Asia/Tehran");

    public FileManagementProperties {
        timeZone = timeZone == null ? DEFAULT_TIME_ZONE : timeZone;
        defaults = defaults == null ? new Defaults(null) : defaults;
        folderAccess = folderAccess == null ? new FolderAccess(null) : folderAccess;
        folders = folders == null ? new Folders(null, null) : folders;
        profiles = profiles == null ? new Profiles(null) : profiles;
        storage = storage == null ? new Storage(null, null, null, null, null, null, null, null, null, null) : storage;
        shareLinks = shareLinks == null ? new ShareLinks(null, null, null, null, null) : shareLinks;
        bootstrap = bootstrap == null ? new Bootstrap(null) : bootstrap;
        auth = auth == null ? new Auth(null, null) : auth;
        downloads = downloads == null ? new Downloads(null, null) : downloads;
        signIns = signIns == null ? new SignIns(null, null) : signIns;
    }

    /** The tree with nothing set but the storage root: every other value its documented default. */
    public static FileManagementProperties defaults(String baseDir) {
        return new FileManagementProperties(baseDir, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** The same tree with different directory settings - what a test varies. */
    public FileManagementProperties withActiveDirectory(ActiveDirectory activedirectory) {
        return new FileManagementProperties(baseDir, timeZone, defaults, folderAccess, folders, profiles,
                storage, shareLinks, bootstrap, new Auth(new Ldap(activedirectory), auth.lockout()), downloads, signIns);
    }

    /**
     * The record of downloads (2.7.0): who - a person, an API key, a share link, or nobody - took
     * which revision, when, from which address. Written off the request's path, so it neither slows
     * a download nor stops one when it cannot be written ({@code DownloadRecorder}).
     *
     * @param enabled       false records nothing and starts no writer; what is recorded stays
     * @param retentionDays how long a record is kept; older ones are removed every night. 0 keeps
     *                      them for ever
     */
    public record Downloads(Boolean enabled, @Min(0) Integer retentionDays) {
        public Downloads {
            enabled = enabled == null || enabled;
            retentionDays = retentionDays == null ? 365 : retentionDays;
        }
    }

    /**
     * The history of signing in and out (2.17.1): every sign-in, refusal, sign-out and ended or expired session,
     * written off the request ({@code SignInRecorder}).
     *
     * @param enabled       false records nothing and starts no writer; what is recorded stays
     * @param retentionDays how long a record is kept; older ones are removed every night. 0 keeps them for ever
     */
    public record SignIns(Boolean enabled, @Min(0) Integer retentionDays) {
        public SignIns {
            enabled = enabled == null || enabled;
            retentionDays = retentionDays == null ? 365 : retentionDays;
        }
    }

    /** Rows per page in a list view; a page never holds more than {@code PageRequests.MAX_PAGE_SIZE}. */
    public record Defaults(@Min(1) Integer pageSize) {
        public Defaults {
            pageSize = pageSize == null ? 50 : pageSize;
        }
    }

    /**
     * @param enabled whether a person's folder grants are enforced. The shipped
     *                {@code application.properties} sets this to {@code true} (fail-closed, issue 197);
     *                explicitly setting {@code false} leaves folder grants unenforced (only for a
     *                temporary initial migration or tests that omit the property). API keys are
     *                always scoped to their own grants whatever this says.
     */
    public record FolderAccess(Boolean enabled) {
        public FolderAccess {
            enabled = enabled != null && enabled;
        }
    }

    /**
     * @param maxDepth        how deep the tree may go below {@code Home}; a limit for people
     * @param maxDeleteFiles  the most files one recursive delete may remove
     */
    public record Folders(@Min(1) Integer maxDepth, @Min(1) Integer maxDeleteFiles) {
        public Folders {
            maxDepth = maxDepth == null ? 6 : maxDepth;
            maxDeleteFiles = maxDeleteFiles == null ? 1000 : maxDeleteFiles;
        }
    }

    /** @param defaultQuotaMb the quota a new personal folder starts with; 0 for none */
    public record Profiles(@Min(0) Long defaultQuotaMb) {
        public Profiles {
            defaultQuotaMb = defaultQuotaMb == null ? 0L : defaultQuotaMb;
        }

        /** The default quota in bytes, or null for none. */
        public Long defaultQuotaBytes() {
            return defaultQuotaMb <= 0 ? null : defaultQuotaMb * 1024L * 1024L;
        }
    }

    /**
     * Where the bytes are stored (roadmap Phase 4), and the sweeper that settles byte writes nobody
     * finished (roadmap 2.3, {@code StorageSweeper}).
     *
     * @param backend               {@code filesystem} - under {@code base-dir}, as always, and the
     *                              default - or {@code s3}, an object store reached with the
     *                              settings in {@code s3}. One backend for the whole installation:
     *                              every row's {@code storage_key} is looked up in it
     * @param s3                    the object store, read only when {@code backend} is {@code s3}
     * @param sweepEnabled          false stops the scheduled run; the sweep can still be called
     * @param sweepEveryMinutes     how often it runs. Read here for the record's sake - the
     *                              schedule itself reads the property, because an annotation is
     *                              resolved before any binding happens, so the two defaults must
     *                              stay the same number
     * @param unfinishedAfterMinutes how old a write must be before it is considered abandoned.
     *                              Longer than any request could possibly take: a write still in
     *                              flight must never be swept
     * @param sweepBatchSize        notes settled per read
     * @param checksumBackfillEnabled false stops {@code ChecksumBackfill} from running after the
     *                              start; it can still be called
     * @param checksumBackfillBatchSize revisions read per batch by the backfill
     * @param removeAfterHours      how many hours purged bytes remain in storage before
     *                              {@code BlobRemovalWorker} deletes them (24 by default; 0 for
     *                              immediate eligibility) - gives nightly backups a safe window
     * @param removalEnabled        false stops {@code BlobRemovalWorker}'s scheduled run;
     *                              {@code processDue()} can still be called
     */
    public record Storage(Backend backend, @Valid S3 s3,
                          Boolean sweepEnabled, @Min(1) Integer sweepEveryMinutes,
                          @Min(1) Integer unfinishedAfterMinutes, @Min(1) Integer sweepBatchSize,
                          Boolean checksumBackfillEnabled, @Min(1) Integer checksumBackfillBatchSize,
                          @Min(0) Integer removeAfterHours, Boolean removalEnabled) {

        /** Where the bytes are: a directory, or an object store. */
        public enum Backend { FILESYSTEM, S3 }

        public Storage {
            backend = backend == null ? Backend.FILESYSTEM : backend;
            s3 = s3 == null ? new S3(null, null, null, null, null, null, null, null, null, null) : s3;
            sweepEnabled = sweepEnabled == null || sweepEnabled;
            sweepEveryMinutes = sweepEveryMinutes == null ? 15 : sweepEveryMinutes;
            unfinishedAfterMinutes = unfinishedAfterMinutes == null ? 60 : unfinishedAfterMinutes;
            sweepBatchSize = sweepBatchSize == null ? 200 : sweepBatchSize;
            checksumBackfillEnabled = checksumBackfillEnabled == null || checksumBackfillEnabled;
            checksumBackfillBatchSize = checksumBackfillBatchSize == null ? 50 : checksumBackfillBatchSize;
            removeAfterHours = removeAfterHours == null ? 24 : removeAfterHours;
            removalEnabled = removalEnabled == null || removalEnabled;
        }
    }

    /**
     * An S3-compatible object store (roadmap Phase 4): SeaweedFS, Ceph RGW, MinIO or S3 itself.
     *
     * @param endpoint        {@code http://host:8333} - the store's S3 address
     * @param region          what the store calls its region; self-hosted stores accept
     *                        {@code us-east-1}, the default
     * @param bucket          the one bucket every object is in; it must exist before the start
     * @param accessKey       the application's access key
     * @param secretKey       its secret - never printed
     * @param pathStyleAccess {@code http://host/bucket/key} rather than {@code http://bucket.host/key};
     *                        every self-hosted store needs it, so true unless set
     * @param prefix          put every key under this prefix, for a bucket shared with something
     *                        else; empty by default
     * @param partSizeMb      a file larger than this is uploaded in parts of this size, and at most
     *                        one part per upload is held in memory; S3's minimum is 5
     * @param maxConnections  connections to the store at once, 200 unless set: a download holds one
     *                        until its last byte is sent, so no fewer than the server's request
     *                        threads ({@code server.tomcat.threads.max}, 200) - the AWS SDK's own
     *                        default of 50 failed the 51st download at once (2.7.0)
     * @param timeouts        how long a call to the store may take (2.7.1, issue 101)
     */
    public record S3(String endpoint, String region, String bucket, String accessKey, String secretKey,
                     Boolean pathStyleAccess, String prefix, @Min(5) Integer partSizeMb,
                     @Min(1) Integer maxConnections, @Valid Timeouts timeouts) {
        public S3 {
            endpoint = endpoint == null ? "" : endpoint.trim();
            region = region == null || region.isBlank() ? "us-east-1" : region.trim();
            bucket = bucket == null ? "" : bucket.trim();
            accessKey = accessKey == null ? "" : accessKey;
            secretKey = secretKey == null ? "" : secretKey;
            pathStyleAccess = pathStyleAccess == null || pathStyleAccess;
            prefix = prefix == null ? "" : prefix.trim();
            partSizeMb = partSizeMb == null ? 16 : partSizeMb;
            maxConnections = maxConnections == null ? 200 : maxConnections;
            timeouts = timeouts == null ? new Timeouts(null, null, null, null, null) : timeouts;
        }

        /**
         * The settings a start with the {@code s3} backend cannot do without and does not have,
         * by the environment variable that sets each - empty when nothing is missing.
         */
        public List<String> missing() {
            List<String> missing = new ArrayList<>();
            if (endpoint.isBlank()) {
                missing.add("FILEMANAGEMENT_S3_ENDPOINT");
            }
            if (bucket.isBlank()) {
                missing.add("FILEMANAGEMENT_S3_BUCKET");
            }
            if (accessKey.isBlank()) {
                missing.add("FILEMANAGEMENT_S3_ACCESS_KEY");
            }
            if (secretKey.isBlank()) {
                missing.add("FILEMANAGEMENT_S3_SECRET_KEY");
            }
            return missing;
        }

        /** Every setting but the secret, which a record would otherwise print. */
        @Override
        public String toString() {
            return "S3[endpoint=" + endpoint + ", region=" + region + ", bucket=" + bucket
                    + ", accessKey=" + accessKey + ", secretKey=" + (secretKey.isEmpty() ? "" : "***")
                    + ", pathStyleAccess=" + pathStyleAccess + ", prefix=" + prefix
                    + ", partSizeMb=" + partSizeMb + ", maxConnections=" + maxConnections
                    + ", timeouts=" + timeouts + "]";
        }
    }

    /**
     * How long a call to the object store may take (2.7.1, issue 101). A store that refuses is
     * quick to fail; one that accepts the connection and then says nothing - a hung volume server,
     * a paused container, a disk that stopped answering - held each request for minutes under the
     * AWS SDK's defaults, and enough of them held every request thread. So: a call that moves no
     * body (a {@code HEAD}, a listing, a delete) has a limit per attempt and in all; one that
     * moves a file's bytes, whose length is the file's, has only a limit on silence; the readiness
     * check has its own short one and is never retried.
     *
     * @param connectSeconds to open a connection, 2
     * @param readSeconds    of silence on an open connection, 30 - the only limit on a transfer
     * @param attemptSeconds one attempt of a call that moves no body, or the wait for a download's
     *                       first byte, 5
     * @param callSeconds    such a call in all, retries included, 15
     * @param healthSeconds  the readiness check's one attempt, 3
     */
    public record Timeouts(@Min(1) Integer connectSeconds, @Min(1) Integer readSeconds,
                           @Min(1) Integer attemptSeconds, @Min(1) Integer callSeconds,
                           @Min(1) Integer healthSeconds) {
        public Timeouts {
            connectSeconds = connectSeconds == null ? 2 : connectSeconds;
            readSeconds = readSeconds == null ? 30 : readSeconds;
            attemptSeconds = attemptSeconds == null ? 5 : attemptSeconds;
            callSeconds = callSeconds == null ? 15 : callSeconds;
            healthSeconds = healthSeconds == null ? 3 : healthSeconds;
        }
    }

    /**
     * @param maxMinutes        the longest a link may live; a longer request is clamped to it
     * @param defaultMinutes    its validity when the maker does not say
     * @param password          whether a link may, or must, carry a password
     * @param maxFailedAttempts wrong passwords before the link locks
     * @param lockMinutes       how long it stays locked
     */
    public record ShareLinks(@Min(1) Long maxMinutes, @Min(1) Long defaultMinutes, PasswordPolicy password,
                             @Min(1) Integer maxFailedAttempts, @Min(1) Long lockMinutes) {

        /** Whether a share link may, or must, carry a password. */
        public enum PasswordPolicy { OPTIONAL, REQUIRED }

        public ShareLinks {
            maxMinutes = maxMinutes == null ? 1440L : maxMinutes;
            defaultMinutes = defaultMinutes == null ? 60L : defaultMinutes;
            password = password == null ? PasswordPolicy.OPTIONAL : password;
            maxFailedAttempts = maxFailedAttempts == null ? 5 : maxFailedAttempts;
            lockMinutes = lockMinutes == null ? 15L : lockMinutes;
        }

        public boolean passwordRequired() {
            return password == PasswordPolicy.REQUIRED;
        }
    }

    /**
     * @param adminPassword the first administrator's password, on the first start of an empty
     *                      database. Deliberately without a default: an installation that does not
     *                      set it gets no administrator and a loud line in the log, rather than one
     *                      with a password from the git history
     */
    public record Bootstrap(String adminPassword) {
        public Bootstrap {
            adminPassword = adminPassword == null ? "" : adminPassword;
        }

        /** Without the password, which a record would otherwise print. */
        @Override
        public String toString() {
            return "Bootstrap[adminPassword=" + (adminPassword.isEmpty() ? "" : "***") + "]";
        }
    }

    /** @param ldap the directory settings; {@code enabled} false means the provider stands aside */
    /**
     * @param ldap    the directory a person may sign in against
     * @param lockout how many wrong passwords lock a name, and for how long (2.7.4, issue 105)
     */
    public record Auth(@Valid Ldap ldap, @Valid Lockout lockout) {
        public Auth {
            ldap = ldap == null ? new Ldap(null) : ldap;
            lockout = lockout == null ? new Lockout(null, null) : lockout;
        }
    }

    /**
     * @param maxFailedAttempts wrong passwords in a row, for one username, before it is locked; 5
     * @param lockMinutes       how long it stays locked - the right password included; 15
     */
    public record Lockout(@Min(1) Integer maxFailedAttempts, @Min(1) Integer lockMinutes) {
        public Lockout {
            maxFailedAttempts = maxFailedAttempts == null ? 5 : maxFailedAttempts;
            lockMinutes = lockMinutes == null ? 15 : lockMinutes;
        }
    }

    public record Ldap(@Valid ActiveDirectory activedirectory) {
        public Ldap {
            activedirectory = activedirectory == null
                    ? new ActiveDirectory(null, null, null, null, null, null, null, null, null, null)
                    : activedirectory;
        }
    }

    /**
     * @param enabled           whether the directory provider takes part in authentication at all
     * @param verifyCertificate false trusts every certificate the directory presents - the whole
     *                          point of {@code ldaps://} given away, and logged as such
     */
    public record ActiveDirectory(Boolean enabled, String domain, String url,
                                  @Min(1) Integer connectTimeoutMs, @Min(1) Integer readTimeoutMs,
                                  String truststore, String truststorePassword, String truststoreType,
                                  Boolean verifyHostname, Boolean verifyCertificate) {
        public ActiveDirectory {
            enabled = enabled != null && enabled;
            domain = domain == null ? "" : domain;
            url = url == null ? "" : url;
            connectTimeoutMs = connectTimeoutMs == null ? 5000 : connectTimeoutMs;
            readTimeoutMs = readTimeoutMs == null ? 10000 : readTimeoutMs;
            truststore = truststore == null ? "" : truststore;
            truststorePassword = truststorePassword == null ? "" : truststorePassword;
            truststoreType = truststoreType == null || truststoreType.isBlank() ? "PKCS12" : truststoreType;
            verifyHostname = verifyHostname == null || verifyHostname;
            verifyCertificate = verifyCertificate == null || verifyCertificate;
        }

        /** Every setting but the truststore password, which a record would otherwise print. */
        @Override
        public String toString() {
            return "ActiveDirectory[enabled=" + enabled + ", domain=" + domain + ", url=" + url
                    + ", connectTimeoutMs=" + connectTimeoutMs + ", readTimeoutMs=" + readTimeoutMs
                    + ", truststore=" + truststore + ", truststorePassword=" + (truststorePassword.isEmpty() ? "" : "***")
                    + ", truststoreType=" + truststoreType + ", verifyHostname=" + verifyHostname
                    + ", verifyCertificate=" + verifyCertificate + "]";
        }
    }
}
