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
    (globalThis as any).uni = {
      showToast: vi.fn(),
      vibrateShort: vi.fn(),
      hideKeyboard: vi.fn(),
      onKeyboardHeightChange: vi.fn((cb: (res: { height: number }) => void) => {
        kbListener = cb;
      }),
      offKeyboardHeightChange: vi.fn(),
      getSystemInfoSync: vi.fn(() => ({ platform: "android", windowHeight: 844 })),
    };
  });

  it("keeps NumberKeyboard mounted on focus (zero pre-collapse bounce) and toggles via CSS on keyboardheightchange", async () => {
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
    expect(wrapper.find(".kb-panel").classes()).not.toContain("is-hidden");

    // 聚焦瞬间不提前隐藏数字键盘，避免“先下塌再上顶”的回弹卡顿
    await input.trigger("focus");
    expect(wrapper.find(".kb-panel").classes()).not.toContain("is-hidden");

    // Android App 软键盘真正弹起：CSS 瞬切隐藏数字键盘，且不渲染多余 spacer（0px）
    kbListener?.({ height: 310 });
    await flushPromises();
    expect(wrapper.find(".kb-panel").classes()).toContain("is-hidden");
    expect(wrapper.find(".kb-stub").exists()).toBe(true); // 仍常驻 DOM，无卸载重建开销
    expect(wrapper.find(".keyboard-spacer").exists()).toBe(false);

    // iOS App 不缩视口：补齐精确键盘高度 310px
    (globalThis as any).uni.getSystemInfoSync = vi.fn(() => ({
      platform: "ios",
      windowHeight: 844,
    }));
    kbListener?.({ height: 310 });
    await flushPromises();
    expect(wrapper.find(".keyboard-spacer").attributes("style")).toContain(
      "height: 310px",
    );

    // 键盘确认键：通知收起系统键盘；键盘真正收起回调后恢复数字键盘
    await input.trigger("confirm");
    expect((globalThis as any).uni.hideKeyboard).toHaveBeenCalled();
    kbListener?.({ height: 0 });
    await flushPromises();
    expect(wrapper.find(".kb-panel").classes()).not.toContain("is-hidden");
    expect(wrapper.find(".keyboard-spacer").exists()).toBe(false);
  });

  it("allows one-tap clear on existing remark", async () => {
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

    await wrapper.find(".remark-clear-btn").trigger("click");
    expect((input.element as HTMLInputElement).value).toBe("");
  });
});
