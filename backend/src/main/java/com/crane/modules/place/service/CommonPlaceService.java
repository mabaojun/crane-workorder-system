package com.crane.modules.place.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.crane.common.exception.BizException;
import com.crane.common.exception.ErrorCode;
import com.crane.modules.customer.entity.Customer;
import com.crane.modules.customer.mapper.CustomerMapper;
import com.crane.modules.place.dto.CommonPlaceUpsertRequest;
import com.crane.modules.place.entity.CommonPlace;
import com.crane.modules.place.mapper.CommonPlaceMapper;
import com.crane.modules.workorder.entity.WorkOrder;
import com.crane.modules.workorder.mapper.WorkOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 常用施工地点服务：管理员维护「全公司通用地点」与「客户专属地点」，客户端读取本客户可用地点。
 * 数据实时持久化至 biz_common_place 表，不做本地缓存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommonPlaceService {

    private final CommonPlaceMapper commonPlaceMapper;
    private final WorkOrderMapper workOrderMapper;
    private final CustomerMapper customerMapper;

    /**
     * 客户端常用地点：客户专属地点（管理员维护，优先）+ 本客户历史工单使用过的地点（最近使用在前，去重）。
     * 全公司通用地点不在此列，避免客户端看到与自身无关的公司内部点位。
     */
    public List<CommonPlace> listMyPlaces(Long customerId) {
        if (customerId == null) {
            return List.of();
        }
        LinkedHashMap<String, CommonPlace> places = new LinkedHashMap<>();
        List<CommonPlace> maintained = commonPlaceMapper.selectList(new LambdaQueryWrapper<CommonPlace>()
                .eq(CommonPlace::getCustomerId, customerId)
                .orderByDesc(CommonPlace::getSortOrder)
                .orderByAsc(CommonPlace::getId)
                .last("LIMIT 100"));
        for (CommonPlace place : maintained) {
            String name = place.getPlaceName() == null ? "" : place.getPlaceName().trim();
            if (!name.isEmpty()) {
                places.putIfAbsent(name, place);
            }
        }
        List<WorkOrder> orders = workOrderMapper.selectList(new LambdaQueryWrapper<WorkOrder>()
                .eq(WorkOrder::getCustomerId, customerId)
                .isNotNull(WorkOrder::getAddress)
                .orderByDesc(WorkOrder::getId)
                .last("LIMIT 200"));
        for (WorkOrder order : orders) {
            String addr = order.getAddress().trim();
            if (addr.isEmpty() || places.containsKey(addr)) {
                continue;
            }
            CommonPlace place = new CommonPlace();
            place.setCustomerId(customerId);
            place.setPlaceName(addr);
            place.setLongitude(order.getLongitude());
            place.setLatitude(order.getLatitude());
            place.setSortOrder(0);
            places.put(addr, place);
        }
        return new ArrayList<>(places.values());
    }

    /**
     * 地点列表（keyword 模糊过滤，customerId 非空时只看该客户），按 sort_order 降序 + id 升序。
     * 同时回填所属客户名称，供后台按客户维度展示。
     */
    public List<CommonPlace> list(String keyword, Long customerId) {
        LambdaQueryWrapper<CommonPlace> wrapper = new LambdaQueryWrapper<CommonPlace>()
                .eq(customerId != null, CommonPlace::getCustomerId, customerId)
                .like(keyword != null && !keyword.isBlank(), CommonPlace::getPlaceName, keyword)
                .orderByDesc(CommonPlace::getSortOrder)
                .orderByAsc(CommonPlace::getId);
        List<CommonPlace> list = commonPlaceMapper.selectList(wrapper);
        fillCustomerNames(list);
        return list;
    }

    /**
     * 新增地点：同一客户范围内名称唯一（通用地点在「customer_id IS NULL」范围唯一）。
     */
    @Transactional
    public CommonPlace create(CommonPlaceUpsertRequest req, Long operatorId) {
        String name = req.getPlaceName().trim();
        Long customerId = req.getCustomerId();
        if (customerId != null) {
            Customer customer = customerMapper.selectById(customerId);
            if (customer == null) {
                throw new BizException(ErrorCode.CUSTOMER_NOT_FOUND);
            }
        }
        checkNameUnique(name, customerId, null);
        CommonPlace place = new CommonPlace();
        place.setCustomerId(customerId);
        place.setPlaceName(name);
        place.setLongitude(req.getLongitude());
        place.setLatitude(req.getLatitude());
        place.setSortOrder(req.getSortOrder() == null ? 0 : req.getSortOrder());
        place.setCreatedBy(operatorId);
        place.setUpdatedBy(operatorId);
        try {
            commonPlaceMapper.insert(place);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED, "地点名称已存在");
        }
        return place;
    }

    /**
     * 删除地点（逻辑删除，保留历史引用可追溯）。
     */
    @Transactional
    public void delete(Long id, Long operatorId) {
        CommonPlace place = commonPlaceMapper.selectById(id);
        if (place == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "施工地点不存在或已删除");
        }
        commonPlaceMapper.deleteById(id);
    }

    /**
     * 施工点位带入通用常用地点（司机签到施工记录自动沉淀，也可由管理端建单时带入）：
     * 按名称去重（仅全公司通用范围）——命中已有地点仅回填最新经纬度；不存在则新增。
     * 客户专属地点由管理员维护，不在此自动沉淀，避免污染客户预设。
     */
    @Transactional
    public void upsertFromSite(String rawName, BigDecimal longitude, BigDecimal latitude) {
        if (rawName == null || rawName.isBlank()) {
            return;
        }
        String name = rawName.trim();
        CommonPlace existing = commonPlaceMapper.selectOne(new LambdaQueryWrapper<CommonPlace>()
                .isNull(CommonPlace::getCustomerId)
                .eq(CommonPlace::getPlaceName, name)
                .last("LIMIT 1"));
        if (existing != null) {
            if (longitude != null || latitude != null) {
                commonPlaceMapper.update(null, new UpdateWrapper<CommonPlace>()
                        .eq("id", existing.getId())
                        .set(longitude != null, "longitude", longitude)
                        .set(latitude != null, "latitude", latitude));
            }
            return;
        }
        CommonPlace place = new CommonPlace();
        place.setCustomerId(null);
        place.setPlaceName(name);
        place.setLongitude(longitude);
        place.setLatitude(latitude);
        place.setSortOrder(0);
        try {
            commonPlaceMapper.insert(place);
            log.info("施工点位已带入常用地点 name={} lng={} lat={}", name, longitude, latitude);
        } catch (DuplicateKeyException e) {
            // 并发或历史逻辑删除行占用名称唯一键：不阻断主流程
            log.info("常用地点已存在，跳过带入 name={}", name);
        }
    }

    private void checkNameUnique(String name, Long customerId, Long excludeId) {
        LambdaQueryWrapper<CommonPlace> wrapper = new LambdaQueryWrapper<CommonPlace>()
                .eq(CommonPlace::getPlaceName, name)
                .ne(excludeId != null, CommonPlace::getId, excludeId);
        if (customerId == null) {
            wrapper.isNull(CommonPlace::getCustomerId);
        } else {
            wrapper.eq(CommonPlace::getCustomerId, customerId);
        }
        Long count = commonPlaceMapper.selectCount(wrapper);
        if (count != null && count > 0) {
            throw new BizException(ErrorCode.RESOURCE_STATUS_NOT_ALLOWED, "地点名称已存在");
        }
    }

    /** 列表展示：批量回填所属客户名称 */
    private void fillCustomerNames(List<CommonPlace> list) {
        Set<Long> ids = list.stream()
                .map(CommonPlace::getCustomerId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, Customer> customers = customerMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Customer::getId, Function.identity(), (a, b) -> a));
        for (CommonPlace place : list) {
            Customer customer = customers.get(place.getCustomerId());
            place.setCustomerName(customer == null ? null : customer.getName());
        }
    }
}
