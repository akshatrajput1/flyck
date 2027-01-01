import { useSyncExternalStore } from "react";

/** True on macOS and iPadOS, where the command key is the primary shortcut modifier. */
export function isApplePlatform(): boolean {
  if (typeof navigator === "undefined") return false;
  const nav = navigator as Navigator & { userAgentData?: { platform?: string } };
  const platform = nav.userAgentData?.platform ?? nav.platform ?? "";
  return /mac|iphone|ipad|ipod/i.test(platform);
}

const subscribe = () => () => {};

/** Label for the search shortcut: "⌘K" on Apple platforms, "Ctrl K" elsewhere. */
export function useSearchShortcutLabel(): string {
  const apple = useSyncExternalStore(subscribe, isApplePlatform, () => false);
  return apple ? "⌘K" : "Ctrl K";
}

/** Label for the modifier key alone, for hints such as "Ctrl + Shift + D". */
export function useModifierLabel(): string {
  const apple = useSyncExternalStore(subscribe, isApplePlatform, () => false);
  return apple ? "⌘" : "Ctrl";
}
