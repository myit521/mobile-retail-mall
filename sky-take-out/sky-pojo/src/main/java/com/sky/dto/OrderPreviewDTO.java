package com.sky.dto;
import lombok.Data;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Positive;
import java.util.List;
@Data
public class OrderPreviewDTO {
    @NotEmpty
    private List<@NotNull @Positive Long> cartIds;
}
