import {
  hydrateTransactions,
  type LocalTransaction,
} from "@/stores/transactionStore";
import { getScopedItem, setScopedItem } from "@/utils/storage";
import request from "@/utils/request";
import { isSameId } from "@/types/domain";
import { MAX_AMOUNT_CENTS } from "./format";

const STORAGE_KEY = "local_transactions";
// 自动同步间隔：30分钟
const SYNC_INTERVAL = 30 * 60 * 1000;
const SYNC_LAST_KEY = "sync_last_at";
const UPDATE_FALLBACK_CONCURRENCY = 5;

function currentMonth(): string {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
}

let syncTimer: number | null = null;
let networkChangeHandler: ((res: any) => void) | null = null;
// 防止并发同步
let syncing = false;
const pullPromises = new Map<string, Promise<number>>();

function getLocalTransactions(): LocalTransaction[] {
  try {
    const list = getScopedItem<LocalTransaction[]>(STORAGE_KEY, []);
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

function commitLocalTransactions(list: LocalTransaction[]) {
  setScopedItem(STORAGE_KEY, list);
  hydrateTransactions(list);
}

function setLastSyncTime() {
  setScopedItem(SYNC_LAST_KEY, new Date().toISOString());
}

function toPayload(tx: LocalTransaction) {
  return {
    book_id: tx.book_id,
    type: tx.type,
    amount: tx.amount,
    account_id: tx.account_id,
    to_account_id: tx.to_account_id,
    category_id: tx.category_id,
    remark: tx.remark,
    trans_time: tx.trans_time,
  };
}

function silentRequest<T = any>(options: {
  url: string;
  method?: "GET" | "POST" | "PUT";
  data?: Record<string, any>;
}): Promise<T> {
  return request.request<T>({
    url: options.url,
    method: options.method || "GET",
    data: options.data,
    header: { "Content-Type": "application/json" },
    silent: true,
  });
}

async function runWithConcurrency<T>(
  items: T[],
  concurrency: number,
  worker: (item: T) => Promise<void>,
) {
  let cursor = 0;
  const runners = Array.from(
    { length: Math.min(concurrency, items.length) },
    async () => {
      while (cursor < items.length) {
        const current = items[cursor++];
        await worker(current);
      }
    },
  );
  await Promise.all(runners);
}

// 将本地 pending 或 failed 状态且未删除的记录批量推送到服务端（内存合并变更后仅 1 次落盘）
export async function pushPending(): Promise<{
  success: number;
  fail: number;
  error?: string;
}> {
  const localList = getLocalTransactions();
  // 1. 清理本地未上报却已被标记删除的历史无效数据
  const sanitizedList = localList.filter(
    (t) => !(t.deleted === 1 && !t.server_id),
  );
  let dirty = sanitizedList.length !== localList.length;

  const pending = sanitizedList.filter(
    (t) =>
      (t.sync_status === "pending" || t.sync_status === "failed") &&
      t.deleted !== 1,
  );
  if (pending.length === 0) {
    if (dirty) commitLocalTransactions(sanitizedList);
    return { success: 0, fail: 0 };
  }

  let success = 0;
  let fail = 0;
  let lastError = "";

  // 在内存中按 id 聚合状态补丁，最后统一 1 次 O(N) 合并落盘，彻底消除 O(K*N) 序列化
  const patches = new Map<string, Partial<LocalTransaction>>();

  const invalidItems = pending.filter(
    (t) => !t.amount || t.amount <= 0 || t.amount > MAX_AMOUNT_CENTS,
  );
  if (invalidItems.length > 0) {
    for (const item of invalidItems) {
      patches.set(item.id, { sync_status: "failed" });
    }
    fail += invalidItems.length;
    lastError = "存在单笔金额超过 2000 万元或无效的记录，无法同步";
  }

  const validPending = pending.filter(
    (t) => t.amount && t.amount > 0 && t.amount <= MAX_AMOUNT_CENTS,
  );
  const newItems = validPending.filter((t) => !t.server_id);
  const updateItems = validPending.filter((t) => t.server_id);

  // 1. 新增：批量 POST（N -> 1 次请求）
  if (newItems.length > 0) {
    try {
      const result = (await silentRequest({
        url: "/api/v1/transactions/batch",
        method: "POST",
        data: { items: newItems.map(toPayload) },
      })) as any;

      const serverList = result?.list || [];
      for (let i = 0; i < newItems.length; i++) {
        if (serverList[i]) {
          patches.set(newItems[i].id, {
            sync_status: "synced",
            server_id: String(serverList[i].id),
          });
        }
      }
      success += result?.count || newItems.length;
    } catch (e: any) {
      console.error("[sync] pushPending batch create failed:", e);
      fail += newItems.length;
      lastError = e?.message || "批量同步失败";
      for (const item of newItems) {
        patches.set(item.id, { sync_status: "failed" });
      }
    }
  }

  // 2. 更新：优先使用批量 PUT /api/v1/transactions/batch（N -> 1 次请求），兼容老服务端自动降级并发单条 PUT
  if (updateItems.length > 0) {
    try {
      const batchResult = (await silentRequest({
        url: "/api/v1/transactions/batch",
        method: "PUT",
        data: {
          items: updateItems.map((item) => ({
            id: item.server_id,
            ...toPayload(item),
          })),
        },
      })) as any;

      const notFoundSet = new Set<string>(
        (batchResult?.notFoundIds || []).map((id: any) => String(id)),
      );
      const missingItems: LocalTransaction[] = [];

      for (const item of updateItems) {
        if (notFoundSet.has(String(item.server_id))) {
          missingItems.push(item);
        } else {
          patches.set(item.id, { sync_status: "synced" });
          success++;
        }
      }

      // 服务端已删除的离线修改，批量重新入库（本地未同步数据权重最大）
      if (missingItems.length > 0) {
        try {
          const recreateRes = (await silentRequest({
            url: "/api/v1/transactions/batch",
            method: "POST",
            data: { items: missingItems.map(toPayload) },
          })) as any;
          const recreatedList = recreateRes?.list || [];
          for (let i = 0; i < missingItems.length; i++) {
            const newId = String(recreatedList[i]?.id || missingItems[i].id);
            patches.set(missingItems[i].id, {
              id: newId,
              server_id: newId,
              sync_status: "synced",
            });
            success++;
          }
        } catch (recreateErr: any) {
          console.error("[sync] pushPending batch recreate failed:", recreateErr);
          fail += missingItems.length;
          lastError = recreateErr?.message || "更新同步失败";
          for (const item of missingItems) {
            patches.set(item.id, { sync_status: "failed" });
          }
        }
      }
    } catch (batchErr: any) {
      const endpointMissing =
        batchErr?.statusCode === 404 || batchErr?.statusCode === 405;
      if (endpointMissing) {
        // 兼容老服务端：有界并发单条 PUT，且仅在内存中记录补丁
        await runWithConcurrency(
          updateItems,
          UPDATE_FALLBACK_CONCURRENCY,
          async (item) => {
            try {
              await silentRequest({
                url: `/api/v1/transactions/${item.server_id}`,
                method: "PUT",
                data: toPayload(item),
              });
              patches.set(item.id, { sync_status: "synced" });
              success++;
            } catch (e: any) {
              const isNotFound =
                e?.statusCode === 404 ||
                e?.code === 404 ||
                e?.message?.includes("404") ||
                e?.message?.includes("不存在");
              if (isNotFound) {
                try {
                  const res = (await silentRequest({
                    url: "/api/v1/transactions",
                    method: "POST",
                    data: toPayload(item),
                  })) as any;
                  const newServerId = String(
                    res?.id || res?.data?.id || item.id,
                  );
                  patches.set(item.id, {
                    id: newServerId,
                    server_id: newServerId,
                    sync_status: "synced",
                  });
                  success++;
                  return;
                } catch (createErr: any) {
                  console.error(
                    `[sync] pushPending downgrade create ${item.id} failed:`,
                    createErr,
                  );
                }
              }
              fail++;
              lastError = e?.message || "更新同步失败";
              patches.set(item.id, { sync_status: "failed" });
            }
          },
        );
      } else {
        console.error("[sync] pushPending batch update failed:", batchErr);
        fail += updateItems.length;
        lastError = batchErr?.message || "更新同步失败";
        for (const item of updateItems) {
          patches.set(item.id, { sync_status: "failed" });
        }
      }
    }
  }

  // 合并最新本地列表并单次落盘 + 直接内存回填 Store（避免二次 JSON.parse）
  if (patches.size > 0 || dirty) {
    const latestList = getLocalTransactions().filter(
      (t) => !(t.deleted === 1 && !t.server_id),
    );
    const merged = latestList.map((t) => {
      const patch = patches.get(t.id);
      return patch ? { ...t, ...patch } : t;
    });
    commitLocalTransactions(merged);
  }
  setLastSyncTime();
  return { success, fail, ...(lastError ? { error: lastError } : {}) };
}

// 将本地已删除且有 server_id 的记录批量同步到服务端做软删除
export async function pushDeletes(): Promise<number> {
  const localList = getLocalTransactions();
  const sanitizedList = localList.filter(
    (t) => !(t.deleted === 1 && !t.server_id),
  );
  const removedInvalid = sanitizedList.length !== localList.length;

  const pending = sanitizedList.filter(
    (t) => t.sync_status === "pending" && t.deleted === 1 && Boolean(t.server_id),
  );
  if (pending.length === 0) {
    if (removedInvalid) commitLocalTransactions(sanitizedList);
    return 0;
  }

  const ids = pending.map((t) => t.server_id!).filter(Boolean);

  try {
    await silentRequest({
      url: "/api/v1/transactions/batch-delete",
      method: "POST",
      data: { ids },
    });

    const deleteIds = new Set(pending.map((t) => t.id));
    const remaining = sanitizedList.filter((t) => !deleteIds.has(t.id));
    commitLocalTransactions(remaining);
    return ids.length;
  } catch (e) {
    console.error("[sync] pushDeletes failed:", e);
    if (removedInvalid) commitLocalTransactions(sanitizedList);
    return 0;
  }
}

export async function pullFromServer(
  bookId: string,
  month?: string,
): Promise<number> {
  const targetMonth = month || currentMonth();
  const key = `${bookId}_${targetMonth}`;
  const existing = pullPromises.get(key);
  if (existing) return existing;

  const promise = (async () => {
    try {
      const result = (await silentRequest({
        url: "/api/v1/transactions",
        method: "GET",
        data: {
          book_id: bookId,
          month: targetMonth,
          page: 1,
          size: 999,
        },
      })) as any;

      const serverList = (result?.list || result) as any[];
      if (!Array.isArray(serverList)) return 0;

      const localList = getLocalTransactions();
      const serverMap = new Map<string, any>();
      for (const item of serverList) {
        serverMap.set(String(item.id), item);
      }

      const reconciledList: LocalTransaction[] = [];
      const matchedServerIds = new Set<string>();

      for (const t of localList) {
        const isCurrentScope =
          isSameId(t.book_id, bookId) &&
          Boolean(t.trans_time && t.trans_time.startsWith(targetMonth));

        if (!isCurrentScope) {
          reconciledList.push(t);
          continue;
        }

        const sId = String(t.server_id || t.id);
        const serverItem = serverMap.get(sId);
        if (serverItem) {
          matchedServerIds.add(sId);
          reconciledList.push({
            ...t,
            id: String(serverItem.id),
            server_id: String(serverItem.id),
            book_id: String(serverItem.book_id),
            type: serverItem.type,
            amount: serverItem.amount,
            account_id: String(serverItem.account_id),
            to_account_id: serverItem.to_account_id
              ? String(serverItem.to_account_id)
              : undefined,
            category_id:
              serverItem.category_id != null
                ? String(serverItem.category_id)
                : undefined,
            remark: serverItem.remark || "",
            trans_time: serverItem.trans_time,
            sync_status: "synced",
            deleted: 0,
            updated_at: serverItem.updated_at || serverItem.trans_time,
          });
        } else if (
          (t.sync_status === "pending" ||
            t.sync_status === "failed" ||
            !t.server_id) &&
          t.deleted !== 1
        ) {
          // 本地未同步或同步失败的真实数据绝对保护，绝不丢弃
          reconciledList.push(t);
        }
      }

      // O(N) 收集新增服务端记录并一次性拼接，替代原 O(N^2) unshift 循环
      const newServerItems: LocalTransaction[] = [];
      for (let i = serverList.length - 1; i >= 0; i--) {
        const item = serverList[i];
        const idStr = String(item.id);
        if (!matchedServerIds.has(idStr)) {
          newServerItems.push({
            id: idStr,
            server_id: idStr,
            book_id: String(item.book_id),
            type: item.type,
            amount: item.amount,
            account_id: String(item.account_id),
            to_account_id: item.to_account_id
              ? String(item.to_account_id)
              : undefined,
            category_id:
              item.category_id != null ? String(item.category_id) : undefined,
            remark: item.remark || "",
            trans_time: item.trans_time,
            sync_status: "synced",
            deleted: 0,
            created_at: item.created_at || item.trans_time,
            updated_at: item.updated_at || item.trans_time,
          });
        }
      }

      const merged =
        newServerItems.length > 0
          ? newServerItems.concat(reconciledList)
          : reconciledList;
      commitLocalTransactions(merged);
      setLastSyncTime();

      return serverList.length;
    } catch (e) {
      console.error("[sync] pullFromServer failed:", e);
      return 0;
    } finally {
      pullPromises.delete(key);
    }
  })();

  pullPromises.set(key, promise);
  return promise;
}

// 单次同步周期：严格按 pushDeletes -> pushPending -> pullFromServer 顺序在 syncing 锁保护下执行
export async function runSyncCycle(
  bookId: string,
  _silent = true,
): Promise<{
  pushed: number;
  pulled: number;
  failed: number;
  error?: string;
}> {
  if (syncing) return { pushed: 0, pulled: 0, failed: 0 };

  syncing = true;
  try {
    const deleted = await pushDeletes();
    const pushResult = await pushPending();
    const pulled = await pullFromServer(bookId);
    return {
      pushed: pushResult.success + deleted,
      pulled,
      failed: pushResult.fail,
      error: pushResult.error,
    };
  } finally {
    syncing = false;
  }
}

export async function fullSync(bookId: string): Promise<{
  pushed: number;
  pulled: number;
  failed: number;
  error?: string;
}> {
  return runSyncCycle(bookId, false);
}

export function scheduleSync(bookId: string) {
  stopSync();

  syncTimer = setInterval(() => {
    runSyncCycle(bookId, true);
  }, SYNC_INTERVAL) as unknown as number;

  networkChangeHandler = (res: any) => {
    if (res.isConnected) {
      runSyncCycle(bookId, true);
    }
  };
  uni.onNetworkStatusChange(networkChangeHandler);
}

export function stopSync() {
  if (syncTimer) {
    clearInterval(syncTimer);
    syncTimer = null;
  }
  if (networkChangeHandler) {
    uni.offNetworkStatusChange(networkChangeHandler);
    networkChangeHandler = null;
  }
}
