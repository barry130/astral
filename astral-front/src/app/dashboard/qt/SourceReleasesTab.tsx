'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Button,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Tag,
  message,
} from '@/components/antd-compat';
import {
  BarChartOutlined,
  CheckOutlined,
  CloudUploadOutlined,
  DeleteOutlined,
  EditOutlined,
  ExclamationCircleOutlined,
  PlusOutlined,
  RollbackOutlined,
} from '@/components/antd-compat/icons';
import { Checkbox } from '@/components/ui/checkbox';
import { ActionIcon } from '@/components/action-icon';
import { FilterBar } from '@/components/filter-bar';
import { ResizableTable } from '@/components/ResizableTable';
import {
  sourceReleaseApi,
  qtAdminApi,
  enumLabel,
  type QtPluginEntry,
  type QtSourceRelease,
  type QtSourceScope,
  type QtSourceStatRow,
  type QtUpdate,
} from '@/api/qt';
import { fetchDictOptions, type DictOption } from '@/api/dict';
import { getErrorMessage } from '@/lib/error-message';
import { usePerm, QT_PERMISSIONS } from '@/lib/perm';

const fallbackSystems = ['安卓', 'iOS', 'Windows', 'Linux', 'macOS', 'HarmonyOS'].map(
  (label, index) => ({ value: 1101 + index, label }),
);
const fallbackChannels = [
  { value: 'stable', label: '正式版' },
  { value: 'beta', label: '测试版' },
];
const emptyScope: QtSourceScope = {
  platforms: [],
  channel: 'stable',
  notes: '',
  appVersionCodes: {},
};

type BatchAction = 'publish' | 'unpublish' | 'markBad' | 'remove';

const batchActions = {
  publish: {
    title: '批量发布',
    message: '发布后，符合投放条件的用户将收到这些插件。',
    published: false,
  },
  unpublish: { title: '批量撤回', message: '停止投放，已安装的版本继续使用。', published: true },
  markBad: {
    title: '批量撤销版本',
    message: '永久撤销这些版本，客户端将自动选择可用版本回退。',
    published: true,
  },
  remove: {
    title: '批量删除',
    message: '永久删除未发布的记录。删除已发布的插件前，请先撤回。',
    published: false,
  },
} satisfies Record<BatchAction, { title: string; message: string; published: boolean }>;

function applicable(row: QtSourceRelease, action: BatchAction) {
  return !row.bad && row.published === batchActions[action].published;
}

function releaseScope(scope: QtSourceScope, plugin: QtPluginEntry): QtSourceScope {
  const platforms = scope.platforms.filter((platform) => plugin.systems.includes(platform));
  return {
    ...scope,
    platforms,
    appVersionCodes: Object.fromEntries(platforms.map((p) => [p, scope.appVersionCodes[p] ?? []])),
  };
}

type BatchItem = {
  id: string;
  name: string;
  run: () => Promise<{ code: number; msg?: string }>;
};

function supportedSystems(items: QtPluginEntry[]) {
  return [...new Set(items.flatMap((item) => item.systems))];
}

function versionOptions(updates: QtUpdate[], system: number, selected: number[]) {
  const options = new Map<number, string>();
  for (const code of selected) options.set(code, String(code));
  for (const row of updates) {
    if (row.versionCode && row.platforms?.split(',').map(Number).includes(system)) {
      options.set(
        row.versionCode,
        [row.versionName, row.versionCode, row.channel, row.isPublished === 1 ? '' : '未发布']
          .filter(Boolean)
          .join(' · '),
      );
    }
  }
  return Array.from(options, ([value, label]) => ({ value, label })).sort(
    (a, b) => b.value - a.value,
  );
}

function assertOk(res: { code: number; msg?: string }) {
  if (res.code !== 200) throw new Error(res.msg || '操作失败');
}

async function encodeOfficialPlugin(file: File) {
  if (!/\.qtplugin$/i.test(file.name) || !file.size || file.size > 4 * 1024 * 1024) {
    throw new Error('请选择不超过 4 MiB 的官方 .qtplugin 文件');
  }
  const bytes = new Uint8Array(await file.arrayBuffer());
  let binary = '';
  for (let i = 0; i < bytes.length; i += 8192) {
    binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
  }
  return btoa(binary);
}

export default function SourceReleasesTab() {
  const canEdit = usePerm()(QT_PERMISSIONS.admin);
  const [dict, setDict] = useState<Record<string, DictOption[]>>({});
  const [releases, setReleases] = useState<QtSourceRelease[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [channel, setChannel] = useState<string>();
  const [platform, setPlatform] = useState<number>();
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [editor, setEditor] = useState<QtSourceRelease | 'new' | null>(null);
  const [scope, setScope] = useState<QtSourceScope>(emptyScope);
  const [tag, setTag] = useState('');
  const [entries, setEntries] = useState<QtPluginEntry[]>([]);
  const [previewing, setPreviewing] = useState(false);
  const [previewError, setPreviewError] = useState('');
  const localFile = useRef('');
  const filePicker = useRef<HTMLInputElement>(null);
  const validTag = /^plugins-\d{10,12}$/.test(tag.trim());
  const [selected, setSelected] = useState<QtPluginEntry[]>([]);
  const [picked, setPicked] = useState<string[]>([]);
  const [batch, setBatch] = useState<BatchAction>();
  const [failures, setFailures] = useState<Record<string, string>>({});
  const [progress, setProgress] = useState('');
  const [imported, setImported] = useState<string[]>([]);
  const [published, setPublished] = useState<string>();
  const [customSystems, setCustomSystems] = useState(false);
  const supported = supportedSystems(selected);
  const activeSystems = scope.platforms.filter((platform) => supported.includes(platform));
  const incompatible = selected.filter(
    (item) => !item.systems.some((p) => scope.platforms.includes(p)),
  );
  const selectable = releases.filter((row) => !row.bad);
  const chosen = selectable.filter((row) => picked.includes(row.id));
  const targetsForBatch = batch ? chosen.filter((row) => applicable(row, batch)) : [];
  const remaining = entries.filter((entry) => !imported.includes(entry.id));
  const [versions, setVersions] = useState<QtUpdate[]>([]);
  const [stats, setStats] = useState<QtSourceStatRow[] | null>(null);
  const [revoking, setRevoking] = useState<QtSourceRelease>();
  const [targets, setTargets] = useState<QtSourceRelease[]>([]);
  const [target, setTarget] = useState<number>();
  const listSeq = useRef(0);
  const previewSeq = useRef(0);
  const dialogSeq = useRef(0);
  const writing = useRef(false);
  const systems = (dict.qt_update_platform?.length ? dict.qt_update_platform : fallbackSystems).map(
    (item) => ({ label: item.label, value: Number(item.value) }),
  );
  const channels = dict.qt_update_channel?.length ? dict.qt_update_channel : fallbackChannels;
  const systemLabel = (v: number) => enumLabel(systems, v);

  const load = useCallback(async () => {
    const request = ++listSeq.current;
    setLoading(true);
    try {
      const res = await sourceReleaseApi.list(page, 10, {
        channel,
        platform,
        published: published ? published === 'true' : undefined,
      });
      if (request !== listSeq.current) return;
      assertOk(res);
      if (!res.data.records?.length && page > 1) {
        setPage(page - 1);
        return;
      }
      const records = res.data.records || [];
      setReleases(records);
      setPicked((prev) => prev.filter((id) => records.some((row) => row.id === id && !row.bad)));
      setTotal(res.data.total || 0);
    } catch (error) {
      if (request === listSeq.current) {
        setReleases([]);
        setPicked([]);
        setTotal(0);
        message.error(getErrorMessage(error, '加载发布记录失败'));
      }
    } finally {
      if (request === listSeq.current) setLoading(false);
    }
  }, [channel, page, platform, published]);

  useEffect(() => {
    const requests = listSeq;
    void load();
    return () => {
      requests.current++;
    };
  }, [load]);

  useEffect(() => {
    const dialogs = dialogSeq;
    const previews = previewSeq;
    let alive = true;
    fetchDictOptions([
      'qt_update_platform',
      'qt_update_channel',
      'qt_source_report_result',
      'qt_source_release_state',
    ])
      .then((result) => {
        if (alive) setDict(result);
      })
      .catch(() => {});
    return () => {
      alive = false;
      dialogs.current++;
      previews.current++;
    };
  }, []);

  function resetPreview() {
    previewSeq.current++;
    localFile.current = '';
    setPreviewError('');
    setSelected([]);
    setCustomSystems(false);
    setImported([]);
    setFailures({});
    setEntries([]);
    setScope((prev) => ({ ...prev, platforms: [], appVersionCodes: {} }));
    setPreviewing(false);
  }

  function closeEditor() {
    resetPreview();
    dialogSeq.current++;
    setEditor(null);
    setRevoking(undefined);
  }

  function openEditor(row?: QtSourceRelease) {
    const request = ++dialogSeq.current;
    resetPreview();
    setTag('');
    setVersions([]);
    setSelected(row ? [row.plugin] : []);
    setEditor(row ?? 'new');
    setScope(
      row
        ? {
            channel: row.channel,
            platforms: row.platforms,
            notes: row.notes ?? '',
            appVersionCodes: row.appVersionCodes ?? {},
          }
        : emptyScope,
    );
    qtAdminApi
      .updates(1, 200)
      .then((res) => {
        if (request === dialogSeq.current && res.code === 200) setVersions(res.data.records ?? []);
      })
      .catch(() => {
        if (request === dialogSeq.current)
          message.error('应用版本列表读取失败，已有准入条件已保留');
      });
  }

  function selectEntries(items: QtPluginEntry[]) {
    setSelected(items);
    // Keep an explicit device choice when its last matching plugin is toggled off and back on.
    if (!customSystems || !items.length) {
      setScope((prev) => ({ ...prev, platforms: supportedSystems(items) }));
    }
    if (items.length === 0) setCustomSystems(false);
  }

  function toggleEntry(item: QtPluginEntry) {
    const ids = new Set(selected.map((entry) => entry.id));
    if (ids.has(item.id)) ids.delete(item.id);
    else ids.add(item.id);
    selectEntries(remaining.filter((entry) => ids.has(entry.id)));
  }

  function closeBatch() {
    if (writing.current) return;
    setBatch(undefined);
    setFailures({});
  }

  function changePage(next: number) {
    if (writing.current) return;
    setPicked([]);
    setPage(next);
  }

  async function preview(file?: File) {
    resetPreview();
    const request = previewSeq.current;
    setPreviewing(true);
    try {
      if (file) {
        const data = await encodeOfficialPlugin(file);
        if (request !== previewSeq.current) return;
        const res = await sourceReleaseApi.local(data);
        if (request !== previewSeq.current) return;
        assertOk(res);
        localFile.current = data;
        setEntries([res.data]);
        setSelected([res.data]);
        setScope((prev) => ({ ...prev, platforms: res.data.systems, appVersionCodes: {} }));
      } else {
        const res = await sourceReleaseApi.catalog(tag.trim());
        if (request !== previewSeq.current) return;
        assertOk(res);
        if (!res.data?.length) throw new Error('该发行目录中没有插件');
        setEntries(res.data);
      }
    } catch (error) {
      if (request === previewSeq.current) {
        setPreviewError(getErrorMessage(error, file ? '官方插件验签失败' : '读取官方目录失败'));
      }
    } finally {
      if (request === previewSeq.current) setPreviewing(false);
    }
  }

  async function write(
    action: () => Promise<{ code: number; msg?: string }>,
    confirmation: string,
  ) {
    if (writing.current || !canEdit) return;
    writing.current = true;
    setSaving(true);
    try {
      assertOk(await action());
      closeEditor();
      message.success(confirmation);
      await load();
    } catch (error) {
      message.error(getErrorMessage(error, '保存失败，请重试'));
    } finally {
      writing.current = false;
      setSaving(false);
    }
  }

  // Each request reuses the existing per-release transaction and permission check.
  // Run writes once. If an item fails, keep only the affected selections for review.
  async function runItems(items: BatchItem[], importing: boolean) {
    if (!canEdit || writing.current || !items.length) return;
    const generation = ++dialogSeq.current;
    writing.current = true;
    setSaving(true);
    setFailures({});
    const failed: Record<string, string> = {};
    const completed: string[] = [];
    try {
      for (const [index, item] of items.entries()) {
        if (generation !== dialogSeq.current) return;
        setProgress(`正在处理 ${index + 1}/${items.length} · ${item.name}`);
        try {
          assertOk(await item.run());
          completed.push(item.id);
        } catch (error) {
          failed[item.id] = getErrorMessage(error, '处理结果未知，请先刷新核对');
        }
      }
      if (generation !== dialogSeq.current) return;
      const count = Object.keys(failed).length;
      if (count) {
        setFailures(failed);
        if (importing) {
          setImported((prev) => [...prev, ...completed]);
          selectEntries(selected.filter((item) => item.id in failed));
        } else {
          setPicked(Object.keys(failed));
        }
        message.error(`成功 ${completed.length} 项，${count} 项未完成，请核对后重试`);
      } else {
        if (importing) closeEditor();
        else setBatch(undefined);
        setPicked([]);
        message.success(
          importing
            ? `验签通过，已创建 ${completed.length} 份草稿`
            : `已处理 ${completed.length} 项`,
        );
      }
      await load();
    } finally {
      writing.current = false;
      setSaving(false);
      setProgress('');
    }
  }

  async function runBatch() {
    if (!batch || loading) return;
    await runItems(
      targetsForBatch.map((row) => ({
        id: row.id,
        name: row.plugin.name,
        run: () => sourceReleaseApi[batch](row.id),
      })),
      false,
    );
  }

  async function saveDraft() {
    if (!editor || !selected.length || !scope.platforms.length || incompatible.length || previewing)
      return;
    if (editor !== 'new') {
      await write(
        () => sourceReleaseApi.update(editor.id, releaseScope(scope, editor.plugin)),
        '已更新投放条件',
      );
      return;
    }
    const source = localFile.current
      ? { localFile: localFile.current }
      : { catalogTag: tag.trim() };
    await runItems(
      selected.map((plugin) => ({
        id: plugin.id,
        name: plugin.name,
        run: () =>
          sourceReleaseApi.create({
            ...releaseScope(scope, plugin),
            ...source,
            pluginId: plugin.id,
            sha256: plugin.sha256,
          }),
      })),
      true,
    );
  }

  async function openRevocation(row: QtSourceRelease) {
    const request = ++dialogSeq.current;
    setTargets([]);
    setTarget(undefined);
    setRevoking(row);
    try {
      const res = await sourceReleaseApi.list(1, 10, {
        pluginId: row.pluginId,
        published: true,
        channel: row.channel,
        full: 1,
      });
      if (request !== dialogSeq.current) return;
      assertOk(res);
      setTargets(
        res.data.records.filter(
          (candidate) =>
            !candidate.bad &&
            candidate.sourceVersionCode < row.sourceVersionCode &&
            row.platforms.every((p) => candidate.platforms.includes(p)),
        ),
      );
    } catch (error) {
      if (request === dialogSeq.current) message.error(getErrorMessage(error, '加载回退目标失败'));
    }
  }

  async function showStats() {
    const request = ++dialogSeq.current;
    try {
      const res = await sourceReleaseApi.stats();
      if (request !== dialogSeq.current) return;
      assertOk(res);
      setStats(res.data);
    } catch (error) {
      if (request === dialogSeq.current) message.error(getErrorMessage(error, '读取装载统计失败'));
    }
  }

  const columns = [
    ...(canEdit
      ? [
          {
            key: 'select',
            title: (
              <Checkbox
                aria-label="全选本页可操作插件"
                disabled={loading || saving || !selectable.length}
                checked={
                  chosen.length === 0
                    ? false
                    : chosen.length === selectable.length
                      ? true
                      : 'indeterminate'
                }
                onCheckedChange={(checked) =>
                  setPicked(checked ? selectable.map((row) => row.id) : [])
                }
              />
            ),
            width: 48,
            render: (_: unknown, row: QtSourceRelease) => (
              <Checkbox
                aria-label={`选择 ${row.plugin.name} ${row.sourceVersionName} ${enumLabel(channels, row.channel)}`}
                disabled={row.bad || saving || loading}
                checked={!row.bad && picked.includes(row.id)}
                onCheckedChange={(checked) =>
                  setPicked((prev) =>
                    checked ? [...prev, row.id] : prev.filter((id) => id !== row.id),
                  )
                }
              />
            ),
          },
        ]
      : []),
    {
      title: '插件',
      dataIndex: 'pluginId',
      width: 180,
      render: (id: string, row: QtSourceRelease) => (
        <div>
          {row.plugin.name}
          {row.plugin.seal === 'QTENC1' && <Tag>{row.plugin.grantVersion === 1 ? '加密 · 自动授权' : '加密 · 手动解锁'}</Tag>}
          <div className="text-muted-foreground text-xs">{id}</div>
        </div>
      ),
    },
    { title: '版本', dataIndex: 'sourceVersionName', width: 150 },
    {
      title: '系统',
      dataIndex: 'platforms',
      width: 210,
      render: (values: number[]) => values.map(systemLabel).join('、'),
    },
    {
      title: '渠道',
      dataIndex: 'channel',
      width: 96,
      render: (v: string) => enumLabel(channels, v),
    },
    {
      title: '状态',
      dataIndex: 'published',
      width: 110,
      render: (_: unknown, row: QtSourceRelease) => {
        const state = row.bad ? 'bad' : row.published ? 'published' : 'unpublished';
        const label = dict.qt_source_release_state?.find((item) => item.value === state)?.label;
        return (
          <Tag color={row.bad ? 'error' : row.published ? 'success' : 'default'}>
            {label ?? (row.bad ? '已撤销' : row.published ? '已发布' : '未发布')}
          </Tag>
        );
      },
    },
    {
      title: '更新说明',
      dataIndex: 'notes',
      width: 230,
      render: (value: string, row: QtSourceRelease) => value || row.plugin.notes.join('；'),
    },
    {
      title: '发布时间',
      dataIndex: 'publishedAt',
      width: 170,
      render: (value?: string) => value?.replace('T', ' ') || '—',
    },
    {
      title: '操作',
      fixed: 'right' as const,
      width: 154,
      render: (_: unknown, row: QtSourceRelease) => {
        if (row.bad) return row.rollbackTo ? '回退至 ' + row.rollbackTo : '按可用版本回退';
        const disabled = saving || !canEdit;
        return (
          <Space size={2}>
            {row.published ? (
              <>
                <Popconfirm
                  title="撤回后停止投放，已安装的版本继续使用。确认撤回？"
                  disabled={disabled}
                  onConfirm={() => write(() => sourceReleaseApi.unpublish(row.id), '已撤回')}
                >
                  <ActionIcon label="撤回" icon={<RollbackOutlined />} disabled={disabled} />
                </Popconfirm>
                <ActionIcon
                  label="撤销版本"
                  icon={<ExclamationCircleOutlined />}
                  destructive
                  disabled={disabled}
                  onClick={() => void openRevocation(row)}
                />
              </>
            ) : (
              <>
                <ActionIcon
                  label="编辑"
                  icon={<EditOutlined />}
                  disabled={disabled}
                  onClick={() => openEditor(row)}
                />
                <Popconfirm
                  title={'发布 ' + row.plugin.name + ' ' + row.sourceVersionName + '？'}
                  disabled={disabled}
                  onConfirm={() => write(() => sourceReleaseApi.publish(row.id), '已发布')}
                >
                  <ActionIcon label="发布" icon={<CloudUploadOutlined />} disabled={disabled} />
                </Popconfirm>
                <Popconfirm
                  title="删除此版本的发布记录？"
                  disabled={disabled}
                  onConfirm={() => write(() => sourceReleaseApi.remove(row.id), '已删除')}
                >
                  <ActionIcon
                    label="删除"
                    icon={<DeleteOutlined />}
                    destructive
                    disabled={disabled}
                  />
                </Popconfirm>
              </>
            )}
          </Space>
        );
      },
    },
  ];

  return (
    <div className="flex flex-col gap-3 md:min-h-0 md:flex-1">
      <FilterBar
        className="shrink-0"
        actions={
          <Space wrap>
            {canEdit && (
              <Button
                type="primary"
                icon={<PlusOutlined />}
                disabled={saving}
                onClick={() => openEditor()}
              >
                导入插件
              </Button>
            )}
            <Button icon={<BarChartOutlined />} disabled={saving} onClick={showStats}>
              装载统计
            </Button>
          </Space>
        }
      >
        <Space wrap>
          <Select
            allowClear
            disabled={saving}
            placeholder="全部渠道"
            style={{ width: 140 }}
            value={channel}
            options={channels}
            onChange={(v) => {
              setChannel(v);
              changePage(1);
            }}
          />
          <Select
            allowClear
            disabled={saving}
            placeholder="全部系统"
            style={{ width: 140 }}
            value={platform}
            options={systems}
            onChange={(v) => {
              setPlatform(v);
              changePage(1);
            }}
          />
          <Select
            allowClear
            disabled={saving}
            placeholder="全部发布状态"
            style={{ width: 150 }}
            value={published}
            options={[
              { value: 'false', label: '未发布' },
              { value: 'true', label: '已发布及已撤销' },
            ]}
            onChange={(value) => {
              setPublished(value);
              changePage(1);
            }}
          />
        </Space>
      </FilterBar>
      {canEdit && chosen.length > 0 && (
        <div
          role="group"
          aria-label="批量操作"
          className="bg-muted/50 flex shrink-0 flex-wrap items-center gap-2 rounded-md border px-3 py-2"
        >
          <span className="text-sm font-medium" aria-live="polite">
            已选 {chosen.length} 项
          </span>
          {(Object.keys(batchActions) as BatchAction[]).map((action) => (
            <Button
              key={action}
              size="small"
              danger={action === 'remove' || action === 'markBad'}
              disabled={saving || loading || !chosen.some((row) => applicable(row, action))}
              onClick={() => {
                setFailures({});
                setBatch(action);
              }}
            >
              {batchActions[action].title}
            </Button>
          ))}
          <Button
            className="ml-auto"
            type="link"
            size="small"
            disabled={saving}
            onClick={() => setPicked([])}
          >
            清空选择
          </Button>
        </div>
      )}
      <ResizableTable
        rowKey="id"
        columns={columns}
        dataSource={releases}
        loading={loading}
        scroll={{ x: 'max-content' }}
        pagination={{ current: page, total, pageSize: 10, onChange: changePage }}
      />
      {batch && (
        <Modal
          title={batchActions[batch].title}
          open
          onCancel={closeBatch}
          onOk={runBatch}
          okText={
            Object.keys(failures).length
              ? '重试未完成项'
              : '确认' + batchActions[batch].title.slice(2)
          }
          okButtonProps={{
            disabled: loading || !canEdit || !targetsForBatch.length,
            danger: batch === 'remove' || batch === 'markBad',
          }}
          confirmLoading={saving}
          cancelButtonProps={{ disabled: saving }}
          width={540}
        >
          <div className="space-y-3 text-sm">
            <p>{batchActions[batch].message}</p>
            <p className="text-muted-foreground">
              将处理 {targetsForBatch.length} 项
              {chosen.length > targetsForBatch.length &&
                `，跳过 ${chosen.length - targetsForBatch.length} 项状态不符的记录`}
            </p>
            <ul className="max-h-60 divide-y overflow-y-auto">
              {chosen.map((row) => (
                <li key={row.id} className="flex flex-wrap items-center justify-between gap-2 py-2">
                  <span>
                    {row.plugin.name} · {row.sourceVersionName} · {enumLabel(channels, row.channel)}
                  </span>
                  <span className="text-muted-foreground">
                    {!applicable(row, batch) ? '跳过' : row.published ? '已发布' : '未发布'}
                  </span>
                </li>
              ))}
            </ul>
            {Object.entries(failures).map(([id, why]) => (
              <p key={id} role="alert" className="text-destructive break-words">
                {chosen.find((row) => row.id === id)?.plugin.name ?? id} · {why}
              </p>
            ))}
            {progress && <p role="status">{progress}</p>}
          </div>
        </Modal>
      )}
      <Modal
        title={editor === 'new' ? '从官方目录导入插件' : '编辑插件投放'}
        open={editor != null}
        width={720}
        onCancel={() => {
          if (!saving) closeEditor();
        }}
        onOk={saveDraft}
        confirmLoading={saving}
        okText={editor === 'new' && selected.length > 1 ? `导入 ${selected.length} 个插件` : '确定'}
        cancelButtonProps={{ disabled: saving }}
        okButtonProps={{
          disabled:
            !canEdit ||
            !selected.length ||
            !scope.platforms.length ||
            !!incompatible.length ||
            previewing,
        }}
        destroyOnClose
      >
        <div className="flex flex-col gap-4">
          {editor === 'new' && (
            <>
              <label htmlFor="plugin-release-tag">发行标签</label>
              <Space>
                <Input
                  id="plugin-release-tag"
                  aria-label="发行标签"
                  placeholder="plugins-YYYYMMDDNN"
                  value={tag}
                  disabled={saving}
                  onChange={(e) => {
                    resetPreview();
                    setTag(e.target.value);
                  }}
                />
                <Button
                  onClick={() => preview()}
                  loading={previewing}
                  disabled={saving || !validTag}
                >
                  读取目录
                </Button>
              </Space>
              {previewError && (
                <div role="alert" className="text-destructive text-sm">
                  {previewError}
                </div>
              )}
              <div className="flex flex-wrap items-center gap-3 text-sm">
                <input
                  ref={filePicker}
                  type="file"
                  hidden
                  accept=".qtplugin"
                  aria-label="选择官方插件文件"
                  disabled={saving}
                  onChange={(event) => {
                    const file = event.currentTarget.files?.[0];
                    event.currentTarget.value = '';
                    if (file) void preview(file);
                  }}
                />
                <Button disabled={saving} onClick={() => filePicker.current?.click()}>
                  从文件导入
                </Button>
                <a
                  href={`https://cnb.cool/canace/qt-sources-sdk/-/releases${validTag ? '/tag/' + tag.trim() : ''}`}
                  rel="noreferrer"
                  target="_blank"
                  className="underline"
                >
                  下载官方 .qtplugin 文件
                </a>
              </div>
              {entries.length > 0 && (
                <div className="space-y-2">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="text-sm" aria-live="polite">
                      已选 {selected.length} / {remaining.length} 个插件
                    </span>
                    {remaining.length > 1 && (
                      <Button
                        type="link"
                        size="small"
                        disabled={saving}
                        onClick={() =>
                          selectEntries(selected.length === remaining.length ? [] : remaining)
                        }
                      >
                        {selected.length === remaining.length ? '取消全选' : '全选插件'}
                      </Button>
                    )}
                  </div>
                  <div className="grid gap-2 sm:grid-cols-2">
                    {entries.map((entry) => {
                      const checked = selected.some((item) => item.id === entry.id);
                      const done = imported.includes(entry.id);
                      return (
                        <div key={entry.id} className="min-w-0 space-y-1">
                          <Button
                            block
                            aria-pressed={checked}
                            className="aria-pressed:border-primary aria-pressed:bg-primary/5 aria-pressed:text-primary justify-start"
                            disabled={saving || done}
                            icon={checked || done ? <CheckOutlined /> : undefined}
                            onClick={() => toggleEntry(entry)}
                          >
                            <span className="truncate">
                              {entry.name} · {entry.versionName}
                            </span>
                          </Button>
                          {done && <div className="text-muted-foreground text-xs">已导入</div>}
                          {failures[entry.id] && (
                            <div role="alert" className="text-destructive text-xs break-words">
                              {failures[entry.id]}
                            </div>
                          )}
                        </div>
                      );
                    })}
                  </div>
                </div>
              )}
            </>
          )}
          {selected.length > 0 && (
            <>
              <div className="max-h-56 divide-y overflow-y-auto rounded-md border px-3 text-sm">
                {selected.map((item) => (
                  <details key={item.id} className="py-2" open={selected.length === 1}>
                    <summary className="cursor-pointer">
                      <strong>{item.name}</strong> · {Math.ceil(item.size / 1024)} KiB ·{' '}
                      {item.permissions.includes('account') ? '网络与平台账号' : '仅网络'}
                      {item.seal === 'QTENC1' && (item.grantVersion === 1 ? ' · 加密 · 自动授权' : ' · 加密 · 手动解锁')}
                    </summary>
                    <div className="text-muted-foreground mt-1 text-xs break-all">
                      {item.id} · API {item.apiVersion} · SHA-256 {item.sha256}
                    </div>
                    {item.notes.map((note, i) => (
                      <div key={i}>{note}</div>
                    ))}
                  </details>
                ))}
              </div>
              {selected.length > 1 && (
                <p className="text-muted-foreground text-sm">
                  每个插件只投放到勾选范围中它支持的系统。渠道、版本准入和说明共用。
                </p>
              )}
              {incompatible.length > 0 && (
                <div role="alert" className="text-destructive text-sm">
                  请为 {incompatible.map((entry) => entry.name).join('、')} 选择支持的系统。
                </div>
              )}
              {selected.some((entry) => entry.grantVersion === 1) && (
                <p className="text-muted-foreground text-sm">
                  自动授权插件发布后，符合投放条件的新版客户端可直接安装。旧客户端继续使用兼容版本。
                </p>
              )}
              {selected.some((entry) => entry.seal === 'QTENC1' && entry.grantVersion !== 1) && (
                <p className="text-muted-foreground text-sm">
                  手动解锁的历史版本需要单独交付解锁码，请勿写入更新说明。
                </p>
              )}
              {progress && <p role="status">{progress}</p>}
              <label>投放系统</label>
              <Select
                mode="multiple"
                disabled={saving}
                options={systems.filter((p) => supported.includes(p.value))}
                value={activeSystems}
                onChange={(values: number[]) => {
                  setCustomSystems(true);
                  setScope((prev) => ({ ...prev, platforms: values ?? [] }));
                }}
              />
              <label>渠道</label>
              <Select
                disabled={saving}
                options={channels}
                value={scope.channel}
                onChange={(value: string) => setScope((prev) => ({ ...prev, channel: value }))}
              />
              <div>应用版本准入（留空允许全部版本）</div>
              {activeSystems.map((system) => (
                <div key={system} className="grid grid-cols-[100px_1fr] items-center gap-2">
                  <span>{systemLabel(system)}</span>
                  <Select
                    mode="multiple"
                    allowClear
                    disabled={saving}
                    placeholder="全部版本"
                    options={versionOptions(versions, system, scope.appVersionCodes[system] ?? [])}
                    value={scope.appVersionCodes[system] ?? []}
                    onChange={(values: number[]) =>
                      setScope((prev) => ({
                        ...prev,
                        appVersionCodes: { ...prev.appVersionCodes, [system]: values ?? [] },
                      }))
                    }
                  />
                </div>
              ))}
              <label>更新说明</label>
              <Input.TextArea
                rows={3}
                disabled={saving}
                maxLength={1024}
                value={scope.notes}
                placeholder="留空使用插件自带的更新说明"
                onChange={(e) => setScope((prev) => ({ ...prev, notes: e.target.value }))}
              />
            </>
          )}
        </div>
      </Modal>
      <Modal
        title={'撤销 ' + (revoking?.plugin.name ?? '') + ' ' + (revoking?.sourceVersionName ?? '')}
        open={!!revoking}
        onCancel={() => {
          if (!saving) closeEditor();
        }}
        confirmLoading={saving}
        onOk={() =>
          revoking && write(() => sourceReleaseApi.markBad(revoking.id, target), '已撤销该插件版本')
        }
        destroyOnClose
      >
        <p className="mb-3">此版本将永久停止投放。受影响的用户可以回退到同一插件的可用版本。</p>
        <Select
          allowClear
          placeholder="自动选择可用版本"
          style={{ width: '100%' }}
          options={targets.map((row) => ({
            value: row.sourceVersionCode,
            label: row.sourceVersionName,
          }))}
          value={target}
          onChange={setTarget}
        />
      </Modal>
      <Modal
        title="插件装载统计"
        open={stats !== null}
        onCancel={() => setStats(null)}
        footer={null}
        width={760}
      >
        <ResizableTable
          rowKey={(row: QtSourceStatRow) =>
            [row.plugin_id, row.source_version_code, row.platform, row.result].join(':')
          }
          dataSource={stats ?? []}
          pagination={{ pageSize: 10 }}
          columns={[
            { title: '插件', dataIndex: 'plugin_id' },
            { title: '版本', dataIndex: 'source_version_code' },
            { title: '系统', dataIndex: 'platform', render: systemLabel },
            {
              title: '结果',
              dataIndex: 'result',
              render: (v: string) => enumLabel(dict.qt_source_report_result ?? [], v),
            },
            { title: '装载次数', dataIndex: 'cnt' },
          ]}
        />
      </Modal>
    </div>
  );
}
