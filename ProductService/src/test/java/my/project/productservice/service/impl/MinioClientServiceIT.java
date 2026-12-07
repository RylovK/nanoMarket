package my.project.productservice.service.impl;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import my.project.productservice.ComposeImages;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Uploads to a real MinIO (the image from docker-compose.yml): checks the client calls against the server API,
 * which a mock cannot do. No Spring context: the service is created directly.
 */
class MinioClientServiceIT {

    private static final MinIOContainer MINIO = new MinIOContainer(
            DockerImageName.parse(ComposeImages.image("minio")).asCompatibleSubstituteFor("minio/minio"));

    private static MinioClient verifier;

    private MinioClientService service;

    @BeforeAll
    static void startMinio() {
        MINIO.start();
        verifier = MinioClient.builder()
                .endpoint(MINIO.getS3URL())
                .credentials(MINIO.getUserName(), MINIO.getPassword())
                .build();
    }

    @AfterAll
    static void stopMinio() {
        MINIO.stop();
    }

    @BeforeEach
    void createService() {
        service = new MinioClientService();
        ReflectionTestUtils.setField(service, "endpoint", MINIO.getS3URL());
        ReflectionTestUtils.setField(service, "accessKey", MINIO.getUserName());
        ReflectionTestUtils.setField(service, "secretKey", MINIO.getPassword());
        service.init();
    }

    @Test
    void createsBucketAndStoresFileWithContentType() throws Exception {
        byte[] content = "fake png".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "phone.png", MediaType.IMAGE_PNG_VALUE, content);

        String url = service.uploadFile(file, "upload-test");

        assertThat(url).startsWith(MINIO.getS3URL() + "/upload-test/").endsWith("-phone.png");
        String object = url.substring(url.lastIndexOf('/') + 1);
        assertThat(verifier.bucketExists(BucketExistsArgs.builder().bucket("upload-test").build())).isTrue();

        StatObjectResponse stat = verifier.statObject(
                StatObjectArgs.builder().bucket("upload-test").object(object).build());
        assertThat(stat.contentType()).isEqualTo(MediaType.IMAGE_PNG_VALUE);
        try (GetObjectResponse stored = verifier.getObject(
                GetObjectArgs.builder().bucket("upload-test").object(object).build())) {
            assertThat(stored.readAllBytes()).isEqualTo(content);
        }
    }

    @Test
    void reusesExistingBucketAndGivesEachUploadUniqueName() {
        MockMultipartFile file = new MockMultipartFile("file", "logo.png", MediaType.IMAGE_PNG_VALUE, new byte[]{1, 2, 3});

        String first = service.uploadFile(file, "reuse-test");
        String second = service.uploadFile(file, "reuse-test");

        assertThat(first).isNotEqualTo(second);
    }
}
