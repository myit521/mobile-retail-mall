package com.sky.product.internal.application;

import com.sky.entity.Product;
import com.sky.entity.ProductSku;
import com.sky.exception.BaseException;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ProductSkuMapper;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SkuCatalogServiceTest {
    ProductMapper products;
    ProductSkuMapper skus;
    SkuCatalogServiceImpl service;
    @BeforeEach void setup() {
        products = mock(ProductMapper.class);
        skus = mock(ProductSkuMapper.class);
        service = new SkuCatalogServiceImpl();
        ReflectionTestUtils.setField(service, "products", products);
        ReflectionTestUtils.setField(service, "skus", skus);
        when(products.selectProductById(7L)).thenReturn(
            Product.builder().id(7L).status(1).stock(10).build());
    }
    ProductSku sku(long id, int isDefault, int enabled, String price) {
        return ProductSku.builder().id(id).productId(7L).label("sku-" + id)
            .isDefault(isDefault).enabled(enabled).price(new BigDecimal(price)).stock(3).build();
    }
    @Test void resolvesOnlyUnambiguousDefaults() {
        ProductSku defaultSku = sku(70L, 1, 1, "99.90");
        when(skus.findByProductIds(List.of(7L))).thenReturn(List.of(defaultSku));
        assertThat(service.resolveForPurchase(7L, null).getId()).isEqualTo(70L);
        ProductSku variant = sku(71L, 0, 1, "129.90");
        when(skus.findByProductIds(List.of(7L))).thenReturn(List.of(defaultSku, variant));
        assertThatThrownBy(() -> service.resolveForPurchase(7L, null)).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.resolveForPurchase(7L, 70L)).isInstanceOf(BaseException.class);
        assertThatThrownBy(() -> service.resolveForPurchase(7L, 999L)).isInstanceOf(BaseException.class);
        assertThat(service.resolveForPurchase(7L, 71L).getPrice()).isEqualByComparingTo("129.90");
        variant.setEnabled(0);
        assertThatThrownBy(() -> service.resolveForPurchase(7L, 71L)).isInstanceOf(BaseException.class);
    }
    @Test void rejectsOffSaleProduct() {
        when(products.selectProductById(7L)).thenReturn(Product.builder().id(7L).status(0).build());
        assertThatThrownBy(() -> service.resolveForPurchase(7L, 71L)).isInstanceOf(BaseException.class);
    }
    @Test void locksParentsThenCurrentSiblingsAndUsesLockedPrice() {
        ProductSku a = sku(71L, 0, 1, "99.90");
        ProductSku b = sku(81L, 0, 1, "5.00"); b.setProductId(8L);
        when(skus.selectById(71L)).thenReturn(a); when(skus.selectById(81L)).thenReturn(b);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).build());
        when(products.selectProductForUpdate(8L)).thenReturn(Product.builder().id(8L).status(1).build());
        ProductSku locked = sku(71L, 0, 1, "129.90");
        when(skus.findByProductIdsForUpdate(List.of(7L,8L))).thenReturn(List.of(locked,b));
        when(skus.selectByIdForUpdate(71L)).thenReturn(locked); when(skus.selectByIdForUpdate(81L)).thenReturn(b);
        assertThat(service.lockForPurchase(List.of(81L,71L,71L)).get(71L).getPrice()).isEqualByComparingTo("129.90");
        org.mockito.InOrder order = inOrder(products,skus);
        order.verify(skus).selectById(71L); order.verify(skus).selectById(81L);
        order.verify(products).selectProductForUpdate(7L); order.verify(products).selectProductForUpdate(8L);
        order.verify(skus).findByProductIdsForUpdate(List.of(7L,8L));
        order.verify(skus).selectByIdForUpdate(71L); order.verify(skus).selectByIdForUpdate(81L);
        verify(skus,never()).findByProductIds(any());
    }
    @Test void currentSiblingVariantsRejectPreviouslyDefaultOnlyIdentity() {
        ProductSku def = sku(70L,1,1,"99.90");
        when(skus.selectById(70L)).thenReturn(def);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).build());
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(def,sku(71L,0,0,"129.90")));
        when(skus.selectByIdForUpdate(70L)).thenReturn(def);
        assertThatThrownBy(()->service.lockForPurchase(List.of(70L))).isInstanceOf(BaseException.class);
    }
    @Test void lockedProductStatusAndSkuOwnershipAreAuthoritative() {
        ProductSku row=sku(71L,0,1,"1");when(skus.selectById(71L)).thenReturn(row);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(0).build());
        assertThatThrownBy(()->service.lockForPurchase(List.of(71L))).isInstanceOf(BaseException.class);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).status(1).build());
        when(skus.findByProductIdsForUpdate(List.of(7L))).thenReturn(List.of(row));
        ProductSku foreign=sku(71L,0,1,"1");foreign.setProductId(8L);when(skus.selectByIdForUpdate(71L)).thenReturn(foreign);
        assertThatThrownBy(()->service.lockForPurchase(List.of(71L))).isInstanceOf(BaseException.class);
    }
}
