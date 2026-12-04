package com.sky.inventory.internal.application;

import com.sky.entity.OrderDetail;
import com.sky.entity.Product;
import com.sky.entity.StockCheckRecord;
import com.sky.dto.StockAdjustDTO;
import com.sky.dto.StockCheckRecordDTO;
import com.sky.exception.BaseException;
import com.sky.inventory.internal.persistence.InventoryProductMapper;
import com.sky.inventory.internal.persistence.StockCheckRecordMapper;
import com.sky.inventory.internal.persistence.StockLogMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StockServiceImplTest {


    @Test
    void rejectsInvalidSkuMovement() {
        var products = mock(InventoryProductMapper.class);
        var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
        var logs = mock(StockLogMapper.class);
        var service = new StockServiceImpl();
        ReflectionTestUtils.setField(service,"productMapper",products);
        ReflectionTestUtils.setField(service,"skuMapper",skus);
        ReflectionTestUtils.setField(service,"stockLogMapper",logs);
        var parent = Product.builder().id(7L).stock(10).build();
        var from = com.sky.entity.ProductSku.builder().id(11L).productId(7L).stock(10).build();
        var to = com.sky.entity.ProductSku.builder().id(12L).productId(7L).stock(0).build();
        when(products.selectProductForUpdate(7L)).thenReturn(parent);
        when(skus.selectByIdForUpdate(11L)).thenReturn(from); when(skus.selectByIdForUpdate(12L)).thenReturn(to);
        var dto = new com.sky.dto.StockTransferDTO(); dto.setProductId(7L); dto.setFromSkuId(11L); dto.setToSkuId(12L);
        for (Integer quantity : java.util.Arrays.asList(null,0,-1,11)) {
            dto.setQuantity(quantity); assertThrows(BaseException.class, () -> service.transferStock(dto));
        }
        dto.setQuantity(1); dto.setToSkuId(11L); assertThrows(BaseException.class, () -> service.transferStock(dto));
        dto.setToSkuId(12L); to.setProductId(8L); assertThrows(BaseException.class, () -> service.transferStock(dto));
        to.setProductId(7L); to.setStock(Integer.MAX_VALUE); assertThrows(BaseException.class, () -> service.transferStock(dto));
        when(skus.selectByProductIds(List.of(7L))).thenReturn(List.of(from,to));
        var adjust = new StockAdjustDTO(); adjust.setProductId(7L); adjust.setSkuId(11L); adjust.setQuantity(-11);
        assertThrows(BaseException.class, () -> service.adjustStock(adjust));
        adjust.setQuantity(1); parent.setStock(Integer.MAX_VALUE);
        assertThrows(BaseException.class, () -> service.adjustStock(adjust));
        verify(skus,never()).adjustIfAvailable(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(products,never()).refreshSkuTotal(org.mockito.ArgumentMatchers.any()); verifyNoInteractions(logs);
    }
    @Test
    void staleOrForeignSnapshotCannotDeduct() {
        var products = mock(InventoryProductMapper.class); var skus = skuFixture(8); var logs = mock(StockLogMapper.class);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(8).build());
        var service = new StockServiceImpl(); ReflectionTestUtils.setField(service,"productMapper",products);
        ReflectionTestUtils.setField(service,"skuMapper",skus); ReflectionTestUtils.setField(service,"stockLogMapper",logs);
        var detail = OrderDetail.builder().productId(7L).skuId(7L).number(1).amount(java.math.BigDecimal.TEN).specInfo("默认规格").build();
        assertThrows(BaseException.class, () -> service.deductStock(9L,List.of(detail)));
        detail.setAmount(java.math.BigDecimal.ONE); detail.setSpecInfo("forged");
        assertThrows(BaseException.class, () -> service.deductStock(9L,List.of(detail)));
        detail.setSpecInfo("默认规格"); detail.setSkuId(99L);
        assertThrows(BaseException.class, () -> service.deductStock(9L,List.of(detail)));
        verify(skus,never()).adjustIfAvailable(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()); verifyNoInteractions(logs);
    }

    private com.sky.inventory.internal.persistence.InventorySkuMapper skuFixture(int stock) {
        var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
        when(skus.selectByProductIds(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(com.sky.entity.ProductSku.builder()
                .id(7L).productId(7L).stock(stock).price(java.math.BigDecimal.ONE).label("默认规格").enabled(1).isDefault(1).build()));
        return skus;
    }

    @Test
    void deductionLogsLockedInventoryInsteadOfAnEarlierSnapshot() {
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        StockLogMapper logs = mock(StockLogMapper.class);
        var skus = skuFixture(15);
        when(products.selectProductById(7L)).thenReturn(Product.builder().id(7L).status(1).stock(10).build());
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(15).build());
        when(skus.adjustIfAvailable(7L, -3)).thenReturn(1);
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        ReflectionTestUtils.setField(service, "skuMapper", skus);

        service.deductStock(9L, List.of(OrderDetail.builder().productId(7L).skuId(7L).specInfo("默认规格").amount(java.math.BigDecimal.ONE).number(3).build()));

        verify(logs).insert(org.mockito.ArgumentMatchers.argThat(log ->
                log.getBeforeStock() == 15 && log.getAfterStock() == 12 && log.getChangeQuantity() == -3));
    }

    @Test
    void returnLogsLockedInventoryInsteadOfAnEarlierSnapshot() {
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        StockLogMapper logs = mock(StockLogMapper.class);
        var skus = skuFixture(15);
        when(products.releaseOnce(9L, "ORDER_CLOSED")).thenReturn(1);
        when(products.selectProductById(7L)).thenReturn(Product.builder().id(7L).status(1).stock(10).build());
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(15).build());
        when(skus.adjustIfAvailable(7L, 3)).thenReturn(1);
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        ReflectionTestUtils.setField(service, "skuMapper", skus);

        service.returnStock(9L, List.of(OrderDetail.builder().productId(7L).skuId(7L).specInfo("默认规格").amount(java.math.BigDecimal.ONE).number(3).build()));

        verify(logs).insert(org.mockito.ArgumentMatchers.argThat(log ->
                log.getBeforeStock() == 15 && log.getAfterStock() == 18 && log.getChangeQuantity() == 3));
    }

    @Test
    void adjustUsesLockedCurrentStockAndAtomicDelta() {
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        StockLogMapper logs = mock(StockLogMapper.class);
        var skus = skuFixture(8);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(8).build());
        when(skus.adjustIfAvailable(7L, -3)).thenReturn(1);
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        ReflectionTestUtils.setField(service, "skuMapper", skus);
        StockAdjustDTO dto = new StockAdjustDTO();
        dto.setProductId(7L);
        dto.setQuantity(-3);

        service.adjustStock(dto);

        verify(products).selectProductForUpdate(7L);
        verify(skus).adjustIfAvailable(7L, -3);
        verify(logs).insert(org.mockito.ArgumentMatchers.argThat(log ->
                log.getBeforeStock() == 8 && log.getAfterStock() == 5));
    }

    @Test
    void zeroAdjustmentKeepsExistingNoOpBehavior() {
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        StockLogMapper logs = mock(StockLogMapper.class);
        var skus = skuFixture(8);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(8).build());
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        ReflectionTestUtils.setField(service, "skuMapper", skus);
        StockAdjustDTO dto = new StockAdjustDTO();
        dto.setProductId(7L);
        dto.setQuantity(0);

        service.adjustStock(dto);

        verify(skus, never()).adjustIfAvailable(7L, 0);
        verify(logs).insert(org.mockito.ArgumentMatchers.argThat(log ->
                log.getBeforeStock() == 8 && log.getAfterStock() == 8));
    }

    @Test
    void duplicateConfirmationDoesNotChangeStock() {
        StockCheckRecordMapper records = mock(StockCheckRecordMapper.class);
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        when(records.selectById(9L)).thenReturn(StockCheckRecord.builder()
                .id(9L).productId(7L).skuId(7L).actualStock(4).diffQuantity(-2)
                .status(StockCheckRecord.STATUS_PENDING).build());
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "stockCheckRecordMapper", records);
        ReflectionTestUtils.setField(service, "productMapper", products);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(8).build());
        ReflectionTestUtils.setField(service, "skuMapper", skuFixture(8));

        assertThrows(BaseException.class, () -> service.confirmCheckRecord(9L));

        verify(records).confirmPending(9L);
        verify(products, never()).refreshSkuTotal(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void confirmationAppliesRecordedDifferenceToLockedCurrentStock() {
        StockCheckRecordMapper records = mock(StockCheckRecordMapper.class);
        InventoryProductMapper products = mock(InventoryProductMapper.class);
        StockLogMapper logs = mock(StockLogMapper.class);
        var skus = skuFixture(10);
        when(records.selectById(9L)).thenReturn(StockCheckRecord.builder()
                .id(9L).productId(7L).skuId(7L).actualStock(4).diffQuantity(-2)
                .status(StockCheckRecord.STATUS_PENDING).build());
        when(records.confirmPending(9L)).thenReturn(1);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).stock(10).build());
        when(skus.adjustIfAvailable(7L, -2)).thenReturn(1);
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "stockCheckRecordMapper", records);
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        ReflectionTestUtils.setField(service, "skuMapper", skus);

        service.confirmCheckRecord(9L);

        verify(skus).adjustIfAvailable(7L, -2);
        verify(logs).insert(org.mockito.ArgumentMatchers.argThat(log ->
                log.getBeforeStock() == 10 && log.getAfterStock() == 8 && log.getChangeQuantity() == -2));
    }

    @Test
    void negativePhysicalCountIsRejectedBeforePersistence() {
        StockServiceImpl service = new StockServiceImpl();
        StockCheckRecordDTO dto = new StockCheckRecordDTO();
        dto.setActualStock(-1);

        assertThrows(BaseException.class, () -> service.submitCheckRecord(dto));
    }

    @Test
    void unsuccessfulIncrementContributesNoAggregateOrReleaseLog() {
        long orderId = 98001L;
        long productId = 98002L;
        InventoryProductMapper productMapper = mock(InventoryProductMapper.class);
        StockLogMapper stockLogMapper = mock(StockLogMapper.class);
        when(productMapper.releaseOnce(orderId, "ORDER_CLOSED")).thenReturn(1);
        StockServiceImpl service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", productMapper);
        ReflectionTestUtils.setField(service, "stockLogMapper", stockLogMapper);
        ReflectionTestUtils.setField(service, "skuMapper", mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class));

        service.returnStock(orderId, List.of(OrderDetail.builder()
                .orderId(orderId)
                .productId(productId)
                .number(2)
                .build()));

        verify(productMapper).completeRelease(orderId, "ORDER_CLOSED", 0);
        verifyNoInteractions(stockLogMapper);
    }

    @Test
    void nullIdentityLegacyReturnCompletesWithZeroActualQuantity() {
        var products = mock(InventoryProductMapper.class);
        var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
        var logs = mock(StockLogMapper.class);
        var service = returnService(products, skus, logs);
        when(products.releaseOnce(9L, "ORDER_CLOSED")).thenReturn(1);
        org.assertj.core.api.Assertions.assertThatCode(() -> service.returnStock(9L,
                List.of(OrderDetail.builder().number(2).build()))).doesNotThrowAnyException();
        verify(products).completeRelease(9L, "ORDER_CLOSED", 0);
        verify(products, never()).selectProductForUpdate(org.mockito.ArgumentMatchers.any());
        verify(products, never()).refreshSkuTotal(org.mockito.ArgumentMatchers.any());
        verifyNoInteractions(skus, logs);
    }

    @Test
    void skippedLegacyRowsStillRequirePositiveQuantity() {
        for (Integer quantity : java.util.Arrays.asList(null, 0, -1)) {
            var products = mock(InventoryProductMapper.class);
            var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
            var logs = mock(StockLogMapper.class);
            var service = returnService(products, skus, logs);
            assertThrows(BaseException.class, () -> service.returnStock(9L,
                    List.of(OrderDetail.builder().number(quantity).build())));
            verifyNoInteractions(products, skus, logs);
        }
    }

    @Test
    void newDeductionStillRejectsMissingIdentity() {
        for (OrderDetail detail : List.of(OrderDetail.builder().number(1).build(),
                OrderDetail.builder().productId(7L).number(1).build(),
                OrderDetail.builder().skuId(7L).number(1).build())) {
            var products = mock(InventoryProductMapper.class);
            var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
            var logs = mock(StockLogMapper.class);
            assertThrows(BaseException.class, () -> returnService(products, skus, logs).deductStock(9L, List.of(detail)));
            verifyNoInteractions(products, skus, logs);
        }
    }

    @Test
    void explicitSkuReturnStillRejectsMissingProduct() {
        for (Long productId : java.util.Arrays.asList(null, 99L)) {
            var products = mock(InventoryProductMapper.class);
            var skus = mock(com.sky.inventory.internal.persistence.InventorySkuMapper.class);
            var logs = mock(StockLogMapper.class);
            var service = returnService(products, skus, logs);
            when(products.releaseOnce(9L, "ORDER_CLOSED")).thenReturn(1);
            assertThrows(BaseException.class, () -> service.returnStock(9L,
                    List.of(OrderDetail.builder().productId(productId).skuId(7L).number(1).build())));
            verify(products, never()).completeRelease(org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt());
            verify(products, never()).refreshSkuTotal(org.mockito.ArgumentMatchers.any());
            verify(skus, never()).adjustIfAvailable(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
            verifyNoInteractions(logs);
        }
    }

    private StockServiceImpl returnService(InventoryProductMapper products,
            com.sky.inventory.internal.persistence.InventorySkuMapper skus, StockLogMapper logs) {
        var service = new StockServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "skuMapper", skus);
        ReflectionTestUtils.setField(service, "stockLogMapper", logs);
        return service;
    }
}
