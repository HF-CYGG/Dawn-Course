export type DawnPhoneView =
  | 'week'
  | 'today'
  | 'detail'
  | 'adjust'
  | 'alarm'
  | 'import'
  | 'school'
  | 'sync'
  | 'appearance'
  | 'transfer'
  | 'availability'
  | 'backup'
  | 'settings'
  | 'widget'
  | 'add'
  | 'files'
  | 'generic'
  | 'change'
  | 'notify'
  | 'receive'
  | 'profiles'
  | 'records';

export type DawnWallpaper = 'morning' | 'noon' | 'sunset' | 'night' | 'sakura' | 'forest' | 'none';
export type DawnTheme = 'light' | 'dark';

export interface DawnPhoneOptions {
  view?: DawnPhoneView;
  theme?: DawnTheme;
  wallpaper?: DawnWallpaper;
  minutes?: number;
  interactive?: boolean;
}

export interface DawnPhoneSnapshot {
  view: DawnPhoneView;
  layer: string;
  theme: DawnTheme;
  wallpaper: DawnWallpaper;
  minutes: number;
  week: number;
  labMoved: boolean;
}

export interface DawnPhoneController {
  update(patch?: DawnPhoneOptions): void;
  setLabMoved(moved: boolean): void;
  getState(): DawnPhoneSnapshot;
  destroy(): void;
}

export function mountDawnPhone(host: HTMLElement, options?: DawnPhoneOptions): DawnPhoneController;
export const DawnPhone: {
  mount: typeof mountDawnPhone;
};
