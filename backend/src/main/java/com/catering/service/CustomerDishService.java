package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.CustomerCategoryVO;
import com.catering.dto.CustomerDishVO;
import com.catering.entity.Dish;
import com.catering.entity.DishCategory;
import com.catering.entity.DishSku;
import com.catering.mapper.DishCategoryMapper;
import com.catering.mapper.DishMapper;
import com.catering.mapper.DishSkuMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 顾客端只读菜品服务：分类、整店菜单、菜品详情。
 * <p>
 * 门店一律由调用方从访客令牌取出后传入，本类不接受前端 storeId、也不做归属猜测。
 * 所有查询在 SQL 层带 {@code store_id} 与 {@code status=1} 过滤——「下架菜品不进顾客端」
 * 由 SQL 保证，而不是查全表后 Java 筛。
 *
 * <h3>列表不分页</h3>
 * 一次返回整店菜单（按 categoryId 过滤，缺省 0 为全部）。上限 500 条：超出截断并打 warn，
 * 接口仍返回 200——演示店远达不到这个量，截断只为防止异常数据把响应体撑爆。
 *
 * <h3>详情不缓存</h3>
 * 详情带规格，命中率低、失效又必须与列表同批，直查库更省心；越店/下架统一 4001「菜品不存在」，
 * 不用 403，避免用返回码泄露别店菜品是否存在。规格带 {@code id}（I-06 下单引用），但不带库存数值。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerDishService {

    /** 整店菜单上限；超出截断，接口仍 200。 */
    static final int MAX_DISHES = 500;

    private final DishCategoryMapper categoryMapper;
    private final DishMapper dishMapper;
    private final DishSkuMapper skuMapper;
    private final DishCacheService cache;

    /** 顾客端分类：只取启用分类，按排序号升序。 */
    public List<CustomerCategoryVO> categories(Long storeId) {
        String key = cache.customerCategoryKey(storeId);
        DishCacheService.Hit<List<CustomerCategoryVO>> hit =
                cache.get(key, new TypeReference<List<CustomerCategoryVO>>() { });
        if (hit != null) {
            return hit.empty() ? List.of() : hit.data();
        }

        List<CustomerCategoryVO> list = categoryMapper.selectList(new LambdaQueryWrapper<DishCategory>()
                        .eq(DishCategory::getStoreId, storeId)
                        .eq(DishCategory::getStatus, 1)
                        .orderByAsc(DishCategory::getSortNo)
                        .orderByAsc(DishCategory::getId))
                .stream()
                .map(category -> new CustomerCategoryVO(category.getId(), category.getCategoryName()))
                .toList();
        cache.put(key, list, list.isEmpty());
        return list;
    }

    /** 顾客端菜品列表：只取上架菜品，不分页，按分类排序号、菜品排序号升序。 */
    public List<CustomerDishVO> dishes(Long storeId, Long categoryId) {
        Long filter = categoryId == null || categoryId == 0 ? 0L : categoryId;
        String key = cache.customerDishKey(storeId, filter);
        DishCacheService.Hit<List<CustomerDishVO>> hit =
                cache.get(key, new TypeReference<List<CustomerDishVO>>() { });
        if (hit != null) {
            return hit.empty() ? List.of() : hit.data();
        }

        LambdaQueryWrapper<Dish> wrapper = new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, storeId)
                .eq(Dish::getStatus, 1);
        if (filter != 0) {
            wrapper.eq(Dish::getCategoryId, filter);
        }
        wrapper.orderByAsc(Dish::getSortNo).orderByAsc(Dish::getId)
                .last("LIMIT " + (MAX_DISHES + 1));

        List<Dish> dishes = dishMapper.selectList(wrapper);
        if (dishes.size() > MAX_DISHES) {
            log.warn("顾客端菜品超过上限，已截断 storeId={} categoryId={} 上限={}", storeId, filter, MAX_DISHES);
            dishes = new ArrayList<>(dishes.subList(0, MAX_DISHES));
        }

        List<CustomerDishVO> list = toVOList(dishes, false);
        cache.put(key, list, list.isEmpty());
        return list;
    }

    /**
     * 菜品详情（含只读规格）。按 dishId 查出后校验 {@code dish.store_id == 令牌 storeId}，
     * 不一致与下架一律 4001「菜品不存在」，不暴露别店菜品是否存在。
     */
    public CustomerDishVO detail(Long storeId, Long dishId) {
        Dish dish = dishMapper.selectById(dishId);
        if (dish == null || !storeId.equals(dish.getStoreId())
                || !Integer.valueOf(1).equals(dish.getStatus())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "菜品不存在");
        }
        return toVOList(List.of(dish), true).get(0);
    }

    // ------------------------------------------------------------------ 转换

    private List<CustomerDishVO> toVOList(List<Dish> dishes, boolean withSkus) {
        if (dishes.isEmpty()) {
            return List.of();
        }
        List<Long> dishIds = dishes.stream().map(Dish::getId).toList();
        Map<Long, List<DishSku>> skuMap = skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                        .in(DishSku::getDishId, dishIds)
                        .eq(DishSku::getStatus, 1)
                        .orderByAsc(DishSku::getSortNo)
                        .orderByAsc(DishSku::getId))
                .stream()
                .collect(Collectors.groupingBy(DishSku::getDishId, LinkedHashMap::new, Collectors.toList()));

        Map<Long, String> categoryNames = categoryNames(
                dishes.stream().map(Dish::getCategoryId).distinct().toList());

        List<CustomerDishVO> result = new ArrayList<>(dishes.size());
        for (Dish dish : dishes) {
            List<DishSku> skus = skuMap.getOrDefault(dish.getId(), List.of());
            // 价格与售罄算式与后台共用 DishPricing，避免两处各写一份后对不上
            var minPrice = DishPricing.minSalePrice(dish, skus);
            boolean priceFrom = skus.stream()
                    .anyMatch(sku -> DishPricing.salePrice(dish, sku).compareTo(minPrice) > 0);
            boolean soldOut = DishPricing.isSoldOut(skus);
            List<CustomerDishVO.CustomerSkuVO> skuVOs = withSkus
                    ? skus.stream()
                            .map(sku -> new CustomerDishVO.CustomerSkuVO(
                                    sku.getId(),
                                    sku.getSkuName(),
                                    DishPricing.salePrice(dish, sku),
                                    DishPricing.isSkuSoldOut(sku)))
                            .toList()
                    : null;
            result.add(new CustomerDishVO(dish.getId(), dish.getDishName(), dish.getImageUrl(),
                    dish.getDescription(), dish.getUnit(), minPrice, priceFrom,
                    dish.getCategoryId(), categoryNames.get(dish.getCategoryId()), soldOut, skuVOs));
        }
        return result;
    }

    private Map<Long, String> categoryNames(List<Long> categoryIds) {
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        return categoryMapper.selectBatchIds(categoryIds).stream()
                .collect(Collectors.toMap(DishCategory::getId, DishCategory::getCategoryName, (a, b) -> a));
    }
}