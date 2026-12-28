import { describe, it, expect, beforeEach, vi } from "vitest";
import fs from "node:fs";
import path from "node:path";
import { getScopedItem, setScopedItem } from "@/utils/storage";
import { isSameId, yuanToFen, fenToYuan } from "@/types/domain";

const FRONT_END_ROOT = path.resolve(__dirname, "../..");
const REPO_ROOT = path.resolve(FRONT_END_ROOT, "..");
const SRC_ROOT = path.resolve(FRONT_END_ROOT, "src");

function walkFiles(dir: string, exts: string[]): string[] {
  if (!fs.existsSync(dir)) return [];
  const results: string[] = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === "node_modules" || entry.name === "uni_modules" || entry.name === "__tests__") {
      continue;
    }
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      results.push(...walkFiles(full, exts));
    } else if (exts.some((e) => entry.name.endsWith(e))) {
      results.push(full);
    }
  }
  return results;
}

function stripComments(source: string): string {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/(^|[^:])\/\/.*$/gm, "$1");
}

describe("Frontend Architecture & Contract Guards", () => {
  it("Snowflake ID: forbids numeric conversion (Number/parseInt/parseFloat) on ID variables", () => {
    const files = walkFiles(SRC_ROOT, [".ts", ".vue"]);
    const violations: string[] = [];
    // Matches Number(fooId), parseInt(book_id), parseFloat(item.categoryId), etc.
    const dangerousIdCast =
      /\b(?:Number|parseInt|parseFloat)\s*\(\s*[a-zA-Z0-9_$.]*(?:_id|Id)\b/g;

    for (const file of files) {
      const content = stripComments(fs.readFileSync(file, "utf-8"));
      const matches = content.match(dangerousIdCast);
      if (matches) {
        violations.push(`${path.relative(SRC_ROOT, file)}: ${matches.join(", ")}`);
      }
    }
    expect(violations, `Snowflake ID 严禁转数值:\n${violations.join("\n")}`).toEqual([]);
  });

  it("Snowflake ID: forbids declaring entity ID fields as number in types/stores/api interfaces", () => {
    const dirs = [
      path.join(SRC_ROOT, "types"),
      path.join(SRC_ROOT, "stores"),
      path.join(SRC_ROOT, "api"),
    ];
    const violations: string[] = [];
    const badIdProp = /^\s*(?:readonly\s+)?(?:id|[a-z]+_id|[a-z]+Id)\??\s*:\s*number\b/gm;

    for (const dir of dirs) {
      for (const file of walkFiles(dir, [".ts"])) {
        const content = stripComments(fs.readFileSync(file, "utf-8"));
        const matches = content.match(badIdProp);
        if (matches) {
          violations.push(
            `${path.relative(SRC_ROOT, file)}: ${matches.map((m) => m.trim()).join(", ")}`,
          );
        }
      }
    }
    expect(violations, `实体 ID 字段 TS 类型必须为 string:\n${violations.join("\n")}`).toEqual([]);
  });

  it("Snowflake ID: storage roundtrip preserves 19-digit snowflake IDs without precision loss", () => {
    const store = new Map<string, string>();
    (globalThis as any).uni = {
      getStorageSync: vi.fn((k: string) => store.get(k) ?? ""),
      setStorageSync: vi.fn((k: string, v: string) => store.set(k, v)),
      removeStorageSync: vi.fn((k: string) => store.delete(k)),
    };

    const snowflakeId = "1901234567890123456";
    setScopedItem("current_book_id", snowflakeId, "1901234567890123459");
    const loaded = getScopedItem<string>("current_book_id", "", "1901234567890123459");
    expect(typeof loaded).toBe("string");
    expect(loaded).toBe(snowflakeId);
    expect(isSameId(loaded, snowflakeId)).toBe(true);
  });

  it("Amount contract: yuanToFen and fenToYuan avoid floating point drift", () => {
    expect(yuanToFen(19.99)).toBe(1999);
    expect(yuanToFen(0.1 + 0.2)).toBe(30);
    expect(fenToYuan(2500)).toBe("25.00");
  });

  it("Network encapsulation: pages and components must not call uni.request or HTTP fetch directly", () => {
    const dirs = [path.join(SRC_ROOT, "pages"), path.join(SRC_ROOT, "components")];
    const violations: string[] = [];

    for (const dir of dirs) {
      for (const file of walkFiles(dir, [".vue", ".ts"])) {
        const content = stripComments(fs.readFileSync(file, "utf-8"));
        if (/\buni\.request\s*\(/.test(content)) {
          violations.push(`${path.relative(SRC_ROOT, file)}: bare uni.request()`);
        }
        if (/\bfetch\s*\(\s*['"`](?:https?:|\/api)/.test(content)) {
          violations.push(`${path.relative(SRC_ROOT, file)}: bare HTTP fetch()`);
        }
      }
    }
    expect(violations, `页面与组件必须统一通过 @/utils/request 发起请求:\n${violations.join("\n")}`).toEqual([]);
  });

  it("Wot UI hygiene: forbids wrong package 'wot-design-uni' and requires <wd-toast>/<wd-message-box> mounts", () => {
    const allFiles = walkFiles(SRC_ROOT, [".vue", ".ts"]);
    const violations: string[] = [];

    for (const file of allFiles) {
      const content = fs.readFileSync(file, "utf-8");
      if (/from\s+['"]wot-design-uni['"]/.test(content)) {
        violations.push(`${path.relative(SRC_ROOT, file)}: imports 'wot-design-uni' instead of '@wot-ui/ui'`);
      }
      if (file.endsWith(".vue")) {
        if (/\buseToast\s*\(/.test(content) && !/<wd-toast\b/.test(content)) {
          violations.push(`${path.relative(SRC_ROOT, file)}: calls useToast() without <wd-toast />`);
        }
        if (/\buseMessage\s*\(/.test(content) && !/<wd-message-box\b/.test(content)) {
          violations.push(
            `${path.relative(SRC_ROOT, file)}: calls useMessage() without <wd-message-box />`,
          );
        }
      }
    }
    expect(violations).toEqual([]);
  });

  it("Private workflow isolation: root .gitignore protects scripts, bat/ps1, and .env files", () => {
    const gitignore = fs.readFileSync(path.join(REPO_ROOT, ".gitignore"), "utf-8");
    for (const required of ["scripts/", "*.bat", "*.ps1", ".env", "build.config*.json"]) {
      expect(gitignore, `.gitignore 必须包含 ${required}`).toContain(required);
    }
  });
});
