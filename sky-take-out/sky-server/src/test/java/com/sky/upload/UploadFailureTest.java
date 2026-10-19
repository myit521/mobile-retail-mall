package com.sky.upload;

import org.springframework.web.multipart.MultipartFile;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.sky.controller.admin.UploadController;
import com.sky.handler.GlobalExceptionHandler;
import com.sky.utils.AliOssUtil;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.InputStream;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UploadFailureTest {
    @Test
    void invalidFileMetadataNeverCallsOss() throws Exception {
        AliOssUtil oss = mock(AliOssUtil.class);
        UploadController controller = new UploadController();
        ReflectionTestUtils.setField(controller, "aliOssUtil", oss);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(multipart("/admin/common/upload"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("code").value("VALIDATION_ERROR"));
        mvc.perform(multipart("/admin/common/upload").file(new MockMultipartFile("file", "image.png", "image/png", new byte[0])))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("code").value("VALIDATION_ERROR"));
        for (String name : new String[]{null, "", "   ", "image", "image.", "image.gif"}) {
            MultipartFile file = mock(MultipartFile.class);
            when(file.getOriginalFilename()).thenReturn(name);
            assertThrows(IllegalArgumentException.class, () -> controller.upload(file));
        }
        verifyNoInteractions(oss);
    }

    @Test
    void allowedExtensionsPreserveGeneratedKeysAndUrl() throws Exception {
        AliOssUtil oss = mock(AliOssUtil.class);
        when(oss.upload(any(), anyString())).thenReturn("https://images.example.test/result");
        UploadController controller = new UploadController();
        ReflectionTestUtils.setField(controller, "aliOssUtil", oss);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (String suffix : new String[]{"JPG", "jpeg", "png"}) {
            mvc.perform(multipart("/admin/common/upload").file(new MockMultipartFile("file", "image." + suffix, "image/jpeg", new byte[]{1})))
                    .andExpect(status().isOk()).andExpect(jsonPath("data").value("https://images.example.test/result"));
            verify(oss).upload(any(), matches("[0-9]{4}/[0-9]{2}/[0-9a-f-]{36}\\." + suffix.toLowerCase()));
        }
    }

    @Test
    void rejectedObjectUploadReturnsFailureInsteadOfAnImageUrl() throws Exception {
        assertUploadFails(new OSSException("AccessDenied"));
    }

    @Test
    void disconnectedObjectUploadReturnsFailureInsteadOfAnImageUrl() throws Exception {
        assertUploadFails(new ClientException("connection failed"));
    }

    private void assertUploadFails(RuntimeException failure) throws Exception {
        OSS oss = mock(OSS.class);
        when(oss.putObject(anyString(), anyString(), any(InputStream.class))).thenThrow(failure);
        try (MockedConstruction<OSSClientBuilder> builders = builderReturning(oss)) {
            controller().perform(multipart("/admin/common/upload").file(image()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("code").value("BUSINESS_ERROR"))
                    .andExpect(jsonPath("message").value("文件上传失败"));
            verify(oss).shutdown();
        }
    }

    @Test
    void successfulUploadReturnsItsUrlAndClosesTheClient() throws Exception {
        OSS oss = mock(OSS.class);
        try (MockedConstruction<OSSClientBuilder> builders = builderReturning(oss)) {
            controller().perform(multipart("/admin/common/upload").file(image()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("code").value(1))
                    .andExpect(jsonPath("data").value(org.hamcrest.Matchers.startsWith("https://test-bucket.oss.example.test/")));
            verify(oss).putObject(eq("test-bucket"), anyString(), any(InputStream.class));
            verify(oss).shutdown();
        }
    }

    private MockedConstruction<OSSClientBuilder> builderReturning(OSS oss) {
        return mockConstruction(OSSClientBuilder.class, (builder, context) ->
                when(builder.build(anyString(), anyString(), anyString())).thenReturn(oss));
    }

    private MockMvc controller() {
        UploadController controller = new UploadController();
        ReflectionTestUtils.setField(controller, "aliOssUtil",
                new AliOssUtil("oss.example.test", "test-access", "test-secret", "test-bucket"));
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private MockMultipartFile image() {
        return new MockMultipartFile("file", "image.png", "image/png", new byte[]{1, 2, 3});
    }
}
