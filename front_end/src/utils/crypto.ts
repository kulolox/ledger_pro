import "./polyfill";
import request from "./request";
// #ifndef H5
import staticForge from "node-forge";
// #endif

let cachedPublicKey: string | null = null;

export function clearPublicKeyCache(): void {
  cachedPublicKey = null;
}

async function fetchPublicKey(): Promise<string> {
  if (cachedPublicKey) return cachedPublicKey;
  const res = await request.get<{ publicKey: string }>(
    "/api/v1/auth/public-key",
    undefined,
    { suppressErrorToast: true },
  );
  cachedPublicKey = res.publicKey;
  return cachedPublicKey;
}

function base64ToBytes(b64: string): Uint8Array {
  const clean = b64.replace(/\s+/g, "");
  const bin = atob(clean);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) {
    bytes[i] = bin.charCodeAt(i);
  }
  return bytes;
}

function bytesToBase64(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin);
}

/**
 * 获取 RSA 公钥并加密密码（RSA-OAEP + SHA-256 + MGF1-SHA256）：
 * - H5 安全上下文优先使用浏览器原生 WebCrypto（0 KB 额外包体）；
 * - App-Plus / 非安全上下文动态按需加载 node-forge，避免把 279 KB 加密库打入全局 common.js。
 */
export async function encryptPassword(plaintext: string): Promise<string> {
  const rawKey = await fetchPublicKey();

  // #ifdef H5
  if (
    typeof globalThis !== "undefined" &&
    globalThis.crypto?.subtle &&
    typeof TextEncoder !== "undefined" &&
    typeof atob === "function" &&
    typeof btoa === "function"
  ) {
    try {
      const spki = base64ToBytes(rawKey);
      const cryptoKey = await globalThis.crypto.subtle.importKey(
        "spki",
        spki.buffer as ArrayBuffer,
        { name: "RSA-OAEP", hash: "SHA-256" },
        false,
        ["encrypt"],
      );
      const encoded = new TextEncoder().encode(plaintext);
      const encrypted = await globalThis.crypto.subtle.encrypt(
        { name: "RSA-OAEP" },
        cryptoKey,
        encoded,
      );
      return bytesToBase64(new Uint8Array(encrypted));
    } catch {
      // 降级使用纯 JS node-forge
    }
  }
  // #endif

  try {
    let forge: any = null;
    // #ifdef H5
    const forgeMod = await import("node-forge");
    forge = (forgeMod as any).default || forgeMod;
    // #endif
    // #ifndef H5
    forge = staticForge;
    // #endif
    const pem = `-----BEGIN PUBLIC KEY-----\n${rawKey}\n-----END PUBLIC KEY-----`;
    const publicKey = forge.pki.publicKeyFromPem(pem);

    const encryptedBytes = publicKey.encrypt(plaintext, "RSA-OAEP", {
      md: forge.md.sha256.create(),
      mgf1: {
        md: forge.md.sha256.create(),
      },
    });

    return forge.util.encode64(encryptedBytes);
  } catch (err) {
    cachedPublicKey = null;
    throw err;
  }
}
