const paths: Record<string, string> = {
  plus: 'M12 5v14M5 12h14',
  settings: 'M4 7h16M4 17h16M9 4v6M15 14v6',
  trash: 'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7',
  row: 'M4 4h16v16H4zM4 12h16M9 9h6M12 6v6',
  col: 'M4 4h16v16H4zM12 4v16M9 9v6M6 12h6',
  undo: 'M3 10h10a7 7 0 0 1 7 7M3 10l5-5M3 10l5 5',
  redo: 'M21 10H11a7 7 0 0 0-7 7M21 10l-5-5M21 10l-5 5',
  download: 'M12 3v12M7 10l5 5 5-5M4 16v5h16v-5',
  image: 'M4 3h16v18H4zM4 16l5-5 4 4 3-3 4 4M15 7h.01',
  copy: 'M8 8h13v13H8zM16 8V3H3v13h5',
  left: 'M15 5l-7 7 7 7',
  right: 'M9 5l7 7-7 7',
  close: 'M6 6l12 12M18 6L6 18',
  grid: 'M4 4h16v16H4zM4 12h16M12 4v16',
  exclude: 'M5 5h14v14H5zM8 8l8 8M16 8l-8 8',
  crop: 'M6 3v15h15M3 6h15v15',
};
export function icon(name: string): string {
  return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${paths[name] ?? paths.image}"/></svg>`;
}
export function element<T extends HTMLElement = HTMLElement>(id: string): T {
  const result = document.getElementById(id);
  if (!result) throw new Error(`缺少界面元素：${id}`);
  return result as T;
}
export function mount(): void {
  element('app').innerHTML = `
    <header class="header">
      <a class="brand" href="./" aria-label="MathSlice 首页"><span class="brand-mark">${icon('grid')}</span><span>MathSlice<small>作业切题</small></span></a>
      <div class="header-actions"><button id="import" class="button secondary">${icon('plus')}<span>导入图片</span></button><button id="settings" class="icon-button" aria-label="设置" hidden>${icon('settings')}</button><button id="trash" class="icon-button" aria-label="回收站" hidden>${icon('trash')}</button></div>
    </header>
    <main class="workspace">
      <section class="queue-bar" id="queue-bar" hidden><div class="page-navigation"><button id="prev" class="icon-button" aria-label="上一张">${icon('left')}</button><span id="page-number"></span><button id="next" class="icon-button" aria-label="下一张">${icon('right')}</button></div><div id="thumbnails" class="thumbnails" aria-label="图片队列"></div></section>
      <section class="editor-heading" id="editor-heading" hidden><div><h1 id="image-name"></h1><span id="image-info" class="muted"></span></div><div class="image-actions"><button id="results" class="text-button" hidden>导出记录</button><button id="archive" class="icon-button" aria-label="将本页移入回收站" hidden>${icon('trash')}</button><button id="save-state" class="status text-button">正在恢复…</button></div></section>
      <section id="stage" class="stage" aria-label="图片编辑区">
        <canvas id="canvas" tabindex="0" aria-label="图片切分画布。单击忽略或恢复区域，长按导出单个题目。拖线调整，双击切线删除；方向键微调。" hidden></canvas>
        <div id="empty" class="empty"><span class="empty-icon">${icon('image')}</span><p class="eyebrow">把一页作业，变成一道道题</p><h1>切好题目，再去整理。</h1><p class="empty-description">导入扫描图片，拖动切线，排除多余区域。<br>原尺寸导出，文字清晰保留。</p><button id="empty-import" class="button primary">${icon('plus')}导入作业图片</button><p class="empty-note">JPEG / PNG / WebP · 图片仅在本机处理</p><div class="steps"><span><b>01</b> 导入</span><i></i><span><b>02</b> 切分</span><i></i><span><b>03</b> 导出</span></div></div>
        <div id="loading" class="loading" role="status" hidden><span class="spinner"></span><span id="loading-text">正在加载图片…</span></div>
      </section>
      <div id="hint" class="editor-hint">不需要识别题目，只需划好边界。</div>
    </main>
    <footer id="toolbar" class="toolbar" hidden><div class="toolbar-inner">
      <div class="tools"><button id="add-row" class="tool">${icon('row')}<span>加横线</span></button><button id="quick-crop" class="tool">${icon('crop')}<span>快速裁边</span></button><button id="add-col" class="tool">${icon('col')}<span>手动加列</span></button><button id="copy" class="tool" hidden>${icon('copy')}<span>复制上张</span></button><span class="tool-divider"></span><button id="undo" class="tool small" aria-label="撤销">${icon('undo')}<span>撤销</span></button><button id="redo" class="tool small" aria-label="重做">${icon('redo')}<span>重做</span></button><button id="delete-line" class="tool danger" disabled>${icon('trash')}<span>删切线</span></button></div>
      <div class="export-row"><span class="gesture-note">单击忽略 / 恢复 · 长按导出单题</span><button id="export-all" class="button primary" hidden>${icon('download')}<span>导出本页</span><b id="valid-count"></b></button></div>
    </div></footer>
    <input id="file-input" type="file" accept="image/jpeg,image/png,image/webp,.heic,.heif" hidden />
    <div id="toasts" class="toasts" aria-live="polite" aria-atomic="false"></div>
    <div id="dialog-root"></div>
  `;
}

export function toast(text: string, error = false): void {
  const item = document.createElement('div');
  item.className = `toast${error ? ' error' : ''}`;
  item.setAttribute('role', error ? 'alert' : 'status');
  item.textContent = text;
  element('toasts').append(item);
  window.setTimeout(() => item.remove(), error ? 9000 : 4000);
}

export function busy(text?: string): void {
  element('loading').hidden = !text;
  if (text) element('loading-text').textContent = text;
  element('stage').setAttribute('aria-busy', String(!!text));
}
