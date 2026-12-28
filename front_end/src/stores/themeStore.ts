import { ref } from "vue";

export type ThemeMode = "light" | "dark";

const THEME_STORAGE_KEY = "theme_mode";

export function getInitialTheme(): ThemeMode {
  try {
    const saved = uni.getStorageSync(THEME_STORAGE_KEY);
    if (saved === "light" || saved === "dark") {
      return saved;
    }
  } catch {
    // Ignore storage errors
  }
  return "light";
}

const themeMode = ref<ThemeMode>(getInitialTheme());

const PAGE_SELECTORS =
  "uni-page-body, page, .home-page, .login-page, .auth-page, .stats-page, .category-page, .search-page, .profile-page, .import-export-page, .page";

let statusBarTimers: Array<ReturnType<typeof setTimeout>> = [];
let lastStatusBarMode: ThemeMode | null = null;

function clearStatusBarTimers() {
  for (const timer of statusBarTimers) {
    clearTimeout(timer);
  }
  statusBarTimers = [];
}

export function syncStatusBarStyle(
  mode: ThemeMode = themeMode.value,
  force = false,
) {
  if (!force && lastStatusBarMode === mode) {
    return;
  }
  lastStatusBarMode = mode;

  const isDark = mode === "dark";
  const statusStyle = isDark ? "light" : "dark"; // 5+App: light为白字(深色背景)，dark为黑字(浅色背景)
  const frontColor = isDark ? "#ffffff" : "#000000";
  const navBgColor = isDark ? "#1c1c1e" : "#ffffff";

  const execute = () => {
    // #ifdef APP-PLUS
    try {
      // @ts-ignore
      if (typeof plus !== "undefined") {
        if (plus.navigator) {
          // @ts-ignore
          plus.navigator.setStatusBarStyle(statusStyle);
        }

        // @ts-ignore
        if (plus.os && plus.os.name === "Android" && plus.android) {
          // @ts-ignore
          const Color = plus.android.importClass("android.graphics.Color") as any;
          // @ts-ignore
          const windowAndroid = plus.android.runtimeMainActivity().getWindow();
          const bottomBgColor = isDark ? "#000000" : "#f2f2f7";
          windowAndroid.setNavigationBarColor(Color.parseColor(bottomBgColor));

          const decorView = windowAndroid.getDecorView();
          let flags = decorView.getSystemUiVisibility();
          // SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR = 16 (Android 8.0+)
          if (!isDark) {
            flags |= 16;
          } else {
            flags &= ~16;
          }
          decorView.setSystemUiVisibility(flags);
        }
      }
    } catch {
      // Ignore native error
    }
    // #endif

    try {
      if (
        typeof uni !== "undefined" &&
        typeof uni.setNavigationBarColor === "function"
      ) {
        uni.setNavigationBarColor({
          frontColor,
          backgroundColor: navBgColor,
        });
      }
    } catch {
      // Ignore
    }
  };

  clearStatusBarTimers();
  execute();
  // 防抖后的二次/三次确认，防止原生转场动画结束覆盖状态栏，且不会因高频 DOM 变更堆积定时器
  statusBarTimers.push(setTimeout(execute, 80), setTimeout(execute, 260));
}

export function applyThemeToDom(
  mode: ThemeMode = themeMode.value,
  forceStatusBar = false,
) {
  syncStatusBarStyle(mode, forceStatusBar);

  if (typeof document !== "undefined") {
    const root = document.documentElement;
    if (root.getAttribute("data-theme") !== mode) {
      root.setAttribute("data-theme", mode);
      root.classList.remove("theme-light", "theme-dark");
      root.classList.add(`theme-${mode}`);
      root.style.colorScheme = mode;
    }

    if (document.body && document.body.getAttribute("data-theme") !== mode) {
      document.body.classList.remove("theme-light", "theme-dark");
      document.body.classList.add(`theme-${mode}`);
      document.body.setAttribute("data-theme", mode);
    }

    const appEl = document.querySelector("uni-app");
    if (appEl && appEl.getAttribute("data-theme") !== mode) {
      appEl.setAttribute("data-theme", mode);
      appEl.classList.remove("theme-light", "theme-dark");
      appEl.classList.add(`theme-${mode}`);
    }

    const pages = document.querySelectorAll(PAGE_SELECTORS);
    pages.forEach((p) => {
      if (p.getAttribute("data-theme") !== mode) {
        p.setAttribute("data-theme", mode);
      }
      if (!p.classList.contains(`theme-${mode}`)) {
        p.classList.remove("theme-light", "theme-dark");
        p.classList.add(`theme-${mode}`);
      }
    });
  }
}

// 启动时一次性应用主题（已移除全局 document.body MutationObserver，消除滚动/渲染期高频原生桥接风暴）
applyThemeToDom(themeMode.value, true);

try {
  uni.$on("theme-change", (newMode: ThemeMode) => {
    if (
      newMode &&
      (newMode === "light" || newMode === "dark") &&
      themeMode.value !== newMode
    ) {
      themeMode.value = newMode;
      applyThemeToDom(newMode, true);
    }
  });
} catch {
  // Ignore in environments without uni.$on
}

export function setTheme(mode: ThemeMode) {
  themeMode.value = mode;
  try {
    uni.setStorageSync(THEME_STORAGE_KEY, mode);
  } catch {
    // Ignore storage errors
  }
  applyThemeToDom(mode, true);
  try {
    uni.$emit("theme-change", mode);
  } catch {
    // Ignore
  }
}

export function toggleTheme(): ThemeMode {
  const next = themeMode.value === "light" ? "dark" : "light";
  setTheme(next);
  return next;
}

export function syncThemeFromStorage(): ThemeMode {
  const mode = getInitialTheme();
  const changed = themeMode.value !== mode;
  if (changed) {
    themeMode.value = mode;
  }
  applyThemeToDom(mode, true);
  return mode;
}

export function useTheme() {
  return {
    themeMode,
    setTheme,
    toggleTheme,
    syncThemeFromStorage,
    syncStatusBarStyle,
    isDark: () => themeMode.value === "dark",
  };
}
