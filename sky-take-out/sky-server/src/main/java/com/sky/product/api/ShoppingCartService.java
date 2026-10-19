package com.sky.product.api;

import com.sky.dto.ShoppingCartDTO;
import com.sky.entity.ShoppingCart;
import com.sky.entity.OrderDetail;
import com.sky.vo.ShoppingCartVO;

import java.util.List;

/**
 * 购物车服务接口
 */
public interface ShoppingCartService {
    /**
     * 添加购物车
     * @param shoppingCartDTO 购物车数据
     */
    List<ShoppingCartVO> listWithAvailability();
    List<ShoppingCart> listSelected(List<Long> cartIds);
    void removeById(Long id);
    void cleanSelected(List<Long> cartIds);

    void add(ShoppingCartDTO shoppingCartDTO);

    /**
     * 查看购物车
     * @return 购物车列表
     */
    List<ShoppingCart> list();

    /**
     * 清空购物车
     */
    void clean();

    /**
     * 删除购物车中一个商品
     * @param shoppingCartDTO 购物车数据
     */
    void sub(ShoppingCartDTO shoppingCartDTO);

    /**
     * Restore the items of a previous order into the current user's cart.
     */
    void restore(List<OrderDetail> orderDetails);
}
