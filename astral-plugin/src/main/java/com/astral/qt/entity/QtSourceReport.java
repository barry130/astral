package com.astral.qt.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 匿名插件装载统计。 */
@Data
@TableName("qt_source_report")
public class QtSourceReport {

    @TableId(type = IdType.INPUT)
    private Long id;

    /** 历史记录为空，只有协议 2 插件拥有此标识。 */
    @TableField("plugin_id")
    private String pluginId;

    /** 客户端系统编号（1101 至 1106） */
    private Long platform;

    /** 客户端应用版本号 */
    private Long appVersionCode;

    /** 插件版本号 */
    private Long sourceVersionCode;

    /** 装载结果（success 或 failed） */
    private String result;

    /** 装载阶段（loaded 或 load_error） */
    private String detail;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
