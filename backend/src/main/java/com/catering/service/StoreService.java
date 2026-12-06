package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.ErrorCode;
import com.catering.common.PageResult;
import com.catering.dto.StoreSaveRequest;
import com.catering.dto.StoreVO;
import com.catering.entity.DiningTable;
import com.catering.entity.Store;
import com.catering.mapper.DiningTableMapper;
import com.catering.mapper.StoreMapper;
import com.catering.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 门店服务。总部可跨店查询与维护；店长只能看本店一条，门店写操作一律仅总部。
 * <p>
 * 店长过滤下沉到 SQL：分页查询在 SQL 层带上 id = token.storeId，total 是过滤后的数量，
 * 不会把全部门店数暴露给店长，也不是「查出全表再在 Java 里筛」。
 */
@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreMapper storeMapper;
    private final DiningTableMapper tableMapper;

    /**
     * 门店分页列表。总部返回全部门店；店长只返回本店一条。
     */
    public PageResult<StoreVO> page(LoginUser user, long pageNum, long pageSize) {
        Page<Store> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<Store> wrapper = new LambdaQueryWrapper<Store>()
                .orderByAsc(Store::getId);
        if (!user.isHq()) {
            wrapper.eq(Store::getId, user.getStoreId());
        }
        Page<Store> result = storeMapper.selectPage(page, wrapper);
        return PageResult.of(result.getRecords().stream().map(StoreService::toVO).toList(),
                result.getTotal(), result.getCurrent(), result.getSize());
    }

    /** 门店详情。店长访问别家门店由调用方先行校验，这里只负责存在性。 */
    public StoreVO detail(Long storeId) {
        return toVO(requireStore(storeId));
    }

    @Transactional
    public StoreVO create(StoreSaveRequest request) {
        Store store = new Store();
        store.setStoreCode(request.storeCode().trim());
        store.setStoreName(request.storeName().trim());
        store.setAddress(request.address() == null ? "" : request.address().trim());
        store.setPhone(request.phone() == null ? "" : request.phone().trim());
        store.setBusinessStatus(1);
        store.setStoreId(0L);
        try {
            storeMapper.insert(store);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "门店编码已存在：" + request.storeCode());
        }
        // store_id 回填为本店主键，与 init_data.sql 的约定一致
        store.setStoreId(store.getId());
        storeMapper.updateById(store);
        return toVO(store);
    }

    /** 修改门店。storeCode 不可改，故不参与更新。 */
    @Transactional
    public StoreVO update(Long storeId, StoreSaveRequest request) {
        Store store = requireStore(storeId);
        store.setStoreName(request.storeName().trim());
        store.setAddress(request.address() == null ? "" : request.address().trim());
        store.setPhone(request.phone() == null ? "" : request.phone().trim());
        storeMapper.updateById(store);
        return toVO(store);
    }

    /**
     * 停用与启用。停用前校验该店是否仍有未删除桌台——门店下存在桌台时拒绝停用，
     * 与任务书 I-03 验收「门店下存在桌台时停用应被拒绝并给出提示」一致。
     */
    @Transactional
    public StoreVO updateStatus(Long storeId, Integer businessStatus) {
        Store store = requireStore(storeId);
        if (Integer.valueOf(0).equals(businessStatus)) {
            Long tables = tableMapper.selectCount(new LambdaQueryWrapper<DiningTable>()
                    .eq(DiningTable::getStoreId, storeId));
            if (tables != null && tables > 0) {
                throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED,
                        "该门店下仍有 " + tables + " 个桌台，请先删除桌台后再停用");
            }
        }
        store.setBusinessStatus(businessStatus);
        storeMapper.updateById(store);
        return toVO(store);
    }

    public Store requireStore(Long storeId) {
        Store store = storeMapper.selectById(storeId);
        if (store == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "门店不存在");
        }
        return store;
    }

    /** 兼容 I-02 已冻结的调用点：门店详情实体。 */
    public Store getById(Long storeId) {
        return requireStore(storeId);
    }

    static StoreVO toVO(Store store) {
        return new StoreVO(store.getId(), store.getStoreCode(), store.getStoreName(),
                store.getAddress(), store.getPhone(), store.getBusinessStatus());
    }
}