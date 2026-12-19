package com.catering.controller;

import com.catering.common.Result;
import com.catering.dto.DishTemplatePublishRequest;
import com.catering.dto.DishTemplatePublishVO;
import com.catering.security.PermissionCode;
import com.catering.security.RequirePermission;
import com.catering.security.UserContext;
import com.catering.service.DishTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 总部统一菜库：模板维护复用现有菜品/分类接口（{@code storeId=0}，仅总部可用），
 * 本控制器只提供「模板 → 门店」的下发入口。
 */
@Tag(name = "总部菜库", description = "总部统一菜库模板下发（dish:template，仅 HQ_ADMIN）")
@RestController
@RequestMapping("/api/admin/dish-templates")
@RequiredArgsConstructor
public class DishTemplateController {

    private final DishTemplateService dishTemplateService;

    @Operation(summary = "下发总部菜库到门店",
            description = "把总部菜库模板（storeId=0 的启用分类/菜品/规格）下发到指定门店："
                    + "按 template_id 幂等更新，首次可按同名认领门店既有菜；覆盖名称/分类/价格/规格，"
                    + "保留门店上下架状态与库存；新建规格库存用 defaultStock（缺省 100）。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "下发完成，返回逐门店新增/更新数量"),
            @ApiResponse(responseCode = "400", description = "未选门店 / 门店不存在 / 默认库存非法 / 总部菜库为空（4001）"),
            @ApiResponse(responseCode = "401", description = "未登录（401）"),
            @ApiResponse(responseCode = "403", description = "非总部账号（403）"),
            @ApiResponse(responseCode = "500", description = "服务异常（5000）")
    })
    @PostMapping("/publish")
    @RequirePermission(PermissionCode.DISH_TEMPLATE_CODE)
    public Result<DishTemplatePublishVO> publish(@RequestBody(required = false) DishTemplatePublishRequest request) {
        return Result.success(dishTemplateService.publish(UserContext.require(), request));
    }
}
