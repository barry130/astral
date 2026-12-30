import { request, ApiResult } from './client';

/** 轻听插件统计概览 */
export interface QtOverview {
  userCount: number;
  dakaCount: number;
  updateCount: number;
}

/** 轻听用户 */
export interface QtUserInfo {
  id: number;
  username: string;
  nickname: string;
  email: string;
  avatar: string;
  role: string;
  state: number;
  createTime: string;
}

/** 轻听版本更新 */
export interface QtUpdate {
  id?: number;
  versionCode?: number;
  /**
   * 适用平台（逗号分隔，如 "1101,1106"）：1101 安卓 / 1102 iOS / 1103 Windows /
   * 1104 Linux / 1105 macOS / 1106 鸿蒙。一行承载多个平台（与公告 channel 同款方案）。
   */
  platforms?: string;
  versionName?: string;
  versionInfo?: string;
  updateType?: string;
  /** 直链下载地址（GitHub 时填原始 release 链接；历史 && 多链接已废弃） */
  downloadUrl?: string;
  channel?: string;
  /** 下载方式（已废弃保留，后台不再维护） */
  downloadMode?: string;
  /** 浏览器下载地址（可空，双链接之一） */
  browserUrl?: string;
  /** 直链是否为 GitHub 链接：1=是（参与加速拼接） 0=否 */
  isGithub?: number;
  isForce?: number;
  /** 是否发布：1 已发布(App端收到更新通知) / 0 未发布(仅本地测试) */
  isPublished?: number;
  fileSize?: number;
  md5?: string;
  /**
   * 产物清单（一版本多包：Windows x64/x86/arm64）。
   * 后端已按请求方的 platform + arch 挑好并写回 downloadUrl 等主表字段，
   * 这里保留全量清单供后台展示与排查。
   */
  artifacts?: QtUpdateArtifact[];
}

/** 版本更新产物（UPDATE_ARTIFACT_DESIGN）：同一版本下的一个安装包 */
export interface QtUpdateArtifact {
  id?: number;
  /** 所属版本 ID（保存时以路径参数为准，不读该字段） */
  updateId?: number;
  /** 平台：1101 安卓 / 1102 iOS / 1103 Windows / 1104 Linux / 1105 macOS / 1106 鸿蒙；空 = 不限 */
  platform?: number | null;
  /** CPU 架构：x64 / x86 / arm64；空 = 不限 */
  arch?: string;
  downloadUrl?: string;
  browserUrl?: string;
  /** 直链是否为 GitHub 链接：1=是（参与加速拼接） 0=否 */
  isGithub?: number;
  fileSize?: number;
  md5?: string;
  /** 排序（小的在前，保存时按数组顺序重写） */
  sort?: number;
}

/** GitHub 加速节点（UPDATE_DESIGN.md） */
export interface QtGithubAccel {
  id?: number;
  /** 节点名称（如 ghfast） */
  name?: string;
  /** 加速前缀（最终地址 = prefixUrl + 原始链接直接拼接） */
  prefixUrl: string;
  /** 是否启用：1=启用 0=停用 */
  isShow?: number;
  /** 排序（探测顺序，小在前） */
  sort?: number;
  remark?: string;
  createTime?: string;
  updateTime?: string;
}

/** 手动探活结果（仅展示，不写库） */
export interface QtGithubAccelProbe {
  id?: number;
  name?: string;
  prefixUrl?: string;
  /** 是否可用（HTTP 200/206） */
  alive: boolean;
  /** 探测耗时（毫秒） */
  latencyMs: number;
  /** 结果说明：HTTP 状态码 / 失败原因 */
  message?: string;
}

/** 轻听插件枚举值已从后端「数据字典」动态获取，不再前端写死。
 *  下拉选项统一通过 src/api/dict.ts 的 fetchDictOptions 按 dict_code 拉取：
 *  - qt_yes_no               通用是否(0/1)
 *  - qt_update_platform      版本更新平台
 *  - qt_update_type          版本更新提示方式
 *  - qt_update_channel       版本发布渠道
 *  - qt_update_publish       版本发布状态
 *
 *  注：公告相关字典（qt_notice_channel / qt_notice_audience）随公告管理页一并移除，
 *  App 端统一通知已迁移至宿主通知模块的 sys_notice（入口：消息中心 → 通知管理，
 *  `/dashboard/system/mail?tab=notice`；原 /dashboard/message 路由已删除）。
 */

/** 根据选项列表取展示文案，未匹配时回退原值 */
export function enumLabel(
  group: ReadonlyArray<{ value: number | string | undefined; label: string }>,
  value: number | string | null | undefined,
): string {
  if (value === null || value === undefined || value === '') return '-';
  const found = group.find((o) => String(o.value) === String(value));
  return found ? found.label : String(value);
}

/** 分页结果 */
export interface QtPage<T> {
  records: T[];
  total: number;
  size: number;
  current: number;
}

/** 轻听插件管理 API（后台 Admin，需宿主登录态） */
export const qtAdminApi = {
  overview: (): Promise<ApiResult<QtOverview>> => request.get('/api/v1/admin/qt/overview'),

  users: (pageNum = 1, pageSize = 10, keyword?: string): Promise<ApiResult<QtPage<QtUserInfo>>> =>
    request.get('/api/v1/admin/qt/users', { params: { pageNum, pageSize, keyword } }),

  changeUserState: (id: number, state: number): Promise<ApiResult<void>> =>
    request.put(`/api/v1/admin/qt/users/${id}/state`, null, { params: { state } }),

  updates: (pageNum = 1, pageSize = 10): Promise<ApiResult<QtPage<QtUpdate>>> =>
    request.get('/api/v1/admin/qt/updates', { params: { pageNum, pageSize } }),

  createUpdate: (data: QtUpdate): Promise<ApiResult<QtUpdate>> =>
    request.post('/api/v1/admin/qt/updates', data),

  updateUpdate: (id: number, data: QtUpdate): Promise<ApiResult<void>> =>
    request.put(`/api/v1/admin/qt/updates/${id}`, data),

  deleteUpdate: (id: number): Promise<ApiResult<void>> =>
    request.delete(`/api/v1/admin/qt/updates/${id}`),

  /** 某版本的产物列表（一版本多包） */
  artifacts: (id: number): Promise<ApiResult<QtUpdateArtifact[]>> =>
    request.get(`/api/v1/admin/qt/updates/${id}/artifacts`),

  /** 整组保存产物（全量覆盖：传什么就是什么，空数组 = 清空） */
  saveArtifacts: (id: number, items: QtUpdateArtifact[]): Promise<ApiResult<QtUpdateArtifact[]>> =>
    request.put(`/api/v1/admin/qt/updates/${id}/artifacts`, items),
};

export interface QtPluginEntry {
  id: string;
  seal?: 'QTENC1' | null;
  grantVersion?: number | null;
  platform: string;
  name: string;
  versionCode: number;
  versionName: string;
  apiVersion: number;
  systems: number[];
  permissions: string[];
  size: number;
  sha256: string;
  notes: string[];
  url: string;
}

export interface QtSourceScope {
  platforms: number[];
  appVersionCodes: Record<string, number[]>;
  channel: string;
  notes: string;
}

export interface QtSourceRelease extends QtSourceScope {
  id: string;
  pluginId: string;
  plugin: QtPluginEntry;
  sourceVersionCode: number;
  sourceVersionName: string;
  rollbackTo?: number;
  bad: boolean;
  published: boolean;
  publishedAt?: string;
  createTime?: string;
}

export interface QtSourceStatRow {
  plugin_id: string;
  source_version_code: number;
  platform: number;
  result: string;
  cnt: number;
}

const releases = '/api/v1/admin/qt/source-releases';
export const sourceReleaseApi = {
  list: (
    pageNum = 1,
    pageSize = 10,
    params?: {
      platform?: number;
      channel?: string;
      pluginId?: string;
      published?: boolean;
      full?: number;
    },
  ): Promise<ApiResult<QtPage<QtSourceRelease>>> =>
    request.get(releases, { params: { pageNum, pageSize, ...params } }),
  catalog: (tag: string): Promise<ApiResult<QtPluginEntry[]>> =>
    request.get(releases + '/catalog', { params: { tag }, timeout: 20000 }),
  local: (localFile: string): Promise<ApiResult<QtPluginEntry>> =>
    request.post(releases + '/catalog/local', { localFile }),
  stats: (): Promise<ApiResult<QtSourceStatRow[]>> => request.get(releases + '/stats'),
  create: (
    data: QtSourceScope & { pluginId: string; sha256: string } & (
        { catalogTag: string; localFile?: never } | { localFile: string; catalogTag?: never }
      ),
  ): Promise<ApiResult<QtSourceRelease>> => request.post(releases, data, { timeout: 40000 }),
  update: (id: string, data: QtSourceScope): Promise<ApiResult<void>> =>
    request.put(`${releases}/${id}`, data),
  publish: (id: string): Promise<ApiResult<void>> => request.post(`${releases}/${id}/publish`),
  unpublish: (id: string): Promise<ApiResult<void>> => request.post(`${releases}/${id}/unpublish`),
  markBad: (id: string, rollbackTo?: number): Promise<ApiResult<void>> =>
    request.post(`${releases}/${id}/bad`, null, { params: { rollbackTo } }),
  remove: (id: string): Promise<ApiResult<void>> => request.delete(`${releases}/${id}`),
};

/** GitHub 加速节点管理 API（后台 Admin，需宿主登录态；UPDATE_DESIGN.md §2.2） */
export const githubAccelApi = {
  /** 分页列表（直接查库，不走缓存） */
  list: (pageNum = 1, pageSize = 20): Promise<ApiResult<QtPage<QtGithubAccel>>> =>
    request.get('/api/v1/admin/qt/github-accels', { params: { pageNum, pageSize } }),

  /** 新增节点 → 自动刷新缓存 */
  create: (data: QtGithubAccel): Promise<ApiResult<QtGithubAccel>> =>
    request.post('/api/v1/admin/qt/github-accels', data),

  /** 编辑节点 → 自动刷新缓存 */
  update: (id: number, data: QtGithubAccel): Promise<ApiResult<void>> =>
    request.put(`/api/v1/admin/qt/github-accels/${id}`, data),

  /** 删除节点 → 自动刷新缓存 */
  remove: (id: number): Promise<ApiResult<void>> =>
    request.delete(`/api/v1/admin/qt/github-accels/${id}`),

  /** 手动失效缓存（清空 + 重新加载） */
  evictCache: (): Promise<ApiResult<void>> =>
    request.post('/api/v1/admin/qt/github-accels/cache/evict'),

  /** 手动探活：并发探测所有启用节点，仅展示不写库 */
  probe: (): Promise<ApiResult<QtGithubAccelProbe[]>> =>
    request.post('/api/v1/admin/qt/github-accels/probe'),
};
