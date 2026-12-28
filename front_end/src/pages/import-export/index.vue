<template>
  <view class="page" :class="['theme-' + themeMode]" :data-theme="themeMode">
    <NavBar>
      <template #left>
        <view class="back-btn" @click="goBack">
          <wd-icon name="left" size="36rpx" color="var(--text-primary)" />
        </view>
      </template>
      <template #center>
        <text class="nav-title">导入导出</text>
      </template>
    </NavBar>

    <view class="segmented-wrap">
      <wd-tabs v-model="activeTab" custom-class="tab-custom">
        <wd-tab title="导出数据" name="export" />
        <wd-tab title="导入数据" name="import" />
      </wd-tabs>
    </view>

    <view v-if="activeTab === 'export'" class="tab-content">
      <view class="form-card">
        <view class="section">
          <text class="section-label">导出格式</text>
          <view class="format-row">
            <view
              v-for="fmt in formats"
              :key="fmt.value"
              class="format-chip"
              :class="{ active: exportFormat === fmt.value }"
              @click="exportFormat = fmt.value"
            >
              <text>{{ fmt.label }}</text>
            </view>
          </view>
        </view>

        <view class="section">
          <text class="section-label">时间范围</text>
          <view class="mode-row">
            <view
              class="mode-chip"
              :class="{ active: exportMode === 'month' }"
              @click="exportMode = 'month'"
            >
              <text>按月</text>
            </view>
            <view
              class="mode-chip"
              :class="{ active: exportMode === 'year' }"
              @click="exportMode = 'year'"
            >
              <text>按年</text>
            </view>
          </view>
        </view>

        <view v-if="exportMode === 'month'" class="section">
          <text class="section-label">导出月份</text>
          <view class="month-picker">
            <view class="month-arrow" @click="prevExportMonth">
              <wd-icon name="left" size="30rpx" color="var(--text-primary)" />
            </view>
            <text class="month-text">{{ exportMonthLabel }}</text>
            <view class="month-arrow" @click="nextExportMonth">
              <wd-icon name="right" size="30rpx" color="var(--text-primary)" />
            </view>
          </view>
        </view>

        <view v-if="exportMode === 'year'" class="section">
          <text class="section-label">导出年份</text>
          <view class="year-picker">
            <view class="year-arrow" @click="exportYear--">
              <wd-icon name="left" size="30rpx" color="var(--text-primary)" />
            </view>
            <text class="year-text">{{ exportYear }}</text>
            <view class="year-arrow" @click="exportYear++">
              <wd-icon name="right" size="30rpx" color="var(--text-primary)" />
            </view>
          </view>
        </view>

        <view class="section">
          <text class="section-label">导出账本</text>
          <view class="picker-row" @click="showBookPicker = true">
            <text>{{ currentBookName }}</text>
            <wd-icon name="right" size="28rpx" color="var(--text-tertiary)" />
          </view>
        </view>

        <view class="export-btn" @click="onExport">
          <text>{{ exporting ? "导出中..." : "导出" }}</text>
        </view>
      </view>

      <view class="helper-notice">
        <text class="helper-text">
          导出的文件将保存在本地“文件”目录，或可直接通过系统面板分享至微信等应用。
        </text>
      </view>
    </view>

    <view v-if="activeTab === 'import'" class="tab-content">
      <view class="form-card">
        <view class="section">
          <text class="section-label">导入格式</text>
          <view class="format-row">
            <view
              v-for="fmt in formats"
              :key="fmt.value"
              class="format-chip"
              :class="{ active: importFormat === fmt.value }"
              @click="importFormat = fmt.value"
            >
              <text>{{ fmt.label }}</text>
            </view>
          </view>
        </view>

        <view class="section">
          <text class="section-label">导入账本</text>
          <view class="picker-row" @click="showBookPicker = true">
            <text>{{ currentBookName }}</text>
            <wd-icon name="right" size="28rpx" color="var(--text-tertiary)" />
          </view>
        </view>

        <view class="section">
          <view class="file-label-row">
            <text class="section-label file-label">选择文件</text>
            <text class="template-link" @click="onDownloadTemplate">
              下载 {{ importFormat.toUpperCase() }} 模板
            </text>
          </view>
          <view class="file-area" @click="onChooseFile">
            <view v-if="!selectedFile" class="file-empty">
              <view class="file-icon-circle">
                <wd-icon
                  name="folder"
                  size="52rpx"
                  color="var(--text-tertiary)"
                />
              </view>
              <text class="file-hint">点击选择文件</text>
              <text class="file-types">支持 CSV / Excel / JSON</text>
            </view>
            <view v-else class="file-selected">
              <text class="file-name">{{ selectedFile.name }}</text>
              <text class="file-size">{{
                formatFileSize(selectedFile.size)
              }}</text>
              <text class="file-clear" @click.stop="selectedFile = null"
                >✕</text
              >
            </view>
          </view>
        </view>

        <view v-if="previewData.length > 0" class="section">
          <text class="section-label"
            >数据预览 ({{ previewData.length }} 条)</text
          >
          <scroll-view scroll-y class="preview-list">
            <view
              v-for="(item, idx) in previewData"
              :key="idx"
              class="preview-row"
            >
              <text
                class="preview-type"
                :class="item.type === 1 ? 'income' : 'expense'"
              >
                {{ item.type === 1 ? "收入" : "支出" }}
              </text>
              <text
                class="preview-amount"
                :class="{
                  expense: item.type === 0,
                  income: item.type === 1,
                  'amount-overflow': item.amount > MAX_AMOUNT_CENTS || item.amount <= 0,
                }"
              >
                {{ item.amount > MAX_AMOUNT_CENTS ? "超限(>2000万)" : `¥${(item.amount / 100).toFixed(2)}` }}
              </text>
              <text class="preview-remark">{{ item.remark || "-" }}</text>
            </view>
          </scroll-view>
        </view>

        <view
          class="import-btn"
          :class="{ disabled: !selectedFile || importing }"
          @click="onImport"
        >
          <text>{{ importing ? "导入中..." : "导入" }}</text>
        </view>
      </view>

      <view v-if="importResult" class="result-card">
        <text class="result-title">导入结果</text>
        <text class="result-text">
          成功导入 {{ importResult.imported }} / {{ importResult.total }} 条
        </text>
        <view v-if="importResult.errors.length > 0" class="result-errors">
          <text
            v-for="(err, idx) in importResult.errors"
            :key="idx"
            class="error-line"
            >{{ err }}</text
          >
        </view>
      </view>

      <view class="helper-notice">
        <text class="helper-text">
          导入前请确保数据格式与模板一致，已存在相同日期的账单将自动校验入库。
        </text>
      </view>
    </view>

    <wd-picker
      v-model="bookPickerValue"
      v-model:visible="showBookPicker"
      :columns="bookColumns"
      title="选择账本"
      @confirm="onBookConfirm"
    />
  </view>
</template>

<script setup lang="ts">
import { ref, computed, watch } from "vue";
import { onShow } from "@dcloudio/uni-app";
import NavBar from "@/components/NavBar.vue";
import { isLoggedIn, getCurrentBookId } from "@/utils/storage";
import { useTheme, syncThemeFromStorage } from "@/stores/themeStore";
import { pullFromServer } from "@/utils/sync";
import {
  getAccountBooks,
  exportTransactions,
  importTransactions,
  downloadTemplate,
  type AccountBook,
} from "@/api/common";
import { yuanToCents, MAX_AMOUNT_CENTS } from "@/utils/format";

const activeTab = ref<"export" | "import">("export");
const { themeMode } = useTheme();

const formats = [
  { label: "CSV", value: "csv" },
  { label: "Excel", value: "excel" },
  { label: "JSON", value: "json" },
];

const exportFormat = ref("csv");
const importFormat = ref("csv");

const exportMode = ref<"month" | "year">("month");
const exportYear = ref(new Date().getFullYear());
const exportMonth = ref(new Date().getMonth() + 1);

const exportMonthLabel = computed(
  () => `${exportYear.value}年 ${exportMonth.value}月`,
);

const books = ref<AccountBook[]>([]);
const currentBookId = ref(getCurrentBookId());
const showBookPicker = ref(false);
const bookPickerValue = ref<string[]>([]);

const bookColumns = computed(() =>
  books.value.map((b) => ({
    label: b.name,
    value: String(b.id),
  }))
);

const currentBookName = computed(() => {
  const target = books.value.find(
    (b) => String(b.id) === String(currentBookId.value),
  );
  return target?.name || books.value[0]?.name || "日常账本";
});

watch(
  currentBookId,
  (val) => {
    if (val) {
      bookPickerValue.value = [String(val)];
    }
  },
  { immediate: true },
);

function onBookConfirm({ value }: { value: (string | number)[] }) {
  if (value && value[0]) {
    currentBookId.value = String(value[0]);
  }
}

const exporting = ref(false);
const importing = ref(false);
const selectedFile = ref<{ name: string; size: number; path: string } | null>(
  null,
);
const previewData = ref<any[]>([]);
const importResult = ref<{
  imported: number;
  errors: string[];
  total: number;
} | null>(null);

function prevExportMonth() {
  if (exportMonth.value === 1) {
    exportMonth.value = 12;
    exportYear.value--;
  } else {
    exportMonth.value--;
  }
}

function nextExportMonth() {
  if (exportMonth.value === 12) {
    exportMonth.value = 1;
    exportYear.value++;
  } else {
    exportMonth.value++;
  }
}

async function onExport() {
  if (exporting.value) return;
  if (!currentBookId.value) {
    uni.showToast({ title: "请先选择账本", icon: "none" });
    return;
  }
  exporting.value = true;
  try {
    const params: Record<string, any> = {
      book_id: currentBookId.value,
      format: exportFormat.value,
    };
    if (exportMode.value === "year") {
      params.year = String(exportYear.value);
    } else {
      params.month = `${exportYear.value}-${String(exportMonth.value).padStart(2, "0")}`;
    }
    await exportTransactions(
      params as Parameters<typeof exportTransactions>[0],
    );
    uni.showToast({ title: "导出成功", icon: "success" });
  } catch (e: any) {
    uni.showToast({
      title: e?.message || "导出失败",
      icon: "none",
      duration: 2500,
    });
  } finally {
    exporting.value = false;
  }
}

function getAllowedExtensions(): string[] {
  if (importFormat.value === "excel") return [".xlsx", ".xls"];
  if (importFormat.value === "csv") return [".csv"];
  return [".json"];
}

function onChooseFile() {
  // #ifdef APP-PLUS
  chooseFileOnAndroid();
  return;
  // #endif

  // #ifndef APP-PLUS
  uni.chooseFile({
    count: 1,
    extension: getAllowedExtensions(),
    success: (res: any) => {
      const file = res.tempFiles[0];
      selectedFile.value = {
        name: file.name,
        size: file.size,
        path: file.path,
      };
      previewFile(file.path);
    },
    fail: (err: any) => {
      if (err.errMsg !== "chooseFile:fail cancel") {
        uni.showToast({ title: "选择文件失败", icon: "none" });
      }
    },
  });
  // #endif
}

// #ifdef APP-PLUS
function chooseFileOnAndroid() {
  if (typeof plus === "undefined" || !plus.android) {
    uni.showToast({ title: "当前环境不支持文件选择", icon: "none" });
    return;
  }
  try {
    const REQUEST_CODE = 10821;
    const main = plus.android.runtimeMainActivity() as any;
    const Intent = plus.android.importClass("android.content.Intent") as any;
    const intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("*/*");

    const prevHandler = main.onActivityResult;
    main.onActivityResult = (requestCode: number, resultCode: number, data: any) => {
      if (requestCode !== REQUEST_CODE) {
        if (typeof prevHandler === "function") {
          prevHandler.call(main, requestCode, resultCode, data);
        }
        return;
      }
      main.onActivityResult = prevHandler;
      if (resultCode !== -1 || !data) {
        return;
      }
      try {
        const uri = data.getData();
        if (!uri) return;
        const resolver = main.getContentResolver();
        let displayName = `import.${importFormat.value === "excel" ? "xlsx" : importFormat.value}`;
        let fileSize = 0;

        const OpenableColumns = plus.android.importClass("android.provider.OpenableColumns") as any;
        const cursor = resolver.query(uri, null, null, null, null);
        if (cursor) {
          try {
            if (cursor.moveToFirst()) {
              const nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
              const sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
              if (nameIdx >= 0) {
                const n = cursor.getString(nameIdx);
                if (n) displayName = String(n);
              }
              if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                fileSize = Number(cursor.getLong(sizeIdx)) || 0;
              }
            }
          } finally {
            cursor.close();
          }
        }

        const lowerName = displayName.toLowerCase();
        const allowed = getAllowedExtensions();
        if (!allowed.some((ext) => lowerName.endsWith(ext))) {
          uni.showToast({
            title: `请选择 ${allowed.join(" / ")} 文件`,
            icon: "none",
          });
          return;
        }

        const File = plus.android.importClass("java.io.File") as any;
        const FileOutputStream = plus.android.importClass("java.io.FileOutputStream") as any;
        const safeName = `${Date.now()}_${displayName.replace(/[\\/:*?"<>|]/g, "_")}`;
        const cacheFile = new File(main.getCacheDir(), safeName);
        const inputStream = resolver.openInputStream(uri);
        const outputStream = new FileOutputStream(cacheFile);
        try {
          const byteClass = plus.android.importClass("java.lang.reflect.Array") as any;
          const ByteClass = plus.android.importClass("java.lang.Byte") as any;
          const buffer = byteClass.newInstance(ByteClass.TYPE, 8192);
          let len = inputStream.read(buffer);
          while (len > 0) {
            outputStream.write(buffer, 0, len);
            len = inputStream.read(buffer);
          }
          outputStream.flush();
        } finally {
          inputStream.close();
          outputStream.close();
        }

        const localPath = `file://${cacheFile.getAbsolutePath()}`;
        selectedFile.value = {
          name: displayName,
          size: fileSize || Number(cacheFile.length()) || 0,
          path: localPath,
        };
        previewFile(localPath);
      } catch (err: any) {
        uni.showToast({
          title: err?.message || "读取所选文件失败",
          icon: "none",
        });
      }
    };

    main.startActivityForResult(intent, REQUEST_CODE);
  } catch (err: any) {
    uni.showToast({
      title: err?.message || "打开系统文件选择器失败",
      icon: "none",
    });
  }
}
// #endif

function parsePreviewType(val: string): number {
  if (!val) return 0;
  const trimmed = val.trim();
  if (trimmed === "收入" || trimmed.toLowerCase() === "income") return 1;
  if (trimmed === "支出" || trimmed.toLowerCase() === "expense") return 0;
  if (trimmed === "转账" || trimmed.toLowerCase() === "transfer") return 2;
  const n = parseInt(trimmed, 10);
  return isNaN(n) ? 0 : n;
}

function parsePreviewAmount(val: string): number {
  return yuanToCents(val);
}

/** RFC-4180 CSV 单行解析，正确处理 OpenCSV 输出的双引号包裹与转义双引号 */
function parseCsvLine(line: string): string[] {
  const result: string[] = [];
  let cur = "";
  let inQuotes = false;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (inQuotes) {
      if (ch === '"') {
        if (i + 1 < line.length && line[i + 1] === '"') {
          cur += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        cur += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === ",") {
      result.push(cur.trim());
      cur = "";
    } else {
      cur += ch;
    }
  }
  result.push(cur.trim());
  return result;
}

async function readLocalText(filePath: string): Promise<string> {
  // #ifdef APP-PLUS
  if (typeof plus !== "undefined" && plus.io) {
    return await new Promise<string>((resolve) => {
      plus.io.resolveLocalFileSystemURL(
        filePath,
        (entry: any) => {
          entry.file(
            (file: any) => {
              const reader = new plus.io.FileReader();
              reader.onloadend = (evt: any) => {
                resolve(String(evt?.target?.result || ""));
              };
              reader.onerror = () => resolve("");
              reader.readAsText(file, "utf-8");
            },
            () => resolve(""),
          );
        },
        () => resolve(""),
      );
    });
  }
  // #endif
  if (typeof uni.getFileSystemManager === "function") {
    const fs = uni.getFileSystemManager();
    return fs.readFileSync(filePath, "utf-8") as string;
  }
  if (typeof fetch === "function") {
    const resp = await fetch(filePath);
    return await resp.text();
  }
  return "";
}

async function previewFile(filePath: string) {
  try {
    if (importFormat.value === "excel") {
      previewData.value = [];
      return;
    }
    const raw = await readLocalText(filePath);
    const data = raw.replace(/^\uFEFF/, "");
    if (!data) {
      previewData.value = [];
      return;
    }
    if (importFormat.value === "json") {
      const parsed = JSON.parse(data);
      previewData.value = Array.isArray(parsed)
        ? parsed.slice(0, 10).map((item: any) => ({
            type: parsePreviewType(String(item.type ?? "")),
            amount: parsePreviewAmount(String(item.amount ?? "")),
            remark: item.remark || "",
          }))
        : [];
    } else if (importFormat.value === "csv") {
      const lines = data
        .replace(/\r\n/g, "\n")
        .replace(/\r/g, "\n")
        .split("\n")
        .filter((l: string) => l.trim());
      if (lines.length <= 1) {
        previewData.value = [];
        return;
      }
      const headers = parseCsvLine(lines[0]).map((h) => h.toLowerCase());
      const idxType = headers.indexOf("type");
      const idxAmount = headers.indexOf("amount");
      const idxCategory = headers.indexOf("category");
      const idxRemark = headers.indexOf("remark");
      previewData.value = lines.slice(1, 11).map((line: string) => {
        const cols = parseCsvLine(line);
        const typeVal = parsePreviewType(idxType >= 0 ? cols[idxType] || "" : "");
        const amountVal = parsePreviewAmount(idxAmount >= 0 ? cols[idxAmount] || "" : "");
        const categoryVal = idxCategory >= 0 ? cols[idxCategory] : "";
        return {
          type: typeVal,
          amount: amountVal,
          remark: categoryVal || (idxRemark >= 0 ? cols[idxRemark] : "") || "",
        };
      });
    } else {
      previewData.value = [];
    }
  } catch {
    previewData.value = [];
  }
}

async function onImport() {
  if (!selectedFile.value || importing.value) return;
  if (!currentBookId.value) {
    uni.showToast({ title: "请先选择账本", icon: "none" });
    return;
  }
  const hasOverflow = previewData.value.some(
    (item) => item.amount > MAX_AMOUNT_CENTS || item.amount <= 0,
  );
  if (hasOverflow) {
    uni.showToast({
      title: "数据含超限(>2000万)或无效金额，请检查后重新导入",
      icon: "none",
      duration: 3000,
    });
    return;
  }
  importing.value = true;
  importResult.value = null;
  try {
    const result = await importTransactions(
      currentBookId.value,
      selectedFile.value.path,
      importFormat.value,
    );
    importResult.value = result;
    selectedFile.value = null;
    previewData.value = [];
    await pullFromServer(currentBookId.value);
    uni.showToast({ title: `成功导入 ${result.imported} 条`, icon: "success" });
  } catch (e: any) {
    uni.showToast({
      title: e?.message || "导入失败",
      icon: "none",
      duration: 2500,
    });
  } finally {
    importing.value = false;
  }
}

function formatFileSize(bytes: number): string {
  if (bytes < 1024) return bytes + " B";
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + " KB";
  return (bytes / (1024 * 1024)).toFixed(1) + " MB";
}

async function onDownloadTemplate() {
  try {
    await downloadTemplate(importFormat.value);
    uni.showToast({ title: "模板下载成功", icon: "success" });
  } catch (e: any) {
    uni.showToast({
      title: e?.message || "模板下载失败",
      icon: "none",
      duration: 2500,
    });
  }
}

function goBack() {
  uni.navigateBack();
}

onShow(async () => {
  syncThemeFromStorage();
  if (!isLoggedIn()) {
    uni.reLaunch({ url: "/pages/login/index" });
    return;
  }
  try {
    books.value = await getAccountBooks();
  } catch {
    books.value = [];
  }
  if (!currentBookId.value && books.value.length > 0) {
    currentBookId.value = books.value[0].id;
  }
});
</script>

<style lang="scss" scoped>
.page {
  min-height: 100vh;
  background: var(--bg-primary);
  padding-bottom: calc(var(--safe-area-bottom, 0px) + 48rpx);
  transition: background-color 0.2s var(--spring-default);
}

.back-btn {
  width: 68rpx;
  height: 68rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  flex-shrink: 0;
  cursor: pointer;
  transition:
    transform 0.15s var(--spring-default),
    background-color 0.15s;

  &:active {
    background: var(--bg-hover);
    transform: scale(0.92);
  }
}

.nav-title {
  font-size: 34rpx;
  font-weight: 700;
  color: var(--text-primary);
  text-align: center;
  letter-spacing: -0.5rpx;
}

.segmented-wrap {
  padding: 16rpx 32rpx 20rpx;
}

:deep(.tab-custom.wd-tabs) {
  background: transparent !important;
  --wot-tabs-nav-bg: transparent;
  --wot-tabs-nav-color: var(--text-tertiary);
  --wot-tabs-nav-color-active: var(--text-primary);
  --wot-tabs-nav-font-weight-active: 600;
  --wot-tabs-nav-item-font-size: 26rpx;
  --wot-tabs-nav-line-bg: transparent;

  .wd-tabs__nav {
    box-sizing: border-box !important;
    width: 100% !important;
    background: var(--bg-seg-track) !important;
    border-radius: 18rpx !important;
    padding: 4rpx !important;
  }

  .wd-tabs__nav-item {
    box-sizing: border-box !important;
    flex: 1;
    height: 56rpx !important;
    line-height: 56rpx !important;
    padding: 0 16rpx !important;
    border-radius: 14rpx !important;
    transition: all 0.2s var(--spring-default);

    &.is-active {
      background: var(--bg-seg-thumb);
      color: var(--text-primary) !important;
      font-weight: 600;
      box-shadow: var(--shadow-seg);
    }
  }

  .wd-tabs__line {
    display: none !important;
  }
}

.tab-content {
  padding: 0 32rpx;
}

.form-card {
  background: var(--bg-secondary);
  border: 1rpx solid var(--border-subtle);
  border-radius: var(--radius-lg);
  padding: 36rpx 32rpx;
  box-shadow: var(--shadow-sm);
  display: flex;
  flex-direction: column;
  gap: 36rpx;
  transition: background-color 0.2s var(--spring-default);
}

.section {
  display: flex;
  flex-direction: column;
}

.section-label {
  font-size: 24rpx;
  color: var(--text-tertiary);
  font-weight: 500;
  margin-bottom: 20rpx;
  display: block;

  &.file-label {
    margin-bottom: 0;
  }
}

.format-row,
.mode-row {
  display: flex;
  flex-wrap: wrap;
  gap: 20rpx;
}

.format-chip,
.mode-chip {
  padding: 16rpx 48rpx;
  border-radius: var(--radius-full);
  background: var(--bg-input-filled);
  font-size: 28rpx;
  font-weight: 500;
  color: var(--text-primary);
  cursor: pointer;
  transition: all 0.16s var(--spring-default);

  &:active {
    transform: scale(0.96);
  }

  &.active {
    background: var(--color-primary);
    color: #ffffff;
    font-weight: 600;
    box-shadow: var(--shadow-sm);
  }
}

.month-picker,
.year-picker {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--bg-input-filled);
  border-radius: var(--radius-md);
  padding: 20rpx 28rpx;
}

.month-arrow,
.year-arrow {
  width: 64rpx;
  height: 64rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--bg-secondary);
  box-shadow: var(--shadow-sm);
  cursor: pointer;
  transition: transform 0.15s var(--spring-default);

  &:active {
    transform: scale(0.9);
  }
}

.month-text,
.year-text {
  font-size: 32rpx;
  font-weight: 700;
  color: var(--text-primary);
  text-align: center;
  letter-spacing: -0.5rpx;
  font-variant-numeric: tabular-nums;
}

.picker-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--bg-input-filled);
  border-radius: var(--radius-md);
  padding: 26rpx 28rpx;
  font-size: 30rpx;
  color: var(--text-primary);
  cursor: pointer;
}

.export-btn,
.import-btn {
  margin-top: 8rpx;
  height: 100rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-lg);
  background: var(--color-primary);
  box-shadow: var(--shadow-primary-md);
  cursor: pointer;
  transition:
    transform 0.15s var(--spring-default),
    opacity 0.15s;

  &:active {
    transform: scale(0.98);
    opacity: 0.9;
  }

  &.disabled {
    opacity: 0.4;
    pointer-events: none;
  }

  text {
    font-size: 32rpx;
    font-weight: 600;
    color: #ffffff;
  }
}

.file-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 20rpx;
}

.template-link {
  font-size: 26rpx;
  font-weight: 500;
  color: var(--color-primary);
  cursor: pointer;
  transition: opacity 0.15s;

  &:active {
    opacity: 0.65;
  }
}

.file-area {
  background: var(--bg-card-subtle);
  border-radius: var(--radius-lg);
  padding: 56rpx 32rpx;
  border: 3rpx dashed var(--border-primary);
  text-align: center;
  cursor: pointer;
  transition:
    border-color 0.2s,
    background-color 0.2s;

  &:active {
    border-color: var(--color-primary);
    background: var(--bg-active);
  }
}

.file-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12rpx;

  .file-icon-circle {
    width: 96rpx;
    height: 96rpx;
    border-radius: 50%;
    background: var(--bg-input-filled);
    display: flex;
    align-items: center;
    justify-content: center;
    margin-bottom: 8rpx;
  }

  .file-hint {
    font-size: 30rpx;
    color: var(--text-primary);
    font-weight: 600;
  }

  .file-types {
    font-size: 24rpx;
    color: var(--text-tertiary);
  }
}

.file-selected {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 8rpx 0;

  .file-name {
    font-size: 28rpx;
    color: var(--text-primary);
    font-weight: 500;
    flex: 1;
    text-align: left;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .file-size {
    font-size: 24rpx;
    color: var(--text-tertiary);
    flex-shrink: 0;
  }

  .file-clear {
    font-size: 28rpx;
    color: var(--text-tertiary);
    padding: 8rpx;
    flex-shrink: 0;

    &:active {
      color: var(--color-expense);
    }
  }
}

.preview-list {
  max-height: 400rpx;
  background: var(--bg-input-filled);
  border-radius: var(--radius-md);
}

.preview-row {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 20rpx 24rpx;
  border-bottom: 1rpx solid var(--border-subtle);

  &:last-child {
    border-bottom: none;
  }
}

.preview-type {
  font-size: 24rpx;
  font-weight: 600;
  padding: 4rpx 16rpx;
  border-radius: 8rpx;

  &.expense {
    background: var(--color-expense-bg);
    color: var(--color-expense);
  }

  &.income {
    background: var(--color-income-bg);
    color: var(--color-income);
  }
}

.preview-amount {
  font-size: 28rpx;
  font-weight: 600;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;

  &.amount-overflow {
    color: var(--color-danger, #ff4d4f) !important;
  }
}

.preview-remark {
  font-size: 24rpx;
  color: var(--text-tertiary);
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.result-card {
  margin-top: 28rpx;
  background: var(--bg-secondary);
  border: 1rpx solid var(--border-subtle);
  border-radius: var(--radius-lg);
  padding: 28rpx 32rpx;
  box-shadow: var(--shadow-sm);
}

.result-title {
  font-size: 28rpx;
  font-weight: 600;
  color: var(--text-primary);
  display: block;
  margin-bottom: 12rpx;
}

.result-text {
  font-size: 26rpx;
  color: var(--color-primary);
  font-weight: 500;
}

.result-errors {
  margin-top: 16rpx;
}

.error-line {
  font-size: 22rpx;
  color: var(--color-expense);
  display: block;
  margin-bottom: 4rpx;
}

.helper-notice {
  padding: 28rpx 24rpx 16rpx;
  text-align: center;

  .helper-text {
    font-size: 24rpx;
    color: var(--text-tertiary);
    line-height: 1.6;
  }
}
</style>
