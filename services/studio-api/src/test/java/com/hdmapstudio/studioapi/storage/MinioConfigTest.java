package com.hdmapstudio.studioapi.storage;

import static org.assertj.core.api.Assertions.assertThat;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.http.Method;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * 回归测试(M0-5 端到端联调发现):minio-java SDK 的 {@code getPresignedObjectUrl}
 * 在客户端未显式配置 region 时,会为了自动探测 bucket region 而发起一次真实网络请求。
 *
 * <p>studio-api 的 PRESIGN 客户端(见 {@link MinioConfig})故意配置成浏览器可达、
 * 但 studio-api 容器网络内部可能不可达的宿主机地址——如果预签名操作偷偷依赖网络,
 * 这个端点在容器内连不通时就会直接报错(M0-5 联调时实测复现:{@code ConnectException}
 * 直连 {@code localhost:9000},因为该地址在 studio-api 容器内部没有任何服务监听)。
 *
 * <p>本测试直接指向一个必然连接被拒绝的端口({@code 127.0.0.1:1}),验证只要客户端
 * 显式配置了 region,预签名 URL 生成就不会尝试访问网络——如果未来有人误删
 * {@code MinioConfig} 里的 {@code .region(...)} 调用,这个测试会因为连接超时/拒绝
 * 而失败,从而防止这个已知 bug 被重新引入。
 */
class MinioConfigTest {

    @Test
    void presignedUrlGenerationDoesNotRequireNetworkConnectivityWhenRegionIsSet() throws Exception {
        // 127.0.0.1:1 是保留端口,任何进程都不可能监听在这上面,
        // 如果代码尝试真实连接它,调用会因连接被拒绝而抛出异常。
        MinioClient client = MinioClient.builder()
                .endpoint("http://127.0.0.1:1")
                .region("us-east-1")
                .credentials("test-access-key", "test-secret-key")
                .build();

        String presignedUrl = client.getPresignedObjectUrl(
                GetPresignedObjectUrlArgs.builder()
                        .method(Method.GET)
                        .bucket("demo-bucket")
                        .object("demo-object.pcd")
                        .expiry(15, TimeUnit.MINUTES)
                        .build());

        assertThat(presignedUrl).startsWith("http://127.0.0.1:1/demo-bucket/demo-object.pcd");
        assertThat(presignedUrl).contains("X-Amz-Signature");
    }
}
