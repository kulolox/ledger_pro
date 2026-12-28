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

describe("TransactionEditor.vue remark floating overlay", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    (globalThis as any).uni = {
      showToast: vi.fn(),
      vibrateShort: vi.fn(),
      hideKeyboard: vi.fn(),
    };
  });

  it("opens top-anchored remark overlay with adjust-position=false and commits remark", async () => {
    const wrapper = mount(TransactionEditor, {
      props: {
        visible: true,
        bookId: "book_1",
      },
      global: { stubs: globalStubs },
    });

    // 初始不渲染输入浮层，仅展示备注触发槽
    expect(wrapper.find(".remark-overlay").exists()).toBe(false);
    expect(wrapper.find(".remark-trigger").text()).toContain("添加备注...");

    // 点击触发槽弹出顶部浮层
    await wrapper.find(".remark-trigger").trigger("click");
    expect(wrapper.find(".remark-overlay").exists()).toBe(true);

    const nativeInput = wrapper.find("input.remark-native-input");
    expect(nativeInput.exists()).toBe(true);
    expect(nativeInput.attributes("adjust-position")).toBe("false");

    await nativeInput.setValue("  和朋友吃午饭  ");
    await wrapper.find(".confirm-btn").trigger("click");

    expect(wrapper.find(".remark-overlay").exists()).toBe(false);
    expect(wrapper.find(".remark-trigger").text()).toContain("和朋友吃午饭");
    expect((globalThis as any).uni.hideKeyboard).toHaveBeenCalled();
  });

  it("discards draft on cancel and allows one-tap clear on trigger", async () => {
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

    expect(wrapper.find(".remark-trigger").text()).toContain("原有备注");

    await wrapper.find(".remark-trigger").trigger("click");
    await wrapper.find("input.remark-native-input").setValue("临时修改");
    await wrapper.find(".cancel-btn").trigger("click");

    expect(wrapper.find(".remark-overlay").exists()).toBe(false);
    expect(wrapper.find(".remark-trigger").text()).toContain("原有备注");

    // 直接点清除图标，无需弹键盘
    await wrapper.find(".remark-clear-btn").trigger("click");
    expect(wrapper.find(".remark-overlay").exists()).toBe(false);
    expect(wrapper.find(".remark-trigger").text()).toContain("添加备注...");
  });
});
