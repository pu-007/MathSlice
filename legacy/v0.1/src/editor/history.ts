import { cloneEdit } from '../model';
import type { EditState } from '../model';

export class History {
  private states: EditState[];
  private index = 0;
  constructor(initial: EditState, private limit = 50) { this.states = [cloneEdit(initial)]; }
  get canUndo(): boolean { return this.index > 0; }
  get canRedo(): boolean { return this.index < this.states.length - 1; }
  commit(edit: EditState): boolean {
    if (JSON.stringify(this.states[this.index]) === JSON.stringify(edit)) return false;
    this.states = this.states.slice(0, this.index + 1);
    this.states.push(cloneEdit(edit));
    if (this.states.length > this.limit + 1) this.states.shift();
    this.index = this.states.length - 1;
    return true;
  }
  undo(): EditState | undefined { return this.canUndo ? cloneEdit(this.states[--this.index]!) : undefined; }
  redo(): EditState | undefined { return this.canRedo ? cloneEdit(this.states[++this.index]!) : undefined; }
}
