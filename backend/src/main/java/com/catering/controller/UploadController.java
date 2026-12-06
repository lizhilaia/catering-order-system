package com.catering.controller;

import com.catering.common.Result;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.ImageUploadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 图片上传接口（I-04）。本轮落本地磁盘，不接对象存储。
 * <p>
 * storeId 规则：店长忽略传入值、一律用令牌门店；总部必须传，缺省 4001。
 * 落盘目录只由服务端确定的 storeId 拼装，前端文件名不参与路径。
 */
@Tag(name = "图片上传", description = "菜品图片上传（jpg/jpeg/png，≤2MB，魔数校验，I-04）")
@RestController
@RequestMapping("/api/admin/uploads")
@RequiredArgsConstructor
public class UploadController {

    private final ImageUploadService uploadService;

    @Operation(summary = "上传菜品图片",
            description = "返回 /uploads/{storeId}/yyyymm/{uuid}.{ext} 相对 URL，不带域名。"
                    + "按文件头魔数校验真实类型，扩展名与 Content-Type 不被信任；svg/gif 一律拒绝。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "上传成功，返回相对 URL"),
            @ApiResponse(responseCode = "400", description = "类型不符、超过 2MB 或总部未指定 storeId（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "跨门店（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping(value = "/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequirePermission(PermissionCode.DISH_MANAGE_CODE)
    public Result<String> uploadImage(@RequestParam(required = false) Long storeId,
                                      @RequestPart("file") MultipartFile file) {
        return Result.success(uploadService.upload(UserContext.require(), storeId, file));
    }
}