package com.sky.dto;

import lombok.Data;
import java.io.Serializable;

@Data
public class ShoppingCartDTO implements Serializable {
    private Long cartId;
    private Long skuId;


    private Long productId;
    private String specInfo;

}
