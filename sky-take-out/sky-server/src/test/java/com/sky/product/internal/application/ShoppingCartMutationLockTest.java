package com.sky.product.internal.application;

import com.sky.context.BaseContext;
import com.sky.dto.ShoppingCartDTO;
import com.sky.entity.OrderDetail;
import com.sky.entity.ShoppingCart;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ShoppingCartMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

class ShoppingCartMutationLockTest {
    private static final long USER_ID = 17L;

    @AfterEach
    void clearContext() {
        BaseContext.removeCurrentId();
    }

    @Test
    void addAndSubLockUserBeforeReadingCart() throws Exception {
        ShoppingCartMapper mapper = mock(ShoppingCartMapper.class);
        ShoppingCartServiceImpl service = service(mapper);
        BaseContext.setCurrentId(USER_ID);
        ShoppingCartDTO dto = new ShoppingCartDTO(); dto.setProductId(4L);

        service.add(dto);
        service.sub(dto);

        var catalog = (com.sky.product.api.SkuCatalog) ReflectionTestUtils.getField(service, "skuCatalog");
        InOrder order = inOrder(mapper, catalog);
        order.verify(mapper).lockUserForMutation(USER_ID);
        order.verify(catalog).resolveForPurchase(4L, null);
        order.verify(catalog).lockForPurchase(List.of(14L));
        order.verify(mapper).selectItemForUpdate(any(ShoppingCart.class));
        order.verify(mapper).insert(any(ShoppingCart.class));
        order.verify(mapper).lockUserForMutation(USER_ID);
        order.verify(catalog).resolveForPurchase(4L, null);
        order.verify(catalog).lockForPurchase(List.of(14L));
        order.verify(mapper).selectItemForUpdate(any(ShoppingCart.class));
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("add", ShoppingCartDTO.class).getAnnotation(Transactional.class));
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("sub", ShoppingCartDTO.class).getAnnotation(Transactional.class));
    }

    @Test
    void cleanAndRestoreLockUserBeforeMutation() throws Exception {
        ShoppingCartMapper mapper = mock(ShoppingCartMapper.class);
        ShoppingCartServiceImpl service = service(mapper);
        BaseContext.setCurrentId(USER_ID);

        service.clean();
        service.restore(List.of(OrderDetail.builder().productId(4L).number(1).build()));

        InOrder order = inOrder(mapper);
        order.verify(mapper).lockUserForMutation(USER_ID);
        order.verify(mapper).deleteByUserId(USER_ID);
        order.verify(mapper).lockUserForMutation(USER_ID);
        order.verify(mapper, org.mockito.Mockito.times(2)).selectItemForUpdate(any(ShoppingCart.class));
        order.verify(mapper).insert(any(ShoppingCart.class));
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("clean").getAnnotation(Transactional.class));
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("restore", List.class).getAnnotation(Transactional.class));
    }

    @Test
    void selectedRemovalLocksAndRequiresExactOwnedCount() throws Exception {
        ShoppingCartMapper mapper = mock(ShoppingCartMapper.class);
        ShoppingCartServiceImpl service = service(mapper);
        BaseContext.setCurrentId(42L);
        org.mockito.Mockito.when(mapper.deleteByUserAndIds(42L, List.of(101L))).thenReturn(1);
        service.removeById(101L);
        InOrder order = inOrder(mapper);
        order.verify(mapper).lockUserForMutation(42L);
        order.verify(mapper).deleteByUserAndIds(42L, List.of(101L));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.cleanSelected(List.of(101L,999L)))
                .isInstanceOf(com.sky.exception.BaseException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.removeById(null))
                .isInstanceOf(com.sky.exception.BaseException.class);
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("removeById", Long.class).getAnnotation(Transactional.class));
        assertNotNull(ShoppingCartServiceImpl.class.getMethod("cleanSelected", List.class).getAnnotation(Transactional.class));
    }


    @Test
    void reorderCannotSubstituteSku() {
        ShoppingCartMapper mapper = mock(ShoppingCartMapper.class);
        ShoppingCartServiceImpl service = service(mapper);
        BaseContext.setCurrentId(USER_ID);
        var catalog = mock(com.sky.product.api.SkuCatalog.class);
        ReflectionTestUtils.setField(service, "skuCatalog", catalog);
        var variant = com.sky.entity.ProductSku.builder().id(14L).productId(4L).label("red").price(java.math.BigDecimal.TEN).stock(10).enabled(1).isDefault(0).build();
        org.mockito.Mockito.when(catalog.resolveForPurchase(4L,14L)).thenReturn(variant);
        org.mockito.Mockito.when(catalog.resolveForPurchase(4L,15L)).thenThrow(new com.sky.exception.BaseException("disabled"));
        org.mockito.Mockito.when(catalog.resolveForPurchase(4L,null)).thenThrow(new com.sky.exception.BaseException("choose variant"));
        var valid = OrderDetail.builder().productId(4L).skuId(14L).number(2).build();
        for (OrderDetail invalid : List.of(OrderDetail.builder().productId(4L).skuId(15L).number(1).build(),
                OrderDetail.builder().productId(4L).number(1).build())) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.restore(List.of(valid,invalid)))
                    .isInstanceOf(com.sky.exception.BaseException.class);
        }
        org.mockito.Mockito.verify(mapper,org.mockito.Mockito.never()).insert(any());
        org.mockito.Mockito.verify(mapper,org.mockito.Mockito.never()).update(any());
        org.mockito.Mockito.when(catalog.lockForPurchase(List.of(14L))).thenReturn(java.util.Map.of(14L,variant));
        service.restore(List.of(valid));
        var saved = org.mockito.ArgumentCaptor.forClass(ShoppingCart.class);
        org.mockito.Mockito.verify(mapper).insert(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getSkuId()).isEqualTo(14L);
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getSpecInfo()).isEqualTo("red");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getAmount()).isEqualByComparingTo("10");
    }


    @Test
    void addCountsAllSameSkuRowsAndIgnoresForgedLabel() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var first = ShoppingCart.builder().id(101L).productId(4L).skuId(14L).number(6).build();
        var second = ShoppingCart.builder().id(102L).productId(4L).skuId(14L).number(4).build();
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of(first,second));
        var dto = new ShoppingCartDTO(); dto.setProductId(4L); dto.setSkuId(14L); dto.setSpecInfo("forged");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.add(dto)).isInstanceOf(com.sky.exception.BaseException.class);
        org.mockito.Mockito.verify(mapper,org.mockito.Mockito.never()).update(any());
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of()); service.add(dto);
        var saved = org.mockito.ArgumentCaptor.forClass(ShoppingCart.class); org.mockito.Mockito.verify(mapper).insert(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getSpecInfo()).isEqualTo("默认规格");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getSkuId()).isEqualTo(14L);
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getAmount()).isEqualByComparingTo("1");
    }

    @Test
    void explicitCartIdMutatesOnlySecondDuplicateRow() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var first = cartRow(101L, 1); var second = cartRow(102L, 2);
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of(first, second));
        var dto = cartRequest(102L);
        service.add(dto);
        org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(second.getNumber()).isEqualTo(3);
        org.mockito.Mockito.verify(mapper).update(second);
        org.mockito.Mockito.clearInvocations(mapper);
        second.setNumber(2);
        service.sub(dto);
        org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(second.getNumber()).isEqualTo(1);
        org.mockito.Mockito.verify(mapper).update(second);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).deleteById(any());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void explicitCartIdDeletesOnlyTargetAtOne() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var first = cartRow(101L, 1); var second = cartRow(102L, 1);
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of(first, second));
        service.sub(cartRequest(102L));
        org.mockito.Mockito.verify(mapper).deleteById(102L);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).deleteById(101L);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).update(any());
        org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(1);
    }

    @Test
    void explicitCartIdRejectsInvalidOrNonMatchingRowsWithoutWrites() {
        for (String scenario : List.of("zero", "negative", "absent", "foreign owner", "wrong product", "wrong SKU", "empty")) {
            for (boolean adding : List.of(true, false)) {
                var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
                var first = cartRow(101L, 1); var target = cartRow(102L, 2);
                if (scenario.equals("foreign owner")) target.setUserId(999L);
                if (scenario.equals("wrong product")) target.setProductId(5L);
                if (scenario.equals("wrong SKU")) target.setSkuId(15L);
                var candidates = List.of(first, target);
                org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenAnswer(call -> {
                    ShoppingCart key = call.getArgument(0);
                    org.assertj.core.api.Assertions.assertThat(key.getUserId()).isEqualTo(USER_ID);
                    org.assertj.core.api.Assertions.assertThat(key.getProductId()).isEqualTo(4L);
                    org.assertj.core.api.Assertions.assertThat(key.getSkuId()).isEqualTo(14L);
                    if (scenario.equals("empty")) return List.of();
                    return candidates.stream().filter(row -> key.getUserId().equals(row.getUserId())
                            && key.getProductId().equals(row.getProductId()) && key.getSkuId().equals(row.getSkuId()))
                            .collect(java.util.stream.Collectors.toList());
                });
                long id = scenario.equals("zero") ? 0L : scenario.equals("negative") ? -1L : scenario.equals("absent") ? 999L : 102L;
                var dto = cartRequest(id);
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> { if (adding) service.add(dto); else service.sub(dto); })
                        .as(scenario + " adding=" + adding).isInstanceOf(com.sky.exception.BaseException.class);
                org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).insert(any());
                org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).update(any());
                org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).deleteById(any());
                org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(1);
                org.assertj.core.api.Assertions.assertThat(target.getNumber()).isEqualTo(2);
            }
        }
    }

    @Test
    void explicitCartIdStillCountsAllSameSkuRows() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var catalog = (com.sky.product.api.SkuCatalog) ReflectionTestUtils.getField(service, "skuCatalog");
        var sku = catalog.resolveForPurchase(4L, 14L); sku.setStock(3);
        var first = cartRow(101L, 1); var second = cartRow(102L, 2);
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of(first, second));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.add(cartRequest(102L)))
                .isInstanceOf(com.sky.exception.BaseException.class);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).update(any());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).insert(any());
    }

    @Test
    void omittedCartIdRetainsSkuLevelMutation() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var first = cartRow(101L, 1); var second = cartRow(102L, 2);
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenReturn(List.of(first, second));
        service.add(cartRequest(null));
        org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(second.getNumber()).isEqualTo(2);
        service.sub(cartRequest(null));
        org.assertj.core.api.Assertions.assertThat(first.getNumber()).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(second.getNumber()).isEqualTo(2);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.times(2)).update(first);
    }

    @Test
    void explicitLegacyNullSkuCartRowMatchesDefaultOnly() {
        var mapper = mock(ShoppingCartMapper.class); var service = service(mapper); BaseContext.setCurrentId(USER_ID);
        var legacy = cartRow(102L, 2); legacy.setSkuId(null);
        var catalog = (com.sky.product.api.SkuCatalog) ReflectionTestUtils.getField(service, "skuCatalog");
        var variant = com.sky.entity.ProductSku.builder().id(15L).productId(4L).stock(10).label("variant")
                .price(java.math.BigDecimal.ONE).enabled(1).isDefault(0).build();
        org.mockito.Mockito.when(catalog.resolveForPurchase(4L, 15L)).thenReturn(variant);
        org.mockito.Mockito.when(catalog.lockForPurchase(List.of(15L))).thenReturn(java.util.Map.of(15L, variant));
        org.mockito.Mockito.when(mapper.selectItemForUpdate(any())).thenAnswer(call -> {
            ShoppingCart key = call.getArgument(0);
            return key.getSkuId().equals(14L) ? List.of(legacy) : List.of();
        });
        var dto = cartRequest(102L); dto.setSkuId(null);
        service.add(dto);
        org.assertj.core.api.Assertions.assertThat(legacy.getNumber()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(legacy.getSkuId()).isEqualTo(14L);
        legacy.setSkuId(null);
        service.sub(dto);
        org.assertj.core.api.Assertions.assertThat(legacy.getNumber()).isEqualTo(2);
        org.mockito.Mockito.clearInvocations(mapper);
        dto.setSkuId(15L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.add(dto)).isInstanceOf(com.sky.exception.BaseException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.sub(dto)).isInstanceOf(com.sky.exception.BaseException.class);
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).insert(any());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).update(any());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.never()).deleteById(any());
    }

    private ShoppingCart cartRow(long id, int number) {
        return ShoppingCart.builder().id(id).userId(USER_ID).productId(4L).skuId(14L).number(number).build();
    }

    private ShoppingCartDTO cartRequest(Long cartId) {
        var dto = new ShoppingCartDTO(); dto.setProductId(4L); dto.setSkuId(14L); dto.setCartId(cartId); return dto;
    }

    private ShoppingCartServiceImpl service(ShoppingCartMapper mapper) {
        ShoppingCartServiceImpl service = new ShoppingCartServiceImpl();
        ReflectionTestUtils.setField(service, "shoppingCartMapper", mapper);
        ReflectionTestUtils.setField(service, "productMapper", mock(ProductMapper.class));
        var sku = com.sky.entity.ProductSku.builder().id(14L).productId(4L).label("默认规格").price(java.math.BigDecimal.ONE).stock(10).enabled(1).isDefault(1).build();
        var catalog = mock(com.sky.product.api.SkuCatalog.class);
        org.mockito.Mockito.when(catalog.resolveForPurchase(org.mockito.ArgumentMatchers.eq(4L), org.mockito.ArgumentMatchers.any())).thenReturn(sku);
        org.mockito.Mockito.when(catalog.lockForPurchase(org.mockito.ArgumentMatchers.anyList())).thenReturn(java.util.Map.of(14L, sku));
        ReflectionTestUtils.setField(service, "skuCatalog", catalog);
        var products = mock(ProductMapper.class);
        org.mockito.Mockito.when(products.selectById(4L)).thenReturn(new com.sky.vo.ProductVO());
        ReflectionTestUtils.setField(service, "productMapper", products);
        return service;
    }
}
