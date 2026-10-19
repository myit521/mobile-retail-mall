package com.sky.vo;
import com.sky.entity.ShoppingCart;
import lombok.Data;
import lombok.EqualsAndHashCode;
@Data
@EqualsAndHashCode(callSuper = true)
public class ShoppingCartVO extends ShoppingCart {
    private Boolean purchasable;
    private String invalidReason;
    private Integer currentStock;
}
