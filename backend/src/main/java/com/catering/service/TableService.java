package com.catering.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.catering.common.BizException;
import com.catering.common.DiningTableStatus;
import com.catering.common.ErrorCode;
import com.catering.common.PageResult;
import com.catering.dto.TableSaveRequest;
import com.catering.dto.TableVO;
import com.catering.entity.DiningTable;
import com.catering.mapper.DiningTableMapper;
import com.catering.security.LoginUser;
import com.catering.security.QrSignUtil;
import com.catering.security.StoreScopeInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 桌台服务。店长只能维护本店桌台，总部需显式指定 storeId。
 * <p>
 * 新建桌台只写 status=0（空闲），修改桌台不触碰 status——状态由开台/下单/结账/清台写入，
 * 本服务不提供任何改状态的能力。
 */
@Service
@RequiredArgsConstructor
public class TableService {

    private final DiningTableMapper tableMapper;
    private final StoreService storeService;
    private final QrSignUtil qrSignUtil;

    public PageResult<TableVO> page(LoginUser user, Long storeId, long pageNum, long pageSize) {
        Page<DiningTable> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<DiningTable> wrapper = new LambdaQueryWrapper<DiningTable>()
                .orderByAsc(DiningTable::getTableNo);
        if (user.isHq()) {
            if (storeId != null) {
                wrapper.eq(DiningTable::getStoreId, storeId);
            }
        } else {
            // 店长的门店范围只来自令牌，SQL 层过滤，total 是过滤后的数量
            wrapper.eq(DiningTable::getStoreId, user.getStoreId());
        }
        Page<DiningTable> result = tableMapper.selectPage(page, wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toVO).toList(),
                result.getTotal(), result.getCurrent(), result.getSize());
    }

    @Transactional
    public TableVO create(LoginUser user, Long storeId, TableSaveRequest request) {
        Long targetStore = resolveStoreId(user, storeId);
        storeService.requireStore(targetStore);

        DiningTable table = new DiningTable();
        table.setStoreId(targetStore);
        table.setTableNo(request.tableNo().trim());
        table.setArea(request.area() == null || request.area().isBlank() ? "默认区域" : request.area().trim());
        table.setSeats(request.seats());
        table.setStatus(DiningTableStatus.IDLE.getCode());
        try {
            tableMapper.insert(table);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该门店下桌号已存在：" + request.tableNo());
        }
        return toVO(table);
    }

    @Transactional
    public TableVO update(LoginUser user, Long tableId, TableSaveRequest request) {
        DiningTable table = requireTable(tableId);
        StoreScopeInterceptor.assertStoreAccess(table.getStoreId());
        table.setTableNo(request.tableNo().trim());
        table.setArea(request.area() == null || request.area().isBlank() ? "默认区域" : request.area().trim());
        table.setSeats(request.seats());
        try {
            tableMapper.updateById(table);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该门店下桌号已存在：" + request.tableNo());
        }
        return toVO(table);
    }

    @Transactional
    public void delete(LoginUser user, Long tableId) {
        DiningTable table = requireTable(tableId);
        StoreScopeInterceptor.assertStoreAccess(table.getStoreId());
        if (!Integer.valueOf(DiningTableStatus.IDLE.getCode()).equals(table.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_NOT_ALLOWED, "桌台非空闲状态，不能删除");
        }
        tableMapper.deleteById(tableId);
    }

    /** 二维码：返回签名内容，前端据此渲染；tableId 与门店归属先校验。 */
    public String qrCode(Long tableId) {
        DiningTable table = requireTable(tableId);
        StoreScopeInterceptor.assertStoreAccess(table.getStoreId());
        return qrSignUtil.qrContent(table.getStoreId(), table.getId());
    }

    private Long resolveStoreId(LoginUser user, Long storeId) {
        if (user.isHq()) {
            if (storeId == null) {
                throw new BizException(ErrorCode.PARAM_ERROR, "总部分支须指定门店 storeId");
            }
            return storeId;
        }
        if (storeId != null && !storeId.equals(user.getStoreId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问其他门店的数据");
        }
        return user.getStoreId();
    }

    private DiningTable requireTable(Long tableId) {
        DiningTable table = tableMapper.selectById(tableId);
        if (table == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "桌台不存在");
        }
        return table;
    }

    /**
     * 二维码内容由 storeId + tableId 实时签名生成，库里不存——避免过期数据成为第二真相。
     */
    private TableVO toVO(DiningTable table) {
        DiningTableStatus status = statusOf(table.getStatus());
        String qrCode = qrSignUtil.qrContent(table.getStoreId(), table.getId());
        return new TableVO(table.getId(), table.getStoreId(), table.getTableNo(), table.getArea(),
                status.getCode(), status.getLabel(), status.getColor(), table.getSeats(), qrCode);
    }

    private static DiningTableStatus statusOf(Integer code) {
        for (DiningTableStatus value : DiningTableStatus.values()) {
            if (value.getCode() == (code == null ? -1 : code)) {
                return value;
            }
        }
        throw new BizException(ErrorCode.ERROR, "桌台状态值非法：" + code);
    }
}