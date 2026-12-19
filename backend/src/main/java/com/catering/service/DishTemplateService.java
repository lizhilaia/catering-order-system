package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.dto.DishTemplatePublishRequest;
import com.catering.dto.DishTemplatePublishVO;
import com.catering.entity.Dish;
import com.catering.entity.DishCategory;
import com.catering.entity.DishSku;
import com.catering.entity.Store;
import com.catering.mapper.DishCategoryMapper;
import com.catering.mapper.DishMapper;
import com.catering.mapper.DishSkuMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 总部统一菜库：总部模板存于同一套 dish_category / dish / dish_sku 表的 {@code store_id=0} 行，
 * 门店维护自己的副本；本服务负责「模板 → 门店」的下发与覆盖。
 *
 * <h3>下发 / 覆盖口径</h3>
 * <ul>
 *   <li>只下发模板中启用（status=1）的分类、菜品与规格；</li>
 *   <li>门店侧先按 {@code template_id} 查找对应行，找不到再按同名分类/菜名/规格名认领（首次下发可接管既有菜），仍找不到才新建；</li>
 *   <li>覆盖模板来源字段：名称、分类归属、基础价、单位、简介、图片、排序、规格名与规格加价；
 *       <b>保留门店侧状态</b>（上下架/规格启停）、<b>库存</b>（已存在的规格不动库存，新建规格用请求的 defaultStock，缺省 100）；</li>
 *   <li>门店自建的分类/菜品/规格（template_id=0）不受影响；再次下发按 template_id 幂等更新，不会重复建菜。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DishTemplateService {

    /** 总部模板行的 store_id。 */
    public static final long TEMPLATE_STORE_ID = 0L;
    static final int MAX_STORES = 200;
    static final int DEFAULT_STOCK = 100;
    static final int MAX_STOCK = 999_999;

    private final StoreMapper storeMapper;
    private final DishCategoryMapper categoryMapper;
    private final DishMapper dishMapper;
    private final DishSkuMapper skuMapper;
    private final DishCacheEvictor evictor;
    private final OperationLogService operationLog;

    @Transactional
    public DishTemplatePublishVO publish(LoginUser user, DishTemplatePublishRequest request) {
        if (user == null || !user.isHq()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅总部管理员可下发总部菜库");
        }
        if (request == null || request.storeIds() == null || request.storeIds().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择要下发的门店");
        }
        List<Long> storeIds = request.storeIds().stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (storeIds.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择要下发的门店");
        }
        if (storeIds.size() > MAX_STORES) {
            throw new BizException(ErrorCode.PARAM_ERROR, "单次最多下发 " + MAX_STORES + " 家门店");
        }
        if (storeIds.stream().anyMatch(id -> id <= 0)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "下发门店不合法");
        }
        int defaultStock = request.defaultStock() == null ? DEFAULT_STOCK : request.defaultStock();
        if (defaultStock < 0 || defaultStock > MAX_STOCK) {
            throw new BizException(ErrorCode.PARAM_ERROR, "默认库存允许 0–999999");
        }

        Map<Long, Store> storeById = storeMapper.selectBatchIds(storeIds).stream()
                .collect(Collectors.toMap(Store::getId, s -> s, (a, b) -> a));
        if (storeById.size() != storeIds.size()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "包含不存在的门店");
        }

        List<DishCategory> tplCategories = categoryMapper.selectList(new LambdaQueryWrapper<DishCategory>()
                .eq(DishCategory::getStoreId, TEMPLATE_STORE_ID)
                .eq(DishCategory::getStatus, 1)
                .orderByAsc(DishCategory::getSortNo)
                .orderByAsc(DishCategory::getId));
        List<Dish> tplDishes = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, TEMPLATE_STORE_ID)
                .eq(Dish::getStatus, 1)
                .orderByAsc(Dish::getSortNo)
                .orderByAsc(Dish::getId));
        if (tplDishes.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "总部菜库暂无可下发的菜品模板");
        }
        Map<Long, List<DishSku>> tplSkusByDish = loadSkus(
                tplDishes.stream().map(Dish::getId).toList(), TEMPLATE_STORE_ID).stream()
                .collect(Collectors.groupingBy(DishSku::getDishId, LinkedHashMap::new, Collectors.toList()));

        List<DishTemplatePublishVO.StoreResult> results = new ArrayList<>(storeIds.size());
        for (Long storeId : storeIds) {
            results.add(publishToStore(storeById.get(storeId), tplCategories, tplDishes, tplSkusByDish, defaultStock));
        }
        String summary = results.stream()
                .map(r -> r.storeName() + "(新增菜" + r.dishesCreated() + "/更新菜" + r.dishesUpdated() + ")")
                .collect(Collectors.joining("；"));
        operationLog.record(user, "DISH_TEMPLATE_PUBLISH", OperationLogService.OBJECT_DISH, 0L,
                "总部菜库下发到 " + results.size() + " 家门店：" + summary);
        return new DishTemplatePublishVO(results);
    }

    // ---------------------------------------------------------------- 单店下发

    private DishTemplatePublishVO.StoreResult publishToStore(Store store, List<DishCategory> tplCategories,
                                                             List<Dish> tplDishes,
                                                             Map<Long, List<DishSku>> tplSkusByDish,
                                                             int defaultStock) {
        Long storeId = store.getId();
        int categoriesCreated = 0;
        int categoriesUpdated = 0;
        int dishesCreated = 0;
        int dishesUpdated = 0;
        int skusCreated = 0;
        int skusUpdated = 0;
        boolean changed = false;

        Map<Long, Long> categoryMapping = new LinkedHashMap<>();
        for (DishCategory tpl : tplCategories) {
            DishCategory local = findLocalCategory(storeId, tpl);
            if (local == null) {
                local = new DishCategory();
                local.setStoreId(storeId);
                local.setTemplateId(tpl.getId());
                local.setCategoryName(tpl.getCategoryName());
                local.setSortNo(tpl.getSortNo() == null ? 0 : tpl.getSortNo());
                local.setStatus(1);
                categoryMapper.insert(local);
                categoriesCreated++;
                changed = true;
            } else {
                local.setTemplateId(tpl.getId());
                local.setCategoryName(tpl.getCategoryName());
                if (tpl.getSortNo() != null) {
                    local.setSortNo(tpl.getSortNo());
                }
                categoryMapper.updateById(local);
                categoriesUpdated++;
                changed = true;
            }
            categoryMapping.put(tpl.getId(), local.getId());
        }

        for (Dish tpl : tplDishes) {
            Long categoryId = categoryMapping.get(tpl.getCategoryId());
            if (categoryId == null) {
                // 模板菜品挂在一个未启用/未下发的模板分类下：跳过，不建无分类的菜
                continue;
            }
            Long templateId = tpl.getId();
            Dish local = findLocalDish(storeId, templateId, tpl.getDishName());
            boolean isNew = local == null;
            if (isNew) {
                local = new Dish();
                local.setStoreId(storeId);
                local.setTemplateId(templateId);
                local.setStatus(1);
            } else {
                local.setTemplateId(templateId);
            }
            local.setCategoryId(categoryId);
            local.setDishName(tpl.getDishName());
            local.setImageUrl(tpl.getImageUrl() == null ? "" : tpl.getImageUrl());
            local.setPrice(tpl.getPrice() == null ? BigDecimal.ZERO : tpl.getPrice());
            local.setUnit(tpl.getUnit() == null || tpl.getUnit().isBlank() ? "份" : tpl.getUnit());
            local.setDescription(tpl.getDescription() == null ? "" : tpl.getDescription());
            local.setSortNo(tpl.getSortNo() == null ? 0 : tpl.getSortNo());
            if (isNew) {
                dishMapper.insert(local);
                dishesCreated++;
            } else {
                // 保留门店上下架状态（local.status 未被覆盖）
                dishMapper.updateById(local);
                dishesUpdated++;
            }
            changed = true;

            List<DishSku> tplSkus = tplSkusByDish.getOrDefault(templateId, List.of());
            List<DishSku> localSkus = loadSkus(List.of(local.getId()), storeId);
            Set<Long> claimed = new LinkedHashSet<>();
            int order = 1;
            for (DishSku tplSku : tplSkus) {
                DishSku sku = matchLocalSku(localSkus, claimed, tplSku);
                if (sku == null) {
                    sku = new DishSku();
                    sku.setStoreId(storeId);
                    sku.setTemplateId(tplSku.getId());
                    sku.setDishId(local.getId());
                    sku.setSkuName(tplSku.getSkuName());
                    sku.setPriceExtra(tplSku.getPriceExtra() == null ? BigDecimal.ZERO : tplSku.getPriceExtra());
                    sku.setStock(defaultStock);
                    sku.setStatus(1);
                    sku.setSortNo(tplSku.getSortNo() == null ? order : tplSku.getSortNo());
                    skuMapper.insert(sku);
                    claimed.add(sku.getId());
                    skusCreated++;
                } else {
                    sku.setTemplateId(tplSku.getId());
                    sku.setSkuName(tplSku.getSkuName());
                    sku.setPriceExtra(tplSku.getPriceExtra() == null ? BigDecimal.ZERO : tplSku.getPriceExtra());
                    if (tplSku.getSortNo() != null) {
                        sku.setSortNo(tplSku.getSortNo());
                    }
                    if (sku.getStock() == null) {
                        sku.setStock(defaultStock);
                    }
                    // 保留门店库存与规格启停状态
                    skuMapper.updateById(sku);
                    claimed.add(sku.getId());
                    skusUpdated++;
                }
                changed = true;
                order++;
            }
        }

        if (changed) {
            evictor.onDishChanged(storeId);
        }
        log.info("总部菜库下发 storeId={} 分类+{}/~{} 菜品+{}/~{} 规格+{}/~{}",
                storeId, categoriesCreated, categoriesUpdated, dishesCreated, dishesUpdated, skusCreated, skusUpdated);
        return new DishTemplatePublishVO.StoreResult(storeId,
                store.getStoreName() == null ? "" : store.getStoreName(),
                categoriesCreated, categoriesUpdated, dishesCreated, dishesUpdated, skusCreated, skusUpdated);
    }

    // ---------------------------------------------------------------- 查找与匹配

    private DishCategory findLocalCategory(Long storeId, DishCategory tpl) {
        List<DishCategory> byTemplate = categoryMapper.selectList(new LambdaQueryWrapper<DishCategory>()
                .eq(DishCategory::getStoreId, storeId)
                .eq(DishCategory::getTemplateId, tpl.getId())
                .orderByAsc(DishCategory::getId));
        if (!byTemplate.isEmpty()) {
            return byTemplate.get(0);
        }
        List<DishCategory> byName = categoryMapper.selectList(new LambdaQueryWrapper<DishCategory>()
                .eq(DishCategory::getStoreId, storeId)
                .eq(DishCategory::getCategoryName, tpl.getCategoryName())
                .orderByAsc(DishCategory::getId));
        return byName.isEmpty() ? null : byName.get(0);
    }

    private Dish findLocalDish(Long storeId, Long templateId, String dishName) {
        List<Dish> byTemplate = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, storeId)
                .eq(Dish::getTemplateId, templateId)
                .orderByAsc(Dish::getId));
        if (!byTemplate.isEmpty()) {
            return byTemplate.get(0);
        }
        List<Dish> byName = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, storeId)
                .eq(Dish::getDishName, dishName)
                .orderByAsc(Dish::getId));
        return byName.isEmpty() ? null : byName.get(0);
    }

    /** 先按模板规格主键匹配；再按规格名认领门店既有同名规格（首次下发接管）；已被认领的不重复匹配。 */
    private DishSku matchLocalSku(List<DishSku> localSkus, Set<Long> claimed, DishSku tplSku) {
        for (DishSku sku : localSkus) {
            if (!claimed.contains(sku.getId())
                    && sku.getTemplateId() != null
                    && sku.getTemplateId().equals(tplSku.getId())) {
                return sku;
            }
        }
        for (DishSku sku : localSkus) {
            if (!claimed.contains(sku.getId())
                    && tplSku.getSkuName() != null
                    && tplSku.getSkuName().equals(sku.getSkuName())) {
                return sku;
            }
        }
        return null;
    }

    private List<DishSku> loadSkus(List<Long> dishIds, Long storeId) {
        if (dishIds.isEmpty()) {
            return List.of();
        }
        return skuMapper.selectList(new LambdaQueryWrapper<DishSku>()
                .eq(DishSku::getStoreId, storeId)
                .in(DishSku::getDishId, dishIds)
                .orderByAsc(DishSku::getSortNo)
                .orderByAsc(DishSku::getId));
    }
}
