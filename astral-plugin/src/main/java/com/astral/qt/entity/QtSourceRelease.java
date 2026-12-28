package com.astral.qt.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import lombok.Data;

/** 音乐平台插件的单版本发布记录。 */
@Data
@TableName("qt_source_release")
public class QtSourceRelease {

    /** 平台：安卓 */
    public static final Long PLATFORM_ANDROID = 1101L;
    /** 平台：iOS */
    public static final Long PLATFORM_IOS = 1102L;
    /** 平台：Windows 桌面端 */
    public static final Long PLATFORM_WINDOWS = 1103L;
    /** 平台：Linux 桌面端 */
    public static final Long PLATFORM_LINUX = 1104L;
    /** 平台：macOS 桌面端 */
    public static final Long PLATFORM_MACOS = 1105L;
    /** 平台：HarmonyOS（qt-uniappx 鸿蒙原生包） */
    public static final Long PLATFORM_HARMONY = 1106L;

    /** 全部受支持的平台（与 qt_app_update.platforms 同源） */
    private static final List<Long> SUPPORTED_PLATFORMS = Arrays.asList(
            PLATFORM_ANDROID, PLATFORM_IOS, PLATFORM_WINDOWS, PLATFORM_LINUX, PLATFORM_MACOS, PLATFORM_HARMONY);

    /** 渠道：正式版 */
    public static final String CHANNEL_STABLE = "stable";
    /** 渠道：测试版 */
    public static final String CHANNEL_BETA = "beta";

    /**
     * 判断平台是否受支持
     *
     * @param platform 平台（1101/1102/1103/1104/1105/1106）
     * @return 受支持返回 true
     */
    public static boolean isSupportedPlatform(Long platform) {
        return platform != null && SUPPORTED_PLATFORMS.contains(platform);
    }

    @TableId(type = IdType.INPUT)
    private Long id;

    /** 历史记录为空，只有协议 2 插件拥有此标识。 */
    @TableField("plugin_id")
    private String pluginId;

    /** 独立插件版本号（与签名文件一致） */
    private Long sourceVersionCode;

    /** 插件展示版本 */
    private String sourceVersionName;

    /** 适用系统编号（1101 至 1106，逗号分隔） */
    private String platforms;

    /** 宿主协议版本 */
    private Long hostApiVersion;

    /** 按平台准入的应用版本号（JSON，如 {"1103":[102],"1101":[304]}；平台缺省或空数组=不限制） */
    private String appVersionCodes;

    /** 发布渠道（stable 或 beta） */
    private String channel;

    /** 更新说明（客户端设置页展示） */
    private String notes;

    /** 单个插件的已验签目录条目（JSON） */
    private String artifacts;

    /** 指定回退到的版本号（可空） */
    private Long rollbackTo;

    /** 已撤销的插件版本 */
    private Integer isBad;

    /** 是否发布：1 已发布（客户端可拉到） */
    private Integer isPublished;

    /** 首次发布时间 */
    private LocalDateTime publishedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
