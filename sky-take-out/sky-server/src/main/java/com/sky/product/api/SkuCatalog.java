package com.sky.product.api;
import com.sky.entity.ProductSku;
import java.util.List;
import java.util.Map;
public interface SkuCatalog {
    List<ProductSku> findByProductIds(List<Long> productIds);
    ProductSku resolveForPurchase(Long productId, Long skuId);
    Map<Long, ProductSku> lockForPurchase(List<Long> skuIds);
}
