import { computed, ref } from "vue";
import { DEFAULT_CATEGORIES, type Category } from "@/constants/categories";
import {
  createCategory,
  updateCategory,
  deleteCategory,
  reorderCategories,
} from "@/api/common";
import request from "@/utils/request";
import {
  getScopedItem,
  setScopedItem,
  removeScopedItem,
} from "@/utils/storage";

const CATEGORY_CACHE_KEY = "category_cache";
const CATEGORY_ETAG_KEY = "category_etag";

interface CategoryCache {
  categories: Record<number, Category[]>;
}

const categories = ref<Record<number, Category[]>>({
  0: [...(DEFAULT_CATEGORIES[0] || [])],
  1: [...(DEFAULT_CATEGORIES[1] || [])],
});

// O(1) 分类索引表（key: `${type}:${id}`），将列表渲染中每行 3 次 O(M) .find() 降为 O(1)
const categoryIndex = computed(() => {
  const map = new Map<string, Category>();
  for (const typeKey of Object.keys(categories.value)) {
    const list = categories.value[Number(typeKey)] || [];
    for (let i = 0; i < list.length; i++) {
      const cat = list[i];
      map.set(`${typeKey}:${String(cat.id)}`, cat);
    }
  }
  return map;
});

let loadPromise: Promise<void> | null = null;

function getCache(): CategoryCache | null {
  try {
    return getScopedItem<CategoryCache>(CATEGORY_CACHE_KEY);
  } catch {
    return null;
  }
}

function setCache(data: Record<number, Category[]>) {
  setScopedItem(CATEGORY_CACHE_KEY, { categories: data });
}

function getEtag(): string {
  return getScopedItem<string>(CATEGORY_ETAG_KEY) || "";
}

function setEtag(etag: string) {
  setScopedItem(CATEGORY_ETAG_KEY, etag);
}

async function fetchFromServer(
  force?: boolean,
): Promise<{ data: Record<number, Category[]>; etag: string } | null> {
  const etag = force ? "" : getEtag();
  const header: Record<string, string> = {};
  if (etag) {
    header["If-None-Match"] = etag;
  }

  const res = await request.request<any>({
    url: "/api/v1/categories",
    method: "GET",
    header,
    silent: true,
    returnFullResponse: true,
  });

  if (res.statusCode === 304) {
    const cache = getCache();
    return cache ? { data: cache.categories, etag } : null;
  }

  const body = res.data as Record<string, any>;
  if (
    res.statusCode >= 200 &&
    res.statusCode < 300 &&
    (body?.code === 0 || body?.code === 200)
  ) {
    const list = body.data as Category[];
    const grouped: Record<number, Category[]> = {};
    for (const cat of list) {
      if (!grouped[cat.type]) grouped[cat.type] = [];
      grouped[cat.type].push(cat);
    }
    const headers = (res.header || {}) as Record<string, string>;
    const newEtag = headers["ETag"] || headers["etag"] || "";
    return { data: grouped, etag: newEtag };
  }

  const err = new Error("Failed to fetch categories") as Error & {
    statusCode: number;
  };
  err.statusCode = res.statusCode;
  throw err;
}

export function useCategories() {
  const loadCategories = async () => {
    if (loadPromise) return loadPromise;

    loadPromise = (async () => {
      const cache = getCache();
      if (cache) {
        categories.value = cache.categories;
      }

      try {
        const result = await fetchFromServer();
        if (result) {
          categories.value = result.data;
          setCache(result.data);
          if (result.etag) setEtag(result.etag);
        }
      } catch {
        if (!cache) {
          categories.value = {
            0: [...(DEFAULT_CATEGORIES[0] || [])],
            1: [...(DEFAULT_CATEGORIES[1] || [])],
          };
        }
      } finally {
        loadPromise = null;
      }
    })();

    return loadPromise;
  };

  const refreshCategories = async () => {
    if (loadPromise) return loadPromise;

    loadPromise = (async () => {
      try {
        const result = await fetchFromServer(true);
        if (result) {
          categories.value = result.data;
          setCache(result.data);
          if (result.etag) setEtag(result.etag);
        }
      } catch {
        // ignore
      } finally {
        loadPromise = null;
      }
    })();

    return loadPromise;
  };

  const addCategory = async (data: {
    name: string;
    type: number;
    icon: string;
    color: string;
    parent_id?: string;
  }) => {
    await createCategory(data);
    await refreshCategories();
  };

  const editCategory = async (
    id: string,
    data: {
      name?: string;
      icon?: string;
      color?: string;
      sort_order?: number;
      visible?: number;
    },
  ) => {
    await updateCategory(id, data);
    await refreshCategories();
  };

  const removeCategory = async (
    id: string,
    options?: { targetCategoryId?: string; deleteTransactions?: boolean },
  ) => {
    await deleteCategory(id, options);
    await refreshCategories();
  };

  const reorder = async (ids: string[], skipRefresh = false) => {
    await reorderCategories({ ids });
    if (!skipRefresh) {
      await refreshCategories();
    }
  };

  const toggleVisible = async (
    id: string,
    visible: number,
    skipRefresh = false,
  ) => {
    await updateCategory(id, { visible });
    if (!skipRefresh) {
      await refreshCategories();
    }
  };

  const lookupCategory = (
    type: number,
    categoryId?: string | number,
  ): Category | undefined => {
    if (categoryId == null) return undefined;
    return categoryIndex.value.get(`${type}:${String(categoryId)}`);
  };

  const getCategoryName = (
    type: number,
    categoryId?: string | number,
  ): string => {
    if (categoryId == null) return type === 0 ? "支出" : "收入";
    return lookupCategory(type, categoryId)?.name || "其他";
  };

  const getCategoryColor = (
    type: number,
    categoryId?: string | number,
  ): string => {
    if (categoryId == null) return "#607d8b";
    return lookupCategory(type, categoryId)?.color || "#607d8b";
  };

  const getCategoryIcon = (
    type: number,
    categoryId?: string | number,
  ): string => {
    if (categoryId == null) return "?";
    return lookupCategory(type, categoryId)?.icon || "?";
  };

  const resetCategoryStore = () => {
    categories.value = {
      0: [...(DEFAULT_CATEGORIES[0] || [])],
      1: [...(DEFAULT_CATEGORIES[1] || [])],
    };
    loadPromise = null;
  };

  const clearCategories = () => {
    resetCategoryStore();
    removeScopedItem(CATEGORY_CACHE_KEY);
    removeScopedItem(CATEGORY_ETAG_KEY);
  };

  return {
    categories,
    loadCategories,
    refreshCategories,
    addCategory,
    editCategory,
    removeCategory,
    reorder,
    toggleVisible,
    getCategoryName,
    getCategoryColor,
    getCategoryIcon,
    reset: resetCategoryStore,
    clear: clearCategories,
  };
}
