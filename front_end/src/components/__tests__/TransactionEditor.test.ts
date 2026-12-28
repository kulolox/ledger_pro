import { describe, it, expect, vi, beforeEach } from "vitest";
import { ref } from "vue";
import { mount, flushPromises } from "@vue/test-utils";
import TransactionEditor from "../TransactionEditor.vue";

const mockAdd = vi.fn();
const mockUpdate = vi.fn();
vi.mock("@/stores/transactionStore", () => ({
  useTransactions: () => ({
    add: mockAdd,
    update: mockUpdate,
  }),
}));

vi.mock("@/stores/categoryStore", () => ({
  useCategories: () => ({
    categories: ref({
      0: [{ id: "cat_1", name: "餐饮", icon: "🍔", color: "#ff9500", visible: 1 }],
      1: [{ id: "cat_2", name: "工资", icon: "💰", color: "#34c759", visible: 1 }],
    }),
  }),
}));

const mockCreateTx = vi.fn();
const mockUpdateTx = vi.fn();
vi.mock("@/api/common", () => ({
  createTransaction: (...args: any[]) => mockCreateTx(...args),
  updateTransaction: (...args: any[]) => mockUpdateTx(...args),
}));

const globalStubs = {
  "wd-popup": {
    template: "<div class='wd-popup-stub' v-if='modelValue'><slot /></div>",
    props: ["modelValue", "zIndex"],
  },
  "wd-icon": true,
  "wd-datetime-picker": true,
  "wd-action-sheet": true,
  CategorySlider: true,
  NumberKeyboard: {
    template: "<div class='kb-stub' @click=\"$emit('keyPress', 'save')\" />",
  },
};

describe("TransactionEditor.vue keyboard-aligned remark bar", () => {
  let kbListener: ((res: { height: number }) => void) | null = null;

  beforeEach(() => {
    vi.clearAllMocks();
    kbListener = null;
    Object.defineProperty(window, "innerHeight", {
      configurable: true,
      writable: true,
      value: 844,
    });
    (globalThis as any).uni = {
      showToast: vi.fn(),
      vibrateShort: vi.fn(),
      hideKeyboard: vi.fn(),
      onKeyboardHeightChange: vi.fn((cb: (res: { height: number }) => void) => {
        kbListener = cb;
      }),
      offKeyboardHeightChange: vi.fn(),
      getSystemInfoSync: vi.fn(() => ({ windowHeight: 844 })),
    };
  });

  it("swaps NumberKeyboard out on remark focus and aligns flush with keyboard height without double-offset", async () => {
    const wrapper = mount(TransactionEditor, {
      props: {
        visible: true,
        bookId: "book_1",
      },
      global: { stubs: globalStubs },
    });

    const input = wrapper.find("input.remark-native-input");
    expect(input.exists()).toBe(true);
    expect(input.attributes("adjust-position")).toBe("false");
    expect(wrapper.find(".remark-done-btn").exists()).toBe(false);
    expect(wrapper.find(".kb-stub").exists()).toBe(true);

    // 聚焦备注：隐藏自定义数字键盘，展示“完成”按钮
    await input.trigger("focus");
    expect(wrapper.find(".remark-done-btn").exists()).toBe(true);
    expect(wrapper.find(".kb-stub").exists()).toBe(false);

    // 场景 A（非 adjustResize 平台）：视口高度未变，spacer 精确补足键盘高度 310px
    kbListener?.({ height: 310 });
    await flushPromises();
    expect(wrapper.find(".keyboard-spacer").attributes("style")).toContain(
      "height: 310px",
    );

    // 场景 B（Android adjustResize 平台）：视口已收缩 310px，spacer 归零避免双重上顶
    (window as any).innerHeight = 534;
    kbListener?.({ height: 310 });
    await flushPromises();
    expect(wrapper.find(".keyboard-spacer").attributes("style")).toContain(
      "height: 0px",
    );

    // 点击完成：收起软键盘并恢复数字键盘
    await wrapper.find(".remark-done-btn").trigger("click");
    expect((globalThis as any).uni.hideKeyboard).toHaveBeenCalled();
    expect(wrapper.find(".remark-done-btn").exists()).toBe(false);
    expect(wrapper.find(".kb-stub").exists()).toBe(true);
  });

  it("restores NumberKeyboard when keyboard closes and allows one-tap clear", async () => {
    const wrapper = mount(TransactionEditor, {
      props: {
        visible: false,
        bookId: "book_1",
        editData: {
          id: "tx_1",
          type: 0,
          amount: 2500,
          category_id: "cat_1",
          remark: "原有备注",
          trans_time: "2026-12-28T10:00:00",
        },
      },
      global: { stubs: globalStubs },
    });

    await wrapper.setProps({ visible: true });
    await flushPromises();

    const input = wrapper.find("input.remark-native-input");
    expect((input.element as HTMLInputElement).value).toBe("原有备注");

    await input.trigger("focus");
    kbListener?.({ height: 300 });
    await flushPromises();
    expect(wrapper.find(".kb-stub").exists()).toBe(false);

    // 系统键盘关闭回调 -> 自动恢复数字键盘
    kbListener?.({ height: 0 });
    await flushPromises();
    expect(wrapper.find(".kb-stub").exists()).toBe(true);

    // 一键清空备注
    await wrapper.find(".remark-clear-btn").trigger("click");
    expect((input.element as HTMLInputElement).value).toBe("");
  });
});
