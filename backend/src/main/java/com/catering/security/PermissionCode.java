package com.catering.security;

import lombok.Getter;

/**
 * 权限点清单，I-02 起全系统唯一引用来源。
 * <p>
 * 每条权限点由四个要素构成：权限码、中文名、所属端、最小可访问角色。
 * 前端 perms.ts 与本枚举一一对应，菜单、按钮与后端 {@link RequirePermission} 都只引用权限码，
 * 不得再出现硬编码字符串。
 * <p>
 * 判权唯一依据是「角色等级 ≥ 权限点最小角色」，总部 {@code admin:*} 通配全部。
 * sys_role.permission 里的权限串只用于 /me 展示与前端菜单，<b>不参与判权</b>，也不是安全边界。
 * <p>
 * 权限码写法：领域:动作，或领域:* 表示该领域全部动作。
 */
@Getter
public enum PermissionCode {

    // ---- 系统（总部专属，不参与端菜单，只是总部的通配标记） ----
    ADMIN_ALL("admin:*", "全部权限", End.ADMIN, Role.HQ_ADMIN),

    // ---- 后台 admin ----
    STORE_VIEW("store:view", "门店查看", End.ADMIN, Role.MANAGER),
    STORE_MANAGE("store:manage", "门店维护", End.ADMIN, Role.HQ_ADMIN),
    TABLE_MANAGE("table:manage", "桌台维护", End.ADMIN, Role.MANAGER),
    DISH_VIEW("dish:view", "菜品查看", End.ADMIN, Role.CASHIER),
    DISH_MANAGE("dish:manage", "菜品与规格维护", End.ADMIN, Role.MANAGER),
    DISH_TEMPLATE("dish:template", "总部菜库模板", End.ADMIN, Role.HQ_ADMIN),
    REVIEW_VIEW("review:view", "评价管理", End.ADMIN, Role.MANAGER),
    MEMBER_VIEW("member:view", "会员查看", End.ADMIN, Role.MANAGER),
    MEMBER_MANAGE("member:manage", "会员维护", End.ADMIN, Role.MANAGER),
    ACCOUNT_MANAGE("account:manage", "员工账号维护", End.ADMIN, Role.MANAGER),
    REPORT_VIEW("report:view", "统计报表", End.ADMIN, Role.MANAGER),
    ORDER_VIEW("order:view", "订单查询", End.ADMIN, Role.CASHIER),

    // ---- 收银 pos ----
    TABLE_OPEN("table:open", "开台清台", End.POS, Role.CASHIER),
    ORDER_CREATE("order:create", "前台开单", End.POS, Role.CASHIER),
    ORDER_SETTLE("order:settle", "结算收款", End.POS, Role.CASHIER),
    REFUND_APPLY("refund:apply", "发起退款", End.POS, Role.CASHIER),
    REFUND_AUDIT("refund:audit", "退款审核", End.POS, Role.MANAGER),

    // ---- 后厨 kds ----
    KDS_VIEW("kds:view", "后厨看板", End.KDS, Role.MANAGER),

    // ---- 顾客端 customer：顾客不走账号登录，此处的角色按"扫码访客"理解，仅作占位 ----
    ;

    private final String code;
    private final String label;
    private final End end;
    private final Role minRole;

    /** 门店查看权限码，最小角色 MANAGER（店长只看本店）。 */
    public static final String STORE_VIEW_CODE = "store:view";
    /** 门店维护权限码（新增/修改/停用），最小角色 HQ_ADMIN，供 {@code @RequirePermission} 引用。 */
    public static final String STORE_MANAGE_CODE = "store:manage";
    /** 桌台维护权限码。 */
    public static final String TABLE_MANAGE_CODE = "table:manage";
    /**
     * 开台清台权限码（收银端），最小角色 CASHIER。
     * I-11 起供 POS 列表、开台、清台三个接口的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String TABLE_OPEN_CODE = "table:open";
    /** 菜品查看权限码，最小角色 CASHIER：I-12 开单加菜须能读菜品，故不抬到 MANAGER。 */
    public static final String DISH_VIEW_CODE = "dish:view";
    /** 菜品与规格维护权限码（分类、菜品、SKU、库存、图片上传），最小角色 MANAGER。 */
    public static final String DISH_MANAGE_CODE = "dish:manage";
    /** 总部菜库模板下发权限码，最小角色 HQ_ADMIN：只有总部能把模板菜品下发到门店。 */
    public static final String DISH_TEMPLATE_CODE = "dish:template";
    /** 评价管理权限码，最小角色 MANAGER：评价管理由各门店店长负责，收银员不可见。 */
    public static final String REVIEW_VIEW_CODE = "review:view";
    /** 会员查看权限码，最小角色 MANAGER：会员管理由门店店长负责，收银员不可见（与 I-22 收银菜单收口一致）。 */
    public static final String MEMBER_VIEW_CODE = "member:view";
    /** 会员维护权限码（开卡 / 模拟充值 / 停用启用），最小角色 MANAGER。 */
    public static final String MEMBER_MANAGE_CODE = "member:manage";
    /**
     * 订单查询权限码，最小角色 CASHIER：收银台看单与后台订单列表都要用，不抬到 MANAGER。
     * I-07 起供 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String ORDER_VIEW_CODE = "order:view";

    /**
     * 前台开单权限码（收银端），最小角色 CASHIER。
     * I-12 起供 POS 开单、改单、退菜与菜单/详情查询的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String ORDER_CREATE_CODE = "order:create";

    /**
     * 结算收款权限码（收银端），最小角色 CASHIER。
     * I-12 起供发起结账、结算、模拟支付与轮询的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String ORDER_SETTLE_CODE = "order:settle";

    /**
     * 发起退款 / 整单取消权限码（收银端），最小角色 CASHIER。
     * I-14 起供退款申请、取消订单、查询退款记录的 {@code @RequirePermission} 引用。
     */
    public static final String REFUND_APPLY_CODE = "refund:apply";

    /**
     * 退款审核权限码（店长），最小角色 MANAGER。
     * I-14 起供待审核列表、审核通过/驳回的 {@code @RequirePermission} 引用；收银员审核一律 403。
     */
    public static final String REFUND_AUDIT_CODE = "refund:audit";

    /**
     * 后厨看板权限码，最小角色 MANAGER：收银员看不到后厨队列，也不参与接单/出餐。
     * I-09 起供三个 KDS 接口的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String KDS_VIEW_CODE = "kds:view";

    /**
     * 员工账号维护权限码，最小角色 MANAGER：店长管本店收银员，总部管全部门店。
     * M-02 起供账号管理四个接口的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String ACCOUNT_MANAGE_CODE = "account:manage";

    /**
     * 统计报表权限码，最小角色 MANAGER：收银员看不了报表（401/403 口径见 README 7.23）。
     * I-15 起供 {@code GET /api/admin/report/summary} 的 {@code @RequirePermission} 引用，清单里没有第二个来源。
     */
    public static final String REPORT_VIEW_CODE = "report:view";

    PermissionCode(String code, String label, End end, Role minRole) {
        this.code = code;
        this.label = label;
        this.end = end;
        this.minRole = minRole;
    }

    /** 权限码所属端。 */
    public enum End {
        ADMIN, POS, KDS, CUSTOMER
    }

    /**
     * 最小可访问角色。按权限等级递增：CASHIER(1) < MANAGER(2) < HQ_ADMIN(3)。
     * 角色编码与等级一一对应，HQ_ADMIN 即总部管理员（sys_role.role_code = 'HQ_ADMIN'）。
     */
    public enum Role {
        CASHIER(1, "收银员"),
        MANAGER(2, "店长"),
        HQ_ADMIN(3, "总部管理员");

        private final int level;
        private final String label;

        Role(int level, String label) {
            this.level = level;
            this.label = label;
        }

        public int level() {
            return level;
        }

        public String label() {
            return label;
        }
    }

    /** 由角色编码解析最小角色，未知编码按最低等级处理。 */
    public static Role roleOf(String roleCode) {
        return switch (roleCode) {
            case LoginUser.ROLE_HQ_ADMIN -> Role.HQ_ADMIN;
            case LoginUser.ROLE_MANAGER -> Role.MANAGER;
            default -> Role.CASHIER;
        };
    }
}