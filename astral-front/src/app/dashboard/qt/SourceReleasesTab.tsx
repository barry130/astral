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
  CloudUploadOutlined,
  DeleteOutlined,
  EditOutlined,
  ExclamationCircleOutlined,
  PlusOutlined,
  RollbackOutlined,
} from '@/components/antd-compat/icons';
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
  const [selected, setSelected] = useState<QtPluginEntry>();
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
      const res = await sourceReleaseApi.list(page, 10, { channel, platform });
      if (request !== listSeq.current) return;
      assertOk(res);
      if (!res.data.records?.length && page > 1) {
        setPage(page - 1);
        return;
      }
      setReleases(res.data.records || []);
      setTotal(res.data.total || 0);
    } catch (error) {
      if (request === listSeq.current) message.error(getErrorMessage(error, '加载发布记录失败'));
    } finally {
      if (request === listSeq.current) setLoading(false);
    }
  }, [channel, page, platform]);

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
    setSelected(undefined);
    setEntries([]);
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
    setSelected(row?.plugin);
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

  function selectEntry(entry: QtPluginEntry) {
    setSelected(entry);
    setScope((prev) => ({ ...prev, platforms: entry.systems, appVersionCodes: {} }));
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
        selectEntry(res.data);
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

  async function saveDraft() {
    if (!editor || !selected || !scope.platforms.length || previewing) return;
    const appVersionCodes = Object.fromEntries(
      scope.platforms.map((p) => [p, scope.appVersionCodes[p] ?? []]),
    );
    const data = { ...scope, appVersionCodes };
    if (editor === 'new') {
      await write(
        () =>
          sourceReleaseApi.create({
            ...data,
            ...(localFile.current ? { localFile: localFile.current } : { catalogTag: tag.trim() }),
            pluginId: selected.id,
            sha256: selected.sha256,
          }),
        '验签通过，已创建草稿',
      );
    } else {
      await write(() => sourceReleaseApi.update(editor.id, data), '已更新投放条件');
    }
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
    {
      title: '插件',
      dataIndex: 'pluginId',
      width: 180,
      render: (id: string, row: QtSourceRelease) => (
        <div>
          {row.plugin.name}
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
      <FilterBar className="shrink-0">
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
          <Button icon={<BarChartOutlined />} onClick={showStats}>
            装载统计
          </Button>
          <Select
            allowClear
            placeholder="全部渠道"
            style={{ width: 140 }}
            value={channel}
            options={channels}
            onChange={(v) => {
              setChannel(v);
              setPage(1);
            }}
          />
          <Select
            allowClear
            placeholder="全部系统"
            style={{ width: 140 }}
            value={platform}
            options={systems}
            onChange={(v) => {
              setPlatform(v);
              setPage(1);
            }}
          />
        </Space>
      </FilterBar>
      <ResizableTable
        rowKey="id"
        columns={columns}
        dataSource={releases}
        loading={loading}
        scroll={{ x: 'max-content' }}
        pagination={{ current: page, total, pageSize: 10, onChange: setPage }}
      />
      <Modal
        title={editor === 'new' ? '从官方目录导入插件' : '编辑插件投放'}
        open={editor != null}
        width={720}
        onCancel={() => {
          if (!saving) closeEditor();
        }}
        onOk={saveDraft}
        confirmLoading={saving}
        okButtonProps={{ disabled: !canEdit || !selected || !scope.platforms.length || previewing }}
        destroyOnClose
      >
        <div className="flex flex-col gap-4">
          {editor === 'new' && (
            <>
              <label>发行标签</label>
              <Space>
                <Input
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
                <div className="flex flex-wrap gap-2">
                  {entries.map((entry) => (
                    <Button
                      key={entry.id}
                      type={selected?.id === entry.id ? 'primary' : 'default'}
                      disabled={saving}
                      onClick={() => {
                        if (selected?.id !== entry.id) selectEntry(entry);
                      }}
                    >
                      {entry.name} · {entry.versionName}
                    </Button>
                  ))}
                </div>
              )}
            </>
          )}
          {selected && (
            <>
              <div className="rounded-md border p-3 text-sm">
                <strong>
                  {selected.id} · API {selected.apiVersion}
                </strong>
                <div>
                  {Math.ceil(selected.size / 1024)} KiB ·{' '}
                  {selected.permissions.includes('account') ? '网络与平台账号' : '仅网络'}
                </div>
                <div className="text-muted-foreground text-xs break-all">
                  SHA-256 {selected.sha256}
                </div>
                {selected.notes.map((note, i) => (
                  <div key={i}>{note}</div>
                ))}
              </div>
              <label>投放系统</label>
              <Select
                mode="multiple"
                options={systems.filter((p) => selected.systems.includes(p.value))}
                value={scope.platforms}
                onChange={(values: number[]) =>
                  setScope((prev) => ({ ...prev, platforms: values }))
                }
              />
              <label>渠道</label>
              <Select
                options={channels}
                value={scope.channel}
                onChange={(value: string) => setScope((prev) => ({ ...prev, channel: value }))}
              />
              <div>应用版本准入（留空允许全部版本）</div>
              {scope.platforms.map((system) => (
                <div key={system} className="grid grid-cols-[100px_1fr] items-center gap-2">
                  <span>{systemLabel(system)}</span>
                  <Select
                    mode="multiple"
                    allowClear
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
