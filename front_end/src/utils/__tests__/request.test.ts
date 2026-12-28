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
});
