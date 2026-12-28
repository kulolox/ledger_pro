/**
 * LedgerPro 核心领域类型与契约辅助
 *
 * 强约束以类型和函数形态固化：
 * 1. 所有 64 位雪花算法实体 ID 必须使用 SnowflakeId (string)，严禁转为 number。
 * 2. 所有服务端传输与存储的金额使用 AmountFen (整数，单位：分)。
 */

/** 64 位雪花算法 ID，前端始终以字符串承载以防 IEEE-754 精度截断 */
export type SnowflakeId = string;

/** 金额（单位：分，整数） */
export type AmountFen = number;

/** 离线同步状态 */
export type SyncStatus = "pending" | "synced" | "failed";

/** 归一化比对两个实体 ID，避免隐式类型不一致 */
export function isSameId(
  a: SnowflakeId | number | null | undefined,
  b: SnowflakeId | number | null | undefined,
): boolean {
  if (a == null || b == null) return false;
  return String(a) === String(b);
}

/** 元转分（四舍五入取整，规避浮点误差） */
export function yuanToFen(yuan: number): AmountFen {
  return Math.round(yuan * 100);
}

/** 分转元（格式化为两位小数字符串） */
export function fenToYuan(fen: AmountFen): string {
  return (fen / 100).toFixed(2);
}
