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

  refreshPromise = (async () => {
    try {
      const refreshToken = uni.getStorageSync("refreshToken");
      if (!refreshToken) return false;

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
    } finally {
      refreshPromise = null;
    }
  })();

  return refreshPromise;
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

  async download(url: string, params?: Record<string, any>): Promise<void> {
    const token = uni.getStorageSync("token");
    const query = params
      ? "?" +
        Object.entries(params)
          .map(
            ([k, v]) =>
              `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`,
          )
          .join("&")
      : "";
    const fullUrl = this.baseURL + url + query;

    const response = await fetch(fullUrl, {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    });

    if (response.status === 401) {
      const refreshed = await tryRefreshToken();
      if (refreshed) {
        return this.download(url, params);
      }
      uni.removeStorageSync("token");
      uni.removeStorageSync("refreshToken");
      uni.reLaunch({ url: "/pages/login/index" });
      return;
    }

    if (!response.ok) {
      throw new Error(`下载失败: ${response.status}`);
    }

    const blob = await response.blob();
    const contentDisposition = response.headers.get("Content-Disposition");
    let filename = "download";
    if (contentDisposition) {
      const match = contentDisposition.match(
        /filename\*?=(?:UTF-8'')?([^;\s]+)/,
      );
      if (match) {
        filename = decodeURIComponent(match[1]);
      }
    }

    const blobUrl = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = blobUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(blobUrl);
  }

  upload<T = any>(
    url: string,
    filePath: string,
    formData?: Record<string, any>,
  ): Promise<T> {
    return new Promise((resolve, reject) => {
      const token = uni.getStorageSync("token");
      uni.uploadFile({
        url: this.baseURL + url,
        filePath,
        name: "file",
        formData,
        header: token ? { Authorization: `Bearer ${token}` } : {},
        success: (res) => {
          try {
            const data = JSON.parse(res.data);
            if (data.code === 0 || data.code === 200) {
              resolve(data.data as T);
            } else {
              reject(new Error(data.message || "上传失败"));
            }
          } catch {
            reject(new Error("解析响应失败"));
          }
        },
        fail: (err) => {
          reject(err);
        },
      });
    });
  }
}

const request = new Request({
  baseURL: getEnv("VITE_API_BASE_URL"),
  timeout: 30000,
});

export const getApiBaseUrl = (): string => getEnv("VITE_API_BASE_URL");
export default request;
export { Request, type RequestConfig, type ResponseData };
