package com.sky.entity;

@lombok.Data
@lombok.Builder
@lombok.NoArgsConstructor
@lombok.AllArgsConstructor
public class ProductSku implements java.io.Serializable {
    private Long id;
    private Long productId;
    private String label;
    private java.math.BigDecimal price;
    private Integer stock;
    private Integer enabled;
    private Integer isDefault;
}
