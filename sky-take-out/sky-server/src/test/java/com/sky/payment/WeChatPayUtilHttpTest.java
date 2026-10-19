package com.sky.payment;

import com.sky.utils.WeChatPayHttpException;
import com.sky.utils.WeChatPayUtil;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WeChatPayUtilHttpTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"0", "-0.01", "0.001", "21474836.48", "42949673.96"})
    void invalidPayAndRefundFailBeforeCredentialsOrNetwork(String value) {
        java.math.BigDecimal amount = value == null ? null : new java.math.BigDecimal(value);
        WeChatPayUtil util = new WeChatPayUtil();
        assertThatThrownBy(() -> util.pay("order", amount, "description", "openid"))
                .isInstanceOf(com.sky.exception.OrderBusinessException.class);
        assertThatThrownBy(() -> util.refund("order", "refund", amount, java.math.BigDecimal.ONE))
                .isInstanceOf(com.sky.exception.OrderBusinessException.class);
        assertThatThrownBy(() -> util.refund("order", "refund", java.math.BigDecimal.ONE, amount))
                .isInstanceOf(com.sky.exception.OrderBusinessException.class);
    }

    @Test
    void refundCannotExceedTotalBeforeCredentialsOrNetwork() {
        assertThatThrownBy(() -> new WeChatPayUtil().refund("order", "refund", new java.math.BigDecimal("1.01"), java.math.BigDecimal.ONE))
                .isInstanceOf(com.sky.exception.OrderBusinessException.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"0.01,1", "21474836.47,2147483647"})
    void validPayAndRefundSerializeExactCents(String value, int expected) throws Exception {
        try (var boundary = new WeChatTimeoutTest.HttpBoundary(directory)) {
            org.mockito.Mockito.when(boundary.client.execute(org.mockito.ArgumentMatchers.any(org.apache.http.client.methods.HttpUriRequest.class)))
                    .thenReturn(boundary.response);
            org.mockito.Mockito.when(boundary.response.getEntity()).thenReturn(new org.apache.http.entity.StringEntity("{}"));
            org.mockito.Mockito.when(boundary.response.getStatusLine()).thenReturn(new org.apache.http.message.BasicStatusLine(org.apache.http.HttpVersion.HTTP_1_1,200,"OK"));
            java.math.BigDecimal amount = new java.math.BigDecimal(value);
            boundary.util.pay("order",amount,"description","openid");
            boundary.util.refund("order","refund",amount,amount);
            var requests = org.mockito.ArgumentCaptor.forClass(org.apache.http.client.methods.HttpUriRequest.class);
            org.mockito.Mockito.verify(boundary.client, org.mockito.Mockito.times(2)).execute(requests.capture());
            for (var request : requests.getAllValues()) {
                var payload = com.alibaba.fastjson.JSON.parseObject(org.apache.http.util.EntityUtils.toString(((org.apache.http.client.methods.HttpPost)request).getEntity()));
                org.assertj.core.api.Assertions.assertThat(payload.getJSONObject("amount").getInteger("total")).isEqualTo(expected);
                if (payload.containsKey("out_refund_no")) org.assertj.core.api.Assertions.assertThat(payload.getJSONObject("amount").getInteger("refund")).isEqualTo(expected);
            }
        }
    }

    @Test
    void nonSuccessHttpStatusCannotBeUsedAsRefundSuccess() {
        assertThatThrownBy(() -> WeChatPayUtil.requireSuccess(400, "{\"code\":\"INVALID_REQUEST\"}"))
                .isInstanceOf(WeChatPayHttpException.class);
    }
}
