import { ref } from "vue";
import { getAccountBooks, type AccountBook } from "@/api/common";
import {
  getScopedItem,
  setScopedItem,
  removeScopedItem,
} from "@/utils/storage";

const BOOKS_CACHE_KEY = "account_books_cache";
const BOOKS_TTL_MS = 60_000;

const books = ref<AccountBook[]>([]);
let lastFetchedAt = 0;
let inflightPromise: Promise<AccountBook[]> | null = null;

/**
 * 共享账本 Store：缓存账本列表并合并并发请求，消除首页/搜索/导入导出页重复拉取 /account-books。
 */
export function useBooks() {
  const loadBooks = async (force = false): Promise<AccountBook[]> => {
    if (!force && books.value.length === 0) {
      const cached = getScopedItem<AccountBook[]>(BOOKS_CACHE_KEY);
      if (Array.isArray(cached) && cached.length > 0) {
        books.value = cached;
      }
    }

    const now = Date.now();
    if (!force && books.value.length > 0 && now - lastFetchedAt < BOOKS_TTL_MS) {
      return books.value;
    }

    if (inflightPromise) return inflightPromise;

    inflightPromise = (async () => {
      try {
        const list = await getAccountBooks();
        if (Array.isArray(list)) {
          books.value = list;
          lastFetchedAt = Date.now();
          setScopedItem(BOOKS_CACHE_KEY, list);
        }
        return books.value;
      } catch {
        return books.value;
      } finally {
        inflightPromise = null;
      }
    })();

    return inflightPromise;
  };

  const setBooks = (list: AccountBook[]) => {
    books.value = list;
    lastFetchedAt = Date.now();
    setScopedItem(BOOKS_CACHE_KEY, list);
  };

  const resetBooks = () => {
    books.value = [];
    lastFetchedAt = 0;
    inflightPromise = null;
  };

  const clearBooks = () => {
    resetBooks();
    removeScopedItem(BOOKS_CACHE_KEY);
  };

  return {
    books,
    loadBooks,
    setBooks,
    reset: resetBooks,
    clear: clearBooks,
  };
}
