package com.sky.inventory.internal.persistence;

import com.sky.entity.Product;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Inventory-owned access to stock fields in the product table.
 */
@Mapper
public interface InventoryProductMapper {

    @Select("select id, name, price, status, stock, alert_threshold from product where id = #{id}")
    Product selectProductById(Long id);

    @Select("select id, name, price, status, stock, alert_threshold from product where id = #{id} for update")
    Product selectProductForUpdate(Long id);

    @Insert("insert ignore into stock_operation (order_id, action_key, outcome, create_time, update_time) "
            + "values (#{orderId}, #{actionKey}, 'ACCEPTED', now(), now())")
    int releaseOnce(@Param("orderId") long orderId, @Param("actionKey") String actionKey);

    @Update("update stock_operation set quantity = #{quantity}, outcome = 'APPLIED', update_time = now() "
            + "where order_id = #{orderId} and action_key = #{actionKey}")
    void completeRelease(@Param("orderId") long orderId,
                         @Param("actionKey") String actionKey,
                         @Param("quantity") int quantity);

    @Update("update product p set stock = (select coalesce(sum(s.stock),0) "
            + "from product_sku s where s.product_id=p.id) where p.id=#{productId}")
    void refreshSkuTotal(Long productId);
}
