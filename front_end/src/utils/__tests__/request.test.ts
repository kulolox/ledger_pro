import { describe, it, expect, beforeEach, vi } from "vitest";
import request from "../request";

describe("request.ts error propagation & auth 401 handling", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(uni.getStorageSync).mockReturnValue("");
  });

  it("login 401 rejects with actual Error message (not wrapped Promise) and does NOT trigger reLaunch", async () => {
    vi.mocked(uni.request).mockImplementation(({ success }: any) => {
      success({
        statusCode: 200,
        data: { code: 401, data: null, message: "邮箱或密码错误" },
      });
    });

    let caught: any = null;
    try {
      await request.post(
        "/api/v1/auth/login",
        { email: "a@b.com", password: "enc" },
        { suppressErrorToast: true },
      );
    } catch (err) {
      caught = err;
    }

    expect(caught).toBeInstanceOf(Error);
    expect(caught.message).toBe("邮箱或密码错误");
    expect(caught.code).toBe(401);
    expect(uni.reLaunch).not.toHaveBeenCalled();
    expect(uni.showToast).not.toHaveBeenCalled();
  });

  it("non-auth 401 still redirects to login page when refresh fails", async () => {
    vi.mocked(uni.request).mockImplementation(({ success }: any) => {
      success({
        statusCode: 200,
        data: { code: 401, data: null, message: "未登录或登录已过期" },
      });
    });

    await expect(request.get("/api/v1/account-books")).rejects.toThrow("未登录或登录已过期");
    expect(uni.reLaunch).toHaveBeenCalledWith({ url: "/pages/login/index" });
  });

  it("login 429 rate-limit propagates exact specific message", async () => {
    vi.mocked(uni.request).mockImplementation(({ success }: any) => {
      success({
        statusCode: 200,
        data: { code: 429, data: null, message: "操作过于频繁，请稍后再试" },
      });
    });

    await expect(
      request.post("/api/v1/auth/login", {}, { suppressErrorToast: true }),
    ).rejects.toThrow("操作过于频繁，请稍后再试");
    expect(uni.reLaunch).not.toHaveBeenCalled();
    expect(uni.showToast).not.toHaveBeenCalled();
  });

  it("register 400 business error propagates exact specific message", async () => {
    vi.mocked(uni.request).mockImplementation(({ success }: any) => {
      success({
        statusCode: 200,
        data: { code: 400, data: null, message: "邮箱验证码错误或已过期" },
      });
    });

    await expect(
      request.post("/api/v1/auth/register", {}, { suppressErrorToast: true }),
    ).rejects.toThrow("邮箱验证码错误或已过期");
    expect(uni.showToast).not.toHaveBeenCalled();
  });

  it("download rejects with backend Result.fail message when HTTP 200 returns JSON error without Content-Disposition", async () => {
    const fetchMock = vi.fn().mockResolvedValue({
      status: 200,
      ok: true,
      headers: {
        get: (name: string) =>
          name.toLowerCase() === "content-type"
            ? "application/json;charset=UTF-8"
            : null,
      },
      clone: () => ({
        json: async () => ({
          code: 400,
          data: null,
          message: "月份格式不正确，应为 YYYY-MM",
        }),
      }),
      blob: async () => new Blob([]),
    });
    const origFetch = globalThis.fetch;
    (globalThis as any).fetch = fetchMock;
    try {
      await expect(
        request.download("/api/v1/transactions/export", {
          book_id: "1",
          month: "2026-13",
          format: "csv",
        }),
      ).rejects.toThrow("月份格式不正确，应为 YYYY-MM");
    } finally {
      (globalThis as any).fetch = origFetch;
    }
  });

  it("upload retries once after 401 token refresh and resolves data", async () => {
    vi.mocked(uni.getStorageSync).mockImplementation((key: string) => {
      if (key === "token") return "expired-token";
      if (key === "refreshToken") return "valid-refresh";
      return "";
    });

    vi.mocked(uni.request).mockImplementation(({ success }: any) => {
      success({
        statusCode: 200,
        data: {
          code: 200,
          data: { token: "new-token", refreshToken: "new-refresh" },
        },
      });
    });

    let attempts = 0;
    (uni as any).uploadFile = vi.fn(({ success }: any) => {
      attempts++;
      if (attempts === 1) {
        success({
          statusCode: 401,
          data: JSON.stringify({ code: 401, message: "未登录" }),
        });
      } else {
        success({
          statusCode: 200,
          data: JSON.stringify({
            code: 200,
            data: { imported: 2, errors: [], total: 2 },
          }),
        });
      }
    });

    const result = await request.upload("/api/v1/transactions/import", "/tmp/a.csv", {
      book_id: "1",
      format: "csv",
    });

    expect(attempts).toBe(2);
    expect(result).toEqual({ imported: 2, errors: [], total: 2 });
  });

  it("download uses uni.downloadFile on APP-PLUS runtime when plus is present", async () => {
    vi.mocked(uni.getStorageSync).mockImplementation((key: string) =>
      key === "token" ? "app-token" : "",
    );
    (uni as any).downloadFile = vi.fn(({ success }: any) => {
      success({
        statusCode: 200,
        tempFilePath: "_doc/uniapp_temp/test.csv",
        header: {
          "Content-Disposition": "attachment; filename*=UTF-8''transactions_2026-12.csv",
          "Content-Type": "text/csv;charset=UTF-8",
        },
      });
    });
    (uni as any).openDocument = vi.fn(({ success }: any) => success?.());
    (globalThis as any).plus = {};
    try {
      const saved = await request.download("/api/v1/transactions/export", {
        book_id: "1",
        month: "2026-12",
        format: "csv",
      });

      expect(uni.downloadFile).toHaveBeenCalledTimes(1);
      expect(saved).toBe("_doc/uniapp_temp/test.csv");
    } finally {
      delete (globalThis as any).plus;
    }
  });
});
