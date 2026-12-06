package com.catering.dto;

/**
 * 门店只读视图。不含任何敏感字段。
 */
public record StoreVO(Long id, String storeCode, String storeName, String address, String phone,
                      Integer businessStatus) {
}