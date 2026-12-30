package com.astral.qt.controller;

import cn.hutool.crypto.digest.DigestUtil;
import com.astral.auth.security.DataScopeResolver;
import com.astral.auth.security.PermissionChecker;
import com.astral.common.annotation.RateLimit;
import com.astral.common.exception.BusinessException;
import com.astral.common.result.Result;
import com.astral.qt.dto.QtPluginGrantDto;
import com.astral.qt.dto.QtSourceReportDto;
import com.astral.qt.dto.vo.QtGithubAccelVo;
import com.astral.qt.dto.vo.QtPluginGrantVo;
import com.astral.qt.dto.vo.QtSourceManifestVo;
import com.astral.qt.entity.QtAppUpdate;
import com.astral.qt.service.QtAppService;
import com.astral.qt.service.QtGithubAccelService;
import com.astral.qt.service.QtSourceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 轻听 App 公共控制器
 * <p>版本更新、音源插件、GitHub 加速节点等公共接口免认证（公告由宿主通知模块提供）。</p>
 * <p><b>权限</b>：本控制器整体落在「App 匿名公共区」（AuthInterceptor 对
 * {@code /api/v1/app/**} 中非 {@code /user/**} 子树一律放行），游客即可访问，
 * 因此<b>不标注</b> {@code @RequiresPermission}（接口可达性无需权限）。
 * 版本更新/音源插件的测试渠道属<b>结果级权限</b>，由 {@link DataScopeResolver}
 * 按 token 解析可见渠道集合（{@code user:qt:update:channel:beta} / {@code user:qt:source:channel:beta}），
 * 只决定「能看见哪些渠道」，不是「能不能调用」。</p>
 */
@Slf4j
@Tag(name = "轻听API-App公共")
@RestController
@RequestMapping("/api/v1/app")
public class QtAppController {

    @Resource
    private QtAppService appService;

    @Resource
    private QtGithubAccelService accelService;

    @Resource
    private QtSourceService sourceService;

    @Resource
    private PermissionChecker permissionChecker;

    /** 结果级权限解析器：按 token 解析可见渠道集合（stable 基础 + 授权的 beta） */
    @Resource
    private DataScopeResolver dataScopeResolver;

    @Resource
    private ObjectMapper objectMapper;

    @Operation(summary = "获取APP更新信息（按 user:qt:update:channel 可见集合投放，satoken 可选头识别人群）")
    @GetMapping("/update")
    public Result<QtAppUpdate> getUpdate(
            @RequestParam("type") Long type,
            @RequestParam("version") String version,
            // 架构为可选参数：不上送（旧客户端）也能用，只是拿不到按架构挑选的那一份
            @RequestParam(value = "arch", required = false) String arch,
            @RequestHeader(value = "satoken", required = false) String satoken) {
        if (!QtAppUpdate.isSupportedPlatform(type)) {
            throw BusinessException.of(320, "暂不支持该类型");
        }
        // 可见集合 = {stable} ∪ 用户被授予的渠道（如 user:qt:update:channel:beta → beta；超管为全部已登记渠道）。
        // 权限只决定「能看见哪些渠道」，最终发哪个版本由业务在集合内按版本号最大者决定：
        // 正式版版本号更高时，持有测试权限的用户依然收到正式版。
        Set<String> channels =
                dataScopeResolver.resolveChannelsByToken(satoken, PermissionChecker.QT_UPDATE_CHANNEL_SCOPE);
        return Result.success(appService.getUpdate(type, version, channels, arch));
    }

    @Operation(summary = "获取启用的GitHub加速节点列表（免认证，走后台缓存）")
    @GetMapping("/github/accels")
    public Result<List<QtGithubAccelVo>> listGithubAccels() {
        return Result.success(accelService.listEnabled());
    }

    @Operation(summary = "校验当前APP版本是否为官方版本")
    @GetMapping("/version/check")
    public Result<QtAppUpdate> checkVersion(
            @RequestParam("type") Long type,
            @RequestParam("version") String version,
            @RequestParam("versionName") String versionName,
            @RequestParam(value = "arch", required = false) String arch,
            @RequestHeader(value = "satoken", required = false) String satoken) {
        QtAppUpdate official = appService.getOfficialVersion(type, version, versionName, arch);
        if (official == null) {
            throw BusinessException.of(321, "非官方版本");
        }
        // 结果级权限（D-QT-02）：未发布（含仅本地测试）或不在调用者可见渠道内的版本，只确认「是否官方」，
        // 抹除下载指针，避免匿名/无测试权限者借此拿到测试包或未发布包的下载地址。正式语义不变。
        Set<String> channels =
                dataScopeResolver.resolveChannelsByToken(satoken, PermissionChecker.QT_UPDATE_CHANNEL_SCOPE);
        if (!isVersionVisible(official, channels)) {
            stripDownloadPointers(official);
        }
        return Result.success(official);
    }

    /** 版本是否对调用者可见：已发布，且渠道为正式（stable/空）或已被授予该测试渠道。 */
    private static boolean isVersionVisible(QtAppUpdate update, Set<String> channels) {
        if (!Integer.valueOf(1).equals(update.getIsPublished())) {
            return false;
        }
        String channel = update.getChannel() == null ? "" : update.getChannel().trim();
        if (channel.isEmpty() || "stable".equalsIgnoreCase(channel)) {
            return true;
        }
        return channels != null && channels.contains(channel);
    }

    /** 抹除下载指针（直链/浏览器地址/大小/哈希/产物清单），保留版本元信息供「是否官方」判定。 */
    private static void stripDownloadPointers(QtAppUpdate update) {
        update.setDownloadUrl(null);
        update.setBrowserUrl(null);
        update.setFileSize(null);
        update.setMd5(null);
        update.setIsGithub(0L);
        update.setArtifacts(null);
    }

    /** 旧客户端在应用升级前仍会轮询此地址。固定返回无更新，避免把插件误识别成整包。 */
    @Operation(summary = "旧客户端更新检查（已停止投放）", deprecated = true)
    @GetMapping("/source/manifest")
    public Result<ObjectNode> retiredSourceManifest() {
        return Result.success(objectMapper.createObjectNode().put("schema", 3).putNull("release"));
    }

    /** 仅管理员授予的渠道可见；同一客户端切换账号后重新计算目录与 ETag。 */
    @Operation(summary = "音乐平台插件目录（协议 2，按系统、应用版本和渠道投放）")
    @GetMapping("/source/plugins")
    public ResponseEntity<String> sourcePlugins(
            @RequestParam("platform") Long platform,
            @RequestParam(value = "appVersionCode", required = false) Long appVersionCode,
            @RequestParam(value = "hostApiVersion", required = false) Long hostApiVersion,
            @RequestParam(value = "grantVersion", required = false) Integer grantVersion,
            @RequestHeader(value = "satoken", required = false) String satoken,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch)
            throws Exception {
        // 可见渠道集合：无权限者只有 stable，有 user:qt:source:channel:beta 者额外可见 beta
        Set<String> channels =
                dataScopeResolver.resolveChannelsByToken(satoken, PermissionChecker.QT_SOURCE_CHANNEL_SCOPE);
        QtSourceManifestVo manifest = sourceService.buildManifest(
                platform,
                appVersionCode,
                hostApiVersion,
                channels,
                Integer.valueOf(1).equals(grantVersion));
        var stable = objectMapper.createObjectNode();
        stable.set("data", objectMapper.valueToTree(manifest));
        stable.put("channels", String.join(",", new TreeSet<>(channels)));
        String etag = "\"" + DigestUtil.md5Hex(objectMapper.writeValueAsString(stable)) + "\"";
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(304)
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                    .varyBy("satoken")
                    .eTag(etag)
                    .build();
        }
        String body = objectMapper.writeValueAsString(Result.success(manifest));
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .varyBy("satoken")
                .eTag(etag)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    @Operation(summary = "为当前可见的官方插件签发单文件设备授权")
    @RateLimit(key = "ip", limit = 120, duration = 60, message = "授权请求过于频繁，请稍后再试")
    @PostMapping("/source/authorize")
    public ResponseEntity<Result<QtPluginGrantVo>> authorizeSource(
            @Valid @RequestBody QtPluginGrantDto request,
            @RequestHeader(value = "satoken", required = false) String satoken) {
        var channels = dataScopeResolver.resolveChannelsByToken(satoken, PermissionChecker.QT_SOURCE_CHANNEL_SCOPE);
        var grant = sourceService.authorize(request, channels);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .varyBy("satoken")
                .body(Result.success(grant));
    }

    /** 装载结果上报（免认证）：装机分布统计与坏包发现 */
    @Operation(summary = "音源插件装载结果上报（免认证）")
    @RateLimit(key = "ip", limit = 30, duration = 60, message = "上报过于频繁，请稍后再试")
    @PostMapping("/source/report")
    public Result<Void> reportSource(@Valid @RequestBody QtSourceReportDto dto) {
        sourceService.recordReport(dto);
        return Result.success();
    }
}
