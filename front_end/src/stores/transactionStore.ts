import { shallowRef, triggerRef } from "vue";
import { getScopedItem, setScopedItem, removeScopedItem } from "@/utils/storage";
import {
  isSameId,
  type AmountFen,
  type SnowflakeId,
  type SyncStatus,
} from "@/types/domain";

export interface LocalTransaction {
  id: SnowflakeId;
  server_id?: SnowflakeId;
  book_id: SnowflakeId;
  type: number;
  amount: AmountFen;
  account_id: SnowflakeId;
  to_account_id?: SnowflakeId;
  category_id?: SnowflakeId;
  remark?: string;
  trans_time: string;
  sync_status: SyncStatus;
  deleted: number;
  created_at: string;
  updated_at: string;
}

const STORAGE_KEY = "local_transactions";

let nextLocalId = -1;
// shallowRef 避免对成百上千条账单对象建立深层 Proxy，所有变更通过不可变替换或 triggerRef 触发更新
const transactions = shallowRef<LocalTransaction[]>([]);

function recalculateNextLocalId(list: LocalTransaction[]) {
  let minId = 0;
  for (let i = 0; i < list.length; i++) {
    const idStr = String(list[i].id);
    if (idStr.startsWith("-")) {
      const n = Number(idStr);
      if (!Number.isNaN(n) && n < minId) {
        minId = n;
      }
    }
  }
  nextLocalId = minId < 0 ? minId - 1 : -1;
}

/**
 * 直接用内存数组回填 Store（避免同步写盘后立刻 JSON.parse 二次解析）
 */
export function hydrateTransactions(list: LocalTransaction[]) {
  const safeList = Array.isArray(list) ? list : [];
  transactions.value = safeList;
  recalculateNextLocalId(safeList);
}

export function loadTransactions() {
  try {
    const list = getScopedItem<LocalTransaction[]>(STORAGE_KEY, []);
    hydrateTransactions(Array.isArray(list) ? list : []);
  } catch {
    transactions.value = [];
  }
}

function persist() {
  setScopedItem(STORAGE_KEY, transactions.value);
}

export function addTransaction(data: {
  id?: SnowflakeId;
  server_id?: SnowflakeId;
  book_id: SnowflakeId;
  type: number;
  amount: AmountFen;
  account_id: SnowflakeId;
  to_account_id?: SnowflakeId;
  category_id?: SnowflakeId;
  remark?: string;
  trans_time: string;
  sync_status?: SyncStatus;
  created_at?: string;
  updated_at?: string;
}): LocalTransaction {
  const now = new Date().toISOString();
  const txId =
    data.id || (data.server_id ? String(data.server_id) : String(nextLocalId--));
  const tx: LocalTransaction = {
    book_id: String(data.book_id),
    type: data.type,
    amount: data.amount,
    account_id: String(data.account_id),
    to_account_id: data.to_account_id ? String(data.to_account_id) : undefined,
    category_id:
      data.category_id != null ? String(data.category_id) : undefined,
    remark: data.remark,
    trans_time: data.trans_time,
    id: txId,
    server_id: data.server_id ? String(data.server_id) : undefined,
    sync_status: data.sync_status || "pending",
    deleted: 0,
    created_at: data.created_at || now,
    updated_at: data.updated_at || now,
  };
  transactions.value = [tx, ...transactions.value];
  persist();
  return tx;
}

export function updateTransaction(
  id: SnowflakeId,
  data: Partial<
    Pick<
      LocalTransaction,
      | "amount"
      | "category_id"
      | "to_account_id"
      | "account_id"
      | "remark"
      | "trans_time"
      | "type"
      | "sync_status"
    >
  >,
) {
  const list = transactions.value;
  const idx = list.findIndex((t) => isSameId(t.id, id));
  if (idx === -1) return;
  const next = list.slice();
  next[idx] = {
    ...list[idx],
    ...data,
    sync_status: data.sync_status || "pending",
    updated_at: new Date().toISOString(),
  };
  transactions.value = next;
  persist();
}

export function deleteTransaction(id: SnowflakeId, hard = false) {
  const list = transactions.value;
  const idx = list.findIndex((t) => isSameId(t.id, id));
  if (idx === -1) return;
  const tx = list[idx];
  const next = list.slice();
  // 若显式指定硬删除（如在线删除已成功）或未落库的本地临时记录，直接物理移除
  if (hard || !tx.server_id) {
    next.splice(idx, 1);
  } else {
    next[idx] = {
      ...tx,
      deleted: 1,
      sync_status: "pending",
      updated_at: new Date().toISOString(),
    };
  }
  transactions.value = next;
  persist();
}

export function markSynced(localId: SnowflakeId, serverId: SnowflakeId) {
  const list = transactions.value;
  const idx = list.findIndex((t) => isSameId(t.id, localId));
  if (idx === -1) return;
  const next = list.slice();
  next[idx] = {
    ...list[idx],
    sync_status: "synced",
    server_id: String(serverId),
    deleted: 0,
  };
  transactions.value = next;
  persist();
}

export function getTransactionsByDate(): Map<
  string,
  { income: number; expense: number; items: LocalTransaction[] }
> {
  const map = new Map<
    string,
    { income: number; expense: number; items: LocalTransaction[] }
  >();
  for (const tx of transactions.value) {
    if (tx.deleted === 1) continue;
    const dateKey = tx.trans_time.substring(0, 10);
    let group = map.get(dateKey);
    if (!group) {
      group = { income: 0, expense: 0, items: [] };
      map.set(dateKey, group);
    }
    group.items.push(tx);
    if (tx.type === 1) {
      group.income += tx.amount;
    } else if (tx.type === 0) {
      group.expense += tx.amount;
    } else {
      group.income += tx.amount;
      group.expense += tx.amount;
    }
  }
  return map;
}

export function getPendingTransactions(): LocalTransaction[] {
  return transactions.value.filter(
    (t) => t.sync_status === "pending" && t.deleted === 0,
  );
}

export function getPendingDeletes(): LocalTransaction[] {
  return transactions.value.filter(
    (t) =>
      t.sync_status === "pending" && t.deleted === 1 && t.server_id != null,
  );
}

export function resetTransactionStore() {
  transactions.value = [];
  nextLocalId = -1;
  triggerRef(transactions);
}

export function clearTransactions() {
  resetTransactionStore();
  removeScopedItem(STORAGE_KEY);
}

export function useTransactions() {
  return {
    transactions,
    load: loadTransactions,
    hydrate: hydrateTransactions,
    add: addTransaction,
    update: updateTransaction,
    delete: deleteTransaction,
    markSynced,
    getByDate: getTransactionsByDate,
    getPending: getPendingTransactions,
    getPendingDeletes,
    reset: resetTransactionStore,
    clear: clearTransactions,
  };
}
