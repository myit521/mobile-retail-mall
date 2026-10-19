package com.sky.payment;

import com.sky.properties.WeChatProperties;
import com.sky.utils.WeChatPayUtil;
import com.wechat.pay.contrib.apache.httpclient.WechatPayHttpClientBuilder;
import com.wechat.pay.contrib.apache.httpclient.util.PemUtil;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.impl.client.CloseableHttpClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.Path;
import java.nio.file.Files;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WeChatTimeoutTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void allRequestsHaveFiniteTimeoutsAndReleaseResources(boolean post) throws Exception {
        try (HttpBoundary boundary = new HttpBoundary(directory)) {
            when(boundary.client.execute(any(HttpUriRequest.class))).thenReturn(boundary.response);
            when(boundary.response.getEntity()).thenReturn(new org.apache.http.entity.StringEntity("{}"));
            when(boundary.response.getStatusLine()).thenReturn(new org.apache.http.message.BasicStatusLine(org.apache.http.HttpVersion.HTTP_1_1, 200, "OK"));
            if (post) boundary.util.closeTrade("order-1"); else boundary.util.queryTrade("order-1");
            var config = org.mockito.ArgumentCaptor.forClass(RequestConfig.class);
            verify(boundary.builder).setDefaultRequestConfig(config.capture());
            assertThat(config.getValue().getConnectTimeout()).isEqualTo(5000);
            assertThat(config.getValue().getConnectionRequestTimeout()).isEqualTo(5000);
            assertThat(config.getValue().getSocketTimeout()).isEqualTo(10000);
            verify(boundary.client).close(); verify(boundary.response).close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void executeTimeoutClosesClient(boolean post) throws Exception {
        try (HttpBoundary boundary = new HttpBoundary(directory)) {
            when(boundary.client.execute(any(HttpUriRequest.class))).thenThrow(new SocketTimeoutException("execute timeout"));
            assertThatThrownBy(() -> { if(post) boundary.util.closeTrade("order-1"); else boundary.util.queryTrade("order-1"); })
                    .isInstanceOf(SocketTimeoutException.class);
            verify(boundary.client).close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void responseTimeoutClosesBothResources(boolean post) throws Exception {
        try (HttpBoundary boundary = new HttpBoundary(directory)) {
            when(boundary.client.execute(any(HttpUriRequest.class))).thenReturn(boundary.response);
            var entity = mock(org.apache.http.HttpEntity.class);
            when(entity.getContent()).thenThrow(new SocketTimeoutException("body timeout"));
            when(boundary.response.getEntity()).thenReturn(entity);
            assertThatThrownBy(() -> { if(post) boundary.util.closeTrade("order-1"); else boundary.util.queryTrade("order-1"); })
                    .isInstanceOf(SocketTimeoutException.class);
            verify(boundary.client).close(); verify(boundary.response).close();
        }
    }

    @Test
    void scheduledWorkCanProceedWhileProviderTaskWaits() throws Exception {
        var properties = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        new ApplicationContextRunner().withInitializer(context -> properties.forEach(source -> context.getEnvironment().getPropertySources().addLast(source)))
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(Scheduling.class).run(context -> {
                    ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
                    CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), other = new CountDownLatch(1);
                    try {
                        scheduler.execute(() -> { started.countDown(); try { release.await(5,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); } });
                        assertThat(started.await(2,TimeUnit.SECONDS)).isTrue();
                        scheduler.execute(other::countDown);
                        assertThat(other.await(2,TimeUnit.SECONDS)).isTrue();
                        assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(4);
                    } finally { release.countDown(); }
                });
    }

    @org.springframework.context.annotation.Configuration
    @EnableScheduling
    static class Scheduling { }

    static class HttpBoundary implements AutoCloseable {
        final WeChatPayUtil util = new WeChatPayUtil();
        final CloseableHttpClient client = mock(CloseableHttpClient.class);
        final CloseableHttpResponse response = mock(CloseableHttpResponse.class);
        final WechatPayHttpClientBuilder builder = mock(WechatPayHttpClientBuilder.class, RETURNS_SELF);
        final MockedStatic<PemUtil> pem = mockStatic(PemUtil.class);
        final MockedStatic<WechatPayHttpClientBuilder> factory = mockStatic(WechatPayHttpClientBuilder.class);
        HttpBoundary(Path directory) throws Exception {
            Path key = Files.createTempFile(directory,"key", ".pem");
            WeChatProperties props = new WeChatProperties();
            props.setPrivateKeyFilePath(key.toString()); props.setWeChatPayCertFilePath(key.toString());
            props.setMchid("merchant"); props.setMchSerialNo("serial"); props.setAppid("appid");
            ReflectionTestUtils.setField(util,"weChatProperties",props);
            pem.when(() -> PemUtil.loadPrivateKey(any(java.io.InputStream.class))).thenReturn(mock(java.security.PrivateKey.class));
            pem.when(() -> PemUtil.loadCertificate(any(java.io.InputStream.class))).thenReturn(mock(java.security.cert.X509Certificate.class));
            factory.when(WechatPayHttpClientBuilder::create).thenReturn(builder);
            when(builder.build()).thenReturn(client);
        }
        public void close() { factory.close(); pem.close(); }
    }
}
