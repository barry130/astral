const assert = require('node:assert/strict');
const { test, before } = require('node:test');
const { createSourceLoader } = require('./helpers/load-typescript.cjs');
const { JSDOM } = require(process.env.FRONT_TEST_JSDOM_PATH || 'jsdom');
const dom = new JSDOM('<!doctype html><html><body></body></html>', { url: 'https://fixture.example' });
for (const key of ['window', 'document', 'HTMLElement', 'Element', 'Node', 'NodeFilter', 'Event', 'CustomEvent', 'MutationObserver', 'HTMLInputElement', 'HTMLTextAreaElement']) global[key] = dom.window[key];
Object.defineProperty(global, 'navigator', { configurable: true, value: dom.window.navigator });
global.getComputedStyle = dom.window.getComputedStyle.bind(dom.window);
global.ResizeObserver = class { observe() {} unobserve() {} disconnect() {} };
global.requestAnimationFrame = callback => setTimeout(callback, 0);
global.cancelAnimationFrame = clearTimeout;
dom.window.matchMedia = query => ({ matches: false, media: query, addEventListener() {}, removeEventListener() {} });
global.IS_REACT_ACT_ENVIRONMENT = true;
const React = require('react');
before(context => {
  const nativeMatches = dom.window.Element.prototype.matches;
  context.mock.method(dom.window.Element.prototype, 'matches', function (selector) {
    if (selector === ':modal' || selector === ':fullscreen' || selector === ':popover-open') return false;
    return nativeMatches.call(this, selector);
  });
});
const { createRoot } = require('react-dom/client');
const load = createSourceLoader();
const { Modal, Drawer } = load('components/antd-compat/Overlay.tsx');
const { Popconfirm } = load('components/antd-compat/Feedback.tsx');
const { Select, AutoComplete } = load('components/antd-compat/Inputs.tsx');
const { MoreActions } = load('components/more-actions.tsx');
const { Dialog, DialogContent, DialogTitle } = load('components/ui/dialog.tsx');
const element = React.createElement;
const button = (text, scope = document) => [...scope.querySelectorAll('button')].find(item => item.textContent.trim() === text);

async function click(target) {
  assert.ok(target, 'action must exist');
  await React.act(async () => target.dispatchEvent(new dom.window.MouseEvent('click', { bubbles: true })));
}

async function mount(component, run) {
  const container = document.createElement('div');
  document.body.append(container);
  const root = createRoot(container);
  const render = async next => React.act(async () => root.render(next));
  try {
    await render(component);
    await run(container, render);
  } finally {
    await React.act(async () => root.unmount());
    container.remove();
  }
}

function backgroundAction(Action, props = {}) {
  return element(React.Fragment, null,
    element(Modal, { title: '新建记录', open: props.editorOpen }),
    props.created && element(Action),
  );
}

test('new row confirmation remains reachable after the editor closes without a page reload', async () => {
  let confirmed = 0;
  function Action() {
    return element(Popconfirm, { title: '确认发布新记录', onConfirm: async () => { confirmed++; } }, element('button', null, '发布'));
  }
  await mount(backgroundAction(Action, { editorOpen: true }), async (container, render) => {
    await render(backgroundAction(Action, { editorOpen: true, created: true }));
    await render(backgroundAction(Action, { editorOpen: false, created: true }));
    for (let attempt = 0; attempt < 2; attempt++) {
      await click(button('发布'));
      const popup = document.querySelector('[data-slot="popover-content"]');
      assert.ok(popup, 'confirmation must be attached to the live document');
      assert.match(popup.textContent, /确认发布新记录/);
      assert.equal(popup.closest('[data-slot="dialog-content"]'), null);
      await click(button('确定', popup));
      assert.equal(confirmed, attempt + 1);
    }
  });
});

test('new row more-actions menu remains usable after an unrelated editor closes', async () => {
  let selected = 0;
  function Action() {
    return element(MoreActions, { label: '新记录' }, element('button', { onClick: () => { selected++; } }, '查看记录'));
  }
  await mount(backgroundAction(Action, { editorOpen: true }), async (container, render) => {
    await render(backgroundAction(Action, { editorOpen: true, created: true }));
    await render(backgroundAction(Action, { editorOpen: false, created: true }));
    await click(document.querySelector('[aria-label="新记录的更多操作"]'));
    const popup = document.querySelector('[data-slot="popover-content"]');
    assert.ok(popup, 'more-actions must not target the removed editor');
    await click(button('查看记录', popup));
    assert.equal(selected, 1);
  });
});

test('a select outside a closing editor keeps its options selectable', async () => {
  const selected = [];
  function Action() {
    return element(Select, { options: [{ value: 'enabled', label: '启用' }], onChange: value => selected.push(value) });
  }
  await mount(backgroundAction(Action, { editorOpen: true }), async (container, render) => {
    await render(backgroundAction(Action, { editorOpen: true, created: true }));
    await render(backgroundAction(Action, { editorOpen: false, created: true }));
    await click(document.querySelector('[role="combobox"]'));
    const option = button('启用', document.querySelector('[data-slot="popover-content"]') ?? document);
    assert.ok(option, 'options must stay in the live document');
    await click(option);
    assert.deepEqual(selected, ['enabled']);
  });
});

test('an input-anchored autocomplete outside an editor remains connected after closing it', async () => {
  function Action() {
    return element(AutoComplete, { options: [{ value: 'fixture', label: '候选值' }] });
  }
  await mount(backgroundAction(Action, { editorOpen: true }), async (container, render) => {
    await render(backgroundAction(Action, { editorOpen: true, created: true }));
    await render(backgroundAction(Action, { editorOpen: false, created: true }));
    await React.act(async () => container.querySelector('input').focus());
    const popup = document.querySelector('[data-slot="popover-content"]');
    assert.ok(popup, 'input-anchored popover must stay connected');
    assert.match(popup.textContent, /候选值/);
  });
});

test('nested dialog confirmation portals into its own dialog and works after reopening', async () => {
  let confirmed = 0;
  function Fixture({ innerOpen }) {
    return element(Modal, { title: '外层', open: true },
      element(Modal, { title: '内层', open: innerOpen },
        element(Popconfirm, { title: '内层确认', onConfirm: () => { confirmed++; } }, element('button', null, '内层操作')),
      ),
    );
  }
  await mount(element(Fixture, { innerOpen: true }), async (container, render) => {
    for (let attempt = 0; attempt < 2; attempt++) {
      await click(button('内层操作'));
      const popup = document.querySelector('[data-slot="popover-content"]');
      assert.ok(popup);
      const owner = popup.closest('[data-slot="dialog-content"]');
      assert.equal(owner?.querySelector('h2')?.textContent, '内层', 'use the nearest dialog rather than the first global dialog');
      await click(button('确定', popup));
      assert.equal(confirmed, attempt + 1);
      await render(element(Fixture, { innerOpen: false }));
      await render(element(Fixture, { innerOpen: true }));
    }
  });
});

test('drawer selection stays inside the scroll-lock subtree on every open', async () => {
  const selected = [];
  function Fixture({ open }) {
    return element(Drawer, { title: '抽屉', open },
      element(Select, { options: [{ value: 'fixture', label: '抽屉选项' }], onChange: value => selected.push(value) }),
    );
  }
  await mount(element(Fixture, { open: true }), async (container, render) => {
    for (let attempt = 0; attempt < 2; attempt++) {
      await click(document.querySelector('[role="combobox"]'));
      const popup = document.querySelector('[data-slot="popover-content"]');
      assert.ok(popup);
      assert.equal(popup.closest('[data-slot="dialog-content"]')?.querySelector('h2')?.textContent, '抽屉');
      await click(button('抽屉选项', popup));
      assert.equal(selected.length, attempt + 1);
      await render(element(Fixture, { open: false }));
      await render(element(Fixture, { open: true }));
    }
  });
});

test('dialog content continues forwarding object refs and callback-ref cleanup', async () => {
  const objectRef = React.createRef();
  let callbackNode;
  let cleanups = 0;
  const callbackRef = node => {
    callbackNode = node;
    return () => { callbackNode = null; cleanups++; };
  };
  const fixture = (open, ref) => element(Dialog, { open }, element(DialogContent, { ref }, element(DialogTitle, null, '引用测试')));
  await mount(fixture(true, objectRef), async (container, render) => {
    assert.equal(objectRef.current, document.querySelector('[data-slot="dialog-content"]'));
    await render(fixture(false, objectRef));
    assert.equal(objectRef.current, null);
    await render(fixture(true, callbackRef));
    assert.equal(callbackNode, document.querySelector('[data-slot="dialog-content"]'));
    await render(fixture(false, callbackRef));
    assert.equal(callbackNode, null);
    assert.equal(cleanups, 1);
  });
});

function fill(target, value) {
  assert.ok(target);
  Object.getOwnPropertyDescriptor(target.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype, 'value').set.call(target, value);
  target.dispatchEvent(new Event('input', { bubbles: true }));
}

function pageLoader(permissions = ['*:*:*']) {
  const pageLoad = createSourceLoader({
    '@/context/AuthContext': { useAuth: () => ({ user: { permissions } }) },
  });
  const client = pageLoad('api/client.ts');
  client.setCsrfToken('fixture-csrf');
  return { pageLoad, client };
}

test('the real source release page creates, publishes, edits and withdraws without reloading', async () => {
  const { pageLoad, client } = pageLoader();
  const Page = pageLoad('app/dashboard/qt/SourceReleasesTab.tsx').default;
  const requests = [];
  const plugin = { id: 'quietmusic.wyy', platform: 'wyy', name: '网易云音乐', versionName: '2.0.0', versionCode: 2026122801,
    permissions: ['network', 'account'], systems: [1101, 1103], sha256: 'a'.repeat(64), notes: ['线路升级'], size: 1024, apiVersion: 2 };
  let release;
  client.default.defaults.adapter = async config => {
    requests.push([config.method, config.url]);
    let data;
    if (config.url.includes('/dict/')) data = [];
    else if (config.url.endsWith('/updates')) data = { records: [], total: 0 };
    else if (config.url.endsWith('/source-releases/catalog')) {
      assert.equal(config.params.tag, 'plugins-2026122801');
      data = [plugin];
    }
    else if (config.url.endsWith('/source-releases') && config.method === 'get') data = { records: release ? [{ ...release }] : [], total: release ? 1 : 0 };
    else if (config.url.endsWith('/source-releases') && config.method === 'post') {
      const draft = JSON.parse(config.data);
      assert.equal(draft.pluginId, plugin.id);
      assert.equal(draft.sha256, plugin.sha256);
      assert.equal(draft.catalogTag, 'plugins-2026122801');
      assert.deepEqual(draft.platforms, plugin.systems);
      assert.equal(draft.url, undefined);
      release = { ...draft, plugin, id: '71', sourceVersionCode: plugin.versionCode, sourceVersionName: plugin.versionName, published: false };
      data = { ...release };
    } else if (config.url.endsWith('/source-releases/71/publish')) {
      release.published = true;
    } else if (config.url.endsWith('/source-releases/71/unpublish')) {
      release.published = false;
    } else if (config.url.endsWith('/source-releases/71') && config.method === 'put') {
      const patch = JSON.parse(config.data);
      assert.deepEqual(Object.keys(patch).sort(), ['appVersionCodes', 'channel', 'notes', 'platforms']);
      Object.assign(release, patch);
    } else throw new Error(`Unexpected source release request ${config.method} ${config.url}`);
    return { config, status: 200, statusText: 'OK', headers: {}, data: { code: 200, data, msg: 'OK' } };
  };
  await mount(element(Page), async container => {
    await click(button('导入插件'));
    await React.act(async () => fill(document.querySelector('input[placeholder="plugins-YYYYMMDDNN"]'), 'plugins-2026122801'));
    await click(button('读取目录'));
    await click(button('网易云音乐 · 2.0.0'));
    await React.act(async () => fill(document.querySelector('textarea'), '本地回归音源'));
    await click(button('确定'));
    assert.match(container.querySelector('tbody').textContent, /本地回归音源/);
    await click(button('发布'));
    let popup = document.querySelector('[data-slot="popover-content"]');
    assert.ok(popup, 'a newly created release must expose its publish confirmation');
    await click(button('取消', popup));
    assert.equal(requests.some(([, url]) => url.endsWith('/publish')), false);
    await click(button('发布'));
    popup = document.querySelector('[data-slot="popover-content"]');
    await click(button('确定', popup));
    assert.equal(requests.filter(([, url]) => url.endsWith('/publish')).length, 1);
    assert.match(container.querySelector('tbody').textContent, /已发布/);
    assert.equal(button('编辑'), undefined);
    await click(button('撤回'));
    popup = document.querySelector('[data-slot="popover-content"]');
    await click(button('确定', popup));
    assert.equal(requests.filter(([, url]) => url.endsWith('/unpublish')).length, 1);
    assert.match(container.querySelector('tbody').textContent, /未发布/);
    await click(button('编辑'));
    await React.act(async () => fill(document.querySelector('textarea'), '已编辑的回归音源'));
    await click(button('确定'));
    assert.match(container.querySelector('tbody').textContent, /已编辑的回归音源/);
  });
});

function pluginEntry(platform, name, systems, hash) {
  return { id: 'quietmusic.' + platform, platform, name, versionName: '2.0.0', versionCode: 2026123002,
    permissions: ['network'], systems, sha256: hash.repeat(64), notes: [], size: 9000, apiVersion: 2, seal: 'QTENC1' };
}

function reply(config, data, error) {
  return { config, status: 200, statusText: 'OK', headers: {},
    data: { code: error ? 300 : 200, data, msg: error || 'OK' } };
}

test('catalog multi-select scopes each import, clears stale choices and only retries failed entries', async () => {
  const { pageLoad, client } = pageLoader();
  const Page = pageLoad('app/dashboard/qt/SourceReleasesTab.tsx').default;
  const plugins = [
    { ...pluginEntry('wyy', '网易云音乐', [1103], 'a'), grantVersion: 1 },
    pluginEntry('qq', 'QQ音乐', [1101, 1102], 'b'),
  ];
  const drafts = [];
  let finishFirst;
  client.default.defaults.adapter = async config => {
    if (config.url.includes('/dict/')) return reply(config, []);
    if (config.url.endsWith('/catalog')) return reply(config, plugins);
    if (config.url.endsWith('/source-releases') && config.method === 'post') {
      drafts.push(JSON.parse(config.data));
      if (drafts.length === 1) await new Promise(resolve => { finishFirst = resolve; });
      return reply(config, null, drafts.length === 2 ? '目录暂时不可用' : undefined);
    }
    return reply(config, { records: [], total: 0 });
  };
  await mount(element(Page), async () => {
    await click(button('导入插件'));
    const tag = document.querySelector('input[aria-label="发行标签"]');
    await React.act(async () => fill(tag, 'plugins-2026123001'));
    await click(button('读取目录'));
    await click(button('全选插件'));
    assert.ok(button('导入 2 个插件'));
    const removeSystem = label => [...document.querySelectorAll('button[aria-label="移除"]')]
      .find(item => item.parentElement.textContent.trim() === label);
    await click(removeSystem('iOS'));
    await click(button('网易云音乐 · 2.0.0'));
    assert.equal(removeSystem('Windows'), undefined);
    await click(button('网易云音乐 · 2.0.0'));
    assert.ok(removeSystem('Windows'), 'preserve deliberate platform choices on reselection');
    assert.equal(removeSystem('iOS'), undefined);
    await click(removeSystem('Windows'));
    assert.ok(button('导入 2 个插件').disabled);
    assert.match(document.body.textContent, /请为 网易云音乐 选择支持的系统/);
    await click(button('取消全选'));
    assert.ok(button('确定').disabled);
    await click(button('QQ音乐 · 2.0.0'));
    await React.act(async () => fill(tag, 'plugins-2026123002'));
    assert.ok(button('确定').disabled);
    assert.equal(button('QQ音乐 · 2.0.0'), undefined);
    await click(button('读取目录'));
    await click(button('网易云音乐 · 2.0.0'));
    await click(button('QQ音乐 · 2.0.0'));
    assert.equal(document.querySelectorAll('details').length, 2);
    assert.match(document.body.textContent, /自动授权插件发布后/);
    assert.match(document.body.textContent, /单独交付解锁码/);
    await React.act(async () => fill(document.querySelector('textarea'), '本轮更新'));
    await click(button('导入 2 个插件'));
    assert.equal(drafts.length, 1, 'serialize independent transactions');
    assert.ok(button('取消').disabled);
    assert.ok(button('QQ音乐 · 2.0.0').disabled);
    assert.match(document.body.textContent, /正在处理 1\/2/);
    await React.act(async () => finishFirst());
    assert.equal(drafts.length, 2);
    for (const [i, plugin] of plugins.entries()) {
      assert.deepEqual(drafts[i], {
        catalogTag: 'plugins-2026123002', pluginId: plugin.id, sha256: plugin.sha256,
        platforms: plugin.systems, channel: 'stable', notes: '本轮更新',
        appVersionCodes: Object.fromEntries(plugin.systems.map(system => [system, []])),
      });
    }
    assert.ok(button('网易云音乐 · 2.0.0').disabled);
    assert.equal(button('QQ音乐 · 2.0.0').getAttribute('aria-pressed'), 'true');
    assert.match(document.body.textContent, /目录暂时不可用/);
    await click(button('确定'));
    assert.equal(drafts.length, 3);
    assert.deepEqual(drafts[2], drafts[1]);
    assert.equal(document.querySelector('input[aria-label="发行标签"]'), null);
  });
});

test('the same selection supports draft and published actions, with revoked rows protected and retry limited to failures', async () => {
  const { pageLoad, client } = pageLoader();
  const Page = pageLoad('app/dashboard/qt/SourceReleasesTab.tsx').default;
  const records = ['wyy', 'qq', 'kg', 'kw'].map((platform, i) => {
    const plugin = pluginEntry(platform, platform, [1103], 'a');
    return { id: String(i + 1), pluginId: plugin.id, plugin, sourceVersionName: plugin.versionName,
      platforms: plugin.systems, channel: 'stable', published: i >= 2, bad: i === 3 };
  });
  const writes = [];
  client.default.defaults.adapter = async config => {
    if (config.url.includes('/dict/')) return reply(config, []);
    if (config.method === 'get') return reply(config, { records: structuredClone(records), total: records.length });
    const [, id, action] = config.url.match(/\/source-releases\/(\d+)(?:\/(publish|unpublish|bad))?$/);
    const row = records.find(item => item.id === id);
    writes.push([action || config.method, id]);
    if (writes.length === 2) return reply(config, null, '暂时无法发布');
    if (action === 'bad') {
      assert.equal(config.params?.rollbackTo, undefined);
      row.bad = true;
    } else if (config.method === 'delete') records.splice(records.indexOf(row), 1);
    else row.published = action === 'publish';
    return reply(config, null);
  };
  await mount(element(Page), async container => {
    const all = () => container.querySelector('[aria-label="全选本页可操作插件"]');
    const pick = name => container.querySelector('[aria-label^="选择 ' + name + ' "]');
    assert.ok(pick('kw').disabled);
    await click(pick('kg'));
    assert.equal(all().getAttribute('aria-checked'), 'mixed');
    assert.ok(button('批量删除').disabled);
    assert.ok(button('批量发布').disabled);
    await click(all());
    assert.equal(all().getAttribute('aria-checked'), 'true');
    await click(button('批量删除'));
    assert.match(document.body.textContent, /将处理 2 项，跳过 1 项/);
    await click(button('取消'));
    assert.deepEqual(writes, []);
    await click(button('批量发布'));
    await click(button('确认发布'));
    assert.deepEqual(writes, [['publish', '1'], ['publish', '2']]);
    assert.match(document.body.textContent, /暂时无法发布/);
    assert.equal(pick('wyy').getAttribute('aria-checked'), 'false');
    assert.equal(pick('qq').getAttribute('aria-checked'), 'true');
    await click(button('重试未完成项'));
    assert.deepEqual(writes.slice(2), [['publish', '2']]);
    assert.equal(all().getAttribute('aria-checked'), 'false');
    await click(pick('kg'));
    await click(button('批量撤销版本'));
    await click(button('确认撤销版本'));
    assert.ok(pick('kg').disabled);
    await click(all());
    await click(button('批量撤回'));
    await click(button('确认撤回'));
    await click(all());
    assert.ok(button('批量撤销版本').disabled);
    assert.ok(button('批量撤回').disabled);
    await click(button('批量删除'));
    await click(button('确认删除'));
    assert.deepEqual(writes.slice(3), [['bad', '3'], ['unpublish', '1'], ['unpublish', '2'], ['delete', '1'], ['delete', '2']]);
    assert.deepEqual(records.map(row => row.id), ['3', '4']);
    assert.ok(all().disabled);
  });
});

test('read-only plugin admins have no selectable releases or multi-import control', async () => {
  const { pageLoad, client } = pageLoader([]);
  const Page = pageLoad('app/dashboard/qt/SourceReleasesTab.tsx').default;
  client.default.defaults.adapter = async config => reply(config, config.url.includes('/dict/') ? [] : { records: [], total: 0 });
  await mount(element(Page), async container => {
    assert.equal(button('导入插件'), undefined);
    assert.equal(container.querySelector('[aria-label="全选本页可操作插件"]'), null);
  });
});

test('a failed CNB lookup can be replaced by a verified local file without retaining the tag or bytes after close', async () => {
  const { pageLoad, client } = pageLoader();
  const Page = pageLoad('app/dashboard/qt/SourceReleasesTab.tsx').default;
  const plugin = { id: 'quietmusic.wyy', platform: 'wyy', name: '网易云音乐', versionName: '2.0.0', versionCode: 2026122801,
    permissions: ['network'], systems: [1101, 1103], sha256: 'b'.repeat(64), notes: [], size: 9, apiVersion: 2 };
  let draft;
  let previews = 0;
  client.default.defaults.adapter = async config => {
    let data = { records: [], total: 0 };
    let code = 200;
    if (config.url.includes('/dict/')) data = [];
    if (config.url.endsWith('/catalog')) code = 300;
    if (config.url.endsWith('/catalog/local')) {
      assert.deepEqual(JSON.parse(config.data), { localFile: 'Y2hlY2s=' });
      previews++;
      data = plugin;
    }
    if (config.url.endsWith('/source-releases') && config.method === 'post') draft = JSON.parse(config.data);
    return { config, status: 200, statusText: 'OK', headers: {}, data: { code, data, msg: code === 300 ? 'CNB 发行站请求超时' : 'OK' } };
  };
  await mount(element(Page), async () => {
    await click(button('导入插件'));
    await React.act(async () => fill(document.querySelector('input[placeholder="plugins-YYYYMMDDNN"]'), 'plugins-2026122801'));
    await click(button('读取目录'));
    assert.match(document.body.textContent, /CNB 发行站请求超时/);
    assert.ok(document.querySelector('a[href$="/tag/plugins-2026122801"]'));
    const picker = document.querySelector('input[accept=".qtplugin"]');
    const file = new Blob(['check']);
    Object.defineProperty(file, 'name', { value: 'quietmusic.wyy.qtplugin' });
    Object.defineProperty(picker, 'files', { value: [file] });
    await React.act(async () => picker.dispatchEvent(new Event('change', { bubbles: true })));
    assert.equal(previews, 1);
    assert.ok(button('网易云音乐 · 2.0.0'));
    await click(button('确定'));
    assert.equal(draft.localFile, 'Y2hlY2s=');
    assert.equal(draft.catalogTag, undefined);
    assert.equal(draft.url, undefined);
    assert.equal(draft.sha256, plugin.sha256);
    assert.deepEqual(draft.platforms, plugin.systems);
    await click(button('导入插件'));
    assert.equal(button('网易云音乐 · 2.0.0'), undefined);
    assert.ok(button('确定').disabled);
    await click(button('取消'));
  });
});

test('the real system configuration page can confirm deletion directly after creation', async () => {
  const { pageLoad, client } = pageLoader();
  const Page = pageLoad('app/dashboard/system/config/page.tsx').default;
  let record;
  let deletions = 0;
  client.default.defaults.adapter = async config => {
    let data;
    if (config.url.includes('/dict/')) data = [];
    else if (config.url.endsWith('/config/page')) data = { records: record ? [{ ...record }] : [], current: 1, size: 10, total: record ? 1 : 0 };
    else if (config.url.endsWith('/config') && config.method === 'post') record = { ...JSON.parse(config.data), id: 81 };
    else if (config.url.endsWith('/config/81') && config.method === 'delete') { record = undefined; deletions++; }
    else throw new Error(`Unexpected config request ${config.method} ${config.url}`);
    return { config, status: 200, statusText: 'OK', headers: {}, data: { code: 200, data, msg: 'OK' } };
  };
  await mount(element(Page), async container => {
    await click(button('新建配置'));
    await React.act(async () => {
      fill(document.querySelector('input[id$="_configName"]'), '交互回归');
      fill(document.querySelector('input[id$="_configKey"]'), 'fixture.popover');
      fill(document.querySelector('textarea[id$="_configValue"]'), 'fixture');
    });
    await click(button('确定'));
    assert.match(container.querySelector('tbody').textContent, /fixture.popover/);
    await click(button('删除'));
    const popup = document.querySelector('[data-slot="popover-content"]');
    assert.ok(popup);
    await click(button('确定', popup));
    assert.equal(deletions, 1);
    assert.equal(container.querySelector('tbody'), null);
  });
});
