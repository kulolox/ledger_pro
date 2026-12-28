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

describe("TransactionEditor.vue raised static remark bar", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    (globalThis as any).uni = {
      showToast: vi.fn(),
      vibrateShort: vi.fn(),
      hideKeyboard: vi.fn(),
    };
  });

  it("renders meta-row above category-area and amount-area with adjust-position=false and zero motion hacks", async () => {
    const wrapper = mount(TransactionEditor, {
      props: {
        visible: true,
        bookId: "book_1",
      },
      global: { stubs: globalStubs },
    });

    const html = wrapper.html();
    expect(html.indexOf("meta-row")).toBeLessThan(html.indexOf("category-area"));
    expect(html.indexOf("category-area")).toBeLessThan(html.indexOf("amount-area"));

    const input = wrapper.find("input.remark-native-input");
    expect(input.exists()).toBe(true);
    expect(input.attributes("adjust-position")).toBe("false");

    await input.trigger("focus");
    expect(wrapper.find(".remark-field").classes()).toContain("is-focused");

    await input.trigger("confirm");
    expect((globalThis as any).uni.hideKeyboard).toHaveBeenCalled();
    expect(wrapper.find(".remark-field").classes()).not.toContain("is-focused");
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
