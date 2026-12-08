import { describe, expect, it } from 'vitest';
import { addLine, applyCrop, cellAt, cells, emptyEdit, equalLines, moveLine, pixelRect, removeLine, toggleCell, validateLines } from '../src/editor/geometry';
import { History } from '../src/editor/history';
import { outputName } from '../src/export/names';

describe('原图坐标和网格', () => {
  it('0 条切线生成完整区域，N 条生成 N+1 区域', () => {
    expect(equalLines(0, 2000)).toEqual([]);
    const lines = equalLines(2, 3000);
    expect(lines.map(line => line.position)).toEqual([1 / 3, 2 / 3]);
    expect(cells({ horizontal: lines, vertical: equalLines(1, 2000), excluded: [] })).toHaveLength(6);
    expect(() => equalLines(-1, 3000)).toThrow();
    expect(() => equalLines(33, 3000)).toThrow();
  });
  it('共用像素边界，非整除尺寸没有缝隙、重叠或丢失', () => {
    const edit = { horizontal: equalLines(2, 3001), vertical: equalLines(2, 2003), excluded: [] };
    const rects = cells(edit).map(cell => pixelRect(cell, 2003, 3001)!);
    expect(rects.reduce((sum, rect) => sum + rect.width * rect.height, 0)).toBe(2003 * 3001);
    expect(rects[0]!.x + rects[0]!.width).toBe(rects[1]!.x);
    expect(rects[0]!.y + rects[0]!.height).toBe(rects[3]!.y);
  });
  it('拒绝零面积、非有限坐标和越界裁切', () => {
    expect(pixelRect({ left: 0.5, right: 0.5, top: 0, bottom: 1 }, 2000, 3000)).toBeNull();
    expect(pixelRect({ left: -0.1, right: 0.5, top: 0, bottom: 1 }, 2000, 3000)).toBeNull();
    expect(pixelRect({ left: 0, right: NaN, top: 0, bottom: 1 }, 2000, 3000)).toBeNull();
    expect(pixelRect({ left: 0, right: 0.001, top: 0, bottom: 1 }, 10, 10)).toBeNull();
  });
  it('按尺寸约束最小间距，拖线保持排序且无法越过相邻线', () => {
    const edit = { ...emptyEdit(), horizontal: equalLines(2, 3000) };
    const id = edit.horizontal[0]!.id;
    for (const target of [-10, 0, 0.5, 1, 20]) {
      const moved = moveLine(edit, 'horizontal', id, target, 3000);
      expect(validateLines(moved.horizontal, 3000)).toBe(true);
      expect(moved.horizontal[0]!.position).toBeLessThan(moved.horizontal[1]!.position);
    }
    expect(validateLines([{ id: 'a', position: Infinity }], 3000)).toBe(false);
    expect(validateLines([{ id: 'a', position: 0.7 }, { id: 'b', position: 0.2 }], 3000)).toBe(false);
    expect(validateLines([{ id: 'a', position: 0.3 }, { id: 'a', position: 0.6 }], 3000)).toBe(false);
    expect(equalLines(32, 16)).toHaveLength(1);
  });
  it('边界命中确定且图片之外不会产生区域', () => {
    const edit = { ...emptyEdit(), vertical: equalLines(1, 2000) };
    expect(cellAt(edit, 0.5, 0.2)?.col).toBe(1);
    expect(cellAt(edit, 1, 1)?.col).toBe(1);
    expect(cellAt(edit, -0.1, 0.5)).toBeUndefined();
  });
});

describe('区域状态和历史', () => {
  it('添加切线时拆分区域继承排除状态，不影响其他区域', () => {
    let edit = addLine(emptyEdit(), 'horizontal', 3000);
    edit = toggleCell(edit, cells(edit)[0]!.key);
    const split = addLine(edit, 'vertical', 2000);
    expect(cells(split).map(cell => cell.excluded)).toEqual([true, true, false, false]);
    const moved = moveLine(split, 'horizontal', split.horizontal[0]!.id, 0.6, 3000);
    expect(cells(moved).map(cell => cell.excluded)).toEqual([true, true, false, false]);
  });
  it('合并混合区域保留有效；全无效区域合并仍为无效', () => {
    let edit = addLine(emptyEdit(), 'horizontal', 3000);
    const id = edit.horizontal[0]!.id;
    edit = toggleCell(edit, cells(edit)[0]!.key);
    expect(cells(removeLine(edit, 'horizontal', id))[0]!.excluded).toBe(false);
    edit = toggleCell(edit, cells(edit)[1]!.key);
    expect(cells(removeLine(edit, 'horizontal', id))[0]!.excluded).toBe(true);
  });
  it('添加在最大空隙中，保留原切线位置', () => {
    const edit = { ...emptyEdit(), vertical: [{ id: 'a', position: 0.2 }] };
    expect(addLine(edit, 'vertical', 2000).vertical.map(line => line.position)).toEqual([0.2, 0.6]);
  });
  it('撤销、重做和新分支正确，历史不引用可变对象', () => {
    const history = new History(emptyEdit(), 2);
    const one = addLine(emptyEdit(), 'horizontal', 3000);
    history.commit(one);
    const two = addLine(one, 'vertical', 2000);
    history.commit(two);
    expect(history.undo()).toEqual(one);
    expect(history.redo()).toEqual(two);
    history.undo();
    history.commit(emptyEdit());
    expect(history.canRedo).toBe(false);
    expect(history.undo()).toEqual(one);
  });
});

describe('输出文件名', () => {
  it('保留来源和区域，过滤路径，时间相同时仍唯一', () => {
    const a = outputName('../作业:1.jpg', 2, 0, 1, 0, 'aaaaaaaaaaaa');
    const b = outputName('../作业:1.jpg', 2, 0, 1, 0, 'bbbbbbbbbbbb');
    expect(a).toContain('作业_1_p2_r1c2_');
    expect(a).not.toMatch(/[<>:"/\\|?*\u0000-\u001f]/);
    expect(a).not.toBe(b);
    expect(a).toMatch(/\.png$/);
  });
});

describe('非破坏性快速裁边', () => {
  it('裁边后在保留区域增加横线，导出仍对应原图像素', () => {
    const cropped = applyCrop(emptyEdit(), { left: 0.1, right: 0.9, top: 0.1, bottom: 0.9 }, 1200, 1800);
    const split = addLine(cropped, 'horizontal', 1800);
    expect(split.horizontal[0]!.position).toBe(0.5);
    expect(pixelRect(cells(split)[0]!, 1200, 1800)).toEqual({ x: 120, y: 180, width: 960, height: 720 });
    const dragged = moveLine(split, 'horizontal', split.horizontal[0]!.id, -10, 1800);
    expect(dragged.horizontal[0]!.position).toBeGreaterThan(0.1);
  });
  it('裁边移除范围外的横线，忽略状态按重叠区域继承', () => {
    let edit = { ...emptyEdit(), horizontal: [{ id: 'a', position: 0.1 }, { id: 'b', position: 0.5 }, { id: 'c', position: 0.9 }] };
    edit = toggleCell(edit, cells(edit)[1]!.key);
    const cropped = applyCrop(edit, { left: 0, right: 1, top: 0.2, bottom: 0.8 }, 1200, 1800);
    expect(cropped.horizontal.map(line => line.id)).toEqual(['b']);
    expect(cells(cropped).map(cell => cell.excluded)).toEqual([true, false]);
  });
  it('裁边可完整撤销，拒绝无效和极小裁切', () => {
    const history = new History(emptyEdit());
    history.commit(applyCrop(emptyEdit(), { left: 0.1, right: 0.9, top: 0.1, bottom: 0.9 }, 1200, 1800));
    expect(history.undo()).toEqual(emptyEdit());
    expect(history.redo()?.crop?.left).toBe(0.1);
    expect(() => applyCrop(emptyEdit(), { left: 0, right: 0.001, top: 0, bottom: 1 }, 1200, 1800)).toThrow();
  });
});
