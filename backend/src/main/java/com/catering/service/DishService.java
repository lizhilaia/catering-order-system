package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.PageResult;
import com.catering.dto.DishSaveRequest;
import com.catering.dto.DishSkuSaveRequest;
import com.catering.dto.DishSkuVO;
import com.catering.dto.DishSort;
import com.catering.dto.DishVO;
import com.catering.entity.Dish;
import com.catering.entity.DishSku;
import com.catering.mapper.DishMapper;
import com.catering.mapper.DishSkuMapper;
import com.catering.security.LoginUser;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 菜品服务：分类下的菜品增删改查、上下架、排序、图片、单位，以及 SKU 子资源的维护。
 * <p>
 * 关键约束：
 * <ul>
 *   <li>每个菜品至少一条未删除 SKU——新增、全量保存、删除 SKU 三条路径都校验；</li>
 *   <li>SKU 删除为逻辑删除（I-06 订单明细会引用 sku_id）；</li>
 *   <li>售罄由 SKU 库存派生（全部启用规格 stock 均为 0），不落库；</li>
 *   <li>列表返回最低可售价并带 priceFrom 标记；下架菜品不进顾客端列表（I-05），后台可见；</li>
 *   <li>任何写操作在事务提交后经 {@link DishCacheEvictor} 清该店四类缓存键（后台分类/列表、顾客端分类/列表）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DishService {

    private final DishMapper dishMapper;
    private final DishSkuMapper skuMapper;
    private final DishCategoryService categoryService;
    private final DishStoreGuard storeGuard;
    private final DishCacheService cache;
    private final DishCacheEvictor evictor;
    private final OperationLogService operationLog;

    // ------------------------------------------------------------------ 查询

    /**
     * 菜品分页。categoryId 为空或 0 表示全部分类；status 为空表示不限（后台列表）。
     * 排序取白名单，非法值 4001（在进入缓存键之前拦截）。
     */
    public PageResult<DishVO> page(LoginUser user, Long storeId, Long categoryId,
                                   Integer status, String sort, long pageNum, long pageSize) {
        Long target = storeGuard.resolveReadStore(user, storeId);
        DishSort dishSort = DishSort.of(sort);
        Long categoryFilter = categoryId == null || categoryId == 0 ? 0L : categoryId;
        String statusCode = status == null ? "all" : String.valueOf(status);

        String key = cache.listKey(target, categoryFilter, pageNum, pageSize, dishSort.getCode(), statusCode);
        DishCacheService.Hit<PageResult<DishVO>> hit =
                cache.get(key, new TypeReference<PageResult<DishVO>>() { });
        if (hit != null) {
            return hit.empty()
                    ? PageResult.of(List.of(), 0, pageNum, pageSize)
                    : hit.data();
        }

        LambdaQueryWrapper<Dish> wrapper = new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, target);
        if (categoryFilter != 0) {
            wrapper.eq(Dish::getCategoryId, categoryFilter);
        }
        if (status != null) {
            wrapper.eq(Dish::getStatus, status);
        }
        applySort(wrapper, dishSort);

        Page<Dish> result = dishMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        List<Dish> records = result.getRecords();
        PageResult<DishVO> value = PageResult.of(
                toVOList(records, false), result.getTotal(), result.getCurrent(), result.getSize());
        cache.put(key, value, records.isEmpty());
        return value;
    }

    /** 菜品详情：带 SKU 列表。 */
    public DishVO detail(LoginUser user, Long dishId) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        return toVOList(List.of(dish), true).get(0);
    }

    /** SKU 列表（子资源）。 */
    public List<DishSkuVO> listSkus(LoginUser user, Long dishId) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        return skusOf(dish);
    }

    // ------------------------------------------------------------------ 菜品写

    @Transactional
    public DishVO create(LoginUser user, Long storeId, DishSaveRequest request) {
        Long target = storeGuard.resolveWriteStore(user, storeId);
        assertCategoryInStore(target, request.categoryId());
        String name = request.dishName().trim();
        assertNameUnique(target, name, null);
        validateSkus(request.skus());

        Dish dish = new Dish();
        dish.setStoreId(target);
        dish.setCategoryId(request.categoryId());
        dish.setDishName(name);
        dish.setImageUrl(nullToEmpty(request.imageUrl()));
        dish.setPrice(request.price());
        dish.setUnit(request.unit() == null || request.unit().isBlank() ? "份" : request.unit().trim());
        dish.setDescription(nullToEmpty(request.description()));
        dish.setStatus(1);
        dish.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        dishMapper.insert(dish);

        insertSkus(dish, request.skus());
        operationLog.record(user, "DISH_CREATE", OperationLogService.OBJECT_DISH, dish.getId(),
                "新增菜品：" + name + "，规格 " + request.skus().size() + " 条");
        evictor.onDishChanged(target);
        return detailAfterWrite(dish);
    }

    /**
     * 全量保存：菜品字段与 SKU 列表一起覆盖。skus 中 id 为空的为新增，有 id 的为更新；
     * 未出现在列表里的既有 SKU 逻辑删除。保存后仍须至少一条未删除 SKU，否则 4001。
     */
    @Transactional
    public DishVO update(LoginUser user, Long dishId, DishSaveRequest request) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        assertCategoryInStore(dish.getStoreId(), request.categoryId());
        String name = request.dishName().trim();
        assertNameUnique(dish.getStoreId(), name, dishId);
        validateSkus(request.skus());

        dish.setCategoryId(request.categoryId());
        dish.setDishName(name);
        dish.setImageUrl(nullToEmpty(request.imageUrl()));
        dish.setPrice(request.price());
        dish.setUnit(request.unit() == null || request.unit().isBlank() ? "份" : request.unit().trim());
        dish.setDescription(nullToEmpty(request.description()));
        dish.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        dishMapper.updateById(dish);

        // 全量保存会覆盖规格库存，先记下现存的规格 id，保存后按 id 精确清库存预扣键（I-06）
        List<Long> affectedSkuIds = activeSkus(dish.getId()).stream().map(DishSku::getId).toList();
        syncSkus(dish, request.skus());
        // 全量保存后必须仍有未删除规格
        if (activeSkus(dish.getId()).isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每个菜品至少保留一条规格，不能全部删除");
        }
        operationLog.record(user, "DISH_UPDATE", OperationLogService.OBJECT_DISH, dishId,
                "修改菜品：" + name);
        evictor.onDishChanged(dish.getStoreId(), affectedSkuIds);
        return detailAfterWrite(dish);
    }

    /** 上下架。status=1 上架、0 下架；与售罄是两件事，互不影响。 */
    @Transactional
    public DishVO updateStatus(LoginUser user, Long dishId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "状态只能是 0（下架）或 1（上架）");
        }
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        dish.setStatus(status);
        dishMapper.updateById(dish);
        operationLog.record(user, status == 1 ? "DISH_ON_SALE" : "DISH_OFF_SALE",
                OperationLogService.OBJECT_DISH, dishId, "菜品" + (status == 1 ? "上架" : "下架") + "：" + dish.getDishName());
        evictor.onDishChanged(dish.getStoreId());
        return detailAfterWrite(dish);
    }

    /** 逻辑删除菜品，同时逻辑删除其下 SKU；下次按 id 查询按 404 + 明确 message。 */
    @Transactional
    public void delete(LoginUser user, Long dishId) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        Long storeId = dish.getStoreId();

        dishMapper.deleteById(dishId);
        List<Long> skuIds = activeSkus(dishId).stream().map(DishSku::getId).toList();
        for (DishSku sku : activeSkus(dishId)) {
            skuMapper.deleteById(sku.getId());
        }
        operationLog.record(user, "DISH_DELETE", OperationLogService.OBJECT_DISH, dishId,
                "删除菜品：" + dish.getDishName());
        evictor.onDishChanged(storeId, skuIds);
    }

    // ------------------------------------------------------------------ SKU 写

    @Transactional
    public DishSkuVO addSku(LoginUser user, Long dishId, DishSkuSaveRequest request) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        if (request.id() != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "新增规格不应携带 id");
        }
        DishSku sku = newSku(dish, request, defaultSort(dish));
        skuMapper.insert(sku);
        operationLog.record(user, "SKU_CREATE", OperationLogService.OBJECT_SKU, sku.getId(),
                "菜品 " + dish.getDishName() + " 新增规格：" + sku.getSkuName());
        evictor.onSkuChanged(dish.getStoreId());
        return toSkuVO(sku, dish.getPrice());
    }

    @Transactional
    public DishSkuVO updateSku(LoginUser user, Long dishId, Long skuId, DishSkuSaveRequest request) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        DishSku sku = requireSkuInDish(dishId, skuId);
        applySku(sku, request);
        skuMapper.updateById(sku);
        operationLog.record(user, "SKU_UPDATE", OperationLogService.OBJECT_SKU, skuId,
                "菜品 " + dish.getDishName() + " 修改规格：" + sku.getSkuName());
        evictor.onSkuChanged(dish.getStoreId(), skuId);
        return toSkuVO(sku, dish.getPrice());
    }

    /** 单独调整库存。库存置 0 后，接口按派生出 soldOut=true。 */
    @Transactional
    public DishSkuVO updateStock(LoginUser user, Long dishId, Long skuId, Integer stock) {
        if (stock == null || stock < 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "库存不能小于 0");
        }
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        DishSku sku = requireSkuInDish(dishId, skuId);
        sku.setStock(stock);
        skuMapper.updateById(sku);
        operationLog.record(user, "SKU_STOCK", OperationLogService.OBJECT_SKU, skuId,
                "菜品 " + dish.getDishName() + " 规格 " + sku.getSkuName() + " 库存改为 " + stock);
        evictor.onStockChanged(dish.getStoreId(), skuId);
        return toSkuVO(sku, dish.getPrice());
    }

    /** 逻辑删除 SKU。删除后若该菜品已无未删除规格，4001，不允许删空。 */
    @Transactional
    public void deleteSku(LoginUser user, Long dishId, Long skuId) {
        Dish dish = requireDish(dishId);
        storeGuard.assertOwned(user, dish.getStoreId());
        DishSku sku = requireSkuInDish(dishId, skuId);

        long remaining = activeSkus(dishId).stream().filter(other -> !other.getId().equals(skuId)).count();
        if (remaining == 0) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "每个菜品至少保留一条规格，不能删除最后一条；如需停用请改用下架");
        }
        skuMapper.deleteById(skuId);
        operationLog.record(user, "SKU_DELETE", OperationLogService.OBJECT_SKU, skuId,
                "菜品 " + dish.getDishName() + " 删除规格：" + sku.getSkuName());
        evictor.onSkuChanged(dish.getStoreId(), skuId);
    }

    // ------------------------------------------------------------------ 内部

    private void validateSkus(List<DishSkuSaveRequest> skus) {
        if (skus == null || skus.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "每个菜品至少保留一条规格");
        }
        Set<String> names = new HashSet<>();
        Set<Long> ids = new HashSet<>();
        for (DishSkuSaveRequest sku : skus) {
            String name = sku.skuName() == null ? "" : sku.skuName().trim();
            if (name.isEmpty()) {
                throw new BizException(ErrorCode.PARAM_ERROR, "规格名称不能为空");
            }
            if (!names.add(name)) {
                throw new BizException(ErrorCode.PARAM_ERROR, "同一菜品内规格名不能重复：" + name);
            }
            if (sku.id() != null && !ids.add(sku.id())) {
                throw new BizException(ErrorCode.PARAM_ERROR, "同一规格不能重复提交：" + sku.id());
            }
            if (sku.priceExtra() != null && sku.priceExtra().compareTo(BigDecimal.ZERO) < 0) {
                throw new BizException(ErrorCode.PARAM_ERROR, "规格加价不能小于 0");
            }
        }
    }

    private void insertSkus(Dish dish, List<DishSkuSaveRequest> skus) {
        int order = 1;
        for (DishSkuSaveRequest request : skus) {
            skuMapper.insert(newSku(dish, request, order++));
        }
    }

    /** 全量保存时同步 SKU：更新有 id 的、新增无 id 的、逻辑删除本次未提交的。 */
    private void syncSkus(Dish dish, List<DishSkuSaveRequest> requests) {
        Map<Long, DishSku> existing = activeSkus(dish.getId()).stream()
                .collect(Collectors.toMap(DishSku::getId, s -> s, (a, b) -> a, LinkedHashMap::new));
        Set<Long> kept = new HashSet<>();
        int order = 1;
        for (DishSkuSaveRequest request : requests) {
            if (request.id() != null) {
                DishSku sku = existing.get(request.id());
                if (sku == null) {
                    throw new BizException(ErrorCode.PARAM_ERROR,
                            "规格不存在或不属于该菜品：" + request.id());
                }
                applySku(sku, request);
                skuMapper.updateById(sku);
                kept.add(sku.getId());
            } else {
                skuMapper.insert(newSku(dish, request, order));
            }
            order++;
        }
        for (DishSku sku : existing.values()) {
            if (!kept.contains(sku.getId())) {
                skuMapper.deleteById(sku.getId());
            }
        }
    }

    private DishSku newSku(Dish dish, DishSkuSaveRequest request, int order) {
        DishSku sku = new DishSku();
        sku.setStoreId(dish.getStoreId());
        sku.setDishId(dish.getId());
        sku.setStatus(1);
        applySku(sku, request);
        if (request.sortNo() == null) {
            sku.setSortNo(order);
        }
        return sku;
    }

    private void applySku(DishSku sku, DishSkuSaveRequest request) {
        sku.setSkuName(request.skuName().trim());
        sku.setPriceExtra(request.priceExtra());
        sku.setStock(request.stock());
        if (request.sortNo() != null) {
            sku.setSortNo(request.sortNo());
        }
    }

    private int defaultSort(Dish dish) {
        return activeSkus(dish.getId()).size() + 1;
    }

    private List<DishSku> activeSkus(Long dishId) {
        return skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                .eq(DishSku::getDishId, dishId)
                .orderByAsc(DishSku::getSortNo)
                .orderByAsc(DishSku::getId));
    }

    private DishSku requireSkuInDish(Long dishId, Long skuId) {
        DishSku sku = skuMapper.selectById(skuId);
        if (sku == null || !sku.getDishId().equals(dishId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "规格不存在或不属于该菜品");
        }
        return sku;
    }

    private Dish requireDish(Long dishId) {
        Dish dish = dishMapper.selectById(dishId);
        if (dish == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "菜品不存在或已删除");
        }
        return dish;
    }

    private void assertCategoryInStore(Long storeId, Long categoryId) {
        var category = categoryService.requireCategory(categoryId);
        if (!category.getStoreId().equals(storeId)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "所选分类不属于当前门店");
        }
    }

    private void assertNameUnique(Long storeId, String name, Long excludeId) {
        Long exists = dishMapper.selectCount(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, storeId)
                .eq(Dish::getDishName, name)
                .ne(excludeId != null, Dish::getId, excludeId));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该门店下菜品名已存在：" + name);
        }
    }

    private void applySort(LambdaQueryWrapper<Dish> wrapper, DishSort sort) {
        switch (sort) {
            case SORT_DESC -> wrapper.orderByDesc(Dish::getSortNo);
            case PRICE_ASC -> wrapper.orderByAsc(Dish::getPrice);
            case PRICE_DESC -> wrapper.orderByDesc(Dish::getPrice);
            case NAME_ASC -> wrapper.orderByAsc(Dish::getDishName);
            case UPDATED_DESC -> wrapper.orderByDesc(Dish::getUpdatedAt);
            default -> wrapper.orderByAsc(Dish::getSortNo);
        }
        wrapper.orderByAsc(Dish::getId);
    }

    private DishVO detailAfterWrite(Dish dish) {
        return toVOList(List.of(dish), true).get(0);
    }

    /** 列表/详情共用转换；列表刻意不查 SKU 明细时仍需要聚合库存与最低价，故统一按菜品 id 批量查 SKU。 */
    private List<DishVO> toVOList(List<Dish> dishes, boolean withSkus) {
        if (dishes.isEmpty()) {
            return List.of();
        }
        List<Long> dishIds = dishes.stream().map(Dish::getId).toList();
        Map<Long, List<DishSku>> skuMap = skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                        .in(DishSku::getDishId, dishIds)
                        .orderByAsc(DishSku::getSortNo)
                        .orderByAsc(DishSku::getId))
                .stream()
                .collect(Collectors.groupingBy(DishSku::getDishId, LinkedHashMap::new, Collectors.toList()));

        Map<Long, String> categoryNames = categoryNames(dishes.stream().map(Dish::getCategoryId).distinct().toList());

        List<DishVO> result = new ArrayList<>(dishes.size());
        for (Dish dish : dishes) {
            List<DishSku> skus = skuMap.getOrDefault(dish.getId(), List.of());
            BigDecimal minPrice = minSalePrice(dish, skus);
            boolean priceFrom = skus.stream()
                    .anyMatch(s -> salePrice(dish, s).compareTo(minPrice) > 0);
            boolean soldOut = isSoldOut(skus);
            List<DishSkuVO> skuVOs = withSkus
                    ? skus.stream().map(s -> toSkuVO(s, dish.getPrice())).toList()
                    : null;
            result.add(new DishVO(dish.getId(), dish.getStoreId(), dish.getCategoryId(),
                    categoryNames.get(dish.getCategoryId()), dish.getDishName(), dish.getImageUrl(),
                    dish.getPrice(), dish.getUnit(), dish.getDescription(), dish.getStatus(),
                    dish.getStatus() == null ? "" : (dish.getStatus() == 1 ? "上架" : "下架"),
                    dish.getSortNo(), minPrice, priceFrom, soldOut, skuVOs));
        }
        return result;
    }

    private List<DishSkuVO> skusOf(Dish dish) {
        return activeSkus(dish.getId()).stream().map(s -> toSkuVO(s, dish.getPrice())).toList();
    }

    private Map<Long, String> categoryNames(List<Long> categoryIds) {
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        return categoryService.categoryNames(categoryIds);
    }

    /** 最低可售价与售罄算式集中在 {@link DishPricing}，后台与顾客端共用同一份。 */
    private static BigDecimal minSalePrice(Dish dish, List<DishSku> skus) {
        return DishPricing.minSalePrice(dish, skus);
    }

    private static boolean isSoldOut(List<DishSku> skus) {
        return DishPricing.isSoldOut(skus);
    }

    private static BigDecimal salePrice(Dish dish, DishSku sku) {
        return DishPricing.salePrice(dish, sku);
    }

    private DishSkuVO toSkuVO(DishSku sku, BigDecimal basePrice) {
        BigDecimal base = basePrice == null ? BigDecimal.ZERO : basePrice;
        BigDecimal extra = sku.getPriceExtra() == null ? BigDecimal.ZERO : sku.getPriceExtra();
        boolean soldOut = sku.getStock() == null || sku.getStock() == 0;
        return new DishSkuVO(sku.getId(), sku.getDishId(), sku.getSkuName(), extra, base.add(extra),
                sku.getStock(), soldOut, sku.getStatus(), sku.getSortNo());
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}