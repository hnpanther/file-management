package com.hnp.filemanagement.s3api;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

/**
 * A completion slower than its client's patience (issue 148): the client hears nothing for two
 * seconds and gives up; the work takes four; the server says every second that it is still at it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "filemanagement.s3-api.multipart.keep-alive-seconds=1")
class S3KeepAliveTest extends DatabaseSupport {

    private static final int KB = 1024;
    private static final String KEY = "slow.pdf";

    @LocalServerPort
    private int port;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @MockitoSpyBean
    private S3ObjectService objectService;

    private String bucket;
    private S3Client s3;

    @BeforeEach
    void setUp() {
        User owner = userRepository.save(TestData.user());
        long n = TestData.nextSequence();
        Folder folder = FolderFixture.category(folderRepository, owner, "Slow" + n,
                tagGroupRepository.save(TestData.tagGroup(owner, "sl" + n)));
        bucket = S3ObjectService.bucketName(folder.getName());
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("s3 slow " + n);
        request.setKind(ApiKeyKind.S3);
        request.setFolderGrants(List.of(folder.getId() + ":WRITE"));
        ApiKeyCreatedDTO created = apiKeyService.create(request, owner.getId());
        s3 = S3Client.builder()
                .endpointOverride(URI.create("http://localhost:" + port + S3Controller.MOUNT))
                .region(Region.US_EAST_1)
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(created.keyId(), created.credential())))
                .httpClientBuilder(Apache5HttpClient.builder().socketTimeout(Duration.ofSeconds(2)))
                .overrideConfiguration(o -> o.retryStrategy(r -> r.maxAttempts(1)))
                .build();
    }

    @AfterEach
    void close() {
        s3.close();
        reset(objectService);
    }

    @Test
    @DisplayName("a completion longer than the client waits is answered with its object, once")
    void slow() {
        String uploadId = s3.createMultipartUpload(r -> r.bucket(bucket).key(KEY)).uploadId();
        String tag = part(uploadId);
        slowly(null);

        CompleteMultipartUploadResponse answer = complete(uploadId, tag);

        assertThat(answer.key()).isEqualTo(KEY);
        assertThat(answer.eTag()).isEqualTo(s3.headObject(r -> r.bucket(bucket).key(KEY)).eTag());
        assertThat(s3.headObject(r -> r.bucket(bucket).key(KEY)).contentLength()).isEqualTo(300L * KB);
        assertThat(s3.listMultipartUploads(r -> r.bucket(bucket)).uploads()).isEmpty();
    }

    @Test
    @DisplayName("refused after the answer began: the client reads S3's error, not a success, and may complete it again")
    void slowAndRefused() {
        String uploadId = s3.createMultipartUpload(r -> r.bucket(bucket).key(KEY)).uploadId();
        String tag = part(uploadId);
        slowly(new InvalidDataException("not this one & <that>"));

        S3Exception refused = catchThrowableOfType(S3Exception.class, () -> complete(uploadId, tag));

        assertThat(refused).as("a success was answered").isNotNull();
        assertThat(refused.awsErrorDetails().errorCode()).isEqualTo("InvalidArgument");
        assertThat(refused.awsErrorDetails().errorMessage()).isEqualTo("not this one & <that>");
        reset(objectService);
        assertThat(complete(uploadId, tag).eTag()).isNotBlank();
    }

    @Test
    @DisplayName("refused at once: the status is the error's own, as before")
    void quickRefusal() {
        String uploadId = s3.createMultipartUpload(r -> r.bucket(bucket).key(KEY)).uploadId();
        part(uploadId);
        S3Exception refused = catchThrowableOfType(S3Exception.class, () -> complete(uploadId, "\"0123456789abcdef0123456789abcdef\""));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.awsErrorDetails().errorCode()).isEqualTo("InvalidPart");
    }

    private void slowly(RuntimeException refusal) {
        doAnswer(call -> {
            Thread.sleep(4_000);
            if (refusal != null) {
                throw refusal;
            }
            return call.callRealMethod();
        }).when(objectService).put(anyString(), anyString(), any(), any(), any(), any(), anyInt());
    }

    private String part(String uploadId) {
        return s3.uploadPart(r -> r.bucket(bucket).key(KEY).uploadId(uploadId).partNumber(1),
                RequestBody.fromBytes(S3MultipartTest.pdf(300 * KB, 1))).eTag();
    }

    private CompleteMultipartUploadResponse complete(String uploadId, String tag) {
        return s3.completeMultipartUpload(r -> r.bucket(bucket).key(KEY).uploadId(uploadId)
                .multipartUpload(m -> m.parts(CompletedPart.builder().partNumber(1).eTag(tag).build())));
    }
}
