package com.hdmapstudio.studioapi.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hdmapstudio.studioapi.common.ApiException;
import com.hdmapstudio.studioapi.contracts.PointCloudManifest;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import java.io.ByteArrayInputStream;
import org.junit.jupiter.api.Test;

class ManifestServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final MinioClient minio = mock(MinioClient.class);
    private final ManifestService service = new ManifestService(minio, "bucket", objectMapper);

    @Test
    void readManifest_returnsDeserializedManifest() throws Exception {
        // manifest.json 最小合法形状:boudingBox 6 元素
        String json = """
            {"boundingBox":[-1,-2,0,1,2,5],"potree":{"metadataUri":"s3://b/m.json"}}
            """;
        when(minio.getObject(any(GetObjectArgs.class)))
                // 修正 brief 疏漏:GetObjectResponse 第4参数是 String(object name),
                // brief 误写为 int 0,无法通过编译,改为合法的 object key。
                .thenReturn(new GetObjectResponse(
                        null, null, null, "manifest.json",
                        new ByteArrayInputStream(json.getBytes())));

        PointCloudManifest m = service.readManifest("s3://bucket/manifest.json");

        assertThat(m.getBoundingBox()).hasSize(6);
        // 不预签名:metadataUri 原样
        assertThat(m.getPotree().getMetadataUri()).isEqualTo("s3://b/m.json");
    }

    @Test
    void readManifest_mapsMinioErrorToInternalError() throws Exception {
        // MinIO 不可达/对象缺失 → ApiException(INTERNAL_ERROR),不穿透
        // 修正 brief 疏漏:getObject 声明的 checked 异常是其子类(ErrorResponseException 等)
        // 与 IOException,Mockito 不允许 stub 未声明的 MinioException 父类,改用 IOException
        // (MinIO 不可达场景的典型异常,且被 ManifestService 的 catch IOException 分支捕获)。
        when(minio.getObject(any(GetObjectArgs.class)))
                .thenThrow(new java.io.IOException("connection refused"));

        assertThatThrownBy(() -> service.readManifest("s3://bucket/manifest.json"))
                .isInstanceOf(ApiException.class);
    }
}
