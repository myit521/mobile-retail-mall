package com.sky.product.internal.persistence;
import com.sky.entity.ProductSku;
import java.util.List;
import org.apache.ibatis.annotations.*;
@Mapper
public interface ProductSkuMapper {
    List<ProductSku> findByProductIds(@Param("productIds") List<Long> productIds);
    List<ProductSku> findByProductIdsForUpdate(@Param("productIds") List<Long> productIds);
    ProductSku selectById(@Param("id") Long id);
    ProductSku selectByIdForUpdate(@Param("id") Long id);
    void insert(ProductSku sku);
    void updateMetadata(ProductSku sku);
    void updateLabel(@Param("id") Long id, @Param("productId") Long productId, @Param("label") String label);
    long countReferences(@Param("productIds") List<Long> productIds);
    void deleteByProductIds(@Param("productIds") List<Long> productIds);
}
