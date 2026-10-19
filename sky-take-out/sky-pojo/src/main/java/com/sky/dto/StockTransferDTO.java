package com.sky.dto;

@lombok.Data
public class StockTransferDTO implements java.io.Serializable {
    private Long productId;
    private Long fromSkuId;
    private Long toSkuId;
    private Integer quantity;
    private String remark;
}
