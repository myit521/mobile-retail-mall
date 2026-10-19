package com.sky.order;

import com.sky.context.BaseContext;
import com.sky.dto.OrdersSubmitDTO;
import com.sky.entity.OrderDetail;
import com.sky.entity.Orders;
import com.sky.entity.Product;
import com.sky.entity.ShoppingCart;
import com.sky.exception.OrderBusinessException;
import com.sky.inventory.api.InventoryService;
import com.sky.order.internal.application.OrderServiceImpl;
import com.sky.order.internal.messaging.OrderEventPublisher;
import com.sky.order.internal.persistence.OrderDetailMapper;
import com.sky.order.internal.persistence.OrderMapper;
import com.sky.order.internal.support.OrderNumberGenerator;
import com.sky.product.api.ShoppingCartService;
import com.sky.product.internal.persistence.ProductMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class OrderSubmissionTest {
    private final OrderMapper orders = mock(OrderMapper.class);
    private final OrderDetailMapper details = mock(OrderDetailMapper.class);
    private final ShoppingCartService cart = mock(ShoppingCartService.class);
    private final ProductMapper products = mock(ProductMapper.class);
    private final InventoryService inventory = mock(InventoryService.class);
    private final OrderEventPublisher events = mock(OrderEventPublisher.class);
    private final OrderNumberGenerator numbers = mock(OrderNumberGenerator.class);

    @AfterEach
    void clearUser() {
        BaseContext.clear();
    }

    @Test
    void oversizedPreviewAndSubmitRejectBeforePersistence() {
        BaseContext.setCurrentId(42L);
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, 1)));
        Product expensive = product(5); expensive.setPrice(new BigDecimal("21474836.48"));
        when(products.selectByIds(anyList())).thenReturn(List.of(expensive));
        var service = service();
        assertThatThrownBy(() -> service.preview(preview(List.of(101L)))).isInstanceOf(OrderBusinessException.class);
        var request = selected(List.of(101L)); request.setAmount(expensive.getPrice());
        assertThatThrownBy(() -> service.submit(request)).isInstanceOf(OrderBusinessException.class);
        assertNoWrites();
    }

    @Test
    void exactMinorUnitMaximumSucceeds() {
        BaseContext.setCurrentId(42L);
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, 1)));
        Product expensive = product(5); expensive.setPrice(new BigDecimal("21474836.47"));
        when(products.selectByIds(anyList())).thenReturn(List.of(expensive));
        when(numbers.nextOrderNumber()).thenReturn("max-cents");
        doAnswer(call -> { call.<Orders>getArgument(0).setId(99L); return 1; }).when(orders).insert(any());
        var service = service();
        assertThat(service.preview(preview(List.of(101L))).getAmount()).isEqualByComparingTo(expensive.getPrice());
        var request = selected(List.of(101L)); request.setAmount(expensive.getPrice());
        assertThat(service.submit(request).getOrderAmount()).isEqualByComparingTo(expensive.getPrice());
        verify(orders).insert(any());
    }

    @Test
    void previewAndSubmitRejectOrderAmountOverflowBeforePersistence() {
        BaseContext.setCurrentId(42L);
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, 2)));
        Product expensive = product(5); expensive.setPrice(new BigDecimal("60000000.00"));
        when(products.selectByIds(anyList())).thenReturn(List.of(expensive));
        assertRejected(service()); assertNoWrites();
    }

    @Test
    void usesCurrentProductPriceForOrderAndDetails() {
        BaseContext.setCurrentId(42L);
        ShoppingCart item = ShoppingCart.builder().productId(7L).number(2)
                .amount(new BigDecimal("1.00")).build();
        when(cart.list()).thenReturn(List.of(item));
        when(products.selectByIds(anyList())).thenReturn(List.of(Product.builder().id(7L)
                .status(1).stock(5).price(new BigDecimal("12.50")).build()));
        when(numbers.nextOrderNumber()).thenReturn("order-1");
        doAnswer(invocation -> {
            invocation.<Orders>getArgument(0).setId(99L);
            return 1;
        }).when(orders).insert(any(Orders.class));

        OrdersSubmitDTO request = new OrdersSubmitDTO();
        request.setAmount(new BigDecimal("25.00"));
        request.setPayMethod(1);
        OrderServiceImpl service = service();

        assertThat(service.submit(request).getOrderAmount()).isEqualByComparingTo("25.00");
        var order = org.mockito.ArgumentCaptor.forClass(Orders.class);
        verify(orders).insert(order.capture());
        assertThat(order.getValue().getAmount()).isEqualByComparingTo("25.00");
        assertThat(order.getValue().getStatus()).isEqualTo(Orders.PENDING_PAYMENT);
        assertThat(order.getValue().getPayStatus()).isEqualTo(Orders.UN_PAID);
        verify(cart).clean();
        verify(cart, never()).listSelected(anyList());
        @SuppressWarnings("unchecked")
        var orderDetails = org.mockito.ArgumentCaptor.forClass((Class<List<OrderDetail>>) (Class<?>) List.class);
        verify(details).insertBatch(orderDetails.capture());
        assertThat(orderDetails.getValue().get(0).getAmount()).isEqualByComparingTo("12.50");
    }

    @Test
    void rejectsClientAmountThatDiffersFromCurrentProductPrices() {
        BaseContext.setCurrentId(42L);
        when(cart.list()).thenReturn(List.of(ShoppingCart.builder().productId(7L)
                .number(2).amount(new BigDecimal("1.00")).build()));
        when(products.selectByIds(anyList())).thenReturn(List.of(Product.builder().id(7L)
                .status(1).stock(5).price(new BigDecimal("12.50")).build()));
        OrdersSubmitDTO request = new OrdersSubmitDTO();
        request.setAmount(new BigDecimal("0.01"));

        assertThatThrownBy(() -> service().submit(request))
                .isInstanceOf(OrderBusinessException.class);
        verify(orders, never()).insert(any(Orders.class));
    }

    @Test
    void locksUserBeforeReadingCartSoConcurrentSubmissionsCannotReuseItems() {
        BaseContext.setCurrentId(42L);
        when(cart.list()).thenReturn(List.of());
        OrdersSubmitDTO request = new OrdersSubmitDTO();

        assertThatThrownBy(() -> service().submit(request))
                .isInstanceOf(OrderBusinessException.class);

        var order = inOrder(orders, cart);
        order.verify(orders).lockUserForSubmit(42L);
        order.verify(cart).list();
        verify(orders, never()).insert(any(Orders.class));
    }

    @Test
    void selectedSubmitLocksBeforeReadingAndOnlyCleansSelection() {
        BaseContext.setCurrentId(42L);
        when(cart.listSelected(List.of(101L))).thenReturn(List.of(row(101L, 2)));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(5)));
        when(numbers.nextOrderNumber()).thenReturn("selected-1");
        doAnswer(call -> { call.<Orders>getArgument(0).setId(99L); return 1; }).when(orders).insert(any());
        assertThat(service().submit(selected(List.of(101L))).getOrderAmount()).isEqualByComparingTo("25.00");
        @SuppressWarnings("unchecked")
        var selectedDetails = org.mockito.ArgumentCaptor.forClass((Class<List<OrderDetail>>) (Class<?>) List.class);
        verify(details).insertBatch(selectedDetails.capture());
        assertThat(selectedDetails.getValue()).hasSize(1);
        assertThat(selectedDetails.getValue().get(0).getName()).isEqualTo("current-name");
        assertThat(selectedDetails.getValue().get(0).getImage()).isEqualTo("current-image");
        var calls = inOrder(orders, cart);
        calls.verify(orders).lockUserForSubmit(42L);
        calls.verify(cart).listSelected(List.of(101L));
        calls.verify(cart).cleanSelected(List.of(101L));
        verify(cart, never()).clean();
    }

    @Test
    void previewReturnsCurrentMetadataWithoutWrites() {
        BaseContext.setCurrentId(42L);
        when(cart.listSelected(List.of(101L))).thenReturn(List.of(row(101L, 2)));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(5)));
        var result = service().preview(preview(List.of(101L)));
        assertThat(result.getAmount()).isEqualByComparingTo("25.00");
        assertThat(result.getTotalCount()).isEqualTo(2L);
        assertThat(result.getItems().get(0).getAmount()).isEqualByComparingTo("12.50");
        assertThat(result.getItems().get(0).getName()).isEqualTo("current-name");
        assertThat(result.getItems().get(0).getCurrentStock()).isEqualTo(5);
        verifyNoInteractions(orders, details, inventory, events);
        verify(cart, never()).clean();
        verify(cart, never()).cleanSelected(anyList());
    }

    @Test
    void invalidSelectionNeverFallsBackToLegacyCart() {
        BaseContext.setCurrentId(42L);
        List<List<Long>> invalid = java.util.Arrays.asList(null, List.of(), java.util.Arrays.asList((Long) null),
                List.of(0L), List.of(-1L), List.of(101L, 101L));
        for (List<Long> ids : invalid) {
            assertThatThrownBy(() -> service().preview(preview(ids))).isInstanceOf(com.sky.exception.BaseException.class);
            if (ids != null) assertThatThrownBy(() -> service().submit(selected(ids)))
                    .isInstanceOf(com.sky.exception.BaseException.class);
        }
        verify(cart, never()).list();
        assertNoWrites();
    }

    @Test
    void rejectsInvalidQuantitiesProductsAndAggregateStockWithoutWrites() {
        BaseContext.setCurrentId(42L);
        var service = service();
        for (Integer quantity : java.util.Arrays.asList(null, 0, -1)) {
            when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, quantity)));
            when(products.selectByIds(anyList())).thenReturn(List.of(product(5)));
            assertRejected(service);
        }
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, 2)));
        when(products.selectByIds(anyList())).thenReturn(List.of());
        assertRejected(service);
        Product offline = product(5); offline.setStatus(0);
        Product nullPrice = product(5); nullPrice.setPrice(null);
        Product zeroPrice = product(5); zeroPrice.setPrice(BigDecimal.ZERO);
        Product negativePrice = product(5); negativePrice.setPrice(BigDecimal.ONE.negate());
        for (Product bad : java.util.Arrays.asList(offline, nullPrice, zeroPrice, negativePrice, product(null), product(1))) {
            when(products.selectByIds(anyList())).thenReturn(List.of(bad));
            assertRejected(service);
        }
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, 2), row(102L, 2)));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(3)));
        assertRejected(service);
        when(cart.listSelected(anyList())).thenReturn(List.of(row(101L, Integer.MAX_VALUE), row(102L, Integer.MAX_VALUE)));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(Integer.MAX_VALUE)));
        assertRejected(service);
        assertNoWrites();
    }


    @Test
    void skuQuoteAggregatesAndIgnoresClientPrice() {
        BaseContext.setCurrentId(42L);
        var sku = com.sky.entity.ProductSku.builder().id(71L).productId(7L).label("black / 128GB")
                .price(new BigDecimal("99.90")).stock(3).enabled(1).isDefault(0).build();
        var sibling = com.sky.entity.ProductSku.builder().id(72L).productId(7L).label("blue / 256GB")
                .price(new BigDecimal("129.90")).stock(100).enabled(1).isDefault(0).build();
        var first = row(101L,2); first.setSkuId(71L); first.setSpecInfo("forged"); first.setAmount(new BigDecimal("0.01"));
        var second = row(102L,2); second.setSkuId(71L);
        when(cart.listSelected(anyList())).thenReturn(List.of(first,second));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(103)));
        var catalog = mock(com.sky.product.api.SkuCatalog.class);
        when(catalog.findByProductIds(anyList())).thenReturn(List.of(sku,sibling));
        when(catalog.lockForPurchase(anyList())).thenReturn(java.util.Map.of(71L,sku,72L,sibling));
        var service = service(); ReflectionTestUtils.setField(service,"skuCatalog",catalog);
        assertRejected(service); assertNoWrites();
        second.setSkuId(72L); second.setNumber(1);
        var result = service.preview(preview(List.of(101L,102L)));
        assertThat(result.getAmount()).isEqualByComparingTo("329.70");
        assertThat(result.getItems()).extracting("skuId").containsExactly(71L,72L);
        assertThat(result.getItems()).extracting("specInfo").containsExactly("black / 128GB","blue / 256GB");
        var request = selected(List.of(101L,102L)); request.setAmount(new BigDecimal("329.70"));
        when(numbers.nextOrderNumber()).thenReturn("sku-quote");
        doAnswer(call -> { call.<Orders>getArgument(0).setId(99L); return 1; }).when(orders).insert(any());
        service.submit(request);
        verify(cart).cleanSelected(List.of(101L,102L)); verify(cart,never()).clean();
    }

    @Test
    void skuSnapshotRemainsImmutable() {
        BaseContext.setCurrentId(42L);
        var sku = com.sky.entity.ProductSku.builder().id(71L).productId(7L).label("black / 128GB")
                .price(new BigDecimal("99.90")).stock(3).enabled(1).isDefault(0).build();
        var row = row(101L,1); row.setSkuId(71L); row.setAmount(BigDecimal.ONE); row.setSpecInfo("forged");
        when(cart.listSelected(anyList())).thenReturn(List.of(row));
        when(products.selectByIds(anyList())).thenReturn(List.of(product(3)));
        var catalog = mock(com.sky.product.api.SkuCatalog.class);
        when(catalog.findByProductIds(anyList())).thenReturn(List.of(sku));
        when(catalog.lockForPurchase(anyList())).thenReturn(java.util.Map.of(71L,sku));
        var service = service(); ReflectionTestUtils.setField(service,"skuCatalog",catalog);
        when(numbers.nextOrderNumber()).thenReturn("snapshot");
        doAnswer(call -> { call.<Orders>getArgument(0).setId(99L); return 1; }).when(orders).insert(any());
        var request = selected(List.of(101L)); request.setAmount(new BigDecimal("99.90")); service.submit(request);
        @SuppressWarnings("unchecked")
        var captured = org.mockito.ArgumentCaptor.forClass((Class<List<OrderDetail>>)(Class<?>)List.class);
        verify(details).insertBatch(captured.capture());
        sku.setLabel("changed"); sku.setPrice(new BigDecimal("129.90"));
        OrderDetail saved = captured.getValue().get(0);
        assertThat(saved.getSkuId()).isEqualTo(71L); assertThat(saved.getSpecInfo()).isEqualTo("black / 128GB");
        assertThat(saved.getAmount()).isEqualByComparingTo("99.90");
        assertThat(saved.getName()).isEqualTo("current-name"); assertThat(saved.getImage()).isEqualTo("current-image");
    }


    @Test
    void rejectsAggregateQuantityBeyondClosureAuditRange() {
        BaseContext.setCurrentId(42L);
        int quantity = 1100000000;
        var first = row(101L,quantity); first.setSkuId(71L);
        var second = row(102L,quantity); second.setProductId(8L); second.setSkuId(81L);
        var firstProduct = product(quantity); var secondProduct = product(quantity); secondProduct.setId(8L);
        when(products.selectByIds(anyList())).thenReturn(List.of(firstProduct,secondProduct));
        when(cart.listSelected(anyList())).thenReturn(List.of(first,second));
        var firstSku = com.sky.entity.ProductSku.builder().id(71L).productId(7L).label("first")
                .price(new BigDecimal("0.01")).stock(quantity).enabled(1).isDefault(1).build();
        var secondSku = com.sky.entity.ProductSku.builder().id(81L).productId(8L).label("second")
                .price(new BigDecimal("0.01")).stock(quantity).enabled(1).isDefault(1).build();
        var catalog = mock(com.sky.product.api.SkuCatalog.class);
        when(catalog.findByProductIds(anyList())).thenReturn(List.of(firstSku,secondSku));
        when(catalog.lockForPurchase(anyList())).thenReturn(java.util.Map.of(71L,firstSku,81L,secondSku));
        var service = service(); ReflectionTestUtils.setField(service,"skuCatalog",catalog);
        assertThatThrownBy(() -> service.preview(preview(List.of(101L,102L))))
                .isInstanceOf(OrderBusinessException.class).hasMessageContaining("订单商品总数量超出范围");
        var request = selected(List.of(101L,102L)); request.setAmount(new BigDecimal("22000000.00"));
        assertThatThrownBy(() -> service.submit(request))
                .isInstanceOf(OrderBusinessException.class).hasMessageContaining("订单商品总数量超出范围");
        assertNoWrites();
    }

    private void assertRejected(OrderServiceImpl service) {
        assertThatThrownBy(() -> service.preview(preview(List.of(101L,102L)))).isInstanceOf(OrderBusinessException.class);
        assertThatThrownBy(() -> service.submit(selected(List.of(101L,102L)))).isInstanceOf(OrderBusinessException.class);
    }
    private void assertNoWrites() {
        verify(orders, never()).insert(any());
        verifyNoInteractions(details, inventory, events);
        verify(cart, never()).clean();
        verify(cart, never()).cleanSelected(anyList());
    }
    private ShoppingCart row(Long id, Integer quantity) {
        return ShoppingCart.builder().id(id).userId(42L).productId(7L).number(quantity).amount(BigDecimal.ONE).build();
    }
    private Product product(Integer stock) {
        return Product.builder().id(7L).status(1).stock(stock).price(new BigDecimal("12.50"))
                .name("current-name").image("current-image").build();
    }
    private OrdersSubmitDTO selected(List<Long> ids) {
        var request = new OrdersSubmitDTO(); request.setCartIds(ids); request.setPayMethod(1);
        request.setAmount(new BigDecimal("25.00")); return request;
    }
    private com.sky.dto.OrderPreviewDTO preview(List<Long> ids) {
        var request = new com.sky.dto.OrderPreviewDTO(); request.setCartIds(ids); return request;
    }

    private OrderServiceImpl service() {
        OrderServiceImpl service = new OrderServiceImpl();
        ReflectionTestUtils.setField(service, "orderMapper", orders);
        ReflectionTestUtils.setField(service, "orderDetailMapper", details);
        ReflectionTestUtils.setField(service, "shoppingCartService", cart);
        ReflectionTestUtils.setField(service, "productMapper", products);
        doAnswer(call -> {
            Long id = call.getArgument(0);
            return products.selectByIds(List.of(id)).stream().filter(product -> product.getId().equals(id)).findFirst().orElse(null);
        }).when(products).selectProductForUpdate(anyLong());
        var skus = mock(com.sky.product.api.SkuCatalog.class);
        when(skus.findByProductIds(anyList())).thenAnswer(call -> products.selectByIds(call.getArgument(0)).stream()
                .map(product -> com.sky.entity.ProductSku.builder().id(product.getId()).productId(product.getId()).label("默认规格")
                        .price(product.getPrice()).stock(product.getStock()).enabled(product.getStatus()).isDefault(1).build()).collect(java.util.stream.Collectors.toList()));
        when(skus.lockForPurchase(anyList())).thenAnswer(call -> skus.findByProductIds(List.of(7L)).stream()
                .collect(java.util.stream.Collectors.toMap(com.sky.entity.ProductSku::getId, sku -> sku)));
        ReflectionTestUtils.setField(service, "skuCatalog", skus);
        ReflectionTestUtils.setField(service, "inventoryService", inventory);
        ReflectionTestUtils.setField(service, "orderEventPublisher", events);
        ReflectionTestUtils.setField(service, "orderNumberGenerator", numbers);
        return service;
    }
}
