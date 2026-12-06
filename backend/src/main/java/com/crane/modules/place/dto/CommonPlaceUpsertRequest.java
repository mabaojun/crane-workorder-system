package com.crane.modules.place.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 常用施工地点新增/修改请求。
 */
@Data
public class CommonPlaceUpsertRequest {

    /** 所属客户 id：留空表示全公司通用地点；填写后仅该客户下单时可点选 */
    private Long customerId;

    @NotBlank(message = "地点名称不能为空")
    @Size(max = 128, message = "地点名称不能超过128个字符")
    private String placeName;

    /** 经度，可选（地图选点带入） */
    private java.math.BigDecimal longitude;

    /** 纬度，可选（地图选点带入） */
    private java.math.BigDecimal latitude;

    /** 排序权重，可选，默认 0 */
    private Integer sortOrder;
}
