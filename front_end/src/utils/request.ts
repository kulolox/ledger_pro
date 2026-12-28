/**
 * API请求封装
 * 基于uni.request实现，统一收口 Token 注入、401 无感刷新、静默后台请求与错误拦截
 */

// 扩展Error类型
declare global {
  interface Error {
    code?: number;
    statusCode?: number;
  }
}

// 请求配置接口
interface RequestConfig {
  url: string;
  method?:
    | "GET"
    | "POST"
    | "PUT"
    | "DELETE"
    | "PATCH"
    | "OPTIONS"
    | "HEAD"
    | "TRACE"
    | "CONNECT";
  data?: Record<string, any>;
  header?: Record<string, string>;
  timeout?: number;
  showLoading?: boolean;
  loadingText?: string;
  /** 静默模式：不弹 Toast、不跳登录、直接透出错误，供离线同步与后台轮询复用 */
  silent?: boolean;
  /** 仅抑制全局错误 Toast，保留 401 刷新/跳转行为 */
  suppressErrorToast?: boolean;
  /** 是否在 GET 请求中追加 _t 时间戳禁用缓存（默认关闭以支持 ETag / 304） */
  cacheBust?: boolean;
  /** 返回原始响应对象 { statusCode, data, header }（用于 304/ETag 等协议处理） */
  returnFullResponse?: boolean;
  _retry?: boolean;
}

// 响应数据接口
interface ResponseData<T = any> {
  code: number;
  data: T;
  message: string;
}

type RequestInterceptor = (
  config: RequestConfig,
) => RequestConfig | Promise<RequestConfig>;

type ResponseInterceptor = (response: any) => any;
type ErrorInterceptor = (error: any) => any;

class InterceptorManager<T> {
  private interceptors: Array<T> = [];

  use(interceptor: T): void {
    this.interceptors.push(interceptor);
  }

  eject(interceptor: T): void {
    const index = this.interceptors.indexOf(interceptor);
    if (index !== -1) {
      this.interceptors.splice(index, 1);
    }
  }

  getInterceptors(): Array<T> {
    return this.interceptors;
  }
}

// Token刷新锁，防止并发401重复刷新
let refreshPromise: Promise<boolean> | null = null;

export const tryRefreshToken = async (): Promise<boolean> => {
  if (refreshPromise) return refreshPromise;

  const refreshToken = uni.getStorageSync("refreshToken");
  if (!refreshToken) return false;

  const current = (async () => {
    try {
      const baseURL = getEnv("VITE_API_BASE_URL");
      const res = await new Promise<any>((resolve, reject) => {
        uni.request({
          url: baseURL + "/api/v1/auth/refresh",
          method: "POST",
          data: { refresh_token: refreshToken },
          success: resolve,
          fail: reject,
        });
      });

      if (
        res.statusCode >= 200 &&
        res.statusCode < 300 &&
        (res.data.code === 0 || res.data.code === 200)
      ) {
        uni.setStorageSync("token", res.data.data.token);
        uni.setStorageSync("refreshToken", res.data.data.refreshToken);
        return true;
      }
      return false;
    } catch {
      return false;
    }
  })().finally(() => {
    if (refreshPromise === current) {
      refreshPromise = null;
    }
  });

  refreshPromise = current;
  return current;
};

const getEnv = (key: string): string => {
  // @ts-ignore
  return import.meta.env?.[key] || "";
};

const AUTH_NO_REFRESH_PATHS = [
  "/api/v1/auth/login",
  "/api/v1/auth/register",
  "/api/v1/auth/reset-password",
  "/api/v1/auth/refresh",
];

function isAuthCredentialEndpoint(url: string): boolean {
  return AUTH_NO_REFRESH_PATHS.some((p) => url.includes(p));
}

class Request {
  private baseURL: string;
  private timeout: number;
  private requestInterceptors: InterceptorManager<RequestInterceptor>;
  private responseInterceptors: InterceptorManager<ResponseInterceptor>;
  private errorInterceptors: InterceptorManager<ErrorInterceptor>;

  constructor(config: { baseURL?: string; timeout?: number } = {}) {
    this.baseURL = config.baseURL || "";
    this.timeout = config.timeout || 30000;
    this.requestInterceptors = new InterceptorManager();
    this.responseInterceptors = new InterceptorManager();
    this.errorInterceptors = new InterceptorManager();

    this.requestInterceptors.use((reqConfig) => {
      const token = uni.getStorageSync("token");
      if (token) {
        reqConfig.header = {
          ...reqConfig.header,
          Authorization: `Bearer ${token}`,
        };
      }

      if (reqConfig.method === "GET" && reqConfig.cacheBust === true) {
        reqConfig.data = {
          ...reqConfig.data,
          _t: Date.now(),
        };
      }

      return reqConfig;
    });

    this.responseInterceptors.use((response) => {
      const { statusCode, data } = response;

      if (statusCode >= 200 && statusCode < 300) {
        if (data?.code === 0 || data?.code === 200) {
          return data.data ?? data;
        }
        const error = new Error(data?.message || "请求失败") as Error & {
          code: number;
        };
        error.name = "BusinessError";
        error.code = data?.code;
        throw error;
      }

      const error = new Error(`HTTP错误: ${statusCode}`) as Error & {
        statusCode: number;
      };
      error.name = "HttpError";
      error.statusCode = statusCode;
      throw error;
    });

    this.errorInterceptors.use((error) => {
      console.error("请求错误:", error);

      if (error.name === "BusinessError") {
        if (!error._suppressToast) {
          uni.showToast({
            title: error.message || "操作失败",
            icon: "none",
            duration: 2000,
          });
        }
        if (error.code === 401 && !error._skipAuthRedirect) {
          uni.removeStorageSync("token");
          uni.removeStorageSync("refreshToken");
          uni.reLaunch({
            url: "/pages/login/index",
          });
        }
      } else if (error.name === "HttpError") {
        if (error.statusCode === 401 && !error._skipAuthRedirect) {
          uni.removeStorageSync("token");
          uni.removeStorageSync("refreshToken");
          uni.reLaunch({
            url: "/pages/login/index",
          });
        } else if (!error._suppressToast) {
          uni.showToast({
            title: `网络错误: ${error.statusCode}`,
            icon: "none",
            duration: 2000,
          });
        }
      } else if (!error._suppressToast) {
        uni.showToast({
          title: error.message || "网络请求失败",
          icon: "none",
          duration: 2000,
        });
      }

      return error;
    });
  }

  setBaseURL(baseURL: string): void {
    this.baseURL = baseURL;
  }

  setTimeout(timeout: number): void {
    this.timeout = timeout;
  }

  addRequestInterceptor(interceptor: RequestInterceptor): void {
    this.requestInterceptors.use(interceptor);
  }

  addResponseInterceptor(interceptor: ResponseInterceptor): void {
    this.responseInterceptors.use(interceptor);
  }

  addErrorInterceptor(interceptor: ErrorInterceptor): void {
    this.errorInterceptors.use(interceptor);
  }

  /**
   * 通用请求方法（公开供 sync / categoryStore 复用，消除重复 uni.request 与 401 刷新封装）
   */
  async request<T = any>(config: RequestConfig): Promise<T> {
    if (config.showLoading === true && !config.silent) {
      uni.showLoading({
        title: config.loadingText || "加载中...",
        mask: true,
      });
    }

    try {
      let requestConfig: RequestConfig = { ...config };
      for (const interceptor of this.requestInterceptors.getInterceptors()) {
        requestConfig = await interceptor(requestConfig);
      }

      const url = this.baseURL + requestConfig.url;

      const response = await new Promise<any>((resolve, reject) => {
        uni.request({
          url,
          method: (requestConfig.method || "GET") as any,
          data: requestConfig.data,
          header: requestConfig.header,
          timeout: requestConfig.timeout || this.timeout,
          success: resolve,
          fail: reject,
        });
      });

      if (requestConfig.returnFullResponse) {
        if (response.statusCode === 401) {
          const error = new Error("HTTP 401") as Error & { statusCode: number };
          error.name = "HttpError";
          error.statusCode = 401;
          throw error;
        }
        return response as T;
      }

      let result = response;
      for (const interceptor of this.responseInterceptors.getInterceptors()) {
        result = interceptor(result);
      }

      return result as T;
    } catch (error) {
      const err: any = error;
      const isAuthApi = isAuthCredentialEndpoint(config.url);
      const is401 =
        err?.code === 401 ||
        err?.statusCode === 401 ||
        err?.message?.includes("401");
      if (is401 && !config._retry && !isAuthApi) {
        const refreshed = await tryRefreshToken();
        if (refreshed) {
          return this.request<T>({ ...config, _retry: true });
        }
        if (!config.silent) {
          uni.removeStorageSync("token");
          uni.removeStorageSync("refreshToken");
        }
      }

      if (config.silent) {
        throw error;
      }

      if (err && typeof err === "object") {
        if (config.suppressErrorToast) {
          err._suppressToast = true;
        }
        if (isAuthApi) {
          err._skipAuthRedirect = true;
        }
      }

      // 解包错误拦截器返回值，确保调用方 catch(e) 拿到真正的 Error（含 e.message）而非嵌套 Promise
      let result: any = error;
      for (const interceptor of this.errorInterceptors.getInterceptors()) {
        const next = interceptor(result);
        if (next && typeof next.then === "function") {
          try {
            result = await next;
          } catch (unwrapped) {
            result = unwrapped;
          }
        } else if (next !== undefined) {
          result = next;
        }
      }

      throw result;
    } finally {
      if (config.showLoading === true && !config.silent) {
        uni.hideLoading();
      }
    }
  }

  get<T = any>(
    url: string,
    data?: Record<string, any>,
    config?: Partial<RequestConfig>,
  ): Promise<T> {
    return this.request<T>({
      url,
      method: "GET",
      data,
      ...config,
    });
  }

  post<T = any>(
    url: string,
    data?: Record<string, any>,
    config?: Partial<RequestConfig>,
  ): Promise<T> {
    return this.request<T>({
      url,
      method: "POST",
      data,
      ...config,
    });
  }

  put<T = any>(
    url: string,
    data?: Record<string, any>,
    config?: Partial<RequestConfig>,
  ): Promise<T> {
    return this.request<T>({
      url,
      method: "PUT",
      data,
      ...config,
    });
  }

  delete<T = any>(
    url: string,
    data?: Record<string, any>,
    config?: Partial<RequestConfig>,
  ): Promise<T> {
    return this.request<T>({
      url,
      method: "DELETE",
      data,
      ...config,
    });
  }

  patch<T = any>(
    url: string,
    data?: Record<string, any>,
    config?: Partial<RequestConfig>,
  ): Promise<T> {
    return this.request<T>({
      url,
      method: "PATCH",
      data,
      ...config,
    });
  }

  private buildQueryString(params?: Record<string, any>): string {
    if (!params) return "";
    const entries = Object.entries(params).filter(
      ([, v]) => v !== undefined && v !== null && v !== "",
    );
    if (entries.length === 0) return "";
    return (
      "?" +
      entries
        .map(
          ([k, v]) =>
            `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`,
        )
        .join("&")
    );
  }

  private resolveDownloadFilename(
    url: string,
    params?: Record<string, any>,
    contentDisposition?: string | null,
  ): string {
    if (contentDisposition) {
      const utf8Match = contentDisposition.match(
        /filename\*=UTF-8''([^;\s]+)/i,
      );
      if (utf8Match?.[1]) {
        return decodeURIComponent(utf8Match[1].replace(/^"|"$/g, ""));
      }
      const plainMatch = contentDisposition.match(/filename="?([^";\s]+)"?/i);
      if (plainMatch?.[1]) {
        return decodeURIComponent(plainMatch[1]);
      }
    }
    const fmt = String(params?.format || "csv").toLowerCase();
    const ext = fmt === "excel" || fmt === "xlsx" ? "xlsx" : fmt;
    if (url.includes("/template")) {
      return `import_template.${ext}`;
    }
    const period = params?.year || params?.month || "export";
    return `transactions_${period}.${ext}`;
  }

  private getHeaderIgnoreCase(
    headers: Record<string, any> | undefined,
    name: string,
  ): string {
    if (!headers) return "";
    const target = name.toLowerCase();
    for (const [k, v] of Object.entries(headers)) {
      if (k.toLowerCase() === target && v != null) {
        return String(v);
      }
    }
    return "";
  }

  async download(
    url: string,
    params?: Record<string, any>,
    _retry = false,
  ): Promise<string | void> {
    const token = uni.getStorageSync("token");
    const fullUrl = this.baseURL + url + this.buildQueryString(params);

    // #ifdef APP-PLUS
    if (typeof plus !== "undefined" || typeof fetch === "undefined") {
      return this.downloadOnApp(url, fullUrl, token, params, _retry);
    }
    // #endif

    // #ifndef APP-PLUS
    return this.downloadOnH5(url, fullUrl, token, params, _retry);
    // #endif
  }

  // #ifdef APP-PLUS
  private async downloadOnApp(
    url: string,
    fullUrl: string,
    token: string,
    params?: Record<string, any>,
    _retry = false,
  ): Promise<string> {
    const dlRes = await new Promise<any>((resolve, reject) => {
      uni.downloadFile({
        url: fullUrl,
        header: token ? { Authorization: `Bearer ${token}` } : {},
        success: resolve,
        fail: reject,
      });
    });

    if (dlRes.statusCode === 401) {
      if (!_retry) {
        const refreshed = await tryRefreshToken();
        if (refreshed) {
          return (await this.download(url, params, true)) as string;
        }
      }
      uni.removeStorageSync("token");
      uni.removeStorageSync("refreshToken");
      uni.reLaunch({ url: "/pages/login/index" });
      throw new Error("登录已过期，请重新登录");
    }

    if (dlRes.statusCode < 200 || dlRes.statusCode >= 300 || !dlRes.tempFilePath) {
      throw new Error(`下载失败: ${dlRes.statusCode || "网络异常"}`);
    }

    const resHeaders = dlRes.header as Record<string, any> | undefined;
    const contentDisposition = this.getHeaderIgnoreCase(
      resHeaders,
      "Content-Disposition",
    );
    const contentType = this.getHeaderIgnoreCase(resHeaders, "Content-Type");

    // 后端业务异常统一返回 HTTP 200 + Result JSON（无 Content-Disposition）
    if (!contentDisposition && contentType.toLowerCase().includes("application/json")) {
      const jsonText = await this.readAppFileText(dlRes.tempFilePath);
      if (jsonText) {
        try {
          const parsed = JSON.parse(jsonText);
          if (parsed && typeof parsed.code === "number" && parsed.code !== 0 && parsed.code !== 200) {
            throw new Error(parsed.message || "下载失败");
          }
        } catch (err: any) {
          if (err instanceof Error && err.message && !err.message.includes("JSON")) {
            throw err;
          }
        }
      }
    }

    const filename = this.resolveDownloadFilename(url, params, contentDisposition);
    return this.saveAndOpenAppFile(dlRes.tempFilePath, filename);
  }
  // #endif

  // #ifndef APP-PLUS
  private async downloadOnH5(
    url: string,
    fullUrl: string,
    token: string,
    params?: Record<string, any>,
    _retry = false,
  ): Promise<void> {
    const response = await fetch(fullUrl, {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    });

    if (response.status === 401) {
      if (!_retry) {
        const refreshed = await tryRefreshToken();
        if (refreshed) {
          await this.download(url, params, true);
          return;
        }
      }
      uni.removeStorageSync("token");
      uni.removeStorageSync("refreshToken");
      uni.reLaunch({ url: "/pages/login/index" });
      throw new Error("登录已过期，请重新登录");
    }

    if (!response.ok) {
      throw new Error(`下载失败: ${response.status}`);
    }

    const contentDisposition = response.headers.get("Content-Disposition");
    const contentType = response.headers.get("Content-Type") || "";

    // 后端业务异常统一返回 HTTP 200 + Result JSON（无 Content-Disposition），不可误存为文件
    if (!contentDisposition && contentType.toLowerCase().includes("application/json")) {
      const cloned = response.clone();
      try {
        const parsed = await cloned.json();
        if (parsed && typeof parsed.code === "number" && parsed.code !== 0 && parsed.code !== 200) {
          throw new Error(parsed.message || "下载失败");
        }
      } catch (err: any) {
        if (err instanceof Error && err.message && !err.message.includes("JSON")) {
          throw err;
        }
      }
    }

    const blob = await response.blob();
    const filename = this.resolveDownloadFilename(url, params, contentDisposition);

    const blobUrl = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = blobUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(blobUrl);
  }
  // #endif

  // #ifdef APP-PLUS
  private readAppFileText(filePath: string): Promise<string> {
    return new Promise((resolve) => {
      if (typeof plus === "undefined" || !plus.io) {
        resolve("");
        return;
      }
      plus.io.resolveLocalFileSystemURL(
        filePath,
        (entry: any) => {
          entry.file(
            (file: any) => {
              const reader = new plus.io.FileReader();
              reader.onloadend = (evt: any) => {
                resolve(String(evt?.target?.result || ""));
              };
              reader.onerror = () => resolve("");
              reader.readAsText(file, "utf-8");
            },
            () => resolve(""),
          );
        },
        () => resolve(""),
      );
    });
  }

  private async saveAndOpenAppFile(
    tempFilePath: string,
    filename: string,
  ): Promise<string> {
    const safeName = filename.replace(/[\\/:*?"<>|]/g, "_");
    let targetPath = tempFilePath;

    if (typeof plus !== "undefined" && plus.io) {
      targetPath = await new Promise<string>((resolve) => {
        plus.io.resolveLocalFileSystemURL(
          tempFilePath,
          (srcEntry: any) => {
            plus.io.resolveLocalFileSystemURL(
              "_downloads/",
              (dirEntry: any) => {
                const stamped = `${Date.now()}_${safeName}`;
                srcEntry.copyTo(
                  dirEntry,
                  stamped,
                  (newEntry: any) => {
                    resolve(newEntry.toLocalURL ? newEntry.toLocalURL() : `_downloads/${stamped}`);
                  },
                  () => resolve(tempFilePath),
                );
              },
              () => resolve(tempFilePath),
            );
          },
          () => resolve(tempFilePath),
        );
      });
    }

    // 优先调起系统应用打开或分享，若无默认处理程序则静默保留本地路径
    try {
      await new Promise<void>((resolve) => {
        uni.openDocument({
          filePath: targetPath,
          showMenu: true,
          success: () => resolve(),
          fail: () => {
            if (typeof plus !== "undefined" && plus.runtime?.openFile) {
              plus.runtime.openFile(targetPath, {}, () => resolve());
            } else {
              resolve();
            }
          },
        });
      });
    } catch {
      // 文件已保存到本地，打开失败不视为导出失败
    }
    return targetPath;
  }
  // #endif

  async upload<T = any>(
    url: string,
    filePath: string,
    formData?: Record<string, any>,
    _retry = false,
  ): Promise<T> {
    const res = await new Promise<any>((resolve, reject) => {
      const token = uni.getStorageSync("token");
      uni.uploadFile({
        url: this.baseURL + url,
        filePath,
        name: "file",
        formData,
        header: token ? { Authorization: `Bearer ${token}` } : {},
        success: resolve,
        fail: reject,
      });
    });

    let parsed: any = null;
    try {
      parsed = typeof res.data === "string" ? JSON.parse(res.data) : res.data;
    } catch {
      if (res.statusCode === 401) {
        parsed = { code: 401, message: "登录已过期，请重新登录" };
      } else {
        throw new Error(`上传失败(${res.statusCode || "解析响应异常"})`);
      }
    }

    const is401 = res.statusCode === 401 || parsed?.code === 401;
    if (is401) {
      if (!_retry) {
        const refreshed = await tryRefreshToken();
        if (refreshed) {
          return this.upload<T>(url, filePath, formData, true);
        }
      }
      uni.removeStorageSync("token");
      uni.removeStorageSync("refreshToken");
      uni.reLaunch({ url: "/pages/login/index" });
      throw new Error(parsed?.message || "登录已过期，请重新登录");
    }

    if (res.statusCode >= 400) {
      throw new Error(parsed?.message || `上传失败: ${res.statusCode}`);
    }

    if (parsed?.code === 0 || parsed?.code === 200) {
      return parsed.data as T;
    }
    throw new Error(parsed?.message || "上传失败");
  }
}

const request = new Request({
  baseURL: getEnv("VITE_API_BASE_URL"),
  timeout: 30000,
});

export const getApiBaseUrl = (): string => getEnv("VITE_API_BASE_URL");
export default request;
export { Request, type RequestConfig, type ResponseData };
