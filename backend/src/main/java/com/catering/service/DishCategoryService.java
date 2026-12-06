package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.PageResult;
import com.catering.dto.DishCategorySaveRequest;
import com.catering.dto.DishCategoryVO;
import com.catering.entity.Dish;
import com.catering.entity.DishCategory;
import com.catering.mapper.DishCategoryMapper;
import com.catering.mapper.DishMapper;
import com.catering.security.LoginUser;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 分类服务：本店分类的增删改查、排序、启用停用。
 * <p>
 * 同店分类名唯一由事务内查重保证（无物理唯一键，见交接卡遗留问题）；分类下仍有未删除菜品时，
 * 删除或停用返回 4001 并提示先处理菜品。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DishCategoryService {

    private final DishCategoryMapper categoryMapper;
    private final DishMapper dishMapper;
    private final DishStoreGuard storeGuard;
    private final DishCacheService cache;
    private final DishCacheEvictor evictor;
    private final OperationLogService operationLog;

    public PageResult<DishCategoryVO> page(LoginUser user, Long storeId, long pageNum, long pageSize) {
        Long target = storeGuard.resolveReadStore(user, storeId);

        String key = cache.categoryKey(target);
        DishCacheService.Hit<PageResult<DishCategoryVO>> hit =
                cache.get(key, new TypeReference<PageResult<DishCategoryVO>>() { });
        if (hit != null) {
            return hit.empty()
                    ? PageResult.of(List.of(), 0, pageNum, pageSize)
                    : hit.data();
        }

        Page<DishCategory> page = new Page<>(pageNum, pageSize);
        Page<DishCategory> result = categoryMapper.selectPage(page, new LambdaQueryWrapper<DishCategory>()
                .eq(DishCategory::getStoreId, target)
                .orderByAsc(DishCategory::getSortNo)
                .orderByAsc(DishCategory::getId));

        List<DishCategory> records = result.getRecords();
        Map<Long, Long> counts = dishCounts(target, records.stream().map(DishCategory::getId).toList());
        List<DishCategoryVO> list = records.stream()
                .map(c -> toVO(c, counts.getOrDefault(c.getId(), 0L)))
                .toList();
        PageResult<DishCategoryVO> value = PageResult.of(list, result.getTotal(), result.getCurrent(), result.getSize());
        cache.put(key, value, list.isEmpty());
        return value;
    }

    @Transactional
    public DishCategoryVO create(LoginUser user, Long storeId, DishCategorySaveRequest request) {
        Long target = storeGuard.resolveWriteStore(user, storeId);
        String name = request.categoryName().trim();
        assertNameUnique(target, name, null);

        DishCategory entity = new DishCategory();
        entity.setStoreId(target);
        entity.setCategoryName(name);
        entity.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        entity.setStatus(1);
        categoryMapper.insert(entity);
        operationLog.record(user, "CATEGORY_CREATE", OperationLogService.OBJECT_CATEGORY, entity.getId(),
                "新增分类：" + name);
        evictor.onCategoryChanged(target);
        return toVO(entity, 0L);
    }

    @Transactional
    public DishCategoryVO update(LoginUser user, Long categoryId, DishCategorySaveRequest request) {
        DishCategory entity = requireCategory(categoryId);
        storeGuard.assertOwned(user, entity.getStoreId());
        String name = request.categoryName().trim();
        assertNameUnique(entity.getStoreId(), name, categoryId);

        entity.setCategoryName(name);
        entity.setSortNo(request.sortNo() == null ? 0 : request.sortNo());
        categoryMapper.updateById(entity);
        operationLog.record(user, "CATEGORY_UPDATE", OperationLogService.OBJECT_CATEGORY, categoryId,
                "修改分类：" + name);
        evictor.onCategoryChanged(entity.getStoreId());
        return toVO(entity, countDishes(entity.getStoreId(), categoryId));
    }

    /** 启用停用。停用时分类下仍有未删除菜品 → 4001。 */
    @Transactional
    public DishCategoryVO updateStatus(LoginUser user, Long categoryId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "状态只能是 0（禁用）或 1（启用）");
        }
        DishCategory entity = requireCategory(categoryId);
        storeGuard.assertOwned(user, entity.getStoreId());

        long dishes = countDishes(entity.getStoreId(), categoryId);
        if (status == 0 && dishes > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "该分类下仍有 " + dishes + " 个菜品，请先删除或移出菜品后再停用");
        }
        entity.setStatus(status);
        categoryMapper.updateById(entity);
        operationLog.record(user, status == 1 ? "CATEGORY_ENABLE" : "CATEGORY_DISABLE",
                OperationLogService.OBJECT_CATEGORY, categoryId, "分类状态改为 " + status);
        evictor.onCategoryChanged(entity.getStoreId());
        return toVO(entity, dishes);
    }

    /** 逻辑删除。分类下仍有未删除菜品 → 4001。 */
    @Transactional
    public void delete(LoginUser user, Long categoryId) {
        DishCategory entity = requireCategory(categoryId);
        storeGuard.assertOwned(user, entity.getStoreId());

        long dishes = countDishes(entity.getStoreId(), categoryId);
        if (dishes > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "该分类下仍有 " + dishes + " 个菜品，请先删除或移出菜品后再删除分类");
        }
        categoryMapper.deleteById(categoryId);
        operationLog.record(user, "CATEGORY_DELETE", OperationLogService.OBJECT_CATEGORY, categoryId,
                "删除分类：" + entity.getCategoryName());
        evictor.onCategoryChanged(entity.getStoreId());
    }

    /** 供菜品服务校验分类归属与本店范围。 */
    public DishCategory requireCategory(Long categoryId) {
        DishCategory entity = categoryMapper.selectById(categoryId);
        if (entity == null) {
            // 逻辑删除后按 404 处理，message 明确
            throw new BizException(ErrorCode.NOT_FOUND, "分类不存在或已删除");
        }
        return entity;
    }

    /** 批量取分类名，供菜品列表展示 categoryName，避免逐条查库。 */
    public Map<Long, String> categoryNames(List<Long> categoryIds) {
        if (categoryIds == null || categoryIds.isEmpty()) {
            return Map.of();
        }
        return categoryMapper.selectBatchIds(categoryIds).stream()
                .collect(Collectors.toMap(DishCategory::getId, DishCategory::getCategoryName, (a, b) -> a));
    }

    private void assertNameUnique(Long storeId, String name, Long excludeId) {
        Long exists = categoryMapper.selectCount(new LambdaQueryWrapper<DishCategory>()
                .eq(DishCategory::getStoreId, storeId)
                .eq(DishCategory::getCategoryName, name)
                .ne(excludeId != null, DishCategory::getId, excludeId));
        if (exists != null && exists > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该门店下分类名已存在：" + name);
        }
    }

    private long countDishes(Long storeId, Long categoryId) {
        Long count = dishMapper.selectCount(new LambdaQueryWrapper<Dish>()
                .eq(Dish::getStoreId, storeId)
                .eq(Dish::getCategoryId, categoryId));
        return count == null ? 0 : count;
    }

    /** 一次查出多个分类的菜品数，避免 N+1。 */
    private Map<Long, Long> dishCounts(Long storeId, List<Long> categoryIds) {
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        List<Dish> dishes = dishMapper.selectList(new LambdaQueryWrapper<Dish>()
                .select(Dish::getCategoryId)
                .eq(Dish::getStoreId, storeId)
                .in(Dish::getCategoryId, categoryIds));
        return dishes.stream().collect(Collectors.groupingBy(Dish::getCategoryId, Collectors.counting()));
    }

    private DishCategoryVO toVO(DishCategory entity, long dishCount) {
        return new DishCategoryVO(entity.getId(), entity.getStoreId(), entity.getCategoryName(),
                entity.getSortNo(), entity.getStatus(), statusLabel(entity.getStatus()), dishCount);
    }

    static String statusLabel(Integer status) {
        return Integer.valueOf(1).equals(status) ? "启用" : "禁用";
    }
}