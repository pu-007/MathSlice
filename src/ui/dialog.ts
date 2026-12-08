import { element, icon } from './shell';

let closeDialog: (() => void) | undefined;
export function dialog(title: string, html: string): HTMLElement {
  closeDialog?.();
  const root = element('dialog-root');
  root.innerHTML = `<div class="dialog-backdrop"><section class="dialog" role="dialog" aria-modal="true" aria-labelledby="dialog-title" tabindex="-1"><div class="dialog-heading"><h2 id="dialog-title"></h2><button id="dialog-close" class="icon-button" aria-label="关闭">${icon('close')}</button></div><div id="dialog-content"></div></section></div>`;
  element('dialog-title').textContent = title;
  const content = element('dialog-content');
  content.innerHTML = html;
  const previous = document.activeElement;
  const close = (): void => { root.replaceChildren(); document.removeEventListener('keydown', keyboard); closeDialog = undefined; if (previous instanceof HTMLElement && previous.isConnected) previous.focus(); };
  const keyboard = (event: KeyboardEvent): void => {
    if (event.key === 'Escape') close();
    if (event.key !== 'Tab') return;
    const focusable = [...root.querySelectorAll<HTMLElement>('button:not(:disabled),input:not(:disabled),a[href],[tabindex="0"]')];
    const first = focusable[0], last = focusable.at(-1);
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
  };
  element('dialog-close').addEventListener('click', close);
  root.firstElementChild!.addEventListener('click', event => { if (event.target === root.firstElementChild) close(); });
  document.addEventListener('keydown', keyboard);
  closeDialog = close;
  element('dialog-close').focus();
  return content;
}
export function closeModal(): void { closeDialog?.(); }
