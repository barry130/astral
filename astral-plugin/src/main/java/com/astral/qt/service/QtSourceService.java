package com.astral.qt.service;

import com.astral.auth.security.DataScopeResolver;
import com.astral.qt.common.QtException;
import com.astral.qt.dto.QtPluginGrantDto;
import com.astral.qt.dto.QtSourceReleaseCreateDto;
import com.astral.qt.dto.QtSourceReportDto;
import com.astral.qt.dto.vo.QtPluginEntry;
import com.astral.qt.dto.vo.QtPluginGrantVo;
import com.astral.qt.dto.vo.QtSourceManifestVo;
import com.astral.qt.dto.vo.QtSourceReleaseVo;
import com.astral.qt.entity.QtSourceRelease;
import com.astral.qt.entity.QtSourceReport;
import com.astral.qt.mapper.QtSourceReleaseMapper;
import com.astral.qt.mapper.QtSourceReportMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.validation.Validator;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Slf4j
public class QtSourceService {
    private final QtSourceReleaseMapper releaseMapper;
    private final QtSourceReportMapper reportMapper;
    private final ObjectMapper objectMapper;
    private final QtPluginCatalog catalog;
    private final Validator validator;
    private final PlatformTransactionManager transactions;

    private static LambdaQueryWrapper<QtSourceRelease> releases() {
        return new LambdaQueryWrapper<QtSourceRelease>()
                .eq(QtSourceRelease::getHostApiVersion, 2L)
                .isNotNull(QtSourceRelease::getPluginId);
    }

    public QtSourceManifestVo buildManifest(
            Long platform,
            Long appVersionCode,
            Long hostApiVersion,
            Set<String> visibleChannels,
            boolean grantCapable) {
        return resolve(platform, appVersionCode, hostApiVersion, visibleChannels, grantCapable, false);
    }

    public QtPluginGrantVo authorize(QtPluginGrantDto request, Set<String> visibleChannels) {
        validate(request);
        var manifest = resolve(
                request.platform(), request.appVersionCode(), request.hostApiVersion(), visibleChannels, true, true);
        var entry = manifest.plugins().stream()
                .filter(row -> row.id().equals(request.pluginId())
                        && row.versionCode() == request.sourceVersionCode()
                        && row.sha256().equals(request.sha256())
                        && row.envelope() != null)
                .findFirst()
                .orElseThrow(() -> new QtException("此插件当前不可授权，请刷新官方目录"));
        return catalog.authorize(entry, request.publicKey());
    }

    private QtSourceManifestVo resolve(
            Long platform,
            Long appVersionCode,
            Long hostApiVersion,
            Set<String> visibleChannels,
            boolean grantCapable,
            boolean forAuthorization) {
        if (!QtSourceRelease.isSupportedPlatform(platform)
                || !Long.valueOf(2L).equals(hostApiVersion)
                || visibleChannels == null
                || visibleChannels.isEmpty()) {
            return new QtSourceManifestVo(List.of());
        }
        var rows = releaseMapper.selectList(releases()
                .eq(QtSourceRelease::getIsPublished, 1)
                .apply("(',' || platforms || ',') LIKE {0}", "%," + platform + ",%")
                .orderByDesc(QtSourceRelease::getSourceVersionCode, QtSourceRelease::getChannel));
        Map<String, List<QtSourceRelease>> groups = new TreeMap<>();
        for (var row : rows) {
            if (!published(row)
                    || !Long.valueOf(2).equals(row.getHostApiVersion())
                    || row.getPluginId() == null
                    || !DataScopeResolver.visible(visibleChannels, row.getChannel(), QtSourceRelease.CHANNEL_STABLE))
                continue;
            try {
                if (!platforms(row).contains(platform)) continue;
                List<Long> allowed = codes(row).get(String.valueOf(platform));
                // Old hosts can omit the app version. A grant-capable host must match any configured allowlist.
                if ((grantCapable || appVersionCode != null)
                        && allowed != null
                        && !allowed.isEmpty()
                        && (appVersionCode == null || !allowed.contains(appVersionCode))) continue;
                groups.computeIfAbsent(row.getPluginId(), key -> new ArrayList<>())
                        .add(row);
            } catch (RuntimeException invalid) {
                log.warn("跳过无效的插件投放条件 id={}", row.getId());
            }
        }
        List<QtPluginEntry> plugins = new ArrayList<>();
        Map<String, List<Long>> revokedVersions = new TreeMap<>();
        for (var group : groups.values()) {
            List<Long> revoked = group.stream()
                    .filter(QtSourceService::bad)
                    .map(QtSourceRelease::getSourceVersionCode)
                    .distinct()
                    .toList();
            // Revocation remains visible even if there is no eligible replacement.
            if (!revoked.isEmpty()) revokedVersions.put(group.getFirst().getPluginId(), revoked);
            Long rollback = bad(group.getFirst()) ? group.getFirst().getRollbackTo() : null;
            for (var row : group) {
                if (revoked.contains(row.getSourceVersionCode())
                        || (rollback != null && row.getSourceVersionCode() > rollback)) continue;
                try {
                    QtPluginEntry entry = entry(row);
                    // Keep older hosts on the last compatible release instead of prompting for an issuer key.
                    if (entry.envelope() != null && !grantCapable) continue;
                    plugins.add(forAuthorization ? entry : entry.forDevices(platforms(row), row.getNotes(), revoked));
                    break;
                } catch (RuntimeException invalid) {
                    log.warn("跳过无效的插件版本 id={}", row.getId());
                }
            }
        }
        return new QtSourceManifestVo(4, 2, plugins, revokedVersions);
    }

    public void recordReport(QtSourceReportDto dto) {
        validate(dto);
        boolean success = "success".equals(dto.getResult());
        if (!QtSourceRelease.isSupportedPlatform(dto.getPlatform())
                || !(success ? "loaded" : "load_error").equals(dto.getDetail())) {
            throw new QtException("系统或装载结果不合法");
        }
        if (!releaseMapper.exists(releases()
                .eq(QtSourceRelease::getPluginId, dto.getPluginId())
                .eq(QtSourceRelease::getSourceVersionCode, dto.getSourceVersionCode())
                .isNotNull(QtSourceRelease::getPublishedAt)
                .apply("(',' || platforms || ',') LIKE {0}", "%," + dto.getPlatform() + ",%"))) {
            throw new QtException("没有对应系统的插件发行记录");
        }
        QtSourceReport report = new QtSourceReport();
        report.setPluginId(dto.getPluginId());
        report.setPlatform(dto.getPlatform());
        report.setAppVersionCode(dto.getAppVersionCode());
        report.setSourceVersionCode(dto.getSourceVersionCode());
        report.setResult(dto.getResult());
        report.setDetail(dto.getDetail());
        reportMapper.insert(report);
    }

    public Page<QtSourceReleaseVo> pageReleases(
            Integer pageNum,
            Integer pageSize,
            Long platform,
            String channel,
            Boolean published,
            boolean full,
            String id) {
        if (pageNum == null || pageNum < 1 || pageSize == null || pageSize < 1 || pageSize > 200) {
            throw new QtException("分页参数无效");
        }
        var wrapper = releases().orderByDesc(QtSourceRelease::getSourceVersionCode, QtSourceRelease::getId);
        if (platform != null) {
            if (!QtSourceRelease.isSupportedPlatform(platform)) throw new QtException("系统编号无效");
            wrapper.apply("(',' || platforms || ',') LIKE {0}", "%," + platform + ",%");
        }
        if (id != null && !id.isBlank()) wrapper.eq(QtSourceRelease::getPluginId, id);
        if (channel != null && !channel.isBlank()) {
            if (!Set.of("stable", "beta").contains(channel)) throw new QtException("渠道无效");
            wrapper.eq(QtSourceRelease::getChannel, channel);
        }
        if (published != null) wrapper.eq(QtSourceRelease::getIsPublished, published ? 1 : 0);
        var page = releaseMapper.selectPage(new Page<QtSourceRelease>(pageNum, full ? -1 : pageSize), wrapper);
        var result = new Page<QtSourceReleaseVo>(
                page.getCurrent(), page.getSize(), full ? page.getRecords().size() : page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toVo).toList());
        return result;
    }

    public List<QtPluginEntry> preview(String tag) {
        return catalog.list(tag).stream().map(QtPluginEntry::publicEntry).toList();
    }

    public QtPluginEntry previewLocal(String content) {
        return catalog.local(content);
    }

    private QtPluginEntry verifiedPlugin(QtSourceReleaseCreateDto dto) {
        if (dto.getPluginId() == null || dto.getSha256() == null) throw new QtException("必须先选择一个插件");
        if (dto.getLocalFile() == null) {
            if (dto.getCatalogTag() == null) throw new QtException("缺少插件发行标签");
            return catalog.verified(dto.getCatalogTag(), dto.getPluginId(), dto.getSha256());
        }
        if (dto.getCatalogTag() != null) throw new QtException("本地文件和在线目录只能选择一种");
        var plugin = catalog.local(dto.getLocalFile());
        if (!plugin.id().equals(dto.getPluginId()) || !plugin.sha256().equals(dto.getSha256())) {
            throw new QtException("插件与预览内容不一致，请重新选择文件");
        }
        return plugin;
    }

    private <T> T locked(Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> {
            releaseMapper.lockCatalog();
            return work.get();
        });
    }

    public QtSourceReleaseVo createRelease(QtSourceReleaseCreateDto dto) {
        validate(dto);
        // Verify the same bytes again before acquiring the catalog lock. Only metadata is persisted.
        var plugin = verifiedPlugin(dto);
        return locked(() -> {
            validateScope(dto, plugin);
            unique(plugin, dto.getChannel(), null);
            QtSourceRelease row = new QtSourceRelease();
            row.setPluginId(plugin.id());
            row.setSourceVersionCode(plugin.versionCode());
            row.setSourceVersionName(plugin.versionName());
            row.setHostApiVersion(2L);
            row.setArtifacts(objectMapper.writeValueAsString(plugin));
            row.setChannel(dto.getChannel());
            row.setPlatforms(csv(dto));
            row.setNotes(dto.getNotes());
            row.setAppVersionCodes(jsonCodes(dto));
            row.setIsBad(0);
            row.setIsPublished(0);
            releaseMapper.insert(row);
            return toVo(row);
        });
    }

    public void updateRelease(Long id, QtSourceReleaseCreateDto dto) {
        validate(dto);
        if (dto.getCatalogTag() != null
                || dto.getPluginId() != null
                || dto.getSha256() != null
                || dto.getLocalFile() != null) {
            throw new QtException("编辑投放条件不能更换插件");
        }
        locked(() -> {
            var row = require(id);
            if (published(row) || bad(row)) throw new QtException("请先撤回已发布的插件，已撤销版本不可编辑");
            var plugin = entry(row);
            unique(plugin, dto.getChannel(), id);
            validateScope(dto, plugin);
            update(patch(id)
                    .set(QtSourceRelease::getPlatforms, csv(dto))
                    .set(QtSourceRelease::getChannel, dto.getChannel())
                    .set(QtSourceRelease::getNotes, dto.getNotes())
                    .set(QtSourceRelease::getAppVersionCodes, jsonCodes(dto)));
            return null;
        });
    }

    public void publish(Long id) {
        locked(() -> {
            var row = require(id);
            if (bad(row)) throw new QtException("撤销的版本不能再次发布");
            if (published(row)) return null;
            var entry = entry(row);
            catalog.checkRecipient(entry);
            unique(entry, row.getChannel(), id);
            var change = patch(id).set(QtSourceRelease::getIsPublished, 1);
            if (row.getPublishedAt() == null) change.set(QtSourceRelease::getPublishedAt, LocalDateTime.now());
            update(change);
            return null;
        });
    }

    public void unpublish(Long id) {
        locked(() -> {
            var row = require(id);
            if (bad(row)) throw new QtException("已撤销的版本必须保留回退记录");
            if (!published(row)) return null;
            ensureNotTarget(row);
            update(patch(id).set(QtSourceRelease::getIsPublished, 0));
            return null;
        });
    }

    public void markBad(Long id, Long rollbackTo) {
        locked(() -> {
            var row = require(id);
            if (!published(row) || bad(row)) throw new QtException("只能撤销正在发布的版本");
            if (rollbackTo != null) {
                var target = releaseMapper.selectOne(releases()
                        .eq(QtSourceRelease::getPluginId, row.getPluginId())
                        .eq(QtSourceRelease::getChannel, row.getChannel())
                        .eq(QtSourceRelease::getSourceVersionCode, rollbackTo)
                        .eq(QtSourceRelease::getIsPublished, 1)
                        .eq(QtSourceRelease::getIsBad, 0));
                if (target == null
                        || rollbackTo >= row.getSourceVersionCode()
                        || !platforms(target).containsAll(platforms(row))) {
                    throw new QtException("请指定同一插件、同渠道且覆盖所选系统的已发布旧版本");
                }
                for (Long platform : platforms(row)) {
                    String key = platform.toString();
                    List<Long> old = codes(target).get(key);
                    List<Long> current = codes(row).get(key);
                    if (old != null
                            && !old.isEmpty()
                            && (current == null || current.isEmpty() || !old.containsAll(current))) {
                        throw new QtException("回退版本未覆盖当前投放的应用版本");
                    }
                }
            }
            // A bad rollback target must itself be revocable. Repoint dependants atomically.
            releaseMapper.update(
                    null,
                    new LambdaUpdateWrapper<QtSourceRelease>()
                            .eq(QtSourceRelease::getPluginId, row.getPluginId())
                            .eq(QtSourceRelease::getChannel, row.getChannel())
                            .eq(QtSourceRelease::getRollbackTo, row.getSourceVersionCode())
                            .eq(QtSourceRelease::getIsBad, 1)
                            .set(QtSourceRelease::getRollbackTo, rollbackTo)
                            .set(QtSourceRelease::getUpdateTime, LocalDateTime.now()));
            update(patch(id).set(QtSourceRelease::getIsBad, 1).set(QtSourceRelease::getRollbackTo, rollbackTo));
            return null;
        });
    }

    public void deleteRelease(Long id) {
        locked(() -> {
            var row = require(id);
            if (published(row) || bad(row)) throw new QtException("只能删除草稿或已撤回的版本");
            ensureNotTarget(row);
            if (releaseMapper.deleteById(id) != 1) throw new QtException("删除失败，请刷新");
            return null;
        });
    }

    private void ensureNotTarget(QtSourceRelease row) {
        if (releaseMapper.exists(releases()
                .eq(QtSourceRelease::getPluginId, row.getPluginId())
                .eq(QtSourceRelease::getChannel, row.getChannel())
                .eq(QtSourceRelease::getRollbackTo, row.getSourceVersionCode())
                .eq(QtSourceRelease::getIsPublished, 1))) {
            throw new QtException("当前版本已被指定为回退目标");
        }
    }

    public List<Map<String, Object>> installStats() {
        return reportMapper.selectMaps(new QueryWrapper<QtSourceReport>()
                .select("plugin_id", "source_version_code", "platform", "result", "count(*) as cnt")
                .isNotNull("plugin_id")
                .groupBy("plugin_id", "source_version_code", "platform", "result")
                .orderByDesc("source_version_code"));
    }

    private void unique(QtPluginEntry plugin, String channel, Long except) {
        var siblings = releaseMapper.selectList(releases()
                .eq(QtSourceRelease::getPluginId, plugin.id())
                .eq(QtSourceRelease::getSourceVersionCode, plugin.versionCode()));
        for (var row : siblings) {
            if (Objects.equals(row.getId(), except) && except != null) continue;
            if (row.getChannel().equals(channel)) throw new QtException("该插件版本已在此渠道登记");
            if (bad(row) || !entry(row).sha256().equals(plugin.sha256())) {
                throw new QtException("该版本已撤销或同一版本的文件不一致");
            }
        }
    }

    private void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) throw new QtException("插件参数无效");
    }

    private static void validateScope(QtSourceReleaseCreateDto dto, QtPluginEntry plugin) {
        var devices = dto.getPlatforms();
        if (devices.stream().anyMatch(p -> !QtSourceRelease.isSupportedPlatform(p))
                || new HashSet<>(devices).size() != devices.size()
                || !plugin.systems().containsAll(devices)) {
            throw new QtException("选择的系统不在插件支持范围内");
        }
        if (dto.getAppVersionCodes() == null) return;
        Set<String> keys = devices.stream().map(String::valueOf).collect(Collectors.toSet());
        for (var item : dto.getAppVersionCodes().entrySet()) {
            List<Long> values = item.getValue();
            if (!keys.contains(item.getKey())
                    || values == null
                    || values.size() > 128
                    || values.stream().anyMatch(v -> v == null || v < 1 || v > 9007199254740991L)
                    || new HashSet<>(values).size() != values.size()) throw new QtException("应用版本准入名单无效");
        }
    }

    private static String csv(QtSourceReleaseCreateDto dto) {
        return dto.getPlatforms().stream().sorted().map(String::valueOf).collect(Collectors.joining(","));
    }

    private String jsonCodes(QtSourceReleaseCreateDto dto) {
        return objectMapper.writeValueAsString(dto.getAppVersionCodes() == null ? Map.of() : dto.getAppVersionCodes());
    }

    private static List<Long> platforms(QtSourceRelease row) {
        return Arrays.stream(row.getPlatforms().split(","))
                .map(String::trim)
                .map(Long::valueOf)
                .toList();
    }

    private Map<String, List<Long>> codes(QtSourceRelease row) {
        if (row.getAppVersionCodes() == null || row.getAppVersionCodes().isBlank()) return Map.of();
        return objectMapper.readValue(row.getAppVersionCodes(), new TypeReference<Map<String, List<Long>>>() {});
    }

    private static boolean published(QtSourceRelease row) {
        return Integer.valueOf(1).equals(row.getIsPublished());
    }

    private static boolean bad(QtSourceRelease row) {
        return Integer.valueOf(1).equals(row.getIsBad());
    }

    private QtSourceRelease require(Long id) {
        if (id == null) throw new QtException("缺少发布记录编号");
        var row = releaseMapper.selectOne(releases().eq(QtSourceRelease::getId, id));
        if (row == null) throw new QtException("插件发布记录不存在");
        return row;
    }

    private static LambdaUpdateWrapper<QtSourceRelease> patch(Long id) {
        return new LambdaUpdateWrapper<QtSourceRelease>()
                .eq(QtSourceRelease::getId, id)
                .set(QtSourceRelease::getUpdateTime, LocalDateTime.now());
    }

    private void update(LambdaUpdateWrapper<QtSourceRelease> changes) {
        if (releaseMapper.update(null, changes) != 1) throw new QtException("记录已变化，请刷新");
    }

    private QtPluginEntry entry(QtSourceRelease row) {
        var info = objectMapper.readValue(row.getArtifacts(), QtPluginEntry.class);
        if (!row.getPluginId().equals(info.id())
                || row.getSourceVersionCode() != info.versionCode()
                || info.apiVersion() != 2
                || !info.systems().containsAll(platforms(row))) {
            throw new QtException("插件与记录不一致");
        }
        return info;
    }

    private QtSourceReleaseVo toVo(QtSourceRelease entity) {
        QtSourceReleaseVo vo = new QtSourceReleaseVo();
        vo.setId(String.valueOf(entity.getId()));
        vo.setPluginId(entity.getPluginId());
        vo.setSourceVersionCode(entity.getSourceVersionCode());
        vo.setSourceVersionName(entity.getSourceVersionName());
        vo.setPlatforms(platforms(entity));
        vo.setHostApiVersion(entity.getHostApiVersion());
        vo.setAppVersionCodes(codes(entity));
        vo.setChannel(entity.getChannel());
        vo.setNotes(entity.getNotes());
        vo.setPlugin(entry(entity).publicEntry());
        vo.setRollbackTo(entity.getRollbackTo());
        vo.setBad(bad(entity));
        vo.setPublished(published(entity));
        vo.setPublishedAt(entity.getPublishedAt());
        vo.setCreateTime(entity.getCreateTime());
        return vo;
    }
}
