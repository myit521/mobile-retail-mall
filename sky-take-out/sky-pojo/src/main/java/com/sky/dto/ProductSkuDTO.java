package com.sky.dto;

@lombok.Data
public class ProductSkuDTO implements java.io.Serializable {
    private Long id;
    private String label;
    private java.math.BigDecimal price;
    private Integer enabled;
    private Integer initialStock;
}
