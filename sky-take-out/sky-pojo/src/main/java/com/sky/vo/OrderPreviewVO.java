package com.sky.vo;
import lombok.Data;
import java.math.BigDecimal;
import java.util.List;
@Data
public class OrderPreviewVO {
    private List<ShoppingCartVO> items;
    private Long totalCount;
    private BigDecimal amount;
}
