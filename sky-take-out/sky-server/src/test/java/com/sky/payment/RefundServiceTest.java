package com.sky.payment;

import com.sky.entity.Orders;
import com.sky.payment.internal.refund.RefundService;
import com.sky.payment.internal.refund.RefundRequestMapper;
import com.sky.payment.internal.refund.RefundRequest;
import com.sky.utils.WeChatPayUtil;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class RefundServiceTest {
    @Test
    void timeoutRemainsRetryableAndDoesNotSkipNextRefund() throws Exception {
        RefundRequestMapper mapper = mock(RefundRequestMapper.class);
        WeChatPayUtil wechat = mock(WeChatPayUtil.class);
        var settlement = mock(com.sky.payment.internal.refund.RefundSettlementService.class);
        RefundService service = new RefundService(mapper, wechat, settlement);
        RefundRequest first = pending("R1", "order-1"), second = pending("R2", "order-2");
        when(mapper.due(any())).thenReturn(java.util.List.of(first, second), java.util.List.of(first));
        when(mapper.find("R1")).thenReturn(first); when(mapper.find("R2")).thenReturn(second);
        when(wechat.refund("order-1","R1",BigDecimal.ONE,BigDecimal.ONE))
                .thenThrow(new java.net.SocketTimeoutException("timeout"))
                .thenReturn("{\"out_refund_no\":\"R1\",\"out_trade_no\":\"order-1\",\"status\":\"PROCESSING\"}");
        when(wechat.refund("order-2","R2",BigDecimal.ONE,BigDecimal.ONE))
                .thenReturn("{\"out_refund_no\":\"R2\",\"out_trade_no\":\"order-2\",\"status\":\"PROCESSING\"}");
        service.retryUnfinished();
        verify(mapper,never()).markProcessing("R1"); verify(mapper).markProcessing("R2");
        verifyNoInteractions(settlement);
        service.retryUnfinished();
        verify(wechat,times(2)).refund("order-1","R1",BigDecimal.ONE,BigDecimal.ONE);
        verify(mapper).markProcessing("R1"); verifyNoInteractions(settlement);
    }

    private RefundRequest pending(String refund, String order) {
        RefundRequest row = new RefundRequest(); row.setOutRefundNo(refund); row.setOrderNumber(order);
        row.setAmount(BigDecimal.ONE); row.setStatus("PENDING"); return row;
    }

    @Test
    void refundIntentRequiresAnActiveOrderTransaction() {
        RefundRequestMapper mapper = mock(RefundRequestMapper.class);
        WeChatPayUtil wechat = mock(WeChatPayUtil.class);
        RefundService service = new RefundService(mapper, wechat, null);
        Orders order = Orders.builder().id(17L).number("order-17").amount(new BigDecimal("12.34")).build();

        assertThatThrownBy(() -> service.recordIntent(order))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(mapper, wechat);
    }

    @Test
    void recordsFixedRefundNumberAndDefersExternalCallUntilCommit() {
        RefundRequestMapper mapper = mock(RefundRequestMapper.class);
        WeChatPayUtil wechat = mock(WeChatPayUtil.class);
        RefundService service = new RefundService(mapper, wechat, null);
        Orders order = Orders.builder().id(17L).number("order-17").amount(new BigDecimal("12.34")).build();
        when(mapper.insert(17L, "order-17", "R17", new BigDecimal("12.34"))).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.recordIntent(order);
            verifyNoInteractions(wechat);
            assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    void repeatedLateCallbackReusesExistingRefundIntent() {
        RefundRequestMapper mapper = mock(RefundRequestMapper.class);
        RefundService service = new RefundService(mapper, mock(WeChatPayUtil.class), null);
        Orders order = Orders.builder().id(170L).number("order-170").amount(new BigDecimal("12.34")).build();
        RefundRequest existing = new RefundRequest();
        existing.setOrderId(170L);
        existing.setOrderNumber("order-170");
        existing.setAmount(new BigDecimal("12.34"));
        when(mapper.find("R170")).thenReturn(existing);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.recordIntent(order);
            verify(mapper, never()).insert(anyLong(), anyString(), anyString(), any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
