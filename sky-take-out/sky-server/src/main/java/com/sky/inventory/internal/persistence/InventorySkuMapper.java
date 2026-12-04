package com.sky.inventory.internal.persistence;

import com.sky.entity.ProductSku;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface InventorySkuMapper {
    @Select("select * from product_sku where id=#{id}")
    ProductSku selectById(Long id);
    @Select("select * from product_sku where id=#{id} for update")
    ProductSku selectByIdForUpdate(Long id);
    @Select("select * from product_sku where product_id=#{productId} and is_default=1 for update")
    ProductSku selectDefaultByProductId(Long productId);
    @Select({"<script>select * from product_sku where product_id in",
            "<foreach collection='productIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "order by id for update</script>"})
    List<ProductSku> selectByProductIds(@Param("productIds") List<Long> productIds);
    @Update("update product_sku set stock = stock + #{quantity} "
            + "where id = #{skuId} and CAST(stock AS SIGNED) + #{quantity} between 0 and 2147483647")
    int adjustIfAvailable(@Param("skuId") Long skuId, @Param("quantity") Integer quantity);
    @Select("select s.* from product_sku s join product p on p.id=s.product_id "
            + "where s.enabled=1 and p.status=1 and s.stock<=p.alert_threshold order by s.id")
    List<ProductSku> selectLowStock();
}
