<template>
  <view class="transaction-editor-wrapper">
    <wd-popup
      :model-value="visible"
      position="bottom"
      :z-index="500"
      custom-class="editor-popup"
      custom-style="background: transparent;"
      @update:model-value="$emit('close')"
      @close="$emit('close')"
    >
      <view class="editor">
        <view class="sheet-grabber" />

        <view class="editor-header">
          <text class="editor-title">{{
            editId != null ? "编辑账单" : "记一笔"
          }}</text>
          <view class="editor-close" @click="$emit('close')">
            <wd-icon name="close" size="26rpx" color="var(--text-tertiary)" />
          </view>
        </view>

        <view class="type-tabs">
          <view
            v-for="tab in typeTabs"
            :key="tab.value"
            class="type-tab"
            :class="{ active: currentType === tab.value }"
            @click="onTypeChange(tab.value)"
          >
            <text>{{ tab.label }}</text>
          </view>
        </view>

        <view class="category-area">
          <CategorySlider
            v-model="selectedCategory"
            :categories="currentCategories"
          />
        </view>

        <view class="amount-area">
          <text class="amount-number">{{ rawInput || "0" }}</text>
        </view>

        <view class="meta-row">
          <view class="meta-btn" @click="showDatePicker = true">
            <wd-icon name="calendar" size="28rpx" color="var(--color-primary)" />
            <text class="meta-text">{{ transDate }}</text>
          </view>
          <view class="remark-trigger" @click="openRemarkModal">
            <text
              class="remark-trigger-text"
              :class="{ 'is-placeholder': !remark }"
            >
              {{ remark || "添加备注..." }}
            </text>
            <view
              v-if="remark"
              class="remark-clear-btn"
              @click.stop="clearRemark"
            >
              <wd-icon
                name="close-circle"
                size="30rpx"
                color="var(--text-tertiary)"
              />
            </view>
          </view>
        </view>

        <NumberKeyboard @keyPress="onKeyPress" @keyLongPress="onKeyLongPress" />
      </view>
    </wd-popup>

    <!-- 顶部悬浮备注输入浮层：位于屏幕上方安全区 + adjust-position=false，避免真机软键盘把整个页面顶起 -->
    <view
      v-if="showRemarkModal"
      class="remark-overlay"
      @click="confirmRemark"
      @touchmove.stop.prevent
    >
      <view class="remark-card" @click.stop>
        <view class="remark-card-header">
          <view class="remark-card-title-row">
            <text class="remark-card-title">添加备注</text>
            <text v-if="remarkContextText" class="remark-card-context">{{
              remarkContextText
            }}</text>
          </view>
          <text class="remark-card-count tabular">{{
            `${remarkDraft.length}/${REMARK_MAX_LENGTH}`
          }}</text>
        </view>

        <view class="remark-input-box">
          <input
            v-model="remarkDraft"
            class="remark-native-input"
            type="text"
            :maxlength="REMARK_MAX_LENGTH"
            :focus="remarkInputFocused"
            :adjust-position="false"
            :hold-keyboard="false"
            confirm-type="done"
            placeholder="写点备注，方便日后查找..."
            placeholder-class="remark-native-placeholder"
            @confirm="confirmRemark"
            @blur="remarkInputFocused = false"
          />
          <view
            v-if="remarkDraft"
            class="remark-draft-clear"
            @click.stop="remarkDraft = ''"
          >
            <wd-icon
              name="close-circle"
              size="32rpx"
              color="var(--text-tertiary)"
            />
          </view>
        </view>

        <view class="remark-card-actions">
          <view class="remark-action-btn cancel-btn" @click="cancelRemark">
            <text>取消</text>
          </view>
          <view class="remark-action-btn confirm-btn" @click="confirmRemark">
            <text>完成</text>
          </view>
        </view>
      </view>
    </view>

    <wd-datetime-picker
      v-model="transTimestamp"
      v-model:visible="showDatePicker"
      type="date"
      title="选择日期"
      :z-index="600"
    />

    <wd-action-sheet
      v-model="showSaveSheet"
      :actions="saveActions"
      cancel-text="取消"
      :z-index="1200"
      custom-class="save-action-sheet"
      @select="onSelectSaveAction"
      @cancel="showSaveSheet = false"
    />
  </view>
</template>

<script setup lang="ts">
import { ref, computed, watch, onBeforeUnmount } from "vue";
import NumberKeyboard from "@/components/NumberKeyboard.vue";
import CategorySlider from "@/components/CategorySlider.vue";
import { useTransactions } from "@/stores/transactionStore";
import { useCategories } from "@/stores/categoryStore";
import {
  timestampToDateStr,
  yuanToCents,
  formatCents,
  MAX_AMOUNT_YUAN,
} from "@/utils/format";
import {
  createTransaction as apiCreateTransaction,
  updateTransaction as apiUpdateTransaction,
} from "@/api/common";

const { add, update } = useTransactions();
const { categories } = useCategories();

const props = defineProps<{
  visible: boolean;
  bookId: string;
  editData?: {
    id: string;
    type: number;
    amount: number;
    category_id?: string;
    account_id?: string;
    to_account_id?: string;
    remark?: string;
    trans_time?: string;
  } | null;
}>();

const emit = defineEmits<{
  close: [];
  saved: [];
}>();

const typeTabs = [
  { label: "支出", value: 0 },
  { label: "收入", value: 1 },
];

const REMARK_MAX_LENGTH = 200;

const currentType = ref(0);
// 最后一步运算数暂存
const inputBuffer = ref("");
// 历史运算数数组
const expressionParts = ref<string[]>([]);
const selectedCategory = ref("");
const remark = ref("");
const showRemarkModal = ref(false);
const remarkDraft = ref("");
const remarkInputFocused = ref(false);
let remarkFocusTimer: ReturnType<typeof setTimeout> | null = null;
const transTimestamp = ref(Date.now());
const transDate = computed(() => timestampToDateStr(transTimestamp.value));
const showDatePicker = ref(false);

const currentCategories = computed(() =>
  (categories.value[currentType.value] || []).filter((c) => c.visible !== 0),
);

const remarkContextText = computed(() => {
  const cat = currentCategories.value.find(
    (c) => String(c.id) === String(selectedCategory.value),
  );
  const amount = evalExpression();
  const parts: string[] = [];
  if (cat?.name) parts.push(cat.name);
  if (amount > 0) parts.push(`¥${formatCents(yuanToCents(amount))}`);
  return parts.join(" · ");
});

function clearRemarkFocusTimer() {
  if (remarkFocusTimer !== null) {
    clearTimeout(remarkFocusTimer);
    remarkFocusTimer = null;
  }
}

function hideSoftKeyboard() {
  try {
    if (typeof uni !== "undefined" && typeof uni.hideKeyboard === "function") {
      uni.hideKeyboard();
    }
  } catch {
    // 忽略非真机环境不支持 hideKeyboard 的情况
  }
}

function openRemarkModal() {
  clearRemarkFocusTimer();
  remarkDraft.value = remark.value;
  remarkInputFocused.value = false;
  showRemarkModal.value = true;
  // 等待顶部浮层完成布局后再聚焦，确保真机系统测得输入框位于屏幕上方安全区而非底部
  remarkFocusTimer = setTimeout(() => {
    remarkFocusTimer = null;
    if (showRemarkModal.value) {
      remarkInputFocused.value = true;
    }
  }, 50);
}

function closeRemarkModal() {
  clearRemarkFocusTimer();
  remarkInputFocused.value = false;
  showRemarkModal.value = false;
  hideSoftKeyboard();
}

function cancelRemark() {
  closeRemarkModal();
}

function confirmRemark() {
  remark.value = remarkDraft.value.trim();
  closeRemarkModal();
}

function clearRemark() {
  remark.value = "";
}

onBeforeUnmount(() => {
  clearRemarkFocusTimer();
});

const rawInput = computed(() => {
  if (!inputBuffer.value && expressionParts.value.length === 0) return "";
  if (expressionParts.value.length === 0) return inputBuffer.value;
  return (
    expressionParts.value.join("") +
    (inputBuffer.value ? " " + inputBuffer.value : "")
  );
});

function evalExpression(): number {
  if (expressionParts.value.length === 0) {
    return parseFloat(inputBuffer.value) || 0;
  }
  const parts = [...expressionParts.value];
  if (inputBuffer.value) {
    parts.push(inputBuffer.value);
  }
  let result = parseFloat(parts[0]) || 0;
  for (let i = 1; i < parts.length; i += 2) {
    const op = parts[i];
    const num = parseFloat(parts[i + 1]) || 0;
    if (op === "+") result += num;
    else if (op === "-") result -= num;
  }
  return Math.round(result * 100) / 100;
}

// 虚拟按键事件
const onKeyPress = (key: string) => {
  // 保存
  if (key === "save") {
    handleSave(false);
    return;
  }
  // 清空
  if (key === "clear") {
    inputBuffer.value = "";
    expressionParts.value = [];
    return;
  }
  // 删除一项
  if (key === "backspace") {
    if (inputBuffer.value.length > 0) {
      inputBuffer.value = inputBuffer.value.slice(0, -1);
    } else if (expressionParts.value.length > 0) {
      inputBuffer.value = expressionParts.value.pop()!;
    }
    return;
  }
  // 加减
  if (["+", "-"].includes(key)) {
    if (inputBuffer.value) {
      expressionParts.value.push(inputBuffer.value);
      expressionParts.value.push(key);
      inputBuffer.value = "";
    } else if (expressionParts.value.length > 0) {
      expressionParts.value[expressionParts.value.length - 1] = key;
    }
    return;
  }
  // 小数点
  if (key === ".") {
    if (inputBuffer.value.includes(".")) return;
    if (!inputBuffer.value) {
      inputBuffer.value = "0.";
    } else {
      inputBuffer.value += ".";
    }
    return;
  }
  // 小数位最多限制 2 位
  if (inputBuffer.value.includes(".")) {
    const dec = inputBuffer.value.split(".")[1];
    if (dec && dec.length >= 2) return;
  } else {
    // 整数位限制不超过 8 位（最大支持 2000 万元）
    if (inputBuffer.value.length >= 8) return;
  }
  inputBuffer.value += key;
};

const showSaveSheet = ref(false);

const saveActions = computed(() => [
  {
    name: "保存并关闭",
    color: "var(--text-primary)",
  },
  {
    name: "保存并再记一笔",
    color: "var(--color-primary)",
  },
]);

// 长按保存键：弹出 ActionSheet
const onKeyLongPress = (key: string) => {
  if (key !== "save") return;
  const amount = evalExpression();
  if (amount <= 0) {
    uni.showToast({ title: "请输入金额", icon: "none" });
    return;
  }
  if (amount > MAX_AMOUNT_YUAN) {
    uni.showToast({
      title: "单笔金额不能超过 2000 万元",
      icon: "none",
    });
    return;
  }
  showSaveSheet.value = true;
};

const onSelectSaveAction = ({ index }: { index: number }) => {
  showSaveSheet.value = false;
  if (index === 0) {
    handleSave(false);
  } else if (index === 1) {
    handleSave(true);
  }
};

const onTypeChange = (type: number) => {
  currentType.value = type;
  const cats = categories.value[type];
  selectedCategory.value = cats.length > 0 ? cats[0].id : "";
};

const resetInput = () => {
  inputBuffer.value = "";
  expressionParts.value = [];
  remark.value = "";
};

const editId = ref<string | null>(null);

const handleSave = async (keepOpen: boolean) => {
  const amount = evalExpression();
  if (amount <= 0) {
    uni.showToast({ title: "请输入金额", icon: "none" });
    return;
  }
  if (amount > MAX_AMOUNT_YUAN) {
    uni.showToast({
      title: "单笔金额不能超过 2000 万元",
      icon: "none",
    });
    return;
  }

  const amountCents = yuanToCents(amount);
  const now = new Date();
  const hh = String(now.getHours()).padStart(2, "0");
  const mm = String(now.getMinutes()).padStart(2, "0");
  const ss = String(now.getSeconds()).padStart(2, "0");
  const transTime = transDate.value + `T${hh}:${mm}:${ss}`;

  const accountId = "1";

  let isOfflineFallback = false;

  if (editId.value != null) {
    const isServerRecord = !String(editId.value).startsWith("-");
    if (isServerRecord) {
      try {
        await apiUpdateTransaction(String(editId.value), {
          book_id: props.bookId,
          type: currentType.value,
          amount: amountCents,
          account_id: accountId,
          category_id: selectedCategory.value,
          remark: remark.value || undefined,
          trans_time: transTime,
        });
        update(editId.value, {
          type: currentType.value,
          amount: amountCents,
          category_id: selectedCategory.value,
          account_id: accountId,
          remark: remark.value || undefined,
          trans_time: transTime,
          sync_status: "synced",
        });
      } catch (e) {
        console.warn("apiUpdateTransaction offline fallback:", e);
        isOfflineFallback = true;
        update(editId.value, {
          type: currentType.value,
          amount: amountCents,
          category_id: selectedCategory.value,
          account_id: accountId,
          remark: remark.value || undefined,
          trans_time: transTime,
          sync_status: "pending",
        });
      }
    } else {
      update(editId.value, {
        type: currentType.value,
        amount: amountCents,
        category_id: selectedCategory.value,
        account_id: accountId,
        remark: remark.value || undefined,
        trans_time: transTime,
        sync_status: "pending",
      });
    }
  } else {
    try {
      const res = await apiCreateTransaction({
        book_id: props.bookId,
        type: currentType.value,
        amount: amountCents,
        account_id: accountId,
        category_id: selectedCategory.value,
        remark: remark.value || undefined,
        trans_time: transTime,
      });
      const serverId = String((res as any)?.id || (res as any)?.data?.id || "");
      if (serverId) {
        add({
          id: serverId,
          server_id: serverId,
          book_id: props.bookId,
          type: currentType.value,
          amount: amountCents,
          account_id: accountId,
          category_id: selectedCategory.value,
          remark: remark.value || undefined,
          trans_time: transTime,
          sync_status: "synced",
        });
      } else {
        throw new Error("Missing server id");
      }
    } catch (e) {
      console.warn("apiCreateTransaction offline fallback:", e);
      isOfflineFallback = true;
      add({
        book_id: props.bookId,
        type: currentType.value,
        amount: amountCents,
        account_id: accountId,
        category_id: selectedCategory.value,
        remark: remark.value || undefined,
        trans_time: transTime,
        sync_status: "pending",
      });
    }
  }

  uni.vibrateShort();

  if (keepOpen) {
    editId.value = null;
    resetInput();
    uni.showToast({
      title: isOfflineFallback ? "网络不佳，已暂存本地" : "已保存，继续记",
      icon: isOfflineFallback ? "none" : "success",
    });
  } else {
    uni.showToast({
      title: isOfflineFallback ? "网络不佳，已暂存本地" : "记账成功",
      icon: isOfflineFallback ? "none" : "success",
    });
    emit("saved");
    emit("close");
  }
};

watch(
  () => props.visible,
  (val) => {
    clearRemarkFocusTimer();
    remarkInputFocused.value = false;
    showRemarkModal.value = false;
    if (val) {
      resetInput();
      showDatePicker.value = false;

      if (props.editData) {
        editId.value = props.editData.id;
        currentType.value = props.editData.type;
        selectedCategory.value =
          props.editData.category_id ||
          categories.value[props.editData.type]?.[0]?.id ||
          "";
        if (props.editData.amount > 0) {
          inputBuffer.value = String(props.editData.amount / 100);
        }
        remark.value = props.editData.remark || "";
        if (props.editData.trans_time) {
          transTimestamp.value = new Date(props.editData.trans_time).getTime();
        }
      } else {
        editId.value = null;
        currentType.value = 0;
        selectedCategory.value = categories.value[0]?.[0]?.id || "";
        transTimestamp.value = Date.now();
      }
    }
  },
);
</script>

<style lang="scss" scoped>
.editor {
  background: var(--bg-secondary);
  display: flex;
  flex-direction: column;
  border-top: 1rpx solid var(--border-subtle);
  border-radius: 64rpx 64rpx 0 0;
  box-shadow: 0 -16rpx 60rpx rgba(0, 0, 0, 0.12);
  overflow: hidden;
  transition: background-color 0.2s var(--spring-default);
}

.sheet-grabber {
  width: 72rpx;
  height: 10rpx;
  border-radius: 999rpx;
  background: var(--color-handle);
  margin: 20rpx auto 8rpx;
  opacity: 0.85;
}

.editor-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12rpx 36rpx 24rpx;

  .editor-title {
    font-size: 34rpx;
    font-weight: 700;
    color: var(--text-primary);
    letter-spacing: -0.5rpx;
  }

  .editor-close {
    width: 56rpx;
    height: 56rpx;
    border-radius: 50%;
    background: var(--bg-tertiary);
    display: flex;
    align-items: center;
    justify-content: center;
    cursor: pointer;
    transition:
      transform 0.15s var(--spring-default),
      background-color 0.15s;

    &:active {
      transform: scale(0.9);
    }
  }
}

.type-tabs {
  display: flex;
  margin: 0 32rpx 16rpx;
  background: var(--bg-seg-track);
  border-radius: 18rpx;
  padding: 4rpx;
  box-sizing: border-box;
}

.type-tab {
  flex: 1;
  text-align: center;
  height: 56rpx;
  line-height: 56rpx;
  padding: 0 16rpx;
  box-sizing: border-box;
  border-radius: 14rpx;
  font-size: 26rpx;
  font-weight: 500;
  color: var(--text-tertiary);
  background: transparent;
  cursor: pointer;
  transition: all 0.2s var(--spring-default);

  &.active {
    background: var(--bg-seg-thumb);
    color: var(--text-primary);
    font-weight: 600;
    box-shadow: var(--shadow-seg);
  }
}

.category-area {
  padding: 4rpx 0 4rpx;
}

.amount-area {
  display: flex;
  align-items: baseline;
  justify-content: flex-end;
  margin: 0 32rpx;
  padding: 8rpx 8rpx 16rpx;
  min-height: 92rpx;
  gap: 10rpx;
  border-bottom: 1rpx solid var(--border-subtle);

  .amount-currency {
    font-size: 44rpx;
    font-weight: 700;
    color: var(--color-primary);
  }

  .amount-number {
    font-size: 72rpx;
    font-weight: 700;
    text-align: right;
    color: var(--text-primary);
    letter-spacing: -1rpx;
    line-height: 1.1;
    word-break: break-all;
    font-variant-numeric: tabular-nums;
  }
}

.meta-row {
  display: flex;
  align-items: center;
  gap: 18rpx;
  padding: 20rpx 32rpx 12rpx;

  .meta-btn {
    display: flex;
    align-items: center;
    gap: 10rpx;
    height: 76rpx;
    box-sizing: border-box;
    padding: 0 26rpx;
    background: var(--bg-input-filled);
    border-radius: var(--radius-md);
    font-size: 26rpx;
    font-weight: 500;
    color: var(--text-secondary);
    flex-shrink: 0;
    cursor: pointer;
    transition: all 0.15s var(--spring-default);

    &:active {
      transform: scale(0.96);
    }

    .meta-text {
      font-size: 26rpx;
      font-variant-numeric: tabular-nums;
    }
  }

  .remark-trigger {
    flex: 1;
    min-width: 0;
    height: 76rpx;
    padding: 0 24rpx;
    box-sizing: border-box;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12rpx;
    background: var(--bg-input-filled);
    border-radius: var(--radius-md);
    cursor: pointer;
    transition: background-color 0.15s;

    &:active {
      background: var(--bg-tertiary);
    }

    .remark-trigger-text {
      flex: 1;
      min-width: 0;
      font-size: 28rpx;
      color: var(--text-primary);
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;

      &.is-placeholder {
        color: var(--text-placeholder);
      }
    }

    .remark-clear-btn {
      display: flex;
      align-items: center;
      justify-content: center;
      flex-shrink: 0;
      padding: 6rpx;
      margin-right: -6rpx;
    }
  }
}

.remark-overlay {
  position: fixed;
  inset: 0;
  z-index: 700;
  background: rgba(0, 0, 0, 0.42);
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: calc(var(--status-bar-height, 0px) + 120rpx) 32rpx 0;
  box-sizing: border-box;
}

.remark-card {
  width: 100%;
  max-width: 680rpx;
  background: var(--bg-secondary);
  border: 1rpx solid var(--border-subtle);
  border-radius: 32rpx;
  padding: 28rpx 28rpx 24rpx;
  box-shadow: var(--shadow-lg);
  box-sizing: border-box;
}

.remark-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
  margin-bottom: 20rpx;
}

.remark-card-title-row {
  display: flex;
  align-items: center;
  gap: 12rpx;
  min-width: 0;
}

.remark-card-title {
  font-size: 30rpx;
  font-weight: 700;
  color: var(--text-primary);
  flex-shrink: 0;
}

.remark-card-context {
  font-size: 22rpx;
  color: var(--text-tertiary);
  background: var(--bg-input-filled);
  padding: 4rpx 14rpx;
  border-radius: 999rpx;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.remark-card-count {
  font-size: 22rpx;
  color: var(--text-tertiary);
  flex-shrink: 0;
}

.remark-input-box {
  display: flex;
  align-items: center;
  gap: 12rpx;
  height: 84rpx;
  padding: 0 24rpx;
  background: var(--bg-input-filled);
  border: 1rpx solid var(--border-subtle);
  border-radius: 20rpx;
  box-sizing: border-box;
}

.remark-native-input {
  flex: 1;
  min-width: 0;
  height: 84rpx;
  font-size: 28rpx;
  color: var(--text-primary);
  background: transparent;
}

.remark-native-placeholder {
  color: var(--text-placeholder);
}

.remark-draft-clear {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 6rpx;
}

.remark-card-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 16rpx;
  margin-top: 22rpx;
}

.remark-action-btn {
  height: 68rpx;
  padding: 0 34rpx;
  border-radius: 999rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 26rpx;
  font-weight: 600;
  cursor: pointer;
  transition:
    transform 0.15s var(--spring-default),
    opacity 0.15s;

  &:active {
    transform: scale(0.95);
    opacity: 0.85;
  }

  &.cancel-btn {
    background: var(--bg-input-filled);
    color: var(--text-secondary);
  }

  &.confirm-btn {
    background: var(--color-primary);
    color: #ffffff;
  }
}

.tabular {
  font-variant-numeric: tabular-nums;
}

:deep(.save-action-sheet) {
  border-radius: 36rpx 36rpx 0 0;
  overflow: hidden;
  background: var(--bg-secondary);

  .wd-action-sheet__actions {
    background: var(--bg-secondary);
  }

  .wd-action-sheet__action {
    padding: 32rpx 24rpx;
    background: var(--bg-secondary);

    // 彻底移除按钮间生硬死白的分割线
    &::after {
      display: none !important;
    }

    &:active {
      background: var(--bg-active) !important;
    }
  }

  .wd-action-sheet__name {
    font-size: 32rpx;
    font-weight: 600;
  }

  // 移除生硬的分割间隔块
  .wd-action-sheet__gap {
    height: 0 !important;
    display: none !important;
  }

  .wd-action-sheet__cancel {
    font-size: 30rpx;
    font-weight: 500;
    color: var(--text-secondary);
    background: var(--bg-secondary);
    padding: 30rpx 0;
    border-top: 1rpx solid var(--border-subtle);

    &:active {
      background: var(--bg-active) !important;
    }
  }
}
</style>
