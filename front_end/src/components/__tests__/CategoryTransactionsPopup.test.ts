import { describe, it, expect, vi, beforeEach } from "vitest";
import { ref } from "vue";
import { mount, flushPromises } from "@vue/test-utils";
import CategoryTransactionsPopup, {
  type CategoryPopupTarget,
} from "../CategoryTransactionsPopup.vue";
import type { LocalTransaction } from "@/stores/transactionStore";

const mockLocalTransactions = ref<LocalTransaction[]>([]);
vi.mock("@/stores/transactionStore", () => ({
  useTransactions: () => ({
    transactions: mockLocalTransactions,
  }),
}));

const mockSearchTransactions = vi.fn();
vi.mock("@/api/common", () => ({
  searchTransactions: (...args: any[]) => mockSearchTransactions(...args),
}));

const baseCategory: CategoryPopupTarget = {
  category_id: "10001",
  name: "餐饮美食",
  icon: "🍔",
  color: "#ff9500",
  amount: 4550,
  count: 2,
  percent: "60.0",
  type: 0,
};

const globalStubs = {
  "wd-popup": {
    template: "<div class='wd-popup-stub' v-if='modelValue'><slot /></div>",
    props: ["modelValue", "zIndex"],
  },
  "wd-icon": true,
  "scroll-view": {
    template: "<div class='scroll-view-stub'><slot /></div>",
  },
};

describe("CategoryTransactionsPopup.vue", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockLocalTransactions.value = [];
  });

  it("queries monthly category transactions and renders grouped bill list", async () => {
    mockSearchTransactions.mockResolvedValueOnce({
      list: [
        {
          id: "tx_2",
          book_id: "book_1",
          type: 0,
          amount: 3000,
          account_id: "1",
          to_account_id: "",
          category_id: "10001",
          remark: "晚餐火锅",
          trans_time: "2026-12-28T19:20:00",
        },
        {
          id: "tx_1",
          book_id: "book_1",
          type: 0,
          amount: 1550,
          account_id: "1",
          to_account_id: "",
          category_id: "10001",
          remark: "",
          trans_time: "2026-12-27T12:10:00",
        },
      ],
      total: 2,
      page: 1,
    });

    const wrapper = mount(CategoryTransactionsPopup, {
      props: {
        visible: true,
        category: baseCategory,
        bookId: "book_1",
        queryMode: "month",
        year: 2026,
        month: 12,
      },
      global: { stubs: globalStubs },
    });

    await flushPromises();

    expect(mockSearchTransactions).toHaveBeenCalledWith({
      book_id: "book_1",
      type: 0,
      category_id: "10001",
      date_from: "2026-12-01",
      date_to: "2026-12-31",
      page: 1,
      size: 50,
    });

    expect(wrapper.text()).toContain("餐饮美食");
    expect(wrapper.text()).toContain("2026年12月 · 2 笔");
    expect(wrapper.text()).toContain("晚餐火锅");
    expect(wrapper.text()).toContain("-30.00");
    expect(wrapper.text()).toContain("-15.50");

    const rows = wrapper.findAll(".tx-row");
    expect(rows.length).toBe(2);
    // 纯展示模式：无右侧箭头图标，点击不触发选择事件
    expect(rows[0].find("wd-icon-stub").exists()).toBe(false);
    await rows[0].trigger("click");
    expect(wrapper.emitted("select")).toBeFalsy();
  });

  it("queries full year range when queryMode is year", async () => {
    mockSearchTransactions.mockResolvedValueOnce({
      list: [],
      total: 0,
      page: 1,
    });

    mount(CategoryTransactionsPopup, {
      props: {
        visible: true,
        category: { ...baseCategory, count: 0 },
        bookId: "book_1",
        queryMode: "year",
        year: 2026,
        month: 12,
      },
      global: { stubs: globalStubs },
    });

    await flushPromises();

    expect(mockSearchTransactions).toHaveBeenCalledWith({
      book_id: "book_1",
      type: 0,
      category_id: "10001",
      date_from: "2026-01-01",
      date_to: "2026-12-31",
      page: 1,
      size: 50,
    });
  });

  it("falls back to local store transactions when search API fails", async () => {
    mockSearchTransactions.mockRejectedValueOnce(new Error("offline"));
    mockLocalTransactions.value = [
      {
        id: "-local_1",
        book_id: "book_1",
        type: 0,
        amount: 1800,
        account_id: "1",
        category_id: "10001",
        remark: "离线早餐",
        trans_time: "2026-12-20T08:15:00",
        sync_status: "pending",
        deleted: 0,
        created_at: "2026-12-20T08:15:00",
        updated_at: "2026-12-20T08:15:00",
      },
      {
        id: "other_cat",
        book_id: "book_1",
        type: 0,
        amount: 9900,
        account_id: "1",
        category_id: "99999",
        remark: "交通打车",
        trans_time: "2026-12-20T09:00:00",
        sync_status: "synced",
        deleted: 0,
        created_at: "2026-12-20T09:00:00",
        updated_at: "2026-12-20T09:00:00",
      },
    ];

    const wrapper = mount(CategoryTransactionsPopup, {
      props: {
        visible: true,
        category: baseCategory,
        bookId: "book_1",
        queryMode: "month",
        year: 2026,
        month: 12,
      },
      global: { stubs: globalStubs },
    });

    await flushPromises();

    expect(wrapper.text()).toContain("离线早餐");
    expect(wrapper.text()).toContain("待同步");
    expect(wrapper.text()).not.toContain("交通打车");
  });
});
