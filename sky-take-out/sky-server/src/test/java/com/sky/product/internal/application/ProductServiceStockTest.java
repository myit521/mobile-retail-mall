package com.sky.product.internal.application;

import com.sky.dto.ProductDTO;
import com.sky.entity.Product;
import com.sky.product.internal.persistence.ProductMapper;
import com.sky.product.internal.persistence.ProductPhoneModelMapper;
import com.sky.product.internal.persistence.ProductSpecMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductServiceStockTest {
    @Test
    void skuEditCannotOverwriteStock() { editDoesNotForwardStaleInventoryToPersistence(); }

    @Test
    void editDoesNotForwardStaleInventoryToPersistence() {
        ProductMapper products = mock(ProductMapper.class);
        when(products.selectProductForUpdate(7L)).thenReturn(Product.builder().id(7L).stock(8).build());
        ProductServiceImpl service = new ProductServiceImpl();
        ReflectionTestUtils.setField(service, "productMapper", products);
        ReflectionTestUtils.setField(service, "productSpecMapper", mock(ProductSpecMapper.class));
        ReflectionTestUtils.setField(service, "productPhoneModelMapper", mock(ProductPhoneModelMapper.class));
        com.sky.product.internal.persistence.ProductSkuMapper skus = mock(com.sky.product.internal.persistence.ProductSkuMapper.class);
        ReflectionTestUtils.setField(service, "productSkuMapper", skus);
        when(skus.findByProductIdsForUpdate(java.util.List.of(7L))).thenReturn(java.util.List.of(com.sky.entity.ProductSku.builder()
                .id(70L).productId(7L).label("默认规格").price(java.math.BigDecimal.ONE).enabled(1).isDefault(1).stock(8).build()));
        ProductDTO dto = new ProductDTO();
        dto.setId(7L);
        dto.setName("renamed-item");
        dto.setStock(10);

        service.update(dto);

        ArgumentCaptor<Product> saved = ArgumentCaptor.forClass(Product.class);
        verify(products).updateProduct(saved.capture());
        assertThat(saved.getValue().getStock()).isNull();
        assertThat(saved.getValue().getName()).isEqualTo("renamed-item");
    }
}
