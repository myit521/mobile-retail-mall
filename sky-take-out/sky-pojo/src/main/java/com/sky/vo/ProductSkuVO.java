package com.sky.vo;

@lombok.Data
@lombok.Builder
@lombok.NoArgsConstructor
@lombok.AllArgsConstructor
public class ProductSkuVO implements java.io.Serializable {
    private Long id;
    private Long productId;
    private String label;
    private java.math.BigDecimal price;
    private Integer stock;
    private Integer enabled;
    private Integer isDefault;
}
