<template>
  <view class="cat-tx-popup-wrapper">
    <wd-popup
      :model-value="visible"
      position="bottom"
      :z-index="200"
      custom-class="editor-popup"
      custom-style="background: transparent;"
      @update:model-value="onPopupUpdate"
      @close="onClose"
    >
      <view v-if="category" class="cat-tx-sheet">
        <view class="sheet-grabber" />

        <view class="sheet-header">
          <view class="sheet-header-left">
            <view
              class="sheet-cat-badge"
              :style="{ background: category.color }"
            >
              <text>{{ category.icon }}</text>
            </view>
            <view class="sheet-title-wrap">
              <text class="sheet-title">{{ category.name }}</text>
              <text class="sheet-subtitle"
                >{{ periodLabel }} · {{ displayCount }} 笔</text
              >
            </view>
          </view>
          <view class="sheet-close" @click="onClose">
            <wd-icon name="close" size="26rpx" color="var(--text-tertiary)" />
          </view>
        </view>

        <view class="sheet-summary-bar">
          <view class="summary-left">
            <text class="summary-label">{{
              category.type === 1 ? "分类收入合计" : "分类支出合计"
            }}</text>
            <text class="summary-percent">占比 {{ category.percent }}%</text>
          </view>
          <text
            class="summary-total tabular"
            :class="category.type === 1 ? 'income' : 'expense'"
          >
            {{ category.type === 1 ? "+" : "-" }}¥{{ formatCents(displayTotal) }}
          </text>
        </view>

        <scroll-view
          scroll-y
          class="sheet-scroll"
          :lower-threshold="80"
          @scrolltolower="loadMore"
        >
          <view v-if="loading && items.length === 0" class="state-box">
            <wd-icon name="loading" size="48rpx" color="var(--text-tertiary)" />
            <text class="state-text">正在加载账单...</text>
          </view>

          <view v-else-if="items.length === 0" class="state-box">
            <wd-icon name="book" size="56rpx" color="var(--text-tertiary)" />
            <text class="state-text">暂无相关账单明细</text>
          </view>

          <view v-else class="bill-groups">
            <view v-for="day in dayGroups" :key="day.date" class="day-group">
              <view class="day-header">
                <view class="day-info">
                  <text class="day-date">{{ formatGroupDate(day.date) }}</text>
                  <text class="day-weekday">{{ formatWeekday(day.date) }}</text>
                </view>
                <text
                  class="day-subtotal tabular"
                  :class="category.type === 1 ? 'income' : 'expense'"
                >
                  {{ category.type === 1 ? "+" : "-"
                  }}{{ formatCents(day.total) }}
                </text>
              </view>

              <view
                v-for="tx in day.items"
                :key="tx.id"
                class="tx-row"
              >
                <view class="tx-row-left">
                  <text
                    class="tx-row-title"
                    :class="{ 'is-fallback': !tx.remark }"
                  >
                    {{ tx.remark || category.name }}
                  </text>
                  <view class="tx-row-meta">
                    <text class="tx-row-time tabular">{{
                      formatTxTime(tx.trans_time)
                    }}</text>
                    <text
                      v-if="tx.sync_status === 'pending'"
                      class="tx-sync-badge tx-sync-pending"
                      >待同步</text
                    >
                    <text
                      v-else-if="tx.sync_status === 'failed'"
                      class="tx-sync-badge tx-sync-failed"
                      >同步失败</text
                    >
                  </view>
                </view>
                <view class="tx-row-right">
                  <text
                    class="tx-row-amount tabular"
                    :class="tx.type === 1 ? 'income' : 'expense'"
                  >
                    {{ tx.type === 1 ? "+" : "-" }}{{ formatCents(tx.amount) }}
                  </text>
                </view>
              </view>
            </view>

            <view v-if="loading && items.length > 0" class="list-footer">
              <text class="footer-text">正在加载更多...</text>
            </view>
            <view v-else-if="!hasMore" class="list-footer">
              <text class="footer-text">已加载全部账单</text>
            </view>
          </view>
        </scroll-view>
      </view>
    </wd-popup>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { searchTransactions, type Transaction } from "@/api/common";
import {
  useTransactions,
  type LocalTransaction,
} from "@/stores/transactionStore";
import { formatCents, formatDayHeader, formatWeekday } from "@/utils/format";
import { isSameId } from "@/types/domain";

export interface CategoryPopupTarget {
  category_id: string;
  name: string;
  icon: string;
  color: string;
  amount: number;
  count: number;
  percent: string;
  type: number;
}

const PAGE_SIZE = 50;

const props = defineProps<{
  visible: boolean;
  category: CategoryPopupTarget | null;
  bookId: string;
  queryMode: "month" | "year";
  year: number;
  month: number;
}>();

const emit = defineEmits<{
  (e: "update:visible", value: boolean): void;
  (e: "close"): void;
}>();

const { transactions: localTransactions } = useTransactions();

const items = ref<LocalTransaction[]>([]);
const serverTotal = ref<number | null>(null);
const page = ref(1);
const hasMore = ref(false);
const loading = ref(false);
const usingLocalFallback = ref(false);

let loadSeq = 0;

const periodLabel = computed(() =>
  props.queryMode === "year"
    ? `${props.year}年`
    : `${props.year}年${props.month}月`,
);

const dateRange = computed(() => {
  if (props.queryMode === "year") {
    return {
      dateFrom: `${props.year}-01-01`,
      dateTo: `${props.year}-12-31`,
      prefix: `${props.year}`,
    };
  }
  const mm = String(props.month).padStart(2, "0");
  const lastDay = String(new Date(props.year, props.month, 0).getDate()).padStart(
    2,
    "0",
  );
  return {
    dateFrom: `${props.year}-${mm}-01`,
    dateTo: `${props.year}-${mm}-${lastDay}`,
    prefix: `${props.year}-${mm}`,
  };
});

const displayCount = computed(() => {
  if (usingLocalFallback.value) return items.value.length;
  if (serverTotal.value !== null) {
    return Math.max(serverTotal.value, items.value.length);
  }
  return props.category?.count ?? items.value.length;
});

const displayTotal = computed(() => {
  if (props.category) return props.category.amount;
  return items.value.reduce((sum, tx) => sum + tx.amount, 0);
});

const dayGroups = computed(() => {
  const map = new Map<
    string,
    { date: string; total: number; items: LocalTransaction[] }
  >();
  for (const tx of items.value) {
    const dateKey = (tx.trans_time || "").substring(0, 10) || "未知日期";
    let group = map.get(dateKey);
    if (!group) {
      group = { date: dateKey, total: 0, items: [] };
      map.set(dateKey, group);
    }
    group.items.push(tx);
    group.total += tx.amount;
  }
  return Array.from(map.values()).sort((a, b) => b.date.localeCompare(a.date));
});

function matchesCategory(
  txCategoryId: string | undefined,
  targetCategoryId: string,
): boolean {
  const normalizedTx = txCategoryId || "0";
  const normalizedTarget = targetCategoryId || "0";
  return isSameId(normalizedTx, normalizedTarget);
}

function getLocalMatches(onlyUnsynced: boolean): LocalTransaction[] {
  if (!props.category) return [];
  const { prefix } = dateRange.value;
  const targetCatId = props.category.category_id;
  const targetType = props.category.type;
  const matched: LocalTransaction[] = [];

  for (const tx of localTransactions.value) {
    if (tx.deleted === 1) continue;
    if (!isSameId(tx.book_id, props.bookId)) continue;
    if (tx.type !== targetType) continue;
    if (!matchesCategory(tx.category_id, targetCatId)) continue;
    if (!tx.trans_time || !tx.trans_time.startsWith(prefix)) continue;
    if (onlyUnsynced && tx.sync_status === "synced") continue;
    matched.push(tx);
  }

  return matched.sort((a, b) =>
    (b.trans_time || "").localeCompare(a.trans_time || ""),
  );
}

function toLocalTx(tx: Transaction): LocalTransaction {
  const now = tx.trans_time || "";
  return {
    id: String(tx.id),
    server_id: String(tx.id),
    book_id: String(tx.book_id),
    type: tx.type,
    amount: tx.amount,
    account_id: String(tx.account_id || "1"),
    to_account_id: tx.to_account_id ? String(tx.to_account_id) : undefined,
    category_id: tx.category_id ? String(tx.category_id) : "0",
    remark: tx.remark || "",
    trans_time: now,
    sync_status: "synced",
    deleted: 0,
    created_at: now,
    updated_at: now,
  };
}

function mergeWithUnsynced(serverList: LocalTransaction[]): LocalTransaction[] {
  const unsynced = getLocalMatches(true);
  if (unsynced.length === 0) return serverList;
  const merged = [...serverList];
  for (const localTx of unsynced) {
    const idx = merged.findIndex(
      (s) =>
        isSameId(s.id, localTx.id) ||
        (localTx.server_id && isSameId(s.id, localTx.server_id)),
    );
    if (idx !== -1) {
      merged[idx] = localTx;
    } else {
      merged.push(localTx);
    }
  }
  return merged.sort((a, b) =>
    (b.trans_time || "").localeCompare(a.trans_time || ""),
  );
}

async function fetchPage(reset: boolean) {
  if (!props.visible || !props.category || !props.bookId) return;
  if (loading.value && !reset) return;

  const seq = ++loadSeq;
  if (reset) {
    page.value = 1;
    items.value = [];
    serverTotal.value = null;
    hasMore.value = false;
    usingLocalFallback.value = false;
  }

  loading.value = true;
  try {
    const { dateFrom, dateTo } = dateRange.value;
    const res = await searchTransactions({
      book_id: props.bookId,
      type: props.category.type,
      category_id: props.category.category_id,
      date_from: dateFrom,
      date_to: dateTo,
      page: page.value,
      size: PAGE_SIZE,
    });
    if (seq !== loadSeq) return;

    const fetched = (res?.list || []).map(toLocalTx);
    const total = Number(res?.total ?? fetched.length);
    serverTotal.value = total;

    if (reset) {
      const merged = mergeWithUnsynced(fetched);
      if (merged.length === 0 && (props.category.count ?? 0) > 0) {
        const localAll = getLocalMatches(false);
        if (localAll.length > 0) {
          usingLocalFallback.value = true;
          items.value = localAll;
          hasMore.value = false;
          return;
        }
      }
      items.value = merged;
    } else {
      const existingIds = new Set(items.value.map((x) => String(x.id)));
      const nextChunk = fetched.filter((x) => !existingIds.has(String(x.id)));
      items.value = [...items.value, ...nextChunk];
    }

    hasMore.value = page.value * PAGE_SIZE < total && fetched.length > 0;
  } catch {
    if (seq !== loadSeq) return;
    if (reset) {
      usingLocalFallback.value = true;
      items.value = getLocalMatches(false);
      hasMore.value = false;
    }
  } finally {
    if (seq === loadSeq) {
      loading.value = false;
    }
  }
}

function loadMore() {
  if (loading.value || !hasMore.value || usingLocalFallback.value) return;
  page.value += 1;
  fetchPage(false);
}

function formatGroupDate(dateStr: string): string {
  if (props.queryMode === "year" && /^\d{4}-\d{2}-\d{2}$/.test(dateStr)) {
    const [y, m, d] = dateStr.split("-");
    return `${y}年${Number(m)}月${Number(d)}日`;
  }
  return formatDayHeader(dateStr);
}

function formatTxTime(transTime?: string): string {
  if (!transTime) return "";
  const normalized = transTime.replace("T", " ").trim();
  const parts = normalized.split(" ");
  if (parts.length >= 2 && parts[1]) {
    return parts[1].slice(0, 5);
  }
  return parts[0] || "";
}

function onClose() {
  emit("update:visible", false);
  emit("close");
}

function onPopupUpdate(val: boolean) {
  if (!val) {
    onClose();
  }
}

watch(
  () => [
    props.visible,
    props.category?.category_id,
    props.category?.type,
    props.bookId,
    props.queryMode,
    props.year,
    props.month,
  ],
  ([visible]) => {
    if (visible && props.category) {
      fetchPage(true);
    } else if (!visible) {
      loadSeq += 1;
    }
  },
  { immediate: true },
);
</script>

<style lang="scss" scoped>
.cat-tx-sheet {
  background: var(--bg-secondary);
  border-top: 1rpx solid var(--border-subtle);
  border-radius: 44rpx 44rpx 0 0;
  padding: 0 28rpx calc(20rpx + var(--safe-area-bottom, 0px));
  box-shadow: 0 -16rpx 60rpx rgba(0, 0, 0, 0.14);
  display: flex;
  flex-direction: column;
  max-height: 56vh;
  transition: background-color 0.2s var(--spring-default);
}

.sheet-grabber {
  width: 68rpx;
  height: 8rpx;
  border-radius: 999rpx;
  background: var(--color-handle);
  margin: 14rpx auto 8rpx;
  opacity: 0.85;
  flex-shrink: 0;
}

.sheet-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4rpx 4rpx 14rpx;
  flex-shrink: 0;
}

.sheet-header-left {
  display: flex;
  align-items: center;
  gap: 18rpx;
  min-width: 0;
  flex: 1;
}

.sheet-cat-badge {
  width: 64rpx;
  height: 64rpx;
  border-radius: 20rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;

  text {
    font-size: 30rpx;
    line-height: 1;
  }
}

.sheet-title-wrap {
  display: flex;
  flex-direction: column;
  gap: 4rpx;
  min-width: 0;
}

.sheet-title {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--text-primary);
  letter-spacing: -0.3rpx;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sheet-subtitle {
  font-size: 24rpx;
  color: var(--text-tertiary);
  font-variant-numeric: tabular-nums;
}

.sheet-close {
  width: 56rpx;
  height: 56rpx;
  border-radius: 50%;
  background: var(--bg-tertiary);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  cursor: pointer;
  transition:
    transform 0.15s var(--spring-default),
    background-color 0.15s;

  &:active {
    transform: scale(0.9);
  }
}

.sheet-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--bg-input-filled);
  border: 1rpx solid var(--border-subtle);
  border-radius: 20rpx;
  padding: 14rpx 22rpx;
  margin-bottom: 12rpx;
  flex-shrink: 0;
}

.summary-left {
  display: flex;
  align-items: center;
  gap: 14rpx;
}

.summary-label {
  font-size: 24rpx;
  color: var(--text-tertiary);
  font-weight: 500;
}

.summary-percent {
  font-size: 22rpx;
  color: var(--text-secondary);
  background: var(--bg-secondary);
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  font-variant-numeric: tabular-nums;
}

.summary-total {
  font-size: 32rpx;
  font-weight: 700;
  letter-spacing: -0.3rpx;

  &.expense {
    color: var(--color-expense);
  }
  &.income {
    color: var(--color-income);
  }
}

.sheet-scroll {
  max-height: 36vh;

  :deep(.uni-scroll-view) {
    max-height: 36vh;
  }
}

.state-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 14rpx;
  padding: 56rpx 32rpx;

  .state-text {
    font-size: 26rpx;
    color: var(--text-tertiary);
  }
}

.bill-groups {
  padding-bottom: 4rpx;
}

.day-group {
  margin-bottom: 12rpx;
  background: var(--bg-input-filled);
  border: 1rpx solid var(--border-subtle);
  border-radius: 22rpx;
  overflow: hidden;
}

.day-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14rpx 22rpx 10rpx;
  border-bottom: 1rpx solid var(--border-subtle);
}

.day-info {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.day-date {
  font-size: 24rpx;
  font-weight: 600;
  color: var(--text-secondary);
}

.day-weekday {
  font-size: 22rpx;
  color: var(--text-tertiary);
}

.day-subtotal {
  font-size: 24rpx;
  font-weight: 600;

  &.expense {
    color: var(--color-expense);
  }
  &.income {
    color: var(--color-income);
  }
}

.tx-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
  padding: 16rpx 22rpx;
  border-top: 1rpx solid var(--border-subtle);

  &:first-of-type {
    border-top: none;
  }
}

.tx-row-left {
  display: flex;
  flex-direction: column;
  gap: 6rpx;
  min-width: 0;
  flex: 1;
}

.tx-row-title {
  font-size: 28rpx;
  font-weight: 500;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;

  &.is-fallback {
    color: var(--text-secondary);
  }
}

.tx-row-meta {
  display: flex;
  align-items: center;
  gap: 12rpx;
}

.tx-row-time {
  font-size: 22rpx;
  color: var(--text-tertiary);
}

.tx-sync-badge {
  font-size: 20rpx;
  padding: 2rpx 10rpx;
  border-radius: 999rpx;
}

.tx-sync-pending {
  color: var(--color-warning);
  background: rgba(255, 149, 0, 0.12);
}

.tx-sync-failed {
  color: var(--color-expense);
  background: var(--color-expense-bg);
}

.tx-row-right {
  display: flex;
  align-items: center;
  gap: 8rpx;
  flex-shrink: 0;
}

.tx-row-amount {
  font-size: 30rpx;
  font-weight: 700;

  &.expense {
    color: var(--color-expense);
  }
  &.income {
    color: var(--color-income);
  }
}

.tabular {
  font-variant-numeric: tabular-nums;
}

.list-footer {
  display: flex;
  justify-content: center;
  padding: 10rpx 0 4rpx;

  .footer-text {
    font-size: 22rpx;
    color: var(--text-tertiary);
  }
}
</style>
